package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** Centered, aspect-preserving crop and rotation that never exposes empty corners. */
internal fun cropSize(width: Int, height: Int, crop: Int, straighten: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val radians = Math.toRadians(straighten.coerceIn(-100, 100) * 0.15)
    val c = abs(cos(radians)); val s = abs(sin(radians))
    val fraction = 1.0 - crop.coerceIn(0, 80) / 100.0
    val scale = minOf(fraction, width / (width * c + height * s), height / (height * c + width * s))
    return floor(width * scale).toInt().coerceAtLeast(1) to floor(height * scale).toInt().coerceAtLeast(1)
}

/** Crop edges are measured in the centered, rotated output coordinate system. */
internal data class CropFrame(val left: Int, val top: Int, val width: Int, val height: Int, val baseWidth: Int, val baseHeight: Int)

internal fun cropFrame(width: Int, height: Int, edits: Edits): CropFrame {
    val (w, h) = cropSize(width, height, edits.crop, edits.straighten)
    val e = edits.cropEdges
    val left = w * e.left / 100; val top = h * e.top / 100
    val right = w - w * e.right / 100; val bottom = h - h * e.bottom / 100
    return CropFrame(left, top, (right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1), w, h)
}

/** Uses the same transform for preview and output; the source bitmap is never modified. */
internal fun applyGeometry(source: Bitmap, edits: Edits): Bitmap {
    if (edits.crop == 0 && edits.straighten == 0 && edits.cropEdges == CropEdges()) return source
    val frame = cropFrame(source.width, source.height, edits)
    val result = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.translate(frame.baseWidth / 2f - frame.left, frame.baseHeight / 2f - frame.top)
    canvas.rotate(edits.straighten.coerceIn(-100, 100) * 0.15f)
    canvas.drawBitmap(source, -source.width / 2f, -source.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
    return result
}

/** Convert a rectangle drawn on the transformed preview back to original image coordinates. */
internal fun markToOriginal(box: FloatArray, width: Int, height: Int, edits: Edits): FloatArray {
    require(box.size == 4)
    val points = listOf(box[0] to box[1], box[2] to box[1], box[0] to box[3], box[2] to box[3]).map { (x, y) -> pointToOriginal(x, y, width, height, edits) }
    return floatArrayOf(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first }, points.maxOf { it.second })
}

internal fun pointToOriginal(x: Float, y: Float, width: Int, height: Int, edits: Edits): Pair<Float, Float> {
    val frame = cropFrame(width, height, edits)
    val angle = Math.toRadians(-edits.straighten.coerceIn(-100, 100) * 0.15)
    val dx = x * frame.width + frame.left - frame.baseWidth / 2.0
    val dy = y * frame.height + frame.top - frame.baseHeight / 2.0
    return ((dx * cos(angle) - dy * sin(angle)) / width + .5).toFloat().coerceIn(0f, 1f) to
        ((dx * sin(angle) + dy * cos(angle)) / height + .5).toFloat().coerceIn(0f, 1f)
}

internal fun pointFromOriginal(x: Float, y: Float, width: Int, height: Int, edits: Edits): Pair<Float, Float> {
    val frame = cropFrame(width, height, edits)
    val angle = Math.toRadians(edits.straighten.coerceIn(-100, 100) * 0.15)
    val dx = (x - .5) * width; val dy = (y - .5) * height
    return ((dx * cos(angle) - dy * sin(angle) + frame.baseWidth / 2.0 - frame.left) / frame.width).toFloat() to
        ((dx * sin(angle) + dy * cos(angle) + frame.baseHeight / 2.0 - frame.top) / frame.height).toFloat()
}
