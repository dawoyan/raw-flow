package com.davoyans.rawflow

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The editor on a landscape without people. Expects the device language to be English, like PhotoViewerTest. */
@RunWith(AndroidJUnit4::class)
class EditorTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var file: File
    private var saved: Pair<String, String>? = null
    private var closed = false
    private var replaced: Boolean? = null

    @Before fun makePhoto() {
        file = File.createTempFile("editor", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(IntArray(640 * 480) { if (it / 640 < 200) Color.rgb(120, 150, 185) else Color.rgb(85, 115, 70) }, 640, 480, Bitmap.Config.ARGB_8888)
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        bitmap.recycle()
    }
    @After fun removePhoto() { file.delete() }

    private fun open(width: Dp, height: Dp) {
        val photo = Photo(id = 5, sha256 = "editor", path = file.path, importedAt = 1, state = "Ready", style = "Auto")
        compose.setContent { MaterialTheme { Box(Modifier.requiredSize(width, height)) {
            EditorScreen(photo, onClose = { closed = true }, onSave = { style, edits, replace -> saved = style to edits; replaced = replace })
        } } }
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("editor-picture").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    @Test fun pictureAndControlsNeverOverlapUpright() = checkLayout(360.dp, 640.dp)
    @Test fun pictureAndControlsNeverOverlapSideways() = checkLayout(640.dp, 330.dp)

    private fun checkLayout(width: Dp, height: Dp) {
        open(width, height)
        val picture = compose.onNodeWithTag("editor-picture").getUnclippedBoundsInRoot()
        assertTrue("picture is too small: $picture", picture.right - picture.left >= 150.dp && picture.bottom - picture.top >= 150.dp)
        for (label in listOf("Compare", "AI areas", "Save photo", "Undo")) {
            val other = compose.onNodeWithText(label).getUnclippedBoundsInRoot()
            assertTrue("$label covers the picture", other.right <= picture.left || other.left >= picture.right || other.bottom <= picture.top || other.top >= picture.bottom)
        }
        val slider = compose.onNodeWithTag("tool-Exposure").getUnclippedBoundsInRoot()
        val value = compose.onNodeWithTag("value-Exposure").getUnclippedBoundsInRoot()
        val next = compose.onNodeWithTag("tool-Contrast").getUnclippedBoundsInRoot()
        assertTrue("slider and its value overlap: $slider $value", slider.right <= value.left)
        assertTrue("sliders overlap: $slider $next", slider.bottom <= next.top)
    }

    @Test fun draggedSliderIsSavedAndCanBeUndone() {
        open(360.dp, 640.dp)
        compose.onNodeWithTag("tool-Exposure").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        compose.onNodeWithTag("value-Exposure").assertTextEquals("+40")
        compose.onNodeWithText("Save photo").performClick()
        compose.onNodeWithText("Save a copy").performClick()
        assertEquals(40, Edits.decode(requireNotNull(saved).second)[Tool.Exposure])
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Undo").assertIsNotEnabled()
    }

    @Test fun gradientCanBeDrawnAdjustedAndSaved() {
        open(360.dp, 640.dp)
        compose.onNodeWithText("Gradient").performScrollTo().performClick()
        compose.onNodeWithTag("gradient-draw").performClick()
        compose.onNodeWithTag("editor-picture").performTouchInput {
            swipe(Offset(width * .5f, height * .25f), Offset(width * .5f, height * .75f))
        }
        compose.onNodeWithTag("tool-Exposure").performSemanticsAction(SemanticsActions.SetProgress) { it(-60f) }
        compose.onNodeWithText("Save photo").performClick()
        compose.onNodeWithText("Save a copy").performClick()
        assertEquals(-60, requireNotNull(Edits.decode(requireNotNull(saved).second).gradient).exposure)
    }

    @Test fun drawnAreaCanBeEditedRemovedAndUndone() {
        open(360.dp, 640.dp)
        compose.onNodeWithText("Local areas").performScrollTo().performClick()
        compose.onNodeWithText("Draw area").performClick()
        compose.onNodeWithTag("editor-picture").performTouchInput {
            swipe(Offset(width * .3f, height * .3f), Offset(width * .7f, height * .7f), 300)
        }
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Choose area type").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Object").performClick()
        compose.onNodeWithTag("tool-Exposure").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(50f) }
        compose.onNodeWithText("Remove area").performScrollTo().performClick()
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Save photo").performClick()
        compose.onNodeWithText("Save a copy").performClick()
        val area = Edits.decode(requireNotNull(saved).second).areas.single()
        assertEquals(LocalAreaKind.Object, area.kind)
        assertEquals(50, area.exposure)
    }

    @Test fun cropAndStraightenSaveWithUndo() {
        open(360.dp, 640.dp)
        compose.onNodeWithText("Crop").performScrollTo().performClick()
        compose.onNodeWithTag("crop-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(25f) }
        compose.onNodeWithTag("straighten-slider").performSemanticsAction(SemanticsActions.SetProgress) { it(40f) }
        compose.onNodeWithText("Save photo").performClick()
        compose.onNodeWithText("Save a copy").performClick()
        val edits = Edits.decode(requireNotNull(saved).second)
        assertEquals(25, edits.crop); assertEquals(40, edits.straighten)
        compose.onNodeWithText("Undo").assertIsEnabled()
    }

    @Test fun lookMovesTheSlidersAndOriginalClearsThem() {
        open(360.dp, 640.dp)
        compose.onNodeWithText("Black and white").performScrollTo().performClick()
        compose.onNodeWithText("Color").performClick()
        compose.onNodeWithTag("value-Saturation").performScrollTo().assertTextEquals("-100")
        compose.onNodeWithText("Original").performScrollTo().performClick()
        compose.onNodeWithText("Original").assertIsSelected()
        compose.onNodeWithText("Black and white").assertIsNotSelected()
        compose.onNodeWithTag("value-Saturation").assertTextEquals("0")
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Black and white").assertIsSelected()
        compose.onNodeWithText("Redo").performClick()
        compose.onNodeWithText("Original").assertIsSelected()
        compose.onNodeWithText("Save photo").performClick()
        compose.onNodeWithText("Save a copy").performClick()
        assertEquals(NO_EDITS, requireNotNull(saved).second)
        assertEquals("Original", requireNotNull(saved).first)
    }

    @Test fun savingAsksBeforeReplacingTheOriginal() {
        open(360.dp, 640.dp)
        compose.onNodeWithText("Save photo").performClick()
        assertNull(saved)
        compose.onNodeWithText("Replace original").performClick()
        assertEquals(true, replaced)
    }

    @Test fun aFaceCanBeMarkedByHand() {
        open(360.dp, 640.dp)
        compose.onNodeWithText("Face").performClick()
        compose.onNodeWithText("Mark the face yourself").performClick()
        compose.onNodeWithTag("editor-picture").performTouchInput { swipe(Offset(centerX - 60, centerY - 70), Offset(centerX + 60, centerY + 70), 300) }
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("tool-SkinSmooth").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Save photo").performClick()
        compose.onNodeWithText("Save a copy").performClick()
        assertEquals(1, faceMarks(requireNotNull(saved).second).size)
        assertEquals(0, Edits.decode(requireNotNull(saved).second)[Tool.SkinSmooth])
        assertEquals(false, replaced)
    }

    @Test fun rejectedFaceIsSavedWithThePhoto() {
        open(360.dp, 640.dp)
        compose.onNodeWithText("Face").performClick()
        compose.onNodeWithTag("reject-face").performScrollTo().performClick()
        compose.onNodeWithTag("editor-picture").performTouchInput { swipe(Offset(centerX - 60, centerY - 70), Offset(centerX + 60, centerY + 70), 300) }
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Restore rejected faces").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(30_000) { compose.onAllNodes(hasText("Save photo") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Save photo").performClick()
        compose.onNodeWithText("Save a copy").performClick()
        assertEquals(1, faceExclusions(requireNotNull(saved).second).size)
    }

    @Test fun faceTabExplainsWhenThereIsNoFace() {
        open(360.dp, 640.dp)
        compose.onNodeWithText("Face").performClick()
        compose.onNodeWithTag("tool-SkinSmooth").assertDoesNotExist()
        compose.onNodeWithText("No face was found", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Copy debug info").performScrollTo().assertIsDisplayed()
        val report = DebugLog.report(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>() as RawFlowApp)
        for (part in listOf("Version 0.", "faces: detector on", "scene:", "editor: opened photo 5")) assertTrue("$part missing in\n$report", part in report)
        assertFalse(report, "FAILED" in report)
    }

    @Test fun closingWithChangesAsksFirst() {
        open(360.dp, 640.dp)
        compose.onNodeWithTag("tool-Contrast").performSemanticsAction(SemanticsActions.SetProgress) { it(25f) }
        compose.onNodeWithText("Close").performClick()
        assertFalse(closed)
        compose.onNodeWithText("Discard").performClick()
        assertTrue(closed)
    }
}
