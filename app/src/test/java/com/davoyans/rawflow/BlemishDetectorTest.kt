package com.davoyans.rawflow

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class BlemishDetectorTest {
    @Test fun findsPimpleButNotMoleOrRedLine() {
        val side = 400
        val base = doubleArrayOf(200.0, 150.0, 125.0).map { ((it / 255 + .055) / 1.055).pow(2.4) }
        val pixels = IntArray(side * side) { i ->
            val x = i % side; val y = i / side
            fun spot(cx: Double, cy: Double) = ((5 - hypot(x - cx, y - cy)) / 2.4).coerceIn(0.0, 1.0)
            val p = .6 * spot(140.0, 250.0); val mole = spot(260.0, 250.0); val line = if (abs(y - 320) < 2) .4 else 0.0
            val change = doubleArrayOf((p + line) * .25 + mole * 1.1, p + line + mole * 1.5, (p + line) * .9 + mole * 1.6)
            val rgb = IntArray(3) { c -> val v = base[c] * 2.0.pow(-change[c]); ((if (v <= .0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - .055) * 255).roundToInt() }
            (0xff shl 24) or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
        }
        val spots = BlemishDetector.find(pixels, side, side, BlemishDetector.Eye(140.0, 150.0, 45.0), BlemishDetector.Eye(260.0, 150.0, 45.0))
        assertEquals(1, spots.size)
        assertEquals(140.0, spots.single().x.toDouble(), 1.0); assertEquals(250.0, spots.single().y.toDouble(), 1.0)
        val patch = requireNotNull(BlemishDetector.patch(pixels, side, side, spots.single(), floatArrayOf(0f, 0f, 1f, 1f)))
        val layers = PhotoLayers(pixels, side, side, emptyList(), null)
        val edited = renderPreview(pixels, side, side, layers, Edits.of(Tool.Blemish to 100), listOf(patch))
        fun green(p: IntArray, x: Int, y: Int) = p[y * side + x] ushr 8 and 255
        assertTrue(green(pixels, 140, 250) < 130)
        assertTrue("green=${green(edited, 140, 250)}", green(edited, 140, 250) > 140)
        for ((x, y) in listOf(260 to 250, 200 to 320, 200 to 200, 5 to 5)) assertEquals(green(pixels, x, y).toDouble(), green(edited, x, y).toDouble(), 1.0)
        assertArrayEquals(pixels, renderPreview(pixels, side, side, layers, Edits(), listOf(patch)))
        val strips = IntArray(pixels.size)
        PhotoRenderer(layers, Edits.of(Tool.Blemish to 100), side, side, listOf(patch)).render(
            read = { y, rows, into, offset -> System.arraycopy(pixels, y * side, into, offset, rows * side) },
            write = { y, rows, from -> System.arraycopy(from, 0, strips, y * side, rows * side) }, strip = 17)
        assertArrayEquals(edited, strips)
    }
}
