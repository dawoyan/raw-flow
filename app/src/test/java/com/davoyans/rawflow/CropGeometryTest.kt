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
    @Test fun faceMarkMapsFromCroppedPreviewToOriginal() {
        val mark = markToOriginal(floatArrayOf(0f, 0f, 1f, 1f), 400, 300, Edits(crop = 50))
        assertArrayEquals(floatArrayOf(.25f, .25f, .75f, .75f), mark, .001f)
        val centered = markToOriginal(floatArrayOf(.5f, .5f, .5f, .5f), 400, 300, Edits(straighten = 100))
        assertArrayEquals(floatArrayOf(.5f, .5f, .5f, .5f), centered, .001f)
    }
    @Test fun areaPointsRoundTripThroughCropAndStraighten() {
        val edits = Edits(crop = 25, straighten = 60)
        for ((x, y) in listOf(.5f to .5f, .4f to .4f, .6f to .6f)) {
            val mapped = pointFromOriginal(x, y, 400, 300, edits)
            val back = pointToOriginal(mapped.first, mapped.second, 400, 300, edits)
            assertEquals(x, back.first, .0001f); assertEquals(y, back.second, .0001f)
        }
    }
    @Test fun unchangedImageKeepsItsDimensions() { assertEquals(400 to 300, cropSize(400,300,0,0)) }
    @Test fun independentEdgesRoundTripAndMapWithRotation() {
        val edits = Edits(crop = 10, straighten = 40, cropEdges = CropEdges(20, 10, 5, 15))
        assertEquals(edits, Edits.decode(edits.encode()))
        val frame = cropFrame(400, 300, edits)
        assertTrue(frame.left > 0 && frame.top > 0)
        assertTrue(frame.width < frame.baseWidth && frame.height < frame.baseHeight)
        for ((x, y) in listOf(.1f to .2f, .5f to .5f, .9f to .8f)) {
            val original = pointToOriginal(x, y, 400, 300, edits)
            val preview = pointFromOriginal(original.first, original.second, 400, 300, edits)
            assertEquals(x, preview.first, .0001f); assertEquals(y, preview.second, .0001f)
        }
    }
    @Test fun invalidCropEdgesAreIgnoredWhenDecoding() {
        assertEquals(CropEdges(), Edits.decode("CropEdges=80,0,80,0").cropEdges)
        assertEquals(CropEdges(), Edits.decode("CropEdges=bad").cropEdges)
    }
}
