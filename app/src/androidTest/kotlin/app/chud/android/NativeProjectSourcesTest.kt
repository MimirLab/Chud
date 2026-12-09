package app.chud.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeProjectSourcesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val database = "source-ui-fixture-${UUID.randomUUID()}.db"
    private val context get() = compose.activity
    private val id = "00000000-0000-0000-0000-000000000001"
    private val project = "g-p-" + "1".repeat(32)
    private val model = ProviderModel("source-fixture", "Synthetic model", null)
    private val source = ProviderProjectSource("source-1", id, "reply-source", "Synthetic saved reply")
    private open inner class Feed : ProjectFixtureFeed() {
        var rows = emptyList<ProviderProjectSource>(); var writes = 0
        override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(id, "Project source fixture")), null)
        override suspend fun models(scope: String) = listOf(model)
        override suspend fun thread(id: String, scope: String) = ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","gizmo_id":"$project","title":"Project source fixture","current_node":"reply","mapping":{
          "root":{"parent":null},"reply":{"parent":"root","message":{"id":"reply-source","author":{"role":"assistant"},"content":"Keep this useful project answer.","end_turn":true,"metadata":{"can_save":true}}}}}}""").thread(id)
        override suspend fun projectSources(scope: String, project: String, cursor: String?) = ProviderCursorPage(rows, null)
        override suspend fun changeProjectSource(intent: ProjectSourceIntent, grant: suspend () -> Boolean): ProjectSourceMutationResult {
            check(grant()); writes++; rows = if (intent.remove == null) listOf(source) else emptyList()
            return ProjectSourceMutationResult(if (intent.remove == null) source else null, false, true)
        }
    }
    private fun show(feed: Feed) {
        runBlocking {
            val store = ComposerDraftStore(context, "$database.composer")
            val address = ComposerAddress(feed.account, id, "reply")
            store.choose(address, ComposerModelChoice(model.id, model.title))
            store.stageLibraryFile(address, ProviderLibraryFile("synthetic-library", "file-fixture", "Keep this file.txt", "text/plain"))
        }
        compose.setContent {
            val jobs = rememberCoroutineScope(); val workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) { workspace.refresh() }
            ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(context, database), {}, { error("Unexpected browser") },
                composerStore = remember { ComposerDraftStore(context, "$database.composer") }, turnDatabase = "$database.turns") }
        }
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Project source fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Project source fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription("Add to project sources") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("reply_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }
    @Test fun directAddRemoveConfirmsTheEffectAndPreservesDraftModelAndStagedFiles() {
        val feed = Feed(); show(feed)
        compose.onNodeWithTag("reply_composer").performTextInput("Keep my independent draft")
        compose.onNodeWithContentDescription("Add to project sources").performClick()
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription("Remove from project sources") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep my independent draft")
        assertEquals(1, feed.writes)
        capture()
        compose.onNodeWithContentDescription("Remove from project sources").performClick()
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription("Add to project sources") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, feed.writes)
        val saved = runBlocking { ComposerDraftStore(context, "$database.composer").read(ComposerAddress(feed.account, id, "reply")) }
        assertEquals(model.id, saved.choice?.model); assertEquals("Keep this file.txt", saved.attachments.single().name)
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep my independent draft")
        compose.onAllNodesWithText("Reply details", substring = false).assertCountEquals(0)
    }
    @Test fun aLostAcknowledgementOffersAReadOnlyCheckBesideTheExactReply() {
        val feed = object : Feed() {
            override suspend fun changeProjectSource(intent: ProjectSourceIntent, grant: suspend () -> Boolean): ProjectSourceMutationResult {
                check(grant()); writes++; rows = listOf(source); throw ProviderReadFailure(0)
            }
        }
        show(feed)
        compose.onNodeWithContentDescription("Add to project sources").performClick()
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription("Check project source change") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Check project source change").performClick()
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription("Remove from project sources") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, feed.writes)
    }
    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun capture() {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        compose.runOnUiThread { compose.activity.window.insetsController?.hide(android.view.WindowInsets.Type.ime()) }
        compose.waitUntil(8_000) { compose.runOnUiThread {
            compose.activity.window.decorView.rootWindowInsets?.let { !it.isVisible(android.view.WindowInsets.Type.ime()) && it.getInsets(android.view.WindowInsets.Type.ime()).bottom == 0 } == true
        } }
        compose.waitForIdle()
        File(context.cacheDir, "chud-fixture-project-source-actions.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @After fun clean() {
        listOf(database, "$database.turns", "$database.turns.steering").forEach(context::deleteDatabase)
        listOf("$database.composer", "$database.turns.sources", "$database.turns.projects").forEach { File(context.noBackupFilesDir, it).deleteRecursively() }
    }
}
