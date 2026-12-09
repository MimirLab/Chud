package app.chud.android

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class NativeReplyPointTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = "reply-point-fixture-${UUID.randomUUID()}.db"
    private val directory = "$database.composer"
    private val account = "b".repeat(64)
    private val conversation = "00000000-0000-4000-8000-a00000001035"
    private val model = ProviderModel("fixture-work", "Fixture Work", null,
        listOf(ProviderThinkingEffort("high", "High", null)), "high", true)

    @After fun cleanup() {
        context.deleteDatabase(database)
        context.deleteDatabase("$database.steering")
        File(context.noBackupFilesDir, directory).deleteRecursively()
        File(context.noBackupFilesDir, "$database-queued-composers").deleteRecursively()
    }

    private fun graph(request: TurnRequest? = null, finished: Boolean = false, fork: Boolean = false,
                      forkFinished: Boolean = false): ProviderThread {
        val mapping = JSONObject()
        fun node(id: String, parent: String?, role: String, text: String, terminal: Boolean = false) {
            val message = JSONObject().put("id", id).put("author", JSONObject().put("role", role))
                .put("content", text).put("end_turn", terminal)
            mapping.put(id, JSONObject().put("parent", parent).put("message", message))
        }
        node("prompt", null, "user", "Earlier synthetic prompt")
        node("old", "prompt", "assistant", "Saved synthetic answer", true)
        var head = "old"
        if (fork) {
            node("fork", "prompt", "assistant", "Alternative synthetic answer", true)
            head = "fork"
        }
        if (forkFinished) {
            node("fork-input", "fork", "user", "Another client's branch prompt")
            node("fork-reply", "fork-input", "assistant", "Fork completed elsewhere", true)
            head = "fork-reply"
        }
        if (request != null) {
            node(request.operationId, request.parentMessageId, "user", request.text)
            head = request.operationId
            if (finished) {
                node("completed", request.operationId, "assistant", "First task completed", true)
                head = "completed"
            }
        }
        return ProviderResponse.parse(JSONObject().put("scope", account).put("payload", JSONObject()
            .put("conversation_id", conversation).put("title", "Reply target fixture").put("conversation_origin", "tpp").put("current_node", head)
            .put("mapping", mapping)).toString()).thread(conversation)
    }

    @OptIn(UnstableApi::class)
    private fun open(source: ConversationFeed, store: ComposerDraftStore,
                     workspace: AtomicReference<NativeWorkspaceState> = AtomicReference()) {
        compose.setContent {
            val jobs = rememberCoroutineScope()
            val state = remember { NativeWorkspaceState(source, jobs).also(workspace::set) }
            LaunchedEffect(state) { state.refresh() }
            ChudTheme() {
                NativeWorkspaceScreen(state, BranchDraftStore(context, database), {}, { false },
                    composerStore = store, turnDatabase = database)
            }
        }
        await("Reply target fixture")
        compose.onNode(hasText("Reply target fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        await("Saved synthetic answer")
        await(model.title)
    }

    private fun await(text: String) = compose.waitUntil(8_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun laterTypingFollowsAnOwnedTaskThroughCompletionAndTheNextSend() {
        val first = AtomicReference<TurnRequest?>()
        val second = CompletableDeferred<TurnRequest>()
        val finish = CompletableDeferred<Unit>()
        val finished = AtomicBoolean(false)
        val store = ComposerDraftStore(context, directory)
        runBlocking { store.choose(ComposerAddress(account, conversation, "old"), ComposerModelChoice(model.id, model.title, "high", "High")) }
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(conversation, "Reply target fixture")), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String) = graph(first.get(), finished.get())
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Dispatched)
                if (first.compareAndSet(null, request)) {
                    observe(TurnStreamEvent.Input(conversation))
                    finish.await()
                    finished.set(true)
                    return TurnStreamEnd(true, "done")
                }
                second.complete(request)
                awaitCancellation()
            }
        }
        val workspace = AtomicReference<NativeWorkspaceState>()
        open(source, store, workspace)
        compose.onNodeWithTag("reply_composer").performTextInput("First synthetic request")
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(8_000) { first.get() != null && workspace.get().thread?.selectedHead == first.get()?.operationId }
        compose.waitForIdle()
        compose.onNodeWithTag("reply_composer").performTextInput("Retain my next request")
        finish.complete(Unit)
        await("First task completed")
        compose.waitUntil(8_000) { compose.onAllNodes(hasContentDescription("Send message") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reply_composer").assertTextContains("Retain my next request")
        compose.onNodeWithText("Draft at an earlier reply point").assertDoesNotExist()
        reopen()
        compose.onNodeWithTag("reply_composer").assertTextContains("Retain my next request")
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(8_000) { second.isCompleted }
        val request = runBlocking { second.await() }
        assertEquals("completed", request.parentMessageId)
        assertEquals("Retain my next request", request.text)
        assertEquals("high", request.configuration?.effort)
        assertEquals(model.id, request.configuration?.model)
        assertEquals("old", request.configuration?.composerParent)
        assertNull(request.configuration?.steering)
    }

    @Test fun theNativeComposerQueuesAndInspectsAFollowupThenSendsItAfterResumeAtTheCompletedReply() {
        val first = AtomicReference<TurnRequest?>()
        val second = CompletableDeferred<TurnRequest>()
        val finish = CompletableDeferred<Unit>()
        val finished = AtomicBoolean(false)
        val store = ComposerDraftStore(context, directory)
        runBlocking { store.choose(ComposerAddress(account, conversation, "old"), ComposerModelChoice(model.id, model.title, "high", "High")) }
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(conversation, "Reply target fixture")), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String) = graph(first.get(), finished.get())
            override suspend fun streamStatus(id: String, scope: String) = if (first.get() != null && !finished.get()) ProviderStreamStatus.STREAMING else ProviderStreamStatus.COMPLETE
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Dispatched)
                if (first.compareAndSet(null, request)) {
                    observe(TurnStreamEvent.Input(conversation))
                    finish.await()
                    finished.set(true)
                    return TurnStreamEnd(true, "done")
                }
                second.complete(request)
                awaitCancellation()
            }
        }
        val workspace = AtomicReference<NativeWorkspaceState>()
        open(source, store, workspace)
        compose.onNodeWithTag("reply_composer").performTextInput("First native queue task")
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(8_000) { first.get() != null && workspace.get().thread?.selectedHead == first.get()?.operationId }
        compose.onNodeWithTag("reply_composer").performTextInput("Queued from the native composer")
        compose.onNodeWithTag("queue_message").assertIsEnabled().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Open activity").performClick()
        try { await("Queued messages · 1") }
        catch (failure: Throwable) {
            throw AssertionError("Queue fixture did not confirm. Saved items=${QueuedPromptStore(context, database).list(account, account).size}\n" +
                compose.onRoot(useUnmergedTree = true).printToString(), failure)
        }
        assertEquals("", compose.onNodeWithTag("reply_composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNodeWithContentDescription("Open queued messages").performClick()
        compose.onNodeWithText("Queued from the native composer").assertIsDisplayed()
        compose.onNodeWithText("Inspect").performClick()
        compose.onAllNodesWithText("Queued from the native composer").onLast().assertIsDisplayed()
        compose.onAllNodesWithText("Close").onLast().performClick()
        compose.onNodeWithText("Pause").performClick()
        await("Resume")
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") {
            val bitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
            File(context.cacheDir, "chud-queued-fixture.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithContentDescription("Close Activity").performClick()
        finish.complete(Unit)
        compose.waitUntil(8_000) {
            workspace.get().thread?.visibleMessages()?.any { message -> message.blocks.any { it.displayText == "First task completed" } } == true
        }
        compose.onNodeWithTag("native_message_list").performScrollToNode(hasText("First task completed"))
        compose.onNodeWithText("First task completed").assertIsDisplayed()
        assertFalse(second.isCompleted)
        compose.onNodeWithContentDescription("Open activity").performClick()
        compose.onNodeWithContentDescription("Open queued messages").performClick()
        compose.onNodeWithText("Resume").performClick()
        compose.onNodeWithText("Close").performClick()
        compose.waitUntil(12_000) { second.isCompleted }
        val request = runBlocking { second.await() }
        assertEquals("Queued from the native composer", request.text)
        assertEquals("completed", request.parentMessageId)
        assertEquals("high", request.configuration?.effort)
        assertNotNull(request.configuration?.queuedDraftId)
        assertNull(request.configuration?.steering)
    }

    @Test fun aRemoteForkDoesNotRetargetTheExistingDraft() = branchScenario(explicit = false)

    @Test fun anExplicitBranchRemainsTheReplyPointWhenTheProviderMovesPastIt() = branchScenario(explicit = true)

    @Test fun aDraftFromAnotherBranchCannotBecomeAnInstructionToTheActiveTask() {
        val active = AtomicBoolean(false)
        val followed = AtomicBoolean(false)
        var mutations = 0
        val store = ComposerDraftStore(context, directory)
        runBlocking { store.choose(ComposerAddress(account, conversation, "old"), ComposerModelChoice(model.id, model.title, "high", "High")) }
        fun current() = if (!active.get()) graph() else ProviderResponse.parse("""{"scope":"$account","payload":{
            "conversation_id":"$conversation","title":"Reply target fixture","conversation_origin":"tpp","current_node":"fork-input","mapping":{
            "prompt":{"message":{"id":"prompt","author":{"role":"user"},"content":"Earlier synthetic prompt"}},
            "old":{"parent":"prompt","message":{"id":"old","author":{"role":"assistant"},"content":"Saved synthetic answer","end_turn":true}},
            "fork":{"parent":"prompt","message":{"id":"fork","author":{"role":"assistant"},"content":"Alternative answer","end_turn":true}},
            "fork-input":{"parent":"fork","message":{"id":"fork-input","author":{"role":"user"},"content":"Other branch's task","metadata":{"chime_version":1}}}
        }}}""").thread(conversation)
        val source = object : FixtureFeed() {
            override val followsConversations = true
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(conversation, "Reply target fixture")), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String) = current()
            override suspend fun streamStatus(id: String, scope: String) = if (active.get()) ProviderStreamStatus.STREAMING else ProviderStreamStatus.COMPLETE
            override suspend fun changes(scope: String, id: String, observe: suspend (TurnStreamEvent) -> Unit) { awaitCancellation() }
            override suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Ready)
                followed.set(true)
                awaitCancellation()
            }
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd { mutations++; error("No submit") }
            override suspend fun steer(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd { mutations++; error("No steering") }
        }
        val workspace = AtomicReference<NativeWorkspaceState>()
        open(source, store, workspace)
        compose.onNodeWithTag("reply_composer").performTextInput("Keep the original branch's draft")
        active.set(true)
        compose.runOnIdle { val state = workspace.get(); state.displayTurn(account, state.workspaceGeneration, current()) }
        compose.waitUntil(8_000) { followed.get() }
        compose.onNodeWithContentDescription("Send instruction").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send message").assertIsNotEnabled()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep the original branch's draft")
        compose.onNodeWithText("Draft at an earlier reply point").assertIsDisplayed()
        assertEquals(0, mutations)
    }

    private fun reopen() {
        compose.onNodeWithContentDescription("Chat home").performClick()
        compose.onNode(hasText("Reply target fixture") and hasAnyAncestor(hasTestTag("workspace_landing"))).performClick()
        await(model.title)
    }

    private fun branchScenario(explicit: Boolean) {
        val updated = AtomicBoolean(false)
        val sent = CompletableDeferred<TurnRequest>()
        val store = ComposerDraftStore(context, directory)
        runBlocking {
            for (parent in listOf("old", "fork")) store.choose(ComposerAddress(account, conversation, parent), ComposerModelChoice(model.id, model.title, "high", "High"))
        }
        fun current(): ProviderThread = if (explicit && !updated.get()) graph(fork = true).copy(selectedHead = "old", heads = listOf("old", "fork"))
            else if (updated.get()) graph(fork = true, forkFinished = true) else graph()
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, listOf(ProviderConversation(conversation, "Reply target fixture")), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String) = current()
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Ready)
                observe(TurnStreamEvent.Dispatched)
                sent.complete(request)
                awaitCancellation()
            }
        }
        val workspace = AtomicReference<NativeWorkspaceState>()
        open(source, store, workspace)
        if (explicit) {
            compose.onNodeWithText("Branch 1").performClick()
            compose.onNodeWithText("Branch 2").performClick()
            await("Alternative synthetic answer")
            await(model.title)
        }
        compose.onNodeWithTag("reply_composer").performTextInput("Keep the selected branch")
        updated.set(true)
        compose.runOnIdle {
            val state = workspace.get()
            state.displayTurn(account, state.workspaceGeneration, current())
        }
        if (!explicit) {
            compose.onNodeWithTag("native_message_list").performScrollToNode(hasText("Fork completed elsewhere"))
            compose.onNodeWithText("Fork completed elsewhere").assertIsDisplayed()
            compose.onNodeWithText("Draft at an earlier reply point").assertIsDisplayed()
        } else compose.onNodeWithText("Fork completed elsewhere").assertDoesNotExist()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep the selected branch")
        reopen()
        compose.onNodeWithTag("reply_composer").assertTextContains("Keep the selected branch")
        if (explicit) compose.onNodeWithText("Alternative synthetic answer").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send message").performClick()
        compose.waitUntil(8_000) { sent.isCompleted }
        val request = runBlocking { sent.await() }
        assertEquals(if (explicit) "fork" else "old", request.parentMessageId)
        assertEquals("Keep the selected branch", request.text)
        assertNull(request.configuration?.composerParent)
    }

    @Test fun aDifferentBranchCannotBeUsedAsAnAutomaticSubmissionPoint() = runBlocking {
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var submissions = 0
        try {
            withContext(Dispatchers.Main.immediate) {
                val source = object : FixtureFeed() {
                    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
                    override suspend fun models(scope: String) = listOf(model)
                    override suspend fun thread(id: String, scope: String) = graph(fork = true, forkFinished = true)
                    override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                        submissions++
                        error("An unrelated reply point cannot dispatch")
                    }
                }
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh()
                withTimeout(8_000) { while (workspace.accountScope == null) delay(10) }
                val composer = ComposerSession(ComposerDraftStore(context, directory))
                val entry = composer.entry(ComposerAddress(account, conversation, "old"))
                composer.load(entry)
                composer.choose(entry, ComposerModelChoice(model.id, model.title, "high", "High"))
                val field = androidx.compose.foundation.text.input.TextFieldState("Keep this exact draft")
                val turns = NativeTurnSession(context, workspace, jobs, database)
                turns.restore(account, workspace.workspaceGeneration, composer)
                turns.send(entry, field, composer, replyParent = "fork-reply")
                withTimeout(8_000) { while (turns.running) delay(10) }
                assertEquals("The reply point changed. Refresh the conversation and review your draft.", turns.error)
                assertEquals("Keep this exact draft", field.text.toString())
                assertEquals(0, submissions)
                assertNull(turns.pending)
                SqliteTurnJournal(context, database).use { assertNull(it.unfinished(account)) }
            }
        } finally { jobs.cancel() }
    }

    @Test fun aReadyFollowupRestoresItsStoragePointAndLaterChoiceWithoutSending() = runBlocking {
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var submissions = 0
        var reads = 0
        try {
            withContext(Dispatchers.Main.immediate) {
                val later = model.copy(id = "later-choice", title = "Later choice")
                val source = object : FixtureFeed() {
                    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
                    override suspend fun models(scope: String) = listOf(model, later)
                    override suspend fun thread(id: String, scope: String): ProviderThread { reads++; error("READY does not reconcile") }
                    override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                        submissions++; error("Restoration cannot send")
                    }
                }
                val workspace = NativeWorkspaceState(source, jobs)
                workspace.refresh()
                withTimeout(8_000) { while (workspace.accountScope == null) delay(10) }
                val request = TurnRequest(UUID.randomUUID().toString(), TurnScope(ConversationKey(account, account, conversation), workspace.workspaceGeneration),
                    "completed", "Frozen follow-up", TurnConfiguration(model.id, "high", true, conversation, composerParent = "old"))
                SqliteTurnJournal(context, database).use { it.activate(request.scope); it.stage(request) }
                val composer = ComposerSession(ComposerDraftStore(context, directory))
                val address = ComposerAddress(account, conversation, "old")
                val entry = composer.entry(address)
                composer.load(entry)
                composer.choose(entry, ComposerModelChoice(later.id, later.title, "high", "High"))
                val turns = NativeTurnSession(context, workspace, jobs, database)
                turns.restore(account, workspace.workspaceGeneration, composer)
                turns.checkResponse(allowTransmit = false)
                assertEquals(address, turns.address)
                assertEquals(later.id, entry.choice?.model)
                assertEquals(request, turns.pending?.request)
                assertEquals(TurnState.READY, turns.pending?.state)
                assertEquals(0, submissions)
                assertEquals(0, reads)
            }
        } finally { jobs.cancel() }
    }
}
