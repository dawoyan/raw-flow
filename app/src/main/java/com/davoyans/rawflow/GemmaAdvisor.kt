package com.davoyans.rawflow

import android.app.ActivityManager
import android.app.DownloadManager
import android.os.Environment
import java.security.MessageDigest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.DocumentsContract
import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream

data class GemmaStatus(
    val modelInstalled: Boolean = false, val filePresent: Boolean = false,
    val checksum: String = "", val busy: Boolean = false, val copying: Boolean = false,
    val progress: Int = 0, val photoId: Long? = null, val style: String? = null, val error: String? = null
)

private const val SHARED_FOLDER_ID = "primary:Documents/Shared"
private const val STORAGE_AUTHORITY = "com.android.externalstorage.documents"
private val SHARED_MODEL_IDS = listOf(
    "primary:Documents/Shared/gemma-4-e2b.litertlm",
    "primary:Documents/Shared/gemma-4-E2B-it.litertlm"
)
private const val MODEL_BYTES = 2_588_147_712L
private const val MODEL_SHA256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
private const val MODEL_URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/2e12bfd869b2962984f97a1f2a26807316d534cc/gemma-4-E2B-it.litertlm"

fun isSharedGemmaFolder(authority: String?, documentId: String): Boolean =
    authority == STORAGE_AUTHORITY && documentId == SHARED_FOLDER_ID

fun isSharedGemmaFile(authority: String?, documentId: String): Boolean =
    authority == STORAGE_AUTHORITY && documentId in SHARED_MODEL_IDS

