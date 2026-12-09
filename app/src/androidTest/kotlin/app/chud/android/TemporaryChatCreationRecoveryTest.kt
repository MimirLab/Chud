package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class TemporaryChatCreationRecoveryTest {
    @Test fun restoredCreationRequiresExplicitTemporaryReadbackAndNeverSendsAgain() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (temporary in listOf(null, false, true)) {
            val database = "temporary-creation-fixture-${UUID.randomUUID()}.db"
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try { withContext(Dispatchers.Main.immediate) {
                val account = "a".repeat(64)
                val conversation = "00000000-0000-4000-8000-a00000001083"
                lateinit var request: TurnRequest
                var submissions = 0
                val feed = object : FixtureFeed() {
                    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
                    override suspend fun models(scope: String) = listOf(ProviderModel("fixture-model", "Fixture model", null))
                    override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                        submissions++; error("A restored unknown creation must not submit")
                    }
                    override suspend fun thread(id: String, scope: String): ProviderThread {
                        assertEquals(conversation, id)
                        return ProviderResponse.parse(JSONObject().put("scope", account).put("payload", JSONObject()
                            .put("conversation_id", conversation).put("is_temporary_chat", temporary).put("current_node", "reply")
                            .put("mapping", JSONObject().put("root", JSONObject())
                                .put(request.operationId, JSONObject().put("parent", "root").put("message", JSONObject()
                                    .put("id", request.operationId).put("author", JSONObject().put("role", "user")).put("content", request.text)))
                                .put("reply", JSONObject().put("parent", request.operationId).put("message", JSONObject()
                                    .put("id", "reply").put("author", JSONObject().put("role", "assistant")).put("content", "Synthetic temporary reply").put("end_turn", true)))))
                            .toString()).thread(id)
                    }
                }
                val workspace = NativeWorkspaceState(feed, jobs)
                workspace.refresh()
                withTimeout(5_000) { while (workspace.accountScope == null) delay(5) }
                request = TurnRequest("fixture-creation", TurnScope(ConversationKey(account, account, conversation), workspace.workspaceGeneration),
                    "root", "Synthetic temporary request", TurnConfiguration("fixture-model", null, false, null,
                        temporaryChat = TemporaryChatCreation(false)))
                SqliteTurnJournal(context, database).use {
                    it.activate(request.scope); it.stage(request); it.claim(request.scope, request.operationId)
                    it.checkpointConversation(request.scope, request.operationId, conversation)
                }
                val turns = NativeTurnSession(context, workspace, jobs, database)
                turns.restore(account, workspace.workspaceGeneration, null)
                withTimeout(5_000) { while (turns.running) delay(5) }
                assertEquals(0, submissions)
                SqliteTurnJournal(context, database).use { journal ->
                    if (temporary == true) {
                        assertNull(turns.pending); assertNotNull(turns.completed); assertNull(turns.error)
                        assertTrue(turns.inputVerified)
                        assertEquals(request, turns.completed?.request)
                        assertEquals(TurnState.ACKNOWLEDGED, journal.dependencyReference(request.scope, request.operationId)?.state)
                        assertNull(journal.unfinished(account))
                    } else {
                        assertEquals("ChatGPT hasn’t confirmed this as a Temporary Chat. Check the response before continuing.", turns.error)
                        assertEquals(request, turns.pending?.request)
                        assertEquals(TurnState.ACCEPTANCE_UNKNOWN, turns.pending?.state)
                        assertEquals(request, journal.unfinished(account)?.request)
                        assertFalse(journal.finished(request.scope, request.operationId))
                    }
                }
            } } finally { jobs.cancel(); context.deleteDatabase(database) }
        }
    }
}
