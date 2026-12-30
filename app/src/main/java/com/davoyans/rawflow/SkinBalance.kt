package com.davoyans.rawflow

import kotlin.math.max
import kotlin.math.pow

internal fun skinBalance(rg: Float, bg: Float): WhiteBalance? {
    if (!rg.isFinite() || !bg.isFinite() || rg <= 0f || bg <= .88f) return null
    val blue = max(.82f, .88f / bg)
    val red = if (rg < 2.1f) blue.pow(-.4f) else 1f
    val scale = (.2126f * rg + .7152f + .0722f * bg) / (.2126f * rg * red + .7152f + .0722f * bg * blue)
    return WhiteBalance(red * scale, scale, blue * scale)
}

/** Median linear channel ratios in the central part of the largest face, excluding facial features. */
internal fun measureSkin(pixels: IntArray, w: Int, h: Int, faces: List<FaceShape>): Pair<Float, Float>? {
    val largest = faces.filter { it.oval.size >= 6 }.maxByOrNull { face ->
        val xs = face.oval.filterIndexed { i, _ -> i % 2 == 0 }; val ys = face.oval.filterIndexed { i, _ -> i % 2 == 1 }
        (xs.max() - xs.min()) * (ys.max() - ys.min())
    } ?: return null
    val xs = largest.oval.filterIndexed { i, _ -> i % 2 == 0 }; val ys = largest.oval.filterIndexed { i, _ -> i % 2 == 1 }
    val left = ((xs.min() + (xs.max() - xs.min()) * .25f) * w).toInt().coerceIn(0, w)
    val right = ((xs.min() + (xs.max() - xs.min()) * .75f) * w).toInt().coerceIn(0, w)
    val top = ((ys.min() + (ys.max() - ys.min()) * .25f) * h).toInt().coerceIn(0, h)
    val bottom = ((ys.min() + (ys.max() - ys.min()) * .8f) * h).toInt().coerceIn(0, h)
    if (left >= right || top >= bottom) return null
    val excluded = FloatArray(w * h)
    (largest.eyes + largest.brows + listOf(largest.mouth)).forEach { fillPolygon(it, w, h, excluded) }
    fun linear(v: Int): Float { val c = v / 255f; return if (c <= .04045f) c / 12.92f else ((c + .055f) / 1.055f).pow(2.4f) }
    val reds = ArrayList<Float>(); val blues = ArrayList<Float>()
    for (y in top until bottom) for (x in left until right) {
        val i = y * w + x; if (excluded[i] > 0f) continue
        val p = pixels[i]; val rr = p ushr 16 and 255; val gg = p ushr 8 and 255; val bb = p and 255
        if (max(rr, max(gg, bb)) >= 250) continue
        val r = linear(rr); val g = linear(gg); val b = linear(bb)
        if (g < .000001f || .2126f * r + .7152f * g + .0722f * b <= .01f || r <= 1.08f * g) continue
        reds.add(r / g); blues.add(b / g)
    }
    if (reds.size < 64 || reds.size * 5 < (right - left) * (bottom - top)) return null
    reds.sort(); blues.sort()
    return reds[reds.size / 2] to blues[blues.size / 2]
}
