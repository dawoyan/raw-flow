package com.davoyans.rawflow

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class SonyCameraProtocolTest {
    @Test fun browsesAfterUnsupportedTransferStartAndDownloadsSelectedPhoto() {
        val server = ServerSocket(0)
        val requests = Collections.synchronizedList(mutableListOf<String>())
        val jpeg = byteArrayOf(1, 2, 3, 4)
        val worker = thread {
            try {
                while (!server.isClosed) server.accept().use { socket ->
                    val input = socket.getInputStream()
                    fun line(): String {
                        val out = StringBuilder()
                        while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) out.append(c.toChar()) }
                        return out.toString()
                    }
                    val first = line(); val headers = mutableListOf<String>()
                    while (true) { val h = line(); if (h.isEmpty()) break; headers.add(h) }
                    val size = headers.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
                    val bytes = ByteArray(size); var got = 0
                    while (got < size) { val n = input.read(bytes, got, size - got); if (n < 0) break; got += n }
                    val body = bytes.toString(Charsets.UTF_8)
                    requests.add(first + " " + headers.joinToString(" ") + " " + body)
                    val isStart = headers.any { it.contains("X_TransferStart") }
                    val data: ByteArray = when {
                        first.contains("DmsDescPush.xml") -> "<root/>".toByteArray()
                        isStart -> "<error/>".toByteArray()
                        first.contains("ContentDirectory") -> {
                            val didl = if (body.contains("<ObjectID>PushRoot</ObjectID>"))
                                """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"><container id="folder"/></DIDL-Lite>"""
                            else """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/"><item id="photo1"><dc:title>DSC001.jpg</dc:title><res protocolInfo="image/jpeg;DLNA.ORG_PN=JPEG_TN" size="4">http://127.0.0.1:${server.localPort}/thumb</res><res protocolInfo="image/jpeg;DLNA.ORG_PN=JPEG_LRG" size="1000">http://127.0.0.1:${server.localPort}/photo</res></item></DIDL-Lite>"""
                            val escaped = didl.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                            "<Envelope><Result>$escaped</Result><NumberReturned>1</NumberReturned><TotalMatches>1</TotalMatches></Envelope>".toByteArray()
                        }
                        else -> jpeg
                    }
                    val status = if (isStart) "500 Internal Server Error" else "200 OK"
                    socket.getOutputStream().apply { write("HTTP/1.1 $status\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(data); flush() }
                }
            } catch (_: java.net.SocketException) { }
        }
        try {
            val camera = SonyCamera("127.0.0.1", server.localPort) { it.openConnection() as HttpURLConnection }
            camera.start()
            val photo = camera.photos().single()
            assertEquals("DSC001.jpg", photo.title)
            assertTrue(photo.thumb.endsWith("/thumb"))
            assertTrue(photo.full.endsWith("/photo"))
            assertArrayEquals(jpeg, camera.bytes(photo.full))
            camera.end()
            assertTrue(requests.any { it.contains("ContentDirectory:1#Browse") && it.contains("<ObjectID>PushRoot</ObjectID>") })
            assertFalse(requests.any { it.contains("X_TransferEnd") })
        } finally { server.close(); worker.join(3000) }
    }
}
