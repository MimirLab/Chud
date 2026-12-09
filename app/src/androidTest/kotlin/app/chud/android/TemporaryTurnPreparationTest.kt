package app.chud.android

import android.content.Context
import androidx.compose.foundation.text.input.TextFieldState
import androidx.test.core.app.ApplicationProvider
import app.chud.core.TurnState
import app.chud.core.turnInputDigest
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TemporaryTurnPreparationTest {
    @Test fun aChangedTemporaryChatPreservesTheDraftAndRetiresOnlyTheUndispatchedAttempt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = "temporary-send-fixture-${UUID.randomUUID()}.db"
        val directory = "$database.composer"
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { withContext(Dispatchers.Main.immediate) {
            val account = "a".repeat(64)
            val conversation = "00000000-0000-4000-8000-000000000091"
            val parent = "00000000-0000-4000-8000-000000000092"
            val model = ProviderModel("temporary-fixture", "Fixture model", null)
            var submissions = 0
            lateinit var request: app.chud.core.TurnRequest
            val feed = object : FixtureFeed() {
                override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
                override suspend fun models(scope: String) = listOf(model)
                override suspend fun thread(id: String, scope: String): ProviderThread = error("No saved response read without dispatch")
                override suspend fun submit(value: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                    submissions++; request = value
                    observe(TurnStreamEvent.Ready)
                    return TurnStreamEnd(false, "unavailable", issue = "temporary_changed")
                }
            }
            val workspace = NativeWorkspaceState(feed, jobs); workspace.refresh()
            withTimeout(5_000) { while (workspace.accountScope == null) delay(10) }
            workspace.modelsForReplyDetails(account, workspace.workspaceGeneration)
            val composer = ComposerSession(ComposerDraftStore(context, directory))
            val entry = composer.entry(ComposerAddress(account, conversation, parent)); composer.load(entry)
            val choice = ComposerModelChoice(model.id, model.title); composer.choose(entry, choice)
            val field = TextFieldState("Keep this unsent temporary draft.")
            val turns = NativeTurnSession(context, workspace, jobs, database)
            turns.restore(account, workspace.workspaceGeneration, composer)
            turns.send(entry, field, composer)
            withTimeout(5_000) { while (turns.running) delay(10) }
            assertEquals(1, submissions); assertFalse(turns.dispatchObserved); assertFalse(turns.inputVerified)
            assertNull(turns.pending); assertEquals("Keep this unsent temporary draft.", field.text.toString())
            assertEquals(choice, entry.choice)
            assertEquals("This temporary chat changed. Refresh it before sending.", turns.error)
            SqliteTurnJournal(context, database).use {
                assertNull(it.unfinished(account))
                val reference = requireNotNull(it.dependencyReference(request.scope, request.operationId))
                assertEquals(TurnState.REJECTED, reference.state)
                assertEquals(turnInputDigest(request.text), reference.inputDigest)
                assertTrue(reference.finished)
                assertNull(it.claim(request.scope, request.operationId))
            }
            val restored = NativeTurnSession(context, workspace, jobs, database)
            restored.restore(account, workspace.workspaceGeneration, composer)
            assertNull(restored.pending); assertEquals(1, submissions)
        } } finally { jobs.cancel(); context.deleteDatabase(database); File(context.noBackupFilesDir, directory).deleteRecursively() }
    }
}
