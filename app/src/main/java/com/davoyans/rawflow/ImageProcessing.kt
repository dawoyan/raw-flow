package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.*

fun targetDimensions(width: Int, height: Int, maxEdge: Int, maxPixels: Long = Long.MAX_VALUE): Pair<Int, Int> {
    require(width > 0 && height > 0 && maxEdge > 0 && maxPixels > 0)
    val scale = minOf(1.0, maxEdge.toDouble() / max(width, height), sqrt(maxPixels.toDouble() / (width.toDouble() * height)))
    return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
}

fun boundedBitmap(source: ImageDecoder.Source, maxEdge: Int, mutable: Boolean = false, maxPixels: Long = Long.MAX_VALUE): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val (w, h) = targetDimensions(info.size.width, info.size.height, maxEdge, maxPixels)
        decoder.setTargetSize(w, h)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        if (mutable) decoder.setMutableRequired(true)
        // Partial/corrupt input is not silently accepted.
    }

data class ProcessedImage(val analysis: String, val applied: String = "")

class ImageProcessor {
    suspend fun process(photo: Photo, output: File, keepGps: Boolean = false, learning: LocalLearning? = null, checkpoint: suspend (Int) -> Unit): ProcessedImage {
        checkpoint(5)
        val file = File(photo.path)
        require(file.isFile) { "Original private copy is missing" }
        if ((file.parentFile?.usableSpace ?: 0L) < STORAGE_RESERVE) throw StorageFull()
        require(file.canonicalPath != output.canonicalPath) { "Output must differ from the original" }
        val manual = photo.edits.takeIf { it.isNotEmpty() }?.let(Edits::decode)
        if (photo.mime == "image/jpeg" && (manual?.isZero ?: (Style.from(photo.style) == Style.Original || photo.strength <= 0))) {
            return copyZeroEditJpeg(file, output, keepGps, checkpoint)
        }
        val budget = (Runtime.getRuntime().maxMemory() / 12).coerceIn(2_000_000L, 24_000_000L)
        val bitmap = boundedBitmap(ImageDecoder.createSource(file), photo.maxEdge.coerceIn(1024, 6144), true, budget)
        try {
            checkpoint(12)
            val layers = analyzePhoto(bitmap)
            checkpoint(28)
            val scene = layers.scene
            val style = Style.from(photo.style)
            // Hand-set sliders are applied exactly. Only automatic looks follow the strength setting and learning.
            val effectiveStrength = if (manual != null) 100 else
                learning?.strength(photo.style, scene.mean.toDouble(), photo.strength) ?: photo.strength.coerceIn(0, 100)
            val edits = manual ?: autoEdits(style, scene).scaled(effectiveStrength)
            checkpoint(30)
            if (!edits.isZero) PhotoRenderer(layers, edits, bitmap.width, bitmap.height).render(
                read = { y, rows, into, offset -> bitmap.getPixels(into, offset, bitmap.width, 0, y, bitmap.width, rows) },
                write = { y, rows, from -> bitmap.setPixels(from, 0, bitmap.width, 0, y, bitmap.width, rows) },
                checkpoint = { y -> runBlocking { checkpoint(30 + (48L * y / bitmap.height).toInt()) } })
            checkpoint(80)
            val finalBitmap = applyGeometry(bitmap, edits)
            val outputWidth = finalBitmap.width; val outputHeight = finalBitmap.height
            try {
                output.outputStream().use {
                    check(finalBitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "JPEG encoding failed" }
                    it.fd.sync()
                }
            } finally { if (finalBitmap !== bitmap) finalBitmap.recycle() }
            // Copy only the documented camera fields. Never copy GPS or opaque metadata.
            val sourceExif = ExifInterface(file.path)
            val outputExif = ExifInterface(output.path)
            for (tag in SAFE_EXIF_TAGS) sourceExif.getAttribute(tag)?.let { outputExif.setAttribute(tag, it) }
            if (keepGps) for (tag in GPS_EXIF_TAGS) sourceExif.getAttribute(tag)?.let { outputExif.setAttribute(tag, it) }
            outputExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            outputExif.saveAttributes()
            checkpoint(90)
            return ProcessedImage(listOf(scene.mean, scene.low, scene.high, scene.crushed, scene.clipped,
                outputWidth, outputHeight, if (edits.isZero) 0 else 1, effectiveStrength).joinToString(","),
                AppliedEdits(scene, resolveStyle(style, scene), edits).encode())
        } catch (e: OutOfMemoryError) {
            // Fails this photo with a message instead of closing the app.
            throw IllegalStateException("Not enough memory for this photo", e)
        } finally { bitmap.recycle() }
    }
}

