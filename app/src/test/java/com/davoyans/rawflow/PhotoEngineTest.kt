package com.davoyans.rawflow

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

/** A synthetic person: dark speckled skin-coloured face on a dull green field. */
class PhotoEngineTest {
    private val w = 240; private val h = 200
    private fun oval(cx: Float, cy: Float, rx: Float, ry: Float) =
        FloatArray(80) { val a = (it / 2) * 2 * Math.PI / 40; if (it % 2 == 0) cx + rx * cos(a).toFloat() else cy + ry * sin(a).toFloat() }
    private val face = FaceShape(oval(.5f, .5f, .2f, .32f), listOf(oval(.42f, .42f, .04f, .025f), oval(.58f, .42f, .04f, .025f)),
        oval(.5f, .67f, .07f, .03f), listOf(oval(.5f, .67f, .07f, .03f)))
    private val person = FloatArray(w * h).also { fillPolygon(oval(.5f, .5f, .24f, .38f), w, h, it) }
    private val pixels = IntArray(w * h) { i ->
        val noise = ((i * 7919) % 23) - 11
        if (person[i] > 0f) rgb(92 + noise, 66 + noise, 54 + noise) else rgb(112 + noise, 128 + noise, 96 + noise)
    }
    private val layers = PhotoLayers(pixels, w, h, listOf(face), person)
    private fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b
    private fun luma(p: Int) = 0.2126 * (p ushr 16 and 255) + 0.7152 * (p ushr 8 and 255) + 0.0722 * (p and 255)
    private fun chroma(p: Int): Int { val c = listOf(p ushr 16 and 255, p ushr 8 and 255, p and 255); return c.max() - c.min() }
    private fun area(image: IntArray, cx: Int, cy: Int, r: Int = 7) = (cy - r..cy + r).flatMap { y -> (cx - r..cx + r).map { x -> image[y * w + x] } }
    private fun spread(values: List<Double>): Double { val m = values.average(); return values.sumOf { (it - m) * (it - m) } / values.size }
    private fun render(edits: Edits) = renderPreview(pixels, w, h, layers, edits)
    private fun cheek(image: IntArray) = area(image, 120, 108)
    private fun field(image: IntArray) = area(image, 20, 100)

    @Test fun zeroSlidersKeepEveryPixel() = assertArrayEquals(pixels, render(Edits()))

    @Test fun faceLightBrightensFaceButNotBackground() {
        val out = render(Edits.of(Tool.FaceLight to 60))
        assertTrue(cheek(out).map(::luma).average() > cheek(pixels).map(::luma).average() + 25)
        assertEquals(field(pixels).map(::luma).average(), field(out).map(::luma).average(), 1.0)
    }

    @Test fun smoothSkinReducesTextureOnlyOnSkin() {
        val out = render(Edits.of(Tool.SkinSmooth to 80))
        assertTrue(spread(cheek(out).map(::luma)) < spread(cheek(pixels).map(::luma)) * 0.4)
        assertTrue(spread(field(out).map(::luma)) > spread(field(pixels).map(::luma)) * 0.9)
    }

    @Test fun backgroundVibranceLeavesFaceNatural() {
        val out = render(Edits.of(Tool.BackVibrance to 80))
        assertTrue(field(out).map(::chroma).average() > field(pixels).map(::chroma).average() * 1.25)
        assertEquals(cheek(pixels).map(::chroma).average(), cheek(out).map(::chroma).average(), 2.0)
    }

    @Test fun eyesGetBrighter() {
        val x = (.42 * w).toInt(); val y = (.42 * h).toInt()
        assertTrue(area(render(Edits.of(Tool.Eyes to 100)), x, y, 1).map(::luma).average() > area(pixels, x, y, 1).map(::luma).average() + 8)
    }

    @Test fun everySliderChangesThePhotoAndKeepsNeutralsAtZeroSaturation() {
        for (tool in Tool.entries) assertFalse("$tool does nothing", pixels.contentEquals(render(Edits.of(tool to 80))))
        assertTrue(render(Edits.of(Tool.Saturation to -100, Tool.Lips to 100, Tool.SkinTone to 100, Tool.BackVibrance to 100)).all { chroma(it) == 0 })
    }

