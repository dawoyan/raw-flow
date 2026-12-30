package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

internal val LOOKS = listOf(Style.Auto, Style.PortraitNature, Style.Portrait, Style.Nature, Style.Animal, Style.Bright, Style.Vivid, Style.Natural, Style.Mono)
private const val PREVIEW_EDGE = 1280

private fun groupLabel(group: ToolGroup) = when (group) {
    ToolGroup.Light -> R.string.group_light
    ToolGroup.Color -> R.string.group_color
    ToolGroup.Detail -> R.string.group_detail
    ToolGroup.Face -> R.string.group_face
    ToolGroup.Animal -> R.string.group_animal
    ToolGroup.Background -> R.string.group_background
    ToolGroup.Geometry -> R.string.group_geometry
    ToolGroup.Gradient -> R.string.group_gradient
    ToolGroup.Areas -> R.string.group_local_areas
}

private fun toolLabel(tool: Tool) = when (tool) {
    Tool.Exposure -> R.string.tool_exposure
    Tool.Contrast -> R.string.tool_contrast
    Tool.Highlights -> R.string.tool_highlights
    Tool.Shadows -> R.string.tool_shadows
    Tool.Whites -> R.string.tool_whites
    Tool.Blacks -> R.string.tool_blacks
    Tool.Warmth -> R.string.tool_warmth
    Tool.Tint -> R.string.tool_tint
    Tool.Vibrance -> R.string.tool_vibrance
    Tool.Saturation -> R.string.tool_saturation
    Tool.Sharpness -> R.string.tool_sharpness
    Tool.Clarity -> R.string.tool_clarity
    Tool.Noise -> R.string.tool_noise
    Tool.Vignette -> R.string.tool_vignette
    Tool.FaceLight -> R.string.tool_face_light
    Tool.FaceHaze -> R.string.tool_face_haze
    Tool.SkinSmooth -> R.string.tool_skin_smooth
    Tool.SkinTone -> R.string.tool_skin_tone
    Tool.Eyes -> R.string.tool_eyes
    Tool.Lips -> R.string.tool_lips
    Tool.Teeth -> R.string.area_teeth
    Tool.Blemish -> R.string.tool_blemish
    Tool.AnimalFur -> R.string.tool_animal_fur
    Tool.AnimalLight -> R.string.tool_animal_light
    Tool.AnimalColor -> R.string.tool_animal_color
    Tool.AnimalEyes -> R.string.tool_animal_eyes
    Tool.BackVibrance -> R.string.tool_back_vibrance
    Tool.BackSaturation -> R.string.tool_back_saturation
    Tool.BackLight -> R.string.tool_back_light
    Tool.BackClarity -> R.string.tool_back_clarity
    Tool.BackSharpness -> R.string.tool_back_sharpness
    Tool.BackBlur -> R.string.tool_back_blur
}

private class Workbench(val marks: String, val suppressed: List<DetectedArea>, val manualFaces: List<LocalArea>, val manualEyes: List<LocalArea>, val pixels: IntArray, val width: Int, val height: Int, val layers: PhotoLayers, val original: ImageBitmap) {
    val draftWidth = (width / 2).coerceAtLeast(1); val draftHeight = (height / 2).coerceAtLeast(1)
    val draft = IntArray(draftWidth * draftHeight) { pixels[(it / draftWidth * 2).coerceAtMost(height - 1) * width + (it % draftWidth * 2).coerceAtMost(width - 1)] }
}

private fun drawEdits(pixels: IntArray, width: Int, height: Int, layers: PhotoLayers, edits: Edits, blemishes: List<BlemishDetector.Patch> = emptyList()): ImageBitmap {
    val base = Bitmap.createBitmap(renderPreview(pixels, width, height, layers, edits, blemishes), width, height, Bitmap.Config.ARGB_8888)
    val output = applyGeometry(base, edits)
    if (output !== base) base.recycle()
    return output.asImageBitmap()
}

private fun openWorkbench(photo: Photo, marks: String, suppressed: List<DetectedArea>, manualFaces: List<LocalArea>, manualEyes: List<LocalArea>): Workbench {
    DebugLog.add("editor", "opened photo ${photo.id} ${photo.displayName} ${photo.width}x${photo.height}, marked faces: ${marks.ifEmpty { "none" }}")
    val bitmap = boundedBitmap(ImageDecoder.createSource(File(photo.path)), PREVIEW_EDGE)
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return Workbench(marks, suppressed, manualFaces, manualEyes, pixels, bitmap.width, bitmap.height, analyzePhoto(bitmap, faceMarks(marks), faceExclusions(marks), suppressed, manualEyes.map(::areaPolygon), manualFaces.map { floatArrayOf(it.left, it.top, it.right, it.bottom) }, includeGeneric = true), bitmap.asImageBitmap())
}

private fun between(a: Edits, b: Edits, t: Float): Edits =
    if (t >= 1f) b else Tool.entries.fold(Edits(crop = (a.crop + (b.crop - a.crop) * t).roundToInt(),
        straighten = (a.straighten + (b.straighten - a.straighten) * t).roundToInt(), cropEdges = a.cropEdges,
        whiteBalance = WhiteBalance(
            a.whiteBalance.red + (b.whiteBalance.red - a.whiteBalance.red) * t,
            a.whiteBalance.green + (b.whiteBalance.green - a.whiteBalance.green) * t,
            a.whiteBalance.blue + (b.whiteBalance.blue - a.whiteBalance.blue) * t), gradient = a.gradient, areas = a.areas, suppressed = a.suppressed)) { e, tool -> e.with(tool, (a[tool] + (b[tool] - a[tool]) * t).roundToInt()) }

