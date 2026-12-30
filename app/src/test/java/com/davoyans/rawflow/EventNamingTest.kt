package com.davoyans.rawflow

import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class EventNamingTest {
    private val zone = TimeZone.getTimeZone("Asia/Yerevan")
    private val time = Calendar.getInstance(zone).apply { clear(); set(2026, 11, 26, 11, 26, 48) }.timeInMillis
    @Test fun namesAndUnicode() {
        assertEquals("2026-12-26-birthday_11-26-48_dog.jpg", EventNaming.file(time, "birthday", "dog", zone = zone))
        assertEquals("2026-12-26_11-26-48_people.jpg", EventNaming.file(time, "", "people", zone = zone))
        assertEquals("2026-12-26-category_11-26-48_cat.jpg", EventNaming.file(time, "category", "cat", zone = zone))
        assertEquals("2026-12-26-cat_11-26-48.jpg", EventNaming.file(time, "cat", "cat", zone = zone))
        assertEquals("2026-12-26_11-26-48_people_2.jpg", EventNaming.file(time, "", "people", 2, zone))
        assertEquals("2026-12-26-день-рождения", EventNaming.folder("2026-12-26", "День рождения"))
        assertEquals("2026-12-26-ծննդյան-օր", EventNaming.folder("2026-12-26", "Ծննդյան օր"))
        assertEquals("2026-12-26_11-26-48_people_3.jpg", EventNaming.uniqueFile(time, "", "people", ".jpg", setOf("2026-12-26_11-26-48_people.jpg", "2026-12-26_11-26-48_people_2.jpg"), zone))
        assertEquals("2026-12-26_11-26-48_cat_2.jpg", EventNaming.uniqueFile(time, "", "cat", ".jpg", emptySet(), zone, start = 2))
        assertFalse(EventNaming.needsSubfolder("2026-12-26-birthday", "2026-12-26-birthday", true))
        assertTrue(EventNaming.needsSubfolder("Pictures", "2026-12-26-birthday", true))
        assertFalse(EventNaming.needsSubfolder("Pictures", "2026-12-26-birthday", false))
    }
    @Test fun eventGuessAndSafeLabels() {
        assertEquals("christmas", EventNaming.guess("2026-06-10", listOf("/a", "/b", "/c"), listOf(listOf("people", "christmas"), listOf("people"), listOf("kid"))))
        assertEquals("dog", EventNaming.guess("2026-06-10", listOf("/a", "/b", "/c"), listOf(listOf("dog", "snow"), listOf("dog"), listOf("person"))))
        assertEquals("new-year", EventNaming.guess("2026-12-31", listOf("/a"), listOf(listOf("person"))))
        assertNull(EventNaming.guess("2026-06-10", emptyList(), emptyList()))
        assertEquals(listOf("people", "dog", "children", "grass"), tagsFor(SceneInfo(faces = 2, animals = 1, animalKind = AnimalKind.Dog.ordinal), listOf("woman", "child", "grass")))
        val photo = Photo(sha256 = "hash", path = "file", importedAt = 1, tags = "children, cat")
        assertTrue(matchesTagQuery(photo, "kid")); assertFalse(matchesTagQuery(photo, "people"))
        assertTrue(matchesTagQuery(photo.copy(tags = "person"), "people"))
    }
}
