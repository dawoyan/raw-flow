package com.davoyans.rawflow

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope

class MainActivity : ComponentActivity() {
    private val app get() = application as RawFlowApp
    private var finishAfterShare = false
    private var observedShareImport = false
    private val picker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { imports(it) }
    private val files = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { imports(it) }
    private val modelFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(app.gemma::install) }
    private val modelFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(app.gemma::connectFolder) }
    private val modelFileAccess = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { app.gemma.connectDirect() }
    private fun useExistingSharedGemma() {
        if (android.os.Environment.isExternalStorageManager()) {
            app.gemma.connectDirect()
        } else {
            try {
                modelFileAccess.launch(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: ActivityNotFoundException) {
                modelFileAccess.launch(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }
    private class EditRequest(val photo: Photo, val style: String, val edits: String, val replace: Boolean)
    private var editRequest: EditRequest? = null
    private var replaceTarget: Uri? = null
    private val photoAccess = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { DebugLog.add("editor", "photo access: $it"); editRequest?.let(::finishEdit) }
    private val replaceAccess = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val request = editRequest; val target = replaceTarget
        editRequest = null; replaceTarget = null
        DebugLog.add("editor", "Android asked about replacing: ${if (result.resultCode == RESULT_OK) "allowed" else "declined"}")
        if (request != null) {
            if (result.resultCode == RESULT_OK && target != null) queueEdit(request, target.toString())
            else { Toast.makeText(this, R.string.copy_instead, Toast.LENGTH_LONG).show(); queueEdit(request, "") }
        }
    }

    /** Reading the original gives the real file name, folder, time and location. Copies work without it, replacing does not. */
    private fun saveEdit(request: EditRequest) {
        DebugLog.add("editor", "save ${if (request.replace) "replacing the original" else "a copy"} of photo ${request.photo.id}, ${request.style}: ${request.edits}")
        editRequest = request
        val asked = getPreferences(MODE_PRIVATE).getBoolean("askedPhotoAccess", false)
        if (app.originals.allowed || (asked && !request.replace)) finishEdit(request) else {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedPhotoAccess", true).apply()
            photoAccess.launch(Originals.permissions)
        }
    }

    private fun finishEdit(request: EditRequest) {
        if (!request.replace) { editRequest = null; queueEdit(request, ""); return }
        lifecycleScope.launch {
            val photo = request.photo
            // A photo that was already replaced once is found through its last result.
            val target = withContext(Dispatchers.IO) {
                app.originals.find(photo)?.uri ?: photo.outputUri?.takeIf { photo.replaces.isNotEmpty() && it == photo.replaces }?.let(Uri::parse)
            }
            if (target == null) {
                editRequest = null
                Toast.makeText(this@MainActivity, R.string.original_not_found, Toast.LENGTH_LONG).show()
                queueEdit(request, "")
            } else if (android.os.Environment.isExternalStorageManager()) {
                editRequest = null; queueEdit(request, target.toString())
            } else {
                replaceTarget = target
                val ask = android.provider.MediaStore.createWriteRequest(contentResolver, listOf(target))
                replaceAccess.launch(androidx.activity.result.IntentSenderRequest.Builder(ask.intentSender).build())
            }
        }
    }

    private fun queueEdit(request: EditRequest, replaces: String) {
        lifecycleScope.launch {
            if (app.db.photos().requeue(request.photo.id, request.style, request.photo.maxEdge, 100, request.edits, replaces) > 0) app.schedule()
            else Toast.makeText(this@MainActivity, R.string.retry_later, Toast.LENGTH_SHORT).show()
        }
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finishAfterShare = savedInstanceState?.getBoolean("finishAfterShare") ?: false
        observedShareImport = savedInstanceState?.getBoolean("observedShareImport") ?: false
        lifecycleScope.launch {
            app.importer.status.collect { status ->
                if (finishAfterShare && status.running) observedShareImport = true
                if (!status.running && status.total > 0 && status.small && !getPreferences(MODE_PRIVATE).getBoolean("smallWarningShown", false)) {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("smallWarningShown", true).apply()
                    Toast.makeText(this@MainActivity, R.string.small_warning, Toast.LENGTH_LONG).show()
                }
                if (finishAfterShare && observedShareImport && !status.running && !status.storageLow && status.done == status.total) {
                    finishAfterShare = false
                    observedShareImport = false
                    Toast.makeText(this@MainActivity, getString(R.string.photos_added, status.added), Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            val photos by app.db.photos().observe().collectAsState(initial = emptyList())
            val stacks by app.db.stacks().observe().collectAsState(initial = emptyList())
            val preferences by app.settings.values.collectAsState()
            val importing by app.importer.status.collectAsState()
            val gemma by app.gemma.state.collectAsState()
            val scope = rememberCoroutineScope()
            val dark = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme(
                primary = Color(0xFFFFB77D), onPrimary = Color(0xFF4A2608),
                background = Color(0xFF111419), surface = Color(0xFF171C23),
                surfaceVariant = Color(0xFF252C36), onSurface = Color(0xFFE4E9F2)
            ) else lightColorScheme(
                primary = Color(0xFF944717), onPrimary = Color.White,
                background = Color(0xFFF5F6F8), surface = Color.White,
                surfaceVariant = Color(0xFFE4E8EF), onSurface = Color(0xFF17212C)
            )) {
                LibraryScreen(
                    photos, stacks, preferences, importing, app.thumbnails, gemma, app.learning,
                    onImport = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onFiles = { files.launch(arrayOf("image/*")) },
                    onChange = { app.settings.change(it.style, it.maxEdge, it.paused, it.keepGps, it.strength); if (!it.paused) { app.schedule(); app.scheduleStacks() } },
                    onCancel = { id -> scope.launch { app.db.photos().cancel(id); app.schedule() } },
                    onCreateStack = { base, others, strength, region ->
                        scope.launch {
                            app.db.stacks().insert(StackJob(referenceId = base.id, otherIds = others.joinToString(",") { it.id.toString() },
                                createdAt = System.currentTimeMillis(), strength = strength,
                                protectLeft = region?.left, protectTop = region?.top, protectRight = region?.right, protectBottom = region?.bottom))
                            app.scheduleStacks()
                            Toast.makeText(this@MainActivity, R.string.stack_queued, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onCancelStack = { id -> scope.launch { app.db.stacks().cancel(id); app.scheduleStacks() } },
                    onRetryStack = { id -> scope.launch { if (app.db.stacks().retry(id) > 0) app.scheduleStacks() } },
                    onRemoveStack = { id -> scope.launch { app.db.stacks().remove(id) } },
                    onUndoStack = { id -> scope.launch { app.db.stacks().undo(id) } },
                    onRedoStack = { id -> scope.launch { app.db.stacks().redo(id) } },
                    onRequeue = { photo, style, strength ->
                        scope.launch {
                            if (app.db.photos().requeue(photo.id, style, photo.maxEdge, strength) > 0) app.schedule()
                            else Toast.makeText(this@MainActivity, R.string.retry_later, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onEdit = { photo, style, edits, replace -> saveEdit(EditRequest(photo, style, edits, replace)) },
                    onShare = ::share,
                    onOpen = ::openOutput,
                    onNotifications = ::requestNotifications,
                    onResumeImports = app.importer::resumePending,
                    onRemove = app.importer::remove,
                    onGemmaInstall = { modelFile.launch(arrayOf("*/*")) },
                    onGemmaRemove = app.gemma::remove,
                    onGemmaDownload = app.gemma::download,
                    onGemmaDirect = ::useExistingSharedGemma,
                    onGemmaFolder = { modelFolder.launch(android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/Shared")) },
                    onGemmaCancel = app.gemma::cancel,
                    onGemmaSuggest = app.gemma::suggest
                )
            }
        }
        app.schedule()
        app.scheduleStacks()
        app.importer.resumePending()
        if (savedInstanceState == null) receive(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("finishAfterShare", finishAfterShare)
        outState.putBoolean("observedShareImport", observedShareImport)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        val streams = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.toList().orEmpty()
            else -> emptyList()
        }
        val clip = if (intent.action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            intent.clipData?.let { data -> (0 until data.itemCount).mapNotNull { data.getItemAt(it).uri } }.orEmpty()
        } else emptyList()
        val uris = (streams + clip).distinct()
        if (uris.isNotEmpty()) {
            finishAfterShare = true
            observedShareImport = false
            imports(uris)
        }
    }

    private fun imports(uris: List<Uri>) {
        if (uris.isEmpty()) return
        app.importer.submit(uris)
        // Import continues in application scope if the Activity is recreated.
        if (!getPreferences(MODE_PRIVATE).getBoolean("notificationPrompt", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificationPrompt", true).apply()
            requestNotifications()
        }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openOutput(photo: Photo) {
        val uri = photo.outputUri?.let(Uri::parse) ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_viewer, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.output_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(photo: Photo) {
        val uri = photo.outputUri?.let(Uri::parse) ?: return
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = android.content.ClipData.newRawUri("RawFlow", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.share_photo)))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.output_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
}

private val filters = listOf("All", "Ready", "Queue", "Failed", "Cancelled")
private fun filterLabel(value: String): Int = when (value) {
    "Ready" -> R.string.ready
    "Queue" -> R.string.queue
    "Failed" -> R.string.failed
    "Cancelled" -> R.string.cancelled
    else -> R.string.all
}
private fun stateLabel(value: String): Int = when (value) {
    "Ready" -> R.string.ready
    "Optimizing", "Processing" -> R.string.optimizing
    "Failed" -> R.string.failed
    "Cancelled" -> R.string.cancelled
    "Removing" -> R.string.removing
    else -> R.string.waiting
}
internal fun styleLabel(value: String): Int = when (value) {
    "Bright" -> R.string.bright
    "Vivid" -> R.string.vivid
    "Portrait" -> R.string.portrait
    "Mono" -> R.string.mono
    "Original" -> R.string.original
    "Auto" -> R.string.style_auto
    "PortraitNature" -> R.string.style_portrait_nature
    "Nature" -> R.string.style_nature
    "Animal" -> R.string.style_animal
    else -> R.string.natural
}

@Composable
internal fun LibraryScreen(
    photos: List<Photo>, stacks: List<StackJob>, prefs: Preferences, importing: ImportStatus, cache: ThumbnailCache, gemma: GemmaStatus, learning: LocalLearning,
    onImport: () -> Unit, onFiles: () -> Unit, onChange: (Preferences) -> Unit,
    onCancel: (Long) -> Unit, onRequeue: (Photo, String, Int) -> Unit,
    onCreateStack: (Photo, List<Photo>, Int, ProtectedRegion?) -> Unit,
    onCancelStack: (Long) -> Unit, onRetryStack: (Long) -> Unit, onRemoveStack: (Long) -> Unit,
    onUndoStack: (Long) -> Unit, onRedoStack: (Long) -> Unit,
    onShare: (Photo) -> Unit, onOpen: (Photo) -> Unit, onNotifications: () -> Unit,
    onResumeImports: () -> Unit, onRemove: (Photo) -> Unit, onGemmaInstall: () -> Unit, onGemmaRemove: () -> Unit,
    onGemmaCancel: () -> Unit, onGemmaSuggest: (Photo) -> Unit, onGemmaDownload: () -> Unit, onGemmaFolder: () -> Unit, onGemmaDirect: () -> Unit,
    onEdit: (Photo, String, String, Boolean) -> Unit = { _, _, _, _ -> }
) {
    var filter by rememberSaveable { mutableStateOf("All") }
    var query by rememberSaveable { mutableStateOf("") }
    var newest by rememberSaveable { mutableStateOf(true) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var selectedStack by rememberSaveable { mutableStateOf<Long?>(null) }
    var selectingStack by rememberSaveable { mutableStateOf(false) }
    var selection by rememberSaveable { mutableStateOf(emptyList<Long>()) }
    var mainPhoto by rememberSaveable { mutableStateOf<Long?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var stackOptions by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val waiting = photos.count { it.active } + stacks.count { it.active }
    val ready = photos.count { it.state == "Ready" } + stacks.count { it.state == "Ready" }
    val visible = remember(photos, filter, query, newest) {
        photos.filter { photo ->
            (filter == "All" || (filter == "Queue" && photo.active) || photo.state == filter)
                && (query.isBlank() || photo.displayName.contains(query.trim(), ignoreCase = true))
        }.let { if (newest) it else it.reversed() }
    }
    val selectedStackJob = stacks.firstOrNull { it.id == selectedStack && it.state == "Ready" }
    if (selectedStackJob != null) {
        val base = photos.firstOrNull { it.id == selectedStackJob.referenceId }
        val display = (base ?: Photo(sha256 = "missing", path = "", importedAt = selectedStackJob.createdAt)).copy(
            id = -selectedStackJob.id, sha256 = "stack-${selectedStackJob.id}",
            name = context.getString(R.string.stack_label, selectedStackJob.id.toInt()),
            state = "Ready", outputUri = selectedStackJob.outputUri, analysis = "stack")
        PhotoViewer(display, cache, prefs, gemma, learning, onDismiss = { selectedStack = null }, onCancel = {},
            onRequeue = { _, _ -> }, onShare = { onShare(display) }, onOpen = { onOpen(display) },
            onRemove = { onRemoveStack(selectedStackJob.id); selectedStack = null }, onSuggest = {}, onGemmaCancel = {}, isStack = true,
            onUndoStack = { onUndoStack(selectedStackJob.id); selectedStack = null })
        return
    }
    val selectedPhoto = photos.firstOrNull { it.id == selected }
    if (selectedPhoto != null && editing && !selectedPhoto.active) {
        EditorScreen(selectedPhoto, onClose = { editing = false },
            onSave = { style, edits, replace -> editing = false; onEdit(selectedPhoto, style, edits, replace) })
        return
    }
    if (selectedPhoto != null) {
        PhotoViewer(selectedPhoto, cache, prefs, gemma, learning, onEdit = { editing = true }, onDismiss = { selected = null; editing = false }, onCancel = { onCancel(selectedPhoto.id) },
            onRequeue = { style, strength -> onRequeue(selectedPhoto, style, strength) },
            onShare = { onShare(selectedPhoto) }, onOpen = { onOpen(selectedPhoto) },
            onRemove = { onRemove(selectedPhoto); selected = null },
            onSuggest = { onGemmaSuggest(selectedPhoto) }, onGemmaCancel = onGemmaCancel)
        return
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(15.dp)).background(Color(0xFF101720))) {
                    Image(painterResource(R.drawable.ic_camera_foreground), null, Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("RawFlow", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.library) + " · " + remember { DebugLog.version(context).substringBefore(' ') }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { settings = true }) { Text(stringResource(R.string.settings)) }
            }
            val visibleStacks = if (selectingStack || query.isNotBlank()) emptyList() else stacks.filter {
                filter == "All" || (filter == "Queue" && it.active) || it.state == filter
            }
            // Stays in place while the photos scroll, so Continue is always reachable.
            if (selectingStack) {
                Text(stringResource(R.string.stack_select_hint), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { selectingStack = false; selection = emptyList(); mainPhoto = null }) { Text(stringResource(R.string.stack_cancel_selection)) }
                    Button(onClick = { if (selection.size >= 2 && mainPhoto in selection) stackOptions = true else Toast.makeText(context, R.string.stack_select_more, Toast.LENGTH_SHORT).show() }) { Text(stringResource(R.string.stack_continue)) }
                }
            }
            // The controls scroll with the photos: on a small or sideways screen they must not squeeze the photos out.
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp),
                modifier = Modifier.weight(1f).testTag("library-grid"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                item(key = "controls", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onImport, modifier = Modifier.weight(1f), enabled = !importing.running) {
                                Text(stringResource(R.string.import_photos))
                            }
                            OutlinedButton(onClick = onFiles, enabled = !importing.running) { Text(stringResource(R.string.browse_files)) }
                        }
                        if (!selectingStack) OutlinedButton(onClick = { selectingStack = true; selection = emptyList(); mainPhoto = null }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.stack_make)) }
                        Card(Modifier.fillMaxWidth().padding(vertical = 10.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.queue_summary, ready, waiting), style = MaterialTheme.typography.titleSmall)
                                    Text(stringResource(if (prefs.paused) R.string.queue_paused else R.string.local_only),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { onChange(prefs.copy(paused = !prefs.paused)) }) {
                                    Text(stringResource(if (prefs.paused) R.string.resume else R.string.pause))
                                }
                            }
                            photos.firstOrNull { it.state == "Optimizing" }?.let {
                                LinearProgressIndicator(progress = { it.progress / 100f }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                        if (importing.running || importing.total > 0) {
                            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                                Text(if (importing.running) stringResource(R.string.importing, importing.done, importing.total)
                                    else stringResource(R.string.import_report, importing.added, importing.duplicates, importing.failed, importing.raw),
                                    style = MaterialTheme.typography.bodySmall)
                                if (importing.running) LinearProgressIndicator(progress = {
                                    importing.done.toFloat() / importing.total.coerceAtLeast(1)
                                }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                if (importing.storageLow) {
                                    Text(stringResource(R.string.storage_low), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                    if (!importing.running) TextButton(onClick = onResumeImports) { Text(stringResource(R.string.retry)) }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = query, onValueChange = { query = it }, singleLine = true,
                            modifier = Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.search)) },
                            trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("×") } },
                            shape = RoundedCornerShape(14.dp)
                        )
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                filters.forEach { value ->
                                    FilterChip(selected = filter == value, onClick = { filter = value }, label = { Text(stringResource(filterLabel(value))) })
                                }
                            }
                            TextButton(onClick = { newest = !newest }) {
                                Text(stringResource(if (newest) R.string.newest else R.string.oldest))
                            }
                        }
                    }
                }
                if (visible.isEmpty() && visibleStacks.isEmpty()) item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(20.dp)) {
                        Image(painterResource(R.drawable.ic_camera_foreground), null, Modifier.size(90.dp))
                        Text(stringResource(if (photos.isEmpty()) R.string.empty_library else R.string.no_matches),
                            style = MaterialTheme.typography.titleMedium)
                        if (photos.isEmpty()) Text(stringResource(R.string.empty_hint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(visibleStacks, key = { "stack-${it.id}" }) { stack ->
                    StackCard(stack, photos.firstOrNull { it.id == stack.referenceId }, cache,
                        onClick = { if (stack.state == "Ready") selectedStack = stack.id },
                        onCancel = { onCancelStack(stack.id) }, onRetry = { onRetryStack(stack.id) },
                        onRedo = { onRedoStack(stack.id) }, onRemove = { onRemoveStack(stack.id) })
                }
                items(visible, key = { "photo-${it.id}" }) { photo ->
                    PhotoCard(photo, cache, selectingStack, photo.id in selection, photo.id == mainPhoto,
                        onMain = { mainPhoto = photo.id }) {
                        if (!selectingStack) selected = photo.id else if (photo.id in selection) {
                            selection = selection - photo.id
                            if (mainPhoto == photo.id) mainPhoto = selection.firstOrNull()
                        } else if (selection.size < 5) {
                            selection = selection + photo.id
                            if (mainPhoto == null) mainPhoto = photo.id
                        } else Toast.makeText(context, R.string.stack_select_limit, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
    if (stackOptions) {
        val base = photos.firstOrNull { it.id == mainPhoto }
        val others = photos.filter { it.id in selection && it.id != mainPhoto }
        if (base != null && others.isNotEmpty()) StackOptionsDialog(base, others, cache,
            onDismiss = { stackOptions = false }, onCreate = { strength, region ->
                onCreateStack(base, others, strength, region)
                stackOptions = false; selectingStack = false; selection = emptyList(); mainPhoto = null
            })
    }
    if (settings) SettingsDialog(prefs, gemma, learning, onChange, { settings = false }, onNotifications, onGemmaInstall, onGemmaRemove, onGemmaCancel, onGemmaDownload, onGemmaFolder, onGemmaDirect)
}

@Composable
private fun PhotoCard(photo: Photo, cache: ThumbnailCache, selecting: Boolean = false, chosen: Boolean = false,
                      main: Boolean = false, onMain: () -> Unit = {}, onClick: () -> Unit) {
    Card(onClick = onClick, shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.24f)) {
            PreviewImage(photo, cache, 400, false, Modifier.fillMaxSize(), ContentScale.Crop)
            Surface(
                Modifier.align(Alignment.BottomStart).padding(7.dp),
                color = when (photo.state) {
                    "Ready" -> Color(0xDF234B36)
                    "Failed" -> Color(0xE071302D)
                    "Optimizing" -> Color(0xDF8E501D)
                    else -> Color(0xD917202D)
                }, shape = RoundedCornerShape(6.dp)
            ) {
                Text(stringResource(stateLabel(photo.state)), color = Color.White,
                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp))
            }
            if (selecting) {
                Checkbox(checked = chosen, onCheckedChange = { onClick() }, modifier = Modifier.align(Alignment.TopEnd))
                if (chosen) Surface(Modifier.align(Alignment.TopStart).padding(4.dp), color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(8.dp)) {
                    TextButton(onClick = onMain) { Text(stringResource(if (main) R.string.stack_main else R.string.stack_use_main)) }
                }
            }
            if (photo.state == "Optimizing") LinearProgressIndicator(progress = { photo.progress / 100f },
                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter))
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(photo.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            val format = if (photo.mime == "image/jpeg") "JPEG" else "HEIF"
            Text(if (photo.width > 0) "$format · ${photo.width} × ${photo.height}" else format,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StackCard(job: StackJob, base: Photo?, cache: ThumbnailCache, onClick: () -> Unit, onCancel: () -> Unit, onRetry: () -> Unit,
                      onRedo: () -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    val display = (base ?: Photo(sha256 = "missing", path = "", importedAt = job.createdAt)).copy(
        id = -job.id, sha256 = "stack-${job.id}", name = context.getString(R.string.stack_label, job.id.toInt()),
        state = if (job.state == "Ready") "Ready" else "Waiting", outputUri = job.outputUri)
    Card(onClick = onClick, shape = RoundedCornerShape(14.dp)) {
        PreviewImage(display, cache, 400, original = job.state != "Ready",
            Modifier.fillMaxWidth().aspectRatio(1.24f), ContentScale.Crop)
        Column(Modifier.padding(10.dp)) {
            Text(display.name, style = MaterialTheme.typography.titleSmall)
            Text(stringResource(if (job.state == "Undone") R.string.stack_undone else stateLabel(job.state)), style = MaterialTheme.typography.bodySmall)
            if (job.state == "Undone") {
                TextButton(onClick = onRedo) { Text(stringResource(R.string.stack_redo)) }
                TextButton(onClick = onRemove) { Text(stringResource(R.string.stack_remove)) }
            }
            if (job.active) {
                if (job.state == "Processing") LinearProgressIndicator(progress = { job.progress / 100f }, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = onCancel) { Text(stringResource(R.string.stack_cancel)) }
            } else if (job.state == "Failed" || job.state == "Cancelled") {
                job.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = onRetry, enabled = job.outputUri == null) { Text(stringResource(R.string.stack_retry)) }
            }
        }
    }
}

@Composable
private fun StackOptionsDialog(base: Photo, others: List<Photo>, cache: ThumbnailCache,
                               onDismiss: () -> Unit, onCreate: (Int, ProtectedRegion?) -> Unit) {
    var strength by remember { mutableIntStateOf(75) }
    var protect by remember { mutableStateOf(false) }
    var start by remember { mutableStateOf<Offset?>(null) }
    var end by remember { mutableStateOf<Offset?>(null) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val dimensions by produceState<Pair<Int, Int>?>(null, base.path) {
        value = withContext(Dispatchers.IO) { runCatching { UprightJpeg(base.path).use { it.width to it.height } }.getOrNull() }
    }
    fun imageBounds(): Pair<Offset, Size>? {
        val (width, height) = dimensions ?: return null
        if (viewport.width <= 0 || viewport.height <= 0) return null
        val scale = minOf(viewport.width.toFloat() / width, viewport.height.toFloat() / height)
        val size = Size(width * scale, height * scale)
        return Offset((viewport.width - size.width) / 2f, (viewport.height - size.height) / 2f) to size
    }
    fun normalize(point: Offset): Offset {
        val (offset, size) = imageBounds() ?: return Offset.Zero
        return Offset(((point.x - offset.x) / size.width).coerceIn(0f, 1f), ((point.y - offset.y) / size.height).coerceIn(0f, 1f))
    }
    val region = if (protect && start != null && end != null) {
        val a = requireNotNull(start); val b = requireNotNull(end)
        val left = minOf(a.x, b.x); val right = maxOf(a.x, b.x); val top = minOf(a.y, b.y); val bottom = maxOf(a.y, b.y)
        if (right - left >= .02f && bottom - top >= .02f) ProtectedRegion(left, top, right, bottom) else null
    } else null
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.stack_make)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.stack_format_hint), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = protect, onCheckedChange = { protect = it }, modifier = Modifier.testTag("stack-protect"))
                    Text(stringResource(R.string.stack_protect))
                }
                if (protect) {
                    Text(stringResource(R.string.stack_protect_hint), style = MaterialTheme.typography.bodySmall)
                    val gesture = Modifier.pointerInput(dimensions, viewport) {
                        detectDragGestures(onDragStart = { p -> start = normalize(p); end = start },
                            onDrag = { change, _ -> end = normalize(change.position); change.consume() })
                    }
                    Box(Modifier.fillMaxWidth().height(200.dp).onSizeChanged { viewport = it }
                        .testTag(if (dimensions != null && viewport != IntSize.Zero) "stack-mask-ready" else "stack-mask-loading")
                        .then(if (dimensions != null) gesture else Modifier)) {
                        PreviewImage(base, cache, 1200, true, Modifier.fillMaxSize(), ContentScale.Fit)
                        if (region != null) {
                            Canvas(Modifier.fillMaxSize()) {
                                val bounds = imageBounds() ?: return@Canvas
                                val offset = bounds.first; val image = bounds.second
                                val point = Offset(offset.x + region.left * image.width, offset.y + region.top * image.height)
                                val rect = Size((region.right - region.left) * image.width, (region.bottom - region.top) * image.height)
                                drawRect(Color(0x6639A96B), topLeft = point, size = rect)
                                drawRect(Color.White, topLeft = point, size = rect, style = Stroke(width = 2.dp.toPx()))
                            }
                        }
                    }
                }
                Text(stringResource(R.string.stack_strength, strength), style = MaterialTheme.typography.bodyMedium)
                Slider(value = strength.toFloat(), onValueChange = { strength = it.toInt() }, valueRange = 0f..100f)
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(strength, region) }, enabled = (!protect || region != null) && base.mime == "image/jpeg" && others.all { it.mime == "image/jpeg" }) { Text(stringResource(R.string.stack_merge)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } })
}

@Composable
private fun PreviewImage(photo: Photo, cache: ThumbnailCache, edge: Int, original: Boolean, modifier: Modifier, scale: ContentScale,
                         zoom: Float = 1f, pan: Offset = Offset.Zero) {
    val showOutput = photo.state == "Ready" && !original
    key(photo.id, photo.revision, original, showOutput, photo.outputUri, edge) {
        var loaded by remember { mutableStateOf(false) }
        val bitmap by produceState<Bitmap?>(null) {
            value = cache.load(photo, edge, original)
            loaded = true
        }
        Box(modifier.clipToBounds().background(MaterialTheme.colorScheme.surfaceVariant).testTag(if (original) "before-preview" else "after-preview"), contentAlignment = Alignment.Center) {
            val image = bitmap
            if (image != null) {
                Image(image.asImageBitmap(), contentDescription = photo.displayName,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }, contentScale = scale)
            } else if (loaded) {
                Text(stringResource(R.string.preview_unavailable), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
            } else {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
internal fun PhotoViewer(photo: Photo, cache: ThumbnailCache, prefs: Preferences, gemma: GemmaStatus, learning: LocalLearning, onDismiss: () -> Unit,
                        onCancel: () -> Unit, onRequeue: (String, Int) -> Unit, onShare: () -> Unit, onOpen: () -> Unit,
                        onRemove: () -> Unit, onSuggest: () -> Unit, onGemmaCancel: () -> Unit, isStack: Boolean = false, onUndoStack: () -> Unit = {}, onEdit: () -> Unit = {}) {
    val learningRevision by learning.revision.collectAsState()
    val feedback = remember(photo.id, photo.revision, learningRevision) { learning.choice(photo) }
    var comparisonMode by rememberSaveable(photo.id) { mutableStateOf("compare") }
    var confirmCancel by remember { mutableStateOf(false) }
    var reprocess by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var zoom by rememberSaveable(photo.id) { mutableFloatStateOf(1f) }
    var pan by remember(photo.id) { mutableStateOf(Offset.Zero) }
    BackHandler(enabled = !confirmCancel && !confirmRemove && !reprocess, onBack = onDismiss)
    val zoomGesture = Modifier.pointerInput(photo.id, comparisonMode) {
        detectTransformGestures { _, drag, scaleChange, _ ->
            val next = (zoom * scaleChange).coerceIn(1f, 5f)
            val maxX = size.width * (next - 1f) / 2f
            val maxY = size.height * (next - 1f) / 2f
            pan = Offset((pan.x + drag.x).coerceIn(-maxX, maxX), (pan.y + drag.y).coerceIn(-maxY, maxY))
            zoom = next
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(bottom = 48.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(photo.displayName, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 2)
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
                }
                if (photo.state == "Ready") {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("compare" to R.string.compare, "before" to R.string.before, "after" to R.string.after).forEach { (mode, label) ->
                            FilterChip(selected = comparisonMode == mode, onClick = { comparisonMode = mode; zoom = 1f; pan = Offset.Zero }, label = { Text(stringResource(label)) })
                        }
                    }
                    if (comparisonMode == "compare") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(true, false).forEach { isBefore ->
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(if (isBefore) R.string.before else R.string.after), style = MaterialTheme.typography.titleSmall)
                                    PreviewImage(photo, cache, 1200, isBefore, Modifier.fillMaxWidth().aspectRatio(0.8f)
                                        .clip(RoundedCornerShape(12.dp)).clickable { comparisonMode = if (isBefore) "before" else "after"; zoom = 1f; pan = Offset.Zero }.then(zoomGesture), ContentScale.Fit, zoom, pan)
                                }
                            }
                        }
                        Text(stringResource(R.string.zoom_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    } else {
                        val showBefore = comparisonMode == "before"
                        Text(stringResource(if (showBefore) R.string.before else R.string.after), style = MaterialTheme.typography.titleSmall)
                        PreviewImage(photo, cache, 1600, showBefore, Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 450.dp).aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp)).then(zoomGesture), ContentScale.Fit, zoom, pan)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { zoom = (zoom / 1.5f).coerceAtLeast(1f); pan = Offset.Zero }, enabled = zoom > 1f) { Text("−") }
                        Text(stringResource(R.string.zoom_level, (zoom * 100).toInt()))
                        OutlinedButton(onClick = { zoom = (zoom * 1.5f).coerceAtMost(5f) }, enabled = zoom < 5f) { Text("+") }
                        TextButton(onClick = { zoom = 1f; pan = Offset.Zero }, enabled = zoom > 1f) { Text(stringResource(R.string.zoom_reset)) }
                    }
                } else {
                    Text(stringResource(R.string.before), style = MaterialTheme.typography.titleSmall)
                    PreviewImage(photo, cache, 1600, true, Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 450.dp).aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp)), ContentScale.Fit)
                    Text(stringResource(R.string.after_pending), style = MaterialTheme.typography.bodySmall)
                }
                if (!isStack && !photo.active && photo.state != "Removing") Button(onClick = onEdit, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    enabled = photo.state != "Cancelled" || photo.outputUri == null) { Text(stringResource(R.string.edit_photo)) }
                if (photo.state == "Ready") AppliedReport(photo)
                DebugButton()
                Text(stringResource(stateLabel(photo.state)), style = MaterialTheme.typography.titleMedium)
                if (!isStack) Text(stringResource(R.string.style_setting) + ": " + stringResource(styleLabel(photo.style)))
                if (photo.width > 0) Text("${photo.width} × ${photo.height}")
                val date = java.util.Date(photo.capturedAt.takeIf { it > 0 } ?: photo.importedAt)
                Text((if (photo.capturedAt <= 0) stringResource(R.string.import_date) + ": " else "") + java.text.DateFormat.getDateTimeInstance().format(date), style = MaterialTheme.typography.bodySmall)
                photo.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (photo.state == "Ready" && photo.analysis.isBlank()) {
                    Text(stringResource(R.string.legacy_copy), style = MaterialTheme.typography.bodySmall)
                }
                val stats = photo.analysis.split(",").mapNotNull { it.toIntOrNull() }
                if (stats.size >= 7) {
                    if (stats.getOrNull(7) == 0) Text(stringResource(R.string.no_correction), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.analysis), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.analysis_brightness, stats[0], stats[1], stats[2]), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.analysis_clipping, stats[3], stats[4]), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.analysis_export, stats[5], stats[6]), style = MaterialTheme.typography.bodyMedium)
                    stats.getOrNull(8)?.let { Text(stringResource(R.string.effective_strength, it), style = MaterialTheme.typography.bodyMedium) }
                }
                if (photo.state == "Ready" && stats.getOrNull(7) == 1) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text(stringResource(R.string.learning_question), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.learning_hint), style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = feedback == "before", onClick = { learning.vote(photo, false) }, label = { Text(stringResource(R.string.prefer_before)) })
                        FilterChip(selected = feedback == "after", onClick = { learning.vote(photo, true) }, label = { Text(stringResource(R.string.prefer_after)) })
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (photo.state == "Removing") {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (photo.active) {
                    if (photo.state == "Optimizing") LinearProgressIndicator(progress = { photo.progress / 100f }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { confirmCancel = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel_processing)) }
                } else {
                    if (photo.state == "Ready") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onShare, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.share_photo)) }
                            OutlinedButton(onClick = onOpen, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.open_photo)) }
                        }
                    }
                    if (isStack) OutlinedButton(onClick = onUndoStack, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.stack_undo)) }
                    // A finished photo is changed in the editor; this is only for jobs that did not finish.
                    if (!isStack && photo.state != "Ready") OutlinedButton(onClick = { reprocess = true }, modifier = Modifier.fillMaxWidth(),
                        enabled = photo.state != "Cancelled" || photo.outputUri == null) {
                        Text(stringResource(R.string.retry))
                    }
                    if (!isStack && gemma.modelInstalled) {
                        HorizontalDivider(Modifier.padding(vertical = 10.dp))
                        Text(stringResource(R.string.gemma_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.gemma_advice), style = MaterialTheme.typography.bodySmall)
                        if (gemma.busy && gemma.photoId == photo.id && !gemma.copying) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                            TextButton(onClick = onGemmaCancel) { Text(stringResource(R.string.cancel_processing)) }
                        } else {
                            OutlinedButton(onClick = onSuggest, enabled = !gemma.busy) { Text(stringResource(R.string.gemma_suggest)) }
                        }
                        if (gemma.photoId == photo.id) {
                            gemma.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            gemma.style?.let { suggested ->
                                Text(stringResource(R.string.gemma_recommendation, stringResource(styleLabel(suggested))))
                                Button(onClick = { onRequeue(suggested, prefs.strength) }, enabled = !gemma.busy && (photo.state != "Cancelled" || photo.outputUri == null)) {
                                    Text(stringResource(R.string.gemma_apply))
                                }
                            }
                        }
                    }
                    TextButton(onClick = { confirmRemove = true }, enabled = !gemma.busy && (photo.state != "Cancelled" || photo.outputUri == null)) {
                        Text(stringResource(R.string.remove_photo), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
    }
    if (confirmRemove) AlertDialog(onDismissRequest = { confirmRemove = false },
        title = { Text(stringResource(R.string.remove_photo)) },
        text = { Text(stringResource(if (isStack) R.string.stack_remove_confirmation else R.string.remove_confirmation)) },
        confirmButton = { TextButton(onClick = { confirmRemove = false; onRemove() }) { Text(stringResource(R.string.remove_photo)) } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.close)) } })
    if (confirmCancel) AlertDialog(onDismissRequest = { confirmCancel = false },
        title = { Text(stringResource(R.string.cancel_processing)) }, text = { Text(stringResource(R.string.cancel_confirmation)) },
        confirmButton = { TextButton(onClick = { onCancel(); confirmCancel = false }) { Text(stringResource(R.string.cancel_processing)) } },
        dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text(stringResource(R.string.close)) } })
    if (reprocess) {
        var style by remember { mutableStateOf(prefs.style) }
        var strength by remember { mutableIntStateOf(prefs.strength) }
        AlertDialog(onDismissRequest = { reprocess = false },
            title = { Text(stringResource(R.string.processing_settings)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { StyleOptions(style, strength, { style = it }, { strength = it }) } },
            confirmButton = { TextButton(onClick = { onRequeue(style, strength); reprocess = false; comparisonMode = "compare" }) { Text(stringResource(R.string.process)) } },
            dismissButton = { TextButton(onClick = { reprocess = false }) { Text(stringResource(R.string.close)) } })
    }
}

