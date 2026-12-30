package com.davoyans.rawflow

import org.junit.Assert.*
import org.junit.Test

class GrayPointTest {
    private fun patch(r: Int, g: Int, b: Int) = IntArray(25) { (r shl 16) or (g shl 8) or b }
    @Test fun neutralPatchKeepsCameraWhiteBalance() {
        val wb = requireNotNull(grayPoint(patch(120, 120, 120), 5, 5, 2, 2).whiteBalance)
        assertEquals(1f, wb.red, .0001f); assertEquals(1f, wb.green, .0001f); assertEquals(1f, wb.blue, .0001f)
    }
    @Test fun blueCastReducesBlueGain() {
        val wb = requireNotNull(grayPoint(patch(110, 120, 140), 5, 5, 2, 2).whiteBalance)
        assertTrue(wb.red > 1f); assertTrue(wb.blue < 1f)
    }
    @Test fun refusesClippedDarkAndStronglyColoredPatches() {
        assertEquals(GrayPointError.CLIPPED, grayPoint(patch(250, 240, 240), 5, 5, 2, 2).error)
        assertEquals(GrayPointError.TOO_DARK, grayPoint(patch(5, 5, 5), 5, 5, 2, 2).error)
        assertEquals(GrayPointError.TOO_COLORED, grayPoint(patch(180, 90, 70), 5, 5, 2, 2).error)
    }
    @Test fun edgeTapUsesAnEntireFiveByFivePatch() {
        assertEquals(GrayPointError.CLIPPED, grayPoint(IntArray(36) { if (it == 4 * 6 + 4) 0xffffff else 0x808080 }, 6, 6, 0, 0).error)
    }
}
