package com.davoyans.rawflow

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** EXIF without an offset is represented as UTC, matching the previous ExifInterface behavior. */
internal fun parseExifCaptureTime(date: String?, subsecond: String?, offset: String?): Long? {
    if (date == null) return null
    return try {
        val formatter = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
        val local = LocalDateTime.parse(date.trim(), formatter)
        val zone = if (offset.isNullOrBlank()) ZoneOffset.UTC else {
            val text = offset.trim()
            require(Regex("[+-]\\d{2}:\\d{2}").matches(text))
            ZoneOffset.of(text).also { require(kotlin.math.abs(it.totalSeconds) <= 14 * 3600) }
        }
        val fraction = if (subsecond.isNullOrBlank()) 0 else {
            require(subsecond.all { it in '0'..'9' })
            subsecond.take(3).padEnd(3, '0').toInt()
        }
        Math.addExact(Math.multiplyExact(local.toEpochSecond(zone), 1000), fraction.toLong())
    } catch (_: RuntimeException) { null }
}