@Composable
private fun StyleOptions(style: String, strength: Int, onStyle: (String) -> Unit, onStrength: (Int) -> Unit) {
    Text(stringResource(R.string.style_setting), fontWeight = FontWeight.SemiBold)
    LOOKS.forEach { s ->
        Row(Modifier.fillMaxWidth().clickable { onStyle(s.name) }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = style == s.name, onClick = { onStyle(s.name) })
            Text(stringResource(styleLabel(s.name)))
        }
    }
    Text(stringResource(R.string.strength, strength), fontWeight = FontWeight.SemiBold)
    Slider(value = strength.toFloat(), onValueChange = { onStrength(it.toInt()) }, valueRange = 0f..100f)
}

@Composable
private fun SettingsDialog(prefs: Preferences, gemma: GemmaStatus, learning: LocalLearning, onChange: (Preferences) -> Unit, onDismiss: () -> Unit,
                           onNotifications: () -> Unit, onGemmaInstall: () -> Unit, onGemmaRemove: () -> Unit, onGemmaCancel: () -> Unit, onGemmaDownload: () -> Unit, onGemmaFolder: () -> Unit, onGemmaDirect: () -> Unit) {
    var style by remember { mutableStateOf(prefs.style) }
    var strength by remember { mutableIntStateOf(prefs.strength) }
    var keepGps by remember { mutableStateOf(prefs.keepGps) }
    val context = LocalContext.current
    val diagnostics by (context.applicationContext as RawFlowApp).gemma.diagnostics.collectAsState()
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("RawFlow " + remember { DebugLog.version(context) }, style = MaterialTheme.typography.bodySmall)
                DebugButton()
                StyleOptions(style, strength, { style = it }, { strength = it })
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.privacy_info), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = keepGps, onCheckedChange = { keepGps = it })
                    Text(stringResource(R.string.keep_gps))
                }
                TextButton(onClick = onNotifications) { Text(stringResource(R.string.enable_notifications)) }
                Text(stringResource(R.string.learning_settings), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { learning.reset() }) { Text(stringResource(R.string.reset_learning)) }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(stringResource(R.string.gemma_title), fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.gemma_info), style = MaterialTheme.typography.bodySmall)
                val noDiagnostics = stringResource(R.string.gemma_log_empty)
                val copied = stringResource(R.string.gemma_log_copied)
                TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("RawFlow Gemma diagnostics", diagnostics.ifBlank { noDiagnostics }))
                    Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.gemma_log_copy)) }
                if (gemma.busy && gemma.copying) {
                    Text(stringResource(R.string.gemma_download_progress, gemma.progress), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { gemma.progress / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    TextButton(onClick = onGemmaCancel) { Text(stringResource(R.string.cancel_processing)) }
                } else if (gemma.modelInstalled) {
                    Text(stringResource(R.string.gemma_installed))
                    OutlinedButton(onClick = onGemmaDirect, enabled = !gemma.busy) { Text(stringResource(R.string.gemma_use_existing)) }
                    Text(stringResource(R.string.gemma_direct_info), style = MaterialTheme.typography.bodySmall)
                    if (gemma.checksum.isNotBlank()) Text("SHA-256: ${gemma.checksum}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onGemmaRemove, enabled = !gemma.busy) { Text(stringResource(R.string.gemma_remove)) }
                } else {
                    Button(onClick = onGemmaDirect, enabled = !gemma.busy) { Text(stringResource(R.string.gemma_use_existing)) }
                    Text(stringResource(R.string.gemma_direct_info), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = onGemmaFolder, enabled = !gemma.busy) { Text(stringResource(R.string.gemma_connect_folder)) }
                    Text(stringResource(R.string.gemma_connect_folder_info), style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = onGemmaInstall, enabled = !gemma.busy) { Text(stringResource(R.string.gemma_install)) }
                    Button(onClick = onGemmaDownload, enabled = !gemma.busy) { Text(stringResource(R.string.gemma_download)) }
                    Text(stringResource(R.string.gemma_download_info), style = MaterialTheme.typography.bodySmall)
                    if (gemma.filePresent) TextButton(onClick = onGemmaRemove, enabled = !gemma.busy) { Text(stringResource(R.string.gemma_remove)) }
                }
                if (gemma.photoId == null) gemma.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = { onChange(prefs.copy(style = style, strength = strength, keepGps = keepGps)); onDismiss() }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } })
}
