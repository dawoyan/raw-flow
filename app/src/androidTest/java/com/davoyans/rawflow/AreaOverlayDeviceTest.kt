package com.davoyans.rawflow

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AreaOverlayDeviceTest {
    @Test fun noDetectionStaysTransparentAndDetectedAnimalIsLocalized() {
        val pixels = areaOverlayPixels(4, null, null, null, null, floatArrayOf(0f, 1f, 0f, 0f))
        val bitmap = Bitmap.createBitmap(pixels, 2, 2, Bitmap.Config.ARGB_8888)
        try {
            assertEquals(0, bitmap.getPixel(0, 0) ushr 24)
            assertTrue(bitmap.getPixel(1, 0) ushr 24 > 0)
            assertEquals(0, bitmap.getPixel(0, 1) ushr 24)
            assertEquals(0, bitmap.getPixel(1, 1) ushr 24)
        } finally { bitmap.recycle() }
    }
}
