package app.chud.android

import android.content.Context
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.*
import app.chud.core.provider.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class WorkspacePanelControlTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefix = "panel-control-fixture-${UUID.randomUUID()}"
    private val database = "$prefix.turns"
    private val account = "c".repeat(64)
    private val conversation = "00000000-0000-4000-8000-a00000001084"
    private var writes = 0
    private val original = TurnRequest("pending-fixture", TurnScope(ConversationKey(account, account, conversation), 1), "root", "Frozen synthetic request",
        TurnConfiguration("fixture-chat", null, false, conversation))
    private val instruction = original.copy(operationId = "instruction-fixture", parentMessageId = "waiting", configuration =
        TurnConfiguration("fixture-work", "high", true, conversation, steering = TurnSteering(conversation, "waiting", "root", "root",
            RemoteTurnIdentity(exchange = "fixture-task", chime = 1))))

    @After fun clean() {
        context.databaseList().filter { it.startsWith(prefix) }.forEach(context::deleteDatabase)
        context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.forEach { it.deleteRecursively() }
    }

    private fun show(pending: Boolean, large: Boolean = false) {
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        if (pending) {
            SqliteTurnJournal(context, database).use {
                it.activate(original.scope); it.stage(original); it.claim(original.scope, original.operationId)
                it.checkpointConversation(original.scope, original.operationId, conversation)
            }
            SqliteTurnJournal(context, "$database.steering").use { it.activate(instruction.scope); it.stage(instruction) }
        }
        val title = if (large) "Which workshop approach should we try next? ${"Keep this question readable while the controls stay reachable. ".repeat(8)}" else "Which workshop approach?"
        val options = listOf("Quick pass", "Detailed check") + if (large) (1..8).map { "Alternative $it with a longer explanation for the workshop" } else emptyList()
        val request = JSONObject().put("item_id", "question-fixture").put("questions", org.json.JSONArray()
            .put(JSONObject().put("title", title).put("options", org.json.JSONArray(options))))
        val mapping = JSONObject().put("root", JSONObject())
        val questionMessage = JSONObject().put("id", "question").put("author", JSONObject().put("role", "assistant"))
            .put("channel", "analysis").put("metadata", JSONObject().put("working_turn_id", "fixture-work")
                .put("requested_model_slug", "fixture-chat").put("codex_request_user_input_async", request))
        mapping.put("question", JSONObject().put("parent", "root").put("message", questionMessage))
        val replyMessage = JSONObject().put("id", "waiting").put("author", JSONObject().put("role", "assistant"))
            .put("content", "Plenty of room for the reply.").put("end_turn", true)
        mapping.put("waiting", JSONObject().put("parent", "question").put("message", replyMessage))
        val payload = JSONObject().put("conversation_id", conversation).put("title", "Panel workshop")
            .put("current_node", "waiting").put("is_temporary_chat", false).put("mapping", mapping)
        val graph = ProviderResponse.parse(JSONObject().put("scope", account).put("payload", payload).toString()).thread(conversation)
        val feed = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(conversation, "Panel workshop")), null)
            override suspend fun models(scope: String) = listOf(ProviderModel("fixture-chat", "Fixture Chat", null),
                ProviderModel("fixture-work", "Fixture Work", null, listOf(ProviderThinkingEffort("high", "High", null)), "high", true))
            override suspend fun thread(id: String, scope: String) = graph
            override suspend fun streamStatus(id: String, scope: String) = ProviderStreamStatus.COMPLETE
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd { writes++; error("No send expected") }
            override suspend fun steer(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd { writes++; error("No instruction expected") }
        }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.4f else 1f)) {
                val jobs = rememberCoroutineScope()
                val workspace = remember { NativeWorkspaceState(feed, jobs) }
                LaunchedEffect(Unit) { workspace.refresh() }
                ChudTheme { NativeWorkspaceScreen(workspace, BranchDraftStore(context, "$prefix.drafts"), {}, { false },
                    composerStore = remember { ComposerDraftStore(context, "$prefix.composer") }, turnDatabase = database) }
            }
        }
        compose.waitUntil(7_000) { compose.onAllNodes(hasText("Panel workshop") and hasAnyAncestor(hasTestTag("workspace_landing"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Panel workshop") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("reply_composer").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        File(compose.activity.cacheDir, "chud-fixture-panel-$name.png").outputStream().use {
            val layer = when {
                compose.onAllNodesWithTag("question_panel").fetchSemanticsNodes().isNotEmpty() -> compose.onNodeWithTag("question_panel")
                compose.onAllNodesWithTag("workspace_activity_panel").fetchSemanticsNodes().isNotEmpty() -> compose.onNodeWithTag("workspace_activity_panel")
                else -> compose.onNodeWithTag("workspace_surface")
            }
            layer.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun reopenQuestion() {
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithTag("reopen_questions").performClick()
    }

    @Test fun questionsAndMultiplePendingOperationsStayOutOfTheWayAndReopenWithoutLosingState() {
        show(pending = true)
        compose.onNodeWithTag("question_panel").assertDoesNotExist()
        compose.onNodeWithTag("workspace_activity_panel").assertDoesNotExist()
        compose.onNodeWithTag("native_turn_status").assertDoesNotExist()
        compose.onNodeWithText("Plenty of room for the reply.").assertIsDisplayed()
        compose.onNodeWithTag("reply_composer").assertIsDisplayed().performTextInput("Keep composing here")
        compose.onNodeWithTag("reply_composer").performTextInputSelection(TextRange(5, 12))
        compose.runOnUiThread { compose.activity.window.insetsController?.hide(android.view.WindowInsets.Type.ime()) }
        val root = compose.onNodeWithTag("workspace_surface").fetchSemanticsNode().boundsInRoot
        val header = compose.onNodeWithTag("workspace_title").fetchSemanticsNode().boundsInRoot
        assertTrue("Notices must not push the header down", header.top < root.height * .15f)
        compose.onNodeWithTag("composer_send_status").assertTextContains("Review the pending instruction in Activity.")
        capture("collapsed")
        compose.onNodeWithContentDescription("Open activity").performClick()
        compose.onNodeWithText("Check response").assertIsDisplayed()
        compose.onNodeWithText("Send saved instruction").assertIsDisplayed()
        val panel = compose.onNodeWithTag("workspace_activity_panel").fetchSemanticsNode().boundsInRoot
        assertTrue("Activity is bounded", panel.height <= root.height * .78f)
        capture("activity")
        compose.onNodeWithContentDescription("Close Activity").performClick()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep composing here")
        assertEquals(TextRange(5, 12), compose.onNodeWithTag("reply_composer").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.TextSelectionRange])
        compose.onNodeWithContentDescription("Hide question prompt").performClick()
        compose.onNodeWithTag("native_questions").assertDoesNotExist()
        reopenQuestion()
        compose.onNodeWithText("Quick pass").performClick()
        capture("question")
        compose.onNodeWithContentDescription("Close ChatGPT’s question").performClick()
        compose.onNodeWithTag("native_questions").assertDoesNotExist()
        reopenQuestion()
        compose.onNodeWithText("Quick pass").assertIsSelected()
        compose.onNodeWithText("Review Activity").performScrollTo().performClick()
        compose.onNodeWithTag("question_panel").assertDoesNotExist()
        compose.onNodeWithTag("workspace_activity_panel").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close Activity").performClick()
        reopenQuestion()
        compose.onNodeWithText("Quick pass").assertIsSelected()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("question_panel").assertDoesNotExist()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep composing here")
        compose.onNodeWithContentDescription("Open activity").performClick()
        compose.onNodeWithText("Send saved instruction").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close Activity").performClick()
        SqliteTurnJournal(context, database).use { assertEquals(original, it.unfinished(account)?.request); assertEquals(TurnState.ACCEPTANCE_UNKNOWN, it.unfinished(account)?.state) }
        SqliteTurnJournal(context, "$database.steering").use { assertEquals(instruction, it.unfinished(account)?.request); assertEquals(TurnState.READY, it.unfinished(account)?.state) }
        assertEquals(0, writes)
    }

    @Test fun longQuestionAtLargeTypeScrollsInsideItsPanelAndKeepsCloseAndSendReachable() {
        show(pending = false, large = true)
        val root = compose.onNodeWithTag("workspace_surface").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("Answer ChatGPT’s question").performClick()
        compose.onNodeWithText("Quick pass").performScrollTo().performClick()
        compose.onNodeWithTag("send_question_answers").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("Close ChatGPT’s question").assertIsDisplayed()
        val panel = compose.onNodeWithTag("question_panel").fetchSemanticsNode().boundsInRoot
        assertTrue(panel.height <= root.height * .78f)
        compose.onNodeWithText("Write an answer").performScrollTo().performClick()
        compose.onNodeWithTag("question_answer").performScrollTo().performTextReplacement("A saved answer for this visit")
        compose.onNodeWithTag("send_question_answers").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close ChatGPT’s question").assertIsDisplayed()
        capture("large-keyboard")
        compose.onNodeWithContentDescription("Close ChatGPT’s question").performClick()
        compose.onNodeWithTag("reply_composer").assertIsDisplayed()
        reopenQuestion()
        compose.onNodeWithTag("question_answer").performScrollTo().assertTextContains("A saved answer for this visit")
        compose.onNodeWithContentDescription("Close ChatGPT’s question").performClick()
        assertEquals(0, writes)
    }

    @Test fun closingAPanelCannotRestoreOlderTextOrSelectionOverLaterInput() {
        val field = TextFieldState("Original draft")
        compose.setContent {
            var open by remember { mutableStateOf(false) }
            ChudTheme { NativeComposerExpansionHost {
                Column {
                    HomePromptBar(field) {}
                    TextButton(onClick = { open = true }) { Text("Open panel") }
                }
                if (open) WorkspacePanel("Test panel", { open = false }, "test_panel") { Text("Controls") }
            } }
        }
        compose.onNodeWithTag("home_composer").performTextInputSelection(TextRange(0, 8))
        compose.onNodeWithText("Open panel").performClick()
        compose.runOnIdle { field.setTextAndPlaceCursorAtEnd("Later dictation stays here") }
        compose.onNodeWithContentDescription("Close Test panel").performClick()
        compose.onNodeWithTag("home_composer").assertTextContains("Later dictation stays here")
        compose.runOnIdle { assertEquals(TextRange(field.text.length), field.selection) }
    }
}
