package app.chud.android

import android.content.Context
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.graphics.asAndroidBitmap
import app.chud.core.*
import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class NativeSteeringTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = "steering-fixture-${UUID.randomUUID()}.db"
    private val directory = "$database.composer"
    private val account = "d".repeat(64)
    private val conversation = "00000000-0000-4000-8000-a00000001003"
    private val anchor = "00000000-0000-4000-8000-a00000001000"
    private val model = ProviderModel("fixture-work", "Fixture Work", null,
        listOf(ProviderThinkingEffort("high", "High", null)), "high", true)

    @After fun cleanup() {
        context.deleteDatabase(database)
        context.deleteDatabase("$database.steering")
        context.deleteDatabase("$database.audio")
        File(context.noBackupFilesDir, directory).deleteRecursively()
        context.deleteSharedPreferences("$database.appearance")
        context.deleteSharedPreferences("$database.positions")
    }

    private fun message(id: String, role: String, text: String, chime: Int? = null, terminal: Boolean = false) = JSONObject()
        .put("id", id).put("author", JSONObject().put("role", role)).put("content", JSONObject().put("content_type", "text").put("parts", org.json.JSONArray(listOf(text))))
        .put("end_turn", terminal).put("metadata", JSONObject().also { if (chime != null) it.put("chime_version", chime).put("turn_exchange_id", "fixture-exchange") })

    private fun graph(original: TurnRequest?, instruction: TurnRequest? = null, finished: Boolean = false, streamOnly: Boolean = false, longHistory: Boolean = false): ProviderThread {
        val oldText = "Previous synthetic prompt" + if (longHistory) "\n\n" + (1..35).joinToString("\n\n") { "Older synthetic reading context paragraph $it." } else ""
        val mapping = JSONObject().put("old-user", JSONObject().put("message", message("old-user", "user", oldText)))
            .put("old-answer", JSONObject().put("parent", "old-user").put("message", message("old-answer", "assistant", "Previous synthetic answer", terminal = true)))
        var head = "old-answer"
        if (original != null) {
            val input = message(original.operationId, "user", original.text, 1)
            if (streamOnly) input.getJSONObject("metadata").remove("chime_version").also { input.getJSONObject("metadata").put("turn_id", "fixture-task") }
            mapping.put(original.operationId, JSONObject().put("parent", original.parentMessageId).put("message", input))
                .put(anchor, JSONObject().put("parent", original.operationId).put("message", message(anchor, "assistant", "Hidden synthetic progress").put("channel", "analysis")))
            head = anchor
        }
        if (instruction != null) {
            mapping.put(instruction.operationId, JSONObject().put("parent", instruction.parentMessageId)
                .put("message", message(instruction.operationId, "user", instruction.text, 1)))
            head = instruction.operationId
        }
        if (finished) {
            mapping.put("final-reply", JSONObject().put("parent", head).put("message", message("final-reply", "assistant", "The revised task completed", 1, true)))
            head = "final-reply"
        }
        return ProviderResponse.parse(JSONObject().put("scope", account).put("payload", JSONObject().put("conversation_id", conversation)
            .put("conversation_origin", "tpp").put("current_node", head).put("mapping", mapping)).toString()).thread(conversation)
    }

    @Test @OptIn(UnstableApi::class)
    fun instructionKeepsTheOriginalStreamAndLaterTypingUntilIndependentInputReadback() {
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val original = AtomicReference<TurnRequest?>()
        val instruction = AtomicReference<TurnRequest?>()
        val saved = AtomicReference<TurnRequest?>()
        val finished = AtomicInteger(0)
        val sends = AtomicInteger(0)
        val steers = AtomicInteger(0)
        val stops = AtomicInteger(0)
        val dispatched = CompletableDeferred<Unit>()
        val allowReceipt = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val store = ComposerDraftStore(context, directory)
        runBlocking { store.choose(ComposerAddress(account, conversation, "old-answer"), ComposerModelChoice(model.id, model.title, "high", "High")) }
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(conversation, "Steering fixture")), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String) = graph(original.get(), saved.get(), finished.get() > 0, longHistory = true)
            override suspend fun streamStatus(id: String, scope: String) = ProviderStreamStatus.STREAMING
            override fun stopTurn() { stops.incrementAndGet() }
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                sends.incrementAndGet(); original.set(request)
                observe(TurnStreamEvent.Ready); observe(TurnStreamEvent.Dispatched); observe(TurnStreamEvent.Input(conversation))
                finish.await()
                finished.set(1)
                observe(TurnStreamEvent.Message(conversation, ConversationMessage("final-reply", "final-reply", saved.get()?.operationId,
                    listOf(ConversationBlock("text", "", "The revised task completed")), authorRole = "assistant", terminal = true)))
                return TurnStreamEnd(true, "done")
            }
            override suspend fun steer(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                steers.incrementAndGet(); instruction.set(request)
                assertEquals(anchor, request.parentMessageId)
                assertEquals(original.get()?.operationId, request.configuration?.steering?.sourceMessage)
                assertEquals(1, request.configuration?.steering?.identity?.chime)
                observe(TurnStreamEvent.Ready); observe(TurnStreamEvent.Dispatched); dispatched.complete(Unit)
                allowReceipt.await()
                saved.set(request)
                return TurnStreamEnd(true, "steer_acknowledged") // Deliberately no Input event or terminal reply.
            }
        }
        compose.setContent {
            val jobs = rememberCoroutineScope()
            val workspace = remember { NativeWorkspaceState(source, jobs) }
            LaunchedEffect(workspace) {
                workspace.refresh()
                while (workspace.accountScope == null) delay(10)
                workspace.displayTurn(account, workspace.workspaceGeneration, graph(null, longHistory = true))
            }
            ChudTheme() { NativeWorkspaceScreen(workspace, BranchDraftStore(context, database), {}, { false }, composerStore = store, turnDatabase = database) }
        }
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("reply_composer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").performTextInput("Original native task")
        compose.waitUntil(7_000) { compose.onAllNodes(hasContentDescription("Send message") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Send message").assertIsEnabled().performClick()
        compose.waitUntil(7_000) { compose.onAllNodes(hasText("Send an instruction to the running task")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Stop response").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("reply_composer").performTextInput("Refine the running task")
        compose.onNodeWithContentDescription("Stop response").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("Send instruction").performClick()
        compose.waitUntil(7_000) { dispatched.isCompleted }
        compose.onNodeWithTag("reply_composer").performTextReplacement("Keep this later draft")
        assertFalse(finish.isCompleted)
        allowReceipt.complete(Unit)
        compose.waitUntil(7_000) { SqliteTurnJournal(context, "$database.steering").use { it.unfinished(account) == null } }
        compose.onNodeWithContentDescription("Open activity").performClick()
        compose.waitUntil(7_000) { compose.onAllNodes(hasText("Instruction accepted")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Instruction accepted").assertIsDisplayed()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep this later draft")
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") {
            File(context.cacheDir, "chud-steering-fixture.png").outputStream().use { stream ->
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        assertEquals(1, sends.get()); assertEquals(1, steers.get()); assertEquals(0, stops.get())
        assertFalse(finish.isCompleted)
        val control = requireNotNull(instruction.get())
        SqliteTurnJournal(context, "$database.steering").use { journal ->
            val reference = journal.confirmedInstructions(account, conversation).single()
            assertTrue(reference is InstructionReference.Verified)
            assertEquals(control.operationId, reference.confirmed(graph(requireNotNull(original.get()), control))?.sourceMessageId)
        }
        compose.onNodeWithText("Instruction details").performClick()
        compose.onNodeWithText("Verified in conversation").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithContentDescription("Close Activity").performClick()
        compose.onNodeWithContentDescription("Reading tools").performClick()
        compose.onNodeWithText("Find in conversation").performClick()
        compose.onNodeWithText("Search text").performTextInput("Previous synthetic prompt")
        compose.onNodeWithText("Go to match").performClick()
        compose.onNodeWithText("Previous synthetic prompt").assertIsDisplayed()
        finish.complete(Unit)
        compose.waitUntil(7_000) { SqliteTurnJournal(context, database).use { it.unfinished(account) == null } }
        compose.onNodeWithText("Previous synthetic prompt").assertIsDisplayed()
        compose.onNodeWithTag("native_message_list").performScrollToNode(hasText("The revised task completed"))
        compose.onNodeWithText("The revised task completed").assertIsDisplayed()
        compose.waitUntil(7_000) { compose.onAllNodes(hasTestTag("native_turn_status")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep this later draft")
        compose.onNodeWithTag("composer_model_choice").assertTextContains(model.title).assertTextContains("High")
        SqliteTurnJournal(context, database).use { assertNull(it.unfinished(account)) }
        assertEquals(1, sends.get()); assertEquals(1, steers.get()); assertEquals(0, stops.get())
    }

    @Test fun unknownInstructionReopensAndVerifiesWithoutResendingOrWaitingForAFinalReply(): Unit = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                val original = TurnRequest("source", TurnScope(ConversationKey(account, account, conversation), 4), "old-answer", "Synthetic original")
                val target = requireNotNull(graph(original).steeringTarget())
                val request = TurnRequest("saved-control", original.scope, anchor, "Synthetic instruction",
                    TurnConfiguration(model.id, "high", true, conversation, steering = target, composerParent = "old-answer"))
                SqliteTurnJournal(context, "$database.steering").use { journal -> journal.activate(request.scope); journal.stage(request); journal.claim(request.scope, request.operationId) }
                var visible = false
                var sends = 0
                val source = object : FixtureFeed() {
                    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
                    override suspend fun models(scope: String) = listOf(model)
                    override suspend fun thread(id: String, scope: String) = graph(original, request.takeIf { visible })
                    override suspend fun steer(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd { sends++; error("Never resend unknown control") }
                }
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh(); withTimeout(5_000) { while (workspace.accountScope == null) delay(10) }
                val composer = ComposerSession(ComposerDraftStore(context, directory))
                val session = NativeTurnSession(context, workspace, jobs, "$database.steering", steeringOnly = true)
                session.restore(account, workspace.workspaceGeneration, composer)
                withTimeout(5_000) { while (session.running) delay(10) }
                assertEquals(TurnState.ACCEPTANCE_UNKNOWN, session.pending?.state)
                visible = true
                session.checkResponse(allowTransmit = false)
                withTimeout(5_000) { while (session.running) delay(10) }
                assertEquals(request, session.completed?.request)
                assertTrue(session.inputVerified)
                assertNull(session.completedMessageId)
                assertNull(session.pending)
                assertEquals(0, sends)
            } finally { jobs.cancel() }
        }
    }

    @Test fun readyInstructionDoesNotSendDuringRestoreOrAnAutomaticReadOnlyCheck(): Unit = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                val original = TurnRequest("ready-source", TurnScope(ConversationKey(account, account, conversation), 9), "old-answer", "Synthetic original")
                val target = requireNotNull(graph(original).steeringTarget())
                val request = TurnRequest("ready-control", original.scope, anchor, "Saved instruction",
                    TurnConfiguration(model.id, "high", true, conversation, steering = target, composerParent = "old-answer"))
                SqliteTurnJournal(context, "$database.steering").use { journal -> journal.activate(request.scope); journal.stage(request) }
                var sends = 0
                val source = object : FixtureFeed() {
                    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
                    override suspend fun models(scope: String) = listOf(model)
                    override suspend fun thread(id: String, scope: String) = error("READY automatic check must not read or send")
                    override suspend fun steer(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd { sends++; error("READY requires explicit Send") }
                }
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh(); withTimeout(5_000) { while (workspace.accountScope == null) delay(10) }
                val composer = ComposerSession(ComposerDraftStore(context, directory))
                val address = ComposerAddress(account, conversation, "old-answer")
                val entry = composer.entry(address); composer.load(entry)
                composer.choose(entry, ComposerModelChoice("later-choice", "Later choice", null, null))
                val session = NativeTurnSession(context, workspace, jobs, "$database.steering", steeringOnly = true)
                session.restore(account, workspace.workspaceGeneration, composer)
                session.checkResponse(allowTransmit = false)
                assertFalse(session.running)
                assertEquals(request, session.pending?.request)
                assertEquals(TurnState.READY, session.pending?.state)
                assertEquals(address, session.address)
                assertEquals("later-choice", entry.choice?.model)
                assertEquals(0, sends)
            } finally { jobs.cancel() }
        }
    }

    @Test fun losingTheLiveTaskProofBeforeReadyLeavesTheInstructionUnsent(): Unit = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                val original = TurnRequest("stream-source", TurnScope(ConversationKey(account, account, conversation), 1), "old-answer", "Original task")
                var proofAvailable = true
                var dispatches = 0
                val source = object : FixtureFeed() {
                    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
                    override suspend fun models(scope: String) = listOf(model)
                    override suspend fun thread(id: String, scope: String) = graph(original, streamOnly = true)
                    override suspend fun streamStatus(id: String, scope: String) = ProviderStreamStatus.STREAMING
                    override suspend fun steer(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                        proofAvailable = false
                        observe(TurnStreamEvent.Ready)
                        dispatches++
                        return TurnStreamEnd(true, "steer_acknowledged")
                    }
                }
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh(); withTimeout(5_000) { while (workspace.accountScope == null) delay(10) }
                val composer = ComposerSession(ComposerDraftStore(context, directory))
                val entry = composer.entry(ComposerAddress(account, conversation, anchor)); composer.load(entry)
                composer.choose(entry, ComposerModelChoice(model.id, model.title, "high", "High"))
                val session = NativeTurnSession(context, workspace, jobs, "$database.steering", steeringOnly = true,
                    streamTargetProvider = { graph -> if (proofAvailable) graph.steeringTargetFromStream(original.operationId,
                        "00000000-0000-4000-8000-a00000001008", RemoteTurnIdentity(exchange = "fixture-exchange", turn = "fixture-task", chime = 3)) else null })
                session.restore(account, workspace.workspaceGeneration, composer)
                val field = androidx.compose.foundation.text.input.TextFieldState("Retain this instruction")
                session.send(entry, field, composer)
                withTimeout(5_000) { while (session.running) delay(10) }
                assertEquals(TurnState.READY, session.pending?.state)
                assertNotNull(session.pending?.request?.configuration?.steering?.streamProof)
                assertEquals(0, dispatches)
                assertFalse(session.dispatchObserved)
                assertEquals("Retain this instruction", field.text.toString())
            } finally { jobs.cancel() }
        }
    }
}
