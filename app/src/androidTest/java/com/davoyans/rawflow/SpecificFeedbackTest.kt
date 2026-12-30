package com.davoyans.rawflow

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SpecificFeedbackTest {
    @Test fun feedbackIsReversibleScopedAndNotLearnedFromManualEdits() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "feedback_test_${UUID.randomUUID()}"
        val isolated = object : ContextWrapper(base) {
            override fun getSharedPreferences(ignored: String, mode: Int): SharedPreferences = base.getSharedPreferences(name, mode)
        }
        try {
            val learning = LocalLearning(isolated)
            val photo = Photo(sha256 = "test", path = "", importedAt = 0, style = "Auto", analysis = "100,0,0,0,0,0,0,1")
            val edits = Edits.of(Tool.Exposure to 50, Tool.Vibrance to 40)
            learning.toggleSpecific(photo, "bright")
            assertTrue(learning.specificSelected(photo, "bright"))
            assertEquals(45, learning.applySpecific("Auto", 100.0, edits)[Tool.Exposure])
            assertEquals(edits, learning.applySpecific("Auto", 200.0, edits))
            assertEquals(edits, learning.applySpecific("Vivid", 100.0, edits))
            learning.toggleSpecific(photo.copy(edits = "Exposure=10", sha256 = "manual"), "colors")
            assertEquals(40, learning.applySpecific("Auto", 100.0, edits)[Tool.Vibrance])
            learning.toggleSpecific(photo, "bright")
            assertFalse(learning.specificSelected(photo, "bright"))
            assertEquals(edits, learning.applySpecific("Auto", 100.0, edits))
        } finally { base.deleteSharedPreferences(name) }
    }
}
