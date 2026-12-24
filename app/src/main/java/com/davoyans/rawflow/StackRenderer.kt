package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A normalized rectangle from the reference image. Its inside always comes from that image. */
data class ProtectedRegion(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init { require(left in 0f..1f && right in 0f..1f && top in 0f..1f && bottom in 0f..1f && left < right && top < bottom) }
    fun strengthAt(x: Int, y: Int, width: Int, height: Int): Float {
        val nx = (x + .5f) / width; val ny = (y + .5f) / height
        val outsideX = max(max(left - nx, nx - right), 0f)
        val outsideY = max(max(top - ny, ny - bottom), 0f)
        return (max(outsideX, outsideY) / .015f).coerceIn(0f, 1f)
    }
}

/** Bounded-memory reads from the upright image, handling all eight EXIF orientations. */
internal class UprightJpeg(path: String) : java.io.Closeable {
    private val orientation = ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    private val decoder = BitmapRegionDecoder.newInstance(path, false)
    private val rawWidth = decoder.width
    private val rawHeight = decoder.height
    private val rotated = orientation in 5..8
    val width = if (rotated) rawHeight else rawWidth
    val height = if (rotated) rawWidth else rawHeight

    private fun rawX(x: Int, y: Int): Int = when (orientation) {
        2, 3 -> rawWidth - 1 - x
        5, 6 -> y
        7, 8 -> rawWidth - 1 - y
        else -> x
    }
    private fun rawY(x: Int, y: Int): Int = when (orientation) {
        3, 4 -> rawHeight - 1 - y
        5, 8 -> x
        6, 7 -> rawHeight - 1 - x
        else -> y
    }

