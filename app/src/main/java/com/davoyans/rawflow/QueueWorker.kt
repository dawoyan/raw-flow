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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
                val processed = app.heavyWork.withLock { ImageProcessor().process(photo, temp, app.settings.values.value.keepGps, app.learning, ::checkpoint) }
                checkpoint(91)
                // Reuse the reserved pending item after an interrupted job.
                if (uri == null || !exists(uri!!)) {
                    uri = findOwnedOutput(filename(photo)) ?: resolver.insert(collection, ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, filename(photo))
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, relative)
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
                deleteOutput(uri?.toString())
                if (dao.fail(photo.id, photo.revision, e.message ?: app.getString(R.string.processing_failed)) == 0) {
                    dao.clearCancelledOutput(photo.id, photo.revision)
                }
            } finally {
                temp.delete()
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
    private fun findOwnedOutput(filename: String): Uri? = runCatching {
        val query = android.os.Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=? AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME}=?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(filename, relative, app.packageName))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        resolver.query(collection, arrayOf(MediaStore.Images.Media._ID), query, null)?.use {
            if (it.moveToFirst()) ContentUris.withAppendedId(collection, it.getLong(0)) else null
        }
    }.getOrNull()

    private fun deleteOutput(value: String?) {
        if (value != null) runCatching { resolver.delete(Uri.parse(value), null, null) }
    }

    companion object {
        private const val CHANNEL = "rawflow_processing"
        private const val NOTIFICATION_ID = 9231
    }
}

fun filename(photo: Photo): String {
    val moment = Date(photo.capturedAt.takeIf { it > 0 } ?: photo.importedAt)
    val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(moment)
    val suffix = if (photo.revision > 0) "_r${photo.revision + 1}" else ""
    return "${date}_${photo.sha256.take(10)}_${photo.id}$suffix.jpg"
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
