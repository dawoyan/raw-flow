package com.davoyans.rawflow

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

internal enum class GrayPointError { TOO_DARK, CLIPPED, TOO_COLORED }
internal data class GrayPointResult(val whiteBalance: WhiteBalance? = null, val error: GrayPointError? = null)

/** Measure a 5x5 patch from an unedited sRGB preview. Edge patches are shifted inside the image. */
internal fun grayPoint(pixels: IntArray, width: Int, height: Int, x: Int, y: Int): GrayPointResult {
    require(width >= 5 && height >= 5 && pixels.size == width * height && x in 0 until width && y in 0 until height)
    val left = (x - 2).coerceIn(0, width - 5)
    val top = (y - 2).coerceIn(0, height - 5)
    var r = 0.0; var g = 0.0; var b = 0.0
    var clipped = 0
    for (yy in top until top + 5) for (xx in left until left + 5) {
        val pixel = pixels[yy * width + xx]
        val red = pixel ushr 16 and 255; val green = pixel ushr 8 and 255; val blue = pixel and 255
        if (max(red, max(green, blue)) >= 250) clipped++
        r += red; g += green; b += blue
    }
    r /= 25 * 255.0; g /= 25 * 255.0; b /= 25 * 255.0
    if (clipped > 0) return GrayPointResult(error = GrayPointError.CLIPPED)
    val high = max(r, max(g, b)); val low = min(r, min(g, b))
    if (high < .08 || low < .025) return GrayPointResult(error = GrayPointError.TOO_DARK)
    if (low / high < .65) return GrayPointResult(error = GrayPointError.TOO_COLORED)
    fun linear(value: Double) = if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
    val lr = linear(r); val lg = linear(g); val lb = linear(b)
    return GrayPointResult(whiteBalance = WhiteBalance((lg / lr).toFloat().coerceIn(.25f, 4f), 1f, (lg / lb).toFloat().coerceIn(.25f, 4f)))
}
