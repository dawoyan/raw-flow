package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val MAX_FACES = 8
private const val DETECT_SECONDS = 20L

/**
 * Finds the people and animals in a photo with bundled on-device models: every face, the outline of its eyes and lips,
 * which pixels belong to a person, and where the animals and their faces are. Blocking; call from a background thread.
 */
fun analyzePhoto(photo: Bitmap): PhotoLayers {
    val (w, h) = targetDimensions(photo.width, photo.height, MAP_EDGE)
    val small = Bitmap.createScaledBitmap(photo, w, h, true)
    try {
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        val boxes = mutableListOf<Rect>()
        val faces = try { findFaces(small, boxes) } catch (e: Exception) { failed("Face detection", e); emptyList() }
        // Without a face the whole picture is the scene. The person model is unreliable on landscapes and animals.
        val person = if (faces.isEmpty()) null else try { findPeople(small, boxes) } catch (e: Exception) { failed("Person outline", e); null }
        val people = boxes.map { RectF(it.left / w.toFloat(), it.top / h.toFloat(), it.right / w.toFloat(), it.bottom / h.toFloat()) }
        val animals = try { AnimalFinder.find(photo, people) } catch (e: Exception) { failed("Animal detection", e); emptyList() }
        return PhotoLayers(pixels, w, h, faces, person, animals)
    } finally { if (small !== photo) small.recycle() }
}

private fun failed(what: String, e: Exception) {
    if (e is InterruptedException) { Thread.currentThread().interrupt(); throw e }
    android.util.Log.w("RawFlowScene", "$what failed", e)
}

private fun findFaces(image: Bitmap, boxes: MutableList<Rect>): List<FaceShape> {
    val finder = FaceDetection.getClient(FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL).setMinFaceSize(0.04f).build())
    // Contours are only produced for one face per picture, so each face is looked at again in its own crop.
    val outliner = FaceDetection.getClient(FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL).setMinFaceSize(0.3f).build())
    try {
        val found = Tasks.await(finder.process(InputImage.fromBitmap(image, 0)), DETECT_SECONDS, TimeUnit.SECONDS)
            .sortedByDescending { it.boundingBox.width() }.take(MAX_FACES)
            // A cat or dog is sometimes taken for a person; it must not get smooth skin.
            .filterNot { face -> try { AnimalFinder.isAnimal(image, face.boundingBox) } catch (e: Exception) { failed("Animal check", e); false } }
        return found.map { face ->
            val box = face.boundingBox
            boxes += Rect(box)
            val margin = (max(box.width(), box.height()) * 0.35f).roundToInt()
            val crop = Rect(max(0, box.left - margin), max(0, box.top - margin), min(image.width, box.right + margin), min(image.height, box.bottom + margin))
            val detailed = if (crop.width() < 8 || crop.height() < 8) null else {
                val scale = (480f / max(crop.width(), crop.height())).coerceIn(1f, 6f)
                val cut = Bitmap.createBitmap(image, crop.left, crop.top, crop.width(), crop.height())
                val zoomed = Bitmap.createScaledBitmap(cut, (crop.width() * scale).roundToInt(), (crop.height() * scale).roundToInt(), true)
                try {
                    val outline = Tasks.await(outliner.process(InputImage.fromBitmap(zoomed, 0)), DETECT_SECONDS, TimeUnit.SECONDS)
                        .maxByOrNull { it.boundingBox.width() }
                    outline?.let { shapeFromContours(it) { p -> PointF((crop.left + p.x / scale) / image.width, (crop.top + p.y / scale) / image.height) } }
                } finally {
                    if (zoomed !== cut) zoomed.recycle()
                    if (cut !== image) cut.recycle()
                }
            }
            detailed ?: shapeFromLandmarks(face, image.width, image.height)
        }
    } finally { finder.close(); outliner.close() }
}

private fun List<PointF>.flat() = FloatArray(size * 2) { if (it % 2 == 0) this[it / 2].x else this[it / 2].y }

/** Closes two open lines into one outline without assuming which way either of them runs. */
private fun loop(a: List<PointF>, b: List<PointF>): List<PointF> {
    if (a.isEmpty() || b.isEmpty()) return emptyList()
    fun far(p: PointF, q: PointF) = (p.x - q.x) * (p.x - q.x) + (p.y - q.y) * (p.y - q.y)
    return a + if (far(a.last(), b.first()) <= far(a.last(), b.last())) b else b.reversed()
}

