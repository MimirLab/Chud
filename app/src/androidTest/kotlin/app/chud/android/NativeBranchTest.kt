package app.chud.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.BranchReceipt
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeBranchTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val database = "branch-ui-fixture-${UUID.randomUUID()}.db"
    private val context get() = compose.activity
    private val origin = "00000000-0000-0000-0000-000000000001"
    private val created = "00000000-0000-0000-0000-000000000002"
    private val model = ProviderModel("synthetic-model", "Synthetic model", null, listOf(ProviderThinkingEffort("high", "High", null)))
    private lateinit var workspace: NativeWorkspaceState
    private open inner class Feed : ProjectFixtureFeed() {
        var writes = 0; var saved: app.chud.core.TurnRequest? = null
        override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(origin, "Original fixture")), null)
        override suspend fun models(scope: String) = listOf(model)
        override suspend fun thread(id: String, scope: String): ProviderThread {
            val extra = if (id == created) requireNotNull(saved).let { ",\"${it.operationId}\":{\"parent\":\"reply\",\"message\":{\"id\":\"${it.operationId}\",\"author\":{\"role\":\"user\"},\"content\":\"${it.text}\"}},\"answer\":{\"parent\":\"${it.operationId}\",\"message\":{\"id\":\"answer-source\",\"author\":{\"role\":\"assistant\"},\"content\":\"New branch result.\",\"status\":\"finished_successfully\",\"end_turn\":true}}" } else ""
            return ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","title":"${if (id == origin) "Original fixture" else "Branched fixture"}","current_node":"${if (id == created) "answer" else "reply"}","mapping":{
              "root":{"parent":null},"prompt":{"parent":"root","message":{"id":"input-source","author":{"role":"user"},"content":"Keep the useful context."}},
              "reply":{"parent":"prompt","message":{"id":"reply-source","author":{"role":"assistant"},"content":"This answer can begin a new conversation.","end_turn":true}}$extra}}}""").thread(id)
        }
        override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
            observe(TurnStreamEvent.Ready); writes++; saved = request; observe(TurnStreamEvent.Dispatched); observe(TurnStreamEvent.Input(created)); return TurnStreamEnd(true, "done")
        }

    }
    private fun show(feed: Feed) {
        runBlocking { ComposerDraftStore(context, "$database.composer").apply {
            val address = ComposerAddress(feed.account, origin, "reply")
            choose(address, ComposerModelChoice(model.id, model.title, "high", "High"))
            stageLibraryFile(address, ProviderLibraryFile("synthetic-library", "file-fixture", "Keep file.txt", "text/plain"))
        } }
        compose.setContent {
            val jobs = rememberCoroutineScope(); workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) { workspace.refresh() }
            ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(context, database), {}, { error("Unexpected browser") },
                composerStore = remember { ComposerDraftStore(context, "$database.composer") }, turnDatabase = "$database.turns") }
        }
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Original fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Original fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        ready("Branch in new chat")
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("reply_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun ready(label: String) = compose.waitUntil(7_000) { compose.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    @Test fun directBranchOpensBlankNativeComposerAndBackRestoresTextCursorModelAndFiles() {
        val feed = Feed(); show(feed)
        compose.onNodeWithTag("reply_composer").performTextInput("Keep my independent draft")
        compose.onNodeWithTag("reply_composer").performTextInputSelection(TextRange(5, 5))
        compose.onNodeWithText("Branch in new chat").performClick()
        compose.waitUntil(7_000) { compose.runOnUiThread { workspace.branchDraft?.id != null && workspace.selected?.id == workspace.branchDraft?.id } }
        compose.onNodeWithTag("reply_composer").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        assertEquals(0, feed.writes)
        capture()
        val store = ComposerDraftStore(context, "$database.composer")
        val copied = runBlocking { store.read(ComposerAddress(feed.account, requireNotNull(workspace.branchDraft).id, "reply")) }
        assertEquals(model.id, copied.choice?.model); assertEquals("high", copied.choice?.effort); assertTrue(copied.attachments.isEmpty())
        compose.runOnIdle { workspace.back() }
        compose.waitUntil(7_000) { compose.runOnUiThread { workspace.thread?.id == origin } }
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep my independent draft")
        assertEquals(TextRange(5, 5), compose.onNodeWithTag("reply_composer").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        val original = runBlocking { store.read(ComposerAddress(feed.account, origin, "reply")) }
        assertEquals("Keep file.txt", original.attachments.single().name); assertEquals(copied.choice, original.choice)
    }
    @Test fun leavingTheBranchDraftReturnsToTheOriginalConversationWithoutAnySubmission() {
        val feed = Feed(); show(feed)
        compose.onNodeWithText("Branch in new chat").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithContentDescription("Open activity").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Open activity").performClick(); ready("Discard branch draft")
        compose.onNodeWithText("Discard branch draft").performClick()
        compose.waitUntil(7_000) { compose.runOnUiThread { workspace.thread?.id == origin && workspace.branchDraft == null } }
        assertEquals(0, feed.writes)
    }
    @Test fun theBranchComposerArrowCreatesTheNewChatAndKeepsItsCopiedContext() {
        val feed = Feed(); show(feed)
        compose.onNodeWithText("Branch in new chat").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithContentDescription("Open activity").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Open activity").performClick(); ready("Discard branch draft")
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("reply_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").performTextInput("A native branch follow up")
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("New branch result.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, feed.writes); assertNull(feed.saved?.configuration?.conversationId)
        assertEquals(origin, feed.saved?.configuration?.branchTarget?.reply?.conversation)
        assertTrue(compose.runOnUiThread { workspace.thread?.visibleMessages()?.any { message ->
            message.blocks.any { it.displayText == "This answer can begin a new conversation." } } == true })
    }
    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun capture() {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        compose.runOnUiThread { compose.activity.window.insetsController?.hide(android.view.WindowInsets.Type.ime()) }
        compose.waitUntil(8_000) { compose.runOnUiThread { compose.activity.window.decorView.rootWindowInsets?.let {
            !it.isVisible(android.view.WindowInsets.Type.ime()) && it.getInsets(android.view.WindowInsets.Type.ime()).bottom == 0 } == true } }
        compose.waitForIdle()
        File(context.cacheDir, "chud-fixture-branch-actions.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @After fun clean() {
        listOf(database, "$database.turns", "$database.turns.steering").forEach(context::deleteDatabase)
        listOf("$database.composer", "$database.turns.sources", "$database.turns.projects", "$database.turns.branches").forEach { File(context.noBackupFilesDir, it).deleteRecursively() }
    }
}