/** JPEG no-op: retain compressed image data and the original color profile and orientation. */
private suspend fun copyZeroEditJpeg(source: File, output: File, keepGps: Boolean, checkpoint: suspend (Int) -> Unit): ProcessedImage {
    val preview = boundedBitmap(ImageDecoder.createSource(source), 256)
    val histogram = IntArray(256)
    try {
        val row = IntArray(preview.width)
        for (y in 0 until preview.height) {
            preview.getPixels(row, 0, preview.width, 0, y, preview.width, 1)
            for (color in row) {
                val luma = (0.2126 * (color ushr 16 and 255) + 0.7152 * (color ushr 8 and 255) + 0.0722 * (color and 255)).roundToInt()
                histogram[luma]++
            }
        }
    } finally { preview.recycle() }
    val stats = analyzeHistogram(histogram)
    checkpoint(22)
    source.inputStream().use { input ->
        output.outputStream().use { target ->
            val buffer = ByteArray(64 * 1024)
            var copied = 0L
            var nextCheck = 1024 * 1024L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                target.write(buffer, 0, count)
                copied += count
                if (copied >= nextCheck) {
                    checkpoint(22 + (copied * 55 / source.length().coerceAtLeast(1)).toInt().coerceAtMost(55))
                    nextCheck = copied + 1024 * 1024L
                }
            }
            target.fd.sync()
        }
    }
    checkpoint(80)
    val exif = ExifInterface(output.path)
    if (!keepGps) {
        var changed = false
        for (tag in GPS_EXIF_TAGS + ExifInterface.TAG_XMP) {
            if (exif.getAttribute(tag) != null) { exif.setAttribute(tag, null); changed = true }
        }
        if (changed) exif.saveAttributes()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Invalid JPEG dimensions" }
    val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    val rotates = orientation in setOf(ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270)
    val width = if (rotates) bounds.outHeight else bounds.outWidth
    val height = if (rotates) bounds.outWidth else bounds.outHeight
    checkpoint(90)
    return ProcessedImage(listOf(stats.mean.roundToInt(), stats.low, stats.high,
        (stats.clippedShadows * 100).roundToInt(), (stats.clippedHighlights * 100).roundToInt(),
        width, height, 0, 0).joinToString(","))
}

internal val SAFE_EXIF_TAGS = listOf(
    ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
    ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
    ExifInterface.TAG_SUBSEC_TIME, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
    ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
    ExifInterface.TAG_ISO_SPEED_RATINGS, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE
)

internal val GPS_EXIF_TAGS = listOf(
    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
    ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
    ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
    ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
    ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_SPEED, ExifInterface.TAG_GPS_SPEED_REF,
    ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
    ExifInterface.TAG_GPS_AREA_INFORMATION, ExifInterface.TAG_GPS_TRACK, ExifInterface.TAG_GPS_TRACK_REF,
    ExifInterface.TAG_GPS_DEST_LATITUDE, ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
    ExifInterface.TAG_GPS_DEST_LONGITUDE, ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
    ExifInterface.TAG_GPS_DEST_BEARING, ExifInterface.TAG_GPS_DEST_BEARING_REF,
    ExifInterface.TAG_GPS_DEST_DISTANCE, ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
    ExifInterface.TAG_GPS_SATELLITES, ExifInterface.TAG_GPS_STATUS, ExifInterface.TAG_GPS_MEASURE_MODE,
    ExifInterface.TAG_GPS_DOP, ExifInterface.TAG_GPS_MAP_DATUM, ExifInterface.TAG_GPS_DIFFERENTIAL, ExifInterface.TAG_GPS_VERSION_ID
)