private fun shapeFromContours(face: Face, place: (PointF) -> PointF): FaceShape? {
    fun line(type: Int) = face.getContour(type)?.points.orEmpty().map(place)
    val oval = line(FaceContour.FACE)
    if (oval.size < 8) return null
    val upperTop = line(FaceContour.UPPER_LIP_TOP); val upperBottom = line(FaceContour.UPPER_LIP_BOTTOM)
    val lowerTop = line(FaceContour.LOWER_LIP_TOP); val lowerBottom = line(FaceContour.LOWER_LIP_BOTTOM)
    return FaceShape(oval.flat(),
        eyes = listOf(line(FaceContour.LEFT_EYE), line(FaceContour.RIGHT_EYE)).filter { it.size > 2 }.map { it.flat() },
        mouth = loop(upperTop, lowerBottom).flat(),
        lips = listOf(loop(upperTop, upperBottom).flat(), loop(lowerTop, lowerBottom).flat()),
        brows = listOf(loop(line(FaceContour.LEFT_EYEBROW_TOP), line(FaceContour.LEFT_EYEBROW_BOTTOM)).flat(),
            loop(line(FaceContour.RIGHT_EYEBROW_TOP), line(FaceContour.RIGHT_EYEBROW_BOTTOM)).flat()))
}

/** Profiles and very small faces have no contours: approximate them with ellipses. */
private fun shapeFromLandmarks(face: Face, w: Int, h: Int): FaceShape {
    val box = face.boundingBox
    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float) = FloatArray(48) {
        val angle = (it / 2) * 2 * Math.PI / 24
        if (it % 2 == 0) (cx + rx * cos(angle).toFloat()) / w else (cy + ry * sin(angle).toFloat()) / h
    }
    val size = box.width().toFloat()
    val eyes = listOf(FaceLandmark.LEFT_EYE, FaceLandmark.RIGHT_EYE).mapNotNull { face.getLandmark(it)?.position }
        .map { ellipse(it.x, it.y, size * 0.1f, size * 0.045f) }
    val left = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position; val right = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
    val mouth = if (left != null && right != null) ellipse((left.x + right.x) / 2, (left.y + right.y) / 2, size * 0.22f, size * 0.12f) else FloatArray(0)
    return FaceShape(ellipse(box.exactCenterX(), box.exactCenterY(), size * 0.43f, box.height() * 0.5f), eyes, mouth, emptyList())
}

private fun findPeople(image: Bitmap, faces: List<Rect>): FloatArray? {
    // People far away are too small for the model in the full picture, so look only where bodies can be.
    val area = Rect(image.width, image.height, 0, 0)
    for (f in faces) {
        area.left = min(area.left, f.left - f.width() * 3); area.right = max(area.right, f.right + f.width() * 3)
        area.top = min(area.top, f.top - f.height() * 3 / 2); area.bottom = max(area.bottom, f.bottom + f.height() * 8)
    }
    area.left = max(0, area.left); area.top = max(0, area.top)
    area.right = min(image.width, area.right); area.bottom = min(image.height, area.bottom)
    if (area.width() < 16 || area.height() < 16) return null
    if (area.width().toLong() * area.height() > image.width.toLong() * image.height * 6 / 10) area.set(0, 0, image.width, image.height)
    val cut = Bitmap.createBitmap(image, area.left, area.top, area.width(), area.height())
    val segmenter = Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build())
    try {
        val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(cut, 0)), DETECT_SECONDS, TimeUnit.SECONDS)
        val values = mask.buffer.apply { rewind() }.asFloatBuffer()
        val out = FloatArray(image.width * image.height)
        for (y in 0 until cut.height) {
            val my = y * mask.height / cut.height
            for (x in 0 until cut.width) out[(area.top + y) * image.width + area.left + x] =
                values.get(my * mask.width + x * mask.width / cut.width).coerceIn(0f, 1f)
        }
        // A mask that misses the faces themselves is worse than the simple shape.
        val covered = faces.count { f ->
            val x = f.centerX().coerceIn(0, image.width - 1); val y = f.centerY().coerceIn(0, image.height - 1)
            out[y * image.width + x] > 0.5f
        }
        return out.takeIf { covered * 2 >= faces.size }
    } finally { segmenter.close(); if (cut !== image) cut.recycle() }
}
