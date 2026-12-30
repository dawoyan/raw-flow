package com.davoyans.rawflow

import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Locale

data class ImportStatus(
    val total: Int = 0, val done: Int = 0, val added: Int = 0,
    val duplicates: Int = 0, val raw: Int = 0, val failed: Int = 0,
    val small: Boolean = false, val storageLow: Boolean = false, val running: Boolean = false
)

class PhotoImporter(private val app: RawFlowApp) {
    private val mutex = Mutex()
    private val _status = MutableStateFlow(ImportStatus())
    val status = _status.asStateFlow()
    private val resolver = app.contentResolver
    private val journal = app.getSharedPreferences("rawflow_import_journal", android.content.Context.MODE_PRIVATE)
    private val claimed = mutableSetOf<String>()
    private fun pending() = journal.getStringSet("uris", emptySet()).orEmpty().toSet()
    private fun pendingPortraits() = journal.getStringSet("portrait_uris", emptySet()).orEmpty().toSet()
    private fun savePending(uris: Set<String>) { journal.edit().putStringSet("uris", uris).commit() }
    fun resumePending() {
        app.scope.launch {
            mutex.withLock {
                withContext(Dispatchers.IO) {
                    dao.pendingRemovals().forEach { finishRemoval(it) }
                }
            }
        }
        val saved = pending().map(Uri::parse)
        val portraits = pendingPortraits()
        submit(saved.filter { it.toString() !in portraits })
        submit(saved.filter { it.toString() in portraits }, cleanPortrait = true)
    }
    private val dao get() = app.db.photos()
    private val importDir get() = File(app.filesDir, "imports").apply { mkdirs() }