    @Test fun blackAndWhiteStayPutWhenBrightened() {
        val pair = IntArray(64 * 64) { if (it % 64 < 32) rgb(0, 0, 0) else rgb(255, 255, 255) }
        val plain = PhotoLayers(pair, 64, 64, emptyList(), null)
        assertArrayEquals(pair, renderPreview(pair, 64, 64, plain, Edits.of(Tool.Exposure to 50, Tool.Contrast to 40)))
    }

    @Test fun exportInPlaceMatchesPreviewWhateverTheStripSize() {
        val edits = autoEdits(Style.Auto, layers.scene)
        val expected = render(edits)
        for (strip in listOf(16, 33, 500)) {
            val image = pixels.copyOf()
            PhotoRenderer(layers, edits, w, h).render(
                read = { y, rows, into, offset -> System.arraycopy(image, y * w, into, offset, rows * w) },
                write = { y, rows, from -> System.arraycopy(from, 0, image, y * w, rows * w) }, strip = strip)
            assertArrayEquals("strip $strip", expected, image)
        }
    }

    @Test fun autoCombinesPortraitAndNatureAndHelpsDarkFaces() {
        assertEquals(1, layers.scene.faces)
        assertEquals(Style.PortraitNature, resolveStyle(Style.Auto, layers.scene))
        val edits = autoEdits(Style.Auto, layers.scene)
        assertTrue(edits[Tool.FaceLight] >= 30 && edits[Tool.SkinSmooth] > 0 && edits[Tool.Eyes] > 0)
        assertTrue(edits[Tool.BackVibrance] > 0 && edits[Tool.BackSharpness] > 0)
        assertEquals(0, edits[Tool.Vibrance])
        assertTrue(autoEdits(Style.Auto, layers.scene.copy(faceLuma = 150))[Tool.FaceLight] < edits[Tool.FaceLight])
        val landscape = autoEdits(Style.Auto, SceneInfo(mean = 110, low = 20, high = 220, natureShare = 60))
        assertTrue(landscape[Tool.BackVibrance] > 0)
        assertEquals(0, landscape[Tool.SkinSmooth])
        assertTrue(autoEdits(Style.Original, layers.scene).isZero)
    }

    @Test fun editsSurviveStorage() {
        val edits = Edits.of(Tool.Exposure to -35, Tool.SkinSmooth to 70)
        assertEquals(edits, Edits.decode(edits.encode()))
        assertEquals(Edits.of(Tool.Exposure to 100), Edits.decode("Exposure=900;Unknown=4;broken;SkinSmooth=-10"))
        assertTrue(Edits.decode(NO_EDITS).isZero)
        val applied = AppliedEdits(layers.scene, Style.PortraitNature, edits)
        assertEquals(applied, AppliedEdits.decode(applied.encode()))
        assertNull(AppliedEdits.decode(""))
    }

    @Test fun headIsFoundFromTheOutlineOfAStandingPerson() {
        val w = 200; val h = 300; val m = FloatArray(w * h)
        fillPolygon(oval(.5f, .22f, .09f, .08f), w, h, m)                                       // head: 82..118, 42..90
        fillPolygon(floatArrayOf(.46f, .28f, .54f, .28f, .54f, .36f, .46f, .36f), w, h, m)       // neck
        fillPolygon(floatArrayOf(.3f, .36f, .7f, .36f, .72f, .99f, .28f, .99f), w, h, m)         // body
        val head = requireNotNull(headFromOutline(m, w, h))
        assertEquals(.5f, (head[0] + head[2]) / 2, .02f); assertTrue(head.joinToString(), head[1] in .14f..0.2f && head[3] in .27f..0.35f && head[2] - head[0] in .1f..0.2f)
        val block = FloatArray(w * h); fillPolygon(floatArrayOf(.3f, .1f, .7f, .1f, .7f, .9f, .3f, .9f), w, h, block)
        assertNull(headFromOutline(block, w, h)); assertNull(headFromOutline(FloatArray(w * h), w, h))
        assertTrue(typicalFace(head, guessed = true).eyes.isEmpty())
    }
}
