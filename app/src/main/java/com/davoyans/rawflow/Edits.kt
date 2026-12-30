package com.davoyans.rawflow

import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.pow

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

enum class ToolGroup { Light, Color, Detail, Face, Animal, Background, Geometry, Gradient, Areas }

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
    BackClarity(ToolGroup.Background), BackSharpness(ToolGroup.Background, 0), BackBlur(ToolGroup.Background, 0),
    Teeth(ToolGroup.Face, 0), Blemish(ToolGroup.Face, 0);
}

/** Linear-light channel gains, relative to the camera white balance. */
data class WhiteBalance(val red: Float = 1f, val green: Float = 1f, val blue: Float = 1f) {
    init { require(listOf(red, green, blue).all { it.isFinite() && it in 0.25f..4f }) }
    val isNeutral: Boolean get() = red == 1f && green == 1f && blue == 1f
}

/** A graduated local adjustment, from full strength at the start to zero at the end. */
data class GradientEdit(
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val exposure: Int = -35, val contrast: Int = 0, val saturation: Int = 0, val clarity: Int = 0
) {
    init {
        require(listOf(x1, y1, x2, y2).all { it.isFinite() && it in 0f..1f })
        require((x1 - x2) * (x1 - x2) + (y1 - y2) * (y1 - y2) > 0.0001f)
        require(listOf(exposure, contrast, saturation, clarity).all { it in -100..100 })
    }
}

enum class DetectedAreaKind { Face, Eyes, Teeth, Animal, Nature, Sky, Object }
data class DetectedArea(val kind: DetectedAreaKind, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init { require(listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..1f } && right > left && bottom > top) }
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
}

internal fun polygonArea(kind: DetectedAreaKind, points: FloatArray): DetectedArea? {
    if (points.size < 6 || points.size % 2 != 0) return null
    val xs = points.filterIndexed { i, _ -> i % 2 == 0 }; val ys = points.filterIndexed { i, _ -> i % 2 == 1 }
    return runCatching { DetectedArea(kind, xs.min().coerceIn(0f, 1f), ys.min().coerceIn(0f, 1f), xs.max().coerceIn(0f, 1f), ys.max().coerceIn(0f, 1f)) }.getOrNull()
}

internal fun isSuppressed(area: DetectedArea, suppressed: List<DetectedArea>): Boolean = suppressed.any {
    it.kind == area.kind && it.contains((area.left + area.right) / 2, (area.top + area.bottom) / 2)
}

enum class LocalAreaKind { Object, Animal, Nature, Sky, Face, Eyes, Teeth, Subject }

/** A hand-drawn rectangular adjustment in uncropped image coordinates. */
data class LocalArea(val left: Float, val top: Float, val right: Float, val bottom: Float,
    val exposure: Int = 0, val contrast: Int = 0, val saturation: Int = 0, val clarity: Int = 0, val density: Int = 100, val kind: LocalAreaKind = LocalAreaKind.Object,
    val highlights: Int = 0, val shadows: Int = 0, val warmth: Int = 0, val tint: Int = 0, val texture: Int = 0, val dehaze: Int = 0, val subjectSize: Int = 0) {
    init {
        require(listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..1f })
        require(right > left && bottom > top)
        require(listOf(exposure, contrast, saturation, clarity, highlights, shadows, warmth, tint, texture, dehaze, subjectSize).all { it in -100..100 } && density in 0..100)
    }
    fun weight(x: Float, y: Float): Float {
        if (x < left || x > right || y < top || y > bottom) return 0f
        val edge = minOf((x - left) / (right - left), (right - x) / (right - left),
            (y - top) / (bottom - top), (bottom - y) / (bottom - top))
        return (edge / 0.1f).coerceIn(0f, 1f) * density / 100f
    }
}

/** An immutable set of slider positions. Zero values are never stored, so equal looks compare equal. */
/** Amount trimmed from each edge, as a percentage of the centered, straightened image. */
data class CropEdges(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0) {
    init { require(listOf(left, top, right, bottom).all { it in 0..90 } && left + right <= 90 && top + bottom <= 90) }
}