private fun subjectPicture(layers: PhotoLayers, area: LocalArea): ImageBitmap? {
    val subject = layers.subject ?: return null
    val mask = adjustedSubjectMask(subject, layers.w, layers.h, area.subjectSize)
    val pixels = IntArray(mask.size) { i -> ((mask[i] * 100).roundToInt().coerceIn(0, 100) shl 24) or 0xFF4833 }
    return Bitmap.createBitmap(pixels, layers.w, layers.h, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Colours detected features; undetected pixels remain transparent. */
private fun areaPicture(layers: PhotoLayers): ImageBitmap {
    val out = areaOverlayPixels(layers.w * layers.h, layers.eyes, layers.animalEyes, layers.lips, layers.skin, layers.animal)
    return Bitmap.createBitmap(out, layers.w, layers.h, Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
private fun sceneText(scene: SceneInfo): String {
    val animals = when {
        scene.animals == 0 -> ""
        scene.animals > 1 -> stringResource(R.string.found_animals, scene.animals)
        else -> stringResource(animalLabel(AnimalKind.entries.getOrElse(scene.animalKind) { AnimalKind.Other }))
    } + if (scene.animalFaces > 0) " · " + stringResource(R.string.found_animal_face) else ""
    if (scene.faces == 0 && scene.animals > 0) return animals + " · " + stringResource(R.string.found_background, scene.backgroundShare)
    if (scene.faces == 0) return stringResource(if (scene.natureShare >= 20) R.string.found_nature else R.string.found_no_faces)
    val faces = pluralStringResource(R.plurals.found_faces, scene.faces, scene.faces)
    val dark = if (scene.faceLuma < 95) " · " + stringResource(R.string.found_dark_face) else ""
    return faces + dark + (if (animals.isEmpty()) "" else " · $animals") + " · " + stringResource(R.string.found_background, scene.backgroundShare)
}

private fun animalLabel(kind: AnimalKind) = when (kind) {
    AnimalKind.Cat -> R.string.animal_cat
    AnimalKind.Dog -> R.string.animal_dog
    AnimalKind.Bird -> R.string.animal_bird
    AnimalKind.Horse -> R.string.animal_horse
    AnimalKind.Other -> R.string.animal_other
}

private fun signed(value: Int) = if (value > 0) "+$value" else value.toString()

/** Tells the user exactly what was found and changed in the exported photo. */
@Composable
internal fun AppliedReport(photo: Photo) {
    val applied = remember(photo.applied) { AppliedEdits.decode(photo.applied) } ?: return
    Surface(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("applied-report"), color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(if (photo.edits.isEmpty()) R.string.report_auto else R.string.report_manual, stringResource(styleLabel(applied.style.name))),
                style = MaterialTheme.typography.titleSmall)
            Text(sceneText(applied.scene), style = MaterialTheme.typography.bodySmall)
            val changes = Tool.entries.filter { applied.edits[it] != 0 }.map { stringResource(toolLabel(it)) + " " + signed(applied.edits[it]) }
            Text(changes.joinToString(" · ").ifEmpty { stringResource(R.string.no_correction) }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
internal fun DebugButton() {
    val context = androidx.compose.ui.platform.LocalContext.current
    TextButton(onClick = { DebugLog.copy(context) }) { Text(stringResource(R.string.debug_copy)) }
}

@Composable
internal fun EditorScreen(photo: Photo, onClose: () -> Unit, onSave: (style: String, edits: String, replace: Boolean) -> Unit) {
    var balanceMessage by remember { mutableStateOf(false) }
    var failed by remember(photo.id) { mutableStateOf(false) }
    // Faces pointed out by hand, in the form they are stored.
    var marks by rememberSaveable(photo.id) { mutableStateOf(withFaceExclusions(withFaceMarks("", faceMarks(photo.edits)), faceExclusions(photo.edits))) }
    var marking by remember(photo.id) { mutableStateOf(false) }
    var rejectingFace by remember(photo.id) { mutableStateOf(false) }
    var drawingArea by remember(photo.id) { mutableStateOf(false) }
    var selectedArea by remember(photo.id) { mutableIntStateOf(0) }
    var selectedDetection by remember(photo.id) { mutableIntStateOf(-1) }
    var pendingArea by remember(photo.id) { mutableStateOf<LocalArea?>(null) }
    var pendingDetection by remember(photo.id) { mutableStateOf<DetectedArea?>(null) }
    var suggestedArea by remember(photo.id) { mutableStateOf<AreaSuggestion?>(null) }
    var suggestingArea by remember(photo.id) { mutableStateOf(false) }
    var drawingGradient by remember(photo.id) { mutableStateOf(false) }
    var newFace by remember(photo.id) { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var edits by remember(photo.id) { mutableStateOf(Edits.decode(photo.edits)) }
    var editsInitialized by remember(photo.id) { mutableStateOf(false) }
    val manualFaces = edits.areas.filter { it.kind == LocalAreaKind.Face }
    val manualEyes = edits.areas.filter { it.kind == LocalAreaKind.Eyes }
    val bench by produceState<Workbench?>(null, photo.id, marks, edits.suppressed, manualFaces, manualEyes) {
        value = try { withContext(Dispatchers.IO) { openWorkbench(photo, marks, edits.suppressed, manualFaces, manualEyes) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DebugLog.error("editor", "opening photo ${photo.id}", e); failed = true; null }
        catch (_: OutOfMemoryError) { failed = true; null }
    }
    var look by remember(photo.id) { mutableStateOf(Style.Auto) }
    var history by remember(photo.id) { mutableStateOf(emptyList<Pair<Style, Edits>>()) }
    var future by remember(photo.id) { mutableStateOf(emptyList<Pair<Style, Edits>>()) }
    var group by remember { mutableStateOf(ToolGroup.Light) }
    var initialGroupSet by remember(photo.id) { mutableStateOf(false) }
    var compare by remember { mutableStateOf(false) }
    var areas by remember { mutableStateOf(false) }
    var split by remember(photo.id) { mutableFloatStateOf(0f) }
    var holding by remember { mutableStateOf(false) }
    var rendered by remember(photo.id) { mutableStateOf<ImageBitmap?>(null) }
    val scope = rememberCoroutineScope()
    // Survives screen rotation, unlike the decoded photo.
    var saved by rememberSaveable(photo.id) { mutableStateOf("") }
    var savedLook by rememberSaveable(photo.id) { mutableStateOf("") }
    // Where moving sliders are heading; what counts if the user saves before they arrive.
    var goal by remember(photo.id) { mutableStateOf<Edits?>(null) }
    var motion by remember { mutableStateOf<Job?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var geometryDragging by remember { mutableStateOf(false) }
    val close: () -> Unit = { if (history.isEmpty()) onClose() else leaving = true }
    BackHandler(onBack = close)

    fun checkpoint() {
        history = (history + (look to (goal ?: edits))).takeLast(40)
        future = emptyList()
    }
    /** The sliders visibly travel to the new positions and the photo follows them. */
    fun glide(target: Edits) {
        motion?.cancel()
        val from = edits
        goal = target
        motion = scope.launch { animate(0f, 1f, animationSpec = tween(500)) { t, _ -> edits = between(from, target, t) } }
    }
    LaunchedEffect(bench) {
        val b = bench ?: return@LaunchedEffect
        look = Style.from(savedLook.ifEmpty { photo.style })
        val previous = AppliedEdits.decode(photo.applied)
        val scene = b.layers.scene
        edits = when {
            newFace -> { checkpoint(); newFace = false; goal = null; autoEdits(look, scene).copy(crop = edits.crop, straighten = edits.straighten, cropEdges = edits.cropEdges, whiteBalance = edits.whiteBalance, gradient = edits.gradient, areas = edits.areas, suppressed = edits.suppressed) }
            editsInitialized -> edits
            saved.isNotEmpty() -> Edits.decode(saved)
            photo.edits.isNotEmpty() -> Edits.decode(photo.edits)
            // Older versions missed faces; then their automatic values are not worth keeping.
            previous != null && previous.scene.faces == scene.faces && previous.scene.animals == scene.animals -> previous.edits
            else -> autoEdits(look, scene)
        }
        editsInitialized = true
        if (!initialGroupSet) {
            group = if (b.layers.scene.faces > 0) ToolGroup.Face else if (b.layers.scene.animals > 0) ToolGroup.Animal else ToolGroup.Light
            initialGroupSet = true
        }
        var slow = false
        snapshotFlow { edits }.conflate().collect { current ->
            saved = current.encode().ifEmpty { NO_EDITS }; savedLook = look.name
            val blemishes = if (current[Tool.Blemish] > 0) withContext(Dispatchers.IO) { BlemishProcessing.analyze(photo, marks, current) } else emptyList()
            // On a slow phone a half-size picture follows the finger and the sharp one appears when the slider rests.
            if (slow) rendered = withContext(Dispatchers.Default) { drawEdits(b.draft, b.draftWidth, b.draftHeight, b.layers, current, blemishes) }
            if (!slow || edits == current) {
                val started = System.nanoTime()
                rendered = withContext(Dispatchers.Default) { drawEdits(b.pixels, b.width, b.height, b.layers, current, blemishes) }
                slow = System.nanoTime() - started > 70_000_000L
            }
        }
    }
    // Wipe from the original to the improved photo once, so the difference is seen.
    var revealed by remember(photo.id) { mutableStateOf(false) }
    LaunchedEffect(rendered != null) {
        if (rendered != null && !revealed) { revealed = true; animate(1f, 0f, animationSpec = tween(1100)) { v, _ -> if (!compare) split = v } }
    }

    val b = bench; val after = rendered
    val visibleDetections = b?.layers?.detectedAreas.orEmpty().filterNot { found ->
        val kind = when (found.kind) { DetectedAreaKind.Face -> LocalAreaKind.Face; DetectedAreaKind.Eyes -> LocalAreaKind.Eyes; DetectedAreaKind.Teeth -> LocalAreaKind.Teeth; DetectedAreaKind.Animal -> LocalAreaKind.Animal; DetectedAreaKind.Nature -> LocalAreaKind.Nature; DetectedAreaKind.Sky -> LocalAreaKind.Sky; DetectedAreaKind.Object -> LocalAreaKind.Object }
        val cx = (found.left + found.right) / 2; val cy = (found.top + found.bottom) / 2
        edits.areas.any { it.kind == kind && cx in it.left..it.right && cy in it.top..it.bottom }
    }
    val picture: @Composable (Modifier) -> Unit = { area ->
        Box(area.background(Color(0xFF0B0D10)), contentAlignment = Alignment.Center) {
            if (failed) Text(stringResource(R.string.preview_unavailable), color = Color.White)
            else if (b == null || after == null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text(stringResource(R.string.editor_analyzing), color = Color.White, modifier = Modifier.padding(12.dp))
            } else {
                val before = remember(b, edits.crop, edits.straighten, edits.cropEdges) { applyGeometry(b.original.asAndroidBitmap(), edits).asImageBitmap() }
                val subjectArea = edits.areas.getOrNull(selectedArea)?.takeIf { group == ToolGroup.Areas && selectedDetection < 0 && it.kind == LocalAreaKind.Subject }
                val overlay = remember(b, areas, edits.crop, edits.straighten, edits.cropEdges, subjectArea) {
                    val mask = if (subjectArea != null) subjectPicture(b.layers, subjectArea) else if (areas) areaPicture(b.layers) else null
                    mask?.let { applyGeometry(it.asAndroidBitmap(), edits).asImageBitmap() }
                }
                ComparePicture(before, after, overlay, split = if (holding) 1f else split, onSplit = { split = it }, compare = compare, onHold = { holding = it },
                    areaPolygons = if (group == ToolGroup.Areas && !drawingArea) (edits.areas.map { if (it.kind == LocalAreaKind.Subject) emptyList() else listOf(it.left to it.top, it.right to it.top, it.right to it.bottom, it.left to it.bottom) } + visibleDetections.map { listOf(it.left to it.top, it.right to it.top, it.right to it.bottom, it.left to it.bottom) }).map { polygon ->
                        polygon.map { (x, y) -> pointFromOriginal(x, y, b.width, b.height, edits) }
                    } else emptyList(), selectedArea = if (selectedDetection >= 0) edits.areas.size + selectedDetection else selectedArea,
                    areaActive = edits.areas.map { area -> when (area.kind) {
                        LocalAreaKind.Face -> Tool.entries.any { it.group == ToolGroup.Face && edits[it] != 0 }
                        LocalAreaKind.Eyes -> edits[Tool.Eyes] != 0
                        LocalAreaKind.Teeth -> edits[Tool.Teeth] != 0
                        else -> area.density > 0 && listOf(area.exposure, area.contrast, area.highlights, area.shadows, area.warmth, area.tint, area.saturation, area.clarity, area.texture, area.dehaze).any { it != 0 }
                    } } + visibleDetections.map { area -> when (area.kind) {
                        DetectedAreaKind.Face -> Tool.entries.any { it.group == ToolGroup.Face && edits[it] != 0 }
                        DetectedAreaKind.Eyes -> edits[Tool.Eyes] != 0
                        DetectedAreaKind.Teeth -> edits[Tool.Teeth] != 0
                        DetectedAreaKind.Animal -> Tool.entries.any { it.group == ToolGroup.Animal && edits[it] != 0 }
                        DetectedAreaKind.Nature, DetectedAreaKind.Sky, DetectedAreaKind.Object -> false
                    } },
                    onAreaGesture = if (group != ToolGroup.Areas || drawingArea) null else { index, start, end ->
                        if (index >= edits.areas.size) selectedDetection = index - edits.areas.size else selectedDetection = -1
                        val detection = visibleDetections.getOrNull(index - edits.areas.size)
                        if (detection != null) {
                            val a = pointToOriginal(start.x, start.y, b.width, b.height, edits)
                            val z = pointToOriginal(end.x, end.y, b.width, b.height, edits)
                            val rawDx = z.first - a.first; val rawDy = z.second - a.second
                            if (kotlin.math.abs(rawDx) + kotlin.math.abs(rawDy) > .002f) {
                                val kind = when (detection.kind) { DetectedAreaKind.Face -> LocalAreaKind.Face; DetectedAreaKind.Eyes -> LocalAreaKind.Eyes; DetectedAreaKind.Teeth -> LocalAreaKind.Teeth; DetectedAreaKind.Animal -> LocalAreaKind.Animal; DetectedAreaKind.Nature -> LocalAreaKind.Nature; DetectedAreaKind.Sky -> LocalAreaKind.Sky; DetectedAreaKind.Object -> LocalAreaKind.Object }
                                val nearLeft = kotlin.math.abs(a.first - detection.left) < .06f; val nearRight = kotlin.math.abs(a.first - detection.right) < .06f
                                val nearTop = kotlin.math.abs(a.second - detection.top) < .06f; val nearBottom = kotlin.math.abs(a.second - detection.bottom) < .06f
                                val resize = (nearLeft || nearRight) && (nearTop || nearBottom)
                                val dx = if (resize) rawDx else rawDx.coerceIn(-detection.left, 1f - detection.right)
                                val dy = if (resize) rawDy else rawDy.coerceIn(-detection.top, 1f - detection.bottom)
                                val left = if (resize) { if (nearLeft) (detection.left + dx).coerceIn(0f, detection.right - .01f) else detection.left } else detection.left + dx
                                val right = if (resize) { if (nearRight) (detection.right + dx).coerceIn(detection.left + .01f, 1f) else detection.right } else detection.right + dx
                                val top = if (resize) { if (nearTop) (detection.top + dy).coerceIn(0f, detection.bottom - .01f) else detection.top } else detection.top + dy
                                val bottom = if (resize) { if (nearBottom) (detection.bottom + dy).coerceIn(detection.top + .01f, 1f) else detection.bottom } else detection.bottom + dy
                                val replacement = LocalArea(left, top, right, bottom, kind = kind,
                                    exposure = if (kind == LocalAreaKind.Animal) (edits[Tool.AnimalLight] * .65f).roundToInt() else 0,
                                    saturation = if (kind == LocalAreaKind.Animal) (edits[Tool.AnimalColor] * .6f).roundToInt() else 0,
                                    clarity = if (kind == LocalAreaKind.Animal) (edits[Tool.AnimalFur] * .7f).roundToInt() else 0)
                                checkpoint(); motion?.cancel(); val current = goal ?: edits
                                edits = current.copy(suppressed = current.suppressed + detection, areas = current.areas + replacement); goal = null
                                selectedArea = edits.areas.lastIndex; selectedDetection = -1
                            }
                        }
                        val local = if (detection == null) edits.areas.getOrNull(index) else null
                        if (local != null) {
                            selectedArea = index
                            val a = pointToOriginal(start.x, start.y, b.width, b.height, edits)
                            val z = pointToOriginal(end.x, end.y, b.width, b.height, edits)
                            val dx = z.first - a.first; val dy = z.second - a.second
                            if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > .002f) {
                                val nearRight = kotlin.math.abs(a.first - local.right) < .06f
                                val nearLeft = kotlin.math.abs(a.first - local.left) < .06f
                                val nearBottom = kotlin.math.abs(a.second - local.bottom) < .06f
                                val nearTop = kotlin.math.abs(a.second - local.top) < .06f
                                val changed = if ((nearLeft || nearRight) && (nearTop || nearBottom)) {
                                    local.copy(left = if (nearLeft) (local.left + dx).coerceIn(0f, local.right - .01f) else local.left,
                                        right = if (nearRight) (local.right + dx).coerceIn(local.left + .01f, 1f) else local.right,
                                        top = if (nearTop) (local.top + dy).coerceIn(0f, local.bottom - .01f) else local.top,
                                        bottom = if (nearBottom) (local.bottom + dy).coerceIn(local.top + .01f, 1f) else local.bottom)
                                } else {
                                    val x = dx.coerceIn(-local.left, 1f - local.right); val y = dy.coerceIn(-local.top, 1f - local.bottom)
                                    local.copy(left = local.left + x, right = local.right + x, top = local.top + y, bottom = local.bottom + y)
                                }
                                checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(areas = (goal ?: edits).areas.toMutableList().also { it[index] = changed }); goal = null
                            }
                        }
                    },
                    onMark = if (!marking && !rejectingFace && !drawingArea) null else { box ->
                        val original = markToOriginal(box, b.width, b.height, edits)
                        if (drawingArea) {
                            drawingArea = false
                            val next = runCatching { LocalArea(original[0], original[1], original[2], original[3]) }.getOrNull()
                            if (next != null) {
                                pendingDetection = null; pendingArea = next; suggestedArea = null; suggestingArea = true
                                scope.launch {
                                    val suggestion = withContext(Dispatchers.IO) { runCatching { suggestArea(b.original.asAndroidBitmap(), next) }.getOrNull() }
                                    if (pendingArea === next) { suggestedArea = suggestion; suggestingArea = false }
                                }
                            }
                        } else if (rejectingFace) {
                            rejectingFace = false
                            val positives = faceMarks(marks).filterNot { faceIsExcluded(it, listOf(original)) }
                            marks = withFaceExclusions(withFaceMarks("", positives), faceExclusions(marks) + listOf(original))
                            saved = (goal ?: edits).encode().ifEmpty { NO_EDITS }
                        } else {
                            marking = false; newFace = true
                            // A newly marked face takes priority over an old exclusion.
                            val exclusions = faceExclusions(marks).filterNot { faceIsExcluded(original, listOf(it)) }
                            marks = withFaceExclusions(withFaceMarks("", faceMarks(marks) + listOf(original)), exclusions)
                        }
                    },
                    onGradient = if (!drawingGradient) null else { line ->
                        val start = pointToOriginal(line[0], line[1], b.width, b.height, edits)
                        val end = pointToOriginal(line[2], line[3], b.width, b.height, edits)
                        val old = (goal ?: edits).gradient
                        val next = runCatching { (old ?: GradientEdit(start.first, start.second, end.first, end.second)).copy(x1 = start.first, y1 = start.second, x2 = end.first, y2 = end.second) }.getOrNull()
                        if (next != null) { checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(gradient = next); goal = null; drawingGradient = false }
                    })
                if (b.marks != marks || b.suppressed != edits.suppressed || b.manualFaces != manualFaces || b.manualEyes != manualEyes) CircularProgressIndicator()
            }
        }
    }
    val controls: @Composable (Modifier) -> Unit = { area ->
        Column(area) {
            if (b != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (drawingGradient) stringResource(R.string.gradient_hint) else if (rejectingFace) stringResource(R.string.not_face_hint) else if (marking) stringResource(R.string.mark_face_hint) else if (b.marks != marks) stringResource(R.string.editor_analyzing) else sceneText(b.layers.scene), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    FilterChip(selected = compare, onClick = { compare = !compare; split = if (compare) 0.5f else 0f }, label = { Text(stringResource(R.string.compare)) })
                    Spacer(Modifier.width(6.dp))
                    FilterChip(selected = areas, onClick = { areas = !areas }, label = { Text(stringResource(R.string.show_areas)) })
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LOOKS.forEach { style ->
                        FilterChip(selected = look == style, onClick = { DebugLog.add("editor", "look ${style.name}"); checkpoint(); look = style; val automatic = autoEdits(style, b.layers.scene); glide(automatic.copy(crop = edits.crop, straighten = edits.straighten, cropEdges = (goal ?: edits).cropEdges, whiteBalance = if (automatic.whiteBalance.isNeutral) (goal ?: edits).whiteBalance else automatic.whiteBalance, gradient = (goal ?: edits).gradient, areas = (goal ?: edits).areas, suppressed = (goal ?: edits).suppressed)) },
                            label = { Text(stringResource(styleLabel(style.name)), fontWeight = if (look == style) FontWeight.Bold else FontWeight.Normal) })
                    }
                    FilterChip(selected = look == Style.Original, onClick = { DebugLog.add("editor", "look Original"); checkpoint(); look = Style.Original; glide(Edits(areas = (goal ?: edits).areas, suppressed = (goal ?: edits).suppressed)) }, label = { Text(stringResource(R.string.reset_all), fontWeight = if (look == Style.Original) FontWeight.Bold else FontWeight.Normal) })
                }
                ScrollableTabRow(selectedTabIndex = group.ordinal, edgePadding = 8.dp) {
                    ToolGroup.entries.forEach { g -> Tab(selected = group == g, onClick = { group = g; drawingGradient = false; drawingArea = false; marking = false; rejectingFace = false }, text = { Text(stringResource(groupLabel(g))) }) }
                }
                key(group) {
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp)) {
                        val usable = when (group) { ToolGroup.Face -> b.layers.scene.faces > 0; ToolGroup.Animal -> b.layers.scene.animals > 0; else -> true }
                        if (!usable) Text(stringResource(if (group == ToolGroup.Face) R.string.no_face_hint else R.string.no_animal_hint), style = MaterialTheme.typography.bodyMedium)
                        else if (group == ToolGroup.Geometry) {
                            Text(stringResource(R.string.crop_amount, edits.crop))
                            Slider(value = edits.crop.toFloat(), valueRange = 0f..80f, onValueChange = { if (!geometryDragging) { checkpoint(); motion?.cancel(); goal = null; geometryDragging = true }; edits = edits.copy(crop = it.roundToInt()) }, onValueChangeFinished = { geometryDragging = false; saved = edits.encode() }, modifier = Modifier.testTag("crop-slider"))
                            val edges = edits.cropEdges
                            val edgeValues = listOf(edges.left, edges.top, edges.right, edges.bottom)
                            val edgeNames = listOf(R.string.crop_left, R.string.crop_top, R.string.crop_right, R.string.crop_bottom)
                            edgeNames.forEachIndexed { index, name ->
                                Text(stringResource(name, edgeValues[index]))
                                Slider(value = edgeValues[index].toFloat(), valueRange = 0f..90f,
                                    onValueChange = { value ->
                                        if (!geometryDragging) { checkpoint(); motion?.cancel(); goal = null; geometryDragging = true }
                                        val current = edits.cropEdges; val amount = value.roundToInt()
                                        val updated = when (index) {
                                            0 -> current.copy(left = amount.coerceAtMost(90 - current.right))
                                            1 -> current.copy(top = amount.coerceAtMost(90 - current.bottom))
                                            2 -> current.copy(right = amount.coerceAtMost(90 - current.left))
                                            else -> current.copy(bottom = amount.coerceAtMost(90 - current.top))
                                        }
                                        edits = edits.copy(cropEdges = updated)
                                    }, onValueChangeFinished = { geometryDragging = false; saved = edits.encode() },
                                    modifier = Modifier.testTag("crop-edge-$index"))
                            }
                            Text(stringResource(R.string.straighten_amount, edits.straighten * .15f))
                            Slider(value = edits.straighten.toFloat(), valueRange = -100f..100f, onValueChange = { if (!geometryDragging) { checkpoint(); motion?.cancel(); goal = null; geometryDragging = true }; edits = edits.copy(straighten = it.roundToInt()) }, onValueChangeFinished = { geometryDragging = false; saved = edits.encode() }, modifier = Modifier.testTag("straighten-slider"))
                            TextButton(onClick = { checkpoint(); motion?.cancel(); goal = null; edits = edits.copy(crop = 0, straighten = 0, cropEdges = CropEdges()) }) { Text(stringResource(R.string.zoom_reset)) }
                        } else if (group == ToolGroup.Areas) {
                            Text(stringResource(R.string.local_area_hint), style = MaterialTheme.typography.bodyMedium)
                            OutlinedButton(onClick = { drawingArea = !drawingArea; drawingGradient = false; marking = false; rejectingFace = false; compare = false; split = 0f }) {
                                Text(stringResource(if (drawingArea) R.string.mark_cancel else R.string.local_area_draw))
                            }
                            if (b.layers.subject != null) {
                                val subjectIndex = edits.areas.indexOfFirst { it.kind == LocalAreaKind.Subject }
                                FilterChip(selected = subjectIndex >= 0 && selectedDetection < 0 && selectedArea == subjectIndex, onClick = {
                                    if (subjectIndex >= 0) selectedArea = subjectIndex else {
                                        checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(areas = (goal ?: edits).areas + LocalArea(0f, 0f, 1f, 1f, kind = LocalAreaKind.Subject)); goal = null; selectedArea = edits.areas.lastIndex
                                    }; selectedDetection = -1
                                }, label = { Text(stringResource(R.string.area_subject)) })
                            }
                            visibleDetections.forEachIndexed { index, found ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    FilterChip(selected = selectedDetection == index, onClick = { selectedDetection = index }, modifier = Modifier.weight(1f), label = { Text(stringResource(when (found.kind) { DetectedAreaKind.Face -> R.string.area_face; DetectedAreaKind.Eyes -> R.string.area_eyes; DetectedAreaKind.Teeth -> R.string.area_teeth; DetectedAreaKind.Animal -> R.string.area_animal; DetectedAreaKind.Nature -> R.string.area_nature; DetectedAreaKind.Sky -> R.string.area_sky; DetectedAreaKind.Object -> R.string.area_object }) + " ${index + 1}") })
                                    TextButton(onClick = {
                                        pendingDetection = found; suggestedArea = null; suggestingArea = false
                                        pendingArea = LocalArea(found.left, found.top, found.right, found.bottom)
                                    }) { Text(stringResource(R.string.area_change_type)) }
                                    TextButton(onClick = { checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(suppressed = (goal ?: edits).suppressed + found); goal = null; selectedDetection = -1 }) { Text(stringResource(R.string.local_area_remove)) }
                                }
                            }
                            visibleDetections.getOrNull(selectedDetection)?.let { found ->
                                Row {
                                    listOf(.8f to R.string.area_smaller, 1.25f to R.string.area_larger).forEach { (factor, label) ->
                                        TextButton(onClick = {
                                            val cx = (found.left + found.right) / 2; val cy = (found.top + found.bottom) / 2
                                            val w = ((found.right - found.left) * factor).coerceIn(.01f, 1f); val h = ((found.bottom - found.top) * factor).coerceIn(.01f, 1f)
                                            val left = (cx - w / 2).coerceIn(0f, 1f - w); val top = (cy - h / 2).coerceIn(0f, 1f - h)
                                            val kind = when (found.kind) { DetectedAreaKind.Face -> LocalAreaKind.Face; DetectedAreaKind.Eyes -> LocalAreaKind.Eyes; DetectedAreaKind.Teeth -> LocalAreaKind.Teeth; DetectedAreaKind.Animal -> LocalAreaKind.Animal; DetectedAreaKind.Nature -> LocalAreaKind.Nature; DetectedAreaKind.Sky -> LocalAreaKind.Sky; DetectedAreaKind.Object -> LocalAreaKind.Object }
                                            val replacement = LocalArea(left, top, left + w, top + h, kind = kind,
                                                exposure = if (kind == LocalAreaKind.Animal) (edits[Tool.AnimalLight] * .65f).roundToInt() else 0,
                                                saturation = if (kind == LocalAreaKind.Animal) (edits[Tool.AnimalColor] * .6f).roundToInt() else 0,
                                                clarity = if (kind == LocalAreaKind.Animal) (edits[Tool.AnimalFur] * .7f).roundToInt() else 0)
                                            checkpoint(); motion?.cancel(); val current = goal ?: edits
                                            edits = current.copy(suppressed = current.suppressed + found, areas = current.areas + replacement); goal = null
                                            selectedArea = edits.areas.lastIndex; selectedDetection = -1
                                        }) { Text(stringResource(label)) }
                                    }
                                }
                            }
                            edits.areas.forEachIndexed { index, local ->
                                if (local.kind != LocalAreaKind.Subject) FilterChip(selected = selectedArea == index, onClick = { selectedArea = index; selectedDetection = -1 }, label = { Text(stringResource(R.string.local_area_number, index + 1)) })
                            }
                            val selected = if (selectedDetection < 0) edits.areas.getOrNull(selectedArea) else null
                            if (selected != null) {
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    (if (selected.kind == LocalAreaKind.Subject) emptyList() else LocalAreaKind.entries.filter { it != LocalAreaKind.Subject }).forEach { kind ->
                                        FilterChip(selected = selected.kind == kind, onClick = { checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(areas = (goal ?: edits).areas.toMutableList().also { it[selectedArea] = selected.copy(kind = kind) }); goal = null }, label = { Text(stringResource(when (kind) { LocalAreaKind.Object -> R.string.area_object; LocalAreaKind.Animal -> R.string.area_animal; LocalAreaKind.Nature -> R.string.area_nature; LocalAreaKind.Sky -> R.string.area_sky; LocalAreaKind.Face -> R.string.area_face; LocalAreaKind.Eyes -> R.string.area_eyes; LocalAreaKind.Teeth -> R.string.area_teeth; LocalAreaKind.Subject -> R.string.area_subject })) })
                                    }
                                }
                                Row {
                                    listOf(.8f to R.string.area_smaller, 1.25f to R.string.area_larger).forEach { (factor, label) ->
                                        TextButton(onClick = {
                                            if (selected.kind == LocalAreaKind.Subject) {
                                                checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(areas = (goal ?: edits).areas.toMutableList().also { it[selectedArea] = selected.copy(subjectSize = (selected.subjectSize + if (factor < 1f) -20 else 20).coerceIn(-100, 100)) }); goal = null
                                                return@TextButton
                                            }
                                            val cx = (selected.left + selected.right) / 2; val cy = (selected.top + selected.bottom) / 2
                                            val w = ((selected.right - selected.left) * factor).coerceIn(.01f, 1f); val h = ((selected.bottom - selected.top) * factor).coerceIn(.01f, 1f)
                                            val left = (cx - w / 2).coerceIn(0f, 1f - w); val top = (cy - h / 2).coerceIn(0f, 1f - h)
                                            checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(areas = (goal ?: edits).areas.toMutableList().also { it[selectedArea] = selected.copy(left = left, top = top, right = left + w, bottom = top + h) }); goal = null
                                        }) { Text(stringResource(label)) }
                                    }
                                }
                                if (selected.kind == LocalAreaKind.Face || selected.kind == LocalAreaKind.Eyes || selected.kind == LocalAreaKind.Teeth) {
                                    Tool.entries.filter { when (selected.kind) { LocalAreaKind.Eyes -> it == Tool.Eyes; LocalAreaKind.Teeth -> it == Tool.Teeth; else -> it.group == ToolGroup.Face } }.forEach { tool ->
                                        ToolSlider(tool, edits[tool], onStart = { checkpoint(); motion?.cancel(); goal = null }, onChange = { edits = edits.with(tool, it) })
                                    }
                                } else {
                                listOf(Tool.Exposure, Tool.Contrast, Tool.Highlights, Tool.Shadows, Tool.Warmth, Tool.Tint, Tool.Saturation, Tool.Clarity).forEach { tool ->
                                    val value = when (tool) { Tool.Exposure -> selected.exposure; Tool.Contrast -> selected.contrast; Tool.Highlights -> selected.highlights; Tool.Shadows -> selected.shadows; Tool.Warmth -> selected.warmth; Tool.Tint -> selected.tint; Tool.Saturation -> selected.saturation; else -> selected.clarity }
                                    ToolSlider(tool, value, onStart = { checkpoint(); motion?.cancel(); goal = null }, onChange = { v ->
                                        val current = edits.areas.getOrNull(selectedArea) ?: return@ToolSlider
                                        val changed = when (tool) { Tool.Exposure -> current.copy(exposure = v); Tool.Contrast -> current.copy(contrast = v); Tool.Highlights -> current.copy(highlights = v); Tool.Shadows -> current.copy(shadows = v); Tool.Warmth -> current.copy(warmth = v); Tool.Tint -> current.copy(tint = v); Tool.Saturation -> current.copy(saturation = v); else -> current.copy(clarity = v) }
                                        edits = edits.copy(areas = edits.areas.toMutableList().also { it[selectedArea] = changed })
                                    })
                                }
                                listOf(true to R.string.area_texture, false to R.string.area_dehaze).forEach { (texture, label) ->
                                    val value = if (texture) selected.texture else selected.dehaze
                                    Text(stringResource(label) + ": " + signed(value))
                                    Slider(value = value.toFloat(), valueRange = -100f..100f, onValueChange = {
                                        if (!geometryDragging) { checkpoint(); motion?.cancel(); goal = null; geometryDragging = true }
                                        val current = edits.areas.getOrNull(selectedArea)
                                        if (current != null) edits = edits.copy(areas = edits.areas.toMutableList().also { list -> list[selectedArea] = if (texture) current.copy(texture = it.roundToInt()) else current.copy(dehaze = it.roundToInt()) })
                                    }, onValueChangeFinished = { geometryDragging = false })
                                }
                                Text(stringResource(R.string.local_area_density, selected.density))
                                Slider(value = selected.density.toFloat(), valueRange = 0f..100f, onValueChange = { if (!geometryDragging) { checkpoint(); motion?.cancel(); goal = null; geometryDragging = true }; edits = edits.copy(areas = edits.areas.toMutableList().also { list -> list[selectedArea] = selected.copy(density = it.roundToInt()) }) }, onValueChangeFinished = { geometryDragging = false })
                                }
                                TextButton(onClick = { checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(areas = (goal ?: edits).areas.filterIndexed { i, _ -> i != selectedArea }); goal = null; selectedArea = 0 }) { Text(stringResource(R.string.local_area_remove)) }
                            }
                        } else if (group == ToolGroup.Gradient) {
                            Text(stringResource(R.string.gradient_hint), style = MaterialTheme.typography.bodyMedium)
                            OutlinedButton(onClick = { drawingGradient = !drawingGradient; marking = false; rejectingFace = false; compare = false; split = 0f }, modifier = Modifier.testTag("gradient-draw")) {
                                Text(stringResource(if (drawingGradient) R.string.mark_cancel else R.string.gradient_draw))
                            }
                            val gradient = edits.gradient
                            if (gradient != null) {
                                listOf(Tool.Exposure, Tool.Contrast, Tool.Saturation, Tool.Clarity).forEach { tool ->
                                    val value = when (tool) { Tool.Exposure -> gradient.exposure; Tool.Contrast -> gradient.contrast; Tool.Saturation -> gradient.saturation; else -> gradient.clarity }
                                    ToolSlider(tool, value, onStart = { checkpoint(); motion?.cancel(); goal = null }, onChange = { v ->
                                        val current = edits.gradient ?: return@ToolSlider
                                        edits = edits.copy(gradient = when (tool) { Tool.Exposure -> current.copy(exposure = v); Tool.Contrast -> current.copy(contrast = v); Tool.Saturation -> current.copy(saturation = v); else -> current.copy(clarity = v) })
                                    })
                                }
                                TextButton(onClick = { checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(gradient = null); goal = null; drawingGradient = false }) { Text(stringResource(R.string.gradient_remove)) }
                            }
                        } else {
                            if (group == ToolGroup.Background && b.layers.background == null) Text(stringResource(R.string.whole_picture_hint), style = MaterialTheme.typography.bodySmall)
                            if (group == ToolGroup.Color) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.white_balance), modifier = Modifier.weight(1f))
                                    TextButton(onClick = {
                                        val scene = b.layers.scene
                                        val balance = skinBalance(scene.skinRedGreen / 10000f, scene.skinBlueGreen / 10000f)
                                        balanceMessage = scene.skinRedGreen == 0
                                        if (balance != null) { checkpoint(); motion?.cancel(); goal = null; edits = edits.copy(whiteBalance = balance) }
                                    }) { Text(stringResource(R.string.white_balance_auto)) }
                                    TextButton(onClick = { checkpoint(); motion?.cancel(); goal = null; edits = edits.copy(whiteBalance = WhiteBalance()); balanceMessage = false }) { Text(stringResource(R.string.white_balance_reset)) }
                                }
                                if (balanceMessage) Text(stringResource(R.string.white_balance_no_face), style = MaterialTheme.typography.bodySmall)
                            }
                            val groupTools = Tool.entries.filter { it.group == group && it != Tool.Blemish }.toMutableList()
                            if (group == ToolGroup.Face) groupTools.add(groupTools.indexOf(Tool.SkinSmooth) + 1, Tool.Blemish)
                            groupTools.forEach { tool ->
                                ToolSlider(tool, edits[tool], onStart = { DebugLog.add("editor", "moving ${tool.name} from ${edits[tool]}"); checkpoint(); motion?.cancel(); goal = null }, onChange = { edits = edits.with(tool, it) })
                            }
                        }
                        if (group == ToolGroup.Face) OutlinedButton(onClick = { marking = !marking; drawingGradient = false; rejectingFace = false; compare = false; split = 0f }, modifier = Modifier.padding(top = 8.dp)) {
                            Text(stringResource(if (marking) R.string.mark_cancel else if (usable) R.string.mark_another else R.string.mark_face))
                        }
                        if (group == ToolGroup.Face) {
                            OutlinedButton(onClick = { rejectingFace = !rejectingFace; marking = false; drawingGradient = false; compare = false; split = 0f; areas = rejectingFace }, modifier = Modifier.testTag("reject-face")) {
                                Text(stringResource(if (rejectingFace) R.string.mark_cancel else R.string.not_face))
                            }
                            if (faceExclusions(marks).isNotEmpty()) TextButton(onClick = {
                                marks = withFaceMarks("", faceMarks(marks)); saved = (goal ?: edits).encode().ifEmpty { NO_EDITS }
                            }) { Text(stringResource(R.string.restore_faces)) }
                        }
                        if (group == ToolGroup.Face || group == ToolGroup.Animal) DebugButton()
                    }
                }
            }
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = close) { Text(stringResource(R.string.close)) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { history.lastOrNull()?.let { (style, old) -> history = history.dropLast(1); future = (future + (look to (goal ?: edits))).takeLast(40); look = style; glide(old) } }, enabled = history.isNotEmpty()) {
                    Text(stringResource(R.string.undo))
                }
                TextButton(onClick = { future.lastOrNull()?.let { (style, next) -> future = future.dropLast(1); history = (history + (look to (goal ?: edits))).takeLast(40); look = style; glide(next) } }, enabled = future.isNotEmpty()) {
                    Text(stringResource(R.string.redo))
                }
                Button(onClick = { asking = true }, enabled = rendered != null && b?.marks == marks && b.suppressed == edits.suppressed && b.manualFaces == manualFaces && b.manualEyes == manualEyes) {
                    Text(stringResource(R.string.save_photo))
                }
            }
            // Sideways the controls go beside the photo, so neither covers nor squeezes the other.
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                if (maxWidth > maxHeight) Row(Modifier.fillMaxSize()) {
                    picture(Modifier.weight(1.2f).fillMaxHeight()); controls(Modifier.weight(1f).fillMaxHeight())
                } else {
                    val space = (maxHeight * 0.45f).coerceIn(200.dp, 390.dp)
                    Column(Modifier.fillMaxSize()) { picture(Modifier.fillMaxWidth().weight(1f)); controls(Modifier.fillMaxWidth().height(space)) }
                }
            }
        }
    }
    pendingArea?.let { candidate ->
        AlertDialog(onDismissRequest = { pendingArea = null }, title = { Text(stringResource(R.string.area_choose_type)) },
            text = {
                Column {
                    if (suggestingArea) Text(stringResource(R.string.area_suggesting))
                    else suggestedArea?.let { suggestion ->
                        val confidence = suggestion.confidence
                        if (confidence == null) Text(stringResource(R.string.area_face_suggestion))
                        else Text(stringResource(R.string.area_suggestion, suggestion.label, (confidence * 100).roundToInt()))
                    }
                        ?: Text(stringResource(R.string.area_no_suggestion))
                    suggestedArea?.let { suggestion ->
                        TextButton(onClick = {
                            val bounds = suggestion.bounds
                            val next = if (bounds == null) candidate.copy(kind = suggestion.kind) else candidate.copy(kind = suggestion.kind, left = bounds[0], top = bounds[1], right = bounds[2], bottom = bounds[3])
                            checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(areas = (goal ?: edits).areas + next, suppressed = (goal ?: edits).suppressed + listOfNotNull(pendingDetection)); goal = null
                            selectedArea = edits.areas.lastIndex; selectedDetection = -1; pendingArea = null
                        }) { Text(stringResource(if (suggestion.bounds == null) R.string.area_accept_suggestion else R.string.area_accept_box)) }
                    }
                    LocalAreaKind.entries.filter { it != LocalAreaKind.Subject }.forEach { kind ->
                        TextButton(onClick = {
                            checkpoint(); motion?.cancel(); edits = (goal ?: edits).copy(areas = (goal ?: edits).areas + candidate.copy(kind = kind), suppressed = (goal ?: edits).suppressed + listOfNotNull(pendingDetection)); goal = null
                            selectedArea = edits.areas.lastIndex; selectedDetection = -1; pendingArea = null
                        }) { Text(stringResource(when (kind) { LocalAreaKind.Object -> R.string.area_object; LocalAreaKind.Animal -> R.string.area_animal; LocalAreaKind.Nature -> R.string.area_nature; LocalAreaKind.Sky -> R.string.area_sky; LocalAreaKind.Face -> R.string.area_face; LocalAreaKind.Eyes -> R.string.area_eyes; LocalAreaKind.Teeth -> R.string.area_teeth; LocalAreaKind.Subject -> R.string.area_subject })) }
                    }
                }
            }, confirmButton = {}, dismissButton = { TextButton(onClick = { pendingArea = null }) { Text(stringResource(R.string.mark_cancel)) } })
    }
    if (asking) {
        val canReplace = photo.mime == "image/jpeg"
        fun save(replace: Boolean) { asking = false; motion?.cancel(); onSave(look.name, withFaceExclusions(withFaceMarks((goal ?: edits).encode().ifEmpty { NO_EDITS }, faceMarks(marks)), faceExclusions(marks)), replace) }
        AlertDialog(onDismissRequest = { asking = false }, title = { Text(stringResource(R.string.replace_question)) },
            text = { Text(stringResource(if (canReplace) R.string.replace_info else R.string.replace_jpeg_only, editedName(photo.displayName.takeIf { it.substringBeforeLast('.').toLongOrNull() == null } ?: "IMG_1234.jpg", 0))) },
            confirmButton = { TextButton(onClick = { save(false) }) { Text(stringResource(R.string.save_copy)) } },
            dismissButton = { if (canReplace) TextButton(onClick = { save(true) }) { Text(stringResource(R.string.replace_original), color = MaterialTheme.colorScheme.error) } })
    }
    if (leaving) AlertDialog(onDismissRequest = { leaving = false }, text = { Text(stringResource(R.string.discard_question)) },
        confirmButton = { TextButton(onClick = { leaving = false; onClose() }) { Text(stringResource(R.string.discard)) } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.keep_editing)) } })
}

