package com.davoyans.rawflow

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import javax.xml.parsers.DocumentBuilderFactory

internal data class CameraPhoto(val id: String, val title: String, val full: String, val thumb: String)

/** Browses Sony's local ContentDirectory service. No camera files are changed. */
internal class SonyCamera(private val host: String, private val port: Int = 64321,
                          private val open: (URL) -> HttpURLConnection) {
    constructor(network: Network, host: String) : this(host, 64321, { network.openConnection(it) as HttpURLConnection })
    private val base = "http://$host:$port"
    private var transferStarted = false
    private fun request(path: String, action: String? = null, body: String? = null, service: String = "urn:schemas-sony-com:service:XPushList:1"): ByteArray {
        val url = URL(if (path.startsWith("http://")) path else base + path)
        require(url.protocol == "http" && url.host == host) { "Camera returned an unexpected address" }
        val conn = open(url)
        conn.connectTimeout = 8000; conn.readTimeout = 30000; conn.instanceFollowRedirects = false
        try {
            if (action != null) {
                conn.requestMethod = "POST"; conn.doOutput = true
                conn.setRequestProperty("SOAPACTION", "\"$service#$action\"")
                conn.setRequestProperty("Content-Type", "text/xml; charset=utf-8")
                conn.outputStream.use { it.write(body!!.toByteArray()) }
            }
            if (conn.responseCode != 200) throw CameraHttpException(conn.responseCode, action ?: path)
            return conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
    }
    private fun soap(action: String, arguments: String = ""): String {
        val xml = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:$action xmlns:u="urn:schemas-sony-com:service:XPushList:1">$arguments</u:$action></s:Body></s:Envelope>"""
        return request("/upnp/control/XPushList", action, xml).toString(Charsets.UTF_8)
    }
    fun start() {
        request("/DmsDescPush.xml")
        // TransferStart is valid only in push mode; Sony cameras may return 500 in phone selection mode.
        try { soap("X_TransferStart"); transferStarted = true }
        catch (e: CameraHttpException) { if (e.code != 500) throw e }
    }
    fun end() { if (transferStarted) runCatching { soap("X_TransferEnd", "<ErrCode>0</ErrCode>") } }
    fun bytes(url: String) = request(url)
    fun download(url: String, file: File) {
        val target = URL(url)
        require(target.protocol == "http" && target.host == host) { "Camera returned an unexpected address" }
        val conn = open(target)
        conn.connectTimeout = 8000; conn.readTimeout = 30000; conn.instanceFollowRedirects = false
        try {
            check(conn.responseCode == 200) { "Camera returned HTTP ${conn.responseCode}" }
            conn.inputStream.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
        } finally { conn.disconnect() }
    }
    fun photos(): List<CameraPhoto> {
        val photos = mutableListOf<CameraPhoto>(); val visited = mutableSetOf<String>()
        fun walk(id: String) {
            if (!visited.add(id) || visited.size > 1000) return
            var offset = 0
            while (true) {
                val escaped = id.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                val args = "<ObjectID>$escaped</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter><StartingIndex>$offset</StartingIndex><RequestedCount>100</RequestedCount><SortCriteria></SortCriteria>"
                val xml = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:Browse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">$args</u:Browse></s:Body></s:Envelope>"""
                val response = request("/upnp/control/ContentDirectory", "Browse", xml, "urn:schemas-upnp-org:service:ContentDirectory:1").toString(Charsets.UTF_8)
                var doc = parseCameraXml(response)
                fun number(name: String) = doc.getElementsByTagNameNS("*", name).item(0)?.textContent?.trim()?.toIntOrNull()
                val returned = number("NumberReturned")
                val total = number("TotalMatches")
                val result = doc.getElementsByTagNameNS("*", "Result")
                if (result.length > 0 && result.item(0).textContent.trim().startsWith("<")) doc = parseCameraXml(result.item(0).textContent)
                val containers = doc.getElementsByTagNameNS("*", "container")
                val ids = (0 until containers.length).map { (containers.item(it) as Element).getAttribute("id") }.filter { it.isNotBlank() }
                val items = doc.getElementsByTagNameNS("*", "item")
                val count = items.length + ids.size
                for (i in 0 until items.length) {
                    val item = items.item(i) as Element
                    val resources = item.getElementsByTagNameNS("*", "res")
                    val entries = (0 until resources.length).map { resources.item(it) as Element }.filter { it.textContent.trim().startsWith("http://") }
                    if (entries.isEmpty()) continue
                    fun isQuality(e: Element, q: String) = e.getAttribute("protocolInfo").contains(q, true) || e.textContent.contains(q, true)
                    val full = (entries.maxByOrNull { it.getAttribute("size").toLongOrNull() ?: 0L }?.takeIf { (it.getAttribute("size").toLongOrNull() ?: 0L) > 0 }
                        ?: entries.firstOrNull { isQuality(it, "_LRG") } ?: entries.last()).textContent.trim()
                    val thumb = (entries.firstOrNull { isQuality(it, "_TN") || isQuality(it, "thumb") } ?: entries.first()).textContent.trim()
                    val title = item.getElementsByTagNameNS("*", "title").item(0)?.textContent ?: "Photo"
                    photos.add(CameraPhoto(item.getAttribute("id"), title, full, thumb))
                }
                ids.forEach(::walk)
                val advanced = returned ?: count
                if (advanced <= 0 || (total != null && offset + advanced >= total) || (total == null && count < 100)) break
                offset += advanced
                if (offset > 20000) break
            }
        }
        var lastError: Exception? = null
        for (root in listOf("PushRoot", "PhotoRoot", "0")) {
            visited.clear()
            try { walk(root); if (photos.isNotEmpty()) break } catch (e: Exception) { lastError = e }
        }
        if (photos.isEmpty() && lastError != null) throw lastError
        return photos.distinctBy { it.id.ifBlank { it.full } }
    }
}

