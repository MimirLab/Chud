package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import app.chud.core.provider.ProviderResponse
import app.chud.core.provider.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.util.UUID

class TurnContentRetirementTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = "turn-retirement-fixture-${UUID.randomUUID()}.db"
    private val account = "b".repeat(64)
    private val conversation = "00000000-0000-4000-8000-a00000001082"
    private val scope = TurnScope(ConversationKey(account, account, conversation), 3)
    private val request = TurnRequest("fixture-input", scope, "root", "  Synthetic private input.\n".repeat(2048),
        TurnConfiguration("fixture-model", "high", true, conversation,
            files = listOf(TurnFile("file-fixture", "library-fixture", "Synthetic-name.txt", "text/plain"))))

    @After fun cleanup() { context.deleteDatabase(database) }

    private fun SqliteTurnJournal.payload(): ByteArray = readableDatabase.rawQuery("SELECT payload FROM pending_turn ORDER BY rowid LIMIT 1", null)
        .use { assertTrue(it.moveToFirst()); it.getBlob(0) }

    @Test fun chunkedEncryptedReadsUseOneSnapshotDuringConcurrentResealing() {
        val large = request.copy(text = request.text.repeat(6))
        val payloads = SqliteTurnJournal(context, database).use { journal ->
            journal.activate(scope); journal.stage(large)
            val first = journal.payload()
            val identity = arrayOf(account, account, conversation, "3", large.operationId, large.parentMessageId)
            val cipher = LocalTextCipher("app.chud.android.staged-turn.v1")
            val second = cipher.seal(cipher.open(first, identity), identity)
            assertEquals(first.size, second.size); assertTrue(first.size > 4 * 65536)
            first to second
        }
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val started = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val writer = executor.submit {
            SqliteTurnJournal(context, database).use { journal ->
                var index = 0
                while (!stop.get()) {
                    val bytes = if (index++ % 2 == 0) payloads.second else payloads.first
                    val values = android.content.ContentValues().apply { put("payload", bytes) }
                    check(journal.writableDatabase.update("pending_turn", values, "operation_id=?", arrayOf(large.operationId)) == 1)
                    started.countDown()
                    Thread.sleep(1)
                }
            }
        }
        try {
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            SqliteTurnJournal(context, database).use { journal ->
                repeat(12) { assertEquals(large, journal.unfinished(account)?.request) }
            }
        } finally {
            stop.set(true)
            try { writer.get(8, java.util.concurrent.TimeUnit.SECONDS) }
            finally { executor.shutdownNow() }
        }
    }

    @Test fun completedInputRetiresItsBodyButKeepsExactReceiptAndQueueDependencyAcrossRestart() {
        val accepted = TurnReceipt.Accepted(request.operationId, scope, request.parentMessageId, "remote-receipt")
        val compact = SqliteTurnJournal(context, database).use { journal ->
            journal.activate(scope); journal.stage(request); journal.claim(scope, request.operationId)
            journal.checkpointConversation(scope, request.operationId, conversation); journal.settle(accepted)
            assertTrue(journal.payload().size > 50_000)
            journal.finish(scope, request.operationId)
            val bytes = journal.payload()
            assertTrue(bytes.size < 1024)
            val plain = LocalTextCipher("app.chud.android.staged-turn.v1").open(bytes,
                arrayOf(account, account, conversation, "3", request.operationId, request.parentMessageId))
            assertFalse(plain.contains("Synthetic private input")); assertFalse(plain.contains("Synthetic-name.txt"))
            assertFalse(plain.contains("fixture-model")); assertFalse(plain.contains("library-fixture"))
            journal.finish(scope, request.operationId)
            assertArrayEquals(bytes, journal.payload())
            bytes
        }
        SqliteTurnJournal(context, database).use { journal ->
            assertArrayEquals(compact, journal.payload())
            assertNull(journal.unfinished(account))
            val reference = requireNotNull(journal.dependencyReference(scope, request.operationId))
            assertTrue(reference.finished); assertEquals(accepted, reference.receipt)
            assertEquals(TurnState.ACKNOWLEDGED, reference.state); assertEquals(conversation, reference.conversation)
            assertEquals(turnInputDigest(request.text), reference.inputDigest)
            assertNull(journal.dependencyReference(scope.copy(accountGeneration = 4), request.operationId))
            assertNull(journal.claim(scope, request.operationId))
            assertTrue(runCatching { journal.stage(request) }.isFailure)
            assertTrue(runCatching { journal.read(scope, request.operationId) }.isFailure)
            assertTrue(runCatching { journal.settle(accepted) }.isFailure)
            assertArrayEquals(compact, journal.payload())
        }
    }

    @Test fun unknownIntentAndVersionSevenMigrationKeepOriginalBytesAndNeverReplay() = runBlocking {
        val encrypted = SqliteTurnJournal(context, database).use { journal ->
            journal.activate(scope); journal.stage(request); journal.claim(scope, request.operationId)
            journal.writableDatabase.version = 7
            journal.payload()
        }
        SqliteTurnJournal(context, database).use { journal ->
            assertArrayEquals(encrypted, journal.payload())
            assertEquals(request, journal.read(scope, request.operationId).request)
            journal.finish(scope, request.operationId)
            assertArrayEquals(encrypted, journal.payload())
            assertEquals(request, journal.read(scope, request.operationId).request)
            var calls = 0
            val provider = object : TurnProvider {
                override suspend fun transmit(request: TurnRequest): TurnReceipt? { calls++; error("No replay") }
                override suspend fun reconcile(request: TurnRequest): TurnReceipt? = null
            }
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, ScopedTurnOutbox(scope, journal, provider).send(request.operationId).state)
            assertEquals(0, calls)
            assertNull(journal.claim(scope, request.operationId))
        }
    }

    private val identity = RemoteTurnIdentity(exchange = "fixture-task", chime = 1)
    private val first = request.copy(operationId = "instruction-one", parentMessageId = "progress", text = "First instruction",
        configuration = TurnConfiguration("fixture-work", "high", true, conversation,
            steering = TurnSteering(conversation, "progress", "prompt", "prompt", identity)))
    private val second = first.copy(operationId = "instruction-two", parentMessageId = "progress-two", text = "Second instruction",
        configuration = first.configuration?.copy(steering = TurnSteering(conversation, "progress-two", "instruction-one", "instruction-one", identity)))

    private fun graph() = ProviderResponse.parse(JSONObject().put("scope", account).put("payload", JSONObject()
        .put("conversation_origin", "tpp").put("current_node", "instruction-two").put("mapping", JSONObject().apply {
            fun node(id: String, parent: String?, role: String, text: String) {
                put(id, JSONObject().put("parent", parent).put("message", JSONObject().put("id", id)
                    .put("author", JSONObject().put("role", role)).put("content", text)
                    .put("metadata", JSONObject().put("chime_version", 1).put("turn_exchange_id", "fixture-task"))))
            }
            node("prompt", null, "user", "Original task")
            node("progress", "prompt", "assistant", "Working")
            node("instruction-one", "progress", "user", first.text)
            node("progress-two", "instruction-one", "assistant", "Working again")
            node("instruction-two", "progress-two", "user", second.text)
        })).toString()).thread(conversation)

    @Test fun legacyAndRetiredInstructionsKeepTheirOrderAndRequalifyFreshTaskAncestry() {
        val thread = graph()
        SqliteTurnJournal(context, database).use { journal ->
            journal.activate(scope)
            for (intent in listOf(first, second)) {
                journal.stage(intent); journal.claim(scope, intent.operationId)
                journal.settle(TurnReceipt.Accepted(intent.operationId, scope, intent.parentMessageId, intent.operationId))
                journal.verifyInputParent(scope, intent.operationId, intent.parentMessageId)
                // Simulate a legacy first receipt. The new coordinator supplies the second proof.
                journal.finish(scope, intent.operationId, if (intent == second) thread.savedInstructionProof(intent) else null)
            }
        }
        SqliteTurnJournal(context, database).use { journal ->
            val controls = journal.confirmedInstructions(account, conversation)
            assertEquals(2, controls.size)
            assertEquals(InstructionReference.Intent(first), controls[0])
            assertTrue(controls[1] is InstructionReference.Verified)
            val verified = mutableSetOf<String>()
            for (control in controls) {
                assertTrue(thread.inputBelongsToTurn("prompt", control.target.promptNode, verified))
                verified += requireNotNull(control.confirmed(thread)).sourceMessageId
            }
            assertEquals(setOf(first.operationId, second.operationId), verified)
            assertTrue(thread.inputBelongsToTurn("prompt", "instruction-two", verified))
            assertTrue(journal.confirmedInstructions("c".repeat(64), conversation).isEmpty())
            assertTrue(journal.confirmedInstructions(account, "00000000-0000-4000-8000-a00000001083").isEmpty())
        }
    }

    @Test fun wrongInstructionProofCannotFinishOrDiscardTheOriginalIntent() {
        val proof = requireNotNull(graph().savedInstructionProof(first))
        SqliteTurnJournal(context, database).use { journal ->
            journal.activate(scope); journal.stage(first); journal.claim(scope, first.operationId)
            journal.settle(TurnReceipt.Accepted(first.operationId, scope, first.parentMessageId, first.operationId))
            journal.verifyInputParent(scope, first.operationId, first.parentMessageId)
            assertTrue(runCatching { journal.finish(scope, first.operationId, proof.copy(operationId = "foreign")) }.isFailure)
            assertFalse(journal.finished(scope, first.operationId))
            assertEquals(first, journal.read(scope, first.operationId).request)
            journal.finish(scope, first.operationId, proof)
            assertTrue(journal.confirmedInstructions(account, conversation).single() is InstructionReference.Verified)
        }
    }
}
