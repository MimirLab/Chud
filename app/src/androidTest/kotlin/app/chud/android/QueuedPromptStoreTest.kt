package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import app.chud.core.provider.ProviderLibraryFile
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class QueuedPromptStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = "queued-prompt-fixture-${UUID.randomUUID()}.db"
    private val account = "queue-account"
    private val workspace = "queue-workspace"
    private val conversation = "00000000-0000-4000-8000-a00000001015"
    private val origin = ComposerAddress(workspace, conversation, "original-head")
    private val choice = ComposerModelChoice("fixture-work", "Fixture Work", "high", "High")
    private val dependency = QueueDependency.Remote(QueuedReplyAnchor(conversation, "prompt", "prompt-source", "progress", "tpp",
        RemoteTurnIdentity(exchange = "exchange", turn = "task", chime = 3)))
    private val ready = QueuedReplyResolution.Ready(conversation, "completed-head")
    private val store get() = QueuedPromptStore(context, database)
    private fun draft(text: String = "Synthetic queued message") = QueuedDraft(UUID.randomUUID().toString(), text, origin, choice, true, null,
        listOf(ComposerAttachment.Library("c".repeat(64), ProviderLibraryFile("node", "file", "Synthetic.txt", "text/plain"))))
    private fun request(lease: QueueLease) = TurnRequest(lease.nonce, TurnScope(ConversationKey(account, workspace, conversation), 7), ready.parent,
        lease.item.draft.text, TurnConfiguration(choice.model, choice.effort, true, conversation,
            files = listOf(TurnFile("file", "node", "Synthetic.txt", "text/plain", "c".repeat(64))), composerParent = origin.parent,
            queuedDraftId = lease.item.id, tool = lease.item.draft.tool))

    @After fun cleanup() { context.deleteDatabase(database) }

    @Test fun canonicalLargeTextAndSmallPreviewsReopenOnlyInTheirOwnScopeWithoutTruncation() {
        val text = "x".repeat(159) + "🛠" + "z".repeat(3 * 1024 * 1024) + " exact trailing marker"
        val original = draft(text)
        val queued = store.enqueue(account, workspace, dependency, original)
        assertEquals(original, store.inspect(account, workspace, original.id)?.draft)
        val headers = store.list(account, workspace)
        assertEquals(1, headers.size)
        assertEquals(160, headers.single().preview.codePointCount(0, headers.single().preview.length))
        assertTrue(headers.single().preview.endsWith("🛠"))
        assertEquals(original, store.enqueue(account, workspace, dependency, original).draft)
        assertEquals(emptyList<QueuedHeader>(), store.list("other-account", workspace))
        assertNull(store.inspect(account, "other-workspace", original.id))
        SqliteTurnJournal(context, database).use { journal ->
            val size = journal.readableDatabase.rawQuery("SELECT length(payload),length(summary) FROM queued_prompt", null).use {
                it.moveToFirst(); it.getInt(0) to it.getInt(1)
            }
            assertTrue(size.first > 2 * 1024 * 1024)
            assertTrue(size.second < 4096)
            val encrypted = journal.readableDatabase.readBlobChunks("queued_prompt", "payload", "id=?", arrayOf(original.id))
            assertFalse(encrypted.decodeToString().contains("exact trailing marker"))
        }
        assertEquals(queued.chain, store.inspect(account, workspace, original.id)?.chain)
    }

    @Test fun orderingCancellationAndCapacityCannotCreateAnExtraIntentOrSkipItsPredecessor() {
        val first = store.enqueue(account, workspace, dependency, draft("First"))
        val second = store.enqueue(account, workspace, dependency, draft("Second"))
        val third = store.enqueue(account, workspace, dependency, draft("Third"))
        assertEquals(first.chain, second.chain)
        assertTrue(store.cancel(account, workspace, third.id))
        assertTrue(store.move(account, workspace, second.id, -1))
        assertEquals(listOf(second.id, first.id), store.list(account, workspace).map { it.id })
        assertNull(store.prepare(account, workspace, first.id, first.revision, UUID.randomUUID().toString(), ready))
        val lease = requireNotNull(store.prepare(account, workspace, second.id, second.revision, UUID.randomUUID().toString(), ready))
        assertFalse(store.cancel(account, workspace, second.id))
        assertFalse(store.move(account, workspace, first.id, -1))
        assertNull(store.prepare(account, workspace, second.id, second.revision, UUID.randomUUID().toString(), ready))
        assertTrue(store.releasePreparation(lease, null))
        assertFalse(store.releasePreparation(lease, null))
        assertThrows(IllegalArgumentException::class.java) { store.enqueue(account, workspace, dependency, first.draft.copy(text = "Different intent")) }
        assertThrows(IllegalStateException::class.java) { QueuedPromptStore(context, database, 2).enqueue(account, workspace, dependency, draft("Over capacity")) }
    }

    @Test fun queuedToolIsFrozenInThePreviewPayloadAndOnlyMatchingOutboxBinding() {
        val search = ComposerToolChoice("search", "Web search")
        val image = ComposerToolChoice("picture_v2", "Create image")
        val original = draft().copy(tool = search)
        val queued = store.enqueue(account, workspace, dependency, original)
        assertEquals(search, store.list(account, workspace).single().tool)
        assertEquals(original, store.inspect(account, workspace, original.id)?.draft)
        assertThrows(IllegalArgumentException::class.java) { store.enqueue(account, workspace, dependency, original.copy(tool = image)) }
        val lease = requireNotNull(store.prepare(account, workspace, queued.id, queued.revision, UUID.randomUUID().toString(), ready))
        val frozen = request(lease)
        assertThrows(IllegalArgumentException::class.java) { store.bind(lease, frozen.copy(configuration = frozen.configuration!!.copy(tool = image))) }
        assertThrows(IllegalArgumentException::class.java) { store.bind(lease, frozen.copy(configuration = frozen.configuration!!.copy(tool = null))) }
        store.bind(lease, frozen)
        SqliteTurnJournal(context, database).use { journal ->
            assertEquals(search, journal.claim(frozen.scope, frozen.operationId)?.configuration?.tool)
            assertNull(journal.claim(frozen.scope, frozen.operationId))
        }
        assertEquals(search, store.list(account, workspace).single().tool)
    }

    @Test fun bindingAndTheOnlyDispatchClaimRetainScopePauseAndUnknownAcceptance() {
        val first = store.enqueue(account, workspace, dependency, draft("First"))
        val second = store.enqueue(account, workspace, dependency, draft("Second"))
        store.pause(first.chain, QueuePause.USER)
        assertNull(store.prepare(account, workspace, first.id, first.revision, UUID.randomUUID().toString(), ready))
        store.pause(first.chain, null)
        val lease = requireNotNull(store.prepare(account, workspace, first.id, first.revision, UUID.randomUUID().toString(), ready))
        val frozen = request(lease)
        assertThrows(IllegalArgumentException::class.java) { store.bind(lease, frozen.copy(parentMessageId = "wrong-parent")) }
        store.bind(lease, frozen)
        assertEquals(QueuedPhase.BOUND, store.inspect(account, workspace, first.id)?.phase)
        assertFalse(store.releasePreparation(lease, null))
        store.pause(first.chain, QueuePause.USER)
        SqliteTurnJournal(context, database).use { journal ->
            assertNull(journal.claim(frozen.scope, frozen.operationId))
            assertEquals(TurnState.READY, journal.read(frozen.scope, frozen.operationId).state)
            store.pause(first.chain, null)
            assertEquals(frozen, journal.claim(frozen.scope, frozen.operationId))
            assertNull(journal.claim(frozen.scope, frozen.operationId))
            assertFalse(store.finishBound(account, workspace, first.id))
            assertFalse(store.cancel(account, workspace, first.id))
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, journal.read(frozen.scope, frozen.operationId).state)
            journal.settle(TurnReceipt.Accepted(frozen.operationId, frozen.scope, frozen.parentMessageId, "remote-turn"))
            journal.finish(frozen.scope, frozen.operationId)
        }
        assertTrue(store.finishBound(account, workspace, first.id))
        assertEquals(QueueDependency.Local(frozen.scope, frozen.operationId), store.dependency(store.list(account, workspace).single()))
        assertEquals(listOf(second.id), store.list(account, workspace).map { it.id })
        assertEquals(QueuedPhase.FINISHED, store.enqueue(account, workspace, dependency, first.draft).phase)
    }

    @Test fun aFailedQueueBindingRollsBackTheOutboxAndActiveScopeTogether() {
        val first = store.enqueue(account, workspace, dependency, draft())
        val lease = requireNotNull(store.prepare(account, workspace, first.id, first.revision, UUID.randomUUID().toString(), ready))
        val frozen = request(lease)
        SqliteTurnJournal(context, database).use { journal ->
            journal.writableDatabase.execSQL("""CREATE TRIGGER reject_fixture_binding BEFORE UPDATE OF phase ON queued_prompt
                WHEN NEW.phase='BOUND' BEGIN SELECT RAISE(ABORT,'Synthetic queue binding failure'); END""")
        }
        assertThrows(android.database.sqlite.SQLiteException::class.java) { store.bind(lease, frozen) }
        SqliteTurnJournal(context, database).use { journal ->
            assertNull(journal.inspectFrozen(frozen.scope, frozen.operationId))
            assertNull(journal.unfinished(account))
            assertEquals(0, journal.readableDatabase.rawQuery("SELECT COUNT(*) FROM active_scope", null).use { it.moveToFirst(); it.getInt(0) })
        }
        assertEquals(QueuedPhase.PREPARING, store.inspect(account, workspace, first.id)?.phase)
        assertTrue(store.releasePreparation(lease, QueuePause.PREPARATION))
        assertEquals(QueuePause.PREPARATION, store.inspect(account, workspace, first.id)?.chain?.pause)
    }

    @Test fun provenNonDispatchRetainsTheQueuedDraftButRequiresExplicitResume() {
        val first = store.enqueue(account, workspace, dependency, draft())
        val lease = requireNotNull(store.prepare(account, workspace, first.id, first.revision, UUID.randomUUID().toString(), ready))
        val frozen = request(lease)
        store.bind(lease, frozen)
        SqliteTurnJournal(context, database).use { journal ->
            assertEquals(frozen, journal.claim(frozen.scope, frozen.operationId))
            journal.settle(TurnReceipt.Rejected(frozen.operationId, frozen.scope, frozen.parentMessageId, "not_dispatched"))
            journal.finish(frozen.scope, frozen.operationId)
        }
        assertTrue(store.finishBound(account, workspace, first.id))
        val retained = requireNotNull(store.inspect(account, workspace, first.id))
        assertEquals(first.draft, retained.draft)
        assertEquals(QueuedPhase.QUEUED, retained.phase)
        assertEquals(QueuePause.PREPARATION, retained.chain.pause)
        assertNull(retained.bound)
        assertNull(store.prepare(account, workspace, retained.id, retained.revision, UUID.randomUUID().toString(), ready))
        store.pause(retained.chain, null)
        val retry = requireNotNull(store.prepare(account, workspace, retained.id, retained.revision, UUID.randomUUID().toString(), ready))
        assertNotEquals(lease.nonce, retry.nonce)
    }

    @Test fun queueAuthorityCannotBeInventedByStagingAMarkerOrUsingAnObsoleteLease() {
        val first = store.enqueue(account, workspace, dependency, draft())
        val lease = requireNotNull(store.prepare(account, workspace, first.id, first.revision, UUID.randomUUID().toString(), ready))
        assertFalse(store.releasePreparation(lease.copy(owner = UUID.randomUUID().toString()), null))
        assertTrue(store.releasePreparation(lease, null))
        val current = requireNotNull(store.prepare(account, workspace, first.id, first.revision, UUID.randomUUID().toString(), ready))
        assertThrows(IllegalStateException::class.java) { store.bind(lease, request(lease)) }
        SqliteTurnJournal(context, database).use { journal ->
            val forged = request(current)
            journal.activate(forged.scope); journal.stage(forged)
            assertNull(journal.claim(forged.scope, forged.operationId))
            assertEquals(TurnState.READY, journal.read(forged.scope, forged.operationId).state)
        }
    }

    @Test fun versionFiveMigrationPreservesFrozenCiphertextAndCanReadLargePendingPayloads() {
        val frozen = TurnRequest(UUID.randomUUID().toString(), TurnScope(ConversationKey(account, workspace, conversation), 3),
            "old-parent", "x".repeat(3 * 1024 * 1024) + " original tail", TurnConfiguration("fixture", "high", false, conversation))
        val before = SqliteTurnJournal(context, database).use { journal ->
            journal.activate(frozen.scope); journal.stage(frozen)
            val encrypted = journal.readableDatabase.readBlobChunks("pending_turn", "payload", "operation_id=?", arrayOf(frozen.operationId))
            journal.writableDatabase.execSQL("DROP TABLE queued_prompt")
            journal.writableDatabase.execSQL("DROP TABLE queue_chain")
            journal.writableDatabase.version = 5
            encrypted
        }
        SqliteTurnJournal(context, database).use { journal ->
            assertEquals(frozen, journal.read(frozen.scope, frozen.operationId).request)
            assertTrue(before.contentEquals(journal.readableDatabase.readBlobChunks("pending_turn", "payload", "operation_id=?", arrayOf(frozen.operationId))))
            assertEquals(frozen, journal.claim(frozen.scope, frozen.operationId))
        }
        assertEquals(emptyList<QueuedHeader>(), store.list(account, workspace))
    }
}
