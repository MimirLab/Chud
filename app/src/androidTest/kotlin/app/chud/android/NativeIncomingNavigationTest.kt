package app.chud.android

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import app.chud.core.*
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeIncomingNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val database = "incoming-ui-fixture-${UUID.randomUUID()}.db"
    private val context get() = compose.activity
    private val first = "00000000-0000-4000-8000-000000000001"
    private val second = "00000000-0000-4000-8000-000000000002"
    private val alternate = "00000000-0000-4000-8000-000000000003"
    private val project = "g-p-" + "1".repeat(32)
    private inner class Feed : ProjectFixtureFeed() {
        var signedIn = false
        val requested = mutableListOf<String>()
        override suspend fun list(offset: Int, scope: String?): ProviderConversationPage {
            if (!signedIn) throw ProviderReadFailure(401)
            return ProviderConversationPage(account, emptyList(), null)
        }
        override suspend fun thread(id: String, scope: String): ProviderThread {
            requested += id
            return ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","gizmo_id":"$project","title":"Synthetic incoming thread","current_node":"main","mapping":{
              "prompt":{"parent":null,"message":{"id":"00000000-0000-4000-8000-000000000004","author":{"role":"user"},"content":"Synthetic question"}},
              "main":{"parent":"prompt","message":{"id":"00000000-0000-4000-8000-000000000005","author":{"role":"assistant"},"content":"Current native reply $id","status":"finished_successfully","end_turn":true}},
              "alternate":{"parent":"prompt","message":{"id":"$alternate","author":{"role":"assistant"},"content":"Exact linked native reply $id","status":"finished_successfully","end_turn":true}}
            }}}""").thread(id)
        }
    }
    private fun show(feed: Feed, inbox: IncomingChatGptLinks): NativeWorkspaceState {
        lateinit var workspace: NativeWorkspaceState
        compose.setContent {
            val jobs = rememberCoroutineScope(); workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) { workspace.refresh() }
            HandleIncomingChatGptLinks(inbox, workspace)
            ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(context, database),
                { feed.signedIn = true; workspace.refresh() }, { error("Unexpected browser") },
                composerStore = remember { ComposerDraftStore(context, "$database.composer") }, turnDatabase = "$database.turns") }
        }
        return workspace
    }
    private fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    @Test fun aColdBrowserDeliveryWaitsForSignInAndWarmDeliveriesKeepTheExactNativeTarget() {
        val feed = Feed(); val inbox = IncomingChatGptLinks()
        inbox.accept(Intent(Intent.ACTION_VIEW, Uri.parse("http://chat.openai.com/g/$project/c/$first#message-$alternate")))
        val workspace = show(feed, inbox)
        await("Connect ChatGPT")
        compose.onNodeWithTag("home_composer").performTextInput("Keep the home draft")
        compose.onNodeWithText("Continue with ChatGPT").performClick()
        await("Exact linked native reply $first")
        assertEquals(ChatGptLink.Conversation(first, alternate, project), workspace.selected?.link)
        compose.onNodeWithContentDescription("Chat home").performClick()
        compose.onNodeWithTag("home_composer").assertTextContains("Keep the home draft")
        compose.runOnUiThread { inbox.accept(Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/c/$second#message-$alternate"))) }
        await("Exact linked native reply $second")
        assertEquals(second, workspace.selected?.id); assertEquals(setOf(first, second), feed.requested.toSet())
    }

    @Test fun unavailableAndForeignViewDestinationsStayInChudWithoutReadingATarget() {
        val feed = Feed().apply { signedIn = true }; val inbox = IncomingChatGptLinks(); val workspace = show(feed, inbox)
        compose.waitUntil(10_000) { workspace.accountScope != null }
        compose.runOnUiThread { inbox.accept(Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/unsupported/synthetic"))) }
        await("Chud doesn’t support this ChatGPT destination yet.")
        compose.onNodeWithText("Close").performClick()
        compose.runOnUiThread { inbox.accept(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.test/foreign"))) }
        await("This link isn’t a supported web address.")
        assertTrue(feed.requested.isEmpty()); assertNull(workspace.selected)
    }
    @After fun cleanup() {
        listOf(database, "$database.turns", "$database.turns.steering", "$database.turns.regenerations").forEach(context::deleteDatabase)
        listOf("$database.composer", "$database.turns.sources", "$database.turns.projects", "$database.turns.shares").forEach { File(context.noBackupFilesDir, it).deleteRecursively() }
    }
}
