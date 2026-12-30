package com.davoyans.rawflow

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onAllNodesWithTag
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

    @Test fun gemmaGuideAndSuggestionActionAreAvailable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val photo = Photo(id = 322, sha256 = "gemma-fixture", path = "missing", importedAt = 1, state = "Failed")
        var requested = false
        compose.setContent {
            MaterialTheme {
                PhotoViewer(photo, ThumbnailCache(context), Preferences(), GemmaStatus(modelInstalled = true), LocalLearning(context),
                    onDismiss = {}, onCancel = {}, onRequeue = { _, _ -> }, onShare = {}, onOpen = {},
                    onRemove = {}, onSuggest = { requested = true }, onGemmaCancel = {})
            }
        }
        compose.onNodeWithText("Gemma uses a built-in photography guide", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Suggest a style").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(requested) }
    }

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
        val bottom = compose.onNodeWithText("Delete").performScrollTo()
        val rootBounds = compose.onRoot().getUnclippedBoundsInRoot()
        val actionBounds = bottom.getUnclippedBoundsInRoot()
        assertTrue("Bottom action should leave at least 48 dp for system controls", rootBounds.bottom - actionBounds.bottom >= 48.dp)
    }
    @Test fun stackSelectionChoosesReferenceAndProtectsSubject() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = java.io.File.createTempFile("stack-ui", ".jpg", context.cacheDir)
        try {
            val bitmap = android.graphics.Bitmap.createBitmap(96, 64, android.graphics.Bitmap.Config.ARGB_8888)
            try { fixture.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) } }
            finally { bitmap.recycle() }
            val first = Photo(id = 41, sha256 = "first", name = "First shot", path = fixture.path, importedAt = 1, mime = "image/jpeg")
            val second = Photo(id = 42, sha256 = "second", name = "Second shot", path = fixture.path, importedAt = 2, mime = "image/jpeg")
            var submittedBase: Long? = null
            var submittedOthers: List<Long> = emptyList()
            var submittedRegion: ProtectedRegion? = null
            compose.setContent {
                MaterialTheme {
                    LibraryScreen(photos = listOf(first, second), stacks = emptyList(), prefs = Preferences(), importing = ImportStatus(),
                        cache = ThumbnailCache(context), gemma = GemmaStatus(), learning = LocalLearning(context),
                        onImport = {}, onFiles = {}, onChange = {}, onCancel = {}, onRequeue = { _, _, _ -> },
                        onCreateStack = { base, others, _, region -> submittedBase = base.id; submittedOthers = others.map { it.id }; submittedRegion = region },
                        onCancelStack = {}, onRetryStack = {}, onRemoveStack = {}, onUndoStack = {}, onRedoStack = {}, onShare = {}, onOpen = {}, onNotifications = {},
                        onResumeImports = {}, onRemove = {}, onGemmaInstall = {}, onGemmaRemove = {}, onGemmaCancel = {},
                        onGemmaSuggest = {}, onGemmaDownload = {}, onGemmaFolder = {}, onGemmaDirect = {})
                }
            }
            compose.onNodeWithText("Photo stack").performClick()
            compose.onNodeWithText("First shot").performClick()
            compose.onNodeWithText("Second shot").performClick()
            compose.onNodeWithText("Use as main").performClick()
            compose.onNodeWithText("Continue").performClick()
            compose.onNodeWithTag("stack-protect").performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithTag("stack-mask-ready").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("stack-mask-ready").performScrollTo().performTouchInput {
                swipe(start = center + Offset(-70f, -50f), end = center + Offset(70f, 50f))
            }
            compose.onNodeWithText("Merge photos").performClick()
            compose.runOnIdle {
                org.junit.Assert.assertEquals(42L, submittedBase)
                org.junit.Assert.assertEquals(listOf(41L), submittedOthers)
                org.junit.Assert.assertNotNull(submittedRegion)
            }
        } finally { fixture.delete() }
    }

    @Test fun stackUndoAndRedoKeepsTheResultInTheLibrary() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = Photo(id = 61, sha256 = "undo-base", name = "Base", path = "missing", importedAt = 1)
        compose.setContent {
            var state by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("Ready") }
            val stack = StackJob(id = 99, referenceId = 61, otherIds = "62", createdAt = 1, strength = 75, state = state, outputUri = "content://missing/99")
            MaterialTheme {
                LibraryScreen(photos = listOf(base), stacks = listOf(stack), prefs = Preferences(), importing = ImportStatus(),
                    cache = ThumbnailCache(context), gemma = GemmaStatus(), learning = LocalLearning(context),
                    onImport = {}, onFiles = {}, onChange = {}, onCancel = {}, onRequeue = { _, _, _ -> },
                    onCreateStack = { _, _, _, _ -> }, onCancelStack = {}, onRetryStack = {}, onRemoveStack = {},
                    onUndoStack = { state = "Undone" }, onRedoStack = { state = "Ready" },
                    onShare = {}, onOpen = {}, onNotifications = {}, onResumeImports = {}, onRemove = {},
                    onGemmaInstall = {}, onGemmaRemove = {}, onGemmaCancel = {}, onGemmaSuggest = {}, onGemmaDownload = {}, onGemmaFolder = {}, onGemmaDirect = {})
            }
        }
        compose.onNodeWithText("Stack 99").performClick()
        compose.onNodeWithText("Undo merge").performScrollTo().performClick()
        compose.onNodeWithText("Merge undone").assertIsDisplayed()
        compose.onNodeWithText("Redo merge").performClick()
        compose.onNodeWithText("Stack 99").assertIsDisplayed()
    }

    @Test fun groupsAreSelectedProcessedAndDeletedTogether() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val learning = LocalLearning(context)
        fun photo(id: Long, state: String) = Photo(id = id, sha256 = "batch-$id", name = "Shot $id", path = "missing", importedAt = id, state = state,
            outputUri = if (state == "Ready") "content://missing/$id" else null)
        val photos = listOf(photo(1, "Ready"), photo(2, "Ready"), photo(3, "Ready"), photo(4, "Waiting"), photo(5, "Failed"))
        learning.vote(photos[0], true); learning.vote(photos[1], false)
        var deleted: Pair<List<Long>, Boolean>? = null; var processed: List<Long>? = null
        compose.setContent {
            MaterialTheme {
                LibraryScreen(photos = photos, stacks = emptyList(), prefs = Preferences(), importing = ImportStatus(),
                    cache = ThumbnailCache(context), gemma = GemmaStatus(), learning = learning,
                    onImport = {}, onFiles = {}, onChange = {}, onCancel = {}, onRequeue = { _, _, _ -> },
                    onCreateStack = { _, _, _, _ -> }, onCancelStack = {}, onRetryStack = {}, onRemoveStack = {}, onUndoStack = {}, onRedoStack = {},
                    onShare = {}, onOpen = {}, onNotifications = {}, onResumeImports = {}, onRemove = {},
                    onGemmaInstall = {}, onGemmaRemove = {}, onGemmaCancel = {}, onGemmaSuggest = {}, onGemmaDownload = {}, onGemmaFolder = {}, onGemmaDirect = {},
                    batch = BatchActions(onProcess = { list, _, _ -> processed = list.map { it.id } }, onDelete = { list, phone -> deleted = list.map { it.id } to phone }))
            }
        }
        fun pick(group: Pick, count: Int) {
            compose.onNodeWithTag("pick-${group.name}").performScrollTo().performClick()
            compose.onNodeWithText("Selected: $count").assertIsDisplayed()
        }
        try {
            compose.onNodeWithText("Select").performClick()
            pick(Pick.All, 5); pick(Pick.Processed, 3); pick(Pick.Liked, 1); pick(Pick.Disliked, 1)
            compose.onNodeWithText("Delete").performScrollTo().performClick()
            compose.onNodeWithText("From the whole phone").performClick()
            compose.runOnIdle { org.junit.Assert.assertEquals(listOf(2L) to true, deleted) }
            // A long press starts the selection as well, in the list view too.
            val list = context.getSharedPreferences("rawflow_view", 0).getBoolean("list", false)
            compose.onNodeWithTag("view-toggle").performScrollTo().performClick()
            compose.onNodeWithTag("library-grid").performScrollToNode(androidx.compose.ui.test.hasText("Shot 1", substring = true))
            compose.onNodeWithText("Shot 1").performTouchInput { longClick() }
            compose.onNodeWithText("Selected: 1").assertIsDisplayed()
            pick(Pick.Unprocessed, 2)
            compose.onNodeWithText("Process").performClick()
            compose.onNodeWithTag("process-confirm").performClick()
            compose.runOnIdle { org.junit.Assert.assertEquals(setOf(4L, 5L), processed?.toSet()) }
            context.getSharedPreferences("rawflow_view", 0).edit().putBoolean("list", list).commit()
        } finally { learning.reset() }
    }
}
