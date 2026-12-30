package com.davoyans.rawflow

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

private data class FacePhoto(val image: Bitmap, val faces: List<OfflineFace>, val thumbnails: List<Bitmap>)

/** Loading and detection are intentionally confined to the background. */
private fun inspectFacePhoto(bitmap: Bitmap): FacePhoto {
    val faces = offlineFaces(bitmap)
    val thumbs = faces.map { face ->
        val x = max(0, (face.x - face.eyeDistance * 1.2f).toInt())
        val y = max(0, (face.y - face.eyeDistance).toInt())
        val right = min(bitmap.width, (face.x + face.eyeDistance * 1.2f).toInt().coerceAtLeast(x + 1))
        val bottom = min(bitmap.height, (face.y + face.eyeDistance * 1.8f).toInt().coerceAtLeast(y + 1))
        Bitmap.createBitmap(bitmap, x, y, right - x, bottom - y)
    }
    return FacePhoto(bitmap, faces, thumbs)
}

class ReferenceFaceActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val targetPath = intent.getStringExtra("target_path") ?: run { finish(); return }
        setContent { MaterialTheme { ReferenceFaceScreen(targetPath, onClose = ::finish) } }
    }
}

@Composable
internal fun ReferenceFaceScreen(targetPath: String, initialReferencePath: String? = null, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf<FacePhoto?>(null) }
    var reference by remember { mutableStateOf<FacePhoto?>(null) }
    var targetIndex by remember { mutableIntStateOf(0) }
    var referenceIndex by remember { mutableIntStateOf(-1) }
    var result by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showBefore by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val failedText = stringResource(R.string.reference_face_failed)
    val savedText = stringResource(R.string.reference_face_saved)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true; result = null; reference = null; referenceIndex = -1; message = ""
            try {
                reference = withContext(Dispatchers.IO) { inspectFacePhoto(boundedBitmap(ImageDecoder.createSource(context.contentResolver, uri), 2048)) }
            } catch (e: Exception) { message = e.message ?: failedText }
            finally { busy = false }
        }
    }
    LaunchedEffect(targetPath) {
        busy = true
        try { target = withContext(Dispatchers.IO) { inspectFacePhoto(boundedBitmap(ImageDecoder.createSource(File(targetPath)), 4096, maxPixels = 12_000_000)) } }
        catch (e: Exception) { message = e.message ?: failedText }
        finally { busy = false }
    }
    LaunchedEffect(initialReferencePath) {
        if (initialReferencePath != null) {
            busy = true
            try { reference = withContext(Dispatchers.IO) { inspectFacePhoto(boundedBitmap(ImageDecoder.createSource(File(initialReferencePath)), 2048)) } }
            catch (e: Exception) { message = e.message ?: failedText }
            finally { busy = false }
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.reference_face_title), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        }
        Text(stringResource(R.string.reference_face_description), style = MaterialTheme.typography.bodyMedium)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        target?.let { photo ->
            Text(stringResource(R.string.reference_face_target))
            if (photo.faces.isEmpty()) Text(stringResource(R.string.reference_face_not_found))
            FaceChoices(photo, targetIndex, "target") { targetIndex = it; result = null }
        }
        OutlinedButton(enabled = !busy, onClick = { picker.launch(arrayOf("image/*")) }) { Text(stringResource(R.string.reference_face_choose_photo)) }
        reference?.let { photo ->
            Text(stringResource(R.string.reference_face_choose_person))
            if (photo.faces.isEmpty()) Text(stringResource(R.string.reference_face_not_found))
            FaceChoices(photo, referenceIndex, "reference") { referenceIndex = it; result = null }
        }
        Button(enabled = !busy && target != null && reference != null && targetIndex in (target?.faces?.indices ?: IntRange.EMPTY) && referenceIndex in (reference?.faces?.indices ?: IntRange.EMPTY), onClick = {
            val t = target ?: return@Button; val r = reference ?: return@Button
            val tf = t.faces[targetIndex]; val rf = r.faces[referenceIndex]
            scope.launch {
                busy = true; message = ""
                try { result = withContext(Dispatchers.Default) { referenceFaceDetail(t.image, r.image, tf, rf) }; showBefore = false }
                catch (e: Exception) { message = e.message ?: failedText }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.reference_face_preview)) }
        result?.let { image ->
            Text(stringResource(R.string.reference_face_review), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = showBefore, onClick = { showBefore = true }, label = { Text(stringResource(R.string.before)) })
                FilterChip(selected = !showBefore, onClick = { showBefore = false }, label = { Text(stringResource(R.string.after)) })
            }
            val shown = if (showBefore) target!!.image else image
            val selectedFace = target!!.faces[targetIndex]
            val detail = remember(shown, selectedFace) {
                val x = max(0, (selectedFace.x - selectedFace.eyeDistance * 1.3f).toInt())
                val y = max(0, (selectedFace.y - selectedFace.eyeDistance * 1.0f).toInt())
                val right = min(shown.width, (selectedFace.x + selectedFace.eyeDistance * 1.3f).toInt().coerceAtLeast(x + 1))
                val bottom = min(shown.height, (selectedFace.y + selectedFace.eyeDistance * 1.8f).toInt().coerceAtLeast(y + 1))
                Bitmap.createBitmap(shown, x, y, right - x, bottom - y)
            }
            Image(detail.asImageBitmap(), stringResource(R.string.reference_face_target), Modifier.fillMaxWidth().height(200.dp), contentScale = ContentScale.Fit)
            Image(shown.asImageBitmap(), null, Modifier.fillMaxWidth().height(300.dp), contentScale = ContentScale.Fit)
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    try {
                        withContext(Dispatchers.IO) {
                            val resolver = context.contentResolver
                            val values = ContentValues().apply {
                                put(MediaStore.Images.Media.DISPLAY_NAME, "RawFlow-face-${System.currentTimeMillis()}.png")
                                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/RawFlow")
                                put(MediaStore.Images.Media.IS_PENDING, 1)
                            }
                            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                            try {
                                resolver.openOutputStream(uri)?.use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) } ?: error("Cannot open output")
                                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                            } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
                        }
                        message = savedText
                    } catch (e: Exception) { message = e.message ?: failedText }
                    finally { busy = false }
                }
            }) { Text(stringResource(R.string.reference_face_save)) }
        }
        if (message.isNotEmpty()) Text(message)
    }
}

@Composable
private fun FaceChoices(photo: FacePhoto, selected: Int, prefix: String, onSelect: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        photo.thumbnails.forEachIndexed { index, bitmap ->
            Column {
                Image(bitmap.asImageBitmap(), null, Modifier.size(90.dp).testTag("$prefix-face-$index").clickable { onSelect(index) }, contentScale = ContentScale.Fit)
                FilterChip(selected = selected == index, onClick = { onSelect(index) }, label = { Text("${index + 1}") })
            }
        }
    }
}
