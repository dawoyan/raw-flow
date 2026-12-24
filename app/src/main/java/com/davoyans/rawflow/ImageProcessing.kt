package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.*

enum class Style { Natural, Bright, Vivid, Portrait, Mono, Original;
    companion object {
        fun from(value: String) = entries.firstOrNull { it.name == value } ?: Natural
    }
}

data class ImageStats(val mean: Double, val low: Int, val high: Int, val clippedShadows: Double, val clippedHighlights: Double)
data class Tone(val lift: Double, val contrast: Double, val saturation: Double, val mono: Boolean = false, val warmth: Double = 0.0)

fun analyzeHistogram(histogram: IntArray): ImageStats {
    require(histogram.size == 256 && histogram.all { it >= 0 })
    val total = histogram.sumOf { it.toLong() }
    require(total > 0)
    fun percentile(p: Double): Int {
        var cumulative = 0L
        val target = ceil(total * p).toLong().coerceAtLeast(1)
        for (i in histogram.indices) {
            cumulative += histogram[i]
            if (cumulative >= target) return i
        }
        return 255
    }
    return ImageStats(
        mean = histogram.indices.sumOf { it.toLong() * histogram[it] }.toDouble() / total,
        low = percentile(0.02),
        high = percentile(0.98),
        clippedShadows = histogram.take(5).sumOf { it.toLong() }.toDouble() / total,
        clippedHighlights = histogram.takeLast(5).sumOf { it.toLong() }.toDouble() / total
    )
}

fun toneFor(stats: ImageStats, style: Style): Tone {
    if (style == Style.Original) return Tone(0.0, 1.0, 1.0)
    if (style == Style.Natural && stats.mean in 90.0..160.0 && stats.high - stats.low >= 90 &&
        stats.clippedShadows <= 0.01 && stats.clippedHighlights <= 0.01) return Tone(0.0, 1.0, 1.0)
    // Bounded, scene-aware corrections. Avoid hard histogram stretching or forcing
    // a naturally high-key/low-key photograph to middle gray.
    val lift = ((125.0 - stats.mean) * 0.0025).coerceIn(-0.11, 0.16)
    val range = stats.high - stats.low
    val contrast = if (range < 24) 1.0 else (1.0 + (180 - range) * 0.0008).coerceIn(0.96, 1.12)
    return when (style) {
        Style.Natural -> Tone(lift, contrast, 1.0)
        Style.Bright -> Tone((lift + 0.045).coerceAtMost(0.16), contrast, 1.02)
        Style.Vivid -> Tone(lift, (contrast + 0.04).coerceAtMost(1.15), 1.20)
        Style.Portrait -> Tone(lift + 0.025, (contrast - 0.04).coerceAtLeast(0.94), 0.98, warmth = 0.008)
        Style.Mono -> Tone(lift, contrast, 0.0, mono = true)
        Style.Original -> Tone(0.0, 1.0, 1.0)
    }
}

fun correctedPixel(pixel: Int, tone: Tone, x: Int = 0, y: Int = 0): Int {
    fun toLinear(c: Double): Double = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    fun toSrgb(c: Double): Double = if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - 0.055
    val exposure = 2.0.pow(tone.lift * 2.0)
    val r = toLinear((pixel ushr 16 and 255) / 255.0) * exposure * (1.0 + tone.warmth)
    val g = toLinear((pixel ushr 8 and 255) / 255.0) * exposure
    val b = toLinear((pixel and 255) / 255.0) * exposure * (1.0 - tone.warmth)
    val l = 0.2126 * r + 0.7152 * g + 0.0722 * b
    val target = (l + (tone.contrast - 1.0) * (l - 0.18) * 4.0 * l * (1.0 - l)).coerceIn(0.0, 1.0)
    val saturation = if (tone.mono) 0.0 else tone.saturation
    // Deterministic, zero-centered spatial dither. Preserve true black and white.
    val noise = (((x * 73 + y * 151) and 255) / 255.0 - 0.5) / 255.0
    fun channel(c: Double, original: Int): Int {
        val linear = (target + (c - l) * saturation).coerceIn(0.0, 1.0)
        val encoded = toSrgb(linear).coerceIn(0.0, 1.0)
        val value = ((encoded + if (linear > 0.0 && linear < 1.0) noise else 0.0).coerceIn(0.0, 1.0) * 255.0).roundToInt()
        return value.coerceIn(if (original > 0) 1 else 0, if (original < 255) 254 else 255)
    }
    return (0xff shl 24) or (channel(r, pixel ushr 16 and 255) shl 16) or (channel(g, pixel ushr 8 and 255) shl 8) or channel(b, pixel and 255)
}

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

