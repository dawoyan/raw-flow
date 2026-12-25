package com.davoyans.rawflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.Build
import android.content.BroadcastReceiver
import android.provider.MediaStore
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.io.File

private class DeferredPhoto : Exception()
private class CancelledPhoto : Exception()

class QueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = applicationContext as RawFlowApp
    private val dao get() = app.db.photos()
    private val resolver get() = app.contentResolver
    private val notifications get() = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private val collection get() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val relative = "${Environment.DIRECTORY_PICTURES}/RawFlow/"

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        for (photo in dao.cancelledWithOutput()) {
            deleteOutput(photo.outputUri)
            dao.clearCancelledOutput(photo.id, photo.revision)
        }
        if (app.settings.values.value.paused) return@withContext Result.success()
        if (dao.next() == null) return@withContext Result.success()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, app.getString(R.string.processing_channel), NotificationManager.IMPORTANCE_LOW)
        )
        // Android may forbid promotion from a background launch. Do not lose queued
        // items: WorkManager still runs the normal constrained work when allowed.
        var foreground = try {
            setForeground(ForegroundInfo(NOTIFICATION_ID, notification(null, 0), if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
            true
        } catch (e: CancellationException) { throw e } catch (_: IllegalStateException) { false } catch (_: SecurityException) { false }

        while (!app.settings.values.value.paused) {
            currentCoroutineContext().ensureActive()
            val photo = dao.next() ?: break
            if (dao.markActive(photo.id, photo.revision, 0) == 0) continue
            val temp = File(app.cacheDir, "output-${photo.id}-${photo.revision}.jpg")
            var uri: Uri? = photo.outputUri?.let(Uri::parse)
            val full = File(app.cacheDir, "original-${photo.id}")
            suspend fun checkpoint(percent: Int) {
                currentCoroutineContext().ensureActive()
                val current = dao.byId(photo.id)
                if (current?.state != "Optimizing" || current.revision != photo.revision) throw CancelledPhoto()
                if (app.settings.values.value.paused) throw DeferredPhoto()
                if (dao.markActive(photo.id, photo.revision, percent) == 0) throw CancelledPhoto()
                if (foreground) {
                    try { notifications.notify(NOTIFICATION_ID, notification(photo, percent)) }
                    catch (_: SecurityException) { foreground = false }
                }
            }
            try {
                DebugLog.add("save", "photo ${photo.id} ${photo.displayName}, version ${photo.revision}, ${if (photo.replaces.isEmpty()) "as copy" else "replacing the original"}")
                val original = app.originals.find(photo)
                DebugLog.add("save", if (original == null) "original not found in the gallery" else "original is ${original.folder}${original.name}")
                // The gallery file has all metadata; Android removes the location from the copy an app receives.
                var metadata: File? = null
                if (original != null && app.originals.copyTo(original, full)) {
                    metadata = full
                    // From now on the private copy is complete as well, also when the gallery file is replaced later.
                    val private = File(photo.path)
                    if (full.length() == private.length() && full.renameTo(private)) metadata = private
                    if (original.name.isNotBlank() && original.name != photo.name) dao.rename(photo.id, original.name)
                }
                val processed = app.heavyWork.withLock { ImageProcessor().process(photo, temp, app.settings.values.value.keepGps, app.learning, metadata, ::checkpoint) }
                checkpoint(91)
                val time = original?.modified?.takeIf { it > 0 }
                    ?: photo.replaces.takeIf { it.isNotEmpty() }?.let { app.originals.modified(Uri.parse(it)) }?.takeIf { it > 0 } ?: photo.capturedAt.takeIf { it > 0 } ?: photo.importedAt
                if (photo.replaces.isNotEmpty()) {
                    val target = Uri.parse(photo.replaces)
                    replaceOriginal(target, temp, metadata ?: File(photo.path))
                    keepTime(target, time)
                    // Never recorded before this point: a cancelled job deletes its recorded output, which must not be the original.
                    DebugLog.add("save", "original replaced")
                    dao.complete(photo.id, photo.revision, target.toString(), processed.analysis, processed.applied)
                    continue
                }
                val name = editedName(original?.name ?: photo.displayName, photo.revision)
                // Next to the original if it was edited by hand and lives in a photo folder.
                val folder = original?.folder?.takeIf { photo.edits.isNotEmpty() && (it.startsWith("DCIM/") || it.startsWith("Pictures/")) } ?: relative
                // Reuse the reserved pending item after an interrupted job.
                if (uri == null || !exists(uri!!)) {
                    uri = findOwnedOutput(name, folder) ?: resolver.insert(collection, ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, folder)
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                        put(MediaStore.Images.Media.DATE_TAKEN, photo.capturedAt.takeIf { it > 0 } ?: photo.importedAt)
                    }) ?: error("Cannot create output")
                    if (dao.reserveOutput(photo.id, photo.revision, uri.toString()) == 0) throw CancelledPhoto()
                }
                val destination = checkNotNull(uri)
                resolver.openOutputStream(destination, "wt")?.use { output ->
                    temp.inputStream().use { source ->
                        val buffer = ByteArray(64 * 1024)
                        var bytes = 0L
                        var sinceCheck = 0
                        while (true) {
                            val n = source.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            bytes += n
                            sinceCheck += n
                            if (sinceCheck >= 1024 * 1024) {
                                checkpoint(92 + (bytes * 4 / temp.length().coerceAtLeast(1)).toInt().coerceAtMost(4))
                                sinceCheck = 0
                            }
                        }
                    }
                } ?: error("Cannot write output")
                checkpoint(97)
                check(resolver.update(destination, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) > 0) {
                    "Cannot publish output"
                }
                keepTime(destination, time)
                DebugLog.add("save", "saved as $folder$name")
                if (dao.complete(photo.id, photo.revision, destination.toString(), processed.analysis, processed.applied) == 0) throw CancelledPhoto()
            } catch (e: CancellationException) {
                // System interruption preserves the reservation and private source for the next run.
                throw e
            } catch (_: DeferredPhoto) {
                deleteOutput(uri?.toString())
                dao.defer(photo.id, photo.revision)
                break
            } catch (_: StorageFull) {
                deleteOutput(uri?.toString())
                dao.defer(photo.id, photo.revision)
                return@withContext Result.retry()
            } catch (_: CancelledPhoto) {
                deleteOutput(uri?.toString())
                dao.clearCancelledOutput(photo.id, photo.revision)
            } catch (e: Exception) {
                DebugLog.error("save", "photo ${photo.id}", e)
                deleteOutput(uri?.toString())
                if (dao.fail(photo.id, photo.revision, e.message ?: app.getString(R.string.processing_failed)) == 0) {
                    dao.clearCancelledOutput(photo.id, photo.revision)
                }
            } finally {
                temp.delete(); full.delete()
            }
        }
        Result.success()
    }

    private fun notification(photo: Photo?, progress: Int): Notification {
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun action(action: String, requestCode: Int) = PendingIntent.getBroadcast(app, requestCode,
            Intent(app, QueueActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(app.getString(R.string.processing_channel))
            .setContentText(photo?.displayName ?: app.getString(R.string.preparing))
            .setProgress(100, progress, photo == null)
            .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, app.getString(R.string.pause), action(QueueActionReceiver.PAUSE, 1)).build())
            .addAction(Notification.Action.Builder(null, app.getString(R.string.cancel_processing), action(QueueActionReceiver.CANCEL, 2)).build())
            .build()
    }

    private fun exists(uri: Uri): Boolean = runCatching {
        val query = android.os.Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        resolver.query(uri, arrayOf(MediaStore.Images.Media._ID), query, null)?.use { it.moveToFirst() } == true
    }.getOrDefault(false)

    // Narrow lookup handles the crash window between MediaStore insert and Room reservation.
    // Never overwrite a file created by another app.
    private fun findOwnedOutput(filename: String, folder: String): Uri? = runCatching {
        val query = android.os.Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=? AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME}=? AND ${MediaStore.Images.Media.IS_PENDING}=1")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(filename, folder, app.packageName))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        resolver.query(collection, arrayOf(MediaStore.Images.Media._ID), query, null)?.use {
            if (it.moveToFirst()) ContentUris.withAppendedId(collection, it.getLong(0)) else null
        }
    }.getOrNull()

    /** Puts the edited photo in the original's place; if that fails half way, the original's bytes go back. */
    private fun replaceOriginal(target: Uri, edited: File, backup: File) {
        fun put(file: File) = (resolver.openOutputStream(target, "rwt") ?: error(app.getString(R.string.replace_failed))).use { out -> file.inputStream().use { it.copyTo(out) } }
        try { put(edited) } catch (e: Exception) {
            if (e !is SecurityException) runCatching { put(backup) }
            throw IllegalStateException(app.getString(R.string.replace_failed), e)
        }
    }

    /** The edited file keeps the time of the original, so galleries show it at the same place and not as new. */
    private fun keepTime(uri: Uri, time: Long) {
        runCatching {
            val path = resolver.query(uri, arrayOf(MediaStore.Images.Media.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return
            if (File(path).setLastModified(time)) android.media.MediaScannerConnection.scanFile(app, arrayOf(path), arrayOf("image/jpeg"), null)
            else DebugLog.add("save", "file time could not be kept")
        }
    }

    private fun deleteOutput(value: String?) {
        if (value != null) runCatching { resolver.delete(Uri.parse(value), null, null) }
    }

    companion object {
        private const val CHANNEL = "rawflow_processing"
        private const val NOTIFICATION_ID = 9231
    }
}

/** Notification commands update the durable queue before the worker observes them. */
class QueueActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as RawFlowApp
        val pending = goAsync()
        app.scope.launch {
            try {
                when (intent.action) {
                    PAUSE -> app.settings.change(paused = true)
                    CANCEL -> {
                        withContext(Dispatchers.IO) { app.db.photos().cancelAll() }
                        app.schedule() // Clean pending MediaStore reservations.
                    }
                }
            } finally { pending.finish() }
        }
    }
    companion object {
        const val PAUSE = "com.davoyans.rawflow.PAUSE_QUEUE"
        const val CANCEL = "com.davoyans.rawflow.CANCEL_QUEUE"
    }
}