    fun tile(x: Int, y: Int, w: Int, h: Int, dx: Int = 0, dy: Int = 0): IntArray {
        val result = IntArray(w * h)
        val left = max(0, x + dx); val top = max(0, y + dy)
        val right = min(width, x + dx + w); val bottom = min(height, y + dy + h)
        if (right <= left || bottom <= top) return result
        val corners = listOf(left to top, right - 1 to top, left to bottom - 1, right - 1 to bottom - 1)
        val cropMinX = corners.minOf { rawX(it.first, it.second) }; val cropMinY = corners.minOf { rawY(it.first, it.second) }
        val cropMaxX = corners.maxOf { rawX(it.first, it.second) }; val cropMaxY = corners.maxOf { rawY(it.first, it.second) }
        // JPEG chroma interpolation needs neighboring MCU blocks. Decode extra context
        // and align the region to 16-pixel boundaries, then take only the requested tile.
        val minX = ((cropMinX - 32).coerceAtLeast(0) / 16) * 16
        val minY = ((cropMinY - 32).coerceAtLeast(0) / 16) * 16
        val maxX = min(rawWidth, ((cropMaxX + 1 + 32 + 15) / 16) * 16)
        val maxY = min(rawHeight, ((cropMaxY + 1 + 32 + 15) / 16) * 16)
        val rect = Rect(minX, minY, maxX, maxY)
        val region = decoder.decodeRegion(rect, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: error("Could not decode JPEG region")
        try {
            val pixels = IntArray(region.width * region.height)
            region.getPixels(pixels, 0, region.width, 0, 0, region.width, region.height)
            for (uy in top until bottom) for (ux in left until right) {
                val source = (rawY(ux, uy) - minY) * region.width + rawX(ux, uy) - minX
                val destination = (uy - (y + dy)) * w + ux - (x + dx)
                result[destination] = pixels[source]
            }
        } finally { region.recycle() }
        return result
    }
    override fun close() { decoder.recycle() }
}

/** Refine the preview alignment on separate full-resolution patches to avoid a coarse-pixel offset. */
internal fun refineStackOffset(reference: UprightJpeg, other: UprightJpeg, approximateX: Int, approximateY: Int): Pair<Int, Int>? {
    val margin = max(kotlin.math.abs(approximateX), kotlin.math.abs(approximateY)) + 16
    val side = min(256, min(reference.width - 2 * margin, reference.height - 2 * margin))
    if (side < 48) return null
    val rangeX = reference.width - side - 2 * margin
    val rangeY = reference.height - side - 2 * margin
    if (rangeX < 0 || rangeY < 0) return null
    val positions = listOf(.15f to .15f, .85f to .15f, .5f to .5f, .15f to .85f, .85f to .85f)
    val matches = mutableListOf<StackAlignment>()
    fun gray(colors: IntArray) = FloatArray(colors.size) { i ->
        val c = colors[i]
        (.2126f * (c ushr 16 and 255) + .7152f * (c ushr 8 and 255) + .0722f * (c and 255)) / 255f
    }
    for ((fx, fy) in positions) {
        val x = margin + (rangeX * fx).roundToInt(); val y = margin + (rangeY * fy).roundToInt()
        val before = reference.tile(x, y, side, side)
        val candidate = other.tile(x, y, side, side, approximateX, approximateY)
        val match = alignStackFrames(gray(before), gray(candidate), side, side, maxShift = 12, stride = 4)
        if (match != null && match.score >= .55) matches += match
    }
    if (matches.isEmpty()) return null
    val xs = matches.map { it.dx }.sorted(); val ys = matches.map { it.dy }.sorted()
    val medianX = xs[xs.size / 2]; val medianY = ys[ys.size / 2]
    if (matches.size > 1 && matches.count { kotlin.math.abs(it.dx - medianX) <= 2 && kotlin.math.abs(it.dy - medianY) <= 2 } * 2 < matches.size) return null
    return approximateX + medianX to approximateY + medianY
}

private data class StackPreview(val width: Int, val height: Int, val pixels: IntArray, val gray: FloatArray)
private fun preview(path: String): StackPreview {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
        require(info.colorSpace?.isSrgb != false) { "Wide-color photo stacks are not supported yet" }
        val (w, h) = targetDimensions(info.size.width, info.size.height, 320)
        decoder.setTargetSize(w, h)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    try {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val gray = FloatArray(pixels.size) { i ->
            val c = pixels[i]
            (.2126f * (c ushr 16 and 255) + .7152f * (c ushr 8 and 255) + .0722f * (c and 255)) / 255f
        }
        return StackPreview(bitmap.width, bitmap.height, pixels, gray)
    } finally { bitmap.recycle() }
}

private data class AlignedSource(val reader: UprightJpeg, val dx: Int, val dy: Int, val exposure: Double)

class StackRenderer {
    /** Only explicitly selected, same-scene JPEGs are merged; never writes to the input paths. */
    suspend fun render(base: Photo, others: List<Photo>, destination: File, strength: Int,
                       protect: ProtectedRegion? = null, keepGps: Boolean = false, checkpoint: suspend (Int) -> Unit) {
        require(others.isNotEmpty() && others.size <= 4) { "Choose between two and five photos" }
        require((listOf(base) + others).all { it.mime == "image/jpeg" && File(it.path).isFile }) { "Only available JPEG originals are supported" }
        require((listOf(base) + others).map { it.id }.distinct().size == others.size + 1) { "Choose different photos" }
        val sourceFiles = (listOf(base) + others).map { File(it.path).canonicalPath }
        require(destination.canonicalPath !in sourceFiles) { "The output must not overwrite an original" }
        if (strength <= 0) {
            ImageProcessor().process(base.copy(style = "Original", strength = 0), destination, keepGps = keepGps, checkpoint = checkpoint)
            return
        }
        val opened = mutableListOf<UprightJpeg>()
        try {
            val reference = UprightJpeg(base.path).also { opened += it }
            val pixels = reference.width.toLong() * reference.height
            val runtime = Runtime.getRuntime()
            fun availableHeap() = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
            val reserve = max(24L * 1024 * 1024, runtime.maxMemory() / 8)
            val required = pixels * 4 + reserve
            var freeHeap = availableHeap()
            if (required >= freeHeap) {
                // Prior previews and other completed jobs may leave reclaimable buffers.
                runtime.gc()
                freeHeap = availableHeap()
            }
            require(pixels <= Int.MAX_VALUE && required < freeHeap) {
                "Not enough memory to merge these photos at full resolution (${required / 1048576} MB needed, ${freeHeap / 1048576} MB available)"
            }
            val refPreview = preview(base.path)
            val sources = mutableListOf<AlignedSource>()
            for ((index, photo) in others.withIndex()) {
                checkpoint(3 + 12 * index / others.size)
                val reader = UprightJpeg(photo.path).also { opened += it }
                require(reader.width == reference.width && reader.height == reference.height) { "Photos must have the same dimensions and orientation" }
                val otherPreview = preview(photo.path)
                require(otherPreview.width == refPreview.width && otherPreview.height == refPreview.height) { "Photos must show the same scene" }
                val limit = (min(refPreview.width, refPreview.height) / 20).coerceIn(1, 20)
                val alignment = alignStackFrames(refPreview.gray, otherPreview.gray, refPreview.width, refPreview.height, limit, stride = 3)
                    ?: error("Could not align a photo: the scene has too little detail")
                require(alignment.score >= .65) { "Photos do not align well enough; use shots of the same scene" }
                val refSamples = ArrayList<Int>(); val otherSamples = ArrayList<Int>()
                for (y in limit until refPreview.height - limit step 3) for (x in limit until refPreview.width - limit step 3) {
                    refSamples += refPreview.pixels[y * refPreview.width + x]
                    otherSamples += otherPreview.pixels[(y + alignment.dy) * refPreview.width + x + alignment.dx]
                }
                val exposure = stackExposure(refSamples.toIntArray(), otherSamples.toIntArray())
                    ?: error("Could not estimate exposure; choose clearer photos of the same scene")
                val approximateX = (alignment.dx.toDouble() * reference.width / refPreview.width).roundToInt()
                val approximateY = (alignment.dy.toDouble() * reference.height / refPreview.height).roundToInt()
                val (dx, dy) = refineStackOffset(reference, reader, approximateX, approximateY)
                    ?: error("Photos could not be aligned at full resolution; try steadier shots")
                sources += AlignedSource(reader, dx, dy, exposure)
            }
            checkpoint(18)
            val result = try { Bitmap.createBitmap(reference.width, reference.height, Bitmap.Config.ARGB_8888) }
            catch (_: OutOfMemoryError) { throw IllegalStateException("Not enough memory to merge these photos at full resolution") }
            try {
                val tileSize = 256
                val candidateColors = IntArray(sources.size)
                val exposures = DoubleArray(sources.size) { sources[it].exposure }
                val totalRows = (reference.height + tileSize - 1) / tileSize
                var completed = 0
                for (y in 0 until reference.height step tileSize) {
                    checkpoint(18 + 62 * completed / totalRows)
                    val height = min(tileSize, reference.height - y)
                    for (x in 0 until reference.width step tileSize) {
                        val width = min(tileSize, reference.width - x)
                        val basePixels = reference.tile(x, y, width, height)
                        val candidates = sources.map { it.reader.tile(x, y, width, height, it.dx, it.dy) }
                        for (i in basePixels.indices) {
                            for (j in candidates.indices) candidateColors[j] = candidates[j][i]
                            val localStrength = strength.coerceIn(0, 100) / 100f *
                                (protect?.strengthAt(x + i % width, y + i / width, reference.width, reference.height) ?: 1f)
                            basePixels[i] = fuseStackPixel(basePixels[i], candidateColors, exposures, localStrength)
                        }
                        result.setPixels(basePixels, 0, width, x, y, width, height)
                    }
                    completed++
                }
                checkpoint(82)
                destination.outputStream().use { out ->
                    check(result.compress(Bitmap.CompressFormat.JPEG, 95, out)) { "Could not encode stacked photo" }
                    out.fd.sync()
                }
                val sourceExif = ExifInterface(base.path); val outputExif = ExifInterface(destination.path)
                for (tag in SAFE_EXIF_TAGS) sourceExif.getAttribute(tag)?.let { outputExif.setAttribute(tag, it) }
                if (keepGps) for (tag in GPS_EXIF_TAGS) sourceExif.getAttribute(tag)?.let { outputExif.setAttribute(tag, it) }
                outputExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                outputExif.saveAttributes()
                checkpoint(90)
            } finally { result.recycle() }
        } finally { opened.asReversed().forEach { it.close() } }
    }
}
