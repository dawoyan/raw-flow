package com.davoyans.rawflow

import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.roundToInt

enum class Style { Natural, Bright, Vivid, Portrait, Mono, Original, Auto, PortraitNature, Nature, Animal;
    companion object {
        fun from(value: String) = entries.firstOrNull { it.name == value } ?: Natural
    }
}

data class ImageStats(val mean: Double, val low: Int, val high: Int, val clippedShadows: Double, val clippedHighlights: Double)

fun analyzeHistogram(histogram: IntArray): ImageStats {
    require(histogram.size == 256 && histogram.all { it >= 0 })
    val total = histogram.sumOf { it.toLong() }
    require(total > 0)
    fun percentile(p: Double): Int {
        var cumulative = 0L
        val target = ceil(total * p).toLong().coerceAtLeast(1)
        for (i in histogram.indices) {
            cumulative += histogram[i]
            if (cumulative >= target) return i
        }
        return 255
    }
    return ImageStats(
        mean = histogram.indices.sumOf { it.toLong() * histogram[it] }.toDouble() / total,
        low = percentile(0.02),
        high = percentile(0.98),
        clippedShadows = histogram.take(5).sumOf { it.toLong() }.toDouble() / total,
        clippedHighlights = histogram.takeLast(5).sumOf { it.toLong() }.toDouble() / total
    )
}

enum class ToolGroup { Light, Color, Detail, Face, Animal, Background, Geometry }

/** Stored by position; add new kinds at the end. */
enum class AnimalKind { Other, Cat, Dog, Bird, Horse }

/** Every manual control. Zero always means "leave this alone". Names are stored; do not rename. */
enum class Tool(val group: ToolGroup, val min: Int = -100) {
    Exposure(ToolGroup.Light), Contrast(ToolGroup.Light), Highlights(ToolGroup.Light), Shadows(ToolGroup.Light),
    Whites(ToolGroup.Light), Blacks(ToolGroup.Light),
    Warmth(ToolGroup.Color), Tint(ToolGroup.Color), Vibrance(ToolGroup.Color), Saturation(ToolGroup.Color),
    Sharpness(ToolGroup.Detail, 0), Clarity(ToolGroup.Detail), Noise(ToolGroup.Detail, 0), Vignette(ToolGroup.Detail),
    FaceLight(ToolGroup.Face), FaceHaze(ToolGroup.Face, 0), SkinSmooth(ToolGroup.Face, 0), SkinTone(ToolGroup.Face, 0), Eyes(ToolGroup.Face, 0), Lips(ToolGroup.Face, 0),
    AnimalFur(ToolGroup.Animal, 0), AnimalLight(ToolGroup.Animal), AnimalColor(ToolGroup.Animal), AnimalEyes(ToolGroup.Animal, 0),
    BackVibrance(ToolGroup.Background), BackSaturation(ToolGroup.Background), BackLight(ToolGroup.Background),
    BackClarity(ToolGroup.Background), BackSharpness(ToolGroup.Background, 0), BackBlur(ToolGroup.Background, 0);
}

/** An immutable set of slider positions. Zero values are never stored, so equal looks compare equal. */
data class Edits(val values: Map<Tool, Int> = emptyMap(), val crop: Int = 0, val straighten: Int = 0) {
    val isZero: Boolean get() = values.isEmpty() && crop == 0 && straighten == 0
    operator fun get(tool: Tool): Int = values[tool] ?: 0
    fun amount(tool: Tool): Float = get(tool) / 100f
    fun with(tool: Tool, value: Int): Edits {
        val bounded = value.coerceIn(tool.min, 100)
        return copy(values = if (bounded == 0) values - tool else values + (tool to bounded))
    }
    fun scaled(percent: Int): Edits = copy(values = values.mapValues { (it.value * percent.coerceIn(0, 100) / 100.0).roundToInt() }.filterValues { it != 0 })
    fun encode(): String = (Tool.entries.filter { it in values }.map { "${it.name}=${values[it]}" } +
        listOfNotNull(if (crop != 0) "Crop=$crop" else null, if (straighten != 0) "Straighten=$straighten" else null)).joinToString(";")

