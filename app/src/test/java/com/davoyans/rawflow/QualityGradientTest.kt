package com.davoyans.rawflow

import org.junit.Assert.*
import org.junit.Test

class QualityGradientTest {
    @Test fun flatCropHasNoEdges() {
        val result = qualityGradient(FloatArray(32 * 32) { 100f }, 32, 32)
        assertEquals(0.0, result.energy, 1e-9)
        assertEquals(0.0, result.noiseEstimate, 1e-9)
        assertEquals(0.0, result.directionAnisotropy, 1e-9)
    }

    @Test fun straightEdgeIsDirectional() {
        val result = qualityGradient(FloatArray(32 * 32) { if (it % 32 < 16) 0f else 255f }, 32, 32)
        assertTrue(result.energy > 0)
        assertEquals(1.0, result.directionAnisotropy, 1e-9)
    }

    @Test fun equallyStrongCrossHasNoDominantDirection() {
        val image = FloatArray(32 * 32) { i -> ((if (i % 32 < 16) 0 else 100) + (if (i / 32 < 16) 0 else 100)).toFloat() }
        val result = qualityGradient(image, 32, 32)
        assertTrue(result.energy > 0)
        assertTrue(result.directionAnisotropy < 0.1)
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsInvalidDimensions() {
        qualityGradient(FloatArray(8), 3, 3)
    }
}
