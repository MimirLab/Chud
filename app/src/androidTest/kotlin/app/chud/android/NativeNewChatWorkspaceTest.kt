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
class NativeNewChatWorkspaceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val database = "new-chat-ui-fixture-${UUID.randomUUID()}.db"
    private val context get() = compose.activity
    private val account = "a".repeat(64)
    private val model = ProviderModel("work-fixture", "GPT-6.1 Sol", null, workMode = true)
    private fun project(n: Int) = ProviderProject("g-p-" + n.toString(16).padStart(32, '0'), "Synthetic folder $n")
    private open inner class Feed : ProjectFixtureFeed() {
        var creates = 0
        override suspend fun models(scope: String) = listOf(model)
        override suspend fun projects(scope: String, cursor: String?) = ProviderCursorPage((1..6).map(::project), null)
        override suspend fun projectDetails(scope: String, id: String): ProviderProjectDetails {
            if (id == project(1).id) throw ProviderReadFailure(423)
            return ProviderProjectDetails(project((1..9).first { project(it).id == id }), "global", true, true, true)
        }
        override suspend fun plugins(scope: String, cursor: String?) = ProviderCursorPage(listOf(
            ProviderPlugin("synthetic-on", "Synthetic Library", "Books and references", true, "ENABLED", false),
            ProviderPlugin("synthetic-off", "Synthetic Research", "Research sources", true, "ENABLED", false),
            ProviderPlugin("local-only", "Desktop tools", null, true, "ENABLED", true)), null)
        override suspend fun createProject(intent: ProjectCreateIntent, grant: suspend () -> Boolean): ProjectCreateResult {
            assertTrue(grant()); creates++; return ProjectCreateResult(project(9))
        }
    }
    private fun show(feed: Feed): () -> NativeWorkspaceState {
        lateinit var state: NativeWorkspaceState
        runBlocking { ComposerDraftStore(context, "$database.composer").choose(ComposerAddress(account), ComposerModelChoice(model.id, model.title)) }
        compose.setContent {
            val jobs = rememberCoroutineScope()
            state = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(Unit) { state.refresh() }
            ChudTheme() { NativeWorkspaceScreen(state, BranchDraftStore(context, database), {}, { error("Unexpected browser") },
                composerStore = remember { ComposerDraftStore(context, "$database.composer") }, turnDatabase = "$database.turns") }
        }
        compose.waitUntil(7_000) { state.modelCatalogue != null }
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription("Choose project") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        return { state }
    }
    private fun awaitText(text: String) = compose.waitUntil(7_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun ready(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val node = compose.onNode(matcher)
        compose.waitUntil(7_000) {
            runCatching { node.assertIsDisplayed().assertIsEnabled(); true }.getOrDefault(false)
        }
        return node
    }


    @Test fun projectSearchClearPluginSelectionAndFilesPreserveTheDraftAndModel() {
        show(Feed())
        compose.onNodeWithTag("home_composer").performTextInput("Keep the entire draft")
        ready(hasContentDescription("Choose project")).performClick()
        awaitText("Locked")
        compose.onNode(hasText("Synthetic folder 1") and hasAnyAncestor(hasTestTag("new_chat_project_list"))).assertIsNotEnabled()
        compose.onNodeWithTag("new_chat_project_search").assertIsDisplayed()
        compose.onNodeWithTag("new_chat_project_search").performTextInput("folder 6")
        ready(hasText("Synthetic folder 6") and hasAnyAncestor(hasTestTag("new_chat_project_list"))).performClick()
        compose.onNodeWithTag("home_composer").assertTextContains("Keep the entire draft")
        compose.waitUntil(7_000) {
            runCatching { compose.onNodeWithContentDescription("Project: Synthetic folder 6").assertIsDisplayed(); true }.getOrDefault(false)
        }
        compose.onNodeWithContentDescription("Project: Synthetic folder 6").assertIsDisplayed()
        ready(hasContentDescription("Choose plugins")).performClick()
        awaitText("Synthetic Research")
        ready(hasText("Synthetic Research") and isToggleable()).performClick()
        ready(hasText("Done")).performClick()
        ready(hasContentDescription("Choose new-chat files")).performClick()
        ready(hasText("Add from library")).assertIsDisplayed()
        ready(hasText("Device files")).assertIsDisplayed()
        ready(hasText("Done")).performClick()
        ready(hasContentDescription("Project: Synthetic folder 6")).performClick()
        ready(hasTestTag("new_chat_no_project")).performClick()
        ready(hasContentDescription("Choose project"))
        val saved = runBlocking { ComposerDraftStore(context, "$database.composer").read(ComposerAddress(account)) }
        assertNull(saved.context.project)
        assertEquals(listOf("synthetic-off"), saved.context.disabledPluginIds)
        assertEquals(model.id, saved.choice?.model)
        compose.onNodeWithTag("home_composer").assertTextContains("Keep the entire draft")
        capture("new-chat-controls")
    }

    @Test fun creationReadsTheExactReceiptBeforeOfferingToUseIt() {
        val feed = Feed()
        show(feed)
        compose.onNodeWithTag("home_composer").performTextInput("Draft during project creation")
        ready(hasContentDescription("Choose project")).performClick()
        ready(hasText("New project")).performClick()
        compose.onNodeWithTag("new_project_name").performTextInput("Synthetic folder 9")
        ready(hasText("Create")).performClick()
        awaitText("Use project")
        ready(hasText("Use project")).performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithContentDescription("Project: Synthetic folder 9").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("home_composer").assertTextContains("Draft during project creation")
        assertEquals(1, feed.creates)
        val saved = runBlocking { ComposerDraftStore(context, "$database.composer").read(ComposerAddress(account)) }
        assertEquals(project(9), saved.context.project)
        assertEquals(ProjectCreatePhase.RESOLVED, runBlocking { ProjectCreateJournal(context, "$database.turns.projects").read(account)?.phase })
    }

    @Test fun aLostCreationResponseReopensForReadOnlyReviewWithoutAnotherPost() {
        val feed = object : Feed() {
            override suspend fun createProject(intent: ProjectCreateIntent, grant: suspend () -> Boolean): ProjectCreateResult {
                assertTrue(grant()); creates++; throw ProviderReadFailure(0)
            }
        }
        show(feed)
        ready(hasContentDescription("Choose project")).performClick()
        ready(hasText("New project")).performClick()
        compose.onNodeWithTag("new_project_name").performTextInput("Synthetic unknown result")
        ready(hasText("Create")).performClick()
        awaitText("Check projects")
        ready(hasText("Close")).performClick()
        ready(hasContentDescription("Choose project")).performClick()
        ready(hasText("New project")).performClick()
        compose.onNodeWithText("Check projects").assertIsDisplayed()
        compose.onAllNodesWithText("Create", substring = false).assertCountEquals(0)
        assertEquals(1, feed.creates)
    }

    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        File(context.cacheDir, "chud-fixture-$name.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @After fun clean() {
        listOf(database, "$database.turns", "$database.turns.steering").forEach(context::deleteDatabase)
        listOf("$database.composer", "$database.turns.projects").forEach { File(context.noBackupFilesDir, it).deleteRecursively() }
    }
}
