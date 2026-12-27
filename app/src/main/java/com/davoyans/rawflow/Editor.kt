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

private class Workbench(val marks: String, val pixels: IntArray, val width: Int, val height: Int, val layers: PhotoLayers, val original: ImageBitmap) {
    val draftWidth = (width / 2).coerceAtLeast(1); val draftHeight = (height / 2).coerceAtLeast(1)
    val draft = IntArray(draftWidth * draftHeight) { pixels[(it / draftWidth * 2).coerceAtMost(height - 1) * width + (it % draftWidth * 2).coerceAtMost(width - 1)] }
}

private fun drawEdits(pixels: IntArray, width: Int, height: Int, layers: PhotoLayers, edits: Edits): ImageBitmap {
    val base = Bitmap.createBitmap(renderPreview(pixels, width, height, layers, edits), width, height, Bitmap.Config.ARGB_8888)
    val output = applyGeometry(base, edits)
    if (output !== base) base.recycle()
    return output.asImageBitmap()
}

private fun openWorkbench(photo: Photo, marks: String): Workbench {
    DebugLog.add("editor", "opened photo ${photo.id} ${photo.displayName} ${photo.width}x${photo.height}, marked faces: ${marks.ifEmpty { "none" }}")
    val bitmap = boundedBitmap(ImageDecoder.createSource(File(photo.path)), PREVIEW_EDGE)
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return Workbench(marks, pixels, bitmap.width, bitmap.height, analyzePhoto(bitmap, faceMarks(marks)), bitmap.asImageBitmap())
}

private fun between(a: Edits, b: Edits, t: Float): Edits =
    if (t >= 1f) b else Tool.entries.fold(Edits(crop = (a.crop + (b.crop - a.crop) * t).roundToInt(),
        straighten = (a.straighten + (b.straighten - a.straighten) * t).roundToInt())) { e, tool -> e.with(tool, (a[tool] + (b[tool] - a[tool]) * t).roundToInt()) }

