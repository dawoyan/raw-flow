package com.davoyans.rawflow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PhotoIntegrationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun migratedCatalogPreservesPhotos() = runBlocking {
        val name = "migration-v1-test.db"
        context.deleteDatabase(name)
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use {
            it.execSQL("CREATE TABLE Photo (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sha256 TEXT NOT NULL, path TEXT NOT NULL, importedAt INTEGER NOT NULL, state TEXT NOT NULL, outputUri TEXT, error TEXT)")
            it.execSQL("CREATE UNIQUE INDEX index_Photo_sha256 ON Photo (sha256)")
            it.execSQL("INSERT INTO Photo (id,sha256,path,importedAt,state,outputUri,error) VALUES (1,'hash','private.jpg',100,'Ready','content://test/1',NULL)")
            it.version = 1
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
        try {
            val photo = requireNotNull(db.photos().byId(1))
            assertEquals("hash", photo.sha256)
            assertEquals("Ready", photo.state)
            assertEquals("content://test/1", photo.outputUri)
            assertEquals("Natural", photo.style)
            assertEquals(4096, photo.maxEdge)
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun cancelledJobCannotPublishAndCanBeRetried() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.photos()
            val id = dao.insert(Photo(sha256 = "hash", path = "private.jpg", importedAt = 1))
            assertEquals(1, dao.markActive(id, 0, 20))
            assertEquals(1, dao.cancel(id))
            assertEquals(0, dao.complete(id, 0, "content://test/1", "analysis"))
            assertEquals(1, dao.requeue(id, "Vivid", 2048))
            val retry = requireNotNull(dao.byId(id))
            assertEquals(1, retry.revision)
            assertEquals("Waiting", retry.state)
            assertEquals(0, dao.markActive(id, 0, 99))
        } finally { db.close() }
    }

    @Test fun cancelAllKeepsFinishedPhotosAndBlocksActiveWorkers() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.photos()
            val active = dao.insert(Photo(sha256 = "active", path = "a", importedAt = 1))
            val waiting = dao.insert(Photo(sha256 = "waiting", path = "b", importedAt = 2))
            val ready = dao.insert(Photo(sha256 = "ready", path = "c", importedAt = 3, state = "Ready"))
            assertEquals(1, dao.markActive(active, 0, 50))
            assertEquals(2, dao.cancelAll())
            assertEquals("Cancelled", dao.byId(waiting)?.state)
            assertEquals("Ready", dao.byId(ready)?.state)
            assertEquals(0, dao.complete(active, 0, "content://test/1", "analysis"))
        } finally { db.close() }
    }

    @Test fun learningVotesCanBeChangedWithoutDoubleCounting() {
        val learning = LocalLearning(InstrumentationRegistry.getInstrumentation().context)
        learning.reset()
        try {
            val photo = Photo(id = 1, sha256 = "feedback-test", path = "unused", importedAt = 1, state = "Ready",
                analysis = "40,10,200,0,0,100,100,1,100")
            assertEquals(100, learning.strength("Natural", 40.0, 100))
            learning.vote(photo, false)
            val reduced = learning.strength("Natural", 40.0, 100)
            assertTrue(reduced < 100)
            learning.vote(photo, false)
            assertEquals(reduced, learning.strength("Natural", 40.0, 100))
            assertEquals(100, learning.strength("Vivid", 40.0, 100))
            assertEquals(100, learning.strength("Natural", 180.0, 100))
            learning.vote(photo, true)
            assertEquals("after", learning.choice(photo))
            assertEquals(100, learning.strength("Natural", 40.0, 100))
            learning.reset()
            assertNull(learning.choice(photo))
        } finally { learning.reset() }
    }

    @Test fun selectedModelAliasUsesDescriptorAndCleansUp() {
        val source = File.createTempFile("model-fixture", ".bin", context.cacheDir)
        try {
            source.writeText("model bytes")
            android.os.ParcelFileDescriptor.open(source, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                val alias = ModelFileAlias.create(context.cacheDir, descriptor.fd)
                val link = alias.file
                assertTrue(link.name.endsWith(".litertlm"))
                assertEquals("model bytes", link.readText())
                alias.close()
                assertFalse(link.exists())
                assertEquals("model bytes", source.readText())
            }
        } finally { source.delete() }
    }

    @Test fun missingProcessedPhotoIsNotShownAsOriginal() = runBlocking {
        val source = File.createTempFile("before", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            val photo = Photo(sha256 = "missing-output", path = source.path, importedAt = 1, state = "Ready")
            val cache = ThumbnailCache(context)
            assertNotNull(cache.load(photo, 128, original = true))
            assertNull(cache.load(photo, 128, original = false))
        } finally { source.delete() }
    }

    @Test fun exportRotatesPixelsAndDoesNotCopyGps() = runBlocking {
        val src = File.createTempFile("oriented", ".jpg", context.cacheDir)
        val out = File.createTempFile("processed", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.rgb(70, 100, 150))
            src.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            ExifInterface(src.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setLatLong(40.1, 44.5)
                setAttribute(ExifInterface.TAG_MAKE, "Test Camera")
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:12:23 09:45:38")
                saveAttributes()
            }
            val original = src.readBytes()
            val photo = Photo(sha256 = "a".repeat(64), path = src.path, importedAt = 1)
            val progress = mutableListOf<Int>()
            ImageProcessor().process(photo, out) { progress += it }
            val output = BitmapFactory.decodeFile(out.path)
            assertEquals(240, output.width)
            assertEquals(320, output.height)
            output.recycle()
            val outputExif = ExifInterface(out.path)
            assertNull(outputExif.latLong)
            assertEquals("Test Camera", outputExif.getAttribute(ExifInterface.TAG_MAKE))
            assertEquals("2026:12:23 09:45:38", outputExif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertEquals(ExifInterface.ORIENTATION_NORMAL, outputExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
            ImageProcessor().process(photo, out, keepGps = true) { }
            val keptGps = requireNotNull(ExifInterface(out.path).latLong)
            assertEquals(40.1, keptGps[0], 0.0001)
            assertEquals(44.5, keptGps[1], 0.0001)
            assertArrayEquals(original, src.readBytes())
            assertTrue(progress.zipWithNext().all { (a,b) -> a <= b })
            val thumb = requireNotNull(ThumbnailCache(context).load(photo, 128))
            assertEquals(128, maxOf(thumb.width, thumb.height))
        } finally { src.delete(); out.delete() }
    }
}
