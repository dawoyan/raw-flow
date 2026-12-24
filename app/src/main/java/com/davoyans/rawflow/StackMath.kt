package com.davoyans.rawflow

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Integer translation maps a reference pixel to (x + dx, y + dy) in the other frame. */
data class StackAlignment(val dx: Int, val dy: Int, val score: Double)

/** Gradient correlation resists exposure changes better than matching raw brightness. */
fun alignStackFrames(reference: FloatArray, other: FloatArray, width: Int, height: Int,
                     maxShift: Int, stride: Int = 2): StackAlignment? {
    require(reference.size == width * height && other.size == reference.size && stride > 0 && maxShift >= 0)
    if (width < maxShift * 2 + 5 || height < maxShift * 2 + 5) return null
    val margin = maxShift + 1
    var best: StackAlignment? = null
    for (dy in -maxShift..maxShift) for (dx in -maxShift..maxShift) {
        var dot = 0.0; var refEnergy = 0.0; var otherEnergy = 0.0
        for (y in margin until height - margin step stride) for (x in margin until width - margin step stride) {
            val i = y * width + x
            val j = (y + dy) * width + x + dx
            val rx = reference[i + 1] - reference[i - 1]
            val ry = reference[i + width] - reference[i - width]
            val ox = other[j + 1] - other[j - 1]
            val oy = other[j + width] - other[j - width]
            dot += rx * ox + ry * oy
            refEnergy += rx * rx + ry * ry
            otherEnergy += ox * ox + oy * oy
        }
        if (refEnergy < 0.0001 || otherEnergy < 0.0001) continue
        val score = dot / sqrt(refEnergy * otherEnergy)
        if (best == null || score > best.score) best = StackAlignment(dx, dy, score)
    }
    return best
}

private val LINEAR = DoubleArray(256) { value ->
    val c = value / 255.0
    if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}
private val SRGB = IntArray(65536) { value ->
    val c = value / 65535.0
    ((if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1.0 / 2.4) - 0.055) * 255.0).roundToInt().coerceIn(0, 255)
}
private fun toSrgb(linear: Double): Int = SRGB[(linear.coerceIn(0.0, 1.0) * 65535.0).roundToInt()]

private fun luma(r: Double, g: Double, b: Double) = .2126 * r + .7152 * g + .0722 * b
fun stackLinearLuma(pixel: Int): Double = luma(LINEAR[pixel ushr 16 and 255], LINEAR[pixel ushr 8 and 255], LINEAR[pixel and 255])

/** Median relative exposure from aligned, unclipped midtones; null means insufficient evidence. */
fun stackExposure(reference: IntArray, other: IntArray): Double? {
    require(reference.size == other.size)
    val values = ArrayList<Double>()
    for (i in reference.indices) {
        val a = stackLinearLuma(reference[i]); val b = stackLinearLuma(other[i])
        if (a in 0.05..0.75 && b in 0.05..0.75) values.add(b / a)
    }
    if (values.size < 16) return null
    values.sort()
    return values[values.size / 2].takeIf { it in 0.125..8.0 }
}

/** Conservative per-pixel fusion in linear light. Disagreeing frames do not replace the reference. */
fun fuseStackPixel(reference: Int, others: IntArray, exposures: DoubleArray, strength: Float): Int {
    require(others.size == exposures.size)
    val amount = strength.coerceIn(0f, 1f).toDouble()
    if (amount == 0.0 || others.isEmpty()) return reference
    val r = LINEAR[reference ushr 16 and 255]; val g = LINEAR[reference ushr 8 and 255]; val b = LINEAR[reference and 255]
    val baseLuma = luma(r, g, b)
    var sumR = r; var sumG = g; var sumB = b; var weights = 1.0
    var canRecoverHighlights = false
    for (i in others.indices) {
        val exposure = exposures[i]
        if (exposure !in 0.125..8.0) continue
        val color = others[i]
        val rawR = LINEAR[color ushr 16 and 255]; val rawG = LINEAR[color ushr 8 and 255]; val rawB = LINEAR[color and 255]
        val rawLuma = luma(rawR, rawG, rawB)
        if (rawLuma < 0.012 || rawLuma > 0.93) continue
        val cr = rawR / exposure; val cg = rawG / exposure; val cb = rawB / exposure
        val adjustedLuma = luma(cr, cg, cb)
        val highlights = baseLuma > 0.90 && adjustedLuma > 0.85 && exposure < 0.9
        val delta = maxOf(abs(cr - r), abs(cg - g), abs(cb - b))
        if (!highlights && delta > 0.08 + baseLuma * 0.18) continue
        // Preserve the selected frame wherever motion or exposure disagreement is visible.
        if (highlights && abs(adjustedLuma.coerceAtMost(1.0) - baseLuma) > 0.15) continue
        val weight = (1.0 - abs(rawLuma - 0.35) * 1.4).coerceIn(0.0, 0.6) * amount
        sumR += cr * weight; sumG += cg * weight; sumB += cb * weight; weights += weight
        if (highlights && weight > 0.0) canRecoverHighlights = true
    }
    if (weights == 1.0) return reference
    val averageR = sumR / weights; val averageG = sumG / weights; val averageB = sumB / weights
    val neutral = luma(averageR, averageG, averageB)
    // A small bounded colour boost adds vibrancy without moving neutral grays.
    val saturation = 1.0 + 0.08 * amount
    val rr = neutral + (averageR - neutral) * saturation
    val gg = neutral + (averageG - neutral) * saturation
    val bb = neutral + (averageB - neutral) * saturation
    val mergedLuma = luma(rr, gg, bb)
    val compressed = if (canRecoverHighlights && mergedLuma > 0.70) 0.70 + 0.30 * (1.0 - exp(-(mergedLuma - 0.70) / 0.30)) else mergedLuma
    val scale = if (mergedLuma > 0.0) compressed / mergedLuma else 1.0
    return (reference and -0x1000000) or (toSrgb(rr * scale) shl 16) or (toSrgb(gg * scale) shl 8) or toSrgb(bb * scale)
}