/** Colours the areas the detector found: skin pink, eyes blue, lips red, animals orange, background green. */
private fun areaPicture(layers: PhotoLayers): ImageBitmap {
    val out = IntArray(layers.w * layers.h) { i ->
        val eye = max(layers.eyes?.get(i) ?: 0f, layers.animalEyes?.get(i) ?: 0f); val lip = layers.lips?.get(i) ?: 0f
        val animal = layers.animal?.get(i) ?: 0f
        val skin = layers.skin?.get(i) ?: 0f; val back = layers.background?.get(i) ?: 1f
        fun tint(rgb: Int, amount: Float) = ((amount * 150).roundToInt().coerceIn(0, 255) shl 24) or rgb
        when {
            eye > 0.3f -> tint(0x25B7FF, eye)
            lip > 0.3f -> tint(0xE0203C, lip)
            skin > 0.15f -> tint(0xFF6FA8, skin)
            animal > 0.3f -> tint(0xFF9F0A, animal)
            else -> tint(0x35C759, back * 0.75f)
        }
    }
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
    var failed by remember(photo.id) { mutableStateOf(false) }
    // Faces pointed out by hand, in the form they are stored.
    var marks by rememberSaveable(photo.id) { mutableStateOf(withFaceMarks("", faceMarks(photo.edits))) }
    var marking by remember(photo.id) { mutableStateOf(false) }
    var newFace by remember(photo.id) { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val bench by produceState<Workbench?>(null, photo.id, marks) {
        value = try { withContext(Dispatchers.IO) { openWorkbench(photo, marks) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DebugLog.error("editor", "opening photo ${photo.id}", e); failed = true; null }
        catch (_: OutOfMemoryError) { failed = true; null }
    }
    var edits by remember(photo.id) { mutableStateOf(Edits()) }
    var look by remember(photo.id) { mutableStateOf(Style.Auto) }
    var history by remember(photo.id) { mutableStateOf(emptyList<Pair<Style, Edits>>()) }
    var future by remember(photo.id) { mutableStateOf(emptyList<Pair<Style, Edits>>()) }
    var group by remember { mutableStateOf(ToolGroup.Light) }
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
        look = Style.from(savedLook.ifEmpty { photo.style }).let { if (it == Style.Original) Style.Auto else it }
        val previous = AppliedEdits.decode(photo.applied)
        val scene = b.layers.scene
        edits = when {
            newFace -> { checkpoint(); newFace = false; goal = null; autoEdits(look, scene) }
            saved.isNotEmpty() -> Edits.decode(saved)
            photo.edits.isNotEmpty() -> Edits.decode(photo.edits)
            // Older versions missed faces; then their automatic values are not worth keeping.
            previous != null && previous.scene.faces == scene.faces && previous.scene.animals == scene.animals -> previous.edits
            else -> autoEdits(look, scene)
        }
        group = if (b.layers.scene.faces > 0) ToolGroup.Face else if (b.layers.scene.animals > 0) ToolGroup.Animal else ToolGroup.Light
        var slow = false
        snapshotFlow { edits }.conflate().collect { current ->
            saved = current.encode().ifEmpty { NO_EDITS }; savedLook = look.name
            // On a slow phone a half-size picture follows the finger and the sharp one appears when the slider rests.
            if (slow) rendered = withContext(Dispatchers.Default) { drawEdits(b.draft, b.draftWidth, b.draftHeight, b.layers, current) }
            if (!slow || edits == current) {
                val started = System.nanoTime()
                rendered = withContext(Dispatchers.Default) { drawEdits(b.pixels, b.width, b.height, b.layers, current) }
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
    val picture: @Composable (Modifier) -> Unit = { area ->
        Box(area.background(Color(0xFF0B0D10)), contentAlignment = Alignment.Center) {
            if (failed) Text(stringResource(R.string.preview_unavailable), color = Color.White)
            else if (b == null || after == null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text(stringResource(R.string.editor_analyzing), color = Color.White, modifier = Modifier.padding(12.dp))
            } else {
                val before = remember(b, edits.crop, edits.straighten) { applyGeometry(b.original.asAndroidBitmap(), edits).asImageBitmap() }
                val overlay = remember(b, areas, edits.crop, edits.straighten) { if (areas) applyGeometry(areaPicture(b.layers).asAndroidBitmap(), edits).asImageBitmap() else null }
                ComparePicture(before, after, overlay, split = if (holding) 1f else split, onSplit = { split = it }, compare = compare, onHold = { holding = it },
                    onMark = if (!marking) null else { box -> marking = false; newFace = true; marks = withFaceMarks(marks, listOf(markToOriginal(box, b.width, b.height, edits))) })
                if (b.marks != marks) CircularProgressIndicator()
            }
        }
    }
    val controls: @Composable (Modifier) -> Unit = { area ->
        Column(area) {
            if (b != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (marking) stringResource(R.string.mark_face_hint) else if (b.marks != marks) stringResource(R.string.editor_analyzing) else sceneText(b.layers.scene), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    FilterChip(selected = compare, onClick = { compare = !compare; split = if (compare) 0.5f else 0f }, label = { Text(stringResource(R.string.compare)) })
                    Spacer(Modifier.width(6.dp))
                    FilterChip(selected = areas, onClick = { areas = !areas }, label = { Text(stringResource(R.string.show_areas)) })
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LOOKS.forEach { style ->
                        AssistChip(onClick = { DebugLog.add("editor", "look ${style.name}"); checkpoint(); look = style; glide(autoEdits(style, b.layers.scene).copy(crop = edits.crop, straighten = edits.straighten)) },
                            label = { Text(stringResource(styleLabel(style.name)), fontWeight = if (look == style) FontWeight.Bold else FontWeight.Normal) },
                            colors = if (look == style) AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else AssistChipDefaults.assistChipColors())
                    }
                    AssistChip(onClick = { checkpoint(); glide(Edits()) }, label = { Text(stringResource(R.string.reset_all)) })
                }
                ScrollableTabRow(selectedTabIndex = group.ordinal, edgePadding = 8.dp) {
                    ToolGroup.entries.forEach { g -> Tab(selected = group == g, onClick = { group = g }, text = { Text(stringResource(groupLabel(g))) }) }
                }
                key(group) {
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp)) {
                        val usable = when (group) { ToolGroup.Face -> b.layers.scene.faces > 0; ToolGroup.Animal -> b.layers.scene.animals > 0; else -> true }
                        if (!usable) Text(stringResource(if (group == ToolGroup.Face) R.string.no_face_hint else R.string.no_animal_hint), style = MaterialTheme.typography.bodyMedium)
                        else if (group == ToolGroup.Geometry) {
                            Text(stringResource(R.string.crop_amount, edits.crop))
                            Slider(value = edits.crop.toFloat(), valueRange = 0f..80f, onValueChange = { if (!geometryDragging) { checkpoint(); motion?.cancel(); goal = null; geometryDragging = true }; edits = edits.copy(crop = it.roundToInt()) }, onValueChangeFinished = { geometryDragging = false; saved = edits.encode() }, modifier = Modifier.testTag("crop-slider"))
                            Text(stringResource(R.string.straighten_amount, edits.straighten * .15f))
                            Slider(value = edits.straighten.toFloat(), valueRange = -100f..100f, onValueChange = { if (!geometryDragging) { checkpoint(); motion?.cancel(); goal = null; geometryDragging = true }; edits = edits.copy(straighten = it.roundToInt()) }, onValueChangeFinished = { geometryDragging = false; saved = edits.encode() }, modifier = Modifier.testTag("straighten-slider"))
                            TextButton(onClick = { checkpoint(); motion?.cancel(); goal = null; edits = edits.copy(crop = 0, straighten = 0) }) { Text(stringResource(R.string.zoom_reset)) }
                        } else {
                            if (group == ToolGroup.Background && b.layers.background == null) Text(stringResource(R.string.whole_picture_hint), style = MaterialTheme.typography.bodySmall)
                            Tool.entries.filter { it.group == group }.forEach { tool ->
                                ToolSlider(tool, edits[tool], onStart = { DebugLog.add("editor", "moving ${tool.name} from ${edits[tool]}"); checkpoint(); motion?.cancel(); goal = null }, onChange = { edits = edits.with(tool, it) })
                            }
                        }
                        if (group == ToolGroup.Face) OutlinedButton(onClick = { marking = !marking; compare = false; split = 0f }, modifier = Modifier.padding(top = 8.dp)) {
                            Text(stringResource(if (marking) R.string.mark_cancel else if (usable) R.string.mark_another else R.string.mark_face))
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
                Button(onClick = { asking = true }, enabled = rendered != null && b?.marks == marks) {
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
    if (asking) {
        val canReplace = photo.mime == "image/jpeg"
        fun save(replace: Boolean) { asking = false; motion?.cancel(); onSave(look.name, withFaceMarks((goal ?: edits).encode().ifEmpty { NO_EDITS }, faceMarks(marks)), replace) }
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
                           onMark: ((FloatArray) -> Unit)? = null) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val moveSplit by rememberUpdatedState(onSplit); val hold by rememberUpdatedState(onHold)
    val mark by rememberUpdatedState(onMark)
    var from by remember { mutableStateOf<Offset?>(null) }
    var to by remember { mutableStateOf(Offset.Zero) }
    val gestures = Modifier.pointerInput(compare, onMark != null) {
        /** A point of the screen as fraction of the photo, whatever the zoom. */
        fun onPhoto(p: Offset): Offset {
            val x = (p.x - size.width / 2f - pan.x) / zoom; val y = (p.y - size.height / 2f - pan.y) / zoom
            val fit = minOf(size.width / before.width.toFloat(), size.height / before.height.toFloat())
            return Offset((x / (before.width * fit) + 0.5f).coerceIn(0f, 1f), (y / (before.height * fit) + 0.5f).coerceIn(0f, 1f))
        }
        awaitEachGesture {
            val down = awaitFirstDown()
            if (mark != null) {
                down.consume(); from = down.position; to = down.position
                do {
                    val event = awaitPointerEvent()
                    event.changes.firstOrNull { it.pressed }?.let { to = it.position }
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
                val a = onPhoto(from ?: down.position); val b = onPhoto(to); from = null
                if (kotlin.math.abs(a.x - b.x) > 0.02f && kotlin.math.abs(a.y - b.y) > 0.015f) mark?.invoke(floatArrayOf(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y)))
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
            drawOval(Color(0xFFFFB77D), Offset(minOf(start.x, to.x), minOf(start.y, to.y)), androidx.compose.ui.geometry.Size(kotlin.math.abs(start.x - to.x), kotlin.math.abs(start.y - to.y)),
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
