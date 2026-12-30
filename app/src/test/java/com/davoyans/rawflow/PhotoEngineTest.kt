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

    @Test fun whiteBalanceRoundTripsAndUsesLinearLight() {
        val edits = Edits(whiteBalance = WhiteBalance(red = 0.5f, green = 1f, blue = 1f))
        assertEquals(edits, Edits.decode(edits.encode()))
        assertEquals(Edits(), Edits.decode("WB=NaN,1,1"))
        assertEquals(Edits(), Edits.decode("WB=1,0,1"))
        assertEquals(Edits.of(Tool.Exposure to 10), Edits.decode("Exposure=10"))
        val source = IntArray(64 * 64) { rgb(128, 128, 128) }
        val out = renderPreview(source, 64, 64, PhotoLayers(source, 64, 64, emptyList(), null), edits)[0]
        // Halving linear light produces approximately sRGB 92, not 64.
        assertEquals(92.0, (out ushr 16 and 255).toDouble(), 2.0)
        assertEquals(128.0, (out ushr 8 and 255).toDouble(), 1.0)
        assertEquals(128.0, (out and 255).toDouble(), 1.0)
    }

    @Test fun gradientAffectsOnlyItsSideAndSurvivesSaving() {
        val gradient = GradientEdit(.5f, .2f, .5f, .8f, exposure = -60, contrast = 10, saturation = 5, clarity = 7)
        val edits = Edits(gradient = gradient)
        assertEquals(edits, Edits.decode(edits.encode()))
        assertEquals(Edits(), Edits.decode("Gradient=0,0,0,0,10,0,0,0"))
        assertEquals(Edits(), Edits.decode("Gradient=NaN,0,1,1,10,0,0,0"))
        val image = IntArray(100 * 100) { rgb(130, 130, 130) }
        val result = renderPreview(image, 100, 100, PhotoLayers(image, 100, 100, emptyList(), null), edits)
        assertTrue(luma(result[10 * 100 + 50]) < luma(result[50 * 100 + 50]) - 10)
        assertEquals(130.0, luma(result[90 * 100 + 50]), 2.0)
        val copy = image.copyOf()
        PhotoRenderer(PhotoLayers(image, 100, 100, emptyList(), null), edits, 100, 100).render(
            read = { y, rows, into, offset -> System.arraycopy(copy, y * 100, into, offset, rows * 100) },
            write = { y, rows, from -> System.arraycopy(from, 0, copy, y * 100, rows * 100) }, strip = 19)
        assertArrayEquals(result, copy)
    }

    @Test fun localAreasRoundTripAndOnlyChangeTheirOwnPixels() {
        val area = LocalArea(.2f, .2f, .6f, .6f, exposure = 60, density = 100, kind = LocalAreaKind.Sky)
        val edits = Edits(areas = listOf(area))
        assertEquals(edits, Edits.decode(edits.encode()))
        assertEquals(LocalAreaKind.Object, Edits.decode("Area=0.2,0.2,0.6,0.6,60,0,0,0,100").areas.single().kind)
        assertEquals(Edits.of(Tool.Exposure to 10), Edits.decode("Exposure=10;Area=NaN,0,1,1,1,0,0,0,100"))
        val source = IntArray(100 * 100) { rgb(100, 100, 100) }
        val layers = PhotoLayers(source, 100, 100, emptyList(), null)
        val result = renderPreview(source, 100, 100, layers, edits)
        assertTrue(luma(result[40 * 100 + 40]) > 110)
        assertEquals(source[80 * 100 + 80], result[80 * 100 + 80])
        assertArrayEquals(source, renderPreview(source, 100, 100, layers, edits.copy(areas = emptyList())))
    }

    @Test fun teethDetectionRequiresPalePixelsInsideTheMouth() {
        val mouth = FloatArray(w * h).also { fillPolygon(face.mouth, w, h, it) }
        val plain = IntArray(w * h) { rgb(95, 70, 55) }
        assertTrue(detectTeethAreas(plain, w, h, listOf(face)).isEmpty())
        val smiling = IntArray(w * h) { if (mouth[it] > 0) rgb(220, 218, 210) else plain[it] }
        val detected = detectTeethAreas(smiling, w, h, listOf(face)).single()
        assertEquals(DetectedAreaKind.Teeth, detected.kind)
        assertTrue(detected.contains(.5f, .67f))
        assertTrue(isSuppressed(detected, listOf(detected)))
        val layers = PhotoLayers(smiling, w, h, listOf(face), null, teethAreas = listOf(detected))
        val out = renderPreview(smiling, w, h, layers, Edits.of(Tool.Teeth to 100))
        assertTrue((out[(h * .67).toInt() * w + w / 2] and 255) > 210)
        assertEquals(smiling[10 * w + 10], out[10 * w + 10])
    }

    @Test fun subjectAdjustmentFollowsMaskAndResizesAtItsEdge() {
        val source = IntArray(100 * 100) { rgb(100, 100, 100) }
        val mask = FloatArray(source.size) { i -> if (i % 100 in 30..69 && i / 100 in 30..69) 1f else 0f }
        val layers = PhotoLayers(source, 100, 100, listOf(face), mask)
        val area = LocalArea(0f, 0f, 1f, 1f, exposure = 60, kind = LocalAreaKind.Subject, subjectSize = 20)
        val edits = Edits(areas = listOf(area))
        assertEquals(edits, Edits.decode(edits.encode()))
        val result = renderPreview(source, 100, 100, layers, edits)
        assertTrue(luma(result[50 * 100 + 50]) > luma(source[50 * 100 + 50]))
        assertEquals(source[10 * 100 + 10], result[10 * 100 + 10])
        assertTrue(adjustedSubjectMask(mask, 100, 100, 20).sum() > mask.sum())
        assertTrue(adjustedSubjectMask(mask, 100, 100, -20).sum() < mask.sum())
    }

    @Test fun manuallyDrawnEyesAndTeethOnlyAffectTheirAreas() {
        val source = IntArray(100 * 100) { rgb(150, 145, 125) }
        val eye = LocalArea(.1f, .1f, .4f, .4f, kind = LocalAreaKind.Eyes)
        val tooth = LocalArea(.6f, .6f, .9f, .9f, kind = LocalAreaKind.Teeth)
        val edits = Edits.of(Tool.Eyes to 100, Tool.Teeth to 100).copy(areas = listOf(eye, tooth))
        val layers = PhotoLayers(source, 100, 100, emptyList(), null, extraEyes = manualEyeRegions(edits))
        val result = renderPreview(source, 100, 100, layers, edits)
        assertTrue(luma(result[25 * 100 + 25]) > luma(source[25 * 100 + 25]))
        assertTrue((result[75 * 100 + 75] and 255) > (source[75 * 100 + 75] and 255))
        assertEquals(source[50 * 100 + 50], result[50 * 100 + 50])
        assertEquals(edits, Edits.decode(edits.encode()))
    }

    @Test fun detectedAreaSuppressionRoundTripsAndIsTypeSpecific() {
        val face = DetectedArea(DetectedAreaKind.Face, .1f, .1f, .4f, .5f)
        val eye = DetectedArea(DetectedAreaKind.Eyes, .2f, .2f, .3f, .3f)
        val edits = Edits(suppressed = listOf(face, eye))
        assertEquals(edits, Edits.decode(edits.encode()))
        assertTrue(isSuppressed(face, edits.suppressed))
        assertTrue(isSuppressed(eye, edits.suppressed))
        assertFalse(isSuppressed(eye, listOf(face)))
        assertEquals(Edits(), Edits.decode("Suppress=Face,NaN,0,1,1"))
    }

    @Test fun rejectedFaceRegionsRoundTripAndDoNotRejectOtherFaces() {
        val region = floatArrayOf(.1f, .1f, .4f, .4f)
        val encoded = withFaceExclusions(withFaceMarks("Exposure=10", listOf(floatArrayOf(.6f, .6f, .8f, .8f))), listOf(region))
        assertArrayEquals(region, faceExclusions(encoded).single(), .001f)
        assertEquals(1, faceMarks(encoded).size)
        assertTrue(faceIsExcluded(floatArrayOf(.2f, .2f, .3f, .3f), faceExclusions(encoded)))
        assertFalse(faceIsExcluded(floatArrayOf(.6f, .6f, .8f, .8f), faceExclusions(encoded)))
    }

    @Test fun specificFeedbackOnlyModeratesRequestedAutomaticControls() {
        val edits = Edits.of(Tool.Exposure to 50, Tool.Shadows to 20, Tool.Warmth to -20, Tool.Vibrance to 40, Tool.Sharpness to 30)
        val darker = applySpecificFeedback(edits, 2, 0, 0)
        assertEquals(40, darker[Tool.Exposure]); assertEquals(16, darker[Tool.Shadows]); assertEquals(40, darker[Tool.Vibrance])
        val color = applySpecificFeedback(edits, 0, 2, 0)
        assertEquals(-16, color[Tool.Warmth]); assertEquals(32, color[Tool.Vibrance]); assertEquals(50, color[Tool.Exposure])
        assertEquals(15, applySpecificFeedback(edits, 0, 0, 20)[Tool.Sharpness])
        assertEquals(edits, applySpecificFeedback(edits, 0, 0, 0))
    }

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

    @Test fun smoothingDoesNotUndoWhiteBalance() {
        val wb = WhiteBalance(1.04f, .99f, .87f)
        val plain = render(Edits(whiteBalance = wb))
        val smoothed = render(Edits.of(Tool.SkinSmooth to 100, Tool.SkinTone to 100).copy(whiteBalance = wb))
        for (shift in listOf(16, 8, 0)) {
            val before = cheek(plain).map { (it ushr shift and 255).toDouble() }.average()
            val after = cheek(smoothed).map { (it ushr shift and 255).toDouble() }.average()
            assertEquals(before, after, 3.0)
        }
    }

    @Test fun backgroundVibranceLeavesFaceNatural() {
        val out = render(Edits.of(Tool.BackVibrance to 80))
        assertTrue(field(out).map(::chroma).average() > field(pixels).map(::chroma).average() * 1.25)
        assertEquals(cheek(pixels).map(::chroma).average(), cheek(out).map(::chroma).average(), 2.0)
    }

    @Test fun bodyUsesBackgroundTreatmentAndFaceEditsStayOnFace() {
        val body = 180 * w + w / 2
        val faceCenter = 100 * w + w / 2
        val mask = FloatArray(w * h) { i -> if (i % w in w / 3..w * 2 / 3) 1f else 0f }
        val source = IntArray(w * h) { rgb(110, 145, 95) }
        val photo = PhotoLayers(source, w, h, listOf(face), mask)
        assertTrue(photo.subject!![body] > .9f)
        assertTrue(photo.background!![body] > .9f)
        assertTrue(photo.background!![faceCenter] < .1f)
        val faceEdit = renderPreview(source, w, h, photo, Edits.of(Tool.FaceLight to 80, Tool.SkinTone to 80))
        assertEquals(source[body], faceEdit[body])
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
        assertTrue(listOf(Tool.FaceLight, Tool.FaceHaze, Tool.SkinSmooth, Tool.SkinTone, Tool.Eyes).all { edits[it] == 0 })
        assertTrue(edits[Tool.BackVibrance] > 0 && edits[Tool.BackSharpness] > 0)
        assertEquals(0, edits[Tool.Vibrance])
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

    @Test fun eyesGetLightAndClarityButKeepTheirColour() {
        // How far the colour channels are apart; light may bring them closer, never further.
        fun parts(p: IntArray, x: Int, y: Int) = listOf(16, 8, 0).map { s -> area(p, x, y, 2).map { (it ushr s and 255).toDouble() }.average() }
        val x = (.42 * w).toInt(); val y = (.42 * h).toInt()
        for (color in listOf(rgb(80, 82, 100), rgb(90, 62, 45), rgb(150, 148, 146), rgb(70, 95, 70))) {
            val photo = IntArray(w * h) { i -> if (kotlin.math.abs(i % w - x) < 14 && kotlin.math.abs(i / w - y) < 8) color else pixels[i] }
            val out = renderPreview(photo, w, h, PhotoLayers(photo, w, h, listOf(face), person), Edits.of(Tool.Eyes to 100))
            val before = parts(photo, x, y); val after = parts(out, x, y)
            assertTrue(area(out, x, y, 2).map(::luma).average() > area(photo, x, y, 2).map(::luma).average() + 5)
            assertTrue("${Integer.toHexString(color)} $before -> $after", after.max() - after.min() <= before.max() - before.min() + 2.0)
            assertEquals("same hue", before.indexOf(before.max()), after.indexOf(after.max()))
        }
    }

    @Test fun blueHazeFromAWindowIsRemovedWithoutMakingTheFaceBlue() {
        val hazy = IntArray(w * h) { i -> val p = pixels[i]
            if (person[i] > 0f) { val hair = i / w < h * 3 / 10
                fun c(s: Int, veil: Int): Int = (if (hair) 12 else (p ushr s) and 255) * 3 / 4 + veil
                rgb(c(16, 48), c(8, 52), c(0, 80)) } else p }
        val l = PhotoLayers(hazy, w, h, listOf(face), person)
        assertTrue("${l.scene}", l.scene.faceVeil > 40)
        assertEquals(0, autoEdits(Style.Auto, l.scene)[Tool.FaceHaze])
        val out = renderPreview(hazy, w, h, l, Edits.of(Tool.FaceHaze to 80))
        fun blue(p: IntArray) = area(p, 120, 45, 3).map { (it and 255) - (it ushr 16 and 255) }.average()
        assertTrue("${blue(hazy)} -> ${blue(out)}", blue(out) < blue(hazy) * 0.6)
        assertEquals(field(hazy).map(::luma).average(), field(out).map(::luma).average(), 1.0)
        assertEquals("a clear photo needs none", 0, autoEdits(Style.Auto, layers.scene.copy(faceVeil = 20))[Tool.FaceHaze])
    }

    @Test fun blueTintInSocketsGoesButRealBlueEyesStay() {
        val x = (.42 * w).toInt(); val y = (.42 * h).toInt()
        fun photo(socket: Int) = IntArray(w * h) { i -> val dx = i % w - x; val dy = i / w - y
            if (dx * dx + dy * dy * 3 < 60) rgb(70, 90, 130) else if (kotlin.math.abs(dx) < 24 && kotlin.math.abs(dy) < 14) socket else pixels[i] }
        fun blue(p: IntArray) = area(p, x, y, 2).map { (it and 255) - (it ushr 16 and 255) }.average()
        val edits = Edits.of(Tool.SkinTone to 30)
        val tinted = photo(rgb(52, 54, 78)); val brown = photo(rgb(62, 44, 36))
        fun after(p: IntArray) = renderPreview(p, w, h, PhotoLayers(p, w, h, listOf(face), person), edits)
        assertTrue("tinted ${blue(tinted)} -> ${blue(after(tinted))}", blue(after(tinted)) < blue(tinted) * 0.75)
        assertTrue("real ${blue(brown)} -> ${blue(after(brown))}", blue(after(brown)) > blue(brown) * 0.8)
    }
}