data class Edits(val values: Map<Tool, Int> = emptyMap(), val crop: Int = 0, val straighten: Int = 0, val cropEdges: CropEdges = CropEdges(), val whiteBalance: WhiteBalance = WhiteBalance(), val gradient: GradientEdit? = null, val areas: List<LocalArea> = emptyList(), val suppressed: List<DetectedArea> = emptyList()) {
    val isZero: Boolean get() = values.isEmpty() && crop == 0 && straighten == 0 && cropEdges == CropEdges() && whiteBalance.isNeutral && gradient == null && areas.isEmpty() && suppressed.isEmpty()
    operator fun get(tool: Tool): Int = values[tool] ?: 0
    fun amount(tool: Tool): Float = get(tool) / 100f
    fun with(tool: Tool, value: Int): Edits {
        val bounded = value.coerceIn(tool.min, 100)
        return copy(values = if (bounded == 0) values - tool else values + (tool to bounded))
    }
    fun scaled(percent: Int): Edits {
        val strength = percent.coerceIn(0, 100) / 100f
        return copy(values = values.mapValues { (it.value * strength).roundToInt() }.filterValues { it != 0 },
            whiteBalance = WhiteBalance(whiteBalance.red.pow(strength), whiteBalance.green.pow(strength), whiteBalance.blue.pow(strength)))
    }
    fun encode(): String = (Tool.entries.filter { it in values }.map { "${it.name}=${values[it]}" } +
        listOfNotNull(if (crop != 0) "Crop=$crop" else null, if (straighten != 0) "Straighten=$straighten" else null,
            if (cropEdges != CropEdges()) "CropEdges=${cropEdges.left},${cropEdges.top},${cropEdges.right},${cropEdges.bottom}" else null,
            if (!whiteBalance.isNeutral) "WB=${whiteBalance.red},${whiteBalance.green},${whiteBalance.blue}" else null,
            gradient?.let { "Gradient=${it.x1},${it.y1},${it.x2},${it.y2},${it.exposure},${it.contrast},${it.saturation},${it.clarity}" }) + areas.map { "Area=${it.left},${it.top},${it.right},${it.bottom},${it.exposure},${it.contrast},${it.saturation},${it.clarity},${it.density},${it.kind.name},${it.highlights},${it.shadows},${it.warmth},${it.tint},${it.texture},${it.dehaze},${it.subjectSize}" } + suppressed.map { "Suppress=${it.kind.name},${it.left},${it.top},${it.right},${it.bottom}" }).joinToString(";")

