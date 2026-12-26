package com.davoyans.rawflow

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class CropGeometryTest {
    @Test fun geometryFitsInsideSourceAtEveryAngle() {
        for ((w,h) in listOf(3000 to 2000, 2000 to 3000, 2048 to 2048)) for (a in -100..100) {
            val (outW,outH) = cropSize(w,h,10,a)
            val radians = Math.toRadians(a * .15)
            assertTrue(outW * abs(cos(radians)) + outH * abs(sin(radians)) <= w + 1e-8)
            assertTrue(outH * abs(cos(radians)) + outW * abs(sin(radians)) <= h + 1e-8)
        }
    }
    @Test fun settingsRoundTripWithoutLosingSliders() {
        val edits = Edits.of(Tool.Exposure to 20).copy(crop = 30, straighten = -20)
        assertEquals(edits, Edits.decode(edits.encode()))
        assertEquals(edits.copy(values = emptyMap()), edits.with(Tool.Exposure, 0))
        assertFalse(edits.isZero)
    }
    @Test fun unchangedImageKeepsItsDimensions() { assertEquals(400 to 300, cropSize(400,300,0,0)) }
}
