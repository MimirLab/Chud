package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.ConversationKey
import app.chud.core.ScopedTurnOutbox
import app.chud.core.TurnProvider
import app.chud.core.TurnReceipt
import app.chud.core.TurnRequest
import app.chud.core.TurnScope
import app.chud.core.TurnState
import app.chud.core.TurnConfiguration
import app.chud.core.TurnFile
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SqliteTurnJournalTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "turn-outbox-fixture-${UUID.randomUUID()}.db"
    private val scope = TurnScope(ConversationKey("test-account", "test-workspace", "test-thread"), 1)
    private val request = TurnRequest("synthetic-operation", scope, "original-parent", "  Keep the original whitespace.  ")
    private val accepted = TurnReceipt.Accepted(request.operationId, scope, request.parentMessageId, "remote-turn")

    @After
    fun removeFixtureDatabase() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun temporaryCreationChoiceSurvivesReadyAndUnknownReopenWithoutAnotherSend() = runBlocking {
        var sends = 0
        val provider = object : TurnProvider {
            override suspend fun transmit(request: TurnRequest): TurnReceipt? { sends++; error("Unknown requests cannot replay") }
            override suspend fun reconcile(request: TurnRequest): TurnReceipt? = null
        }
        for ((index, personalized) in listOf(null, false, true).withIndex()) {
            val intent = request.copy(operationId = "temporary-creation-$index", configuration = TurnConfiguration("fixture-model", "high", true, null,
                temporaryChat = app.chud.core.TemporaryChatCreation(personalized)))
            SqliteTurnJournal(context, databaseName).use { journal -> journal.activate(scope); journal.stage(intent) }
            SqliteTurnJournal(context, databaseName).use { journal ->
                assertEquals(intent, journal.read(scope, intent.operationId).request)
                assertEquals(TurnState.READY, journal.read(scope, intent.operationId).state)
                assertEquals(3, journal.readableDatabase.rawQuery("SELECT payload_format FROM pending_turn WHERE operation_id=?", arrayOf(intent.operationId)).use {
                    assertTrue(it.moveToFirst()); it.getInt(0)
                })
                journal.writableDatabase.execSQL("UPDATE pending_turn SET payload_format=1 WHERE operation_id=?", arrayOf(intent.operationId))
                assertTrue(runCatching { journal.read(scope, intent.operationId) }.isFailure)
                journal.writableDatabase.execSQL("UPDATE pending_turn SET payload_format=3 WHERE operation_id=?", arrayOf(intent.operationId))
                assertEquals(intent, journal.read(scope, intent.operationId).request)
                journal.claim(scope, intent.operationId)
            }
            SqliteTurnJournal(context, databaseName).use { journal ->
                val value = ScopedTurnOutbox(scope, journal, provider).send(intent.operationId)
                assertEquals(TurnState.ACCEPTANCE_UNKNOWN, value.state)
                assertEquals(intent, value.request)
                assertNull(journal.claim(scope, intent.operationId))
            }
        }
        assertEquals(0, sends)
    }

    @Test
    fun newWorkContextRemainsFrozenAcrossClaimAndRestartWithLegacyNullPreserved() {
        val configured = request.copy(configuration = TurnConfiguration("work-model", "high", true, null,
            projectId = "g-p-" + "1".repeat(32), disabledPluginIds = listOf("synthetic-disabled")))
        SqliteTurnJournal(context, databaseName).use { store ->
            store.activate(scope); store.stage(configured); store.claim(scope, configured.operationId)
        }
        SqliteTurnJournal(context, databaseName).use { store ->
            assertEquals(configured, store.read(scope, request.operationId).request)
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, store.read(scope, request.operationId).state)
            assertTrue(runCatching { store.stage(configured.copy(configuration = configured.configuration?.copy(disabledPluginIds = emptyList()))) }.isFailure)
        }
        assertNull(TurnConfiguration("legacy", null, true, null).disabledPluginIds)
    }

    @Test
    fun upgradesVersionFourWithoutChangingTheFrozenIntentAndStoresObservedParentSeparately() {
        val intent = request.copy(configuration = TurnConfiguration("synthetic-model", "high", true, scope.conversation.conversation))
        val encrypted = SqliteTurnJournal(context, databaseName).use { journal ->
            journal.activate(scope); journal.stage(intent); journal.claim(scope, intent.operationId)
            val before = journal.readableDatabase.rawQuery("SELECT payload FROM pending_turn", null).use { it.moveToFirst(); it.getBlob(0) }
            journal.writableDatabase.execSQL("ALTER TABLE pending_turn DROP COLUMN observed_parent")
            journal.writableDatabase.version = 4
            before
        }
        SqliteTurnJournal(context, databaseName).use { journal ->
            assertEquals(intent, journal.read(scope, intent.operationId).request)
            val after = journal.readableDatabase.rawQuery("SELECT payload FROM pending_turn", null).use { it.moveToFirst(); it.getBlob(0) }
            assertTrue(encrypted.contentEquals(after))
            journal.settle(accepted)
            val verified = journal.verifyInputParent(scope, intent.operationId, "advanced-progress")
            assertEquals("original-parent", verified.request.parentMessageId)
            assertEquals("advanced-progress", (verified.receipt as TurnReceipt.Accepted).observedParentMessageId)
        }
        SqliteTurnJournal(context, databaseName).use { journal ->
            val saved = journal.read(scope, intent.operationId)
            assertEquals(intent, saved.request)
            assertEquals("advanced-progress", (saved.receipt as TurnReceipt.Accepted).observedParentMessageId)
        }
    }

    @Test
    fun steeringSnapshotFilesAndDraftPointSurviveUnknownAcceptanceWithoutAnotherSend() = runBlocking {
        val target = app.chud.core.TurnSteering(scope.conversation.conversation, "work-anchor", "progress", "progress-source",
            app.chud.core.RemoteTurnIdentity(exchange = "exchange", turn = "task", chime = 3), "prompt", "prompt-source")
        val configured = request.copy(parentMessageId = target.anchor, configuration = TurnConfiguration("work-model", "high", true,
            target.conversation, files = listOf(TurnFile("file-A", "library-A", "Synthetic.txt", "text/plain", "staged-A")),
            steering = target, composerParent = "draft-point"))
        var sends = 0
        val provider = object : TurnProvider {
            override suspend fun transmit(request: TurnRequest): TurnReceipt? { sends++; throw IOException("Synthetic lost control acknowledgement") }
            override suspend fun reconcile(request: TurnRequest): TurnReceipt? = null
        }
        SqliteTurnJournal(context, databaseName).use { journal ->
            journal.activate(scope); journal.stage(configured)
            runCatching { ScopedTurnOutbox(scope, journal, provider).send(configured.operationId) }
        }
        SqliteTurnJournal(context, databaseName).use { journal ->
            assertEquals(configured, journal.unfinished(scope.conversation.account)?.request)
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, ScopedTurnOutbox(scope, journal, provider).send(configured.operationId).state)
            assertEquals(1, sends)
            assertTrue(journal.confirmedInstructions(scope.conversation.workspace, target.conversation).isEmpty())
            journal.settle(TurnReceipt.Accepted(configured.operationId, scope, configured.parentMessageId, configured.operationId))
            journal.finish(scope, configured.operationId)
            assertEquals(listOf(InstructionReference.Intent(configured)), journal.confirmedInstructions(scope.conversation.workspace, target.conversation))
        }
    }

    @Test
    fun editedSourceSnapshotSurvivesUnknownAcceptanceWithoutAnotherSend() = editedSourceRecovery(app.chud.core.PromptEditMode.CHAT_BRANCH)

    @Test
    fun workEditKeepsItsDistinctParentAndModeAfterUnknownAcceptance() = editedSourceRecovery(app.chud.core.PromptEditMode.WORK_FOLLOWUP)

    private fun editedSourceRecovery(mode: app.chud.core.PromptEditMode) = runBlocking {
        val edit = app.chud.core.PromptEdit(scope.conversation.conversation, "original-head", "original-node", "original-node", "original-parent",
            """{"author":{"role":"user"},"content":{"content_type":"text","parts":["Original synthetic prompt"]},"metadata":{"attachments":[{"id":"file-original"}]}}""", mode)
        val configured = request.copy(parentMessageId = edit.submissionParent, configuration = TurnConfiguration("fixture-edit", "high",
            mode == app.chud.core.PromptEditMode.WORK_FOLLOWUP, edit.conversation, promptEdit = edit))
        var attempts = 0
        val provider = object : TurnProvider {
            override suspend fun transmit(request: TurnRequest): TurnReceipt? { attempts++; throw IOException("Synthetic lost acknowledgement") }
            override suspend fun reconcile(request: TurnRequest): TurnReceipt? = null
        }
        SqliteTurnJournal(context, databaseName).use { store ->
            store.activate(scope); store.stage(configured)
            runCatching { ScopedTurnOutbox(scope, store, provider).send(configured.operationId) }
        }
        SqliteTurnJournal(context, databaseName).use { store ->
            assertEquals(configured, store.unfinished(scope.conversation.account)?.request)
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, ScopedTurnOutbox(scope, store, provider).send(configured.operationId).state)
            assertEquals(1, attempts)
        }
    }

    @Test
    fun configuredRequestAndRemoteCheckpointSurviveReopen() {
        val question = app.chud.core.AsyncQuestionRequest("call-fixture", "question-message", app.chud.core.RemoteTurnIdentity(working = "work-fixture"),
            listOf(app.chud.core.AsyncQuestion(app.chud.core.AsyncQuestionRequest.questionId("call-fixture", 0), "Which color?", listOf("Indigo", "Amber"))))
        val reply = app.chud.core.QuestionReply.fromAnswers(question, mapOf(question.questions.single().id to "Indigo"))
        val configured = request.copy(configuration = TurnConfiguration(
            "fixture-model", "high", true, null, files = listOf(TurnFile("file-fixture", "node-fixture", "Fixture.txt", "text/plain", "local-attachment")),
            questionReply = reply,
        ))
        SqliteTurnJournal(context, databaseName).use { store ->
            store.activate(scope)
            store.stage(configured)
            store.claim(scope, configured.operationId)
            store.checkpointConversation(scope, configured.operationId, "remote-conversation")
        }
        SqliteTurnJournal(context, databaseName).use { store ->
            assertEquals(configured, store.unfinished(scope.conversation.account)?.request)
            assertEquals("remote-conversation", store.remoteConversation(scope, configured.operationId))
            assertTrue(runCatching { store.stage(configured.copy(configuration = configured.configuration?.copy(effort = "max"))) }.isFailure)
            store.settle(accepted)
            store.finish(scope, configured.operationId)
            assertNull(store.unfinished(scope.conversation.account))
            assertNull(store.unfinished("other-account"))
        }
    }

    @Test
    fun interruptedSendSurvivesReopenAndReconcilesWithoutRetransmitting() = runBlocking {
        var sends = 0
        var receipt: TurnReceipt? = null
        val provider = object : TurnProvider {
            override suspend fun transmit(request: TurnRequest): TurnReceipt? {
                sends++
                throw IOException("Synthetic connection loss")
            }

            override suspend fun reconcile(request: TurnRequest): TurnReceipt? = receipt
        }
        SqliteTurnJournal(context, databaseName).use { store ->
            store.activate(scope)
            val outbox = ScopedTurnOutbox(scope, store, provider)
            outbox.stage(request)
            assertTrue(runCatching { outbox.send(request.operationId) }.exceptionOrNull() is IOException)
        }
        SqliteTurnJournal(context, databaseName).use { store ->
            val outbox = ScopedTurnOutbox(scope, store, provider)
            val pending = outbox.send(request.operationId)
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, pending.state)
            assertEquals(request, pending.request)
            assertEquals(1, sends)
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, outbox.reconcile(request.operationId).state)
            receipt = accepted
            val committed = outbox.reconcile(request.operationId)
            assertEquals(TurnState.ACKNOWLEDGED, committed.state)
            assertEquals(accepted, committed.receipt)
        }
        SqliteTurnJournal(context, databaseName).use { store ->
            assertEquals(accepted, store.read(scope, request.operationId).receipt)
        }
    }

    @Test
    fun upgradesExistingJournalAndRestoresOnlyTheExactDraftScope() = runBlocking {
        SqliteTurnJournal(context, databaseName).use { journal ->
            journal.activate(scope)
            journal.stage(request)
            journal.writableDatabase.execSQL("UPDATE pending_turn SET payload = ?, payload_format = 0", arrayOf(request.text))
            journal.writableDatabase.execSQL("DROP TABLE branch_draft")
            journal.writableDatabase.version = 1
        }

        val conversation = DraftConversation("workspace-fixture", "conversation-fixture")
        val parent = "parent-fixture"
        val value = "  Preserve the line break.\nAnd padding.  "
        BranchDraftStore(context, databaseName).save(conversation, parent, value)
        val reopened = BranchDraftStore(context, databaseName)
        assertEquals(BranchDraft(parent, value), reopened.read(conversation, parent))
        assertNull(reopened.read(conversation.copy(scope = "different-workspace"), parent))
        assertNull(reopened.read(conversation.copy(id = "different-conversation"), parent))
        assertNull(reopened.read(conversation, "different-parent"))
        SqliteTurnJournal(context, databaseName).use { journal ->
            assertEquals(request, journal.read(scope, request.operationId).request)
            journal.writableDatabase.rawQuery("SELECT typeof(payload) FROM pending_turn", null).use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("blob", row.getString(0))
            }
            journal.writableDatabase.execSQL("UPDATE branch_draft SET parent_id = 'different-parent'")
        }
        assertTrue(runCatching { reopened.read(conversation, "different-parent") }.isFailure)
        reopened.delete(conversation, "different-parent")
        assertTrue(reopened.saved(conversation).isEmpty())
    }

    @Test
    fun aPayloadCannotMoveBetweenOperations() {
        SqliteTurnJournal(context, databaseName).use { store ->
            store.activate(scope)
            store.stage(request)
            val second = request.copy(operationId = "other-operation", text = "Different content")
            store.stage(second)
            store.writableDatabase.execSQL(
                "UPDATE pending_turn SET payload = (SELECT payload FROM pending_turn WHERE operation_id = ?) WHERE operation_id = ?",
                arrayOf(request.operationId, second.operationId),
            )
            assertTrue(runCatching { store.read(scope, second.operationId) }.isFailure)
            assertEquals(request, store.read(scope, request.operationId).request)
        }
    }

    @Test
    fun concurrentSendCanClaimOnlyOnceAndLateReceiptCannotCrossAccountGeneration() = runBlocking {
        val reachedProvider = CompletableDeferred<TurnRequest>()
        val response = CompletableDeferred<TurnReceipt>()
        val provider = object : TurnProvider {
            override suspend fun transmit(request: TurnRequest): TurnReceipt {
                check(reachedProvider.complete(request)) { "Duplicate request reached the provider." }
                return response.await()
            }

            override suspend fun reconcile(request: TurnRequest): TurnReceipt? = null
        }
        SqliteTurnJournal(context, databaseName).use { store ->
            store.activate(scope)
            val outbox = ScopedTurnOutbox(scope, store, provider)
            outbox.stage(request)
            val first = async { runCatching { outbox.send(request.operationId) } }
            assertEquals(request, reachedProvider.await())
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, outbox.send(request.operationId).state)
            val next = scope.copy(accountGeneration = 2)
            store.activate(next)
            response.complete(accepted)
            assertTrue(first.await().exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { store.read(scope, request.operationId) }.exceptionOrNull() is IllegalStateException)
            val replacement = request.copy(scope = next, parentMessageId = "new-parent")
            assertEquals(replacement, store.stage(replacement).request)
        }
    }

    @Test
    fun wrongParentAndChangedPayloadCannotReplaceAnOperation() {
        SqliteTurnJournal(context, databaseName).use { store ->
            store.activate(scope)
            store.stage(request)
            assertTrue(runCatching { store.stage(request.copy(text = "Changed payload")) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(request, store.claim(scope, request.operationId))
            assertTrue(runCatching {
                store.settle(accepted.copy(parentMessageId = "different-parent"))
            }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(TurnState.ACCEPTANCE_UNKNOWN, store.read(scope, request.operationId).state)
        }
    }
}
