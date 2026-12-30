package com.davoyans.rawflow

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PhotoMetadataTest {
    private val note = "MakerSecret".toByteArray()
    /** Rotation 6, camera block with date, size and maker note, GPS, and an old thumbnail. */
    private fun exif(order: ByteOrder): ByteArray {
        val b = ByteBuffer.allocate(400).order(order)
        b.put(if (order == ByteOrder.LITTLE_ENDIAN) "II".toByteArray() else "MM".toByteArray()).putShort(42).putInt(8)
        fun entry(tag: Int, type: Int, count: Int, value: Int) { b.putShort(tag.toShort()).putShort(type.toShort()).putInt(count); if (type == 3) b.putShort(value.toShort()).putShort(0) else b.putInt(value) }
        b.putShort(3); entry(0x0112, 3, 1, 6); entry(0x8769, 4, 1, 60); entry(0x8825, 4, 1, 160); b.putInt(230)
        b.position(60); b.putShort(4); entry(0x9003, 2, 20, 120); entry(0x927c, 7, note.size, 145); entry(0xa002, 4, 1, 4000); entry(0xa003, 3, 1, 3000); b.putInt(0)
        b.position(120); b.put("2025:06:07 08:09:10\u0000".toByteArray()); b.position(145); b.put(note)
        b.position(160); b.putShort(1); entry(2, 5, 3, 180); b.putInt(0); b.position(180); repeat(6) { b.putInt(77) }
        b.position(230); b.putShort(2); entry(0x0201, 4, 1, 270); entry(0x0202, 4, 1, 40); b.putInt(0); b.position(270); repeat(40) { b.put(9) }
        return "Exif\u0000\u0000".toByteArray() + b.array()
    }
    private fun segment(marker: Int, data: ByteArray) = byteArrayOf(-1, marker.toByte(), ((data.size + 2) shr 8).toByte(), (data.size + 2).toByte()) + data
    private fun jpeg(vararg extra: ByteArray, picture: String): File = File.createTempFile("meta", ".jpg").apply {
        writeBytes(byteArrayOf(-1, -40) + extra.fold(ByteArray(0)) { a, e -> a + e } + segment(0xdb, ByteArray(65)) + segment(0xda, ByteArray(10)) + picture.toByteArray() + byteArrayOf(-1, -39))
    }
    private fun has(all: ByteArray, part: ByteArray) = (0..all.size - part.size).any { i -> part.indices.all { all[i + it] == part[it] } }

    @Test fun everythingSurvivesExceptWhatTheEditChanged() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val xmp = "http://ns.adobe.com/xap/1.0/\u0000<x tiff:Orientation=\"6\" dc:title=\"Holiday\"/>".toByteArray()
            val source = jpeg(segment(0xe1, exif(order)), segment(0xe1, xmp), segment(0xed, "Photoshop caption".toByteArray()), segment(0xfe, "my comment".toByteArray()), picture = "OLDPICTURE")
            val edited = jpeg(segment(0xe0, "JFIF".toByteArray()), segment(0xe2, "ICC_PROFILE".toByteArray()), picture = "NEWPICTURE")
            try {
                assertTrue(PhotoMetadata.transfer(source, null, edited, 3000, 4000, keepGps = true))
                val out = edited.readBytes()
                for (text in listOf("MakerSecret", "2025:06:07 08:09:10", "dc:title=\"Holiday\"", "tiff:Orientation=\"1\"", "Photoshop caption", "my comment", "ICC_PROFILE", "NEWPICTURE"))
                    assertTrue("$order $text", has(out, text.toByteArray()))
                assertFalse(has(out, "OLDPICTURE".toByteArray()))
                assertFalse("old thumbnail", has(out, ByteArray(40) { 9 }))
                val t = ByteBuffer.wrap(out, 12, 400).slice().order(order)
                assertEquals(1, t.getShort(18).toInt()); assertEquals(3000, t.getInt(60 + 2 + 24 + 8)); assertEquals(4000, t.getShort(60 + 2 + 36 + 8).toInt())
                assertEquals(0, t.getInt(8 + 2 + 36)); assertEquals(77, t.getInt(180))
                assertTrue(source.exists())
            } finally { source.delete(); edited.delete() }
        }
    }

    @Test fun locationIsRemovedOnlyWhenAsked() {
        val clean = requireNotNull(PhotoMetadata.adjust(exif(ByteOrder.LITTLE_ENDIAN), 10, 10, keepGps = false))
        val t = ByteBuffer.wrap(clean, 6, 400).slice().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, t.getShort(160).toInt()); assertEquals(0, t.getInt(180)); assertTrue(has(clean, note))
    }

    @Test fun damagedMetadataNeverBreaksThePhoto() {
        assertNull(PhotoMetadata.adjust(ByteArray(30), 1, 1, true))
        val broken = exif(ByteOrder.LITTLE_ENDIAN).copyOf(50)
        val source = jpeg(segment(0xe1, broken), picture = "A"); val edited = jpeg(picture = "NEWPICTURE")
        try {
            PhotoMetadata.transfer(source, null, edited, 1, 1, true)
            assertTrue(has(edited.readBytes(), "NEWPICTURE".toByteArray())); assertEquals(0xd8.toByte(), edited.readBytes()[1])
        } finally { source.delete(); edited.delete() }
    }

    @Test fun motionPhotoPointersAreNotKept() {
        val source = jpeg(segment(0xe1, "http://ns.adobe.com/xap/1.0/\u0000<x GCamera:MotionPhoto=\"1\"/>".toByteArray()), picture = "A"); val edited = jpeg(picture = "B")
        try { PhotoMetadata.transfer(source, null, edited, 1, 1, true); assertFalse(has(edited.readBytes(), "MotionPhoto".toByteArray())) } finally { source.delete(); edited.delete() }
    }

    @Test fun namesAndTimes() {
        assertEquals("IMG_1_RF.jpg", editedName("IMG_1.JPG", 0)); assertEquals("IMG_1_RF2.jpg", editedName("IMG_1.JPG", 1)); assertEquals("a.b_RF.jpg", editedName("a.b.heic", 0))
        val time = java.util.Calendar.getInstance().apply { timeInMillis = timeFromName("IMG_20251224_133015.jpg") }
        assertEquals(listOf(2025, 11, 24, 13, 30), listOf(java.util.Calendar.YEAR, java.util.Calendar.MONTH, java.util.Calendar.DAY_OF_MONTH, java.util.Calendar.HOUR_OF_DAY, java.util.Calendar.MINUTE).map(time::get))
        assertTrue(timeFromName("IMG-20251224-WA0003.jpg") > 0); assertEquals(0L, timeFromName("1000228412.jpg")); assertEquals(0L, timeFromName("DSC01234.JPG"))
    }

    @Test fun markedFacesAreStoredWithTheSliders() {
        val text = withFaceMarks("Exposure=20", listOf(floatArrayOf(.4f, .2f, .6f, .35f)))
        assertEquals(20, Edits.decode(text)[Tool.Exposure]); assertArrayEquals(floatArrayOf(.4f, .2f, .6f, .35f), faceMarks(text).single(), .001f)
        assertTrue(Edits.decode(withFaceMarks(NO_EDITS, faceMarks(text))).isZero); assertTrue(faceMarks("Exposure=20").isEmpty()); assertTrue(faceMarks("@900,1,2,3").isEmpty())
    }
}
