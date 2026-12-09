package app.chud.android

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import app.chud.core.ConversationMessage
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativeWritingEditorTest {
    @Test fun rawEmailDisplaysAndCopiesItsHeadersThenPreservesThemWhenSavingTheBody() {
        val headers = app.chud.core.WritingEmailHeaders("Original subject", "initial@example.test", null, null)
        val feed = install(WritingFixtureFeed().apply { rawEmail = true; emailHeaders = headers; body = "Original" })
        compose.onNodeWithText("Original subject").assertIsDisplayed()
        compose.onNodeWithText("initial@example.test").assertIsDisplayed()
        compose.onNodeWithContentDescription("Copy document").performClick()
        compose.runOnIdle {
            val manager = context.getSystemService(android.content.ClipboardManager::class.java)
            val copied = manager.primaryClip?.getItemAt(0)?.coerceToText(context).toString()
            assertEquals("To: initial@example.test\nSubject: Original subject\n\nOriginal", copied)
        }
        compose.onNodeWithText("Edit document").performClick()
        compose.onNodeWithText("Headers are read-only").assertIsDisplayed()
        compose.onNodeWithText("Show email headers").assertIsDisplayed()
        compose.onNodeWithTag("writing_editor").performTextReplacement("Edited email body")
        compose.onNode(hasText("Save") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { !saves.busy && saves.pending == null && saves.completion != null }
        compose.runOnIdle {
            assertEquals("Edited email body", feed.body); assertEquals(headers, feed.emailHeaders)
            assertEquals(writingEmailDigest(headers), feed.writes.single().emailHeadersDigest)
        }
        compose.onNodeWithText("All changes saved").assertIsDisplayed()
    }
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val directory = "writing-editor-fixture-${UUID.randomUUID()}"
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var saves: WritingSaveSession
    private var message by mutableStateOf<ConversationMessage?>(null)
    private var closed by mutableStateOf(false)
    @After fun dispose() { jobs.cancel(); File(context.noBackupFilesDir, directory).deleteRecursively() }
    private fun install(feed: WritingFixtureFeed = WritingFixtureFeed(), fontScale: Float = 1f): WritingFixtureFeed {
        lateinit var workspace: NativeWorkspaceState
        compose.runOnIdle { workspace = NativeWorkspaceState(feed, jobs); workspace.refresh() }
        compose.waitUntil(5_000) { workspace.accountScope == feed.account }
        compose.runOnIdle { saves = WritingSaveSession(workspace, jobs, WritingSaveJournal(context, directory)); saves.bind(feed.account, workspace.workspaceGeneration) }
        compose.waitUntil(5_000) { saves.ready && !saves.busy }
        message = runBlocking { feed.thread(feed.conversation, feed.account).visibleMessages().single() }
        val content: @Composable () -> Unit = { ChudTheme {
            val current = requireNotNull(message); val block = current.blocks.single(); val document = block.documents.single()
            if (!closed) NativeWritingDocument(block, document, { error("No synthetic navigation") }, { closed = true },
                libraryTarget = current.writingLibraryTarget(feed.conversation, "reply", document),
                loadLibrary = { target, known -> feed.writingLibrary(feed.account, target, known) },
                loadHistory = { target, cursor -> feed.writingLibraryHistory(feed.account, target, cursor) },
                loadHistorical = { target, cursor, version -> feed.writingLibraryHistorical(feed.account, target, cursor, version) },
                saveTarget = current.writingSaveTarget(feed.conversation, "reply", document), saves = saves)
        } }
        if (fontScale == 1f) compose.setContent(content)
        else compose.runOnUiThread {
            val activity = compose.activity
            activity.enableEdgeToEdge()
            activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val configuration = android.content.res.Configuration(activity.resources.configuration).apply { this.fontScale = fontScale }
            val scaled = android.view.ContextThemeWrapper(activity, activity.theme).apply { applyOverrideConfiguration(configuration) }
            activity.setContentView(ComposeView(scaled).apply { setContent(content) })
        }
        return feed
    }
    @Test fun nativeFormattingUndoRedoAndPreviewKeepTheSameDraft() {
        install(); compose.onNodeWithText("Edit document").performClick()
        val field = compose.onNodeWithTag("writing_editor")
        field.performTextReplacement("Workshop 🛠 draft"); field.performTextInputSelection(TextRange(0, 8))
        compose.onNodeWithText("Bold").performClick()
        field.assertTextEquals("**Workshop** 🛠 draft")
        compose.onNodeWithText("Undo").performClick(); field.assertTextEquals("Workshop 🛠 draft")
        compose.onNodeWithText("Redo").performClick(); field.assertTextEquals("**Workshop** 🛠 draft")
        compose.onNodeWithText("Preview").performClick()
        compose.onNodeWithTag("writing_editor").assertDoesNotExist()
        compose.onNodeWithText("Workshop 🛠 draft").assertIsDisplayed()
        compose.onNode(hasText("Edit") and hasClickAction()).performClick()
        compose.onNodeWithTag("writing_editor").assertTextEquals("**Workshop** 🛠 draft")
        compose.onNode(hasText("Done") and hasClickAction()).performClick()
        compose.onNodeWithText("Keep editing?").assertIsDisplayed()
        compose.onNode(hasText("Keep editing") and hasClickAction()).performClick()
        compose.onNodeWithTag("writing_editor").assertTextEquals("**Workshop** 🛠 draft")
    }
    @Test fun savingASnapshotDoesNotDiscardTypingThatArrivesWhileItIsInFlight() {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = install(WritingFixtureFeed().apply { beforePermission = { entered.complete(Unit); release.await() } })
        compose.onNodeWithText("Edit document").performClick()
        val field = compose.onNodeWithTag("writing_editor")
        field.performTextReplacement("Submitted document")
        compose.onNode(hasText("Save") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { entered.isCompleted }
        field.performTextReplacement("Submitted document with later typing")
        release.complete(Unit)
        compose.waitUntil(5_000) { saves.completion != null && !saves.busy }
        field.assertTextEquals("Submitted document with later typing")
        compose.onNodeWithText("Unsaved changes").assertIsDisplayed()
        compose.onNode(hasText("Save") and hasClickAction()).assertIsEnabled()
        assertEquals("Submitted document", feed.body); assertEquals(1, feed.writes.size)
        compose.onNodeWithContentDescription("Copy document").performClick()
        compose.runOnIdle { assertEquals("Submitted document with later typing", context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()) }
    }
    @Test fun aRemoteEditPreservesTheDraftAndRequiresExplicitReplacement() {
        val feed = install(); compose.onNodeWithText("Edit document").performClick()
        val field = compose.onNodeWithTag("writing_editor"); field.performTextReplacement("My local draft")
        feed.body = "# Remote revision\n\nAnother device’s text."
        val updated = runBlocking { feed.thread(feed.conversation, feed.account).visibleMessages().single() }
        compose.runOnIdle { message = updated }
        field.assertTextEquals("My local draft")
        compose.onNode(hasText("Save") and hasClickAction()).assertIsNotEnabled()
        compose.onNodeWithText("Review current").performClick()
        compose.onNodeWithText("Keep draft").performClick(); field.assertTextEquals("My local draft")
        compose.onNodeWithText("Review current").performClick(); compose.onNode(hasText("Use current") and hasClickAction()).performClick()
        field.assertTextEquals(feed.body); compose.onNodeWithText("All changes saved").assertIsDisplayed(); assertTrue(feed.writes.isEmpty())
    }
    @Test fun libraryEditingUsesTheLoadedFileVersionAndKeepsTheOriginalMessagePreviewSeparate() {
        val feed = install(WritingFixtureFeed().apply { library = true })
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Current synthetic Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit document").performClick()
        val field = compose.onNodeWithTag("writing_editor"); field.assertTextEquals(feed.libraryBody)
        field.performTextReplacement("Edited current Library document")
        compose.onNode(hasText("Save") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { saves.completion != null && !saves.busy }
        field.assertTextEquals("Edited current Library document")
        compose.onNodeWithText("All changes saved").assertIsDisplayed()
        assertEquals(WritingLibraryVersion("file-before", 2), feed.writes.single().base.version)
        assertEquals("# Workshop notes\n\nSynthetic document.", feed.body)
        compose.onNodeWithContentDescription("Refresh document").performClick()
        compose.waitForIdle(); field.assertTextEquals("Edited current Library document")
        compose.onNodeWithText("All changes saved").assertIsDisplayed()
    }
    @Test fun browsingAndCopyingAnOldVersionPreservesTheCurrentUnsavedDraft() {
        var pages = 0; var reads = 0
        val old = WritingLibraryVersion("file-old", 1)
        val feed = object : WritingFixtureFeed() {
            init { library = true }
            override suspend fun writingLibraryHistory(scope: String, target: WritingLibraryTarget, cursor: String?): WritingLibraryHistory {
                pages++
                return WritingLibraryHistory(listOf(WritingLibraryRevision(if (cursor == null) libraryVersion else old, cursor == null)), if (cursor == null) "older" else null)
            }
            override suspend fun writingLibraryHistorical(scope: String, target: WritingLibraryTarget, cursor: String?, version: WritingLibraryVersion): WritingLibraryHistorical {
                assertEquals("older", cursor); assertEquals(old, version); reads++
                return WritingLibraryHistorical(version, "# Earlier document\n\nHistorical synthetic text.")
            }
        }
        install(feed)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Current synthetic Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit document").performClick()
        compose.onNodeWithTag("writing_editor").performTextReplacement("My independent unsaved revision")
        compose.onNodeWithText("Version history").performClick()
        compose.onNodeWithTag("writing_history").assertIsDisplayed()
        compose.onNodeWithText("Older versions").performClick()
        compose.onNodeWithText("Version 1").performClick()
        compose.onNodeWithText("Historical synthetic text.").assertIsDisplayed()
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        compose.onNodeWithText("Historical synthetic text.").assertIsDisplayed()
        compose.onNodeWithText("Saved version · Read only").assertIsDisplayed()
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") {
            File(compose.activity.cacheDir, "chud-fixture-writing-history.png").outputStream().use {
                compose.onNodeWithTag("writing_history_document").captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.onNodeWithText("Edit document").assertDoesNotExist()
        compose.onNode(hasContentDescription("Copy document") and hasAnyAncestor(hasTestTag("writing_history_document"))).performClick()
        val clipboard = compose.activity.getSystemService(android.content.ClipboardManager::class.java)
        compose.runOnIdle { assertEquals("# Earlier document\n\nHistorical synthetic text.", clipboard.primaryClip!!.getItemAt(0).text.toString()) }
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("fixture-picker") == "external") {
            val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            val automation = instrumentation.uiAutomation
            fun fixtureWindowFocused(): Boolean {
                var focused = false
                compose.runOnUiThread { focused = android.view.inspector.WindowInspector.getGlobalWindowViews().any { it.hasWindowFocus() } }
                return focused
            }
            compose.waitUntil(7_000) { fixtureWindowFocused() }
            compose.onNode(hasContentDescription("Download document") and hasAnyAncestor(hasTestTag("writing_history_document"))).performClick()
            compose.waitUntil(7_000) { automation.rootInActiveWindow?.packageName?.toString() == "com.android.documentsui" }
            // Host ADB drives only this explicitly signalled synthetic picker. No filename/tree dump.
            instrumentation.sendStatus(2, android.os.Bundle().apply { putString("fixture_picker", "ready") })
            compose.waitUntil(7_000) { fixtureWindowFocused() }
            compose.onNodeWithText("Historical synthetic text.").assertIsDisplayed()
            compose.onNode(hasContentDescription("Download document") and hasAnyAncestor(hasTestTag("writing_history_document"))).assertIsEnabled()
        }
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("writing_history_document"))).performClick()
        compose.onNodeWithText("Newest versions").performClick()
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("writing_history"))).performClick()
        compose.onNodeWithTag("writing_editor").assertTextEquals("My independent unsaved revision")
        compose.onNodeWithText("Save").assertIsEnabled()
        compose.runOnIdle { assertEquals(3, pages); assertEquals(1, reads); assertEquals("# Library document\n\nCurrent synthetic Library text.", feed.libraryBody) }
    }
    @Test fun restoringAConfirmedVersionRefreshesTheReaderAndPreservesUnsavedTextAndUndo() {
        val feed = install(WritingRestoreFixtureFeed()) as WritingRestoreFixtureFeed
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Current synthetic Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit document").performClick()
        compose.onNodeWithTag("writing_editor").performTextReplacement("Keep my independent unsaved edits")
        compose.onNodeWithText("Version history").performClick()
        compose.onNodeWithText("Version 1").performClick()
        compose.onNodeWithText("Restore this version").performClick()
        compose.onNodeWithText("Replace current version 2 with this saved version? Unsaved edits remain in your editor.").assertIsDisplayed()
        compose.onNodeWithText("Keep current").performClick()
        compose.runOnIdle { assertTrue(feed.restores.isEmpty()) }
        compose.onNodeWithText("Restore this version").performClick()
        compose.onNode(hasText("Restore version") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("writing_history").fetchSemanticsNodes().isEmpty() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("The current document changed. Your draft is preserved.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("writing_editor").assertTextEquals("Keep my independent unsaved edits")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithTag("writing_editor").assertTextEquals("# Library document\n\nCurrent synthetic Library text.")
        compose.onNodeWithText("Redo").performClick()
        compose.onNodeWithTag("writing_editor").assertTextEquals("Keep my independent unsaved edits")
        compose.runOnIdle { assertEquals(1, feed.restores.size); assertEquals(feed.historical.content, feed.libraryBody); assertTrue(feed.writes.isEmpty()) }
    }
    @Test fun aRestoreConflictKeepsHistoryOpenAndRefreshesItsConfirmationBaseOnlyOnRequest() {
        val feed = install(WritingRestoreFixtureFeed()) as WritingRestoreFixtureFeed
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Current synthetic Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Version history").performClick(); compose.onNodeWithText("Version 1").performClick()
        feed.afterPermission = { feed.libraryVersion = WritingLibraryVersion("file-other-device", 3); feed.libraryBody = "Other device document" }
        compose.onNodeWithText("Restore this version").performClick()
        compose.onNode(hasText("Restore version") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("The document changed. Refresh its current version before trying again.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("writing_history_document").assertIsDisplayed()
        compose.onNodeWithText("Refresh current").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Current saved version 3").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Restore this version").performClick()
        compose.onNodeWithText("Replace current version 3 with this saved version? Unsaved edits remain in your editor.").assertIsDisplayed()
        compose.onNodeWithText("Keep current").performClick()
        compose.runOnIdle { assertEquals(1, feed.restores.size); assertEquals("Other device document", feed.libraryBody) }
    }
    @Test fun anUncertainRestoreCanOnlyCheckAndReturnsToTheCurrentReaderWithoutReplay() {
        val feed = install(WritingRestoreFixtureFeed().apply { loseResponse = true }) as WritingRestoreFixtureFeed
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Current synthetic Library text.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Version history").performClick(); compose.onNodeWithText("Version 1").performClick()
        compose.onNodeWithText("Restore this version").performClick()
        compose.onNode(hasText("Restore version") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Check Restore") and hasAnyAncestor(hasTestTag("writing_history_document"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Restore this version").assertIsNotEnabled()
        compose.onNode(hasText("Check Restore") and hasAnyAncestor(hasTestTag("writing_history_document"))).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("writing_history").fetchSemanticsNodes().isEmpty() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Restorable synthetic text.").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(1, feed.restores.size); assertEquals(1, feed.observationReads) }
    }
    @Test fun largeTextEditingKeepsSaveAndDoneVisibleAboveTheActualKeyboard() {
        install(fontScale = 1.4f)
        compose.onNodeWithText("Edit document").performClick()
        val field = compose.onNodeWithTag("writing_editor")
        field.performClick(); field.performTextReplacement((1..12).joinToString("\n") { "Synthetic paragraph $it. 🛠" })
        var imeHeight = 0
        compose.waitUntil(10_000) {
            compose.runOnUiThread {
                imeHeight = android.view.inspector.WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() }
                    .mapNotNull { it.rootWindowInsets }.filter { it.isVisible(android.view.WindowInsets.Type.ime()) }
                    .maxOfOrNull { it.getInsets(android.view.WindowInsets.Type.ime()).bottom } ?: 0
            }
            imeHeight > 0
        }
        field.assertIsFocused()
        val done = compose.onNode(hasText("Done") and hasClickAction()); done.assertIsDisplayed()
        val save = compose.onNode(hasText("Save") and hasClickAction()); save.assertIsDisplayed().assertIsEnabled()
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        done.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1.4f, layouts.single().layoutInput.density.fontScale, .01f)
        val keyboardTop = compose.activity.resources.displayMetrics.heightPixels - imeHeight
        assertTrue(save.fetchSemanticsNode().boundsInRoot.bottom <= keyboardTop + 2)
        assertTrue(done.fetchSemanticsNode().boundsInRoot.bottom <= keyboardTop + 2)
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") {
            File(compose.activity.cacheDir, "chud-fixture-writing-editor.png").outputStream().use {
                compose.onNodeWithTag("writing_document").captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}
