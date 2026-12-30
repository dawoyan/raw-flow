package com.davoyans.rawflow

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Measurements on a pre-resized grayscale crop. Thresholds must be calibrated on real photos. */
internal data class QualityGradient(
    val energy: Double,
    val noiseEstimate: Double,
    val directionAnisotropy: Double,
)

/**
 * Sobel gradient energy and structure-tensor anisotropy. The caller must resize all
 * comparable crops to the same dimensions before calling. A robust high-frequency
 * estimate is exposed separately; it is not assumed to be an ISO-independent
 * measure of sensor noise, and no reject decision is made here.
 */
internal fun qualityGradient(gray: FloatArray, width: Int, height: Int): QualityGradient {
    require(width >= 3 && height >= 3 && gray.size == width * height)
    val residuals = DoubleArray((width - 2) * (height - 2))
    var xx = 0.0; var yy = 0.0; var xy = 0.0; var n = 0
    for (y in 1 until height - 1) for (x in 1 until width - 1) {
        val i = y * width + x
        val gx = (-gray[i - width - 1] + gray[i - width + 1] - 2 * gray[i - 1] + 2 * gray[i + 1] - gray[i + width - 1] + gray[i + width + 1]) / 8.0
        val gy = (-gray[i - width - 1] - 2 * gray[i - width] - gray[i - width + 1] + gray[i + width - 1] + 2 * gray[i + width] + gray[i + width + 1]) / 8.0
        xx += gx * gx; yy += gy * gy; xy += gx * gy
        residuals[n++] = abs(gray[i] - (gray[i - 1] + gray[i + 1] + gray[i - width] + gray[i + width]) / 4.0)
    }
    residuals.sort()
    val median = if (n % 2 == 0) (residuals[n / 2 - 1] + residuals[n / 2]) / 2 else residuals[n / 2]
    val total = xx + yy
    val anisotropy = if (total <= 1e-12) 0.0 else sqrt((xx - yy) * (xx - yy) + 4 * xy * xy) / total
    return QualityGradient(total / n, median / 0.754, anisotropy.coerceIn(0.0, 1.0))
}
