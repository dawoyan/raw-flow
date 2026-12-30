package com.davoyans.rawflow

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class AreaSuggestion(val kind: LocalAreaKind, val label: String, val confidence: Float?, val bounds: FloatArray? = null)

/** Label only the rectangle the user drew. Unknown labels are not presented as a prediction. */
internal fun suggestArea(bitmap: Bitmap, area: LocalArea): AreaSuggestion? {
    val left = (area.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
    val top = (area.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
    val right = (area.right * bitmap.width).toInt().coerceIn(left + 1, bitmap.width)
    val bottom = (area.bottom * bitmap.height).toInt().coerceIn(top + 1, bitmap.height)
    val crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
    val labeler = ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(.6f).build())
    try {
        val image = InputImage.fromBitmap(crop, 0)
        val faceDetector = FaceDetection.getClient(FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE).build())
        val face = try { runCatching { Tasks.await(faceDetector.process(image), 20, TimeUnit.SECONDS).maxByOrNull { it.boundingBox.width() * it.boundingBox.height() } }.getOrNull() } finally { faceDetector.close() }
        if (face != null) {
            val b = face.boundingBox
            val bounds = floatArrayOf((left + b.left.coerceIn(0, crop.width)) / bitmap.width.toFloat(), (top + b.top.coerceIn(0, crop.height)) / bitmap.height.toFloat(),
                (left + b.right.coerceIn(0, crop.width)) / bitmap.width.toFloat(), (top + b.bottom.coerceIn(0, crop.height)) / bitmap.height.toFloat())
            return AreaSuggestion(LocalAreaKind.Face, "", null, bounds.takeIf { it[2] > it[0] && it[3] > it[1] })
        }
        val suggestion = Tasks.await(labeler.process(image), 20, TimeUnit.SECONDS)
            .mapNotNull { label ->
                val kind = when (label.text.lowercase(Locale.US)) {
                    "animal", "mammal", "cat", "dog", "bird", "horse", "pet", "wildlife" -> LocalAreaKind.Animal
                    "sky", "cloud" -> LocalAreaKind.Sky
                    "nature", "plant", "tree", "flower", "forest", "landscape", "vegetation" -> LocalAreaKind.Nature
                    else -> null
                }
                kind?.let { AreaSuggestion(it, label.text, label.confidence) }
            }.maxByOrNull { it.confidence ?: 0f } ?: return null
        val finder = ObjectDetection.getClient(ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE).enableMultipleObjects().build())
        val box = try {
            runCatching { Tasks.await(finder.process(image), 20, TimeUnit.SECONDS).maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }?.boundingBox }.getOrNull()
        } finally { finder.close() }
        val bounds = box?.let {
            floatArrayOf((left + it.left.coerceIn(0, crop.width)) / bitmap.width.toFloat(), (top + it.top.coerceIn(0, crop.height)) / bitmap.height.toFloat(),
                (left + it.right.coerceIn(0, crop.width)) / bitmap.width.toFloat(), (top + it.bottom.coerceIn(0, crop.height)) / bitmap.height.toFloat())
        }?.takeIf { it[2] > it[0] && it[3] > it[1] }
        return suggestion.copy(bounds = bounds)
    } finally {
        labeler.close()
        if (crop !== bitmap) crop.recycle()
    }
}

/** Generic object candidates; all coordinates refer to the uncropped upright photo. */
internal fun findGenericAreas(bitmap: Bitmap): List<DetectedArea> {
    val finder = ObjectDetection.getClient(ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE).enableMultipleObjects().build())
    val labeler = ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(.65f).build())
    try {
        val image = InputImage.fromBitmap(bitmap, 0)
        val boxes = Tasks.await(finder.process(image), 10, TimeUnit.SECONDS).take(4)
        return boxes.mapNotNull { item ->
            val b = item.boundingBox
            val l = b.left.coerceIn(0, bitmap.width - 1); val t = b.top.coerceIn(0, bitmap.height - 1)
            val r = b.right.coerceIn(l + 1, bitmap.width); val bottom = b.bottom.coerceIn(t + 1, bitmap.height)
            if (r - l < 16 || bottom - t < 16) return@mapNotNull null
            val crop = Bitmap.createBitmap(bitmap, l, t, r - l, bottom - t)
            val labels = try { runCatching { Tasks.await(labeler.process(InputImage.fromBitmap(crop, 0)), 5, TimeUnit.SECONDS) }.getOrDefault(emptyList()) }
                finally { if (crop !== bitmap) crop.recycle() }
            val names = labels.map { it.text.lowercase(Locale.US) }.toSet()
            val kind = when {
                names.any { it in setOf("sky", "cloud") } -> DetectedAreaKind.Sky
                names.any { it in setOf("nature", "plant", "tree", "flower", "forest", "landscape", "vegetation") } -> DetectedAreaKind.Nature
                else -> DetectedAreaKind.Object
            }
            DetectedArea(kind, l / bitmap.width.toFloat(), t / bitmap.height.toFloat(), r / bitmap.width.toFloat(), bottom / bitmap.height.toFloat())
        }
    } finally { finder.close(); labeler.close() }
}