/** Access the shared model through a persisted document grant; never copy or delete it. */
class GemmaAdvisor(private val app: RawFlowApp) {
    private val prefs = app.getSharedPreferences("shared_gemma", android.content.Context.MODE_PRIVATE)
    private val _diagnostics = MutableStateFlow(prefs.getString("diagnostics", "").orEmpty())
    val diagnostics = _diagnostics.asStateFlow()
    @Synchronized private fun log(message: String) {
        val line = "${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())} $message"
        android.util.Log.i("RawFlowGemma", message)
        val history = (_diagnostics.value.lineSequence().filter { it.isNotBlank() }.toList() + line).takeLast(30).joinToString("\n")
        _diagnostics.value = history
        prefs.edit().putString("diagnostics", history).apply()
    }
    private val _state = MutableStateFlow(GemmaStatus())
    val state = _state.asStateFlow()
    private var job: Job? = null
    private fun savedUri(): Uri? = prefs.getString("uri", null)?.let(Uri::parse)
    private val downloads get() = app.getSystemService(DownloadManager::class.java)
    private fun directModel(): java.io.File? {
        if (!Environment.isExternalStorageManager()) return null
        val shared = java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "Shared")
        return listOf("gemma-4-e2b.litertlm", "gemma-4-E2B-it.litertlm").asSequence().map { java.io.File(shared, it) }
            .firstOrNull { it.isFile && it.canRead() && it.length() == MODEL_BYTES }
    }
    fun connectDirect() {
        if (_state.value.busy) return
        if (!Environment.isExternalStorageManager()) {
            log("Direct access: permission not granted")
            _state.update { it.copy(photoId = null, error = "Allow file access to use the existing shared Gemma model") }
            return
        }
        if (directModel() == null) {
            log("Direct access: shared model missing, unreadable, or unexpected size")
            _state.update { it.copy(photoId = null, error = "Cannot read a complete Gemma 4 E2B model at Documents/Shared/gemma-4-e2b.litertlm") }
            return
        }
        log("Direct shared model access enabled")
        prefs.edit().putBoolean("direct_model", true).remove("auto_disconnected").apply()
        _state.value = GemmaStatus(modelInstalled = true, filePresent = true)
    }
    private fun usable(uri: Uri): Boolean = runCatching {
        val downloadId = prefs.getLong("installed_download_id", -1L)
        val isDownloaded = downloadId >= 0 && downloads.getUriForDownloadedFile(downloadId) == uri
        val isSharedDocument = runCatching { isSharedGemmaFile(uri.authority, DocumentsContract.getDocumentId(uri)) }.getOrDefault(false)
        (isDownloaded || isSharedDocument) &&
            app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize == MODEL_BYTES } == true
    }.getOrDefault(false)
    init {
        if (!prefs.getBoolean("auto_disconnected", false) && directModel() != null) {
            _state.value = GemmaStatus(modelInstalled = true, filePresent = true)
        } else savedUri()?.let { if (usable(it)) _state.value = GemmaStatus(modelInstalled = true, filePresent = true) }
        prefs.getLong("pending_download_id", -1L).takeIf { it >= 0 }?.let(::watchDownload)
    }
    fun cancel() {
        val id = prefs.getLong("pending_download_id", -1L)
        if (id >= 0) {
            val running = runCatching { downloads.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                c.moveToFirst() && c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) != DownloadManager.STATUS_SUCCESSFUL
            } == true }.getOrDefault(false)
            if (running) runCatching { downloads.remove(id) }
            prefs.edit().remove("pending_download_id").apply()
        }
        job?.cancel()
    }
    fun download() {
        if (_state.value.busy || _state.value.modelInstalled) return
        try {
            val documents = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            require(documents.usableSpace >= MODEL_BYTES + STORAGE_RESERVE) { "Not enough free space for the 2.59 GB model" }
            val destination = java.io.File(documents, "Shared/gemma-4-e2b.litertlm")
            require(!destination.exists()) { "A shared Gemma file already exists. Select it instead; it will not be overwritten." }
            val request = DownloadManager.Request(Uri.parse(MODEL_URL))
                .setTitle("Shared Gemma AI (2.59 GB)")
                .setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI)
                .setAllowedOverMetered(false)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOCUMENTS, "Shared/gemma-4-e2b.litertlm")
            val id = downloads.enqueue(request)
            prefs.edit().putLong("pending_download_id", id).commit()
            watchDownload(id)
        } catch (e: Exception) { _state.update { it.copy(error = e.message ?: "Could not start model download") } }
    }
    private fun watchDownload(id: Long) {
        _state.value = GemmaStatus(busy = true, copying = true)
        job = app.scope.launch {
            try {
                while (true) {
                    val row = withContext(Dispatchers.IO) {
                        downloads.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                            if (!c.moveToFirst()) null else Triple(
                                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
                        }
                    } ?: error("Download no longer available")
                    _state.update { it.copy(progress = (row.second * 100 / MODEL_BYTES).toInt().coerceIn(0, 100)) }
                    if (row.first == DownloadManager.STATUS_FAILED) error("Model download failed (code ${row.third}); check Wi-Fi and free space")
                    if (row.first == DownloadManager.STATUS_SUCCESSFUL) break
                    delay(1500)
                }
                val uri = downloads.getUriForDownloadedFile(id) ?: error("Downloaded model is unavailable")
                val hash = withContext(Dispatchers.IO) {
                    val digest = MessageDigest.getInstance("SHA-256")
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            digest.update(buffer, 0, n)
                        }
                    } ?: error("Cannot read downloaded model")
                    digest.digest().joinToString("") { "%02x".format(it) }
                }
                require(hash == MODEL_SHA256) { "Downloaded model failed SHA-256 verification" }
                prefs.edit().putLong("installed_download_id", id).putString("uri", uri.toString()).remove("pending_download_id").remove("auto_disconnected").commit()
                require(usable(uri)) { "Downloaded model is incomplete or inaccessible" }
                _state.value = GemmaStatus(modelInstalled = true, filePresent = true, checksum = hash)
            } catch (_: CancellationException) { _state.update { it.copy(busy = false, copying = false) } }
            catch (e: Exception) {
                prefs.edit().remove("pending_download_id").apply()
                _state.update { it.copy(busy = false, copying = false, error = e.message ?: "Model download failed") }
            }
        }
    }
    fun connectFolder(tree: Uri) {
        if (_state.value.busy) return
        try {
            require(isSharedGemmaFolder(tree.authority, DocumentsContract.getTreeDocumentId(tree))) {
                "Choose the Shared folder inside Internal storage / Documents"
            }
            app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val document = SHARED_MODEL_IDS.asSequence()
                .map { DocumentsContract.buildDocumentUriUsingTree(tree, it) }
                .firstOrNull { usable(it) }
                ?: error("Could not open the shared Gemma 4 E2B file. Check its name and that it is complete.")
            val oldGrant = prefs.getString("folder_grant", null)?.let(Uri::parse)
            oldGrant?.takeIf { it != tree }?.let { runCatching { app.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
            prefs.edit().remove("direct_model").remove("auto_disconnected").remove("installed_download_id").putString("uri", document.toString()).putString("folder_grant", tree.toString()).apply()
            _state.value = GemmaStatus(modelInstalled = true, filePresent = true)
        } catch (e: Exception) { _state.update { it.copy(photoId = null, error = e.message ?: "Could not access the shared folder") } }
    }
    fun install(uri: Uri) {
        if (_state.value.busy) return
        try {
            require(isSharedGemmaFile(uri.authority, DocumentsContract.getDocumentId(uri))) { "Select the shared Gemma 4 E2B file in Documents/Shared" }
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            require(usable(uri)) { "Shared Gemma is missing, inaccessible or incomplete" }
            savedUri()?.takeIf { it != uri }?.let { runCatching { app.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
            prefs.getString("folder_grant", null)?.let { old -> runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(old), Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
            prefs.edit().remove("direct_model").remove("auto_disconnected").remove("folder_grant").remove("installed_download_id").putString("uri", uri.toString()).apply()
            _state.value = GemmaStatus(modelInstalled = true, filePresent = true)
        } catch (e: Exception) { _state.update { it.copy(photoId = null, error = e.message ?: "Could not access shared Gemma") } }
    }
    fun remove() {
        if (_state.value.busy) return
        savedUri()?.let { runCatching { app.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        prefs.getString("folder_grant", null)?.let { old -> runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(old), Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        prefs.edit().remove("uri").remove("direct_model").remove("folder_grant").remove("installed_download_id").putBoolean("auto_disconnected", true).apply()
        _state.value = GemmaStatus()
    }
    fun suggest(photo: Photo) {
        if (_state.value.busy || !_state.value.modelInstalled) return
        _state.update { it.copy(photoId = photo.id, busy = true, style = null, error = null) }
        log("Inference requested; runtime 0.20.0")
        job = app.scope.launch {
            try {
                val style = withContext(Dispatchers.IO) {
                    app.heavyWork.withLock {
                        val memory = ActivityManager.MemoryInfo()
                        requireNotNull(app.getSystemService(ActivityManager::class.java)).getMemoryInfo(memory)
                        require(memory.totalMem >= 6L * 1024 * 1024 * 1024 && !memory.lowMemory) { "Insufficient memory for local Gemma" }
                        val sharedModel = directModel()
                        val useDirect = sharedModel != null
                        log("Memory: ${memory.totalMem / (1024 * 1024)} MiB; model access: ${if (useDirect) "shared file" else "document descriptor"}")
                        val uri = if (useDirect) null else savedUri()
                        require(useDirect || (uri != null && usable(uri))) { "Shared Gemma is missing, inaccessible or incomplete" }
                        val bitmap = boundedBitmap(ImageDecoder.createSource(java.io.File(photo.path)), 512)
                        val bytes = try { ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it); it.toByteArray() } } finally { bitmap.recycle() }
                        val descriptor = if (useDirect) null else app.contentResolver.openFileDescriptor(requireNotNull(uri), "r") ?: error("Cannot read shared model")
                        descriptor.use { fd ->
                            val alias = if (useDirect) null else ModelFileAlias.create(app.cacheDir, requireNotNull(fd).fd)
                            alias.use { modelAlias ->
                            val modelPath = modelAlias?.file?.absolutePath ?: requireNotNull(sharedModel).absolutePath
                            if (modelAlias != null) log("Using temporary .litertlm link for selected model")
                            try {
                            tryGemmaBackends { label ->
                                log("$label: starting engine initialization")
                                val started = android.os.SystemClock.elapsedRealtime()
                                val backend = if (label == "GPU") Backend.GPU() else Backend.CPU()
                                val engine = Engine(EngineConfig(modelPath = modelPath, backend = backend, visionBackend = backend, maxNumTokens = 2048, cacheDir = app.cacheDir.path))
                                try {
                                    engine.initialize()
                                    log("$label: engine initialized in ${android.os.SystemClock.elapsedRealtime() - started} ms")
                                    engine.createConversation().use { conversation ->
                                        val answer = StringBuilder()
                                        withTimeout(120_000) {
                                            conversation.sendMessageAsync(Contents.of(Content.ImageBytes(bytes), Content.Text(
                                                photoStylePrompt(AppliedEdits.decode(photo.applied)?.scene)
                                            ))).collect { message ->
                                                message.contents.contents.filterIsInstance<Content.Text>().forEach { answer.append(it.text) }
                                                require(answer.length <= 12000) { "Model response too long" }
                                            }
                                        }
                                        val style = parseRecommendedStyle(answer.toString()) ?: error("Model did not return a valid style")
                                        log("$label: inference completed")
                                        style
                                    }
                                } catch (e: CancellationException) {
                                    log("$label: inference cancelled")
                                    throw e
                                } catch (e: Exception) {
                                    log("$label: ${e.javaClass.simpleName}: ${e.message ?: "no details"}")
                                    throw e
                                } catch (e: LinkageError) {
                                    log("$label: ${e.javaClass.simpleName}: ${e.message ?: "no details"}")
                                    throw e
                                } finally {
                                    // A failed initialize() leaves Engine uninitialized; close() may also throw.
                                    // Never replace the useful initialization error with that cleanup error.
                                    runCatching { engine.close() }
                                }
                            }
                            } catch (e: IllegalStateException) {
                                if (useDirect) throw e
                                throw IllegalStateException("${e.message} To try direct access, open Settings, choose Use existing shared Gemma, and allow file access.", e)
                            }
                            }
                        }
                    }
                }
                _state.update { it.copy(busy = false, style = style) }
            } catch (_: CancellationException) { _state.update { it.copy(busy = false, style = null) } }
            catch (e: Exception) { log("Inference failed: ${e.message ?: e.javaClass.simpleName}"); _state.update { it.copy(busy = false, error = e.message ?: "Gemma inference failed") } }
            catch (e: LinkageError) { _state.update { it.copy(busy = false, error = "Gemma runtime is unavailable on this device") } }
        }
    }
}

/** Link only the open descriptor; the model bytes remain in shared storage. */
class ModelFileAlias private constructor(val file: java.io.File) : java.io.Closeable {
    override fun close() { java.nio.file.Files.deleteIfExists(file.toPath()) }
    companion object {
        fun create(cacheDir: java.io.File, descriptor: Int): ModelFileAlias {
            require(descriptor >= 0)
            val path = java.io.File(cacheDir, "gemma-${java.util.UUID.randomUUID()}.litertlm")
            android.system.Os.symlink("/proc/self/fd/$descriptor", path.absolutePath)
            return ModelFileAlias(path)
        }
    }
}

fun parseRecommendedStyle(text: String): String? = Style.entries.firstOrNull {
    it.name.equals(text.trim().trimEnd('.'), ignoreCase = true)
}?.name

/** Try the GPU first, then the CPU; cancellation must never start another inference. */
suspend fun <T> tryGemmaBackends(attempt: suspend (String) -> T): T {
    val errors = mutableListOf<String>()
    for (backend in listOf("GPU", "CPU")) {
        try { return attempt(backend) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { errors += "$backend: ${e.message ?: e.javaClass.simpleName}" }
        catch (e: LinkageError) { errors += "$backend: ${e.message ?: e.javaClass.simpleName}" }
    }
    error("Gemma could not start. ${errors.joinToString("; ")}")
}
