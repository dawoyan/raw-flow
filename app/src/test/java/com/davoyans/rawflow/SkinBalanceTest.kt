package com.davoyans.rawflow

import org.junit.Assert.*
import org.junit.Test

class SkinBalanceTest {
    @Test fun blueCastGainsPreserveLuminance() {
        val rows = listOf(floatArrayOf(1.90f, 1f, 1.0415f, .9896f, .8708f), floatArrayOf(1.66f, 1.03f, 1.0538f, .9895f, .8454f), floatArrayOf(1.9f, 1.2f, 1.0669f, .9855f, .8081f), floatArrayOf(2.4f, 1f, 1.0067f, 1.0067f, .8859f))
        for ((rg, bg, r, g, b) in rows) {
            val actual = requireNotNull(skinBalance(rg, bg))
            assertEquals(r, actual.red, .0002f); assertEquals(g, actual.green, .0002f); assertEquals(b, actual.blue, .0002f)
            assertEquals(.2126f * rg + .7152f + .0722f * bg, .2126f * rg * actual.red + .7152f * actual.green + .0722f * bg * actual.blue, .00001f)
        }
        assertNull(skinBalance(1.8f, .8f))
    }

    @Test fun strengthAndOldScenesAreCompatible() {
        val balance = requireNotNull(skinBalance(1.9f, 1f))
        assertEquals(WhiteBalance(), Edits(whiteBalance = balance).scaled(0).whiteBalance)
        assertEquals(balance, Edits(whiteBalance = balance).scaled(100).whiteBalance)
        assertNotNull(SceneInfo.decode("1,2,3,4,5,6,7,8,9,10"))
        assertNotNull(SceneInfo.decode("1,2,3,4,5,6,7,8,9,10,11,12,13,14"))
        assertNotNull(SceneInfo.decode("1,2,3,4,5,6,7,8,9,10,11,12,13,14,15"))
    }
}
