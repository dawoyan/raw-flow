package com.davoyans.rawflow

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.TestListenableWorkerBuilder
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Saving into the phone's real gallery, and finding a real face in bad light. */
@RunWith(AndroidJUnit4::class)
class SaveAndFaceTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>() as RawFlowApp
    private val taken = 1_700_000_000_000L // 2023-11-14

    private fun original(name: String, red: Int = 60): Pair<Uri, ByteArray> {
        val file = File.createTempFile("original", ".jpg", app.cacheDir)
        val bitmap = Bitmap.createBitmap(IntArray(800 * 600) { Color.rgb(red + it % 90, 80, 70) }, 800, 600, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }; bitmap.recycle()
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(taken)))
            setAttribute(ExifInterface.TAG_MAKE, "Test Camera"); setAttribute(ExifInterface.TAG_LENS_MODEL, "Test Lens 35mm"); setLatLong(40.1, 44.5); saveAttributes()
        }
        val bytes = file.readBytes(); file.delete()
        val uri = requireNotNull(app.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg"); put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/RawFlowTest/"); put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        app.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        assertTrue(File(text(uri, MediaStore.Images.Media.DATA)).setLastModified(taken))
        rescan(uri)
        return uri to bytes
    }
    private fun rescan(uri: Uri) {
        val done = java.util.concurrent.CountDownLatch(1)
        android.media.MediaScannerConnection.scanFile(app, arrayOf(text(uri, MediaStore.Images.Media.DATA)), null) { _, _ -> done.countDown() }
        done.await(20, java.util.concurrent.TimeUnit.SECONDS)
    }
    private fun text(uri: Uri, column: String) = app.contentResolver.query(uri, arrayOf(column), null, null, null)!!.use { it.moveToFirst(); it.getString(0).orEmpty() }

    private fun edit(uri: Uri, bytes: ByteArray, replaces: String): Photo = runBlocking {
        val copy = File(app.filesDir, "test-${System.nanoTime()}.jpg").apply { writeBytes(bytes) }
        // The system photo picker reports a number instead of the real name.
        val id = app.db.photos().insert(Photo(sha256 = "test-${System.nanoTime()}", path = copy.path, importedAt = System.currentTimeMillis(), name = "1000228412.jpg",
            width = 800, height = 600, capturedAt = taken, style = "Auto", edits = "Exposure=30", replaces = replaces))
        TestListenableWorkerBuilder<QueueWorker>(app).setForegroundUpdater { _, _, _ -> com.google.common.util.concurrent.Futures.immediateVoidFuture() }.build().doWork()
        val done = requireNotNull(app.db.photos().byId(id))
        assertEquals(done.error, "Ready", done.state)
        rescan(Uri.parse(done.outputUri))
        done
    }
    private fun checkKept(uri: Uri) {
        assertEquals("date taken", taken / 1000, text(uri, MediaStore.Images.Media.DATE_TAKEN).toLong() / 1000)
        assertEquals("file time", taken / 1000, text(uri, MediaStore.Images.Media.DATE_MODIFIED).toLong())
        val exif = app.contentResolver.openInputStream(uri)!!.use { ExifInterface(it) }
        assertEquals("Test Camera", exif.getAttribute(ExifInterface.TAG_MAKE)); assertEquals("Test Lens 35mm", exif.getAttribute(ExifInterface.TAG_LENS_MODEL))
        assertEquals(40.1, requireNotNull(exif.latLong)[0], 0.001)
        assertTrue("upright", exif.rotationDegrees == 0 && !exif.isFlipped)
    }

    @Test fun copyKeepsNameFolderTimeAndMetadata() {
        val name = "IMG_${System.nanoTime()}"; val (uri, bytes) = original("$name.jpg")
        val done = edit(uri, bytes, ""); val output = Uri.parse(done.outputUri)
        try {
            assertNotEquals(uri, output)
            assertEquals("${name}_RF.jpg", text(output, MediaStore.Images.Media.DISPLAY_NAME)); assertEquals("DCIM/RawFlowTest/", text(output, MediaStore.Images.Media.RELATIVE_PATH))
            checkKept(output)
            assertArrayEquals("original changed", bytes, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        } finally { app.contentResolver.delete(output, null, null); app.contentResolver.delete(uri, null, null); File(done.path).delete() }
    }

    @Test fun replacingKeepsTheSameGalleryEntryTimeAndMetadata() {
        val name = "IMG_${System.nanoTime()}.jpg"; val (uri, bytes) = original(name)
        val done = edit(uri, bytes, uri.toString())
        try {
            assertEquals(uri.toString(), done.outputUri); assertEquals(name, text(uri, MediaStore.Images.Media.DISPLAY_NAME))
            assertFalse(bytes.contentEquals(app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }))
            checkKept(uri)
        } finally { app.contentResolver.delete(uri, null, null); File(done.path).delete() }
    }

    @Test fun deletingEverywhereFindsOriginalAndCopiesButNothingElse() = runBlocking {
        val name = "IMG_${System.nanoTime()}"; val (uri, bytes) = original("$name.jpg")
        val first = edit(uri, bytes, "")
        // A second edit of the same photo leaves the first copy in the gallery.
        app.db.photos().requeue(first.id, "Auto", 4096, 100, "Exposure=10")
        TestListenableWorkerBuilder<QueueWorker>(app).setForegroundUpdater { _, _, _ -> com.google.common.util.concurrent.Futures.immediateVoidFuture() }.build().doWork()
        val second = requireNotNull(app.db.photos().byId(first.id)); assertEquals("Ready", second.state); rescan(Uri.parse(second.outputUri))
        val other = original("IMG_${System.nanoTime()}.jpg", 120).first
        fun number(value: Uri) = android.content.ContentUris.parseId(value)
        val copies = setOf(number(Uri.parse(first.outputUri)), number(Uri.parse(second.outputUri)))
        try {
            assertEquals(2, copies.size)
            val found = app.originals.everywhere(second, emptySet()).map(::number).toSet()
            assertEquals(copies + number(uri), found)
            assertEquals("result of another photo", found - number(Uri.parse(first.outputUri)), app.originals.everywhere(second, setOf(number(Uri.parse(first.outputUri)))).map(::number).toSet())
            app.importer.remove(listOf(second.id), found).join()
            assertNull(app.db.photos().byId(second.id)); assertFalse(File(second.path).exists())
            assertEquals("library removal alone keeps the gallery", name + ".jpg", text(uri, MediaStore.Images.Media.DISPLAY_NAME))
        } finally { (copies.map { android.content.ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), it) } + uri + other).forEach { app.contentResolver.delete(it, null, null) } }
        Unit
    }

    @Test fun removingAPhotoThatStillWaitsWorks() = runBlocking {
        val copy = File(app.filesDir, "test-${System.nanoTime()}.jpg").apply { writeBytes(byteArrayOf(1)) }
        val id = app.db.photos().insert(Photo(sha256 = "wait-${System.nanoTime()}", path = copy.path, importedAt = 1))
        app.importer.remove(listOf(id)).join()
        assertNull(app.db.photos().byId(id)); assertFalse(copy.exists())
    }

    /** Uses a NASA portrait that the build downloads; skipped when it is not there. */
    @Test fun findsAFaceAgainstTheLight() {
        val portrait = runCatching { InstrumentationRegistry.getInstrumentation().context.assets.open("portrait.png").use(BitmapFactory::decodeStream) }.getOrNull()
        assumeNotNull(portrait)
        // The person small, dark and hazy, on a tall picture with a bright window behind.
        val w = 900; val h = 1600
        for ((dark, size) in listOf(1f to 512, .45f to 512, .3f to 512, .3f to 360)) {
            val small = Bitmap.createScaledBitmap(portrait!!, size, size, true)
            val px = IntArray(w * h) { if (it / w < 1000) Color.rgb(238, 238, 240) else Color.rgb(70, 60, 58) }
            for (y in 0 until size) for (x in 0 until size) {
                val c = small.getPixel(x, y); fun v(s: Int) = ((c ushr s and 255) * dark + (if (dark < 1f) 28 else 0)).toInt().coerceIn(0, 255)
                px[(y + 400) * w + x + (w - size) / 2] = Color.rgb(v(16), v(8), v(0))
            }
            val photo = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            val scene = analyzePhoto(photo).scene
            assertEquals("faces at brightness $dark size $size", 1, scene.faces)
            assertTrue(autoEdits(Style.Auto, scene)[Tool.SkinSmooth] > 0)
        }
    }
}
