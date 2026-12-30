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

    @Test fun geometryExportMatchesPreviewAndKeepsOriginal() = runBlocking {
        val source = File.createTempFile("geometry-source", ".jpg", context.cacheDir)
        val output = File.createTempFile("geometry-output", ".jpg", context.cacheDir)
        try {
            val pixels = IntArray(320 * 240) { i -> Color.rgb((i % 320) * 200 / 320 + 20, (i / 320) * 200 / 240 + 20, 100) }
            val input = Bitmap.createBitmap(pixels, 320, 240, Bitmap.Config.ARGB_8888)
            source.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.JPEG, 95, it)) }; input.recycle()
            val originalBytes = source.readBytes()
            val decoded = boundedBitmap(android.graphics.ImageDecoder.createSource(source), 1280)
            val edits = Edits(crop = 20, straighten = 40)
            val preview = applyGeometry(decoded, edits)
            val photo = Photo(sha256 = "geometry", path = source.path, importedAt = 1, edits = edits.encode(), style = "Natural")
            val result = ImageProcessor().process(photo, output) { }
            val exported = requireNotNull(BitmapFactory.decodeFile(output.path))
            try {
                assertEquals(preview.width, exported.width); assertEquals(preview.height, exported.height)
                assertEquals(preview.width, result.analysis.split(",")[5].toInt())
                val a = IntArray(preview.width * preview.height); val b = IntArray(a.size)
                preview.getPixels(a, 0, preview.width, 0, 0, preview.width, preview.height)
                exported.getPixels(b, 0, exported.width, 0, 0, exported.width, exported.height)
                val error = a.indices.sumOf { i -> listOf(0,8,16).sumOf { shift -> kotlin.math.abs((a[i] shr shift and 255) - (b[i] shr shift and 255)).toLong() } }.toDouble() / (a.size * 3)
                assertTrue("Preview/export average RGB difference: $error", error < 8)
                assertArrayEquals(originalBytes, source.readBytes())
            } finally { if (preview !== decoded) preview.recycle(); decoded.recycle(); exported.recycle() }
        } finally { source.delete(); output.delete() }
    }

    @Test fun migratedCatalogPreservesPhotos() = runBlocking {
        val name = "migration-v1-test.db"
        context.deleteDatabase(name)
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use {
            it.execSQL("CREATE TABLE Photo (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sha256 TEXT NOT NULL, path TEXT NOT NULL, importedAt INTEGER NOT NULL, state TEXT NOT NULL, outputUri TEXT, error TEXT)")
            it.execSQL("CREATE UNIQUE INDEX index_Photo_sha256 ON Photo (sha256)")
            it.execSQL("INSERT INTO Photo (id,sha256,path,importedAt,state,outputUri,error) VALUES (1,'hash','private.jpg',100,'Ready','content://test/1',NULL)")
            it.version = 1
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7).build()
        try {
            val photo = requireNotNull(db.photos().byId(1))
            assertEquals("hash", photo.sha256)
            assertEquals("Ready", photo.state)
            assertEquals("content://test/1", photo.outputUri)
            assertEquals("Natural", photo.style)
            assertEquals(4096, photo.maxEdge)
            assertEquals("", photo.edits)
            assertEquals("", photo.applied)
            assertEquals("", photo.tags); assertEquals(0, photo.tagsVersion)
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun migrationSixPreservesCatalogAndManualTagsWin() = runBlocking {
        val name = "migration-v6-test.db"
        context.deleteDatabase(name)
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE Photo (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sha256 TEXT NOT NULL, path TEXT NOT NULL, importedAt INTEGER NOT NULL, state TEXT NOT NULL, outputUri TEXT, error TEXT, name TEXT NOT NULL DEFAULT '', mime TEXT NOT NULL DEFAULT 'image/jpeg', width INTEGER NOT NULL DEFAULT 0, height INTEGER NOT NULL DEFAULT 0, capturedAt INTEGER NOT NULL DEFAULT 0, style TEXT NOT NULL DEFAULT 'Natural', maxEdge INTEGER NOT NULL DEFAULT 4096, progress INTEGER NOT NULL DEFAULT 0, analysis TEXT NOT NULL DEFAULT '', revision INTEGER NOT NULL DEFAULT 0, strength INTEGER NOT NULL DEFAULT 100, edits TEXT NOT NULL DEFAULT '', applied TEXT NOT NULL DEFAULT '', replaces TEXT NOT NULL DEFAULT '')")
            db.execSQL("CREATE UNIQUE INDEX index_Photo_sha256 ON Photo (sha256)")
            db.execSQL("CREATE TABLE StackJob (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, referenceId INTEGER NOT NULL, otherIds TEXT NOT NULL, createdAt INTEGER NOT NULL, strength INTEGER NOT NULL, protectLeft REAL, protectTop REAL, protectRight REAL, protectBottom REAL, state TEXT NOT NULL, progress INTEGER NOT NULL, outputUri TEXT, error TEXT)")
            db.execSQL("INSERT INTO Photo (id,sha256,path,importedAt,state) VALUES (1,'one','one.jpg',100,'Ready'),(2,'two','two.jpg',101,'Waiting')")
            db.version = 6
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).addMigrations(MIGRATION_6_7).build()
        try {
            val dao = db.photos()
            assertEquals("one", requireNotNull(dao.byId(1)).sha256)
            assertEquals("two", requireNotNull(dao.byId(2)).sha256)
            assertEquals(2, dao.untagged().size)
            assertEquals(1, dao.setManualTags(1, "family"))
            assertEquals(0, dao.setAutomaticTags(1, "person"))
            assertEquals("family", requireNotNull(dao.byId(1)).tags)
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

    @Test fun stackWorkerPublishesResultWithoutChangingSources() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val first = File.createTempFile("worker-base", ".jpg", context.cacheDir)
        val second = File.createTempFile("worker-other", ".jpg", context.cacheDir)
        var resultUri: android.net.Uri? = null
        try {
            val bitmap = Bitmap.createBitmap(192, 128, Bitmap.Config.ARGB_8888)
            val random = java.util.Random(830)
            val pixels = IntArray(192 * 128) { val n = 40 + random.nextInt(140); Color.rgb(n, n, n) }
            bitmap.setPixels(pixels, 0, 192, 0, 0, 192, 128)
            first.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            second.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            val firstBytes = first.readBytes(); val secondBytes = second.readBytes()
            val baseId = db.photos().insert(Photo(sha256 = "worker-base", path = first.path, importedAt = 1, mime = "image/jpeg"))
            val otherId = db.photos().insert(Photo(sha256 = "worker-other", path = second.path, importedAt = 2, mime = "image/jpeg"))
            val jobId = db.stacks().insert(StackJob(referenceId = baseId, otherIds = otherId.toString(), createdAt = System.currentTimeMillis(), strength = 75))
            val worker = androidx.work.testing.TestListenableWorkerBuilder<StackWorker>(context)
                .setForegroundUpdater { _, _, _ -> com.google.common.util.concurrent.Futures.immediateVoidFuture() }
                .build().apply { databaseOverride = db; pausedOverride = { false } }
            assertEquals(androidx.work.ListenableWorker.Result.success(), worker.doWork())
            val job = requireNotNull(db.stacks().byId(jobId))
            assertEquals("Ready", job.state)
            resultUri = android.net.Uri.parse(requireNotNull(job.outputUri))
            context.contentResolver.query(resultUri!!, arrayOf(android.provider.MediaStore.Images.Media.IS_PENDING), null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst()); assertEquals(0, cursor.getInt(0))
            }
            val result = context.contentResolver.openInputStream(resultUri!!).use { BitmapFactory.decodeStream(it) }
            assertNotNull(result)
            assertEquals(192, result!!.width); assertEquals(128, result.height); result.recycle()
            assertArrayEquals(firstBytes, first.readBytes()); assertArrayEquals(secondBytes, second.readBytes())
        } finally {
            resultUri?.let { context.contentResolver.delete(it, null, null) }
            db.close(); first.delete(); second.delete()
        }
    }

    @Test fun stackQueueRetainsRecipeAndRejectsCancelledPublication() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.stacks()
            val id = dao.insert(StackJob(referenceId = 11, otherIds = "12,13", createdAt = 123, strength = 70,
                protectLeft = .2f, protectTop = .1f, protectRight = .8f, protectBottom = .9f))
            assertEquals(1, dao.markActive(id, 45))
            assertEquals(1, dao.reserve(id, "content://test/pending"))
            val resumed = requireNotNull(dao.next())
            assertEquals("Processing", resumed.state)
            assertEquals("12,13", resumed.otherIds)
            assertEquals(ProtectedRegion(.2f, .1f, .8f, .9f), resumed.protectedRegion())
            assertEquals(1, dao.cancel(id))
            assertEquals(0, dao.complete(id, "content://test/pending"))
            assertEquals(0, dao.retry(id))
            assertEquals(1, dao.clearCancelledOutput(id))
            assertEquals(1, dao.retry(id))
            assertEquals("Waiting", dao.byId(id)?.state)
            assertEquals(1, dao.markActive(id, 0))
            assertEquals(1, dao.complete(id, "content://test/finished"))
            assertEquals(1, dao.undo(id))
            assertEquals("Undone", dao.byId(id)?.state)
            assertEquals("content://test/finished", dao.byId(id)?.outputUri)
            assertEquals(1, dao.redo(id))
            assertEquals("Ready", dao.byId(id)?.state)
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

    @Test fun uprightTilesMatchAllExifOrientations() {
        val source = File.createTempFile("stack-orientation", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(96 * 64) { i -> Color.rgb((i % 96) * 2, (i / 96) * 3, (i % 53) * 4) }
            bitmap.setPixels(pixels, 0, 96, 0, 0, 96, 64)
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            for (orientation in 1..8) {
                ExifInterface(source.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString()); saveAttributes() }
                val expected = boundedBitmap(android.graphics.ImageDecoder.createSource(source), 256)
                try {
                    UprightJpeg(source.path).use { actual ->
                        assertEquals(expected.width, actual.width)
                        assertEquals(expected.height, actual.height)
                        val expectedPixels = IntArray(expected.width * expected.height)
                        expected.getPixels(expectedPixels, 0, expected.width, 0, 0, expected.width, expected.height)
                        assertArrayEquals("orientation $orientation", expectedPixels, actual.tile(0, 0, actual.width, actual.height))
                        val cropWidth = 31; val cropHeight = 27; val left = 7; val top = 9
                        val expectedCrop = IntArray(cropWidth * cropHeight)
                        expected.getPixels(expectedCrop, 0, cropWidth, left, top, cropWidth, cropHeight)
                        assertArrayEquals("cropped orientation $orientation", expectedCrop, actual.tile(left, top, cropWidth, cropHeight))
                        assertArrayEquals("shifted crop orientation $orientation", expectedCrop, actual.tile(left - 2, top - 3, cropWidth, cropHeight, 2, 3))
                    }
                } finally { expected.recycle() }
            }
        } finally { source.delete() }
    }

    @Test fun jpegTilesMatchWholeDecodeAcrossBoundaries() {
        val source = File.createTempFile("stack-tile-boundary", ".jpg", context.cacheDir)
        try {
            val width = 640; val height = 480
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val random = java.util.Random(234)
            val pixels = IntArray(width * height) { Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256)) }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            for (orientation in listOf(1, 6)) {
                ExifInterface(source.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString()); saveAttributes() }
                val expected = boundedBitmap(android.graphics.ImageDecoder.createSource(source), 1024)
                try {
                    UprightJpeg(source.path).use { image ->
                        for (y in 0 until image.height step 256) for (x in 0 until image.width step 256) {
                            val w = minOf(256, image.width - x); val h = minOf(256, image.height - y)
                            val reference = IntArray(w * h)
                            expected.getPixels(reference, 0, w, x, y, w, h)
                            assertArrayEquals("tile at $x,$y, orientation $orientation", reference, image.tile(x, y, w, h))
                        }
                    }
                } finally { expected.recycle() }
            }
        } finally { source.delete() }
    }

    @Test fun refinesCoarseTranslationAtOriginalResolution() {
        val first = File.createTempFile("align-base", ".jpg", context.cacheDir)
        val second = File.createTempFile("align-shifted", ".jpg", context.cacheDir)
        try {
            val width = 512; val height = 384; val dx = 7; val dy = 3
            val random = java.util.Random(72)
            val base = IntArray(width * height) { val n = 30 + random.nextInt(190); Color.rgb(n, n, n) }
            val shifted = IntArray(base.size) { Color.BLACK }
            for (y in 0 until height - dy) for (x in 0 until width - dx) shifted[(y + dy) * width + x + dx] = base[y * width + x]
            fun save(file: File, pixels: IntArray) {
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try { bitmap.setPixels(pixels, 0, width, 0, 0, width, height); file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) } }
                finally { bitmap.recycle() }
            }
            save(first, base); save(second, shifted)
            UprightJpeg(first.path).use { before -> UprightJpeg(second.path).use { after ->
                assertEquals(dx to dy, refineStackOffset(before, after, 6, 4))
            } }
        } finally { first.delete(); second.delete() }
    }

    @Test fun stackRendererKeepsFullSizeAndSources() = runBlocking {
        val first = File.createTempFile("stack-base", ".jpg", context.cacheDir)
        val second = File.createTempFile("stack-other", ".jpg", context.cacheDir)
        val output = File.createTempFile("stack-result", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            val random = java.util.Random(42)
            val pixels = IntArray(320 * 240) {
                val n = 45 + random.nextInt(130)
                Color.rgb(n, n, n)
            }
            bitmap.setPixels(pixels, 0, 320, 0, 0, 320, 240)
            first.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            second.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            val firstBytes = first.readBytes(); val secondBytes = second.readBytes()
            val base = Photo(id = 1, sha256 = "base", path = first.path, importedAt = 1, mime = "image/jpeg")
            val other = Photo(id = 2, sha256 = "other", path = second.path, importedAt = 1, mime = "image/jpeg")
            StackRenderer().render(base, listOf(other), output, 0, keepGps = true) { }
            assertArrayEquals(firstBytes, output.readBytes())
            val checkpoints = mutableListOf<Int>()
            StackRenderer().render(base, listOf(other), output, 100, ProtectedRegion(.3f, .2f, .7f, .8f)) { checkpoints += it }
            val result = BitmapFactory.decodeFile(output.path)
            assertEquals(320, result.width); assertEquals(240, result.height); result.recycle()
            assertArrayEquals(firstBytes, first.readBytes()); assertArrayEquals(secondBytes, second.readBytes())
            assertTrue(checkpoints.zipWithNext().all { (a, b) -> a <= b })
        } finally { first.delete(); second.delete(); output.delete() }
    }

    @Test fun stackRendererRejectsDifferentSizesWithoutChangingInputs() = runBlocking {
        val first = File.createTempFile("stack-size-base", ".jpg", context.cacheDir)
        val second = File.createTempFile("stack-size-other", ".jpg", context.cacheDir)
        val output = File.createTempFile("stack-size-output", ".jpg", context.cacheDir)
        try {
            fun make(file: File, width: Int, height: Int) {
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) } } finally { bitmap.recycle() }
            }
            make(first, 160, 120); make(second, 120, 100)
            val before = first.readBytes(); val after = second.readBytes()
            val base = Photo(id = 71, sha256 = "base-size", path = first.path, importedAt = 1)
            val other = Photo(id = 72, sha256 = "other-size", path = second.path, importedAt = 1)
            val message = try { StackRenderer().render(base, listOf(other), output, 75) { }; "" }
                catch (e: IllegalArgumentException) { e.message.orEmpty() }
            assertTrue(message.contains("same dimensions"))
            assertArrayEquals(before, first.readBytes()); assertArrayEquals(after, second.readBytes())
        } finally { first.delete(); second.delete(); output.delete() }
    }

    @Test fun stackRendererRetainsLargeJpegDimensions() = runBlocking {
        val first = File.createTempFile("stack-large-base", ".jpg", context.cacheDir)
        val second = File.createTempFile("stack-large-other", ".jpg", context.cacheDir)
        val output = File.createTempFile("stack-large-result", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(4200, 1100, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint()
            val random = java.util.Random(502)
            for (y in 0 until 1100 step 24) for (x in 0 until 4200 step 24) {
                val value = 35 + random.nextInt(180)
                paint.color = Color.rgb(value, value, value)
                canvas.drawRect(x.toFloat(), y.toFloat(), (x + 24).toFloat(), (y + 24).toFloat(), paint)
            }
            first.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            second.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            val base = Photo(id = 61, sha256 = "large-base", path = first.path, importedAt = 1, mime = "image/jpeg", maxEdge = 1024)
            val other = Photo(id = 62, sha256 = "large-other", path = second.path, importedAt = 1, mime = "image/jpeg", maxEdge = 1024)
            StackRenderer().render(base, listOf(other), output, 75) { }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(output.path, bounds)
            assertEquals(4200, bounds.outWidth); assertEquals(1100, bounds.outHeight)
        } finally { first.delete(); second.delete(); output.delete() }
    }

    @Test fun syntheticExposureStackRecoversHighlightDetailAndProtectsSubject() = runBlocking {
        val first = File.createTempFile("hdr-synthetic-base", ".jpg", context.cacheDir)
        val second = File.createTempFile("hdr-synthetic-dark", ".jpg", context.cacheDir)
        val output = File.createTempFile("hdr-synthetic-result", ".jpg", context.cacheDir)
        val width = 640; val height = 480; val shiftX = 6; val shiftY = 4
        fun encode(linear: Double): Int {
            val v = linear.coerceIn(0.0, 1.0)
            return (((if (v <= .0031308) 12.92 * v else 1.055 * Math.pow(v, 1.0 / 2.4) - .055) * 255.0).toInt()).coerceIn(0, 255)
        }
        fun radiance(x: Int, y: Int): Double {
            val pattern = ((x / 7 * 73 + y / 7 * 151 + (x / 29) * (y / 23) * 11) and 255) / 255.0
            return if (y < 220) .65 + (x.toDouble() / width) * .75 + pattern * .14 else .08 + pattern * .48
        }
        fun generate(exposure: Double, dx: Int, dy: Int, movingSubject: Boolean): IntArray {
            val result = IntArray(width * height) { Color.BLACK }
            for (y in 0 until height - dy) for (x in 0 until width - dx) {
                val lum = radiance(x, y)
                val isSubject = y in 280..415 && x in (if (movingSubject) 255..320 else 205..270)
                val r = if (isSubject) encode(.55 * exposure) else encode(lum * exposure)
                val g = if (isSubject) encode(.08 * exposure) else encode(lum * exposure)
                val b = if (isSubject) encode(.05 * exposure) else encode(lum * exposure)
                result[(y + dy) * width + x + dx] = Color.rgb(r, g, b)
            }
            return result
        }
        fun save(file: File, pixels: IntArray) {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try { bitmap.setPixels(pixels, 0, width, 0, 0, width, height); file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) } }
            finally { bitmap.recycle() }
        }
        try {
            save(first, generate(1.0, 0, 0, false)); save(second, generate(.4, shiftX, shiftY, true))
            val base = Photo(id = 201, sha256 = "synthetic-base", path = first.path, importedAt = 1, mime = "image/jpeg")
            val other = Photo(id = 202, sha256 = "synthetic-other", path = second.path, importedAt = 1, mime = "image/jpeg")
            StackRenderer().render(base, listOf(other), output, 100, ProtectedRegion(.30f, .55f, .45f, .90f)) { }
            val before = BitmapFactory.decodeFile(first.path); val after = BitmapFactory.decodeFile(output.path)
            try {
                var recovered = 0; var subjectError = 0L; var subjectCount = 0
                for (y in 35 until 200 step 2) for (x in 410 until 610 step 2) {
                    val a = before.getPixel(x, y) and 255; val b = after.getPixel(x, y) and 255
                    if (a >= 250 && b < 247) recovered++
                }
                for (y in 300 until 400 step 2) for (x in 220 until 255 step 2) {
                    val a = before.getPixel(x, y); val b = after.getPixel(x, y)
                    subjectError += kotlin.math.abs((a ushr 16 and 255) - (b ushr 16 and 255))
                    subjectError += kotlin.math.abs((a ushr 8 and 255) - (b ushr 8 and 255))
                    subjectError += kotlin.math.abs((a and 255) - (b and 255)); subjectCount += 3
                }
                assertTrue("Expected some highlight recovery", recovered > 100)
                assertTrue("Protected subject should remain visually close", subjectError.toDouble() / subjectCount < 4.0)
            } finally { before.recycle(); after.recycle() }
            val artifacts = requireNotNull(context.getExternalFilesDir("stack-test-artifacts"))
            first.copyTo(File(artifacts, "synthetic-before.jpg"), overwrite = true)
            second.copyTo(File(artifacts, "synthetic-darker.jpg"), overwrite = true)
            output.copyTo(File(artifacts, "synthetic-after.jpg"), overwrite = true)
            Unit
        } finally { first.delete(); second.delete(); output.delete() }
    }

    @Test fun zeroEditJpegRetainsFullResolutionPixelsAndOriginal() = runBlocking {
        val source = File.createTempFile("zero-edit", ".jpg", context.cacheDir)
        val output = File.createTempFile("zero-edit-output", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(4300, 1300, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint()
            for (y in 0 until bitmap.height step 10) {
                paint.color = Color.rgb((y / 5) % 256, (y / 7) % 256, (y / 3) % 256)
                canvas.drawRect(0f, y.toFloat(), bitmap.width.toFloat(), (y + 10).toFloat(), paint)
            }
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
            bitmap.recycle()
            ExifInterface(source.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setLatLong(40.1, 44.5)
                saveAttributes()
            }
            val originalBytes = source.readBytes()
            val photo = Photo(sha256 = "zero", path = source.path, importedAt = 1, mime = "image/jpeg",
                width = 4300, height = 1300, style = "Original", maxEdge = 1024)
            val result = ImageProcessor().process(photo, output, keepGps = false) { }
            assertEquals("1300,4300,0,0", result.analysis.split(",").takeLast(4).joinToString(","))
            val sourceRegion = android.graphics.BitmapRegionDecoder.newInstance(source.path, false)!!
            val outputRegion = android.graphics.BitmapRegionDecoder.newInstance(output.path, false)!!
            try {
                assertEquals(4300, outputRegion.width)
                assertEquals(1300, outputRegion.height)
                for (y in 0 until 1300 step 100) {
                    val rect = android.graphics.Rect(0, y, 4300, minOf(1300, y + 100))
                    val before = sourceRegion.decodeRegion(rect, null)!!
                    val after = outputRegion.decodeRegion(rect, null)!!
                    try {
                        val beforePixels = IntArray(before.width * before.height)
                        val afterPixels = IntArray(after.width * after.height)
                        before.getPixels(beforePixels, 0, before.width, 0, 0, before.width, before.height)
                        after.getPixels(afterPixels, 0, after.width, 0, 0, after.width, after.height)
                        assertArrayEquals(beforePixels, afterPixels)
                    } finally { before.recycle(); after.recycle() }
                }
            } finally { sourceRegion.recycle(); outputRegion.recycle() }
            val outExif = ExifInterface(output.path)
            assertNull(outExif.latLong)
            assertEquals(ExifInterface.ORIENTATION_ROTATE_90, outExif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
            assertArrayEquals(originalBytes, source.readBytes())
            ImageProcessor().process(photo.copy(style = "Natural", strength = 0), output, keepGps = true) { }
            assertArrayEquals(originalBytes, output.readBytes())
        } finally { source.delete(); output.delete() }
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
