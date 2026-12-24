package com.davoyans.rawflow

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class QueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val dao = (applicationContext as RawFlowApp).db.photos()
        while (!isStopped) {
            val photo = dao.next() ?: return Result.success()
            dao.update(photo.copy(state = "Optimizing", error = null))
            try {
                val resolver = applicationContext.contentResolver
                // A deterministic name makes a restart reuse the same MediaStore entry.
                val filename = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(photo.importedAt)) + "_${photo.id}.jpg"
                val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val selection = "${MediaStore.Images.Media.DISPLAY_NAME}=? AND ${MediaStore.Images.Media.RELATIVE_PATH}=?"
                val relative = "${Environment.DIRECTORY_PICTURES}/RawFlow/"
                val existing = resolver.query(collection, arrayOf(MediaStore.Images.Media._ID), selection, arrayOf(filename, relative), null)?.use {
                    if (it.moveToFirst()) android.content.ContentUris.withAppendedId(collection, it.getLong(0)) else null
                }
                val uri = existing ?: resolver.insert(collection, ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, filename); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, relative); put(MediaStore.Images.Media.IS_PENDING, 1)
                }) ?: error("Cannot create output")
                // Work on a copy: strip GPS without touching the source or changing JPEG pixels.
                val sanitized = File(applicationContext.cacheDir, "output-${photo.id}.jpg")
                try {
                    File(photo.path).copyTo(sanitized, overwrite = true)
                    val exif = ExifInterface(sanitized.path)
                    for (tag in GPS_TAGS) exif.setAttribute(tag, null)
                    exif.saveAttributes()
                    resolver.openOutputStream(uri, "wt")?.use { output -> sanitized.inputStream().use { it.copyTo(output) } } ?: error("Cannot write output")
                    resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                    dao.update(photo.copy(state = "Ready", outputUri = uri.toString(), error = null))
                } finally { sanitized.delete() }
            } catch (e: Exception) {
                dao.update(photo.copy(state = "Failed", error = e.message ?: "Processing failed"))
            }
        }
        return Result.retry()
    }
    companion object {
        private val GPS_TAGS = arrayOf(ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF, ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_AREA_INFORMATION, ExifInterface.TAG_GPS_SPEED, ExifInterface.TAG_GPS_SPEED_REF, ExifInterface.TAG_GPS_TRACK, ExifInterface.TAG_GPS_TRACK_REF, ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF, ExifInterface.TAG_GPS_DEST_LATITUDE, ExifInterface.TAG_GPS_DEST_LATITUDE_REF, ExifInterface.TAG_GPS_DEST_LONGITUDE, ExifInterface.TAG_GPS_DEST_LONGITUDE_REF, ExifInterface.TAG_GPS_DEST_BEARING, ExifInterface.TAG_GPS_DEST_BEARING_REF, ExifInterface.TAG_GPS_DEST_DISTANCE, ExifInterface.TAG_GPS_DEST_DISTANCE_REF, ExifInterface.TAG_GPS_SATELLITES, ExifInterface.TAG_GPS_STATUS, ExifInterface.TAG_GPS_MEASURE_MODE, ExifInterface.TAG_GPS_DOP, ExifInterface.TAG_GPS_MAP_DATUM, ExifInterface.TAG_GPS_DIFFERENTIAL, ExifInterface.TAG_GPS_VERSION_ID)
    }
}