@Composable
private fun ToolSlider(tool: Tool, value: Int, onStart: () -> Unit, onChange: (Int) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    val label = stringResource(toolLabel(tool))
    val resetLabel = stringResource(R.string.zoom_reset) + ": " + label
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(112.dp))
        Slider(value = value.toFloat(), valueRange = tool.min.toFloat()..100f, modifier = Modifier.weight(1f).padding(start = 6.dp, end = 12.dp).testTag("tool-${tool.name}").semantics { contentDescription = label },
            onValueChange = { if (!dragging) { dragging = true; onStart() }; onChange(it.roundToInt()) }, onValueChangeFinished = { dragging = false })
        // The slider reacts 10 dp beyond its ends; the gap keeps that off the number.
        // Tapping the number puts the slider back to zero.
        TextButton(onClick = { onStart(); onChange(0) }, enabled = value != 0, contentPadding = PaddingValues(0.dp),
            modifier = Modifier.width(52.dp).testTag("value-${tool.name}").semantics { contentDescription = resetLabel }) { Text(signed(value)) }
    }
}

/** Left of the divider is the original, right of it the edited photo. Pinch to zoom; hold to see the original. */
@Composable
private fun ComparePicture(before: ImageBitmap, after: ImageBitmap, overlay: ImageBitmap?, split: Float, onSplit: (Float) -> Unit, compare: Boolean, onHold: (Boolean) -> Unit,
                           onMark: ((FloatArray) -> Unit)? = null, onGradient: ((FloatArray) -> Unit)? = null,
                           areaPolygons: List<List<Pair<Float, Float>>> = emptyList(), selectedArea: Int = 0, areaActive: List<Boolean> = emptyList(),
                           onAreaGesture: ((Int, Offset, Offset) -> Unit)? = null) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val moveSplit by rememberUpdatedState(onSplit); val hold by rememberUpdatedState(onHold)
    val mark by rememberUpdatedState(onMark)
    val gradientLine by rememberUpdatedState(onGradient)
    var from by remember { mutableStateOf<Offset?>(null) }
    var to by remember { mutableStateOf(Offset.Zero) }
    val gestures = Modifier.pointerInput(compare, onMark != null, onGradient != null, areaPolygons) {
        /** A point of the screen as fraction of the photo, whatever the zoom. */
        fun onPhoto(p: Offset): Offset {
            val x = (p.x - size.width / 2f - pan.x) / zoom; val y = (p.y - size.height / 2f - pan.y) / zoom
            val fit = minOf(size.width / before.width.toFloat(), size.height / before.height.toFloat())
            return Offset((x / (before.width * fit) + 0.5f).coerceIn(0f, 1f), (y / (before.height * fit) + 0.5f).coerceIn(0f, 1f))
        }
        awaitEachGesture {
            val down = awaitFirstDown()
            if (mark != null || gradientLine != null) {
                down.consume(); from = down.position; to = down.position
                do {
                    val event = awaitPointerEvent()
                    event.changes.firstOrNull { it.pressed }?.let { to = it.position }
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
                val a = onPhoto(from ?: down.position); val b = onPhoto(to); from = null
                if (gradientLine != null) {
                    if ((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) > .0004f) gradientLine?.invoke(floatArrayOf(a.x, a.y, b.x, b.y))
                } else if (kotlin.math.abs(a.x - b.x) > 0.02f && kotlin.math.abs(a.y - b.y) > 0.015f) mark?.invoke(floatArrayOf(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y)))
                return@awaitEachGesture
            }
            val first = onPhoto(down.position)
            val hit = areaPolygons.indices.reversed().firstOrNull { i ->
                val poly = areaPolygons[i]
                poly.isNotEmpty() && first.x in poly.minOf { it.first }..poly.maxOf { it.first } && first.y in poly.minOf { it.second }..poly.maxOf { it.second }
            }
            if (hit != null && onAreaGesture != null) {
                var last = down.position; var multi = false
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.count { it.pressed } > 1) {
                        multi = true
                        val next = (zoom * event.calculateZoom()).coerceIn(1f, 8f); val move = event.calculatePan()
                        val maxX = size.width * (next - 1f) / 2f; val maxY = size.height * (next - 1f) / 2f
                        pan = Offset((pan.x + move.x).coerceIn(-maxX, maxX), (pan.y + move.y).coerceIn(-maxY, maxY)); zoom = next
                    }
                    event.changes.firstOrNull()?.let { last = it.position }
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
                if (!multi) onAreaGesture(hit, first, onPhoto(last))
                return@awaitEachGesture
            }
            var fingers = 1
            if (!compare && zoom <= 1f) hold(true)
            try {
                do {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.count { it.pressed }
                    if (pressed > 1) { if (fingers == 1) hold(false); fingers = pressed }
                    if (pressed > 1 || (pressed == 1 && !compare && zoom > 1f)) {
                        val next = (zoom * event.calculateZoom()).coerceIn(1f, 8f); val move = event.calculatePan()
                        val maxX = size.width * (next - 1f) / 2f; val maxY = size.height * (next - 1f) / 2f
                        pan = Offset((pan.x + move.x).coerceIn(-maxX, maxX), (pan.y + move.y).coerceIn(-maxY, maxY)); zoom = next
                    } else if (pressed == 1 && compare && fingers == 1) {
                        moveSplit((event.changes.first { it.pressed }.position.x / size.width).coerceIn(0f, 1f))
                    }
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            } finally { hold(false) }
        }
    }
    val placed = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }
    Box(Modifier.fillMaxSize().clipToBounds().then(gestures).testTag("editor-picture")) {
        Image(after, stringResource(R.string.after), placed, contentScale = ContentScale.Fit)
        if (overlay != null) Image(overlay, null, placed, contentScale = ContentScale.Fit)
        if (areaPolygons.isNotEmpty()) Canvas(Modifier.fillMaxSize()) {
            val fit = minOf(size.width / before.width, size.height / before.height) * zoom
            val origin = Offset(size.width / 2 + pan.x - before.width * fit / 2, size.height / 2 + pan.y - before.height * fit / 2)
            areaPolygons.forEachIndexed { index, polygon ->
                if (polygon.isEmpty()) return@forEachIndexed
                val points = polygon.map { Offset(origin.x + it.first * before.width * fit, origin.y + it.second * before.height * fit) }
                val path = Path().apply { moveTo(points[0].x, points[0].y); points.drop(1).forEach { lineTo(it.x, it.y) }; close() }
                val color = if (index == selectedArea) Color(0xFFFFB77D) else Color.White
                val dash = if (areaActive.getOrElse(index) { false }) null else PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx()))
                drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx(), pathEffect = dash))
                if (index == selectedArea) points.forEach { drawCircle(color, 5.dp.toPx(), it) }
            }
        }
        if (split > 0f) {
            Box(Modifier.fillMaxSize().drawWithContent { clipRect(right = size.width * split) { this@drawWithContent.drawContent() } }) {
                Image(before, stringResource(R.string.before), placed, contentScale = ContentScale.Fit)
            }
            if (split < 1f) Canvas(Modifier.fillMaxSize()) {
                val x = size.width * split
                drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                drawCircle(Color.White, 14.dp.toPx(), Offset(x, size.height / 2))
                drawCircle(Color(0xFF944717), 11.dp.toPx(), Offset(x, size.height / 2))
            }
            Tag(stringResource(R.string.before), Modifier.align(Alignment.TopStart))
        }
        if (compare) Tag(stringResource(R.string.after), Modifier.align(Alignment.TopEnd))
        from?.let { start -> Canvas(Modifier.fillMaxSize()) {
            if (gradientLine != null) drawLine(Color(0xFFFFB77D), start, to, 3.dp.toPx()) else drawOval(Color(0xFFFFB77D), Offset(minOf(start.x, to.x), minOf(start.y, to.y)), androidx.compose.ui.geometry.Size(kotlin.math.abs(start.x - to.x), kotlin.math.abs(start.y - to.y)),
                style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
        } }
    }
}

@Composable
private fun Tag(text: String, modifier: Modifier) {
    Surface(modifier.padding(8.dp), color = Color(0xB0000000), shape = RoundedCornerShape(6.dp)) {
        Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}
