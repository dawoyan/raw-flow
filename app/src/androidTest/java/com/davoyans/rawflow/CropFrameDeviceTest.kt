package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CropFrameDeviceTest {
    @Test fun asymmetricCropKeepsTheRequestedPixels() {
        val source = Bitmap.createBitmap(IntArray(100 * 80) { i -> if (i % 100 < 50) Color.RED else Color.BLUE }, 100, 80, Bitmap.Config.ARGB_8888)
        val result = applyGeometry(source, Edits(cropEdges = CropEdges(left = 50, top = 25)))
        try {
            assertEquals(50, result.width); assertEquals(60, result.height)
            assertEquals(Color.BLUE, result.getPixel(10, 10))
        } finally { result.recycle(); source.recycle() }
    }
}