    companion object {
        fun of(vararg pairs: Pair<Tool, Int>): Edits = pairs.fold(Edits()) { edits, (tool, value) -> edits.with(tool, value) }
        /** Unknown or damaged entries are skipped rather than failing the photo. */
        fun decode(text: String): Edits = text.split(";").fold(Edits()) { edits, part ->
            if (part.startsWith("Suppress=")) {
                val p = part.substringAfter("=").split(",")
                val area = if (p.size == 5) runCatching { DetectedArea(DetectedAreaKind.valueOf(p[0]), p[1].toFloat(), p[2].toFloat(), p[3].toFloat(), p[4].toFloat()) }.getOrNull() else null
                return@fold if (area == null) edits else edits.copy(suppressed = edits.suppressed + area)
            }
            if (part.startsWith("Area=")) {
                val p = part.substringAfter("=").split(",")
                val area = if (p.size == 9 || p.size == 10 || p.size == 16 || p.size == 17) runCatching { LocalArea(p[0].toFloat(), p[1].toFloat(), p[2].toFloat(), p[3].toFloat(), p[4].toInt(), p[5].toInt(), p[6].toInt(), p[7].toInt(), p[8].toInt(), if (p.size >= 10) LocalAreaKind.valueOf(p[9]) else LocalAreaKind.Object,
                    if (p.size >= 16) p[10].toInt() else 0, if (p.size >= 16) p[11].toInt() else 0, if (p.size >= 16) p[12].toInt() else 0, if (p.size >= 16) p[13].toInt() else 0, if (p.size >= 16) p[14].toInt() else 0, if (p.size >= 16) p[15].toInt() else 0, if (p.size == 17) p[16].toInt() else 0) }.getOrNull() else null
                return@fold if (area == null) edits else edits.copy(areas = edits.areas + area)
            }
            if (part.startsWith("Gradient=")) {
                val parts = part.substringAfter("=").split(",")
                if (parts.size == 8) {
                    val gradient = runCatching { GradientEdit(parts[0].toFloat(), parts[1].toFloat(), parts[2].toFloat(), parts[3].toFloat(),
                        parts[4].toInt(), parts[5].toInt(), parts[6].toInt(), parts[7].toInt()) }.getOrNull()
                    if (gradient != null) return@fold edits.copy(gradient = gradient)
                }
                return@fold edits
            }
            if (part.startsWith("CropEdges=")) {
                val parts = part.substringAfter("=").split(",")
                val edges = if (parts.size == 4) runCatching { CropEdges(parts[0].toInt(), parts[1].toInt(), parts[2].toInt(), parts[3].toInt()) }.getOrNull() else null
                return@fold if (edges == null) edits else edits.copy(cropEdges = edges)
            }
            if (part.startsWith("WB=")) {
                val channels = part.substringAfter("=").split(",").map { it.toFloatOrNull() }
                if (channels.size == 3 && channels.all { it != null && it.isFinite() && it in 0.25f..4f })
                    return@fold edits.copy(whiteBalance = WhiteBalance(channels[0]!!, channels[1]!!, channels[2]!!))
                return@fold edits
            }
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

internal fun areaPolygon(area: LocalArea): FloatArray = FloatArray(48) { i ->
    val angle = (i / 2) * 2.0 * Math.PI / 24
    if (i % 2 == 0) (area.left + area.right) / 2 + (area.right - area.left) / 2 * kotlin.math.cos(angle).toFloat()
    else (area.top + area.bottom) / 2 + (area.bottom - area.top) / 2 * kotlin.math.sin(angle).toFloat()
}
internal fun manualEyeRegions(edits: Edits): List<FloatArray> = edits.areas.filter { it.kind == LocalAreaKind.Eyes }.map(::areaPolygon)

internal fun manualFaceRegions(edits: Edits): List<FloatArray> = edits.areas.filter { it.kind == LocalAreaKind.Face }.map { floatArrayOf(it.left, it.top, it.right, it.bottom) }

/** Stored for a photo whose sliders were all set to zero by hand, as opposed to "" = let the app decide. */
const val NO_EDITS = "none"

/** What the app measured in the photo. Luma values are 0..255. */
data class SceneInfo(
    val faces: Int = 0, val faceLuma: Int = 0, val mean: Int = 0, val low: Int = 0, val high: Int = 0,
    val backgroundShare: Int = 100, val natureShare: Int = 0, val clipped: Int = 0, val faceShare: Int = 0, val crushed: Int = 0,
    val animals: Int = 0, val animalFaces: Int = 0, val animalKind: Int = 0, val animalLuma: Int = 0,
    /** Brightness of the haze over the faces. */
    val faceVeil: Int = 0,
    val skinRedGreen: Int = 0, val skinBlueGreen: Int = 0
) {
    fun encode() = listOf(faces, faceLuma, mean, low, high, backgroundShare, natureShare, clipped, faceShare, crushed,
        animals, animalFaces, animalKind, animalLuma, faceVeil, skinRedGreen, skinBlueGreen).joinToString(",")
    companion object {
        fun decode(text: String): SceneInfo? {
            val v = text.split(",").mapNotNull { it.toIntOrNull() }
            // Photos processed before 0.4.0 have no animal values.
            if (v.size != 10 && v.size != 14 && v.size != 15 && v.size != 17) return null
            val old = SceneInfo(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9])
            return if (v.size == 10) old else old.copy(animals = v[10], animalFaces = v[11], animalKind = v[12], animalLuma = v[13], faceVeil = v.getOrElse(14) { 0 }, skinRedGreen = v.getOrElse(15) { 0 }, skinBlueGreen = v.getOrElse(16) { 0 })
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

    // Face-specific retouching is opt-in; the global tone and color recipe stays unchanged.
    fun Edits.face() = this
    // Dark fur opens up a little; a black animal stays black. Fur is made clearer, never smoothed like skin.
    val animalLight = ((85 - scene.animalLuma * Math.pow(2.0, exposure / 2.2)) * 0.55).roundToInt().coerceIn(0, 32)
    fun Edits.animal() = if (scene.animals == 0) this else
        with(Tool.AnimalFur, 45).with(Tool.AnimalLight, animalLight).with(Tool.AnimalColor, 25).with(Tool.AnimalEyes, if (scene.animalFaces > 0) 45 else 0)
    fun Edits.nature() = with(Tool.BackVibrance, 55).with(Tool.BackSaturation, 12).with(Tool.BackClarity, 35).with(Tool.BackSharpness, 50)
    val balance = if (style == Style.Portrait || style == Style.PortraitNature) skinBalance(scene.skinRedGreen / 10000f, scene.skinBlueGreen / 10000f) else null
    val result = when (style) {
        Style.PortraitNature -> base.face().animal().nature()
        Style.Animal -> base.with(Tool.Contrast, contrast / 2).animal().nature()
        Style.Portrait -> base.with(Tool.Contrast, contrast / 2).with(Tool.Warmth, if (balance == null) 6 else 0).with(Tool.Vibrance, 8).face().animal().with(Tool.BackBlur, 30)
        Style.Nature -> base.animal().nature().with(Tool.Contrast, contrast + 8)
        Style.Bright -> base.with(Tool.Vibrance, 18).with(Tool.Sharpness, 20)
        Style.Vivid -> base.with(Tool.Vibrance, 45).with(Tool.Saturation, 15).with(Tool.Contrast, contrast + 14).with(Tool.Clarity, 18).with(Tool.Sharpness, 25)
        Style.Mono -> base.with(Tool.Saturation, -100).with(Tool.Contrast, contrast + 18).with(Tool.Clarity, 20)
        else -> base.with(Tool.Vibrance, 8).with(Tool.Sharpness, 12)
    }
    return if (balance == null) result else result.copy(whiteBalance = balance)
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

/** Regions are stored in thousandths, alongside the non-destructive edits. */
private fun markedRegions(edits: String, prefix: String): List<FloatArray> = edits.split(";").filter { it.startsWith(prefix) }.mapNotNull { part ->
    val v = part.drop(prefix.length).split(",").mapNotNull { it.toIntOrNull()?.div(1000f) }
    if (v.size == 4 && v.all { it in 0f..1f } && v[2] > v[0] && v[3] > v[1]) v.toFloatArray() else null
}
fun faceMarks(edits: String): List<FloatArray> = markedRegions(edits, "@")
fun faceExclusions(edits: String): List<FloatArray> = markedRegions(edits, "!")
fun withFaceMarks(edits: String, marks: List<FloatArray>): String =
    (listOf(edits) + marks.map { m -> "@" + m.joinToString(",") { (it * 1000).roundToInt().toString() } }).joinToString(";")
fun withFaceExclusions(edits: String, exclusions: List<FloatArray>): String =
    (listOf(edits) + exclusions.map { m -> "!" + m.joinToString(",") { (it * 1000).roundToInt().toString() } }).joinToString(";")

/** Reject a detection when its center is inside a user-designated non-face region. */
fun faceIsExcluded(face: FloatArray, exclusions: List<FloatArray>): Boolean {
    val x = (face[0] + face[2]) / 2; val y = (face[1] + face[3]) / 2
    return exclusions.any { x in it[0]..it[2] && y in it[1]..it[3] }
}