    companion object {
        fun of(vararg pairs: Pair<Tool, Int>): Edits = pairs.fold(Edits()) { edits, (tool, value) -> edits.with(tool, value) }
        /** Unknown or damaged entries are skipped rather than failing the photo. */
        fun decode(text: String): Edits = text.split(";").fold(Edits()) { edits, part ->
            val tool = Tool.entries.firstOrNull { it.name == part.substringBefore("=") }
            val value = part.substringAfter("=", "").toIntOrNull()
            if (value == null) edits else when (part.substringBefore("=")) {
                "Crop" -> edits.copy(crop = value.coerceIn(0, 80))
                "Straighten" -> edits.copy(straighten = value.coerceIn(-100, 100))
                else -> if (tool == null) edits else edits.with(tool, value)
            }
        }
    }
}

/** Stored for a photo whose sliders were all set to zero by hand, as opposed to "" = let the app decide. */
const val NO_EDITS = "none"

/** What the app measured in the photo. Luma values are 0..255. */
data class SceneInfo(
    val faces: Int = 0, val faceLuma: Int = 0, val mean: Int = 0, val low: Int = 0, val high: Int = 0,
    val backgroundShare: Int = 100, val natureShare: Int = 0, val clipped: Int = 0, val faceShare: Int = 0, val crushed: Int = 0,
    val animals: Int = 0, val animalFaces: Int = 0, val animalKind: Int = 0, val animalLuma: Int = 0,
    /** Brightness of the haze over the faces. */
    val faceVeil: Int = 0
) {
    fun encode() = listOf(faces, faceLuma, mean, low, high, backgroundShare, natureShare, clipped, faceShare, crushed,
        animals, animalFaces, animalKind, animalLuma, faceVeil).joinToString(",")
    companion object {
        fun decode(text: String): SceneInfo? {
            val v = text.split(",").mapNotNull { it.toIntOrNull() }
            // Photos processed before 0.4.0 have no animal values.
            if (v.size != 10 && v.size != 14 && v.size != 15) return null
            val old = SceneInfo(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9])
            return if (v.size == 10) old else old.copy(animals = v[10], animalFaces = v[11], animalKind = v[12], animalLuma = v[13], faceVeil = v.getOrElse(14) { 0 })
        }
    }
}

/** Auto picks a look from what is actually in the photo. */
fun resolveStyle(style: Style, scene: SceneInfo): Style = when {
    style != Style.Auto -> style
    scene.faces > 0 && scene.backgroundShare >= 35 -> Style.PortraitNature
    scene.faces > 0 -> Style.Portrait
    scene.animals > 0 -> Style.Animal
    scene.natureShare >= 20 -> Style.Nature
    else -> Style.Bright
}

