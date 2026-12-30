package com.davoyans.rawflow

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReferenceFaceScreenTest {
    @get:Rule val compose = createComposeRule()
    @Test fun selectReferencePreviewAndSave() {
        val folder = requireNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null))
        val target = File(folder, "face-target.jpg"); val reference = File(folder, "face-reference.jpg")
        assumeTrue(target.exists() && reference.exists())
        compose.setContent { MaterialTheme { ReferenceFaceScreen(target.absolutePath, reference.absolutePath, onClose = {}) } }
        compose.waitUntil(30000) { compose.onAllNodesWithTag("reference-face-0").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Choose a clearer photo").assertExists()
        compose.onNodeWithTag("reference-face-0").performScrollTo().performClick()
        compose.onNodeWithText("Preview face detail").performScrollTo().performClick()
        compose.waitUntil(30000) { compose.onAllNodesWithText("Save a new image").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Before").performScrollTo().performClick()
        compose.onNodeWithText("After").performClick()
        compose.onNodeWithText("Save a new image").performScrollTo().performClick()
        compose.waitUntil(30000) { compose.onAllNodesWithText("Saved a new image in Pictures/RawFlow.").fetchSemanticsNodes().isNotEmpty() }
    }
}
