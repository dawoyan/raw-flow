package com.davoyans.rawflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class ExifCaptureTimeTest {
    @Test fun appliesPositiveAndNegativeOffsetsAndFraction() {
        val expected = Instant.parse("2024-03-01T08:30:45.120Z").toEpochMilli()
        assertEquals(expected, parseExifCaptureTime("2024:03:01 12:30:45", "12", "+04:00"))
        assertEquals(expected, parseExifCaptureTime("2024:03:01 03:30:45", "1209", "-05:00"))
    }
    @Test fun noOffsetUsesUtcAndFractionIsPadded() {
        assertEquals(Instant.parse("2024-03-01T12:30:45.007Z").toEpochMilli(),
            parseExifCaptureTime("2024:03:01 12:30:45", "007", null))
    }
    @Test fun rejectsMalformedData() {
        assertNull(parseExifCaptureTime("2024:02:30 12:00:00", null, null))
        assertNull(parseExifCaptureTime("2024:02:01 12:00:00", "12x", null))
        assertNull(parseExifCaptureTime("2024:02:01 12:00:00", null, "+99:00"))
    }
}
