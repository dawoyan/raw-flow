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
 * which pixels belong to a person, and where the animals and their faces are. [marks] are faces the user pointed out, as
 * left, top, right, bottom fractions. Blocking; call from a background thread.
 */
fun analyzePhoto(photo: Bitmap, marks: List<FloatArray> = emptyList(), exclusions: List<FloatArray> = emptyList(), suppressed: List<DetectedArea> = emptyList(), extraEyes: List<FloatArray> = emptyList(), forcedFaces: List<FloatArray> = emptyList(), includeGeneric: Boolean = false): PhotoLayers {
    val (w, h) = targetDimensions(photo.width, photo.height, MAP_EDGE)
    val small = Bitmap.createScaledBitmap(photo, w, h, true)
    try {
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        val found = logged("faces", "search", marks.map { it to typicalFace(it) }, { "${it.size} used" }) { findFaces(photo, marks) }
            .filterNot { (box, _) -> faceIsExcluded(box, exclusions) || isSuppressed(DetectedArea(DetectedAreaKind.Face, box[0], box[1], box[2], box[3]), suppressed) }
        val manual = forcedFaces.filter { m -> found.none { (box, _) -> (m[0] + m[2]) / 2 in box[0]..box[2] && (m[1] + m[3]) / 2 in box[1]..box[3] } }.map { it to typicalFace(it) }
        val allFaces = found + manual
        val faces = allFaces.map { (_, shape) -> FaceShape(shape.oval, shape.eyes.filterNot { eye -> polygonArea(DetectedAreaKind.Eyes, eye)?.let { isSuppressed(it, suppressed) } == true }, shape.mouth, shape.lips, shape.brows) }
        val people = allFaces.map { (m, _) -> RectF(m[0], m[1], m[2], m[3]) }
        val boxes = people.map { Rect((it.left * w).toInt(), (it.top * h).toInt(), (it.right * w).toInt(), (it.bottom * h).toInt()) }
        // Without a face the whole picture is the scene. The person model is unreliable on landscapes and animals.
        val person = if (faces.isEmpty()) null else logged("faces", "person outline", null, { if (it == null) "not usable" else "found" }) { findPeople(small, boxes) }
        val animals = logged("animals", "search", emptyList<AnimalShape>(), { found -> if (found.isEmpty()) "none" else found.joinToString { "${it.kind}${if (it.head != null) " with face" else ""}" } }) { AnimalFinder.find(photo, people).filterNot { animal ->
            val box = animal.body
            runCatching { isSuppressed(DetectedArea(DetectedAreaKind.Animal, box[0], box[1], box[2], box[3]), suppressed) }.getOrDefault(false)
        } }
        val teeth = detectTeethAreas(pixels, w, h, faces).filterNot { isSuppressed(it, suppressed) }
        val generic = (if (includeGeneric) logged("areas", "object search", emptyList<DetectedArea>(), { "${it.size} found" }) { findGenericAreas(small) } else emptyList())
            .filterNot { area -> isSuppressed(area, suppressed) || people.any { rect -> rect.contains((area.left + area.right) / 2, (area.top + area.bottom) / 2) } || animals.any { animal ->
                val box = animal.body; val x = (area.left + area.right) / 2; val y = (area.top + area.bottom) / 2
                x in box[0]..box[2] && y in box[1]..box[3]
            } }
        return PhotoLayers(pixels, w, h, faces, person, animals, extraEyes, generic, teeth).also { DebugLog.add("scene", "${it.scene}") }
    } finally { if (small !== photo) small.recycle() }
}

private fun evenCopy(image: Bitmap): Bitmap {
    val px = IntArray(image.width * image.height); image.getPixels(px, 0, image.width, 0, 0, image.width, image.height)
    return Bitmap.createBitmap(evenLight(px, image.width, image.height), image.width, image.height, Bitmap.Config.ARGB_8888)
}

/** Where the picture clearly shows a person, and their head if the outline has one; or null. */
private fun personArea(image: Bitmap): Pair<Rect, FloatArray?>? {
    val segmenter = Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build())
    try {
        val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(image, 0)), DETECT_SECONDS, TimeUnit.SECONDS)
        val values = mask.buffer.apply { rewind() }.asFloatBuffer()
        val area = Rect(mask.width, mask.height, 0, 0); var count = 0; var all = 0
        for (y in 0 until mask.height step 4) for (x in 0 until mask.width step 4) {
            all++
            if (values.get(y * mask.width + x) > 0.75f) {
                count++
                area.left = min(area.left, x); area.top = min(area.top, y); area.right = max(area.right, x + 1); area.bottom = max(area.bottom, y + 1)
            }
        }
        DebugLog.add("faces", "person model: ${count * 100 / max(1, all)}% of the picture")
        if (count < all / 80) return null
        fun sx(x: Int) = x * image.width / mask.width
        fun sy(y: Int) = y * image.height / mask.height
        return Rect(sx(area.left), sy(area.top), sx(area.right), sy(area.bottom)).takeIf { it.width() > 24 && it.height() > 24 }?.let { box ->
            box to headFromOutline(FloatArray(mask.width * mask.height) { values.get(it) }, mask.width, mask.height)
        }
    } finally { segmenter.close() }
}

