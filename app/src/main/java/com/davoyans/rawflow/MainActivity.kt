package com.davoyans.rawflow

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private var progress by mutableStateOf<String?>(null)
    private val picker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { import(it, false) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as RawFlowApp
        setContent {
            val photos by app.db.photos().observe().collectAsState(initial = emptyList())
            MaterialTheme {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    Text("RawFlow", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { picker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = progress == null) { Text("Import photos") }
                    progress?.let { Text(it); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    Text("Photos", style = MaterialTheme.typography.titleLarge)
                    LazyColumn { items(photos, key = { it.id }) { photo ->
                        Column(Modifier.fillMaxWidth().clickable(enabled = photo.outputUri != null) {
                            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(photo.outputUri), "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }.padding(vertical = 10.dp)) {
                            Text("Photo ${photo.id} · ${photo.state}")
                            Text(photo.error ?: if (photo.state == "Ready") "Unchanged JPEG copy (optimization not yet implemented)" else "Import date: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(photo.importedAt))}", style = MaterialTheme.typography.bodySmall)
                        }
                    } }
                }
            }
        }
        schedule()
        if (savedInstanceState == null) {
            val uris = when (intent.action) {
                Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.toList().orEmpty()
                else -> emptyList()
            }
            if (uris.isNotEmpty()) import(uris, true)
        }
    }
    private fun schedule() {
        WorkManager.getInstance(this).enqueueUniqueWork("rawflow-queue", ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<QueueWorker>().build())
    }
    private fun import(uris: List<Uri>, finishAfter: Boolean) {
        if (uris.isEmpty()) return
        lifecycleScope.launch {
            var added = 0; var failed = 0; var raw = 0; var small = false
            val dao = (application as RawFlowApp).db.photos()
            for ((index, uri) in uris.withIndex()) {
                progress = "Copying ${index + 1} of ${uris.size}"
                val result = withContext(Dispatchers.IO) {
                    val temp = File.createTempFile("import-", ".tmp", filesDir)
                    try {
                        val type = contentResolver.getType(uri).orEmpty().lowercase()
                        val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
                        if (name.endsWith(".arw", true) || type.contains("sony") || type.contains("raw")) return@withContext "raw"
                        val hash = copyAndHash(contentResolver.openInputStream(uri) ?: error("Cannot open photo"), temp)
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(temp.path, opts)
                        if (opts.outWidth <= 0 || opts.outHeight <= 0) error("Unsupported or corrupt image")
                        // The initial release only publishes JPEGs; avoid treating RAW previews as images.
                        if (opts.outMimeType != "image/jpeg") error("Only JPEG is supported in this build")
                        if (dao.byHash(hash) != null) return@withContext "duplicate"
                        val dest = File(filesDir, "$hash.jpg")
                        if (!temp.renameTo(dest)) error("Cannot save private copy")
                        val id = dao.insert(Photo(sha256 = hash, path = dest.path, importedAt = System.currentTimeMillis()))
                        if (id == -1L) return@withContext "duplicate"
                        if (opts.outWidth.toLong() * opts.outHeight <= 2_100_000L) "small" else "added"
                    } catch (e: Exception) { "failed" } finally { temp.delete() }
                }
                when (result) { "added" -> added++; "small" -> { added++; small = true }; "raw" -> raw++; "failed" -> failed++ }
            }
            schedule(); progress = null
            val message = buildString { append("$added photos added"); if (raw > 0) append(". RAW is not supported yet"); if (failed > 0) append(". $failed could not be imported") }
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            if (small && !getPreferences(MODE_PRIVATE).getBoolean("smallWarning", false)) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("smallWarning", true).apply()
                Toast.makeText(this@MainActivity, "Small copy received. Set Image Size for Importing to Original in Imaging Edge Mobile.", Toast.LENGTH_LONG).show()
            }
            if (finishAfter) finish()
        }
    }
}
