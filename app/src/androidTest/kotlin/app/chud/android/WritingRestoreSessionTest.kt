package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal open class WritingRestoreFixtureFeed : WritingFixtureFeed() {
    init { library = true }
    val historical = WritingLibraryHistorical(WritingLibraryVersion("file-earlier", 1), "# Earlier document\n\nRestorable synthetic text.")
    val restores = mutableListOf<WritingSaveIntent>()
    override suspend fun writingLibraryHistory(scope: String, target: WritingLibraryTarget, cursor: String?) =
        WritingLibraryHistory(listOf(WritingLibraryRevision(libraryVersion, true), WritingLibraryRevision(historical.version, false)), null)
    override suspend fun writingLibraryHistorical(scope: String, target: WritingLibraryTarget, cursor: String?, version: WritingLibraryVersion): WritingLibraryHistorical {
        check(version == historical.version); return historical
    }
    override suspend fun restoreWriting(intent: WritingSaveIntent, cursor: String?, grant: suspend () -> Boolean): WritingSaveResult {
        check(intent.restoreVersion == historical.version && intent.target.library == "library-doc")
        beforePermission(); if (!grant()) throw ProviderReadFailure(409)
        afterPermission(intent)
        restores += intent
        if (intent.base.version != libraryVersion) return WritingSaveResult(false, true, true, 409, null)
        if (refused) return WritingSaveResult(false, true, true, 403, null)
        if (applySave) { libraryBody = historical.content; libraryVersion = WritingLibraryVersion("file-restored", libraryVersion.number + 1) }
        if (loseResponse) throw ProviderReadFailure(0)
        return WritingSaveResult(true, false, true, 200, null, libraryVersion.number)
    }
    fun current() = WritingLibraryObservation(libraryVersion, libraryBody)
}

class WritingRestoreSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private suspend fun until(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }
    private fun run(test: suspend CoroutineScope.(String) -> Unit) = runBlocking { withContext(Dispatchers.Main) {
        val directory = "writing-restore-fixture-${UUID.randomUUID()}"; val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { jobs.test(directory) } finally { jobs.cancel(); File(context.noBackupFilesDir, directory).deleteRecursively() }
    } }
    private suspend fun CoroutineScope.open(feed: WritingRestoreFixtureFeed, directory: String): Pair<NativeWorkspaceState, WritingSaveSession> {
        val workspace = NativeWorkspaceState(feed, this); workspace.refresh(); until { workspace.accountScope == feed.account }
        val session = WritingSaveSession(workspace, this, WritingSaveJournal(context, directory))
        session.bind(feed.account, workspace.workspaceGeneration); until { session.ready && !session.busy }
        return workspace to session
    }
    @Test fun explicitRestoreClaimsUnknownAndRetainsTheActualPartialReceipt() = run { directory ->
        val feed = WritingRestoreFixtureFeed(); val (_, session) = open(feed, directory)
        feed.afterPermission = { intent ->
            val stored = WritingSaveJournal(context, directory).read(intent.scope)!!
            assertEquals(WritingSavePhase.UNKNOWN, stored.phase); assertEquals(feed.historical.version, stored.intent.restoreVersion)
        }
        session.restoreVersion(feed.target(), feed.current(), feed.historical, "older")
        session.save(feed.target(), WritingSaveBase(writingBodyDigest(feed.libraryBody), feed.libraryVersion), "Must not race")
        until { !session.busy }
        assertEquals(1, feed.restores.size); assertTrue(feed.writes.isEmpty()); assertNull(session.pending)
        assertEquals(3L, session.completion?.restoredNumber); assertNull(session.completion?.receipt)
        assertNull(feed.restores.single().target.title); assertNull(feed.restores.single().target.variant)
        assertNull(WritingSaveJournal(context, directory).read(feed.account))
    }
    @Test fun responseLossRecoversByObservationWithoutAnotherRestore() = run { directory ->
        val feed = WritingRestoreFixtureFeed().apply { loseResponse = true }; val (workspace, first) = open(feed, directory)
        first.restoreVersion(feed.target(), feed.current(), feed.historical, null); until { !first.busy }; first.dispose()
        assertEquals(WritingSavePhase.UNKNOWN, WritingSaveJournal(context, directory).read(feed.account)?.phase)
        val recovered = WritingSaveSession(workspace, this, WritingSaveJournal(context, directory))
        recovered.bind(feed.account, workspace.workspaceGeneration); until { recovered.ready && !recovered.busy }
        recovered.restoreVersion(feed.target(), feed.current(), feed.historical, null); assertEquals(1, feed.restores.size)
        recovered.check(); until { !recovered.busy }
        assertNull(recovered.pending); assertEquals(feed.libraryVersion, recovered.completion?.receipt)
        assertEquals(1, feed.restores.size); assertEquals(1, feed.observationReads)
    }
    @Test fun anAlreadyEqualBodyAtTheUnchangedBaseVersionDoesNotConfirmRestore() = run { directory ->
        val feed = WritingRestoreFixtureFeed().apply { libraryBody = historical.content; loseResponse = true; applySave = false }
        val (_, session) = open(feed, directory)
        session.restoreVersion(feed.target(), feed.current(), feed.historical, null); until { !session.busy }
        session.check(); until { !session.busy }
        assertEquals(WritingSavePhase.UNKNOWN, session.pending?.phase); assertNull(session.completion); assertTrue(session.canReview); assertTrue(session.notice!!.contains("unchanged from before Restore"))
        feed.libraryVersion = WritingLibraryVersion("file-external", 3)
        session.check(); until { !session.busy }
        assertNull(session.pending); assertEquals(1, feed.restores.size)
    }
    @Test fun saveAndRestoreInstancesShareTheSameUnfinishedIntentAndStaleCancelCannotEraseIt() = run { directory ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = WritingRestoreFixtureFeed().apply {
            loseResponse = true
            beforePermission = { entered.complete(Unit); release.await() }
        }
        val (workspace, first) = open(feed, directory)
        val other = WritingSaveSession(workspace, this, WritingSaveJournal(context, directory))
        other.bind(feed.account, workspace.workspaceGeneration); until { other.ready && !other.busy }
        val current = feed.current(); first.restoreVersion(feed.target(), current, feed.historical, null)
        withTimeout(5_000) { entered.await() }
        other.save(feed.target(), WritingSaveBase(writingBodyDigest(feed.libraryBody), feed.libraryVersion), "Competing Save")
        until { !other.busy }; assertEquals(WritingSavePhase.READY, other.pending?.phase)
        release.complete(Unit); until { !first.busy }
        other.cancelUnsent(); until { !other.busy }
        assertEquals(WritingSavePhase.UNKNOWN, other.pending?.phase)
        assertEquals(WritingSavePhase.UNKNOWN, WritingSaveJournal(context, directory).read(feed.account)?.phase)
        assertEquals(1, feed.restores.size); assertTrue(feed.writes.isEmpty())
    }
    @Test fun receiptAfterAccountDepartureIsCommittedBeforeUiAndRecoveryNeverDispatches() = run { directory ->
        val feed = WritingRestoreFixtureFeed(); val (workspace, session) = open(feed, directory)
        feed.afterPermission = { feed.currentAccount = "b".repeat(64); workspace.refresh(); until { workspace.accountScope == feed.currentAccount } }
        session.restoreVersion(feed.target(), feed.current(), feed.historical, null); until { !session.busy }
        val journal = WritingSaveJournal(context, directory); val saved = journal.read(feed.account)!!
        assertEquals(WritingSavePhase.SAVED, saved.phase); assertEquals(3L, saved.restoredNumber); assertNull(saved.receipt)
        assertNull(session.completion)
        try { journal.acknowledge(saved.intent, null, 4); fail("A stale acknowledgment replaced the original receipt") } catch (_: IllegalStateException) {}
        assertEquals(3L, journal.read(feed.account)?.restoredNumber)
        feed.currentAccount = feed.account; workspace.refresh(); until { workspace.accountScope == feed.account }
        session.bind(null, workspace.workspaceGeneration); session.bind(feed.account, workspace.workspaceGeneration); until { session.ready && !session.busy }
        assertNull(session.pending); assertEquals(1, feed.restores.size); assertEquals(0, feed.observationReads)
    }
    @Test fun refusalRetiresTheIntentAndBeforePermissionAccountChangeLeavesOnlyReady() = run { directory ->
        val feed = WritingRestoreFixtureFeed().apply { refused = true }; val (workspace, session) = open(feed, directory)
        session.restoreVersion(feed.target(), feed.current(), feed.historical, null); until { !session.busy }
        assertNull(session.pending); assertNull(session.completion); assertEquals(1, feed.restores.size)
        feed.refused = false
        feed.beforePermission = { feed.currentAccount = "b".repeat(64); workspace.refresh(); until { workspace.accountScope == feed.currentAccount } }
        session.restoreVersion(feed.target(), feed.current(), feed.historical, null); until { !session.busy }
        assertEquals(1, feed.restores.size); assertEquals(WritingSavePhase.READY, WritingSaveJournal(context, directory).read(feed.account)?.phase)
    }
}
