package com.davoyans.rawflow

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SonyCameraScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun instructionsAndConnectionFailureAreShownWithoutACamera() {
        var closed = false
        compose.setContent { MaterialTheme { SonyCameraScreen(onClose = { closed = true }, onImport = {}) } }
        compose.onNodeWithText("Select on Smartphone", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Wi-Fi settings").assertIsDisplayed()
        compose.onNodeWithText("Connect").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Could not connect:", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Close").performClick()
        assertTrue(closed)
    }
}
