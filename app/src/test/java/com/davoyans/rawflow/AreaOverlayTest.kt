package com.davoyans.rawflow

import org.junit.Assert.*
import org.junit.Test

class AreaOverlayTest {
    @Test fun noDetectionsRemainTransparent() {
        assertArrayEquals(IntArray(6), areaOverlayPixels(6, null, null, null, null, null))
    }
    @Test fun animalIsHighlightedOnlyWhereDetected() {
        val pixels = areaOverlayPixels(4, null, null, null, null, floatArrayOf(0f, .8f, .2f, 0f))
        assertEquals(0, pixels[0]); assertEquals(0, pixels[2]); assertEquals(0, pixels[3])
        assertEquals(0xFF9F0A, pixels[1] and 0xFFFFFF)
        assertTrue(pixels[1] ushr 24 > 0)
    }
    @Test fun eyesTakePriorityOverAnimal() {
        val pixels = areaOverlayPixels(1, floatArrayOf(1f), null, null, null, floatArrayOf(1f))
        assertEquals(0x25B7FF, pixels[0] and 0xFFFFFF)
    }
}
