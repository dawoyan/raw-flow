package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.PointF
import android.media.FaceDetector
import kotlin.math.roundToInt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A coarse, on-device face location. It is not an identity or landmark match. */
internal data class OfflineFace(val x: Float, val y: Float, val eyeDistance: Float, val confidence: Float)

internal fun offlineFaces(bitmap: Bitmap): List<OfflineFace> {
    if (bitmap.width < 32 || bitmap.height < 32) return emptyList()
    val even = if (bitmap.width % 2 == 0) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width - 1, bitmap.height)
    val rgb = even.copy(Bitmap.Config.RGB_565, false)
    try {
        val faces = arrayOfNulls<FaceDetector.Face>(8)
        val count = FaceDetector(rgb.width, rgb.height, faces.size).findFaces(rgb, faces)
        return faces.take(count).filterNotNull().map {
            val midpoint = PointF(); it.getMidPoint(midpoint)
            OfflineFace(midpoint.x, midpoint.y, it.eyesDistance(), it.confidence())
        }.sortedByDescending { it.eyeDistance }
    } finally { rgb.recycle(); if (even !== bitmap) even.recycle() }
}

internal fun offlineFace(bitmap: Bitmap): OfflineFace? = offlineFaces(bitmap).firstOrNull()

/**
 * Experimental reference detail transfer. The reference is not pasted: only a small,
 * bounded luminance residual is mixed into an elliptical target-face region. Eye
 * midpoint alignment is coarse, so it cannot guarantee pose or identity preservation.
 * Call off the UI thread. Returns a new bitmap, leaving both inputs untouched.
 */
internal fun referenceFaceDetail(target: Bitmap, reference: Bitmap, t: OfflineFace, r: OfflineFace): Bitmap {
    require(t.eyeDistance >= 8f && r.eyeDistance >= 8f)
    val result = target.copy(Bitmap.Config.ARGB_8888, true)
    val w = target.width; val h = target.height
    val x0 = max(0, (t.x - t.eyeDistance * 1.15f).toInt())
    val x1 = min(w, (t.x + t.eyeDistance * 1.15f).toInt() + 1)
    val y0 = max(0, (t.y - t.eyeDistance * .75f).toInt())
    val y1 = min(h, (t.y + t.eyeDistance * 1.65f).toInt() + 1)
    if (x1 <= x0 || y1 <= y0) return result
    val referenceSmallWidth = max(1, (reference.width * t.eyeDistance / r.eyeDistance).toInt())
    val referenceSmallHeight = max(1, (reference.height * t.eyeDistance / r.eyeDistance).toInt())
    require(referenceSmallWidth.toLong() * referenceSmallHeight <= 12_000_000L) { "The selected reference face is too small for this photo. Choose a closer reference." }
    val small = Bitmap.createScaledBitmap(reference, referenceSmallWidth, referenceSmallHeight, true)
    try {
        val ref = IntArray(small.width * small.height); small.getPixels(ref, 0, small.width, 0, 0, small.width, small.height)
        val src = IntArray((x1 - x0) * (y1 - y0)); target.getPixels(src, 0, x1 - x0, x0, y0, x1 - x0, y1 - y0)
        fun lum(c: Int): Float = ((c shr 16 and 255) * .2126f + (c shr 8 and 255) * .7152f + (c and 255) * .0722f)
        fun sample(x: Int, y: Int): Float = lum(ref[y.coerceIn(0, small.height - 1) * small.width + x.coerceIn(0, small.width - 1)])
        val scaleX = small.width.toFloat() / reference.width; val scaleY = small.height.toFloat() / reference.height
        for (y in y0 until y1) for (x in x0 until x1) {
            val nx = (x - t.x) / (t.eyeDistance * 1.15f); val ny = (y - (t.y + t.eyeDistance * .4f)) / (t.eyeDistance * 1.15f)
            val distance = sqrt(nx * nx + ny * ny)
            val mask = ((1f - distance) / .35f).coerceIn(0f, 1f)
            if (mask <= 0f) continue
            val rx = (r.x * scaleX + (x - t.x)).toInt(); val ry = (r.y * scaleY + (y - t.y)).toInt()
            if (rx < 1 || ry < 1 || rx >= small.width - 1 || ry >= small.height - 1) continue
            val detail = sample(rx, ry) - (sample(rx - 1, ry) + sample(rx + 1, ry) + sample(rx, ry - 1) + sample(rx, ry + 1)) / 4f
            val delta = (detail * .30f).coerceIn(-5f, 5f) * mask
            val i = (y - y0) * (x1 - x0) + x - x0; val p = src[i]
            fun adjusted(shift: Int) = ((p shr shift and 255) + delta).roundToInt().coerceIn(0, 255)
            src[i] = (p and -0x1000000) or (adjusted(16) shl 16) or (adjusted(8) shl 8) or adjusted(0)
        }
        result.setPixels(src, 0, x1 - x0, x0, y0, x1 - x0, y1 - y0)
    } finally { if (small !== reference) small.recycle() }
    return result
}
