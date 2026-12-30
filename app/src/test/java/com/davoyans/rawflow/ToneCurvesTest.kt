package com.davoyans.rawflow

import org.junit.Assert.*
import org.junit.Test

class ToneCurvesTest {
    @Test fun matchesReferenceStops() {
        val rows = listOf(
            floatArrayOf(.0005f, 0f, -2f, 0f, 0f, 0f, 0f, .579f, -3f),
            floatArrayOf(.005f, 1.049f, -2f, 0f, 0f, 0f, 0f, 1.6f, -2.834f),
            floatArrayOf(.03f, 1.695f, -1.946f, 0f, 0f, .069f, -.060f, .828f, -1.172f),
            floatArrayOf(.18f, .617f, -.503f, .485f, -.072f, .605f, -.529f, 0f, 0f),
            floatArrayOf(.5f, .036f, 0f, .892f, -.608f, .797f, -.697f, 0f, 0f),
            floatArrayOf(1f, 0f, 0f, .354f, -1.287f, .8f, -.7f, 0f, 0f))
        rows.forEach { row ->
            val l = row[0]; val got = floatArrayOf(ToneCurves.shadows(l, 1f), ToneCurves.shadows(l, -1f), ToneCurves.highlights(l, 1f), ToneCurves.highlights(l, -1f), ToneCurves.whites(l, 1f), ToneCurves.whites(l, -1f), ToneCurves.blacks(l, 1f), ToneCurves.blacks(l, -1f))
            for (i in got.indices) assertEquals("l=$l index=$i", row[i + 1], got[i], .0011f)
        }
    }

    @Test fun slidersKeepGrayRampOrdered() {
        val width = 256; val height = 16
        val pixels = IntArray(width * height) { val v = it % width; (0xff shl 24) or (v shl 16) or (v shl 8) or v }
        val layers = PhotoLayers(pixels, width, height, emptyList(), null)
        assertArrayEquals(pixels, renderPreview(pixels, width, height, layers, Edits()))
        for (tool in listOf(Tool.Shadows, Tool.Highlights, Tool.Whites, Tool.Blacks)) for (amount in -100..100) {
            val out = renderPreview(pixels, width, height, layers, Edits.of(tool to amount))
            assertEquals("black $tool $amount", 0, out[0] and 255)
            for (x in 1 until width) assertTrue("$tool $amount gray $x", (out[x] and 255) >= (out[x - 1] and 255))
        }
    }
}
