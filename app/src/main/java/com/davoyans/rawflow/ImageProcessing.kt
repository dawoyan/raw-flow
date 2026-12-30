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
    suspend fun process(photo: Photo, output: File, keepGps: Boolean = false, learning: LocalLearning? = null, metadata: File? = null, checkpoint: suspend (Int) -> Unit): ProcessedImage {
        checkpoint(5)
        val file = File(photo.path)
        require(file.isFile) { "Original private copy is missing" }
        if ((file.parentFile?.usableSpace ?: 0L) < STORAGE_RESERVE) throw StorageFull()
        require(file.canonicalPath != output.canonicalPath) { "Output must differ from the original" }
        val manual = photo.edits.takeIf { it.isNotEmpty() }?.let(Edits::decode)
        if (photo.mime == "image/jpeg" && (manual?.isZero ?: (Style.from(photo.style) == Style.Original || photo.strength <= 0))) {
            return copyZeroEditJpeg(metadata?.takeIf { detectEncodedType(it) == "image/jpeg" } ?: file, output, keepGps, checkpoint)
        }
        // Photos edited by hand keep their full size as far as memory allows; automatic exports follow the size setting.
        val heap = Runtime.getRuntime().maxMemory()
        val budget = if (manual != null) (heap / 8).coerceIn(4_000_000L, 52_000_000L) else (heap / 12).coerceIn(2_000_000L, 24_000_000L)
        val bitmap = try { boundedBitmap(ImageDecoder.createSource(file), if (manual != null) 16_384 else photo.maxEdge.coerceIn(1024, 6144), true, budget) }
            catch (e: OutOfMemoryError) { throw IllegalStateException("Not enough memory for this photo", e) }
        try {
            // Never swap an original for a smaller picture.
            if (photo.replaces.isNotEmpty() && photo.width > 0) check(bitmap.width.toLong() * bitmap.height >= photo.width.toLong() * photo.height * 99 / 100) {
                "This photo is too large to replace at full size. Save a copy instead."
            }
            DebugLog.add("export", "photo ${photo.id} decoded ${bitmap.width}x${bitmap.height} of ${photo.width}x${photo.height}")
            checkpoint(12)
            val layers = analyzePhoto(bitmap, faceMarks(photo.edits), faceExclusions(photo.edits), (manual ?: Edits()).suppressed, manualEyeRegions(manual ?: Edits()), manualFaceRegions(manual ?: Edits()))
            checkpoint(28)
            val scene = layers.scene
            val style = Style.from(photo.style)
            // Hand-set sliders are applied exactly. Only automatic looks follow the strength setting and learning.
            val effectiveStrength = if (manual != null) 100 else
                learning?.strength(photo.style, scene.mean.toDouble(), photo.strength) ?: photo.strength.coerceIn(0, 100)
            val edits = manual ?: autoEdits(style, scene).scaled(effectiveStrength).let { learning?.applySpecific(photo.style, scene.mean.toDouble(), it) ?: it }
            DebugLog.add("export", "style ${photo.style}, strength $effectiveStrength, ${if (manual != null) "by hand" else "automatic"}: ${edits.encode().ifEmpty { "no change" }}")
            checkpoint(30)
            val blemishes = if (edits[Tool.Blemish] > 0) BlemishProcessing.analyze(photo, photo.edits, edits) else emptyList()
            if (!edits.isZero) PhotoRenderer(layers, edits, bitmap.width, bitmap.height, blemishes).render(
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
            carryMetadata(metadata ?: file, output, outputWidth, outputHeight, keepGps, photo.capturedAt)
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

/** Gives an edited JPEG everything the original says about itself, and the capture time even if only the gallery knew it. */
internal fun carryMetadata(source: File, output: File, width: Int, height: Int, keepGps: Boolean, capturedAt: Long) {
    val jpeg = detectEncodedType(source) == "image/jpeg"
    val done = PhotoMetadata.transfer(source, if (jpeg) null else heifExif(source), output, width, height, keepGps)
    DebugLog.add("metadata", if (done) "copied whole" else "no complete block, copying single fields")
    val sourceExif = runCatching { ExifInterface(source.path) }.getOrNull()
    val outputExif = ExifInterface(output.path)
    var changed = false
    if (!done && sourceExif != null) {
        // The block could not be carried over whole: copy every field that can be read.
        for (tag in ALL_EXIF_TAGS + if (keepGps) GPS_EXIF_TAGS else emptyList()) sourceExif.getAttribute(tag)?.let { outputExif.setAttribute(tag, it); changed = true }
        if (changed) outputExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
    }
    if (capturedAt > 0 && outputExif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) == null) {
        val time = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(capturedAt))
        outputExif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, time)
        if (outputExif.getAttribute(ExifInterface.TAG_DATETIME) == null) outputExif.setAttribute(ExifInterface.TAG_DATETIME, time)
        changed = true
    }
    if (changed) outputExif.saveAttributes()
}

private fun heifExif(file: File): ByteArray? = runCatching {
    val reader = android.media.MediaMetadataRetriever()
    try {
        reader.setDataSource(file.path)
        val offset = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_EXIF_OFFSET)?.toLongOrNull() ?: return null
        val length = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_EXIF_LENGTH)?.toIntOrNull() ?: return null
        if (length !in 16..1_000_000) return null
        java.io.RandomAccessFile(file, "r").use { it.seek(offset); ByteArray(length).also(it::readFully) }
    } finally { reader.release() }
}.getOrNull()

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

/** Used only when the Exif block cannot be copied as a whole. */
internal val ALL_EXIF_TAGS = SAFE_EXIF_TAGS + listOf(
    ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT, ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_SOFTWARE, ExifInterface.TAG_USER_COMMENT,
    ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL, ExifInterface.TAG_LENS_SPECIFICATION, ExifInterface.TAG_LENS_SERIAL_NUMBER,
    ExifInterface.TAG_BODY_SERIAL_NUMBER, ExifInterface.TAG_CAMERA_OWNER_NAME, ExifInterface.TAG_APERTURE_VALUE, ExifInterface.TAG_MAX_APERTURE_VALUE,
    ExifInterface.TAG_SHUTTER_SPEED_VALUE, ExifInterface.TAG_BRIGHTNESS_VALUE, ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_EXPOSURE_MODE,
    ExifInterface.TAG_EXPOSURE_PROGRAM, ExifInterface.TAG_METERING_MODE, ExifInterface.TAG_LIGHT_SOURCE, ExifInterface.TAG_SCENE_CAPTURE_TYPE,
    ExifInterface.TAG_SENSING_METHOD, ExifInterface.TAG_DIGITAL_ZOOM_RATIO, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_SUBJECT_DISTANCE,
    ExifInterface.TAG_CONTRAST, ExifInterface.TAG_SATURATION, ExifInterface.TAG_SHARPNESS, ExifInterface.TAG_GAIN_CONTROL,
    ExifInterface.TAG_X_RESOLUTION, ExifInterface.TAG_Y_RESOLUTION, ExifInterface.TAG_RESOLUTION_UNIT, ExifInterface.TAG_IMAGE_UNIQUE_ID, ExifInterface.TAG_XMP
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