data class ProcessedImage(val analysis: String)

class ImageProcessor {
    suspend fun process(photo: Photo, output: File, keepGps: Boolean = false, learning: LocalLearning? = null, checkpoint: suspend (Int) -> Unit): ProcessedImage {
        checkpoint(5)
        val file = File(photo.path)
        require(file.isFile) { "Original private copy is missing" }
        if ((file.parentFile?.usableSpace ?: 0L) < STORAGE_RESERVE) throw StorageFull()
        require(file.canonicalPath != output.canonicalPath) { "Output must differ from the original" }
        if (photo.mime == "image/jpeg" && (Style.from(photo.style) == Style.Original || photo.strength <= 0)) {
            return copyZeroEditJpeg(file, output, keepGps, checkpoint)
        }
        val budget = (Runtime.getRuntime().maxMemory() / 12).coerceIn(2_000_000L, 24_000_000L)
        val bitmap = boundedBitmap(ImageDecoder.createSource(file), photo.maxEdge.coerceIn(1024, 6144), true, budget)
        try {
            checkpoint(22)
            val histogram = IntArray(256)
            val row = IntArray(bitmap.width)
            val step = ceil(max(bitmap.width, bitmap.height) / 256.0).toInt().coerceAtLeast(1)
            for (y in 0 until bitmap.height step step) {
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                for (x in 0 until bitmap.width step step) {
                    val c = row[x]
                    val lum = (0.2126 * (c ushr 16 and 255) + 0.7152 * (c ushr 8 and 255) + 0.0722 * (c and 255)).roundToInt()
                    histogram[lum]++
                }
            }
            val stats = analyzeHistogram(histogram)
            val style = Style.from(photo.style)
            val baseTone = toneFor(stats, style)
            val effectiveStrength = learning?.strength(photo.style, stats.mean, photo.strength) ?: photo.strength.coerceIn(0, 100)
            val amount = effectiveStrength / 100.0
            val tone = baseTone.copy(lift = baseTone.lift * amount, contrast = 1.0 + (baseTone.contrast - 1.0) * amount,
                saturation = 1.0 + (baseTone.saturation - 1.0) * amount, warmth = baseTone.warmth * amount,
                mono = baseTone.mono && amount > 0.0)
            checkpoint(30)
            val corrected = style != Style.Original && photo.strength > 0 && tone != Tone(0.0, 1.0, 1.0)
            if (corrected) {
                val progressStep = (bitmap.height / 12).coerceAtLeast(1)
                for (y in 0 until bitmap.height) {
                    if (y % progressStep == 0) checkpoint(30 + 45 * y / bitmap.height)
                    bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                    for (x in row.indices) row[x] = correctedPixel(row[x], tone, x, y)
                    bitmap.setPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                }
            }
            checkpoint(80)
            output.outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "JPEG encoding failed" }
                it.fd.sync()
            }
            // Copy only the documented camera fields. Never copy GPS or opaque metadata.
            val sourceExif = ExifInterface(file.path)
            val outputExif = ExifInterface(output.path)
            for (tag in SAFE_EXIF_TAGS) sourceExif.getAttribute(tag)?.let { outputExif.setAttribute(tag, it) }
            if (keepGps) for (tag in GPS_EXIF_TAGS) sourceExif.getAttribute(tag)?.let { outputExif.setAttribute(tag, it) }
            outputExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            outputExif.saveAttributes()
            checkpoint(90)
            return ProcessedImage(listOf(
                stats.mean.roundToInt(), stats.low, stats.high,
                (stats.clippedShadows * 100).roundToInt(), (stats.clippedHighlights * 100).roundToInt(),
                bitmap.width, bitmap.height, if (corrected) 1 else 0, effectiveStrength
            ).joinToString(","))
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
