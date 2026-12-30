package com.davoyans.rawflow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/** Decodes only the requested preview size. Cache is memory bounded and never stores RAW pixels on disk. */
class ThumbnailCache(private val context: Context) {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val decoding = Semaphore(3)

    suspend fun load(photo: Photo, edge: Int, original: Boolean = false): Bitmap? {
        val size = edge.coerceIn(128, 2048)
        val wantsOutput = photo.state == "Ready" && !original
        val output = photo.outputUri.takeIf { wantsOutput }
        if (wantsOutput && output == null) return null
        val key = "${photo.sha256}:${photo.revision}:$output:$size"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            decoding.withPermit {
                cache.get(key)?.let { return@withPermit it }
                val decoded = if (output != null) tryDecode {
                    boundedBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(output)), size)
                } else null
                val result = if (output != null) decoded else tryDecode {
                    boundedBitmap(ImageDecoder.createSource(File(photo.path)), size)
                }
                // A missing exported image is never misrepresented as the optimized result.
                if (result != null) cache.put(key, result)
                result
            }
        }
    }

    fun evict(hash: String) { cache.snapshot().keys.filter { it.startsWith("$hash:") }.forEach { cache.remove(it) } }

    private fun tryDecode(action: () -> Bitmap): Bitmap? = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) { null }
}
