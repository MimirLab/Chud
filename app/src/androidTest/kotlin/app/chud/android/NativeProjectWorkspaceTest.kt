package app.chud.android

import android.content.Context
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
class NativeProjectWorkspaceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val database = "native-project-fixture-${UUID.randomUUID()}.db"
    private val context get() = compose.activity
    private fun project(n: Int) = ProviderProject("g-p-" + n.toString(16).padStart(32, '0'), "Synthetic folder $n")
    private fun chat(n: Int, title: String) = ProviderConversation("00000000-0000-0000-0000-" + n.toString().padStart(12, '0'), title)
    private fun show(feed: ConversationFeed, cache: ProjectCache? = null): () -> NativeWorkspaceState {
        lateinit var workspace: NativeWorkspaceState
        compose.setContent {
            val jobs = rememberCoroutineScope()
            workspace = remember { NativeWorkspaceState(feed, jobs, cache) }
            LaunchedEffect(Unit) { workspace.refresh() }
            ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(context, database), {}, { error("No browser in this fixture") },
                composerStore = remember { ComposerDraftStore(context, "$database.composer") }, turnDatabase = "$database.turns") }
        }
        return { workspace }
    }
    private fun until(test: () -> Boolean) = compose.waitUntil(7_000, test)

    @Test fun nativeShellAndEditableDraftAppearBeforeHistoryOrSessionAndTypingSurvivesVerification() {
        val release = CompletableDeferred<Unit>()
        val cacheReads = mutableListOf<String>()
        val cache = object : ProjectCache {
            override suspend fun load(scope: String): CachedProjects? { cacheReads += scope; return null }
            override suspend fun save(scope: String, value: CachedProjects) {}
        }
        val feed = object : ProjectFixtureFeed() {
            override suspend fun list(offset: Int, scope: String?): ProviderConversationPage { release.await(); return super.list(offset, scope) }
        }
        val workspace = show(feed, cache)
        compose.onNodeWithText("Wot’s the plan?").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open history").assertIsDisplayed()
        compose.onNodeWithTag("home_composer").assertIsDisplayed()
        capture("startup-shell")
        compose.onNodeWithTag("home_composer").performTextInput("Typed before the session check completes")
        compose.onNodeWithContentDescription("Send message").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Open composer actions").assertIsNotEnabled()
        compose.runOnIdle { assertNull(workspace().accountScope); assertTrue(cacheReads.isEmpty()) }
        compose.runOnIdle { release.complete(Unit) }
        until { workspace().accountScope == feed.account }
        compose.onNodeWithTag("home_composer").assertTextContains("Typed before the session check completes")
        compose.onNodeWithTag("home_composer").assertIsFocused().performTextInput(" and continued after verification")
        compose.onNodeWithTag("home_composer").assertTextContains("Typed before the session check completes and continued after verification")
        until { compose.onAllNodes(hasContentDescription("Open composer actions") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf(feed.account), cacheReads) }
    }

    @Test fun cachedFoldersAndEachExpandedPageRemainWhileSilentRefreshKeepsTheReaderAndDraft() {
        val rootGate = CompletableDeferred<Unit>()
        val childGate = CompletableDeferred<Unit>()
        val reader = chat(20, "Reader to keep")
        val cachedChat = chat(1, "Cached project chat")
        val saved = CachedProjects(ProjectSnapshot((1..6).map(::project), null, 2, setOf("old-root-second")),
            mapOf(project(1).id to ProjectSnapshot(listOf(cachedChat, chat(2, "Another cached project chat")), "old-third", 2, setOf("old-second"))))
        val cache = object : ProjectCache {
            override suspend fun load(scope: String) = saved
            override suspend fun save(scope: String, value: CachedProjects) {}
        }
        val childCalls = mutableListOf<String?>()
        val feed = object : ProjectFixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(reader), null)
            override suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject> {
                rootGate.await()
                return if (cursor == null) ProviderCursorPage((1..4).map(::project), "fresh-root-second") else ProviderCursorPage((5..7).map(::project), null)
            }
            override suspend fun projectThreads(id: String, scope: String, cursor: String?): ProviderCursorPage<ProviderConversation> {
                childCalls += cursor
                childGate.await()
                return if (cursor == null) ProviderCursorPage(listOf(chat(1, "Fresh project chat")), "fresh-second") else ProviderCursorPage(listOf(chat(2, "Second fresh project chat")), null)
            }
            override suspend fun thread(id: String, scope: String) = ProviderResponse.parse("""{"scope":"$account","payload":{"conversation_id":"$id","title":"Reader to keep","current_node":"answer","mapping":{"prompt":{"parent":null,"message":{"author":{"role":"user"},"content":"Synthetic question"}},"answer":{"parent":"prompt","message":{"author":{"role":"assistant"},"content":"Stable native reader"}}}}}""").thread(id)
        }
        val workspace = show(feed, cache)
        until { workspace().projectDirectory.projects.snapshot.loaded }
        compose.onNode(hasText("Reader to keep") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        until { compose.onAllNodesWithText("Stable native reader").fetchSemanticsNodes().isNotEmpty() }
        until { compose.onAllNodes(hasTestTag("reply_composer") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").performTextInput("Keep this draft while projects refresh")
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithTag("history_list").performScrollToNode(hasText("Synthetic folder 6"))
        compose.onNodeWithText("Synthetic folder 6").assertIsDisplayed()
        compose.onNodeWithTag("history_list").performScrollToNode(hasText("Synthetic folder 1"))
        compose.onNodeWithText("Synthetic folder 1").performClick()
        compose.onNodeWithText("Cached project chat").assertIsDisplayed()
        compose.onNodeWithText("Synthetic folder 1").performClick()
        compose.onNodeWithText("Synthetic folder 1").performClick()
        compose.onNodeWithText("Cached project chat").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf<String?>(null), childCalls); assertEquals(reader.id, workspace().selected?.id) }
        capture("cached-project-drawer")
        compose.onNodeWithContentDescription("Close history").performClick()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep this draft while projects refresh")
        compose.runOnIdle { rootGate.complete(Unit); childGate.complete(Unit) }
        until { !workspace().projectDirectory.projects.refreshing && !workspace().projectDirectory.chats(project(1).id).refreshing }
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep this draft while projects refresh")
        compose.onNodeWithText("Stable native reader").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(null, "fresh-second"), childCalls); assertEquals(7, workspace().projects.size) }
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Fresh project chat").assertIsDisplayed()
        compose.onNodeWithText("Second fresh project chat").assertIsDisplayed()
        compose.onNodeWithTag("history_list").performScrollToNode(hasText("Synthetic folder 7"))
        compose.onNodeWithText("Synthetic folder 7").assertIsDisplayed()
    }

    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        val pixels = compose.onRoot().captureToImage().asAndroidBitmap()
        File(context.cacheDir, "chud-fixture-$name.png").outputStream().use { check(pixels.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
    @After fun clean() {
        listOf(database, "$database.turns", "$database.turns.steering").forEach(context::deleteDatabase)
        File(context.noBackupFilesDir, "$database.composer").deleteRecursively()
    }
}
