package com.davoyans.rawflow

import kotlin.math.*

/** Tonal weights sampled by sqrt(luminance), retaining precision in deep shadows. */
internal object ToneCurves {
    private const val STEPS = 65536
    private fun rise(a: Double, b: Double, x: Double): Double { val t = ((x - a) / (b - a)).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
    private val weights = Array(8) { FloatArray(STEPS + 1) }
    init {
        for (i in 0..STEPS) {
            val l = (i.toDouble() / STEPS).pow(2)
            val x = log2(max(l, 2.0.pow(-12)))
            val e = log2(max(l, 2.0.pow(-14)))
            weights[0][i] = (1.7 * rise(-11.0, -5.2, x) * (1 - rise(-5.2, -.6, x))).toFloat()
            weights[1][i] = (-2 * (1 - rise(-5.5, -1.0, x))).toFloat()
            weights[2][i] = (.9 * rise(-4.0, -1.1, x) * (1 - .85 * rise(-1.1, .6, x))).toFloat()
            weights[3][i] = (-.375 * ln(1 + exp((x + 1.7) / .5))).toFloat()
            weights[4][i] = (.8 * rise(-6.0, -.8, e)).toFloat()
            weights[5][i] = (-.7 * rise(-6.0, -.8, e)).toFloat()
            weights[6][i] = (1.6 * rise(-13.0, -8.0, e) * (1 - rise(-7.5, -2.5, e))).toFloat()
            weights[7][i] = (-3 * (1 - rise(-8.5, -2.5, e))).toFloat()
        }
    }
    private fun at(index: Int, l: Float): Float {
        val p = sqrt(l.coerceIn(0f, 1f)) * STEPS; val i = p.toInt().coerceAtMost(STEPS - 1)
        return weights[index][i] + (weights[index][i + 1] - weights[index][i]) * (p - i)
    }
    fun shadows(l: Float, value: Float) = at(if (value >= 0f) 0 else 1, l) * abs(value.coerceIn(-1f, 1f)).pow(1.1f)
    fun highlights(l: Float, value: Float) = at(if (value >= 0f) 2 else 3, l) * abs(value.coerceIn(-1f, 1f)).pow(1.1f)
    fun whites(l: Float, value: Float) = at(if (value >= 0f) 4 else 5, l) * abs(value.coerceIn(-1f, 1f))
    fun blacks(l: Float, value: Float) = at(if (value >= 0f) 6 else 7, l) * abs(value.coerceIn(-1f, 1f))
}
