package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PointF
import android.media.FaceDetector
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Optional real-photo diagnostic: the user's images are supplied locally, not bundled. */
@RunWith(AndroidJUnit4::class)
class OfflineFaceReferenceTest {
    @Test fun detectBothReferenceImages() {
        val folder = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null))
        val files = listOf(File(folder, "face-target.jpg"), File(folder, "face-reference.jpg"))
        assumeTrue("Local reference fixtures are not installed", files.all { it.exists() })
        files.forEach { file ->
            val original = requireNotNull(BitmapFactory.decodeFile(file.absolutePath))
            val width = original.width - original.width % 2
            val scaled = if (width == original.width) original else Bitmap.createBitmap(original, 0, 0, width, original.height)
            val bitmap = scaled.copy(Bitmap.Config.RGB_565, false)
            try {
                val faces = arrayOfNulls<FaceDetector.Face>(8)
                val count = FaceDetector(bitmap.width, bitmap.height, faces.size).findFaces(bitmap, faces)
                Log.i("RawFlowFaceFixture", "${file.name}: ${bitmap.width}x${bitmap.height}; faces=$count")
                faces.filterNotNull().forEach { face ->
                    val p = PointF(); face.getMidPoint(p)
                    Log.i("RawFlowFaceFixture", "${file.name}: midpoint=${p.x},${p.y} eye_distance=${face.eyesDistance()} confidence=${face.confidence()}")
                }
                assertTrue("No face found in ${file.name}", count > 0)
            } finally { bitmap.recycle(); if (scaled !== original) scaled.recycle(); original.recycle() }
        }
    }
    @Test fun generateReferenceDetailCandidate() {
        val folder = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null))
        val targetFile = File(folder, "face-target.jpg"); val referenceFile = File(folder, "face-reference.jpg")
        assumeTrue(targetFile.exists() && referenceFile.exists())
        val target = requireNotNull(BitmapFactory.decodeFile(targetFile.absolutePath))
        val reference = requireNotNull(BitmapFactory.decodeFile(referenceFile.absolutePath))
        try {
            val t = requireNotNull(offlineFace(target)); val r = requireNotNull(offlineFace(reference))
            val output = referenceFaceDetail(target, reference, t, r)
            try { File(folder, "face-reference-candidate.png").outputStream().use { assertTrue(output.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { output.recycle() }
        } finally { target.recycle(); reference.recycle() }
    }
}
