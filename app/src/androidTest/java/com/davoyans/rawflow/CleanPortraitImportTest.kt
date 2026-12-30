package com.davoyans.rawflow

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class CleanPortraitImportTest {
    @Test fun importedPortraitRemainsLosslessAndIsNotQueuedForEnhancement() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as RawFlowApp
        val resolver = app.contentResolver
        val source = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "portrait-test-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        }))
        var photo: Photo? = null
        try {
            val image = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.rgb(37, 112, 213))
            resolver.openOutputStream(source)!!.use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            image.recycle()
            val original = resolver.openInputStream(source)!!.use { it.readBytes() }
            val hash = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
            app.importer.submit(listOf(source), cleanPortrait = true)
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline) {
                photo = app.db.photos().byHash(hash)
                if (photo != null) break
                kotlinx.coroutines.delay(100)
            }
            val imported = requireNotNull(photo)
            assertEquals("Ready", imported.state)
            assertTrue(imported.name.startsWith("Clean Portrait"))
            assertArrayEquals(original, resolver.openInputStream(android.net.Uri.parse(imported.outputUri))!!.use { it.readBytes() })
        } finally {
            resolver.delete(source, null, null)
            photo?.let { app.db.photos().beginRemove(it.id); java.io.File(it.path).delete(); app.db.photos().finishRemove(it.id) }
        }
    }
}
