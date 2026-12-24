package com.davoyans.rawflow

import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Test
import java.io.File

class ImageProcessingTest {
    @Test fun limitsDimensionsWithoutUpscaling() {
        assertEquals(4096 to 2731, targetDimensions(6000, 4000, 4096))
        assertEquals(2000 to 3000, targetDimensions(2000, 3000, 4096))
        assertEquals(2000 to 2000, targetDimensions(8000, 8000, 6144, 4_000_000))
        assertEquals(1 to 1024, targetDimensions(1, 100_000, 1024))
    }

    @Test fun histogramMeasuresBrightnessAndExtremes() {
        val hist = IntArray(256)
        hist[0] = 10
        hist[100] = 80
        hist[255] = 10
        val stats = analyzeHistogram(hist)
        assertEquals(105.5, stats.mean, 0.001)
        assertEquals(0, stats.low)
        assertEquals(255, stats.high)
        assertEquals(0.1, stats.clippedShadows, 0.001)
        assertEquals(0.1, stats.clippedHighlights, 0.001)
    }

    @Test fun gentlyLiftsDarkPhotosAndProtectsEndpoints() {
        val tone = toneFor(ImageStats(55.0, 10, 180, 0.0, 0.0), Style.Natural)
        assertTrue(tone.lift > 0.0)
        assertTrue(tone.lift <= 0.16)
        assertEquals(0xff000000.toInt(), correctedPixel(0xff000000.toInt(), tone))
        assertEquals(0xffffffff.toInt(), correctedPixel(0xffffffff.toInt(), tone))
        assertTrue((correctedPixel(0xff505050.toInt(), tone) and 255) > 80)
    }

    @Test fun balancedNaturalPhotoNeedsNoCorrection() {
        assertEquals(Tone(0.0, 1.0, 1.0), toneFor(ImageStats(125.0, 40, 220, 0.0, 0.0), Style.Natural))
    }

    @Test fun neutralGrayRemainsNeutralDuringLinearLightAdjustment() {
        val tone = toneFor(ImageStats(55.0, 10, 180, 0.0, 0.0), Style.Natural)
        for (gray in 1..254) {
            val pixel = (0xff shl 24) or (gray shl 16) or (gray shl 8) or gray
            val result = correctedPixel(pixel, tone, gray, gray / 2)
            assertEquals(result ushr 16 and 255, result ushr 8 and 255)
            assertEquals(result ushr 8 and 255, result and 255)
        }
    }

    @Test fun preferenceLearningIsBoundedAndScopedByBrightness() {
        assertEquals("dark", brightnessGroup(50.0))
        assertEquals("mid", brightnessGroup(100.0))
        assertEquals("bright", brightnessGroup(200.0))
        assertEquals(80, learnedStrength(80, 0, 0))
        assertTrue(learnedStrength(80, 10, 0) < 80)
        assertTrue(learnedStrength(80, 10, 10) > learnedStrength(80, 10, 0))
        assertTrue(learnedStrength(80, 10000, 0) >= 40)
        assertEquals(0, learnedStrength(0, 10, 0))
    }

    @Test fun monochromeKeepsChannelsEqual() {
        val tone = toneFor(ImageStats(115.0, 12, 220, 0.0, 0.0), Style.Mono)
        val color = correctedPixel(0xffdd4820.toInt(), tone)
        assertEquals(color ushr 16 and 255, color ushr 8 and 255)
        assertEquals(color ushr 8 and 255, color and 255)
    }

    @Test fun gemmaFallsBackFromGpuAndPreservesRealErrors() = runBlocking {
        val tried = mutableListOf<String>()
        val answer = tryGemmaBackends { backend ->
            tried += backend
            if (backend == "GPU") error("GPU unavailable")
            "Natural"
        }
        assertEquals("Natural", answer)
        assertEquals(listOf("GPU", "CPU"), tried)
        val error = try {
            tryGemmaBackends<String> { backend -> error("$backend init failed") }
            fail("Expected failure")
            ""
        } catch (e: IllegalStateException) { e.message.orEmpty() }
        assertTrue(error.contains("GPU init failed"))
        assertTrue(error.contains("CPU init failed"))
        val cancelled = mutableListOf<String>()
        try {
            tryGemmaBackends<String> { backend -> cancelled += backend; throw CancellationException("cancelled") }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(listOf("GPU"), cancelled)
    }

    @Test fun sharedGemmaFolderSelectionMustMatchDeviceAndPath() {
        assertTrue(isSharedGemmaFolder("com.android.externalstorage.documents", "primary:Documents/Shared"))
        assertFalse(isSharedGemmaFolder("com.android.externalstorage.documents", "primary:Documents"))
        assertFalse(isSharedGemmaFolder("other.provider", "primary:Documents/Shared"))
        assertTrue(isSharedGemmaFile("com.android.externalstorage.documents", "primary:Documents/Shared/gemma-4-e2b.litertlm"))
        assertTrue(isSharedGemmaFile("com.android.externalstorage.documents", "primary:Documents/Shared/gemma-4-E2B-it.litertlm"))
        assertFalse(isSharedGemmaFile("com.android.externalstorage.documents", "primary:Documents/Shared/another-model.litertlm"))
        assertFalse(isSharedGemmaFile("other.provider", "primary:Documents/Shared/gemma-4-e2b.litertlm"))
    }

    @Test fun onlyAllowedModelStylesMayBeApplied() {
        assertEquals("Natural", parseRecommendedStyle("  natural. "))
        assertEquals("Mono", parseRecommendedStyle("Mono"))
        assertNull(parseRecommendedStyle("Vivid and increase exposure by 5"))
        assertNull(parseRecommendedStyle("Delete original"))
        assertNull(parseRecommendedStyle(""))
    }

    @Test fun exportNamesStableAndRevisionsDistinct() {
        val photo = Photo(id = 7, sha256 = "a".repeat(64), path = "unused", importedAt = 1700000000000, capturedAt = 1600000000000)
        val output = filename(photo)
        assertTrue(output.endsWith("_aaaaaaaaaa_7.jpg"))
        assertEquals(output, filename(photo.copy(importedAt = 0)))
        assertNotEquals(output, filename(photo.copy(revision = 1)))
        assertTrue(filename(photo.copy(revision = 1)).endsWith("_r2.jpg"))
    }

    @Test fun detectsAllowlistedEncodedFormats() {
        val file = File.createTempFile("signature", ".test")
        try {
            file.writeBytes(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe1.toByte()))
            assertEquals("image/jpeg", detectEncodedType(file))
            file.writeBytes(byteArrayOf(0,0,0,24) + "ftypheic".toByteArray() + byteArrayOf(0,0,0,0) + "mif1heic".toByteArray())
            assertEquals("image/heif", detectEncodedType(file))
            file.writeBytes(byteArrayOf(0,0,0,24) + "ftypavif".toByteArray() + byteArrayOf(0,0,0,0) + "mif1avif".toByteArray())
            assertNull(detectEncodedType(file))
            file.writeBytes("II*\u0000not-a-jpeg".toByteArray())
            assertNull(detectEncodedType(file))
        } finally { file.delete() }
    }
}
