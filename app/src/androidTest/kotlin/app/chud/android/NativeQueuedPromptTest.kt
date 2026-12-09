package app.chud.android

import android.content.Context
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Production coordinator/outbox/storage, with a deterministic first-party feed substitute. */
class NativeQueuedPromptTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = "native-queue-fixture-${UUID.randomUUID()}.db"
    private val account = "c".repeat(64)
    private val conversation = "00000000-0000-4000-8000-a00000001016"
    private val origin = ComposerAddress(account, conversation, "old")
    private val model = ProviderModel("fixture-work", "Fixture Work", null,
        listOf(ProviderThinkingEffort("high", "High", null), ProviderThinkingEffort("low", "Low", null)), "high", true)
    private val choice = ComposerModelChoice(model.id, model.title, "high", "High")
    private val store get() = QueuedPromptStore(context, database)
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After fun cleanup() {
        jobs.cancel()
        context.deleteDatabase(database)
        context.deleteDatabase("$database.steering")
        File(context.noBackupFilesDir, "$database.composer").deleteRecursively()
        File(context.noBackupFilesDir, "$database-queued-composers").deleteRecursively()
    }

    private inner class Feed : FixtureFeed() {
        val submitted = mutableListOf<TurnRequest>()
        val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val completed = mutableSetOf<String>()
        var fork = false
        var stopCount = 0
        var acknowledge = true
        override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account,
            listOf(ProviderConversation(conversation, "Queue fixture")), null)
        override suspend fun models(scope: String) = listOf(model)
        override suspend fun thread(id: String, scope: String): ProviderThread = graph()
        override suspend fun streamStatus(id: String, scope: String) =
            if (submitted.any { it.operationId !in completed }) ProviderStreamStatus.STREAMING else ProviderStreamStatus.COMPLETE
        override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
            observe(TurnStreamEvent.Ready)
            observe(TurnStreamEvent.Dispatched)
            check(submitted.none { it.operationId == request.operationId }) { "Duplicate fixture transmission" }
            submitted += request
            val gate = CompletableDeferred<Unit>().also { gates[request.operationId] = it }
            if (acknowledge) observe(TurnStreamEvent.Input(conversation))
            gate.await()
            completed += request.operationId
            return TurnStreamEnd(true, "done")
        }
        override fun stopTurn() { stopCount++ }
        fun finish(request: TurnRequest) { requireNotNull(gates[request.operationId]).complete(Unit) }
        fun graph(): ProviderThread {
            val mapping = JSONObject()
            fun node(id: String, parent: String?, role: String, text: String, terminal: Boolean = false, task: String? = null) {
                val metadata = JSONObject()
                if (task != null) metadata.put("chime_version", 3).put("turn_id", task)
                val message = JSONObject().put("id", id).put("author", JSONObject().put("role", role))
                    .put("content", text).put("end_turn", terminal).put("metadata", metadata)
                mapping.put(id, JSONObject().put("parent", parent).put("message", message))
            }
            node("prompt", null, "user", "Old synthetic question")
            node("old", "prompt", "assistant", "Old synthetic answer", true)
            var head = "old"
            for (request in submitted) {
                node(request.operationId, request.parentMessageId, "user", request.text, task = request.operationId)
                head = request.operationId
                if (request.operationId in completed) {
                    head = "reply-${request.operationId}"
                    node(head, request.operationId, "assistant", "Completed ${request.text}", true, request.operationId)
                }
            }
            if (fork) { node("fork", "prompt", "assistant", "Unrelated branch", true); head = "fork" }
            return ProviderResponse.parse(JSONObject().put("scope", account).put("payload", JSONObject()
                .put("conversation_id", conversation).put("title", "Queue fixture").put("conversation_origin", "tpp")
                .put("current_node", head).put("mapping", mapping)).toString()).thread(conversation)
        }
    }

    private inner class Harness(val feed: Feed, val workspace: NativeWorkspaceState,
        val composer: ComposerSession, val source: ComposerDraftStore, val entry: ComposerControlsState,
        val turns: NativeTurnSession, val queue: QueuedPromptSession) {
        suspend fun enqueue(text: String, dependency: QueueDependency): TextFieldState {
            val field = TextFieldState(text)
            queue.enqueue(entry, field, composer, source, dependency, null)
            await { !queue.enqueuing }
            assertNull(queue.error)
            assertEquals("", field.text.toString())
            return field
        }
        suspend fun start(): TurnRequest {
            turns.send(entry, TextFieldState("Original synthetic request"), composer)
            await { feed.submitted.size == 1 && turns.pending?.state == TurnState.ACKNOWLEDGED }
            return feed.submitted.single()
        }
        suspend fun complete(request: TurnRequest) {
            feed.finish(request)
            await { !turns.occupied }
        }
    }

    private suspend fun open(feed: Feed = Feed()): Harness {
        val workspace = NativeWorkspaceState(feed, jobs)
        workspace.refresh()
        await { workspace.accountScope == account }
        workspace.modelsForReplyDetails(account, workspace.workspaceGeneration)
        val source = ComposerDraftStore(context, "$database.composer")
        val composer = ComposerSession(source)
        val entry = composer.entry(origin)
        composer.load(entry)
        if (entry.choice == null) composer.choose(entry, choice)
        val turns = NativeTurnSession(context, workspace, jobs, database)
        val queue = QueuedPromptSession(context, workspace, turns, jobs, database)
        val recovery = queue.restore(account, workspace.workspaceGeneration)
        turns.restore(account, workspace.workspaceGeneration, recovery?.composer ?: composer, recovery?.origin)
        queue.activate(account, workspace.workspaceGeneration)
        return Harness(feed, workspace, composer, source, entry, turns, queue)
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(10) }

    private suspend fun stageQueued(h: Harness, claim: Boolean): TurnRequest {
        val draftOrigin = origin.copy(parent = "prompt")
        h.source.choose(draftOrigin, choice)
        val id = UUID.randomUUID().toString()
        val draft = QueuedDraft(id, "Frozen recovery message", draftOrigin, choice, true, null, emptyList())
        val accountPath = MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) }
        val snapshot = ComposerDraftStore(context, "$database-queued-composers/$accountPath/$id")
        h.source.snapshotTo(draftOrigin, snapshot, ComposerDraftSnapshot(choice, emptyList()), id)
        val dependency = QueueDependency.Remote(requireNotNull(h.feed.graph().queuedReplyAnchor()))
        val item = store.enqueue(account, account, dependency, draft)
        val lease = requireNotNull(store.prepare(account, account, id, item.revision, UUID.randomUUID().toString(),
            QueuedReplyResolution.Ready(conversation, "old")))
        val request = TurnRequest(lease.nonce, TurnScope(ConversationKey(account, account, conversation), h.workspace.workspaceGeneration),
            "old", draft.text, TurnConfiguration(model.id, "high", true, conversation, composerParent = "prompt", queuedDraftId = id))
        store.bind(lease, request)
        if (claim) SqliteTurnJournal(context, database).use { assertEquals(request, it.claim(request.scope, request.operationId)) }
        h.source.choose(draftOrigin, choice.copy(effort = "low", effortLabel = "Low"))
        return request
    }

    @Test fun queuedFollowupsKeepFrozenConfigurationFilesAndOrderWhileLaterDraftChangesSurvive() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val h = open()
            val first = h.start()
            val dependency = QueueDependency.Local(first.scope, first.operationId)
            val file = h.source.stageLibraryFile(origin, ProviderLibraryFile("library-node", "library-file", "Synthetic.txt", "text/plain"))
            h.entry.files = listOf(file)
            h.enqueue("Queued one", dependency)
            val firstId = h.queue.items.single().id
            h.composer.choose(h.entry, choice.copy(effort = "low", effortLabel = "Low"))
            h.enqueue("Queued two", dependency)
            assertEquals(2, h.queue.items.size)
            val laterFile = h.source.stageLibraryFile(origin, ProviderLibraryFile("later-node", "later-file", "Later.txt", "text/plain"))
            h.entry.files = listOf(laterFile)
            val later = TextFieldState("Later unqueued draft")
            h.queue.step()
            assertEquals(1, h.feed.submitted.size)
            h.complete(first)
            h.queue.step()
            await { h.feed.submitted.size == 2 }
            val second = h.feed.submitted[1]
            assertEquals("Queued one", second.text)
            assertEquals("reply-${first.operationId}", second.parentMessageId)
            assertEquals("high", second.configuration?.effort)
            assertEquals(firstId, second.configuration?.queuedDraftId)
            assertEquals(listOf(TurnFile(file.file.fileId, file.file.id, file.name, file.mime, file.id)), second.configuration?.files)
            assertEquals(listOf(laterFile), h.entry.files)
            assertEquals("low", h.entry.choice?.effort)
            assertEquals("Later unqueued draft", later.text.toString())
            await { h.turns.pending?.state == TurnState.ACKNOWLEDGED }
            h.complete(second)
            h.queue.step()
            await { h.feed.submitted.size == 3 }
            val third = h.feed.submitted[2]
            assertEquals("Queued two", third.text)
            assertEquals("reply-${second.operationId}", third.parentMessageId)
            assertEquals("low", third.configuration?.effort)
            assertTrue(third.configuration?.files?.isEmpty() == true)
            await { h.turns.pending?.state == TurnState.ACKNOWLEDGED }
            h.complete(third)
            repeat(3) { h.queue.step() }
            assertEquals(3, h.feed.submitted.size)
            assertTrue(h.queue.items.isEmpty())
            assertEquals(listOf(laterFile), h.source.read(origin).attachments)
        }
    }

    @Test fun pauseReorderRemoveAndStopRetainTheRemainingIntents() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val h = open()
            val first = h.start()
            val dependency = QueueDependency.Local(first.scope, first.operationId)
            h.enqueue("First queued", dependency)
            h.enqueue("Second queued", dependency)
            h.enqueue("Remove this", dependency)
            val headers = h.queue.items.toList()
            h.queue.pause(headers[0].chain)
            await { store.list(account, account).all { it.chain.pause == QueuePause.USER } }
            h.queue.move(headers[1], -1)
            await { store.list(account, account).first().id == headers[1].id }
            h.queue.cancel(headers[2])
            await { store.list(account, account).size == 2 }
            h.complete(first)
            h.queue.step()
            assertEquals(1, h.feed.submitted.size)
            h.queue.resume(h.queue.items.first().chain)
            await { store.list(account, account).all { it.chain.pause == null } }
            h.queue.step()
            await { h.feed.submitted.size == 2 && h.turns.transmitting }
            val second = h.feed.submitted[1]
            assertEquals("Second queued", second.text)
            h.queue.stopResponse()
            await { h.feed.stopCount == 1 }
            assertTrue(store.list(account, account).all { it.chain.pause == QueuePause.USER })
            h.complete(second)
            h.queue.step()
            assertEquals(2, h.feed.submitted.size)
            assertEquals(listOf("First queued"), h.queue.items.map { it.preview })
            h.queue.resume(h.queue.items.single().chain)
            await { store.list(account, account).all { it.chain.pause == null } }
            h.queue.step()
            await { h.feed.submitted.size == 3 }
            assertEquals("First queued", h.feed.submitted.last().text)
        }
    }

    @Test fun aChangedBranchPausesAnExternalDependencyWithoutDispatching() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val h = open()
            // An independently active remote task is represented by its exact saved prompt.
            val remote = TurnRequest(UUID.randomUUID().toString(), TurnScope(ConversationKey(account, account, conversation), 1),
                "old", "Remote synthetic task", TurnConfiguration(model.id, "high", true, conversation))
            h.feed.submitted += remote
            val dependency = QueueDependency.Remote(requireNotNull(h.feed.graph().queuedReplyAnchor()))
            h.enqueue("Wait on the exact remote task", dependency)
            h.queue.step()
            assertEquals(1, h.feed.submitted.size)
            h.feed.completed += remote.operationId
            h.feed.fork = true
            h.queue.step()
            assertEquals(QueuePause.CONTEXT, store.list(account, account).single().chain.pause)
            assertEquals(1, h.feed.submitted.size)
        }
    }

    @Test fun ordinaryReadyRecoveryDoesNotAcquireAutomaticQueueSendAuthority() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val h = open()
            val request = TurnRequest(UUID.randomUUID().toString(), TurnScope(ConversationKey(account, account, conversation), h.workspace.workspaceGeneration),
                "old", "Ordinary explicit Send", TurnConfiguration(model.id, "high", true, conversation))
            SqliteTurnJournal(context, database).use { it.activate(request.scope); it.stage(request) }
            val reopened = NativeTurnSession(context, h.workspace, jobs, database)
            val queue = QueuedPromptSession(context, h.workspace, reopened, jobs, database)
            queue.restore(account, h.workspace.workspaceGeneration)
            reopened.restore(account, h.workspace.workspaceGeneration, h.composer)
            queue.activate(account, h.workspace.workspaceGeneration)
            repeat(3) { queue.step() }
            assertEquals(TurnState.READY, reopened.pending?.state)
            assertTrue(h.feed.submitted.isEmpty())
        }
    }

    @Test fun unknownQueuedRecoveryUsesItsOwnSnapshotAndOnlyReadsUntilTheExactInputAndReplyAppear() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val h = open()
            val draftOrigin = origin.copy(parent = "prompt")
            val request = stageQueued(h, claim = true)
            val id = requireNotNull(request.configuration?.queuedDraftId)
            val restored = NativeTurnSession(context, h.workspace, jobs, database)
            val queue = QueuedPromptSession(context, h.workspace, restored, jobs, database)
            val recovery = requireNotNull(queue.restore(account, h.workspace.workspaceGeneration))
            restored.restore(account, h.workspace.workspaceGeneration, recovery.composer, recovery.origin)
            queue.activate(account, h.workspace.workspaceGeneration)
            assertEquals(draftOrigin, recovery.origin)
            assertEquals(choice, recovery.composer.entry(draftOrigin).choice)
            assertEquals(ComposerAddress(account, conversation, "old"), restored.address)
            await { !restored.running }
            repeat(3) { queue.step(); await { !restored.running } }
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, restored.pending?.state)
            assertTrue(h.feed.submitted.isEmpty())
            // Simulate independent saved-history arrival, without invoking submit at all.
            h.feed.submitted += request
            h.feed.completed += request.operationId
            queue.step()
            await { !restored.occupied }
            queue.step()
            assertTrue(queue.items.isEmpty())
            assertEquals(QueuedPhase.FINISHED, store.inspect(account, account, id)?.phase)
            assertEquals("low", h.source.read(draftOrigin).choice?.effort)
            assertEquals(listOf(request), h.feed.submitted)
        }
    }

    @Test fun pausedReadyQueueRecoveryResumesOnlyTheOriginalBoundOperation() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val h = open()
            val request = stageQueued(h, claim = false)
            val id = requireNotNull(request.configuration?.queuedDraftId)
            store.pause(requireNotNull(store.inspect(account, account, id)).chain, QueuePause.USER)
            val restored = NativeTurnSession(context, h.workspace, jobs, database)
            val queue = QueuedPromptSession(context, h.workspace, restored, jobs, database)
            val recovery = requireNotNull(queue.restore(account, h.workspace.workspaceGeneration))
            restored.restore(account, h.workspace.workspaceGeneration, recovery.composer, recovery.origin)
            queue.activate(account, h.workspace.workspaceGeneration)
            repeat(3) { queue.step() }
            assertEquals(TurnState.READY, restored.pending?.state)
            assertTrue(h.feed.submitted.isEmpty())
            queue.resume(queue.items.single().chain)
            await { h.feed.submitted.size == 1 && restored.pending?.state == TurnState.ACKNOWLEDGED }
            assertEquals(listOf(request), h.feed.submitted)
            h.feed.finish(request)
            await { !restored.occupied }
            queue.step()
            assertTrue(queue.items.isEmpty())
            assertEquals(QueuedPhase.FINISHED, store.inspect(account, account, id)?.phase)
        }
    }
}