    fun submit(uris: List<Uri>, cleanPortrait: Boolean = false) {
        if (uris.isEmpty()) return
        val selected = uris.distinct().filter { claimed.add(it.toString()) }
        if (selected.isEmpty()) return
        // Photo Picker and document providers generally permit persistent grants.
        // Share targets may give only a transient grant; such items are reported if access is lost.
        selected.forEach { uri ->
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        val selectedStrings = selected.map(Uri::toString).toSet()
        journal.edit().putStringSet("uris", pending() + selectedStrings)
            .putStringSet("portrait_uris", if (cleanPortrait) pendingPortraits() + selectedStrings else pendingPortraits()).commit()
        app.scope.launch {
            mutex.withLock {
                var report = ImportStatus(total = selected.size, running = true)
                _status.value = report
                try {
                    // Remove only stale files in the dedicated import directory, never user files.
                    withContext(Dispatchers.IO) {
                        val known = dao.paths().toSet()
                        for (orphan in importDir.listFiles().orEmpty().filter { it.isFile && it.path !in known }) {
                            if (orphan.name.startsWith("import-") && orphan.name.endsWith(".tmp")) {
                                orphan.delete()
                            } else if (orphan.nameWithoutExtension.matches(Regex("[a-f0-9]{64}"))) {
                                // A fully copied file can survive a process kill before the Room insert.
                                // Recover it rather than discarding bytes whose share grant may have expired.
                                val existing = dao.byHash(orphan.nameWithoutExtension)
                                if (existing == null) {
                                    val info = runCatching { inspectPhoto(orphan) }.getOrNull() ?: continue
                                    val prefs = app.settings.values.value
                                    val portrait = journal.getBoolean("portrait_hash_${orphan.nameWithoutExtension}", false)
                                    dao.insert(Photo(sha256 = orphan.nameWithoutExtension, path = orphan.path,
                                        importedAt = orphan.lastModified(), name = if (portrait) "Clean Portrait (recovered).${orphan.extension}" else "Recovered.${orphan.extension}",
                                        mime = info.mime, width = info.width, height = info.height, capturedAt = info.capturedAt,
                                        style = prefs.style, maxEdge = prefs.maxEdge, strength = prefs.strength,
                                        state = if (portrait) "Ready" else "Waiting", progress = if (portrait) 100 else 0,
                                        outputUri = if (portrait) privateImportUri(orphan).toString() else null))
                                    if (portrait) journal.edit().remove("portrait_hash_${orphan.nameWithoutExtension}").commit()
                                }
                            }
                        }
                        app.filesDir.listFiles()?.filter { it.name.startsWith("import-") && it.name.endsWith(".tmp") }?.forEach { it.delete() }
                    }
                    // Recovered fully copied files and newly imported files both enter the queue.
                    app.schedule()
                    var workPending = false
                    for (uri in selected) {
                        val prefs = app.settings.values.value
                        val result = try {
                            withContext(Dispatchers.IO) { importOne(uri, prefs, cleanPortrait) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: StorageFull) {
                            "storage"
                        } catch (e: Exception) {
                            DebugLog.error("import", "$uri", e)
                            "failed"
                        }
                        DebugLog.add("import", "result: $result")
                        report = report.copy(
                            done = report.done + 1,
                            added = report.added + if (result in listOf("added", "small")) 1 else 0,
                            duplicates = report.duplicates + if (result == "duplicate") 1 else 0,
                            raw = report.raw + if (result == "raw") 1 else 0,
                            failed = report.failed + if (result in listOf("failed", "storage")) 1 else 0,
                            small = report.small || result == "small",
                            storageLow = report.storageLow || result == "storage"
                        )
                        _status.value = report
                        if (result in listOf("added", "small")) {
                            // First complete private copy is recoverable immediately, even if Android
                            // terminates the app before the rest of this selection has been copied.
                            if (!workPending) app.schedule()
                            workPending = true
                        }
                        if (result != "storage") {
                            // Camera downloads are staging copies; keep them for storage retries only.
                            if (result in listOf("added", "small", "duplicate") && uri.authority == "${app.packageName}.imports" && uri.pathSegments.firstOrNull() == "camera-imports") {
                                runCatching { resolver.delete(uri, null, null) }
                            }
                            savePending(pending() - uri.toString())
                            journal.edit().putStringSet("portrait_uris", pendingPortraits() - uri.toString()).commit()
                            runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        } else {
                            // Leave current and remaining URIs in the durable journal for a retry.
                            break
                        }
                    }
                    if (workPending) app.schedule()
                    if (report.added > 0) app.scheduleTags()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    report = report.copy(failed = report.failed + 1)
                } finally {
                    claimed.removeAll(selected.map(Uri::toString).toSet())
                    _status.value = report.copy(running = false)
                }
            }
        }
    }

    /** Removes photos from the library, stopping their jobs first. [trashed]: what just went to the phone's trash, or null if the gallery stays as it is. */
    fun remove(ids: List<Long>, trashed: Set<Long>? = null) = app.scope.launch {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                var cleaning = false
                for (id in ids) {
                    dao.cancel(id)
                    val photo = dao.byId(id) ?: continue
                    // A job may have finished while the phone asked for permission; its new copy has to go as well.
                    if (trashed != null && photo.state == "Ready" && photo.replaces.isEmpty()) photo.outputUri?.let(Uri::parse)?.let { uri ->
                        if (runCatching { android.content.ContentUris.parseId(uri) }.getOrNull() !in trashed) runCatching { resolver.delete(uri, null, null) }
                    }
                    // A stopped job first cleans up its unfinished output.
                    var tries = 0
                    while (dao.beginRemove(id) == 0 && tries++ < 50) { if (!cleaning) { cleaning = true; app.schedule() }; delay(200) }
                    dao.byId(id)?.takeIf { it.state == "Removing" }?.let { finishRemoval(it) }
                }
                DebugLog.add("batch", "removed ${ids.size} from the library")
            }
        }
    }

    private suspend fun finishRemoval(photo: Photo) {
        val file = File(photo.path)
        val privateCopy = runCatching { file.canonicalPath.startsWith(app.filesDir.canonicalPath + File.separator) }.getOrDefault(false)
        if (!privateCopy || (file.exists() && !file.delete())) {
            dao.removalFailed(photo.id, "Could not delete the private imported copy")
            return
        }
        dao.finishRemove(photo.id)
        app.thumbnails.evict(photo.sha256)
    }

