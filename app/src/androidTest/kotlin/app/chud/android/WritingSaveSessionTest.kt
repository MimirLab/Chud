package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal open class WritingFixtureFeed : ProjectFixtureFeed() {
    val conversation = "00000000-0000-4000-8000-000000000088"
    var body = "# Workshop notes\n\nSynthetic document."
    var library = false
    var rawEmail = false
    var emailHeaders: app.chud.core.WritingEmailHeaders? = null
    var libraryBody = "# Library document\n\nCurrent synthetic Library text."
    var libraryVersion = WritingLibraryVersion("file-before", 2)
    var currentAccount = account
    var loseResponse = false
    var applySave = true
    var refused = false
    var beforePermission: suspend () -> Unit = {}
    var afterPermission: suspend (WritingSaveIntent) -> Unit = {}
    var observationReads = 0
    val writes = mutableListOf<WritingSaveIntent>()
    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(currentAccount, emptyList(), null)
    override suspend fun thread(id: String, scope: String): ProviderThread {
        val record = JSONObject().put("id", "doc").put("index", if (emailHeaders == null) 3 else 0).put("content", body).put("title", "Workshop notes")
        emailHeaders?.let { record.put("variant", "email").put("metadata", it.json()) }
        if (library) record.put("library_file_id", "library-doc")
        val message = JSONObject().put("id", "message").put("author", JSONObject().put("role", "assistant")).put("status", "finished_successfully")
            .put("content", JSONObject().put("content_type", "text").put("parts", JSONArray().put(":::writing{id=\"doc\"" +
                (if (emailHeaders != null) " variant=\"email\" subject=\"Original subject\" recipient=\"initial@example.test\"" else "") + "}\nOriginal\n:::")))
        if (!rawEmail) message.put("metadata", JSONObject().put("writing_blocks", JSONObject().put("doc", record)))
        val graph = JSONObject().put("reply", JSONObject().put("parent", JSONObject.NULL).put("message", message))
        return ProviderResponse.parse(JSONObject().put("scope", account).put("payload", JSONObject().put("conversation_id", id).put("current_node", "reply").put("mapping", graph)).toString()).thread(id)
    }
    suspend fun target(): WritingSaveTarget = thread(conversation, account).visibleMessages().single().let { it.writingSaveTarget(conversation, "reply", it.blocks.single().documents.single())!! }
    override suspend fun saveWriting(intent: WritingSaveIntent, content: String, firstEmailHeaders: app.chud.core.WritingEmailHeaders?, grant: suspend () -> Boolean): WritingSaveResult {
        beforePermission(); if (!grant()) throw ProviderReadFailure(409)
        afterPermission(intent); writes += intent
        if (applySave && !refused) {
            firstEmailHeaders?.let { assertEquals(writingEmailDigest(it), intent.emailHeadersDigest); emailHeaders = it; rawEmail = false }
            if (library) {
                assertEquals(libraryVersion, intent.base.version); assertEquals(writingBodyDigest(libraryBody), intent.base.digest)
                libraryBody = content; libraryVersion = WritingLibraryVersion("file-saved", libraryVersion.number + 1)
            } else body = content
        }
        if (loseResponse) throw ProviderReadFailure(0)
        return WritingSaveResult(!refused, refused, true, if (refused) 403 else 200, libraryVersion.takeIf { library })
    }
    override suspend fun writingSaveObservation(scope: String, target: WritingSaveTarget, checkEmailHeaders: Boolean): WritingSaveObservation {
        observationReads++; return WritingSaveObservation(writingBodyDigest(if (library) libraryBody else body), libraryVersion.takeIf { library },
            emailHeaders?.takeIf { checkEmailHeaders && !rawEmail }?.let(::writingEmailDigest))
    }
    override suspend fun writingLibrary(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?) =
        WritingLibraryObservation(libraryVersion, libraryBody.takeUnless { known == libraryVersion })
}

class WritingSaveSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    @Test fun rawEmailUncertaintyChecksTheFrozenHeadersWithoutPersistingThemOrSendingAgain() = run { directory ->
        val headers = app.chud.core.WritingEmailHeaders("Original subject", "initial@example.test", null, null)
        val feed = WritingFixtureFeed().apply { rawEmail = true; emailHeaders = headers; body = "Original"; loseResponse = true }
        val (workspace, session) = open(feed, directory)
        session.save(feed.target(), WritingSaveBase(writingBodyDigest("Original"), null), "Edited email", headers)
        until { !session.busy }
        assertEquals(1, feed.writes.size)
        val old = requireNotNull(WritingSaveJournal(context, directory).read(feed.account))
        assertEquals(WritingSavePhase.UNKNOWN, old.phase)
        assertEquals(writingEmailDigest(headers), old.intent.emailHeadersDigest)
        assertFalse(old.intent.json().toString().contains("initial@example.test"))
        assertFalse(old.intent.json().toString().contains("Original subject"))
        feed.emailHeaders = headers.copy(subject = "Different observed subject")
        session.dispose()
        val restored = WritingSaveSession(workspace, this, WritingSaveJournal(context, directory))
        restored.bind(feed.account, workspace.workspaceGeneration); until { restored.ready && !restored.busy }
        restored.check(); until { !restored.busy }
        assertTrue(restored.canReview); assertEquals(WritingSavePhase.UNKNOWN, restored.pending?.phase)
        assertEquals(1, feed.writes.size)
        feed.emailHeaders = headers
        restored.check(); until { !restored.busy }
        assertNull(restored.pending); assertNotNull(restored.completion)
        assertEquals(1, feed.writes.size); assertEquals(2, feed.observationReads)
    }

    @Test fun aRawEmailWithoutItsHeaderSnapshotCannotStageOrDispatch() = run { directory ->
        val feed = WritingFixtureFeed().apply { rawEmail = true; emailHeaders = app.chud.core.WritingEmailHeaders("Original subject", "initial@example.test", null, null) }
        val (_, session) = open(feed, directory)
        session.save(feed.target(), WritingSaveBase(writingBodyDigest("Original"), null), "Must stay unsent")
        until { !session.busy }
        assertTrue(feed.writes.isEmpty()); assertNull(WritingSaveJournal(context, directory).read(feed.account))
        assertNotNull(session.notice)
    }
    private suspend fun until(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }
    private fun run(test: suspend CoroutineScope.(String) -> Unit) = runBlocking { withContext(Dispatchers.Main) {
        val directory = "writing-fixture-${UUID.randomUUID()}"; val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { jobs.test(directory) } finally { jobs.cancel(); File(context.noBackupFilesDir, directory).deleteRecursively() }
    } }
    private suspend fun CoroutineScope.open(feed: WritingFixtureFeed, directory: String): Pair<NativeWorkspaceState, WritingSaveSession> {
        val workspace = NativeWorkspaceState(feed, this); workspace.refresh(); until { workspace.accountScope == feed.account }
        val session = WritingSaveSession(workspace, this, WritingSaveJournal(context, directory))
        session.bind(feed.account, workspace.workspaceGeneration); until { session.ready && !session.busy }
        return workspace to session
    }
    @Test fun explicitSaveCommitsUnknownBeforeDispatchThenRetiresAnAcknowledgedReceipt() = run { directory ->
        val feed = WritingFixtureFeed(); val (_, session) = open(feed, directory)
        feed.afterPermission = { intent -> assertEquals(WritingSavePhase.UNKNOWN, WritingSaveJournal(context, directory).read(intent.scope)?.phase) }
        val target = feed.target(); val base = WritingSaveBase(writingBodyDigest(feed.body), null)
        session.save(target, base, "Edited synthetic document"); session.save(target, base, "Duplicate"); until { !session.busy }
        assertEquals(1, feed.writes.size); assertNull(session.pending)
        assertEquals(writingBodyDigest("Edited synthetic document"), session.completion?.intent?.submittedDigest)
        assertNull(WritingSaveJournal(context, directory).read(feed.account))
    }
    @Test fun aLostResponseRestoresReadOnlyAndConfirmsTheDesiredScopedBodyWithoutReplay() = run { directory ->
        val feed = WritingFixtureFeed().apply { loseResponse = true }; val (workspace, first) = open(feed, directory)
        val target = feed.target(); val base = WritingSaveBase(writingBodyDigest(feed.body), null)
        first.save(target, base, "Saved before response loss"); until { !first.busy }; assertEquals(WritingSavePhase.UNKNOWN, first.pending?.phase); first.dispose()
        val restored = WritingSaveSession(workspace, this, WritingSaveJournal(context, directory))
        restored.bind(feed.account, workspace.workspaceGeneration); until { restored.ready && !restored.busy }
        restored.save(target, base, "Must not replay"); assertEquals(1, feed.writes.size)
        restored.check(); until { !restored.busy }; assertNull(restored.pending); assertEquals(1, feed.observationReads); assertEquals(1, feed.writes.size)
    }
    @Test fun aDifferentCurrentBodyRequiresReadAndExplicitReviewBeforeAnotherSave() = run { directory ->
        val feed = WritingFixtureFeed().apply { loseResponse = true; applySave = false }; val (_, session) = open(feed, directory)
        val target = feed.target(); val base = WritingSaveBase(writingBodyDigest(feed.body), null)
        session.save(target, base, "Uncertain draft"); until { !session.busy }
        session.reviewCurrent(); assertNotNull(session.pending)
        session.check(); until { !session.busy }; assertTrue(session.canReview)
        session.save(target, base, "Must not replay"); assertEquals(1, feed.writes.size)
        session.reviewCurrent(); until { !session.busy }; assertNull(session.pending)
        feed.loseResponse = false; feed.applySave = true
        session.save(target, base, "Explicit new Save"); until { !session.busy }; assertEquals(2, feed.writes.size)
    }
    @Test fun freshChangedSourceCannotBeOverwrittenAndARefusalDoesNotLeaveUnknown() = run { directory ->
        val feed = WritingFixtureFeed(); val (_, session) = open(feed, directory)
        val old = feed.target(); val base = WritingSaveBase(writingBodyDigest(feed.body), null)
        feed.body = "Another device edit"
        session.save(old, base, "Stale overwrite"); until { !session.busy }; assertTrue(feed.writes.isEmpty()); assertNull(session.pending)
        feed.refused = true
        session.save(feed.target(), WritingSaveBase(writingBodyDigest(feed.body), null), "Declined"); until { !session.busy }
        assertNull(session.pending); assertEquals(1, feed.writes.size); assertEquals("Another device edit", feed.body)
    }
    @Test fun aStaleReadyOrUnknownSnapshotCannotClearANewerAcknowledgment() = run { directory ->
        val feed = WritingFixtureFeed(); val journal = WritingSaveJournal(context, directory)
        val intent = WritingSaveIntent(feed.account, 1, UUID.randomUUID().toString(), feed.target(), WritingSaveBase(writingBodyDigest(feed.body), null), writingBodyDigest("Desired"))
        val ready = journal.stage(intent); assertTrue(journal.claim(intent)); assertFalse(journal.clear(ready))
        val unknown = journal.read(feed.account)!!; assertTrue(journal.acknowledge(intent, null)); assertFalse(journal.clear(unknown))
        assertFalse(journal.claim(intent)); assertTrue(journal.clear(journal.read(feed.account)!!))
    }
    @Test fun restoredReadyIsNeverSentAndCanBeExplicitlyCancelled() = run { directory ->
        val feed = WritingFixtureFeed(); val (workspace, first) = open(feed, directory); first.dispose()
        val intent = WritingSaveIntent(feed.account, workspace.workspaceGeneration, UUID.randomUUID().toString(), feed.target(), WritingSaveBase(writingBodyDigest(feed.body), null), writingBodyDigest("Unsent"))
        WritingSaveJournal(context, directory).stage(intent)
        val restored = WritingSaveSession(workspace, this, WritingSaveJournal(context, directory))
        restored.bind(feed.account, workspace.workspaceGeneration); until { restored.ready && !restored.busy }
        restored.check(); assertEquals(WritingSavePhase.READY, restored.pending?.phase); assertTrue(feed.writes.isEmpty()); assertEquals(0, feed.observationReads)
        restored.cancelUnsent(); until { !restored.busy }; assertNull(restored.pending)
    }
    @Test fun anAccountChangeBeforePermissionCannotGrantTheOldWorkspaceWrite() = run { directory ->
        val feed = WritingFixtureFeed(); val (workspace, session) = open(feed, directory)
        feed.beforePermission = {
            feed.currentAccount = "b".repeat(64); workspace.refresh(); until { workspace.accountScope == feed.currentAccount }
        }
        session.save(feed.target(), WritingSaveBase(writingBodyDigest(feed.body), null), "Must stay unsent"); until { !session.busy }
        assertTrue(feed.writes.isEmpty())
        assertEquals(WritingSavePhase.READY, WritingSaveJournal(context, directory).read(feed.account)?.phase)
        session.bind(feed.currentAccount, workspace.workspaceGeneration); until { session.ready && !session.busy }; assertNull(session.pending)
    }
    @Test fun aReturnedReceiptIsCommittedToItsOriginalWorkspaceBeforeCurrentUiChecks() = run { directory ->
        val feed = WritingFixtureFeed(); val (workspace, session) = open(feed, directory)
        feed.afterPermission = {
            feed.currentAccount = "b".repeat(64); workspace.refresh(); until { workspace.accountScope == feed.currentAccount }
        }
        session.save(feed.target(), WritingSaveBase(writingBodyDigest(feed.body), null), "Saved in original workspace"); until { !session.busy }
        assertEquals(1, feed.writes.size)
        assertEquals(WritingSavePhase.SAVED, WritingSaveJournal(context, directory).read(feed.account)?.phase)
        assertNull(session.completion)
        session.bind(feed.currentAccount, workspace.workspaceGeneration); until { session.ready && !session.busy }; assertNull(session.pending)
        feed.currentAccount = feed.account; workspace.refresh(); until { workspace.accountScope == feed.account }
        session.bind(feed.account, workspace.workspaceGeneration); until { session.ready && !session.busy }
        assertNull(session.pending); assertEquals(1, feed.writes.size); assertEquals(0, feed.observationReads)
    }
}
