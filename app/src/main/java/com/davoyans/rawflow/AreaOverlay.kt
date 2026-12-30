package com.davoyans.rawflow

import kotlin.math.max
import kotlin.math.roundToInt

/** Display only detected feature masks. The processing background fallback is not a detection. */
internal fun areaOverlayPixels(size: Int, eyes: FloatArray?, animalEyes: FloatArray?, lips: FloatArray?, skin: FloatArray?, animal: FloatArray?): IntArray {
    require(size >= 0 && listOfNotNull(eyes, animalEyes, lips, skin, animal).all { it.size == size })
    fun tint(rgb: Int, amount: Float) = ((amount * 150).roundToInt().coerceIn(0, 255) shl 24) or rgb
    return IntArray(size) { i ->
        val eye = max(eyes?.get(i) ?: 0f, animalEyes?.get(i) ?: 0f)
        val lip = lips?.get(i) ?: 0f
        val skinValue = skin?.get(i) ?: 0f
        val animalValue = animal?.get(i) ?: 0f
        when {
            eye > .3f -> tint(0x25B7FF, eye)
            lip > .3f -> tint(0xE0203C, lip)
            skinValue > .15f -> tint(0xFF6FA8, skinValue)
            animalValue > .3f -> tint(0xFF9F0A, animalValue)
            else -> 0
        }
    }
}
