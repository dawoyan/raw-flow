package com.davoyans.rawflow

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Carries the metadata of a photo over to its edited version as the original bytes, so every field survives, also the
 * camera maker's own ones. Only what the edit made untrue is changed: rotation, pixel size and the embedded thumbnail.
 * No Android classes in this file.
 */
object PhotoMetadata {
    private val EXIF = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
    private val XMP = "http://ns.adobe.com/xap/1.0/".toByteArray(Charsets.US_ASCII) + 0
    private const val LONGEST = 65533

    private class Segment(val marker: Int, val data: ByteArray)

    /** The segments in front of the picture data; leaves the stream right behind them, or null if this is no JPEG. */
    private fun segments(input: InputStream): Pair<List<Segment>, ByteArray>? {
        if (input.read() != 0xff || input.read() != 0xd8) return null
        val found = mutableListOf<Segment>()
        while (true) {
            if (input.read() != 0xff) return null
            var marker = input.read()
            while (marker == 0xff) marker = input.read()
            if (marker < 0) return null
            val high = input.read(); val low = input.read()
            if (low < 0) return null
            val data = ByteArray((high shl 8 or low) - 2)
            var at = 0
            while (at < data.size) { val n = input.read(data, at, data.size - at); if (n < 0) return null; at += n }
            if (marker == 0xda) return found to byteArrayOf(-1, marker.toByte(), high.toByte(), low.toByte()) + data
            found += Segment(marker, data)
        }
    }
    private fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
    private fun write(out: OutputStream, marker: Int, data: ByteArray) {
        out.write(0xff); out.write(marker); out.write((data.size + 2) shr 8); out.write((data.size + 2) and 255); out.write(data)
    }

    /**
     * Rewrites [edited] (a JPEG of [width] x [height], already upright) with the metadata of [source].
     * [exif] is the Exif block of a source that is no JPEG. Returns false when there was no usable Exif to carry over.
     */
    fun transfer(source: File, exif: ByteArray?, edited: File, width: Int, height: Int, keepGps: Boolean): Boolean {
        val from = runCatching { source.inputStream().buffered().use(::segments)?.first }.getOrNull().orEmpty()
        val block = (exif ?: from.firstOrNull { it.marker == 0xe1 && it.data.startsWith(EXIF) }?.data)?.let { adjust(it, width, height, keepGps) }
        val whole = File(edited.path + ".meta")
        try {
            edited.inputStream().buffered(1 shl 16).use { input ->
                val (own, scan) = requireNotNull(segments(input)) { "Invalid JPEG" }
                whole.outputStream().use { file ->
                    val out = file.buffered(1 shl 16)
                    out.write(0xff); out.write(0xd8)
                    if (block != null) write(out, 0xe1, block)
                    for (s in from) when {
                        s.marker == 0xe1 && s.data.startsWith(XMP) -> usableXmp(s.data, keepGps)?.let { write(out, 0xe1, it) }
                        // Captions and keywords (IPTC), and the comment.
                        s.marker == 0xed || s.marker == 0xfe -> write(out, s.marker, s.data)
                    }
                    for (s in own) if (s.marker != 0xe0 && s.marker != 0xe1) write(out, s.marker, s.data)
                    out.write(scan)
                    input.copyTo(out, 1 shl 16)
                    out.flush(); file.fd.sync()
                }
            }
            check(whole.renameTo(edited)) { "Cannot save metadata" }
        } finally { whole.delete() }
        return block != null
    }

    /** XMP that describes data stored behind the picture (motion photo, HDR map, depth) would now point at nothing. */
    private fun usableXmp(data: ByteArray, keepGps: Boolean): ByteArray? {
        val text = String(data, Charsets.ISO_8859_1)
        if (listOf("MicroVideo", "MotionPhoto", "hdrgm:", "GContainer", "/container/", "HasExtendedXMP").any { it in text }) return null
        if (!keepGps && "GPS" in text) return null
        // Same length, so nothing else moves.
        return text.replace(Regex("(tiff:Orientation(?:=\"|>))[2-8]"), "$11").toByteArray(Charsets.ISO_8859_1)
    }

