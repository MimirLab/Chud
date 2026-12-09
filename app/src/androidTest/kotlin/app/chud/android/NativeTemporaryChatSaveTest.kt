package app.chud.android

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.ProviderConversation
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativeTemporaryChatSaveTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "native-temporary-save-${UUID.randomUUID()}"
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @After fun clean() {
        jobs.cancel(); context.deleteDatabase("$name.db")
        File(context.noBackupFilesDir, "$name.composer").deleteRecursively()
        File(context.noBackupFilesDir, "$name.db.temporary-save").deleteRecursively()
    }
    @Test fun readerOffersNativeSaveAndPreservesTheOriginalDraftWhenOpeningTheReturnedChat() {
        val feed = TemporarySaveFixtureFeed()
        lateinit var workspace: NativeWorkspaceState
        compose.runOnIdle { workspace = NativeWorkspaceState(feed, jobs); workspace.refresh() }
        compose.waitUntil(5_000) { workspace.accountScope != null }
        compose.runOnIdle { workspace.open(ProviderConversation(feed.sourceId, "Synthetic temporary chat")) }
        compose.waitUntil(5_000) { workspace.thread != null }
        compose.setContent { ChudTheme { NativeWorkspaceScreen(workspace, BranchDraftStore(context, "$name.db"), {}, { false },
            composerStore = ComposerDraftStore(context, "$name.composer"), turnDatabase = "$name.db") } }
        compose.onNodeWithTag("reply_composer").performTextInput("Keep this independent draft.")
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithText("Save temporary chat").performClick()
        compose.onNodeWithText("Save chat").assertIsEnabled().performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Open saved chat").fetchSemanticsNodes().size == 1 }
        assertEquals(1, feed.writes.size)
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true")
            File(compose.activity.cacheDir, "chud-fixture-temporary-save.png").outputStream().use {
                compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        compose.onNodeWithText("Open saved chat").performClick()
        compose.waitUntil(5_000) { workspace.selected?.id == feed.savedId }
        compose.runOnIdle { workspace.open(ProviderConversation(feed.sourceId, "Synthetic temporary chat")) }
        compose.waitUntil(5_000) { workspace.thread?.id == feed.sourceId }
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep this independent draft.")
        assertEquals(1, feed.writes.size)
    }
    @Test fun receivedChatCanBeReviewedWithoutPretendingItWasConfirmed() {
        val feed = TemporarySaveFixtureFeed().apply { wrongSavedBody = true }
        lateinit var workspace: NativeWorkspaceState
        compose.runOnIdle { workspace = NativeWorkspaceState(feed, jobs); workspace.refresh() }
        compose.waitUntil(5_000) { workspace.accountScope != null }
        compose.runOnIdle { workspace.open(ProviderConversation(feed.sourceId, "Synthetic temporary chat")) }
        compose.waitUntil(5_000) { workspace.thread != null }
        compose.setContent { ChudTheme { NativeWorkspaceScreen(workspace, BranchDraftStore(context, "$name.db"), {}, { false },
            composerStore = ComposerDraftStore(context, "$name.composer"), turnDatabase = "$name.db") } }
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithText("Save temporary chat").performClick()
        compose.onNodeWithText("Save chat").assertIsEnabled().performClick()
        compose.waitUntil(8_000) { compose.onAllNodesWithText("Review returned chat").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Finish review").assertIsNotEnabled()
        compose.onNodeWithText("Open saved chat").assertDoesNotExist()
        compose.onNodeWithText("Review returned chat").performScrollTo().performClick()
        compose.waitUntil(5_000) { workspace.thread?.id == feed.savedId }
        compose.onNodeWithContentDescription("Open activity").performClick()
        compose.onNodeWithText("Review chat save").performClick()
        compose.onNode(hasText("I reviewed the result", substring = true) and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("Finish review").assertIsEnabled().performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Review chat save").fetchSemanticsNodes().isEmpty() }
        assertEquals(1, feed.writes.size)
        runBlocking { assertEquals(TemporaryChatSavePhase.REVIEWED,
            TemporaryChatSaveJournal(context, "$name.db.temporary-save").read(feed.account)?.phase) }
    }
}
