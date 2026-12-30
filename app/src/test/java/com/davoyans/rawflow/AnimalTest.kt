package com.davoyans.rawflow

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

/** Drawn animal heads and fur; real animals have to be checked on a phone. */
class AnimalTest {
    private fun head(w: Int, h: Int, cx: Float, cy: Float, d: Float, fur: Int): FloatArray {
        val rnd = java.util.Random(4)
        return FloatArray(w * h) { i ->
            val x = i % w - cx; val y = i / w - cy
            val v = when {
                hypot(x + d / 2, y) < d * .11f || hypot(x - d / 2, y) < d * .11f -> 18
                hypot(x * .8f, y - d * .85f) < d * .13f -> 25
                hypot(x, (y - d * .3f) * .9f) < d * 1.25f -> fur
                else -> 100
            }
            (v + rnd.nextGaussian() * 4).toFloat().coerceIn(0f, 255f)
        }
    }

    @Test fun findsHeadOfLightAndBrownFur() {
        for (fur in listOf(205, 150)) for (d in listOf(50f, 80f)) {
            val f = requireNotNull(AnimalFace.find(head(240, 200, 120f, 80f, d, fur), 240, 200)) { "fur $fur d $d" }
            assertEquals(120 - d / 2, f.leftX, 5f); assertEquals(120 + d / 2, f.rightX, 5f); assertEquals(80 + d * .85f, f.noseY, d * .2f)
        }
    }

    @Test fun wallsAndPeopleAreNotAnimalFaces() {
        val r = java.util.Random(1)
        assertNull(AnimalFace.find(FloatArray(240 * 180) { 120 + r.nextInt(14).toFloat() }, 240, 180))
        assertNull(AnimalFace.find(head(240, 200, 120f, 80f, 70f, 190), 240, 200, listOf(floatArrayOf(40f, 20f, 200f, 170f))))
    }

    private val w = 240; private val h = 180
    private val cat = AnimalShape(AnimalKind.Cat, floatArrayOf(.25f, .2f, .75f, .9f), floatArrayOf(.35f, .25f, .65f, .6f),
        listOf(floatArrayOf(.43f, .4f, .04f), floatArrayOf(.57f, .4f, .04f)))
    private fun photo(fur: Int) = java.util.Random(2).let { r -> IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val v = if (x in 60..180 && y in 36..162) fur + (if (x / 3 % 2 == 0) 8 else -8) + r.nextInt(5) else 135 + r.nextInt(5)
        if (x in 60..180 && y in 36..162) rgb(v, v * 8 / 10, v * 6 / 10) else rgb(v - 15, v, v - 30)
    } }
    private fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    private fun green(p: Int) = p ushr 8 and 255
    private fun mean(p: IntArray, x: IntRange, y: IntRange) = y.sumOf { yy -> x.sumOf { green(p[yy * w + it]) } }.toDouble() / (x.count() * y.count())
    private fun hair(p: IntArray) = (100..140).sumOf { y -> (100..140).sumOf { x -> abs(green(p[y * w + x]) - green(p[y * w + x + 3])) } }
    private fun layers(p: IntArray) = PhotoLayers(p, w, h, emptyList(), null, listOf(cat))

    @Test fun furGetsClearerAndTheBackgroundStays() {
        val p = photo(120); val out = renderPreview(p, w, h, layers(p), Edits.of(Tool.AnimalFur to 80))
        assertTrue("${hair(p)} -> ${hair(out)}", hair(out) > hair(p) * 1.15)
        for (y in 0 until h) for (x in 0 until 20) assertTrue(abs(green(p[y * w + x]) - green(out[y * w + x])) <= 1)
    }

    @Test fun darkFurOpensUpButBlackStaysBlack() {
        val dark = photo(48); val out = renderPreview(dark, w, h, layers(dark), Edits.of(Tool.AnimalLight to 60))
        assertTrue(mean(out, 100..140, 100..140) > mean(dark, 100..140, 100..140) * 1.15)
        val black = IntArray(w * h) { rgb(0, 0, 0) }
        assertArrayEquals(black, renderPreview(black, w, h, layers(black), Edits.of(Tool.AnimalLight to 100, Tool.AnimalEyes to 100, Tool.AnimalFur to 100)))
    }

    @Test fun eyesGetBrighterAndEverySliderWorks() {
        val p = photo(110); val l = layers(p)
        val out = renderPreview(p, w, h, l, Edits.of(Tool.AnimalEyes to 100))
        assertTrue(mean(out, 101..105, 70..74) > mean(p, 101..105, 70..74) + 6)
        for (tool in Tool.entries.filter { it.group == ToolGroup.Animal }) assertFalse("$tool", p.contentEquals(renderPreview(p, w, h, l, Edits.of(tool to 80))))
    }

    @Test fun backgroundBlurKeepsTheAnimalSharp() {
        val p = photo(120); val out = renderPreview(p, w, h, layers(p), Edits.of(Tool.BackBlur to 60))
        assertTrue("${hair(p)} -> ${hair(out)}", hair(out) > hair(p) * 0.85)
    }

    @Test fun autoTreatsAnimalsAndNeverSmoothsThem() {
        val scene = layers(photo(48)).scene
        assertEquals(1, scene.animals); assertEquals(1, scene.animalFaces); assertEquals(AnimalKind.Cat.ordinal, scene.animalKind); assertEquals(0, scene.faces)
        assertEquals(Style.Animal, resolveStyle(Style.Auto, scene))
        val edits = autoEdits(Style.Auto, scene)
        assertTrue(edits[Tool.AnimalFur] > 0 && edits[Tool.AnimalLight] > 0 && edits[Tool.AnimalEyes] > 0 && edits[Tool.BackVibrance] > 0)
        assertEquals(0, edits[Tool.SkinSmooth])
        val together = autoEdits(Style.Auto, scene.copy(faces = 1, faceLuma = 90))
        assertTrue(together[Tool.SkinSmooth] == 0 && together[Tool.AnimalFur] > 0)
    }

    @Test fun reportsFromEarlierVersionsStillOpen() {
        val scene = layers(photo(100)).scene
        assertEquals(scene, SceneInfo.decode(scene.encode()))
        assertEquals(SceneInfo(1, 70, 118, 9, 220, 48, 60, 1, 9, 0), SceneInfo.decode("1,70,118,9,220,48,60,1,9,0"))
    }
}
