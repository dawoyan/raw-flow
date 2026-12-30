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
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private class StackCancelled : Exception()
private class StackPaused : Exception()

/** Persisted photo stacks share the same heavy-work lock as ordinary photo processing. */
class StackWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = applicationContext.applicationContext as RawFlowApp
    internal var databaseOverride: AppDatabase? = null
    internal var pausedOverride: (() -> Boolean)? = null
    private val database get() = databaseOverride ?: app.db
    private val dao get() = database.stacks()
    private fun paused() = pausedOverride?.invoke() ?: app.settings.values.value.paused
    private val resolver get() = app.contentResolver
    private val collection get() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val relative = "${Environment.DIRECTORY_PICTURES}/RawFlow/"
    private val manager get() = requireNotNull(app.getSystemService(NotificationManager::class.java))

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        for (cancelled in dao.cancelledWithOutput()) {
            deleteOutput(cancelled.outputUri)
            dao.clearCancelledOutput(cancelled.id)
        }
        if (paused() || dao.next() == null) return@withContext Result.success()
        manager.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.stack_channel), NotificationManager.IMPORTANCE_LOW))
        var foreground = try {
            setForeground(ForegroundInfo(NOTIFICATION_ID, notification(0), if (Build.VERSION.SDK_INT >= 35)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
            true
        } catch (e: CancellationException) { throw e } catch (_: IllegalStateException) { false } catch (_: SecurityException) { false }
        while (!paused()) {
            currentCoroutineContext().ensureActive()
            val job = dao.next() ?: break
            if (dao.markActive(job.id, 0) == 0) continue
            val temp = File(app.cacheDir, "stack-${job.id}.jpg")
            var uri: Uri? = job.outputUri?.let(Uri::parse)
            suspend fun checkpoint(progress: Int) {
                currentCoroutineContext().ensureActive()
                if (paused()) throw StackPaused()
                if (dao.markActive(job.id, progress) == 0) throw StackCancelled()
                if (foreground) try { manager.notify(NOTIFICATION_ID, notification(progress)) } catch (_: SecurityException) { foreground = false }
            }
            try {
                if (app.cacheDir.usableSpace < STORAGE_RESERVE) throw StorageFull()
                val base = database.photos().byId(job.referenceId) ?: error("The main photo is no longer in the library")
                val ids = job.otherIds.split(",").map { it.toLongOrNull() ?: error("Invalid photo stack") }
                require(ids.size in 1..4 && job.referenceId !in ids && ids.distinct().size == ids.size) { "Invalid photo stack" }
                val others = ids.map { database.photos().byId(it) ?: error("A source photo is no longer in the library") }
                app.heavyWork.withLock { StackRenderer().render(base, others, temp, job.strength, job.protectedRegion(), app.settings.values.value.keepGps, ::checkpoint) }
                checkpoint(91)
                val filename = "RawFlow_Stack_${job.createdAt}_${job.id}.jpg"
                if (uri == null || !exists(requireNotNull(uri))) {
                    uri = findOwnedOutput(filename) ?: resolver.insert(collection, ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, relative)
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                        put(MediaStore.Images.Media.DATE_TAKEN, base.capturedAt.takeIf { it > 0 } ?: base.importedAt)
                    }) ?: error("Cannot create stack output")
                    if (dao.reserve(job.id, uri.toString()) == 0) throw StackCancelled()
                }
                val destination = requireNotNull(uri)
                check(resolver.update(destination, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 1) }, null, null) > 0) { "Cannot prepare stack output" }
                resolver.openOutputStream(destination, "wt")?.use { out ->
                    temp.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var bytes = 0L; var nextCheck = 1024 * 1024L
                        while (true) {
                            val n = input.read(buffer); if (n < 0) break
                            out.write(buffer, 0, n); bytes += n
                            if (bytes >= nextCheck) {
                                checkpoint(92 + (bytes * 4 / temp.length().coerceAtLeast(1)).toInt().coerceAtMost(4))
                                nextCheck = bytes + 1024 * 1024L
                            }
                        }
                    }
                } ?: error("Cannot write stack output")
                checkpoint(97)
                check(resolver.update(destination, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) > 0) { "Cannot publish stack output" }
                if (dao.complete(job.id, destination.toString()) == 0) throw StackCancelled()
            } catch (e: CancellationException) {
                throw e
            } catch (_: StackPaused) {
                deleteOutput(uri?.toString()); dao.defer(job.id); break
            } catch (_: StackCancelled) {
                deleteOutput(uri?.toString()); dao.clearCancelledOutput(job.id)
            } catch (_: StorageFull) {
                deleteOutput(uri?.toString()); dao.defer(job.id); return@withContext Result.retry()
            } catch (_: OutOfMemoryError) {
                deleteOutput(uri?.toString()); dao.fail(job.id, app.getString(R.string.stack_memory_error))
            } catch (e: Exception) {
                deleteOutput(uri?.toString())
                if (dao.fail(job.id, e.message ?: app.getString(R.string.processing_failed)) == 0) dao.clearCancelledOutput(job.id)
            } finally { temp.delete() }
        }
        Result.success()
    }

    private fun notification(progress: Int): Notification {
        val open = PendingIntent.getActivity(app, 1, Intent(app, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(app.getString(R.string.stack_channel)).setContentText(app.getString(R.string.stack_processing))
            .setProgress(100, progress, false).setOnlyAlertOnce(true).setOngoing(true).setContentIntent(open).build()
    }
    private fun exists(uri: Uri): Boolean = runCatching {
        val query = android.os.Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        resolver.query(uri, arrayOf(MediaStore.Images.Media._ID), query, null)?.use { it.moveToFirst() } == true
    }.getOrDefault(false)
    private fun findOwnedOutput(filename: String): Uri? = runCatching {
        val query = android.os.Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=? AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME}=?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(filename, relative, app.packageName))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        resolver.query(collection, arrayOf(MediaStore.Images.Media._ID), query, null)?.use {
            if (it.moveToFirst()) ContentUris.withAppendedId(collection, it.getLong(0)) else null
        }
    }.getOrNull()
    private fun deleteOutput(value: String?) { if (value != null) runCatching { resolver.delete(Uri.parse(value), null, null) } }
    companion object { private const val CHANNEL = "rawflow_stacks"; private const val NOTIFICATION_ID = 9232 }
}
