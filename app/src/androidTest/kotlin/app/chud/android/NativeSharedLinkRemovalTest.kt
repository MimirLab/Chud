package app.chud.android

import android.graphics.Bitmap
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.ProviderSharedLink
import app.chud.core.provider.ProviderSharedLinkPage
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativeSharedLinkRemovalTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val name = "native-shared-removal-fixture-${UUID.randomUUID()}"
    private val context get() = compose.activity
    private val feed = SharedRemovalFixtureFeed()
    private fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun preview(label: String) {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        compose.waitForIdle()
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        File(context.cacheDir, "chud-fixture-$label.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun removeConfirmsTheExactLinkAndReturnsToTheUntouchedHomeDraft() {
        lateinit var workspace: NativeWorkspaceState
        compose.setContent {
            val jobs = rememberCoroutineScope()
            workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(workspace) { workspace.refresh() }
            ChudTheme {
                NativeWorkspaceScreen(workspace, BranchDraftStore(context, "$name.db"), signIn = {}, openExternal = { false },
                    composerStore = remember { ComposerDraftStore(context, "$name.composer") }, turnDatabase = "$name.turns")
            }
        }
        await("Wot’s the plan?")
        compose.onNodeWithTag("home_composer").performTextInput("Keep this draft while managing links")
        compose.runOnUiThread { workspace.showSettings(ChatGptSettingsPage.SHARED_LINKS) }
        await(feed.link.title!!)
        preview("shared-link-controls")
        compose.onNodeWithContentDescription("Remove shared link for ${feed.link.title}").performClick()
        compose.onNodeWithTag("shared_link_removal_dialog").assertIsDisplayed()
        preview("shared-link-confirmation")
        assertTrue(feed.writes.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("shared_link_removal_dialog").assertDoesNotExist()
        assertTrue(feed.writes.isEmpty())
        compose.onNodeWithContentDescription("Remove shared link for ${feed.link.title}").performClick()
        compose.onNodeWithTag("confirm_shared_link_removal").performClick()
        await("Shared link removed.")
        assertEquals(1, feed.writes.size)
        compose.onNodeWithText(feed.link.title!!).assertDoesNotExist()
        compose.runOnUiThread { repeat(3) { workspace.backSettings() } }
        compose.onNodeWithTag("home_composer").assertTextContains("Keep this draft while managing links")
    }

    @Test fun largeFontsKeepTheConfirmationAndActionsReadable() {
        compose.runOnUiThread {
            // Dialog uses its host View's Context. A composition-only density/configuration
            // override scales the list but silently leaves the separate dialog at 1.0.
            val configuration = Configuration(context.resources.configuration).apply { fontScale = 1.8f }
            val scaledContext = ContextThemeWrapper(context, context.theme).apply { applyOverrideConfiguration(configuration) }
            val view = ComposeView(scaledContext)
            compose.activity.setContentView(view)
            view.setContent {
                val jobs = rememberCoroutineScope()
                val workspace = remember { NativeWorkspaceState(feed, jobs) }
                LaunchedEffect(workspace) { workspace.refresh() }
                ChudTheme { SharedLinkSettings(workspace, remember { SharedLinkRemovalJournal(context, name) }) }
            }
        }
        await(feed.link.title!!)
        compose.onNodeWithContentDescription("Remove shared link for ${feed.link.title}").performScrollTo().performClick()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Remove shared link?").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("the dialog must actually receive the requested font scale", 1.8f, layouts.single().layoutInput.density.fontScale, .01f)
        compose.onNodeWithTag("confirm_shared_link_removal").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        preview("shared-link-removal-large")
        assertTrue(feed.writes.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
    }

    @Test fun removingFromALoadedWindowRefreshesEveryVisiblePageWithoutSkippingLinks() {
        val rows = listOf(feed.link) + (1..29).map {
            ProviderSharedLink("00000000-0000-0000-0000-${(it + 100).toString().padStart(12, '0')}", "Synthetic link $it", null, false)
        }
        val offsets = mutableListOf<Int>()
        val paged = object : SharedRemovalFixtureFeed() {
            override suspend fun sharedLinks(scope: String, offset: Int): ProviderSharedLinkPage {
                offsets += offset
                val available = rows.filter { present || it.id != link.id }
                return ProviderSharedLinkPage(available.drop(offset).take(25), (offset + 25).takeIf { it < available.size })
            }
        }
        compose.setContent {
            val jobs = rememberCoroutineScope()
            val workspace = remember { NativeWorkspaceState(paged, jobs) }
            LaunchedEffect(workspace) { workspace.refresh() }
            ChudTheme { SharedLinkSettings(workspace, remember { SharedLinkRemovalJournal(context, name) }) }
        }
        await(feed.link.title!!)
        compose.onNodeWithTag("shared_conversation_links").performScrollToNode(hasText("More links"))
        compose.onNodeWithText("More links").performClick()
        compose.waitUntil(10_000) { offsets.contains(25) }
        compose.onNodeWithTag("shared_conversation_links").performScrollToNode(hasContentDescription("Remove shared link for ${feed.link.title}"))
        compose.onNodeWithContentDescription("Remove shared link for ${feed.link.title}").performClick()
        compose.onNodeWithTag("confirm_shared_link_removal").performClick()
        await("Shared link removed.")
        compose.waitUntil(10_000) { offsets.size >= 4 }
        compose.onNodeWithTag("shared_conversation_links").performScrollToNode(hasText("Synthetic link 29"))
        compose.onNodeWithText("Synthetic link 29").assertIsDisplayed()
        assertEquals(listOf(0, 25, 0, 25), offsets)
        assertEquals(1, paged.writes.size)
        preview("shared-link-list")
    }

    @After fun cleanup() {
        File(context.noBackupFilesDir, name).deleteRecursively()
        File(context.noBackupFilesDir, "$name.composer").deleteRecursively()
        listOf("$name.db", "$name.turns", "$name.turns.steering", "$name.turns.regenerations").forEach(context::deleteDatabase)
        // The full-workspace test uses the real settings entry with a synthetic workspace.
        val journal = SharedLinkRemovalJournal(context)
        runBlocking {
            val pending = journal.read(feed.account)
            if (pending?.intent?.id == feed.link.id && feed.writes.any { it.operation == pending.intent.operation }) journal.clear(pending.intent)
        }
    }
}