/** Every face as its box in picture fractions and its shape. */
private fun findFaces(photo: Bitmap, marks: List<FloatArray>): List<Pair<FloatArray, FaceShape>> {
    val finder = FaceDetection.getClient(FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL).setMinFaceSize(0.04f).build())
    // Contours are only produced for one face per picture, so each face is looked at again in its own crop.
    val outliner = FaceDetection.getClient(FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL).setMinFaceSize(0.3f).build())
    val (w, h) = targetDimensions(photo.width, photo.height, 1280)
    val image = Bitmap.createScaledBitmap(photo, w, h, true)
    val even = lazy { evenCopy(image) }
    fun detect(b: Bitmap) = logged("faces", "detector on ${b.width}x${b.height}", emptyList<Face>(), { all -> "${all.size} faces" + all.joinToString("") { " ${it.boundingBox.toShortString()}${if (it.getLandmark(FaceLandmark.LEFT_EYE) == null) " no eyes" else ""}" } }) {
        Tasks.await(finder.process(InputImage.fromBitmap(b, 0)), DETECT_SECONDS, TimeUnit.SECONDS)
    }
    /** Closer look at one part, enlarged; both as it is and with evened light. */
    fun closer(area: Rect, edge: Int): Pair<Rect, FaceShape>? {
        if (area.width() < 24 || area.height() < 24) return null
        val scale = (edge / max(area.width(), area.height()).toFloat()).coerceIn(1f, 6f)
        for (from in listOf({ image }, { even.value })) {
            val whole = from()
            val cut = Bitmap.createBitmap(whole, area.left, area.top, area.width(), area.height())
            val big = Bitmap.createScaledBitmap(cut, (area.width() * scale).roundToInt(), (area.height() * scale).roundToInt(), true)
            try {
                val face = detect(big).filter { it.boundingBox.width() >= 40 && it.getLandmark(FaceLandmark.LEFT_EYE) != null && it.getLandmark(FaceLandmark.RIGHT_EYE) != null }
                    .maxByOrNull { it.boundingBox.width() } ?: continue
                val b = face.boundingBox
                val box = Rect((area.left + b.left / scale).toInt(), (area.top + b.top / scale).toInt(), (area.left + b.right / scale).toInt(), (area.top + b.bottom / scale).toInt())
                val shape = shapeFromLandmarks(face, w, h) { PointF(area.left + it.x / scale, area.top + it.y / scale) }
                return box to shape
            } finally { if (big !== cut && big !== whole) big.recycle(); if (cut !== whole) cut.recycle() }
        }
        return null
    }
    fun outline(box: Rect): FaceShape? {
        val margin = (max(box.width(), box.height()) * 0.35f).roundToInt()
        val crop = Rect(max(0, box.left - margin), max(0, box.top - margin), min(w, box.right + margin), min(h, box.bottom + margin))
        if (crop.width() < 8 || crop.height() < 8) return null
        val scale = (480f / max(crop.width(), crop.height())).coerceIn(1f, 6f)
        for (from in listOf({ image }, { even.value })) {
            val whole = from()
            val cut = Bitmap.createBitmap(whole, crop.left, crop.top, crop.width(), crop.height())
            val zoomed = Bitmap.createScaledBitmap(cut, (crop.width() * scale).roundToInt(), (crop.height() * scale).roundToInt(), true)
            try {
                Tasks.await(outliner.process(InputImage.fromBitmap(zoomed, 0)), DETECT_SECONDS, TimeUnit.SECONDS).maxByOrNull { it.boundingBox.width() }
                    ?.let { shapeFromContours(it) { p -> PointF((crop.left + p.x / scale) / w, (crop.top + p.y / scale) / h) } }?.let { return it }
            } finally { if (zoomed !== cut && zoomed !== whole) zoomed.recycle(); if (cut !== whole) cut.recycle() }
        }
        return null
    }
    try {
        var how = "as is"
        var guess: FloatArray? = null
        var found = detect(image).map { Rect(it.boundingBox) to shapeFromLandmarks(it, w, h) { p -> p } }
        if (found.isEmpty()) { how = "evened light"; found = detect(even.value).map { Rect(it.boundingBox) to shapeFromLandmarks(it, w, h) { p -> p } } }
        if (found.isEmpty()) {
            // Small or very dark faces: look closer, but only where the outline of a person is seen, so other photos stay quick.
            how = "close look"
            val seen = logged("faces", "looking for a person", null, { it?.first?.toShortString() ?: "none" }) { personArea(even.value) }
            if (seen != null) {
                val person = seen.first
                val pad = person.width() / 8
                val left = max(0, person.left - pad); val right = min(w, person.right + pad); val top = max(0, person.top - pad)
                // First the upper part as high as it is wide, then the whole person.
                for (bottom in listOf(top + (right - left), person.bottom).map { min(h, it) }.distinct())
                    if (found.isEmpty()) closer(Rect(left, top, right, bottom), 800)?.let { found = listOf(it) }
                if (found.isEmpty()) guess = seen.second
                if (found.isEmpty()) DebugLog.add("faces", "head from the outline: ${guess?.joinToString { "%.3f".format(it) } ?: "not clear"}")
            }
        }
        // A cat or dog is sometimes taken for a person; it must not get smooth skin.
        val kept = found.sortedByDescending { it.first.width() }.take(MAX_FACES)
            .filterNot { (box, _) -> logged("faces", "is ${box.toShortString()} an animal", false, { "$it" }) { AnimalFinder.isAnimal(image, box) } }
        DebugLog.add("faces", "${found.size} found, last try: $how, ${kept.size} human, ${marks.size} marked by hand")
        fun fractions(b: Rect) = floatArrayOf(b.left / w.toFloat(), b.top / h.toFloat(), b.right / w.toFloat(), b.bottom / h.toFloat())
        val automatic = kept.map { (box, rough) -> fractions(box) to (logged<FaceShape?>("faces", "outline of eyes and lips", null, { if (it == null) "none, using a simple shape" else "found" }) { outline(box) } ?: rough) }
        // The user's own marks always count, whatever the detector thinks.
        val marked = marks.filter { m -> automatic.none { (a, _) -> (m[0] + m[2]) / 2 in a[0]..a[2] && (m[1] + m[3]) / 2 in a[1]..a[3] } }.map { m ->
            val px = (m[2] - m[0]) * w; val py = (m[3] - m[1]) * h
            val area = Rect(max(0f, m[0] * w - px * .6f).toInt(), max(0f, m[1] * h - py * .6f).toInt(), min(w.toFloat(), m[2] * w + px * .6f).toInt(), min(h.toFloat(), m[3] * h + py * .6f).toInt())
            val seen = closer(area, 640)
            if (seen != null && Rect.intersects(seen.first, Rect((m[0] * w).toInt(), (m[1] * h).toInt(), (m[2] * w).toInt(), (m[3] * h).toInt())))
                fractions(seen.first) to (logged<FaceShape?>("faces", "outline of the marked face", null) { outline(seen.first) } ?: seen.second)
            else m to typicalFace(m)
        }
        // Only a person's shape was recognised: light up the head rather than doing nothing.
        val guessed = guess?.takeIf { automatic.isEmpty() && marked.isEmpty() }?.let { listOf(it to typicalFace(it, guessed = true)) }.orEmpty()
        return automatic + marked + guessed
    } finally { finder.close(); outliner.close(); if (even.isInitialized()) even.value.recycle(); if (image !== photo) image.recycle() }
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
private fun shapeFromLandmarks(face: Face, w: Int, h: Int, place: (PointF) -> PointF): FaceShape {
    val box = face.boundingBox
    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float) = FloatArray(48) {
        val angle = (it / 2) * 2 * Math.PI / 24
        if (it % 2 == 0) (cx + rx * cos(angle).toFloat()) / w else (cy + ry * sin(angle).toFloat()) / h
    }
    val corner = place(PointF(box.left.toFloat(), box.top.toFloat())); val far = place(PointF(box.right.toFloat(), box.bottom.toFloat()))
    val size = far.x - corner.x
    fun mark(type: Int) = face.getLandmark(type)?.position?.let(place)
    val eyes = listOfNotNull(mark(FaceLandmark.LEFT_EYE), mark(FaceLandmark.RIGHT_EYE)).map { ellipse(it.x, it.y, size * 0.1f, size * 0.045f) }
    val left = mark(FaceLandmark.MOUTH_LEFT); val right = mark(FaceLandmark.MOUTH_RIGHT)
    val mouth = if (left != null && right != null) ellipse((left.x + right.x) / 2, (left.y + right.y) / 2, size * 0.22f, size * 0.12f) else FloatArray(0)
    return FaceShape(ellipse((corner.x + far.x) / 2, (corner.y + far.y) / 2, size * 0.43f, (far.y - corner.y) * 0.5f), eyes, mouth, emptyList())
}

private fun findPeople(image: Bitmap, faces: List<Rect>): FloatArray? {
    val segmenter = Segmentation.getClient(SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build())
    try {
        val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(image, 0)), DETECT_SECONDS, TimeUnit.SECONDS)
        val values = mask.buffer.apply { rewind() }.asFloatBuffer()
        val out = FloatArray(image.width * image.height)
        for (y in 0 until image.height) {
            val my = y * mask.height / image.height
            for (x in 0 until image.width) out[y * image.width + x] =
                values.get(my * mask.width + x * mask.width / image.width).coerceIn(0f, 1f)
        }
        // A mask that misses the faces themselves is worse than the simple shape.
        val covered = faces.count { f ->
            val x = f.centerX().coerceIn(0, image.width - 1); val y = f.centerY().coerceIn(0, image.height - 1)
            out[y * image.width + x] > 0.5f
        }
        return out.takeIf { covered * 2 >= faces.size }
    } finally { segmenter.close() }
}
