package com.davoyans.rawflow

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Optional private fixtures, never bundled with the shipped application. */
@RunWith(AndroidJUnit4::class)
class BlemishPrivateDeviceTest {
    @Test fun runsOriginalCropAndFaceDetectionOnProvidedPhotos() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.context.assets
        assumeTrue(assets.list("")?.contains("test7852.jpg") == true)
        val app = instrumentation.targetContext
        for (n in 7849..7856) {
            val file = File(app.cacheDir, "private-blemish-$n.jpg")
            try {
                assets.open("test$n.jpg").use { input -> file.outputStream().use { input.copyTo(it) } }
                val photo = Photo(sha256 = "test-$n", path = file.path, importedAt = 0L)
                val patches = BlemishProcessing.analyze(photo, "", Edits())
                android.util.Log.i("BlemishFixture", "$n: ${patches.size} regions")
                if (n == 7852) assertTrue("No detected regions on fixture 7852", patches.isNotEmpty())
            } finally { file.delete() }
        }
    }
}