/** Turns a look plus the measured scene into visible slider positions the user can then drag. */
fun autoEdits(requested: Style, scene: SceneInfo): Edits {
    val style = resolveStyle(requested, scene)
    if (style == Style.Original) return Edits()
    // Exposure in stops, from the measured mean towards a mid brightness. Night and high-key scenes move only part way.
    val ev = (log2(118.0 / scene.mean.coerceIn(12, 245)) * 2.2 * 0.5).coerceIn(-0.6, 1.1)
    var exposure = if (ev > 0) ev * (1.0 - scene.clipped / 25.0).coerceIn(0.35, 1.0) else ev
    if (style == Style.Bright) exposure += 0.18
    val range = scene.high - scene.low
    val contrast = ((190 - range) * 0.28).roundToInt().coerceIn(-10, 30)
    val shadows = ((60 - scene.low) * 0.35 + (110 - scene.mean) * 0.25).roundToInt().coerceIn(0, 40)
    val highlights = if (scene.high > 235) -((scene.high - 235) * 1.2 + scene.clipped * 2).roundToInt().coerceIn(10, 45) else 0
    val base = Edits.of(Tool.Exposure to (exposure * 50).roundToInt(), Tool.Contrast to contrast,
        Tool.Shadows to shadows, Tool.Highlights to highlights)

    // A face darker than the rest of the picture is backlit and needs its own light. A face that merely has
    // dark skin in an evenly lit picture gets only the gentle default.
    // Clear skin and hair have dark parts; when even the darkest are grey, there is haze. Without it the face gets darker.
    val haze = if (scene.faces == 0) 0 else ((scene.faceVeil - 34) * 1.6).roundToInt().coerceIn(0, 80)
    val faceLuma = (scene.faceLuma - scene.faceVeil * haze / 100.0 * 0.45).coerceAtLeast(10.0)
    val lifted = faceLuma * Math.pow(2.0, exposure / 2.2)
    val backlit = (scene.mean * 1.1 - faceLuma).coerceAtLeast(0.0) * 0.9
    val underexposed = (100 - lifted).coerceAtLeast(0.0) * 0.7
    val faceLight = if (scene.faces == 0) 0 else (12 + backlit + underexposed).roundToInt().coerceIn(12, 60)
    fun Edits.face() = if (scene.faces == 0) this else
        with(Tool.FaceLight, faceLight).with(Tool.FaceHaze, haze).with(Tool.SkinSmooth, 55).with(Tool.SkinTone, 15).with(Tool.Eyes, 35)
    // Dark fur opens up a little; a black animal stays black. Fur is made clearer, never smoothed like skin.
    val animalLight = ((85 - scene.animalLuma * Math.pow(2.0, exposure / 2.2)) * 0.55).roundToInt().coerceIn(0, 32)
    fun Edits.animal() = if (scene.animals == 0) this else
        with(Tool.AnimalFur, 45).with(Tool.AnimalLight, animalLight).with(Tool.AnimalColor, 25).with(Tool.AnimalEyes, if (scene.animalFaces > 0) 45 else 0)
    fun Edits.nature() = with(Tool.BackVibrance, 55).with(Tool.BackSaturation, 12).with(Tool.BackClarity, 35).with(Tool.BackSharpness, 50)
    return when (style) {
        Style.PortraitNature -> base.face().animal().nature()
        Style.Animal -> base.with(Tool.Contrast, contrast / 2).animal().nature()
        Style.Portrait -> base.with(Tool.Contrast, contrast / 2).with(Tool.Warmth, 6).with(Tool.Vibrance, 8).face().animal().with(Tool.BackBlur, 30)
        Style.Nature -> base.animal().nature().with(Tool.Contrast, contrast + 8)
        Style.Bright -> base.with(Tool.Vibrance, 18).with(Tool.Sharpness, 20)
        Style.Vivid -> base.with(Tool.Vibrance, 45).with(Tool.Saturation, 15).with(Tool.Contrast, contrast + 14).with(Tool.Clarity, 18).with(Tool.Sharpness, 25)
        Style.Mono -> base.with(Tool.Saturation, -100).with(Tool.Contrast, contrast + 18).with(Tool.Clarity, 20)
        else -> base.with(Tool.Vibrance, 8).with(Tool.Sharpness, 12)
    }
}

/** What was done to an exported photo, for showing it to the user and for reopening the editor. */
data class AppliedEdits(val scene: SceneInfo, val style: Style, val edits: Edits) {
    fun encode() = "${scene.encode()}|${style.name}|${edits.encode()}"
    companion object {
        fun decode(text: String): AppliedEdits? {
            val parts = text.split("|")
            if (parts.size != 3) return null
            return AppliedEdits(SceneInfo.decode(parts[0]) ?: return null, Style.from(parts[1]), Edits.decode(parts[2]))
        }
    }
}

/** Faces the user pointed out, kept behind the slider values as "@left,top,right,bottom" in thousandths of the picture. */
fun faceMarks(edits: String): List<FloatArray> = edits.split(";").filter { it.startsWith("@") }.mapNotNull { part ->
    val v = part.drop(1).split(",").mapNotNull { it.toIntOrNull()?.div(1000f) }
    if (v.size == 4 && v.all { it in 0f..1f } && v[2] > v[0] && v[3] > v[1]) v.toFloatArray() else null
}
fun withFaceMarks(edits: String, marks: List<FloatArray>): String =
    (listOf(edits) + marks.map { m -> "@" + m.joinToString(",") { (it * 1000).roundToInt().toString() } }).joinToString(";")
