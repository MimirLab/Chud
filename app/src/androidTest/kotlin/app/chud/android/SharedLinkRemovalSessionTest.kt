package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal open class SharedRemovalFixtureFeed : ProjectFixtureFeed() {
    val link = ProviderSharedLink("00000000-0000-4000-8000-000000000075", "Synthetic workshop notes", "2026-01-01T12:00:00Z", false)
    var present = true
    var applyRemoval = true
    var loseResponse = false
    var refuse = false
    var readFailure = false
    var currentAccount = account
    var beforePermission: suspend () -> Unit = {}
    val writes = mutableListOf<SharedLinkRemovalIntent>()
    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(currentAccount, emptyList(), null)
    override suspend fun sharedLinks(scope: String, offset: Int) = ProviderSharedLinkPage(if (present) listOf(link) else emptyList(), null)
    override suspend fun removeSharedLink(intent: SharedLinkRemovalIntent, grant: suspend () -> Boolean): ReplyShareDeleteResult {
        beforePermission()
        if (!grant()) throw ProviderReadFailure(0)
        writes += intent
        if (refuse) return ReplyShareDeleteResult(true, true, 403)
        if (applyRemoval) present = false
        if (loseResponse) throw ProviderReadFailure(0)
        return ReplyShareDeleteResult(false, true, 204)
    }
    override suspend fun sharedLinkRemoval(scope: String, id: String, workspaceLink: Boolean): SharedLinkRemovalState {
        assertEquals(link.id, id); assertEquals(link.workspaceLink, workspaceLink)
        if (readFailure) throw ProviderReadFailure(503)
        return if (present) SharedLinkRemovalState.SHARED else SharedLinkRemovalState.REMOVED
    }
}

class SharedLinkRemovalSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun until(test: () -> Boolean) = withTimeout(8_000) { while (!test()) delay(5) }
    private fun run(test: suspend CoroutineScope.(String) -> Unit) = runBlocking { withContext(Dispatchers.Main) {
        val name = "shared-removal-fixture-${UUID.randomUUID()}"
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { jobs.test(name) } finally { jobs.cancel(); File(context.noBackupFilesDir, name).deleteRecursively() }
    } }
    private suspend fun CoroutineScope.open(feed: SharedRemovalFixtureFeed, name: String, removed: (String) -> Unit = {}): Pair<NativeWorkspaceState, SharedLinkRemovalSession> {
        val workspace = NativeWorkspaceState(feed, this)
        workspace.refresh(); until { workspace.accountScope != null }
        val session = SharedLinkRemovalSession(workspace, this, SharedLinkRemovalJournal(context, name), removed)
        session.bind(feed.account, workspace.workspaceGeneration); until { session.ready && !session.busy }
        session.open(feed.link)
        return workspace to session
    }

    @Test fun explicitRemovalUsesOneClaimAndIndependentReadback() = run { name ->
        val feed = SharedRemovalFixtureFeed(); val removed = mutableListOf<String>()
        val (_, session) = open(feed, name, removed::add)
        assertTrue(session.canRemove); assertTrue(feed.writes.isEmpty())
        session.remove(); session.remove(); until { !session.busy }
        assertEquals(1, feed.writes.size); assertEquals(listOf(feed.link.id), removed)
        assertNull(session.pending); assertFalse(session.dialog)
        assertNull(SharedLinkRemovalJournal(context, name).read(feed.account))
    }

    @Test fun lostResponseRestoresAndChecksWithoutSendingAgain() = run { name ->
        val feed = SharedRemovalFixtureFeed().apply { loseResponse = true }
        val (workspace, session) = open(feed, name)
        session.remove(); until { !session.busy }
        assertEquals(SharedLinkRemovalPhase.UNKNOWN, session.pending?.phase)
        session.dispose()
        val removed = mutableListOf<String>()
        val restored = SharedLinkRemovalSession(workspace, this, SharedLinkRemovalJournal(context, name), removed::add)
        restored.bind(feed.account, workspace.workspaceGeneration); until { restored.ready && !restored.busy }
        restored.reopen(); restored.remove()
        assertEquals(1, feed.writes.size); assertFalse(restored.canRemove)
        restored.check(); until { !restored.busy }
        assertEquals(1, feed.writes.size); assertEquals(listOf(feed.link.id), removed); assertNull(restored.pending)
    }

    @Test fun aStillSharedUnknownNeedsAReadAndAnotherExplicitRemoval() = run { name ->
        val feed = SharedRemovalFixtureFeed().apply { applyRemoval = false; loseResponse = true }
        val (_, session) = open(feed, name)
        session.remove(); until { !session.busy }
        val original = requireNotNull(session.pending).intent
        session.remove(); assertEquals(1, feed.writes.size)
        session.check(); until { !session.busy }
        assertTrue(session.canRemove); assertEquals(1, feed.writes.size)
        feed.applyRemoval = true; feed.loseResponse = false
        session.remove(); until { !session.busy }
        assertEquals(2, feed.writes.size)
        assertNotEquals(original.operation, feed.writes.last().operation)
        assertNull(session.pending)
    }

    @Test fun closingBeforePermissionLeavesAnUnsentCancellableRecord() = run { name ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = SharedRemovalFixtureFeed().apply { beforePermission = { entered.complete(Unit); release.await() } }
        val (_, session) = open(feed, name)
        session.remove(); entered.await(); session.close(); release.complete(Unit); until { !session.busy }
        assertTrue(feed.writes.isEmpty()); assertEquals(SharedLinkRemovalPhase.READY, session.pending?.phase)
        session.cancelUnsent(); until { !session.busy }
        assertNull(session.pending); assertTrue(feed.present)
    }

    @Test fun accountChangeBeforePermissionCannotDeleteInEitherWorkspace() = run { name ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = SharedRemovalFixtureFeed().apply {
            beforePermission = { entered.complete(Unit); withContext(NonCancellable) { release.await() } }
        }
        val (workspace, session) = open(feed, name)
        session.remove(); entered.await()
        feed.currentAccount = "b".repeat(64); workspace.refresh(); until { workspace.accountScope == feed.currentAccount }
        session.bind(feed.currentAccount, workspace.workspaceGeneration)
        release.complete(Unit); until { session.ready && !session.busy }
        delay(30)
        assertTrue(feed.writes.isEmpty()); assertNull(session.pending); assertFalse(session.dialog)
        assertNotNull(SharedLinkRemovalJournal(context, name).read(feed.account))
        assertNull(SharedLinkRemovalJournal(context, name).read(feed.currentAccount))
    }

    @Test fun aFailedReadKeepsTheUnknownReceiptAndDoesNotClaimSuccess() = run { name ->
        val feed = SharedRemovalFixtureFeed().apply { loseResponse = true }
        val removed = mutableListOf<String>(); val (_, session) = open(feed, name, removed::add)
        session.remove(); until { !session.busy }
        feed.readFailure = true; session.check(); until { !session.busy }
        assertTrue(removed.isEmpty()); assertEquals(SharedLinkRemovalPhase.UNKNOWN, session.pending?.phase)
        assertFalse(session.canRemove); assertEquals(1, feed.writes.size)
    }

    @Test fun definitiveRefusalCanBeRetriedExplicitlyAndDoesNotRemoveTheRow() = run { name ->
        val feed = SharedRemovalFixtureFeed().apply { refuse = true }
        val removed = mutableListOf<String>(); val (_, session) = open(feed, name, removed::add)
        session.remove(); until { !session.busy }
        assertNull(session.pending); assertTrue(removed.isEmpty()); assertTrue(feed.present)
        assertNotNull(session.error); assertTrue(session.canRemove); assertEquals(1, feed.writes.size)
    }

    @Test fun independentJournalInstancesCannotClaimTwiceOrClearAnotherOperation() = run { name ->
        val first = SharedLinkRemovalJournal(context, name); val second = SharedLinkRemovalJournal(context, name)
        val intent = SharedLinkRemovalIntent("a".repeat(64), 1, UUID.randomUUID().toString(), "00000000-0000-4000-8000-000000000075", false)
        first.stage(intent)
        val claims = coroutineScope { listOf(async { first.claim(intent) }, async { second.claim(intent) }).awaitAll() }
        assertEquals(1, claims.count { it }); assertEquals(SharedLinkRemovalPhase.UNKNOWN, first.read(intent.scope)?.phase)
        assertFalse(second.clear(intent.copy(operation = UUID.randomUUID().toString())))
        assertFalse(second.clear(intent, onlyReady = true))
        assertNotNull(first.read(intent.scope)); assertNull(first.read("b".repeat(64)))
        val bytes = File(context.noBackupFilesDir, name).listFiles()!!.single().readBytes()
        assertFalse(bytes.toString(Charsets.UTF_8).contains(intent.id))
    }

    @Test fun aStaleReadyViewCannotDiscardAnOperationAnotherViewAlreadyDispatched() = run { name ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = SharedRemovalFixtureFeed().apply {
            applyRemoval = false; loseResponse = true
            beforePermission = { entered.complete(Unit); release.await() }
        }
        val (workspace, first) = open(feed, name)
        first.remove(); entered.await()
        val second = SharedLinkRemovalSession(workspace, this, SharedLinkRemovalJournal(context, name)) {}
        second.bind(feed.account, workspace.workspaceGeneration); until { second.ready && !second.busy }
        second.open(feed.link)
        assertEquals(SharedLinkRemovalPhase.READY, second.pending?.phase)
        release.complete(Unit); until { !first.busy }
        assertEquals(1, feed.writes.size)
        second.remove(); until { !second.busy }
        assertEquals("stale Ready must preserve the other view's uncertain dispatch", 1, feed.writes.size)
        assertEquals(SharedLinkRemovalPhase.UNKNOWN, second.pending?.phase)
    }
}
