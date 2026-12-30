package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import java.io.File
import kotlin.math.*

/** Cache normalized corrections, so slider changes and preview/export share the same source analysis. */
internal object BlemishProcessing {
    private var lastKey = ""
    private var lastResult: List<BlemishDetector.Patch> = emptyList()

    @Synchronized
    fun analyze(photo: Photo, marks: String, edits: Edits): List<BlemishDetector.Patch> {
        val file = File(photo.path)
        val regions = withFaceExclusions(withFaceMarks("", faceMarks(marks)), faceExclusions(marks))
        val key = listOf(file.path, file.lastModified(), file.length(), regions, edits.suppressed, edits.areas.filter { it.kind == LocalAreaKind.Face || it.kind == LocalAreaKind.Eyes }).joinToString("|")
        if (key == lastKey) return lastResult
        val preview = boundedBitmap(ImageDecoder.createSource(file), 2048)
        val shapes = try {
            analyzePhoto(preview, faceMarks(marks), faceExclusions(marks), edits.suppressed,
                manualEyeRegions(edits), manualFaceRegions(edits)).faceShapes
        } finally { preview.recycle() }
        val result = mutableListOf<BlemishDetector.Patch>()
        for (face in shapes) {
            if (face.eyes.size != 2 || face.oval.size < 6) continue
            val xs = face.oval.filterIndexed { i, _ -> i % 2 == 0 }; val ys = face.oval.filterIndexed { i, _ -> i % 2 == 1 }
            val fx0 = xs.min(); val fx1 = xs.max(); val fy0 = ys.min(); val fy1 = ys.max()
            var bounds = FloatArray(4)
            val original = try { ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                val width = info.size.width; val height = info.size.height
                val ovalHeight = (fy1 - fy0) * height
                val side = max(ovalHeight * 400f / 300f, (fx1 - fx0) * width * 1.2f)
                val cx = (fx0 + fx1) * width / 2; val cy = (fy0 + fy1) * height / 2
                val left = floor(cx - side / 2).toInt().coerceIn(0, width - 1); val top = floor(cy - side / 2).toInt().coerceIn(0, height - 1)
                val right = ceil(cx + side / 2).toInt().coerceIn(left + 1, width); val bottom = ceil(cy + side / 2).toInt().coerceIn(top + 1, height)
                require(right - left >= 160 && bottom - top >= 160) { "Face crop is too small" }
                bounds = floatArrayOf(left.toFloat() / width, top.toFloat() / height, right.toFloat() / width, bottom.toFloat() / height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setCrop(Rect(left, top, right, bottom))
            } } catch (_: IllegalArgumentException) { continue }
            try {
                val height = (400f * original.height / original.width).roundToInt().coerceAtLeast(1)
                if (height > 1200) continue
                val crop = Bitmap.createScaledBitmap(original, 400, height, true)
                try {
                    val pixels = IntArray(crop.width * crop.height)
                    crop.getPixels(pixels, 0, crop.width, 0, 0, crop.width, crop.height)
                    val eyes = face.eyes.map { eye ->
                        val ex = eye.filterIndexed { i, _ -> i % 2 == 0 }; val ey = eye.filterIndexed { i, _ -> i % 2 == 1 }
                        BlemishDetector.Eye(((ex.min() + ex.max()) / 2 - bounds[0]).toDouble() / (bounds[2] - bounds[0]) * crop.width,
                            ((ey.min() + ey.max()) / 2 - bounds[1]).toDouble() / (bounds[3] - bounds[1]) * crop.height,
                            (ex.max() - ex.min()).toDouble() / (bounds[2] - bounds[0]) * crop.width)
                    }.sortedBy { it.x }
                    BlemishDetector.find(pixels, crop.width, crop.height, eyes[0], eyes[1]).mapNotNullTo(result) { BlemishDetector.patch(pixels, crop.width, crop.height, it, bounds) }
                } finally { if (crop !== original) crop.recycle() }
            } finally { original.recycle() }
        }
        lastKey = key; lastResult = result
        return result
    }
}
