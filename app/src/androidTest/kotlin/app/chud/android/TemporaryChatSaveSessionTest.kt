package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal open class TemporarySaveFixtureFeed : ProjectFixtureFeed() {
    val sourceId = "00000000-0000-4000-8000-000000000081"
    val savedId = "00000000-0000-4000-8000-000000000082"
    var currentAccount = account
    var loseResponse = false
    var denySavedRead = false
    var wrongSavedBody = false
    var convertedOriginal = false
    var result = TemporaryChatSaveResult(savedId)
    var savedReads = 0
    var beforePermission: suspend () -> Unit = {}
    var beforeSavedRead: suspend () -> Unit = {}
    val writes = mutableListOf<TemporaryChatSaveIntent>()
    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(currentAccount, emptyList(), null)
    override suspend fun streamStatus(id: String, scope: String) = ProviderStreamStatus.COMPLETE
    override suspend fun thread(id: String, scope: String): ProviderThread {
        if (id == savedId) {
            savedReads++; beforeSavedRead()
            if (denySavedRead) throw ProviderReadFailure(403)
        }
        return ProviderResponse.parse("""{"scope":"$scope","payload":{"conversation_id":"$id","title":"Synthetic workshop chat",
            "is_temporary_chat":${id == sourceId && !convertedOriginal},"gizmo_id":null,"chud_privacy":{"restricted":false},"is_archived":false,"current_node":"reply",
            "mapping":{"prompt":{"parent":null,"message":{"id":"prompt","author":{"role":"user"},"content":{"content_type":"text","parts":["A synthetic question"]}}},
            "reply":{"parent":"prompt","message":{"id":"reply","author":{"role":"assistant"},"content":{"content_type":"text","parts":["${if (id == savedId && wrongSavedBody) "Changed answer" else "A synthetic answer"}"]},"end_turn":true}}}}}""").thread(id)
    }
    override suspend fun saveTemporaryChat(intent: TemporaryChatSaveIntent, grant: suspend () -> Boolean): TemporaryChatSaveResult {
        beforePermission()
        if (!grant()) throw ProviderReadFailure(409)
        writes += intent
        if (loseResponse) throw ProviderReadFailure(0)
        if (result.conversation == sourceId) convertedOriginal = true
        return result
    }
}

class TemporaryChatSaveSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun until(test: () -> Boolean) = withTimeout(8_000) { while (!test()) delay(5) }
    private fun run(test: suspend CoroutineScope.(String) -> Unit) = runBlocking { withContext(Dispatchers.Main.immediate) {
        val name = "temporary-save-fixture-${UUID.randomUUID()}"
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { jobs.test(name) } finally { jobs.cancel(); File(context.noBackupFilesDir, name).deleteRecursively() }
    } }
    private suspend fun CoroutineScope.open(feed: TemporarySaveFixtureFeed, name: String): Pair<NativeWorkspaceState, TemporaryChatSaveSession> {
        val workspace = NativeWorkspaceState(feed, this); workspace.refresh(); until { workspace.accountScope != null }
        workspace.open(ProviderConversation(feed.sourceId, "Synthetic temporary chat")); until { workspace.thread != null }
        val session = TemporaryChatSaveSession(workspace, this, TemporaryChatSaveJournal(context, name)) { true }
        session.bind(feed.account, workspace.workspaceGeneration); until { session.ready && !session.busy }
        session.view(feed.sourceId, "reply"); session.open(requireNotNull(workspace.thread?.temporarySaveTarget()))
        return workspace to session
    }
    @Test fun returnedDifferentIdentityIsCheckpointedBeforeIndependentReadAndExplicitOpening() = run { name ->
        val feed = TemporarySaveFixtureFeed().apply { denySavedRead = true }
        val (workspace, session) = open(feed, name); session.save(); until { !session.busy }
        assertEquals(1, feed.writes.size); assertEquals(feed.sourceId, workspace.selected?.id)
        val receipt = TemporaryChatSaveJournal(context, name).read(feed.account)
        assertEquals(TemporaryChatSavePhase.RECEIPT, receipt?.phase); assertEquals(feed.savedId, receipt?.conversation)
        feed.denySavedRead = false; session.check(); until { !session.busy }
        assertEquals(TemporaryChatSavePhase.CONFIRMED, session.pending?.phase)
        session.openSaved(); until { !session.busy }
        until { workspace.thread?.id == feed.savedId }
        assertEquals(feed.savedId, workspace.selected?.id); assertEquals(false, workspace.thread?.privacy?.temporary)
        assertEquals("reply", workspace.thread?.selectedHead); assertNull(session.pending); assertEquals(1, feed.writes.size)
        val journal = TemporaryChatSaveJournal(context, name)
        assertEquals(TemporaryChatSavePhase.RESOLVED, journal.read(feed.account)?.phase)
        assertFalse(journal.claim(requireNotNull(receipt).intent))
    }
    @Test fun sameIdentityConversionIsVerifiedAndKeepsTheNativeReader() = run { name ->
        val feed = TemporarySaveFixtureFeed().apply { result = TemporaryChatSaveResult(sourceId) }
        val (workspace, session) = open(feed, name); session.save(); until { !session.busy }
        assertEquals(TemporaryChatSavePhase.CONFIRMED, session.pending?.phase)
        assertEquals(feed.sourceId, session.pending?.conversation)
        session.openSaved(); until { !session.busy }; until { workspace.thread?.privacy?.temporary == false }
        assertEquals(feed.sourceId, workspace.selected?.id); assertEquals(1, feed.writes.size)
    }
    @Test fun anAlreadyConfirmedKnownChatCanOpenAfterItsContentEvolves() = run { name ->
        val feed = TemporarySaveFixtureFeed(); val (workspace, session) = open(feed, name)
        session.save(); until { !session.busy }; assertEquals(TemporaryChatSavePhase.CONFIRMED, session.pending?.phase)
        feed.wrongSavedBody = true; session.openSaved(); until { !session.busy }; until { workspace.thread?.id == feed.savedId }
        assertEquals(feed.savedId, workspace.selected?.id); assertNull(session.pending); assertEquals(1, feed.writes.size)
    }
    @Test fun unknownRestoresAsReadOnlyAndNeverPostsAgainUntilSeparateExplicitHistoryReview() = run { name ->
        val feed = TemporarySaveFixtureFeed().apply { loseResponse = true }
        val (workspace, session) = open(feed, name); session.save(); until { !session.busy }; session.dispose()
        val old = requireNotNull(TemporaryChatSaveJournal(context, name).read(feed.account))
        val restored = TemporaryChatSaveSession(workspace, this, TemporaryChatSaveJournal(context, name)) { true }
        restored.bind(feed.account, workspace.workspaceGeneration); until { restored.ready && !restored.busy }
        restored.view(feed.sourceId, "reply"); restored.reopen(); restored.save(); restored.check(); until { !restored.busy }
        assertEquals(1, feed.writes.size); assertEquals(TemporaryChatSavePhase.UNKNOWN, restored.pending?.phase)
        assertFalse(restored.canSave)
        restored.finishReview(); until { !restored.busy }
        val journal = TemporaryChatSaveJournal(context, name)
        assertEquals(TemporaryChatSavePhase.REVIEWED, journal.read(feed.account)?.phase); assertFalse(journal.claim(old.intent))
        feed.loseResponse = false; restored.open(old.intent.target); restored.save(); until { !restored.busy }
        assertEquals(2, feed.writes.size); assertNotEquals(old.intent.operation, feed.writes.last().operation)
    }
    @Test fun changedReturnedBranchRetainsReceiptWithoutAcceptingOrFindingAChatByEqualTitle() = run { name ->
        val feed = TemporarySaveFixtureFeed().apply { wrongSavedBody = true }
        val (workspace, session) = open(feed, name); session.save(); until { !session.busy }
        assertEquals(TemporaryChatSavePhase.RECEIPT, session.pending?.phase); assertEquals(feed.sourceId, workspace.selected?.id)
        session.openSaved(); session.save(); until { !session.busy }; assertEquals(1, feed.writes.size)
        feed.wrongSavedBody = false; session.check(); until { !session.busy }
        assertEquals(TemporaryChatSavePhase.CONFIRMED, session.pending?.phase)
    }
    @Test fun aChangedReceivedChatCanBeReviewedNativelyWithoutConfirmationOrAnotherPost() = run { name ->
        val feed = TemporarySaveFixtureFeed().apply { wrongSavedBody = true }
        val (workspace, session) = open(feed, name); session.save(); until { !session.busy }
        val received = requireNotNull(session.pending); assertEquals(TemporaryChatSavePhase.RECEIPT, received.phase)
        session.reviewReturnedChat(); until { workspace.thread?.id == feed.savedId }
        assertEquals(TemporaryChatSavePhase.RECEIPT, session.pending?.phase); assertEquals(1, feed.writes.size)
        session.reopen(); session.finishReview(); until { !session.busy }
        val record = requireNotNull(TemporaryChatSaveJournal(context, name).read(feed.account))
        assertEquals(TemporaryChatSavePhase.REVIEWED, record.phase); assertEquals(feed.savedId, record.conversation)
        assertFalse(TemporaryChatSaveJournal(context, name).claim(received.intent)); assertEquals(1, feed.writes.size)
        assertNull(session.pending)
    }
    @Test fun staleReviewCannotDowngradeAnotherInstancesConfirmedReceipt() = run { name ->
        val feed = TemporarySaveFixtureFeed(); val (_, session) = open(feed, name)
        val intent = TemporaryChatSaveIntent(feed.account, UUID.randomUUID().toString(), requireNotNull(session.target))
        val one = TemporaryChatSaveJournal(context, name); val two = TemporaryChatSaveJournal(context, name)
        one.stage(intent); assertTrue(one.claim(intent)); one.receipt(intent, TemporaryChatSaveResult(feed.savedId))
        two.confirm(intent, "reply")
        assertTrue(runCatching { one.finishReview(intent, TemporaryChatSavePhase.RECEIPT) }.exceptionOrNull() is IllegalStateException)
        assertEquals(TemporaryChatSavePhase.CONFIRMED, two.read(feed.account)?.phase)
        assertFalse(one.claim(intent)); assertTrue(feed.writes.isEmpty())
    }
    @Test fun leavingTheSelectedBranchBeforePermissionCannotDispatch() = run { name ->
        val feed = TemporarySaveFixtureFeed(); val (_, session) = open(feed, name)
        feed.beforePermission = { session.view(null, null) }
        session.save(); until { !session.busy }
        assertTrue(feed.writes.isEmpty()); assertEquals(TemporaryChatSavePhase.READY, session.pending?.phase)
        session.cancelUnsent(); until { !session.busy }
        assertEquals(TemporaryChatSavePhase.CANCELLED, TemporaryChatSaveJournal(context, name).read(feed.account)?.phase)
    }
    @Test fun readyRestorationNeedsExplicitSaveAndCrossInstanceClaimIsSingleUse() = run { name ->
        val feed = TemporarySaveFixtureFeed(); val (workspace, first) = open(feed, name)
        val intent = TemporaryChatSaveIntent(feed.account, UUID.randomUUID().toString(), requireNotNull(first.target))
        val one = TemporaryChatSaveJournal(context, name); val two = TemporaryChatSaveJournal(context, name)
        one.stage(intent); first.restore(); until { !first.busy }
        assertTrue(feed.writes.isEmpty()); assertEquals(TemporaryChatSavePhase.READY, first.pending?.phase)
        val claims = coroutineScope { listOf(async { one.claim(intent) }, async { two.claim(intent) }).awaitAll() }
        assertEquals(1, claims.count { it }); assertEquals(TemporaryChatSavePhase.UNKNOWN, two.read(feed.account)?.phase)
        first.restore(); until { !first.busy }; first.save(); assertTrue(feed.writes.isEmpty())
        assertEquals(feed.sourceId, workspace.selected?.id)
    }
    @Test fun lateAccountChangeKeepsTheOldReceiptAndCannotPublishItIntoTheNewWorkspace() = run { name ->
        val feed = TemporarySaveFixtureFeed(); val (workspace, session) = open(feed, name)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        feed.beforeSavedRead = { entered.complete(Unit); release.await() }
        session.save(); withTimeout(5_000) { entered.await() }
        assertEquals(TemporaryChatSavePhase.RECEIPT, TemporaryChatSaveJournal(context, name).read(feed.account)?.phase)
        feed.currentAccount = "b".repeat(64); workspace.refresh(); until { workspace.accountScope == feed.currentAccount }
        session.bind(feed.currentAccount, workspace.workspaceGeneration); until { session.ready && !session.busy }; release.complete(Unit)
        assertNull(session.pending); assertEquals(1, feed.writes.size)
        assertEquals(TemporaryChatSavePhase.RECEIPT, TemporaryChatSaveJournal(context, name).read(feed.account)?.phase)
        assertNull(TemporaryChatSaveJournal(context, name).read(feed.currentAccount))
    }
}
