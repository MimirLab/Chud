package app.chud.android

import android.graphics.Bitmap
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.ProviderConversationPage
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeConversationDeletionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val name = "native-chat-deletion-fixture-${UUID.randomUUID()}"
    private val context get() = compose.activity
    private val feed = object : DeleteFixtureFeed() {
        override suspend fun archived(offset: Int, scope: String) = ProviderConversationPage(account, if (present) listOf(chat) else emptyList(), null)
    }
    private lateinit var workspace: NativeWorkspaceState
    private fun await(text: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun preview() {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        compose.waitForIdle()
        val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        File(context.cacheDir, "chud-fixture-chat-delete.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun start() {
        compose.setContent {
            val jobs = rememberCoroutineScope()
            workspace = remember { NativeWorkspaceState(feed, jobs) }
            LaunchedEffect(workspace) { workspace.refresh() }
            ChudTheme { NativeWorkspaceScreen(workspace, BranchDraftStore(context, "$name.db"), {}, { false },
                composerStore = remember { ComposerDraftStore(context, "$name.composer") }, turnDatabase = "$name.turns") }
        }
        await("Wot’s the plan?")
        compose.onNodeWithTag("home_composer").performTextInput("Keep my unrelated Home draft")
    }
    @Test fun readerConfirmationCanCancelThenDeleteWithoutErasingTheHomeDraft() {
        start(); compose.runOnUiThread { workspace.open(feed.chat) }; await(feed.chat.title!!)
        compose.onNodeWithContentDescription("Reading tools").performClick(); compose.onNodeWithText("Delete chat").performClick()
        await("Delete chat?"); assertTrue(feed.writes.isEmpty())
        compose.onNodeWithText("Cancel").performClick(); compose.onNodeWithText("Delete chat?").assertDoesNotExist(); assertTrue(feed.writes.isEmpty())
        compose.onNodeWithContentDescription("Reading tools").performClick(); compose.onNodeWithText("Delete chat").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("confirm_chat_deletion") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        preview(); compose.onNodeWithTag("confirm_chat_deletion").performClick(); await("Wot’s the plan?")
        assertEquals(1, feed.writes.size); compose.onNodeWithTag("home_composer").assertTextContains("Keep my unrelated Home draft")
    }
    @Test fun historyLongPressDeletesWithoutOpeningTheConversation() {
        start(); compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNode(hasTestTag("native_conversation_row") and hasAnyAncestor(hasTestTag("history_drawer"))).performTouchInput { longClick() }
        await("Delete chat?"); assertNull(workspace.thread); assertTrue(feed.writes.isEmpty())
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("confirm_chat_deletion") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("confirm_chat_deletion").performClick()
        compose.waitUntil(10_000) { feed.writes.size == 1 && workspace.conversations.isEmpty() }
        compose.onNodeWithTag("home_composer").assertTextContains("Keep my unrelated Home draft")
    }
    @Test fun archivedDeletionIsNativeAndRefreshesTheArchivedList() {
        start(); compose.runOnUiThread { workspace.showSettings(ChatGptSettingsPage.ARCHIVED_CHATS) }
        await(feed.chat.title!!)
        compose.onNodeWithContentDescription("Delete ${feed.chat.title}").performClick(); await("Delete chat?")
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("confirm_chat_deletion") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("confirm_chat_deletion").performClick()
        compose.waitUntil(10_000) { feed.writes.size == 1 && compose.onAllNodesWithText("Delete chat?").fetchSemanticsNodes().isEmpty() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(feed.chat.title!!).fetchSemanticsNodes().isEmpty() }
        assertEquals(ChatGptSettingsPage.ARCHIVED_CHATS, workspace.settingsPage)
    }
    @Test fun largeFontConfirmationKeepsTheFileChoiceAndDeleteButtonReadable() {
        compose.runOnUiThread {
            val configuration = Configuration(context.resources.configuration).apply { fontScale = 1.8f }
            val scaled = ContextThemeWrapper(context, context.theme).apply { applyOverrideConfiguration(configuration) }
            val view = ComposeView(scaled)
            context.setContentView(view)
            view.setContent {
                val jobs = rememberCoroutineScope()
                val workspace = remember { NativeWorkspaceState(feed, jobs) }
                val session = remember { ConversationDeleteSession(workspace, jobs, ConversationDeleteJournal(context, "$name.turns.deletions")) { _, _, _ -> } }
                LaunchedEffect(workspace) { workspace.refresh() }
                LaunchedEffect(workspace.accountScope, workspace.workspaceGeneration) { session.bind(workspace.accountScope, workspace.workspaceGeneration) }
                LaunchedEffect(session.ready, session.busy) {
                    if (session.ready && !session.busy && session.target == null) workspace.deleteTarget(feed.chat)?.let(session::open)
                }
                ChudTheme { ConversationDeleteDialog(session) }
            }
        }
        await("Delete chat?")
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("confirm_chat_deletion") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Delete chat?").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1.8f, layouts.single().layoutInput.density.fontScale, 0.01f)
        compose.onNodeWithText("Also delete files uploaded or created in this chat").assertIsDisplayed()
        compose.onNodeWithTag("confirm_chat_deletion").assertIsDisplayed().assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f))
        assertTrue(feed.writes.isEmpty())
    }
    @After fun cleanup() {
        File(context.noBackupFilesDir, "$name.composer").deleteRecursively()
        File(context.noBackupFilesDir, "$name.turns.deletions").deleteRecursively()
        listOf("$name.db", "$name.turns", "$name.turns.steering", "$name.turns.regenerations").forEach(context::deleteDatabase)
    }
}