internal class CameraHttpException(val code: Int, operation: String) : Exception("$operation: camera returned HTTP $code")

private fun parseCameraXml(xml: String): org.w3c.dom.Document {
    require(!xml.contains("<!DOCTYPE", ignoreCase = true) && !xml.contains("<!ENTITY", ignoreCase = true)) { "Unsupported camera XML" }
    return DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(InputSource(StringReader(xml)))
}

@Composable
internal fun SonyCameraScreen(onClose: () -> Unit, onImport: (List<Uri>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var camera by remember { mutableStateOf<SonyCamera?>(null) }
    var photos by remember { mutableStateOf<List<CameraPhoto>>(emptyList()) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("On the camera choose Network → Send to Smartphone → Select on Smartphone. Join the camera Wi-Fi in Android settings using the SSID and password shown on the camera, then return here.") }
    DisposableEffect(camera) { onDispose { camera?.let { c -> Thread { c.end() }.start() } } }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Sony camera", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onClose) { Text("Close") }
        }
        Text(message, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }) { Text("Wi-Fi settings") }
            Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching {
                        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                        val network = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true } ?: error("Connect to the camera Wi-Fi first")
                        val host = cm.getLinkProperties(network)?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }?.gateway?.hostAddress ?: "192.168.122.1"
                        SonyCamera(network, host).also { it.start() }.let { it to it.photos() }
                    } }
                    result.onSuccess { (c, list) -> camera = c; photos = list; selected = emptySet(); message = if (list.isEmpty()) "No photos were found. Check the camera is set to Select on Smartphone." else "Select photos to import. RAW photos are sent by the camera as JPEG." }
                        .onFailure { message = "Could not connect: ${it.message}. Check the camera and Wi-Fi, then try again." }
                    busy = false
                }
            }) { Text("Connect") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (photos.isNotEmpty()) {
            Button(enabled = selected.isNotEmpty() && !busy, onClick = {
                val chosen = photos.filter { it.id in selected }; val c = camera ?: return@Button
                busy = true; message = "Downloading ${chosen.size} photos…"
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching {
                        val dir = File(context.filesDir, "camera-imports").apply { mkdirs() }
                        val downloaded = mutableListOf<File>()
                        try { chosen.map { photo ->
                            val file = File.createTempFile("sony-", ".jpg", dir)
                            try { c.download(photo.full, file); downloaded.add(file); FileProvider.getUriForFile(context, "${context.packageName}.imports", file) }
                            catch (e: Exception) { file.delete(); throw e }
                        } } catch (e: Exception) { downloaded.forEach { it.delete() }; throw e }
                    } }
                    result.onSuccess { onImport(it); onClose() }.onFailure { message = "Download failed: ${it.message}. Try again." }
                    busy = false
                }
            }) { Text("Import selected (${selected.size})") }
            LazyVerticalGrid(columns = GridCells.Adaptive(110.dp), modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(photos, key = { it.id }) { photo ->
                    var image by remember(photo.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
                    LaunchedEffect(photo.id, camera) { image = withContext(Dispatchers.IO) { runCatching { val b = camera!!.bytes(photo.thumb); BitmapFactory.decodeByteArray(b, 0, b.size) }.getOrNull() } }
                    Column(Modifier.padding(4.dp).clickable { selected = if (photo.id in selected) selected - photo.id else selected + photo.id }) {
                        image?.let { Image(it.asImageBitmap(), photo.title, Modifier.fillMaxWidth().height(100.dp)) }
                        Text((if (photo.id in selected) "✓ " else "") + photo.title, maxLines = 2)
                    }
                }
            }
        }
    }
}
