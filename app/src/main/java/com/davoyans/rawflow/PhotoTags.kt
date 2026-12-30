package com.davoyans.rawflow

import android.content.Context
import android.graphics.ImageDecoder
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

internal fun tagsFor(scene: SceneInfo, labels: List<String>): List<String> {
    val tags = linkedSetOf<String>()
    when (scene.faces) { 1 -> tags += "person"; in 2..5 -> tags += "people"; in 6..Int.MAX_VALUE -> tags += "group" }
    if (scene.animals > 0) when (AnimalKind.entries.getOrElse(scene.animalKind) { AnimalKind.Other }) {
        AnimalKind.Cat -> tags += "cat"; AnimalKind.Dog -> tags += "dog"; AnimalKind.Bird -> tags += "bird"; AnimalKind.Horse -> tags += "horse"; else -> Unit
    }
    val allowedYoung = setOf("kid", "children", "baby", "teenager")
    val forbidden = setOf("man", "woman", "girl", "boy", "men", "women", "male", "female", "adult", "person", "people", "group", "child", "kid", "children", "baby", "teenager")
    val clean = labels.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotBlank() }
    clean.filter { it in allowedYoung }.forEach { tags += it }
    if ("child" in clean) tags += "children"
    clean.filter { label -> label !in forbidden && label.split(Regex("[^\\p{L}]+" )).none { it in forbidden } }.forEach { tags += it }
    return tags.take(8)
}

internal fun matchesTagQuery(photo: Photo, query: String): Boolean {
    val q = query.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) return true
    if (photo.displayName.contains(q, ignoreCase = true)) return true
    val aliases = when (q) { "kid" -> setOf("kid", "children", "child"); "people" -> setOf("people", "person"); else -> setOf(q) }
    return photo.tags.split(',').any { tag -> aliases.any { tag.trim().contains(it, ignoreCase = true) } }
}

class TagWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as RawFlowApp
        return app.heavyWork.withLock {
            withContext(Dispatchers.IO) {
                val labeler = ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(.6f).build())
                try {
                    for (photo in app.db.photos().untagged()) {
                        if (isStopped) return@withContext Result.retry()
                        if (!File(photo.path).isFile) continue
                        try {
                            val bitmap = boundedBitmap(ImageDecoder.createSource(File(photo.path)), 1280)
                            try {
                                if (bitmap.width < 32 || bitmap.height < 32) {
                                    app.db.photos().setAutomaticTags(photo.id, "")
                                    continue
                                }
                                val scene = analyzePhoto(bitmap).scene
                                val labels = Tasks.await(labeler.process(InputImage.fromBitmap(bitmap, 0)), 20, TimeUnit.SECONDS).map { it.text }
                                app.db.photos().setAutomaticTags(photo.id, tagsFor(scene, labels).joinToString(", "))
                            } finally { bitmap.recycle() }
                        } catch (_: java.io.FileNotFoundException) {
                            // The photo can be removed while a background tagging pass is starting.
                        } catch (e: Exception) { DebugLog.error("tags", "photo ${photo.id}", e) }
                    }
                    Result.success()
                } finally { labeler.close() }
            }
        }
    }
}
