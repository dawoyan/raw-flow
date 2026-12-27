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

/** Uses the same transform for preview and output; the source bitmap is never modified. */
internal fun applyGeometry(source: Bitmap, edits: Edits): Bitmap {
    if (edits.crop == 0 && edits.straighten == 0) return source
    val (width, height) = cropSize(source.width, source.height, edits.crop, edits.straighten)
    val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.translate(width / 2f, height / 2f)
    canvas.rotate(edits.straighten.coerceIn(-100, 100) * 0.15f)
    canvas.drawBitmap(source, -source.width / 2f, -source.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
    return result
}

/** Convert a rectangle drawn on the transformed preview back to original image coordinates. */
internal fun markToOriginal(box: FloatArray, width: Int, height: Int, edits: Edits): FloatArray {
    require(box.size == 4)
    val (outWidth, outHeight) = cropSize(width, height, edits.crop, edits.straighten)
    val angle = Math.toRadians(-edits.straighten.coerceIn(-100, 100) * 0.15)
    val c = cos(angle); val s = sin(angle)
    val points = listOf(box[0] to box[1], box[2] to box[1], box[0] to box[3], box[2] to box[3]).map { (x, y) ->
        val dx = (x - 0.5) * outWidth; val dy = (y - 0.5) * outHeight
        ((dx * c - dy * s) / width + 0.5).toFloat().coerceIn(0f, 1f) to
            ((dx * s + dy * c) / height + 0.5).toFloat().coerceIn(0f, 1f)
    }
    return floatArrayOf(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first }, points.maxOf { it.second })
}
