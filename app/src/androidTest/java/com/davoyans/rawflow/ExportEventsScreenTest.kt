package com.davoyans.rawflow

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExportEventsScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun promptsBeforeFolderPickerAndStoresEvent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("rawflow_export", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val photo = Photo(id = 17, sha256 = "test", path = "/private/a.jpg", importedAt = 1798280000000L,
            state = "Ready", outputUri = "content://example/one", tags = "birthday, dog")
        val day = EventNaming.day(photo.importedAt)
        var selected = emptyList<Photo>()
        compose.setContent { MaterialTheme { SelectionBar(listOf(photo), Preferences(), BatchActions(onSave = { selected = it }), onDone = {}) } }
        compose.onNodeWithText("Export").performClick()
        compose.onNodeWithText("Save to a folder").performClick()
        compose.onNodeWithText("Events for export").assertIsDisplayed()
        compose.onNodeWithText("birthday").assertExists()
        compose.onNodeWithText("Choose folder").performClick()
        compose.waitForIdle()
        assertEquals(listOf(photo), selected)
        assertEquals("birthday", prefs.getString("event_$day", null))
        prefs.edit().clear().commit()
    }
}
