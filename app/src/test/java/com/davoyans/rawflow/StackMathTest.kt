package com.davoyans.rawflow

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class StackMathTest {
    @Test fun alignsTranslatedFramesWithDifferentExposure() {
        val width = 80; val height = 70
        val random = Random(42)
        val reference = FloatArray(width * height) { random.nextFloat() * 0.7f }
        val other = FloatArray(width * height)
        val dx = 4; val dy = -3
        for (y in 0 until height) for (x in 0 until width) {
            val sx = x - dx; val sy = y - dy
            if (sx in 0 until width && sy in 0 until height) other[y * width + x] = reference[sy * width + sx] * 0.7f
        }
        val result = requireNotNull(alignStackFrames(reference, other, width, height, 6))
        assertEquals(dx, result.dx); assertEquals(dy, result.dy); assertTrue(result.score > 0.99)
    }

    @Test fun texturelessFrameDoesNotPretendToAlign() {
        assertNull(alignStackFrames(FloatArray(400) { 0.5f }, FloatArray(400) { 0.3f }, 20, 20, 3))
    }

    @Test fun motionAndZeroStrengthPreserveTheChosenFrame() {
        val base = 0xff854321.toInt()
        val moved = 0xff329dd0.toInt()
        assertEquals(base, fuseStackPixel(base, intArrayOf(moved), doubleArrayOf(1.0), 1f))
        assertEquals(base, fuseStackPixel(base, intArrayOf(moved), doubleArrayOf(1.0), 0f))
    }

    @Test fun derivesExposureFromAlignedMidtones() {
        val base = IntArray(100) { 0xff808080.toInt() }
        val darker = IntArray(100) { 0xff606060.toInt() }
        val exposure = requireNotNull(stackExposure(base, darker))
        assertTrue(exposure in 0.4..0.65)
        assertNull(stackExposure(IntArray(100) { 0xff000000.toInt() }, darker))
    }
}
