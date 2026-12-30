package com.davoyans.rawflow

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class StorageTest {
    @Test fun copiesAndHashesStreamingInput() {
        val file = File.createTempFile("rawflow", ".test")
        try {
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", copyAndHash("abc".byteInputStream(), file))
            assertEquals("abc", file.readText())
        } finally { file.delete() }
    }

    @Test fun groupsForSelection() {
        fun photo(state: String) = Photo(sha256 = state, path = "", importedAt = 0, state = state)
        fun groups(state: String, rating: String?) = Pick.entries.filter { it.matches(photo(state), rating) }
        assertEquals(listOf(Pick.All, Pick.Processed, Pick.Liked), groups("Ready", "after"))
        assertEquals(listOf(Pick.All, Pick.Processed, Pick.Disliked), groups("Ready", "before"))
        assertEquals(listOf(Pick.All, Pick.Processed), groups("Ready", null))
        // An old answer does not count while the photo is processed again.
        for (state in listOf("Waiting", "Optimizing", "Failed", "Cancelled")) assertEquals(listOf(Pick.All, Pick.Unprocessed), groups(state, "before"))
        assertEquals(emptyList<Pick>(), groups("Removing", null))
    }
}
