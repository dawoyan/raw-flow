package com.davoyans.rawflow

import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Groups that can be selected with one tap. [rating] is "after" for liked, "before" for disliked, null without an answer. */
enum class Pick(val label: Int) {
    All(R.string.all), Unprocessed(R.string.pick_unprocessed), Processed(R.string.pick_processed), Liked(R.string.pick_liked), Disliked(R.string.pick_disliked);

    fun matches(photo: Photo, rating: String?): Boolean = photo.state != "Removing" && when (this) {
        All -> true
        Unprocessed -> photo.state != "Ready"
        Processed -> photo.state == "Ready"
        // An answer belongs to one result; a photo that is being processed again has not been judged yet.
        Liked -> photo.state == "Ready" && rating == "after"
        Disliked -> photo.state == "Ready" && rating == "before"
    }
}

/** What can be done with several photos at once. */
class BatchActions(
    val onProcess: (List<Photo>, String, Int) -> Unit = { _, _, _ -> },
    val onSave: (List<Photo>) -> Unit = {},
    val onShare: (List<Photo>) -> Unit = {},
    /** The flag is true when the photos must also leave the phone's gallery. */
    val onDelete: (List<Photo>, Boolean) -> Unit = { _, _ -> }
)

/** Copies finished photos into a folder the user chose. Returns how many were saved. */
internal fun saveTo(app: RawFlowApp, tree: Uri, photos: List<Photo>): Int {
    val resolver = app.contentResolver
    val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val prefs = app.getSharedPreferences("rawflow_export", android.content.Context.MODE_PRIVATE)
    data class Child(val id: String, val name: String, val mime: String)
    fun children(parent: Uri): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        return requireNotNull(resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)) { "Cannot list destination" }.use { c ->
            buildList { while (c.moveToNext()) add(Child(c.getString(0), c.getString(1), c.getString(2))) }
        }
    }
    val rootName = resolver.query(folder, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    val roots = runCatching { children(folder).toMutableList() }.getOrElse { DebugLog.error("batch", "cannot list folder", it); return 0 }
    val folders = mutableMapOf<String, Uri>(); val existing = mutableMapOf<Uri, MutableSet<String>>(); val seconds = mutableMapOf<Long, Int>()
    fun destination(dayFolder: String): Uri {
        if (!EventNaming.needsSubfolder(rootName, dayFolder, prefs.getBoolean("group_days", true))) return folder
        return folders.getOrPut(dayFolder) {
            val child = roots.firstOrNull { it.name == dayFolder && it.mime == DocumentsContract.Document.MIME_TYPE_DIR }
            if (child != null) DocumentsContract.buildDocumentUriUsingTree(tree, child.id)
            else requireNotNull(DocumentsContract.createDocument(resolver, folder, DocumentsContract.Document.MIME_TYPE_DIR, dayFolder)).also {
                roots.add(Child(DocumentsContract.getDocumentId(it), dayFolder, DocumentsContract.Document.MIME_TYPE_DIR))
            }
        }
    }
    return photos.count { photo ->
        var created: Uri? = null
        runCatching {
            val source = Uri.parse(requireNotNull(photo.outputUri))
            val time = photo.capturedAt.takeIf { it > 0 } ?: photo.importedAt
            val day = EventNaming.day(time); val event = prefs.getString("event_$day", "").orEmpty()
            val target = destination(EventNaming.folder(day, event))
            val names = existing.getOrPut(target) { if (target == folder) roots.map { it.name.lowercase(java.util.Locale.ROOT) }.toMutableSet() else children(target).map { it.name.lowercase(java.util.Locale.ROOT) }.toMutableSet() }
            val mime = resolver.getType(source)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
            val extension = if (mime == "image/png") ".png" else ".jpg"
            val second = Math.floorDiv(time, 1000L); val position = (seconds[second] ?: 0) + 1; seconds[second] = position
            val name = EventNaming.uniqueFile(time, event, photo.tags.split(',').firstOrNull()?.trim(), extension, names, start = position)
            requireNotNull(resolver.openInputStream(source)).use { input ->
                created = requireNotNull(DocumentsContract.createDocument(resolver, target, mime, name))
                names.add(name.lowercase(java.util.Locale.ROOT))
                requireNotNull(resolver.openOutputStream(created!!, "w")).use { input.copyTo(it) }
            }
        }.onFailure { e ->
            DebugLog.error("batch", "saving photo ${photo.id}", e)
            created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
        }.isSuccess
    }
}

@Composable
internal fun SelectionHeader(count: Int, groups: Map<Pick, Int>, onlySelected: Boolean, onOnlySelected: (Boolean) -> Unit, onPick: (Pick) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.selected_count, count), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            groups.forEach { (pick, size) ->
                AssistChip(onClick = { onPick(pick) }, enabled = size > 0, label = { Text("${stringResource(pick.label)} $size") }, modifier = Modifier.testTag("pick-${pick.name}"))
            }
            FilterChip(selected = onlySelected, onClick = { onOnlySelected(!onlySelected) }, enabled = count > 0 || onlySelected, label = { Text(stringResource(R.string.only_selected)) })
        }
    }
}

