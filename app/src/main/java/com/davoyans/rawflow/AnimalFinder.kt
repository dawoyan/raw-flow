package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabel
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private const val WAIT_SECONDS = 20L

/**
 * Finds animals and their faces on the device, the same way as Smart Cam. ML Kit has no animal face detector, so its
 * object detector gives the subjects, its labeler tells which of them are animals, and [AnimalFace] looks for the face
 * inside each one. Everything here blocks: call it from a background thread.
 */
internal object AnimalFinder {
    // Names used by ML Kit's label list, most telling first.
    private val names = listOf("cat", "dog", "bird", "horse", "duck", "penguin", "bear", "cattle", "bull", "turtle", "crocodile", "butterfly", "insect", "herd",
        "himalayan", "shikoku", "shetland sheepdog", "kitten", "puppy", "rabbit", "hamster", "sheep", "goat", "cow", "pet", "animal", "mammal")
    private val kinds = mapOf("cat" to AnimalKind.Cat, "himalayan" to AnimalKind.Cat, "kitten" to AnimalKind.Cat,
        "dog" to AnimalKind.Dog, "shikoku" to AnimalKind.Dog, "shetland sheepdog" to AnimalKind.Dog, "puppy" to AnimalKind.Dog,
        "bird" to AnimalKind.Bird, "duck" to AnimalKind.Bird, "penguin" to AnimalKind.Bird, "horse" to AnimalKind.Horse)
    private val human = setOf("selfie", "smile", "beard", "moustache", "eyelash", "skin", "person", "child", "baby", "crowd", "model", "glasses", "sunglasses", "goggles", "lipstick", "cool", "fun", "jersey", "jacket", "dress")
    private val objects by lazy { ObjectDetection.getClient(ObjectDetectorOptions.Builder().setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE).enableMultipleObjects().build()) }
    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.6f).build()) }

    private fun kindOf(labels: List<ImageLabel>): AnimalKind? {
        val seen = labels.map { it.text.lowercase(Locale.US) }
        val name = names.firstOrNull { it in seen } ?: return null
        return kinds[name] ?: AnimalKind.Other
    }

    /** Is this "human" face really an animal's? ML Kit's face detector sometimes takes a cat or dog for a person. */
    fun isAnimal(picture: Bitmap, face: Rect): Boolean {
        val area = padded(face, .15f, picture)
        if (area.width() < 32 || area.height() < 32) return false
        val seen = labels(picture, area)
        DebugLog.add("faces", "labels: ${seen.joinToString { "${it.text} ${(it.confidence * 100).toInt()}" }.ifEmpty { "none" }}")
        // Only a clear animal counts. A dark face or a pet held next to it must not cost a person their portrait.
        val kind = kindOf(seen)
        return kind != null && kind != AnimalKind.Other && seen.none { it.text.lowercase(Locale.US) in human }
    }

    /** Animals in an upright picture, largest first. [people] = people's faces as picture fractions, never taken for an animal's. */
    fun find(picture: Bitmap, people: List<RectF>): List<AnimalShape> {
        // The detector works on a small copy anyway; making it here keeps large photos quick.
        val (sw, sh) = targetDimensions(picture.width, picture.height, 1280)
        val small = Bitmap.createScaledBitmap(picture, sw, sh, true)
        try {
            val image = InputImage.fromBitmap(small, 0)
            val boxes = Tasks.await(objects.process(image), WAIT_SECONDS, TimeUnit.SECONDS).map { it.boundingBox }
            var found = boxes.mapNotNull { b ->
                val area = padded(b, .05f, small)
                if (area.width() < 48 || area.height() < 48) null else kindOf(small, area)?.let { it to area }
            }
            // A close-up fills the frame and is often no separate "object".
            if (found.isEmpty()) kindOf(Tasks.await(labeler.process(image), WAIT_SECONDS, TimeUnit.SECONDS))?.let { found = listOf(it to Rect(0, 0, sw, sh)) }
            val kept = mutableListOf<Pair<AnimalKind, Rect>>()
            for (f in found.sortedByDescending { it.second.width() * it.second.height() }) if (kept.none { overlap(it.second, f.second) > .5f }) kept.add(f)
            return kept.map { (kind, area) -> shape(small, kind, area, people) }
        } finally { if (small !== picture) small.recycle() }
    }

    private fun shape(small: Bitmap, kind: AnimalKind, area: Rect, people: List<RectF>): AnimalShape {
        val sw = small.width.toFloat(); val sh = small.height.toFloat()
        val body = floatArrayOf(area.left / sw, area.top / sh, area.right / sw, area.bottom / sh)
        val k = AnimalFace.SIDE.toFloat() / max(area.width(), area.height())
        val w = max(1, (area.width() * k).toInt()); val h = max(1, (area.height() * k).toInt())
        val crop = Bitmap.createBitmap(small, area.left, area.top, area.width(), area.height())
        val tiny = Bitmap.createScaledBitmap(crop, w, h, true)
        val px = IntArray(w * h); tiny.getPixels(px, 0, w, 0, 0, w, h)
        if (tiny !== crop) tiny.recycle(); if (crop !== small) crop.recycle()
        val gray = FloatArray(px.size) { val c = px[it]; ((c shr 16 and 255) * 299 + (c shr 8 and 255) * 587 + (c and 255) * 114) / 1000f }
        val face = AnimalFace.find(gray, w, h, people.map { floatArrayOf((it.left * sw - area.left) * k, (it.top * sh - area.top) * k, (it.right * sw - area.left) * k, (it.bottom * sh - area.top) * k) })
            ?: return AnimalShape(kind, body, null, emptyList())
        fun x(v: Float) = (area.left + v / k) / sw
        fun y(v: Float) = (area.top + v / k) / sh
        val box = face.box()
        // The eyes are only known roughly, so their area is wide and soft.
        val r = hypot(face.rightX - face.leftX, face.rightY - face.leftY) / k / sw * .3f
        return AnimalShape(kind, body, floatArrayOf(x(box[0]), y(box[1]), x(box[2]), y(box[3])),
            listOf(floatArrayOf(x(face.leftX), y(face.leftY), r), floatArrayOf(x(face.rightX), y(face.rightY), r)))
    }

    private fun kindOf(picture: Bitmap, area: Rect): AnimalKind? {
        if (area.width() < 32 || area.height() < 32) return null
        return kindOf(labels(picture, area))
    }
    private fun labels(picture: Bitmap, area: Rect): List<ImageLabel> {
        val crop = Bitmap.createBitmap(picture, area.left, area.top, area.width(), area.height())
        try { return Tasks.await(labeler.process(InputImage.fromBitmap(crop, 0)), WAIT_SECONDS, TimeUnit.SECONDS) }
        finally { if (crop !== picture) crop.recycle() }
    }
    private fun padded(r: Rect, by: Float, b: Bitmap): Rect {
        val dx = (r.width() * by).toInt(); val dy = (r.height() * by).toInt()
        val left = (r.left - dx).coerceIn(0, b.width - 1); val top = (r.top - dy).coerceIn(0, b.height - 1)
        return Rect(left, top, (r.right + dx).coerceIn(left + 1, b.width), (r.bottom + dy).coerceIn(top + 1, b.height))
    }
    /** Shared part of the smaller of two areas. */
    private fun overlap(a: Rect, b: Rect): Float {
        val w = min(a.right, b.right) - max(a.left, b.left); val h = min(a.bottom, b.bottom) - max(a.top, b.top)
        return if (w <= 0 || h <= 0) 0f else w.toFloat() * h / max(1f, min(a.width().toFloat() * a.height(), b.width().toFloat() * b.height()))
    }
}
