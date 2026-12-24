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
}