@Composable
internal fun SelectionBar(chosen: List<Photo>, prefs: Preferences, batch: BatchActions, onDone: () -> Unit) {
    var dialog by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val ready = chosen.filter { it.state == "Ready" && it.outputUri != null }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { dialog = "process" }, enabled = chosen.isNotEmpty()) { Text(stringResource(R.string.process)) }
        Box {
            OutlinedButton(onClick = { menu = true }, enabled = ready.isNotEmpty()) { Text(stringResource(R.string.export)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (ready.size < chosen.size) Text(stringResource(R.string.export_ready_only, ready.size, chosen.size), Modifier.padding(horizontal = 12.dp, vertical = 6.dp).widthIn(max = 240.dp), style = MaterialTheme.typography.bodySmall)
                DropdownMenuItem(text = { Text(stringResource(R.string.export_folder)) }, onClick = { menu = false; dialog = "export" })
                DropdownMenuItem(text = { Text(stringResource(R.string.share_photo)) }, onClick = { menu = false; batch.onShare(ready) })
            }
        }
        OutlinedButton(onClick = { dialog = "delete" }, enabled = chosen.isNotEmpty()) { Text(stringResource(R.string.delete), color = if (chosen.isEmpty()) LocalContentColor.current else MaterialTheme.colorScheme.error) }
    }
    if (dialog == "export") {
        val context = LocalContext.current
        val preferences = remember { context.getSharedPreferences("rawflow_export", android.content.Context.MODE_PRIVATE) }
        val days = remember(ready) { ready.groupBy { EventNaming.day(it.capturedAt.takeIf { time -> time > 0 } ?: it.importedAt) }.toSortedMap() }
        val events = remember(days) {
            mutableStateMapOf<String, String>().apply {
                days.forEach { (day, photos) ->
                    put(day, preferences.getString("event_$day", null) ?: EventNaming.guess(day, photos.map { it.path }, photos.map { it.tags.split(',').map(String::trim) }) ?: "")
                }
            }
        }
        var groupDays by remember { mutableStateOf(preferences.getBoolean("group_days", true)) }
        AlertDialog(onDismissRequest = { dialog = "" }, title = { Text(stringResource(R.string.export_events_title)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                days.forEach { (day, photos) ->
                    OutlinedTextField(value = events[day].orEmpty(), onValueChange = { events[day] = it }, singleLine = true,
                        label = { Text(stringResource(R.string.export_event_day, day, photos.size)) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = groupDays, onCheckedChange = { groupDays = it })
                    Text(stringResource(R.string.export_group_days))
                }
            } },
            confirmButton = { TextButton(onClick = {
                val edit = preferences.edit().putBoolean("group_days", groupDays)
                events.forEach { (day, event) -> edit.putString("event_$day", event.trim()) }
                edit.apply(); dialog = ""; batch.onSave(ready)
            }) { Text(stringResource(R.string.export_choose_folder)) } },
            dismissButton = { TextButton(onClick = { dialog = "" }) { Text(stringResource(R.string.close)) } })
    }
    if (dialog == "process") {
        var style by remember { mutableStateOf(prefs.style) }
        var strength by remember { mutableIntStateOf(prefs.strength) }
        AlertDialog(onDismissRequest = { dialog = "" },
            title = { Text(stringResource(R.string.process_count, chosen.size)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.process_info), style = MaterialTheme.typography.bodySmall)
                StyleOptions(style, strength, { style = it }, { strength = it })
            } },
            confirmButton = { TextButton(onClick = { dialog = ""; batch.onProcess(chosen, style, strength); onDone() }, modifier = Modifier.testTag("process-confirm")) { Text(stringResource(R.string.process)) } },
            dismissButton = { TextButton(onClick = { dialog = "" }) { Text(stringResource(R.string.close)) } })
    }
    if (dialog == "delete") DeleteDialog(chosen.size, onDismiss = { dialog = "" }) { everywhere -> dialog = ""; batch.onDelete(chosen, everywhere); onDone() }
}

@Composable
internal fun DeleteDialog(count: Int, onDismiss: () -> Unit, onDelete: (Boolean) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_count, count)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.delete_app_info), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { onDelete(false) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.delete_app)) }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.delete_phone_info), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { onDelete(true) }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) { Text(stringResource(R.string.delete_phone)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } })
}

internal fun ratingMark(rating: String?): String = when (rating) { "after" -> "👍"; "before" -> "👎"; else -> "" }

/** One line of the list view. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PhotoRow(photo: Photo, cache: ThumbnailCache, rating: String?, selecting: Boolean, chosen: Boolean, main: Boolean?, onMain: () -> Unit, onLong: () -> Unit, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Card(Modifier.fillMaxWidth().clip(shape).combinedClickable(onLongClick = onLong, onClick = onClick), shape = shape,
        colors = CardDefaults.cardColors(containerColor = if (chosen) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            PreviewImage(photo, cache, 256, false, Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)), ContentScale.Crop)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(photo.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(listOf(stringResource(stateLabel(photo.state)), stringResource(styleLabel(photo.style)), ratingMark(rating)).filter { it.isNotEmpty() }.joinToString(" · "),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(photo.capturedAt.takeIf { it > 0 } ?: photo.importedAt)),
                    maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (main != null && chosen) Text(stringResource(if (main) R.string.stack_main else R.string.stack_use_main), Modifier.clickable(onClick = onMain).padding(vertical = 8.dp), color = MaterialTheme.colorScheme.primary)
            }
            if (selecting) Checkbox(checked = chosen, onCheckedChange = { onClick() })
        }
    }
}
