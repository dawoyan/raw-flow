package com.davoyans.rawflow

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoViewerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun zoomControlsWorkAndBottomActionStaysAboveNavigationArea() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val photo = Photo(id = 321, sha256 = "viewer-fixture", path = "missing", importedAt = 1,
            state = "Ready", outputUri = "content://missing/image")
        compose.setContent {
            MaterialTheme {
                PhotoViewer(photo, ThumbnailCache(context), Preferences(), GemmaStatus(), LocalLearning(context),
                    onDismiss = {}, onCancel = {}, onRequeue = { _, _ -> }, onShare = {}, onOpen = {},
                    onRemove = {}, onSuggest = {}, onGemmaCancel = {})
            }
        }
        compose.onNodeWithText("Zoom 100%").assertIsDisplayed()
        compose.onNodeWithText("+").performClick()
        compose.onNodeWithText("Zoom 150%").assertIsDisplayed()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Zoom 100%").assertIsDisplayed()
        compose.onNodeWithTag("before-preview").performTouchInput {
            pinch(start0 = center + Offset(-20f, 0f), end0 = center + Offset(-60f, 0f),
                start1 = center + Offset(20f, 0f), end1 = center + Offset(60f, 0f))
        }
        compose.onNodeWithText("Reset").assertIsEnabled().performClick()
        compose.onNodeWithText("Zoom 100%").assertIsDisplayed()
        val bottom = compose.onNodeWithText("Remove from library").performScrollTo()
        val rootBounds = compose.onRoot().getUnclippedBoundsInRoot()
        val actionBounds = bottom.getUnclippedBoundsInRoot()
        assertTrue("Bottom action should leave at least 48 dp for system controls", rootBounds.bottom - actionBounds.bottom >= 48.dp)
    }
}
