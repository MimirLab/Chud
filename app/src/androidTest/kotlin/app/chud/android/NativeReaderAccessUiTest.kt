package app.chud.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Rule
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class NativeReaderAccessUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val fixture = "reader-access-ui-${UUID.randomUUID()}"

    @After fun cleanOnlyThisFixture() {
        val context = compose.activity
        for (name in listOf(fixture, "$fixture.turns", "$fixture.turns.steering", "$fixture.turns.regenerations"))
            context.deleteDatabase(name)
        for (name in listOf("$fixture.composer", "$fixture.turns.projects", "$fixture.turns.sources", "$fixture.turns.shares"))
            File(context.noBackupFilesDir, name).deleteRecursively()
        context.deleteSharedPreferences("$fixture.appearance")
    }

    @Test fun accessDenialRemovesReplyControlsAndRetryRestoresTheIndependentDraft() {
        val id = "00000000-0000-4000-8000-000000000071"
        var denied = false
        val feed = object : ProjectFixtureFeed() {
            override suspend fun thread(id: String, scope: String): ProviderThread {
                if (denied) throw ProviderReadFailure(403)
                return ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id",
                    "title":"Synthetic access fixture","current_node":"answer","mapping":{
                    "prompt":{"message":{"id":"prompt","author":{"role":"user"},"content":"Synthetic access question"}},
                    "answer":{"parent":"prompt","message":{"id":"answer","author":{"role":"assistant"},
                    "content":"Reply visible only with current access","status":"finished_successfully","end_turn":true}}}}}""").thread(id)
            }
        }
        lateinit var workspace: NativeWorkspaceState
        compose.setContent {
            val jobs = rememberCoroutineScope()
            workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) {
                workspace.refresh()
                while (workspace.accountScope == null) kotlinx.coroutines.delay(5)
                workspace.open(ProviderConversation(id, "Synthetic access fixture"))
            }
            ChudTheme {
                NativeWorkspaceScreen(workspace, remember { BranchDraftStore(compose.activity, fixture) }, {},
                    { error("Unexpected external link") },
                    composerStore = remember { ComposerDraftStore(compose.activity, "$fixture.composer") },
                    appearance = remember { AppearancePreferences(compose.activity, "$fixture.appearance") },
                    turnDatabase = "$fixture.turns")
            }
        }
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("reply_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").performTextInput("Keep this independent draft")
        compose.onNodeWithText("Reply visible only with current access").assertIsDisplayed()
        repeat(2) {
            compose.onNodeWithContentDescription("Copy reply").performClick()
            compose.onNodeWithContentDescription("Copy reply").assertIsEnabled()
        }
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(android.content.ClipboardManager::class.java)
            org.junit.Assert.assertEquals("Reply visible only with current access", clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
        compose.runOnIdle { denied = true; workspace.reloadThread() }
        compose.waitUntil(7_000) { compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reply visible only with current access").assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy reply").assertDoesNotExist()
        compose.onNodeWithTag("reply_composer").assertDoesNotExist()
        compose.runOnIdle { denied = false }
        compose.onNodeWithText("Retry").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("reply_composer").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reply visible only with current access").assertIsDisplayed()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep this independent draft")
    }
}
