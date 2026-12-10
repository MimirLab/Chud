package app.chud.android

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeExpandedComposerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val database = "expanded-ui-fixture-${UUID.randomUUID()}.db"
    private val context get() = compose.activity
    private val store get() = ComposerDraftStore(context, "$database.composer")
    private val longText = (1..25).joinToString("\n") { "Paragraph $it: preserve this draft 🛠️ and its exact selection." }

    @Before fun windowMatchesTheNativeActivity() {
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun ready(matcher: SemanticsMatcher) = compose.waitUntil(10_000) {
        compose.onAllNodes(matcher and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }
    private fun close() {
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("expanded_composer"))).performClick()
        compose.onAllNodesWithTag("expanded_composer").assertCountEquals(0)
    }
    private fun selection(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
    private fun back() { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); compose.waitForIdle() }

    @kotlin.OptIn(ExperimentalFoundationApi::class)
    @Test fun theSameEditorKeepsSelectionUndoAndRunningControlsAcrossRepeatedExpansion() {
        val field = TextFieldState(longText)
        val gate = CompletableDeferred<Unit>()
        val starts = AtomicInteger(); val cancelled = AtomicInteger(); val completed = AtomicInteger(); val disposed = AtomicInteger()
        compose.setContent { ChudTheme() { NativeComposerExpansionHost {
            HomePromptBar(field) {
                LaunchedEffect(Unit) {
                    starts.incrementAndGet()
                    try { gate.await(); completed.incrementAndGet() }
                    catch (failure: CancellationException) { cancelled.incrementAndGet(); throw failure }
                }
                DisposableEffect(Unit) { onDispose { disposed.incrementAndGet() } }
                Text("Synthetic in-flight composer control")
            }
        } } }
        compose.onNodeWithTag("home_composer").performTextInputSelection(TextRange(5, 19))
        compose.onNodeWithContentDescription("Expand message").performClick()
        ready(hasTestTag("expanded_composer")); compose.onAllNodesWithTag("home_composer").assertCountEquals(1)
        assertEquals(TextRange(5, 19), selection("home_composer"))
        compose.runOnUiThread { field.undoState.clearHistory() }
        compose.onNodeWithTag("home_composer").performTextInput("changed in full screen")
        val edited = field.text.toString(); val cursor = field.selection
        assertNotEquals(longText, edited)
        close(); assertEquals(edited, field.text.toString()); assertEquals(cursor, selection("home_composer"))
        compose.runOnUiThread { assertTrue(field.undoState.canUndo); field.undoState.undo() }
        compose.onNodeWithTag("home_composer").assertTextContains(longText)
        compose.onNodeWithContentDescription("Expand message").performClick(); ready(hasTestTag("expanded_composer"))
        gate.complete(Unit); compose.waitUntil(5_000) { completed.get() == 1 }
        close(); assertEquals(1, starts.get()); assertEquals(0, cancelled.get()); assertEquals(0, disposed.get())
    }

    @kotlin.OptIn(ExperimentalLayoutApi::class)
    @Test fun aLongEditorUsesTheScreenAndKeepsSendAboveTheVisibleKeyboardAtLargeText() {
        val field = TextFieldState(longText)
        var imeVisible = false; var imeHeight = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.4f)) {
                ChudTheme() { NativeComposerExpansionHost { HomePromptBar(field, send = {}) {
                    val currentDensity = LocalDensity.current
                    val visible = WindowInsets.isImeVisible
                    val height = WindowInsets.ime.getBottom(currentDensity)
                    SideEffect { imeVisible = visible; imeHeight = height }
                    Text("Synthetic model · High")
                } } }
            }
        }
        val before = compose.onNodeWithTag("home_composer").fetchSemanticsNode().boundsInWindow.height
        compose.onNodeWithContentDescription("Expand message").performClick(); ready(hasTestTag("expanded_composer"))
        compose.onNodeWithTag("home_composer").assertIsFocused()
        compose.waitUntil(10_000) { imeVisible && imeHeight > 0 }
        val editor = compose.onNodeWithTag("home_composer").fetchSemanticsNode().boundsInWindow
        val send = compose.onNodeWithContentDescription("Send message").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        assertTrue(editor.height > before)
        assertTrue(send.bottom <= context.resources.displayMetrics.heightPixels - imeHeight + 2)
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("expanded_composer"))).assertIsDisplayed()
        capture("expanded-large-keyboard", "expanded_composer")
        close(); compose.onNodeWithTag("home_composer").assertTextContains(longText)
    }

    private fun show(feed: ProjectFixtureFeed, fontScale: Float = 1f): NativeWorkspaceState {
        lateinit var workspace: NativeWorkspaceState
        compose.setContent {
            val jobs = rememberCoroutineScope(); workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) { workspace.refresh() }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(context, database), {}, { error("Unexpected browser") },
                    composerStore = remember { store }, turnDatabase = "$database.turns") }
            }
        }
        ready(hasTestTag("home_composer")); compose.waitUntil(10_000) { workspace.modelCatalogue != null }
        return workspace
    }

    @Test fun nativeHomeKeepsModelEffortProjectPluginAndFilesWhileEditingInEitherView() {
        val feed = ProjectFixtureFeed()
        val project = ProviderProject("g-p-" + "1".repeat(32), "Synthetic project")
        val address = ComposerAddress(feed.account)
        val choice = ComposerModelChoice("fixture-model", "Fixture model", "high", "High")
        val context = ComposerNewChatContext(project, listOf("synthetic-disabled"))
        runBlocking {
            store.choose(address, choice); store.context(address, context)
            store.stageLibraryFile(address, ProviderLibraryFile("synthetic-library", "file-synthetic", "Keep this file.txt", "text/plain"))
        }
        show(feed)
        ready(hasText("Keep this file.txt")); compose.onNodeWithTag("home_composer").performTextInput(longText)
        val quickControls = compose.onNodeWithTag("new_chat_context").fetchSemanticsNode().boundsInWindow
        assertTrue(quickControls.bottom <= compose.onNodeWithTag("home_composer").fetchSemanticsNode().boundsInWindow.top)
        compose.onNodeWithTag("home_composer").performTextInputSelection(TextRange(10, 10))
        compose.onNodeWithContentDescription("Expand message").performClick(); ready(hasTestTag("expanded_composer"))
        compose.onNodeWithContentDescription("Project: Synthetic project").assertIsDisplayed()
        compose.onNodeWithTag("composer_model_choice").assertTextContains("Fixture model")
        compose.onNodeWithText("Keep this file.txt").assertIsDisplayed()
        compose.onNodeWithTag("home_composer").performTextInput("expanded ")
        val edited = compose.onNodeWithTag("home_composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        val cursor = selection("home_composer")
        capture("expanded-context", "expanded_composer")
        close(); compose.onNodeWithTag("home_composer").assertTextContains(edited); assertEquals(cursor, selection("home_composer"))
        compose.onNodeWithContentDescription("Project: Synthetic project").performClick()
        ready(hasTestTag("new_chat_project_search")); compose.onNodeWithTag("new_chat_project_search").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        val saved = runBlocking { store.read(address) }
        assertEquals(choice, saved.choice); assertEquals(context, saved.context); assertEquals("Keep this file.txt", saved.attachments.single().name)
    }

    @Test fun replyExpansionAndSentPromptReadingKeepTheSeparateDraftAndExplicitSavedSnapshot() {
        val feed = ShareFixtureFeed()
        val address = ComposerAddress(feed.account, feed.conversation, "final-node")
        val drafts = BranchDraftStore(context, database)
        runBlocking {
            drafts.save(DraftConversation(feed.account, feed.conversation), "final-node", "Saved before expansion")
            store.choose(address, ComposerModelChoice("fixture-model", "Fixture model"))
            store.stageLibraryFile(address, ProviderLibraryFile("synthetic-library", "file-synthetic", "Reply file.txt", "text/plain"))
        }
        show(feed)
        compose.onNode(hasText("Native Share fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        ready(hasTestTag("reply_composer")); compose.onNodeWithTag("reply_composer").assertTextContains("Saved before expansion")
        compose.onNodeWithTag("reply_composer").performTextReplacement(longText)
        compose.onNodeWithTag("reply_composer").performTextInputSelection(TextRange(10, 18))
        compose.onNodeWithContentDescription("Expand message").performClick(); ready(hasTestTag("expanded_composer"))
        assertEquals(TextRange(10, 18), selection("reply_composer"))
        compose.onNodeWithTag("reply_composer").performTextInput("reply change")
        val edited = compose.onNodeWithTag("reply_composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        compose.onAllNodesWithContentDescription("Save draft").assertCountEquals(0)
        assertEquals("Saved before expansion", runBlocking { drafts.read(DraftConversation(feed.account, feed.conversation), "final-node")?.text })
        close(); val cursor = selection("reply_composer")
        compose.onNodeWithContentDescription("Expand prompt").performClick(); ready(hasTestTag("expanded_prompt"))
        compose.onNode(hasText("Original question") and hasAnyAncestor(hasTestTag("expanded_prompt"))).assertIsDisplayed()
        capture("expanded-sent-prompt", "expanded_prompt")
        compose.onNode(hasText("Done") and hasAnyAncestor(hasTestTag("expanded_prompt"))).performClick()
        compose.onNodeWithTag("reply_composer").assertTextContains(edited); assertEquals(cursor, selection("reply_composer"))
        val saved = runBlocking { store.read(address) }
        assertEquals("fixture-model", saved.choice?.model); assertEquals("Reply file.txt", saved.attachments.single().name)
        assertEquals(0, feed.writes)
    }

    @Test fun doneAndBackNeverSendAndTheExpandedSendUsesTheCurrentExactDraft() {
        val field = TextFieldState("Original synthetic prompt")
        val sends = mutableListOf<String>()
        compose.setContent { ChudTheme() { NativeComposerExpansionHost { HomePromptBar(field, send = { sends += field.text.toString() }) { Text("Synthetic controls") } } } }
        compose.onNodeWithContentDescription("Expand message").performClick(); ready(hasTestTag("expanded_composer")); close()
        compose.onNodeWithContentDescription("Expand message").performClick(); ready(hasTestTag("expanded_composer"))
        // First Back hides the IME; the next closes the alternate view.
        back(); if (compose.onAllNodesWithTag("expanded_composer").fetchSemanticsNodes().isNotEmpty()) back()
        compose.onAllNodesWithTag("expanded_composer").assertCountEquals(0); assertTrue(sends.isEmpty())
        compose.onNodeWithContentDescription("Expand message").performClick(); ready(hasTestTag("expanded_composer"))
        compose.onNodeWithTag("home_composer").performTextReplacement("Exact prompt sent from expanded view")
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.onAllNodesWithTag("expanded_composer").assertCountEquals(0)
        assertEquals(listOf("Exact prompt sent from expanded view"), sends)
    }

    @Test fun aDifferentVerifiedAccountDiscardsTheOldExpandedViewAndNeverAdoptsItsText() {
        val feed = object : ProjectFixtureFeed() {
            var next = account
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(next, emptyList(), null)
        }
        val workspace = show(feed)
        compose.onNodeWithTag("home_composer").performTextInput("Keep this in its original workspace")
        compose.onNodeWithContentDescription("Expand message").performClick(); ready(hasTestTag("expanded_composer"))
        compose.runOnUiThread { feed.next = "b".repeat(64); workspace.refresh() }
        compose.waitUntil(10_000) { workspace.accountScope == feed.next }
        compose.onAllNodesWithTag("expanded_composer").assertCountEquals(0)
        compose.onNodeWithTag("home_composer").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
    }

    @Test fun theExpandedSentPromptSurvivesItsRowRecyclingAndClosesWhenLeavingTheThread() {
        val feed = object : ShareFixtureFeed() {
            var promptStatus = "in_progress"
            var revised = false
            override suspend fun thread(id: String, scope: String): ProviderThread {
                val nodes = org.json.JSONObject()
                var parent: String? = null
                for (index in 0..19) for (role in listOf("user", "assistant")) {
                    val key = "$role-$index"
                    val body = if (role == "user") "${if (revised && index == 0) "Revised" else "Synthetic"} prompt $index" else "Synthetic response $index"
                    nodes.put(key, org.json.JSONObject().put("parent", parent).put("message", org.json.JSONObject()
                        .put("id", key).put("author", org.json.JSONObject().put("role", role)).put("content", body)
                        .put("status", if (role == "user") promptStatus else "finished_successfully").put("end_turn", role == "assistant")))
                    parent = key
                }
                return ProviderResponse.parse(org.json.JSONObject().put("scope", account).put("payload", org.json.JSONObject()
                    .put("conversation_id", id).put("current_node", parent).put("mapping", nodes)).toString()).thread(id)
            }
        }
        val workspace = show(feed)
        compose.onNode(hasText("Native Share fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        ready(hasTestTag("reply_composer"))
        compose.onNodeWithTag("native_message_list").performScrollToIndex(0)
        compose.onAllNodesWithContentDescription("Expand prompt")[0].performClick(); ready(hasTestTag("expanded_prompt"))
        compose.onNode(hasText("Synthetic prompt 0") and hasAnyAncestor(hasTestTag("expanded_prompt"))).assertIsDisplayed()
        compose.onNodeWithTag("native_message_list").performScrollToIndex(39)
        compose.onNode(hasText("Synthetic prompt 0") and hasAnyAncestor(hasTestTag("expanded_prompt"))).assertIsDisplayed()
        compose.runOnUiThread { feed.promptStatus = "finished_successfully"; workspace.reloadThread() }
        compose.waitUntil(10_000) { workspace.thread?.visibleMessages()?.first()?.status == "finished_successfully" }
        compose.onNode(hasText("Synthetic prompt 0") and hasAnyAncestor(hasTestTag("expanded_prompt"))).assertIsDisplayed()
        compose.runOnUiThread { feed.revised = true; workspace.reloadThread() }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("expanded_prompt").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("native_message_list").performScrollToIndex(0)
        compose.onAllNodesWithContentDescription("Expand prompt")[0].performClick(); ready(hasTestTag("expanded_prompt"))
        compose.onNode(hasText("Revised prompt 0") and hasAnyAncestor(hasTestTag("expanded_prompt"))).assertIsDisplayed()
        compose.runOnUiThread { workspace.home() }
        ready(hasTestTag("home_composer")); compose.onAllNodesWithTag("expanded_prompt").assertCountEquals(0)
    }

    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun capture(name: String, tag: String) {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        compose.waitForIdle()
        File(context.cacheDir, "chud-fixture-$name.png").outputStream().use {
            compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @After fun cleanup() {
        listOf(database, "$database.turns", "$database.turns.steering", "$database.turns.regenerations").forEach(context::deleteDatabase)
        listOf("$database.composer", "$database.turns.sources", "$database.turns.projects", "$database.turns.shares").forEach { File(context.noBackupFilesDir, it).deleteRecursively() }
    }
}