    /** Null when the block is damaged or too long for a JPEG. */
    internal fun adjust(exif: ByteArray, width: Int, height: Int, keepGps: Boolean): ByteArray? = runCatching {
        // HEIF files put a four byte offset in front.
        val start = (0..minOf(12, exif.size - 8)).firstOrNull { i -> (exif[i] == 'I'.code.toByte() && exif[i + 1] == 'I'.code.toByte() && exif[i + 2] == 42.toByte() && exif[i + 3] == 0.toByte()) ||
            (exif[i] == 'M'.code.toByte() && exif[i + 1] == 'M'.code.toByte() && exif[i + 2] == 0.toByte() && exif[i + 3] == 42.toByte()) } ?: return null
        val t = exif.copyOfRange(start, exif.size)
        if (t.size + EXIF.size > LONGEST) return null
        val little = t[0] == 'I'.code.toByte()
        fun byte(at: Int) = t[at].toInt() and 255
        fun short(at: Int) = if (little) byte(at) or (byte(at + 1) shl 8) else (byte(at) shl 8) or byte(at + 1)
        fun long(at: Int) = if (little) short(at) or (short(at + 2) shl 16) else (short(at) shl 16) or short(at + 2)
        fun put(at: Int, value: Int, bytes: Int) { for (i in 0 until bytes) t[at + i] = (value shr (8 * if (little) i else bytes - 1 - i)).toByte() }
        fun number(entry: Int, value: Int) { when (short(entry + 2)) { 3 -> { put(entry + 8, value, 2) }; 4 -> put(entry + 8, value, 4) } }
        fun entries(at: Int): List<Int> { val n = short(at); require(at > 0 && at + 2 + n * 12 <= t.size); return List(n) { at + 2 + it * 12 } }

        val first = long(4)
        val main = entries(first)
        var camera = 0; var gps = 0
        for (e in main) when (short(e)) {
            0x0112 -> number(e, 1)
            0x0100 -> number(e, width)
            0x0101 -> number(e, height)
            0x8769 -> camera = long(e + 8)
            0x8825 -> gps = long(e + 8)
        }
        if (camera > 0) for (e in entries(camera)) when (short(e)) { 0xa002 -> number(e, width); 0xa003 -> number(e, height) }
        // The thumbnail still shows the unedited photo; without it galleries make their own.
        val next = first + 2 + main.size * 12
        if (next + 4 <= t.size) {
            val thumbnail = long(next)
            if (thumbnail > 0) runCatching {
                var from = 0; var length = 0
                for (e in entries(thumbnail)) when (short(e)) { 0x0201 -> from = long(e + 8); 0x0202 -> length = long(e + 8) }
                if (from > 0 && length > 0 && from + length <= t.size) t.fill(0, from, from + length)
            }
            put(next, 0, 4)
        }
        if (!keepGps && gps > 0) {
            val sizes = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)
            for (e in entries(gps)) {
                val length = sizes.getOrElse(short(e + 2)) { 1 } * long(e + 4)
                if (length > 4) { val at = long(e + 8); if (at > 0 && at + length <= t.size) t.fill(0, at, at + length) }
                t.fill(0, e, e + 12)
            }
            put(gps, 0, 2)
        }
        ByteArrayOutputStream(t.size + EXIF.size).apply { write(EXIF); write(t) }.toByteArray()
    }.getOrNull()
}

/** "IMG_1234.jpg" becomes "IMG_1234_RF.jpg", the next edit of the same photo "IMG_1234_RF2.jpg". */
fun editedName(original: String, revision: Int): String {
    val base = original.substringBeforeLast('.', original).ifBlank { "Photo" }
    return base + "_RF" + (if (revision > 0) "${revision + 1}" else "") + ".jpg"
}

/** Camera and messenger names often hold the date when the file itself has none, such as IMG_20251224_133015.jpg. */
fun timeFromName(name: String): Long {
    val m = Regex("(20\\d\\d)[-_.]?([01]\\d)[-_.]?([0-3]\\d)(?:[-_. ]+(?:at )?([0-2]\\d)[-_.]?([0-5]\\d)[-_.]?([0-5]\\d))?").find(name) ?: return 0
    val v = m.groupValues.drop(1).map { it.toIntOrNull() ?: -1 }
    if (v[1] !in 1..12 || v[2] !in 1..31 || v[3] > 23) return 0
    return java.util.GregorianCalendar(v[0], v[1] - 1, v[2], if (v[3] < 0) 12 else v[3], v[4].coerceAtLeast(0), v[5].coerceAtLeast(0)).timeInMillis
}
