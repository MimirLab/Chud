package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal open class DeleteFixtureFeed : ProjectFixtureFeed() {
    val chat = ProviderConversation("00000000-0000-4000-8000-000000000076", "Synthetic workshop chat")
    var present = true
    var applyDeletion = true
    var outcome = ConversationDeleteOutcome.DELETED
    var loseResponse = false
    var readFailure = false
    var filesAvailable = true
    var currentAccount = account
    var beforePermission: suspend () -> Unit = {}
    val writes = mutableListOf<ConversationDeleteIntent>()
    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(currentAccount, if (present) listOf(chat) else emptyList(), null)
    override suspend fun thread(id: String, scope: String) = ProviderThread(id, chat.title, emptyList(), null, emptyMap(), archived = false)
    override suspend fun conversationDeleteOptions(scope: String) = filesAvailable
    override suspend fun deleteConversation(intent: ConversationDeleteIntent, grant: suspend () -> Boolean): ConversationDeleteOutcome {
        beforePermission()
        if (!grant()) throw ProviderReadFailure(409)
        writes += intent
        if (applyDeletion && outcome != ConversationDeleteOutcome.REFUSED) present = false
        if (loseResponse) throw ProviderReadFailure(0)
        return outcome
    }
    override suspend fun conversationDeletion(scope: String, id: String): ConversationDeletionState {
        assertEquals(chat.id, id)
        if (readFailure) throw ProviderReadFailure(404)
        return if (present) ConversationDeletionState.PRESENT else ConversationDeletionState.DELETED
    }
}

class ConversationDeleteSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun until(test: () -> Boolean) = withTimeout(8_000) { while (!test()) delay(5) }
    private fun run(test: suspend CoroutineScope.(String) -> Unit) = runBlocking { withContext(Dispatchers.Main) {
        val name = "delete-fixture-${UUID.randomUUID()}"
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { jobs.test(name) } finally { jobs.cancel(); File(context.noBackupFilesDir, name).deleteRecursively(); context.deleteDatabase("$name.db") }
    } }
    private suspend fun CoroutineScope.open(feed: DeleteFixtureFeed, name: String, cleanup: suspend (String, Long, String) -> Unit = { _, _, _ -> }): Pair<NativeWorkspaceState, ConversationDeleteSession> {
        val workspace = NativeWorkspaceState(feed, this)
        workspace.refresh(); until { workspace.accountScope != null }
        val session = ConversationDeleteSession(workspace, this, ConversationDeleteJournal(context, name)) { account, generation, id ->
            workspace.applyConversationDeletion(account, generation, id); cleanup(account, generation, id)
        }
        session.bind(feed.account, workspace.workspaceGeneration); until { session.ready && !session.busy }
        session.open(requireNotNull(workspace.deleteTarget(feed.chat))); until { !session.busy }
        return workspace to session
    }
    @Test fun confirmationDeletesOnceAndRejectsLateHistoryAndReaderResults() = run { name ->
        val feed = DeleteFixtureFeed(); val (workspace, session) = open(feed, name)
        workspace.open(feed.chat); until { workspace.thread != null }
        assertTrue(session.canDelete); assertTrue(feed.writes.isEmpty())
        session.chooseFiles(false); session.delete(); session.delete(); until { !session.busy }
        assertEquals(1, feed.writes.size); assertFalse(feed.writes.single().deleteFiles)
        assertNull(workspace.selected); assertNull(workspace.thread); assertTrue(workspace.conversations.isEmpty())
        feed.present = true; workspace.refresh(); until { workspace.accountScope != null && !workspace.loading }
        assertTrue(workspace.conversations.isEmpty())
        workspace.open(feed.chat); assertNull(workspace.selected)
        workspace.displayTurn(feed.account, workspace.workspaceGeneration, feed.thread(feed.chat.id, feed.account))
        assertNull(workspace.selected); assertNull(session.pending)
    }
    @Test fun uncertainDeletionRestoresAndOnlyChecksWithoutSendingAgain() = run { name ->
        val feed = DeleteFixtureFeed().apply { loseResponse = true }
        val (workspace, first) = open(feed, name)
        first.delete(); until { !first.busy }; assertEquals(ConversationDeletePhase.UNKNOWN, first.pending?.phase); first.dispose()
        var cleaned = false
        val restored = ConversationDeleteSession(workspace, this, ConversationDeleteJournal(context, name)) { _, _, _ -> cleaned = true }
        restored.bind(feed.account, workspace.workspaceGeneration); until { restored.ready && !restored.busy }
        restored.reopen(); restored.delete(); assertEquals(1, feed.writes.size); assertFalse(restored.canDelete)
        restored.check(); until { !restored.busy }
        assertTrue(cleaned); assertNull(restored.pending); assertEquals(1, feed.writes.size)
    }
    @Test fun stillPresentRequiresCheckingAndAnotherExplicitConfirmation() = run { name ->
        val feed = DeleteFixtureFeed().apply { applyDeletion = false; outcome = ConversationDeleteOutcome.UNKNOWN }
        val (_, session) = open(feed, name)
        session.delete(); until { !session.busy }; val original = requireNotNull(session.pending).intent
        session.delete(); assertEquals(1, feed.writes.size)
        session.check(); until { !session.busy }; assertTrue(session.canDelete); assertEquals(1, feed.writes.size)
        feed.outcome = ConversationDeleteOutcome.DELETED; feed.applyDeletion = true
        session.delete(); until { !session.busy }
        assertEquals(2, feed.writes.size); assertNotEquals(original.operation, feed.writes.last().operation); assertNull(session.pending)
    }
    @Test fun unqualifiedMissingReadDoesNotClaimDeletionOrEnableReplay() = run { name ->
        val feed = DeleteFixtureFeed().apply { loseResponse = true }
        val (_, session) = open(feed, name)
        session.delete(); until { !session.busy }; feed.readFailure = true
        session.check(); until { !session.busy }
        assertEquals(ConversationDeletePhase.UNKNOWN, session.pending?.phase); assertFalse(session.canDelete); assertEquals(1, feed.writes.size)
    }
    @Test fun confirmedDeletionSurvivesFailedCleanupAndRestoresLocalWorkOnly() = run { name ->
        val feed = DeleteFixtureFeed()
        val (workspace, session) = open(feed, name) { _, _, _ -> error("Synthetic disk failure") }
        session.delete(); until { !session.busy }; assertEquals(ConversationDeletePhase.DELETED, session.pending?.phase)
        session.dispose(); var cleaned = false
        val restored = ConversationDeleteSession(workspace, this, ConversationDeleteJournal(context, name)) { _, _, _ -> cleaned = true }
        restored.bind(feed.account, workspace.workspaceGeneration); until { restored.ready && !restored.busy }
        assertTrue(cleaned); assertNull(restored.pending); assertEquals(1, feed.writes.size)
    }
    @Test fun accountChangeBeforePermissionCannotDeleteAndPreservesReadyReceipt() = run { name ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = DeleteFixtureFeed().apply { beforePermission = { entered.complete(Unit); withContext(NonCancellable) { release.await() } } }
        val (workspace, session) = open(feed, name)
        session.delete(); entered.await(); feed.currentAccount = "b".repeat(64); workspace.refresh()
        until { workspace.accountScope == feed.currentAccount }
        session.bind(feed.currentAccount, workspace.workspaceGeneration); release.complete(Unit); until { session.ready && !session.busy }
        delay(30); assertTrue(feed.writes.isEmpty()); assertNull(session.pending)
        assertEquals(ConversationDeletePhase.READY, ConversationDeleteJournal(context, name).read(feed.account)?.phase)
    }
    @Test fun closingBeforePermissionLeavesOnlyAnUnsentCancellableRecord() = run { name ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = DeleteFixtureFeed().apply { beforePermission = { entered.complete(Unit); release.await() } }
        val (_, session) = open(feed, name)
        session.delete(); entered.await(); session.close(); release.complete(Unit); until { !session.busy }
        assertTrue(feed.writes.isEmpty()); assertEquals(ConversationDeletePhase.READY, session.pending?.phase)
        session.cancelUnsent(); until { !session.busy }; assertNull(session.pending)
    }
    @Test fun projectCacheInvalidationFailureKeepsConfirmedCleanupPending() = run { name ->
        val feed = DeleteFixtureFeed()
        var failInvalidation = true
        val cache = object : ProjectCache {
            override suspend fun load(scope: String): CachedProjects? = null
            override suspend fun save(scope: String, value: CachedProjects) {}
            override suspend fun invalidate(scope: String) { if (failInvalidation) error("Synthetic disk failure") }
        }
        val workspace = NativeWorkspaceState(feed, this, cache)
        workspace.refresh(); until { workspace.accountScope != null }
        val session = ConversationDeleteSession(workspace, this, ConversationDeleteJournal(context, name), workspace::applyConversationDeletion)
        session.bind(feed.account, workspace.workspaceGeneration); until { session.ready && !session.busy }
        session.open(requireNotNull(workspace.deleteTarget(feed.chat))); until { !session.busy }
        session.delete(); until { !session.busy }
        assertEquals(ConversationDeletePhase.DELETED, session.pending?.phase)
        failInvalidation = false; session.check(); until { !session.busy }
        assertNull(session.pending); assertEquals(1, feed.writes.size)
    }
    @Test fun deletionPausesOnlyTheQueueThatDependsOnTheDeletedConversation() = run { name ->
        val account = "a".repeat(64)
        val deleted = "00000000-0000-4000-8000-000000000076"
        val other = "00000000-0000-4000-8000-000000000078"
        withContext(Dispatchers.IO) {
            val store = QueuedPromptStore(context, "$name.db")
            for (id in listOf(deleted, other)) {
                val dependency = QueueDependency.Remote(QueuedReplyAnchor(id, "prompt", "source", "progress", "tpp", RemoteTurnIdentity(exchange = "exchange", turn = "task", chime = 3)))
                val draft = QueuedDraft(UUID.randomUUID().toString(), "Synthetic queued message", ComposerAddress(account, id, "head"),
                    ComposerModelChoice("synthetic-model", "Synthetic model"), true, null, emptyList())
                store.enqueue(account, account, dependency, draft)
            }
            store.pauseConversation(account, deleted)
            val rows = store.list(account, account)
            assertEquals(2, rows.size)
            assertEquals(QueuePause.CONTEXT, rows.single { (it.chain.dependency as QueueDependency.Remote).anchor.conversation == deleted }.chain.pause)
            assertNull(rows.single { (it.chain.dependency as QueueDependency.Remote).anchor.conversation == other }.chain.pause)
        }
    }
    @Test fun unavailableFileCleanupStaysUncheckedAndRefusalKeepsTheChat() = run { name ->
        val feed = DeleteFixtureFeed().apply { filesAvailable = false; outcome = ConversationDeleteOutcome.REFUSED }
        val (workspace, session) = open(feed, name)
        session.chooseFiles(true); assertFalse(session.deleteFiles); session.delete(); until { !session.busy }
        assertFalse(feed.writes.single().deleteFiles); assertNull(session.pending); assertEquals(listOf(feed.chat), workspace.conversations)
    }
    @Test fun staleReadyCannotEraseAnotherViewsUncertainDispatch() = run { name ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = DeleteFixtureFeed().apply { outcome = ConversationDeleteOutcome.UNKNOWN; applyDeletion = false
            beforePermission = { entered.complete(Unit); release.await() } }
        val (workspace, first) = open(feed, name); first.delete(); entered.await()
        val second = ConversationDeleteSession(workspace, this, ConversationDeleteJournal(context, name)) { _, _, _ -> }
        second.bind(feed.account, workspace.workspaceGeneration); until { second.ready && !second.busy }
        second.reopen(); until { !second.busy }
        release.complete(Unit); until { !first.busy }
        second.delete(); until { !second.busy }
        assertEquals(1, feed.writes.size); assertEquals(ConversationDeletePhase.UNKNOWN, second.pending?.phase)
    }
    @Test fun aStalePresentReviewCannotEraseConfirmedCleanupOrDispatchAgain() = run { name ->
        val feed = DeleteFixtureFeed().apply { outcome = ConversationDeleteOutcome.UNKNOWN; applyDeletion = false }
        val (_, session) = open(feed, name)
        session.delete(); until { !session.busy }; session.check(); until { !session.busy }
        assertTrue(session.canDelete)
        ConversationDeleteJournal(context, name).confirm(requireNotNull(session.pending).intent)
        session.delete(); until { !session.busy }
        assertEquals(1, feed.writes.size); assertEquals(ConversationDeletePhase.DELETED, session.pending?.phase)
    }
    @Test fun cacheCleanupCannotCrossToAnotherWorkspaceWhileHydrationFinishes() = run { _ ->
        val feed = DeleteFixtureFeed(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val invalidated = mutableListOf<String>()
        val cache = object : ProjectCache {
            override suspend fun load(scope: String): CachedProjects? {
                if (scope == feed.account) { entered.complete(Unit); withContext(NonCancellable) { release.await() } }
                return null
            }
            override suspend fun save(scope: String, value: CachedProjects) {}
            override suspend fun invalidate(scope: String) { invalidated += scope }
        }
        val directory = ProjectDirectory(feed, this, cache) { error("Unexpected invalidation") }
        directory.bind(feed.account, 1); entered.await()
        val deletion = async { runCatching { directory.forgetConversation(feed.account, 1, feed.chat.id) } }
        yield(); directory.bind("b".repeat(64), 2); release.complete(Unit)
        assertTrue(deletion.await().isFailure); assertTrue(invalidated.isEmpty())
    }
    @Test fun retirementPreservesUnknownStateAndPreventsAReadyDispatch() = run { name ->
        val account = "a".repeat(64); val conversation = "00000000-0000-4000-8000-000000000076"
        val turnScope = TurnScope(ConversationKey(account, account, conversation), 1)
        val request = TurnRequest("00000000-0000-4000-8000-000000000077", turnScope, "synthetic-parent", "Synthetic draft")
        withContext(Dispatchers.IO) { SqliteTurnJournal(context, "$name.db").use { journal ->
            journal.activate(turnScope); journal.stage(request); journal.retireConversation(account, conversation)
            assertNull(journal.claim(turnScope, request.operationId)); assertNull(journal.unfinished(account))
            assertEquals(TurnState.READY, journal.inspectFrozen(turnScope, request.operationId)?.state)
            val unknown = request.copy(operationId = "00000000-0000-4000-8000-000000000079")
            journal.stage(unknown); assertNotNull(journal.claim(turnScope, unknown.operationId))
            journal.retireConversation(account, conversation)
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, journal.inspectFrozen(turnScope, unknown.operationId)?.state)
            assertNull(journal.claim(turnScope, unknown.operationId)); assertNull(journal.unfinished(account))
        } }
    }
}