    /** Last resort for photos without any date, such as downloads: when the file was last changed. */
    private fun fileTime(uri: Uri): Long {
        for ((column, unit) in listOf(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED to 1L, MediaStore.Images.Media.DATE_MODIFIED to 1000L)) {
            val time = runCatching { resolver.query(uri, arrayOf(column), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) * unit else 0L } ?: 0L }.getOrDefault(0L)
            if (time > 0) return time
        }
        return 0
    }

    private fun privateImportUri(file: File): Uri = FileProvider.getUriForFile(app, "${app.packageName}.imports", file)

    private suspend fun importOne(uri: Uri, prefs: Preferences, cleanPortrait: Boolean): String {
        val current = currentCoroutineContext()
        val type = resolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
        var name = ""
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                name = it.getString(0).orEmpty()
                if (!it.isNull(1)) size = it.getLong(1)
            }
        }
        val rawExtensions = setOf("arw", "sr2", "srf", "dng", "nef", "cr2", "cr3", "raf", "orf", "rw2")
        if (name.substringAfterLast('.', "").lowercase(Locale.ROOT) in rawExtensions || type.contains("raw") || type.contains("sony")) return "raw"
        if (importDir.usableSpace < STORAGE_RESERVE || (size > 0 && size > importDir.usableSpace - STORAGE_RESERVE)) throw StorageFull()
        val temp = File.createTempFile("import-", ".tmp", importDir)
        try {
            val hash = copyAndHash(resolver.openInputStream(uri) ?: error("Cannot open photo"), temp) {
                current.ensureActive()
                if (importDir.usableSpace < STORAGE_RESERVE) throw StorageFull()
            }
            if (dao.byHash(hash) != null) return "duplicate"
            val info = inspectPhoto(temp)
            val (mime, width, height, exifTime) = info
            if (cleanPortrait) require(mime == "image/png") { "Clean Portrait must be lossless PNG" }
            val mediaTime = runCatching {
                resolver.query(uri, arrayOf(MediaStore.Images.Media.DATE_TAKEN), null, null, null)?.use {
                    if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
                } ?: 0L
            }.getOrDefault(0L)
            DebugLog.add("import", "$name, $mime ${width}x$height, ${temp.length() / 1024} KB, date in photo ${exifTime > 0}, in gallery ${mediaTime > 0}")
            val captureTime = listOf(exifTime, mediaTime, timeFromName(name), fileTime(uri)).firstOrNull { it > 0 } ?: 0L
            val ext = when (mime) { "image/jpeg" -> "jpg"; "image/png" -> "png"; else -> "heic" }
            val dest = File(importDir, "$hash.$ext")
            if (cleanPortrait) check(journal.edit().putBoolean("portrait_hash_$hash", true).commit())
            if (!temp.renameTo(dest)) error("Cannot save imported photo")
            try {
                val id = dao.insert(Photo(
                    sha256 = hash, path = dest.path, importedAt = System.currentTimeMillis(),
                    name = if (cleanPortrait && !name.startsWith("Clean Portrait", ignoreCase = true)) "Clean Portrait ${name.ifBlank { "Image.$ext" }}" else name.ifBlank { "Image.$ext" }, mime = mime, width = width, height = height,
                    capturedAt = captureTime, style = prefs.style, maxEdge = prefs.maxEdge, strength = prefs.strength,
                    state = if (cleanPortrait) "Ready" else "Waiting", progress = if (cleanPortrait) 100 else 0,
                    outputUri = if (cleanPortrait) privateImportUri(dest).toString() else null
                ))
                if (cleanPortrait) journal.edit().remove("portrait_hash_$hash").commit()
                if (id == -1L) return "duplicate"
            } catch (e: Exception) {
                // Keep the private file if a transaction may have succeeded; next import reconciles it.
                throw e
            }
            return if (width.toLong() * height <= 2_100_000L) "small" else "added"
        } catch (e: java.io.IOException) {
            if (importDir.usableSpace < STORAGE_RESERVE) throw StorageFull()
            throw e
        } finally { temp.delete() }
    }
}

private data class PhotoInfo(val mime: String, val width: Int, val height: Int, val capturedAt: Long)

private fun inspectPhoto(file: File): PhotoInfo {
    val mime = detectEncodedType(file) ?: error("Unsupported image")
    var width = 0
    var height = 0
    val probe = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        width = info.size.width
        height = info.size.height
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize(1, 1)
    }
    probe.recycle()
    require(width > 0 && height > 0) { "Invalid dimensions" }
    val captureTime = runCatching {
        val exif = ExifInterface(file.path)
        parseExifCaptureTime(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
            exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL),
            exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)) ?: 0L
    }.getOrDefault(0L)
    return PhotoInfo(mime, width, height, captureTime)
}

/** Check actual bytes, not a misleading file name or MIME supplied by a share provider. */
fun detectEncodedType(file: File): String? = file.inputStream().use { stream ->
    val header = ByteArray(64)
    var count = 0
    while (count < header.size) {
        val n = stream.read(header, count, header.size - count)
        if (n <= 0) break
        count += n
    }
    if (count >= 8 && header.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))) return@use "image/png"
    if (count >= 3 && header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() && header[2] == 0xff.toByte()) return@use "image/jpeg"
    if (count >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp") {
        val heif = setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1", "heim", "heis")
        val brands = (8..count - 4 step 4).filter { it != 12 }.map { String(header, it, 4, Charsets.US_ASCII) }
        if (brands.any { it in setOf("avif", "avis") }) return@use null
        if (brands.any { it in heif }) return@use "image/heif"
    }
    null
}
