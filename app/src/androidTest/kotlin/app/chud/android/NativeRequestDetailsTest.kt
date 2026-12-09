package app.chud.android

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.*
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativeRequestDetailsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = "request-details-fixture-${UUID.randomUUID()}.db"
    private val directory = "$database.composer"
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @After fun clean() { jobs.cancel(); context.deleteDatabase(database); File(context.noBackupFilesDir, directory).deleteRecursively() }

    @Test fun readableRequestAndReceivedTextLeaveOpaqueSourceDataAndUncertainReceiptsInternal() {
        val account = "a".repeat(64)
        val conversation = "00000000-0000-4000-8000-000000000093"
        val parent = "00000000-0000-4000-8000-000000000094"
        val model = ProviderModel("fixture-model-slug", "Fixture model", null, listOf(ProviderThinkingEffort("extended", "High", null)))
        val file = ProviderLibraryFile("opaque-library-fixture", "opaque-file-fixture", "Workshop.txt", "text/plain")
        var submissions = 0
        lateinit var captured: TurnRequest
        val feed = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun thread(id: String, scope: String): ProviderThread = throw ProviderReadFailure(503)
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                submissions++; captured = request; observe(TurnStreamEvent.Ready); observe(TurnStreamEvent.Dispatched)
                observe(TurnStreamEvent.Message(conversation, ConversationMessage(id = "opaque-reply-fixture", revision = "fixture-revision",
                    parent = parent, blocks = listOf(ConversationBlock("text", "RAW_TRANSPORT_ONLY_FIXTURE", "Readable returned text.")), authorRole = "assistant")))
                return TurnStreamEnd(true, "eof", status = 503)
            }
        }
        lateinit var workspace: NativeWorkspaceState
        lateinit var turns: NativeTurnSession
        compose.runOnIdle { workspace = NativeWorkspaceState(feed, jobs); workspace.refresh() }
        compose.waitUntil(5_000) { workspace.accountScope == account }
        runBlocking { withContext(Dispatchers.Main.immediate) {
            workspace.modelsForReplyDetails(account, workspace.workspaceGeneration)
            val store = ComposerDraftStore(context, directory)
            val address = ComposerAddress(account, conversation, parent)
            store.stageLibraryFile(address, file)
            val composer = ComposerSession(store); val entry = composer.entry(address); composer.load(entry)
            composer.choose(entry, ComposerModelChoice(model.id, model.title, "extended", "High"))
            turns = NativeTurnSession(context, workspace, jobs, database)
            turns.restore(account, workspace.workspaceGeneration, composer)
            turns.send(entry, TextFieldState("A synthetic request for the workshop."), composer)
        } }
        compose.waitUntil(10_000) { !turns.running }
        compose.setContent { ChudTheme { Surface { Column { NativeTurnStatus(turns) } } } }
        compose.onNodeWithText("Request details").performClick()
        compose.onNodeWithText("Fixture model").assertIsDisplayed()
        compose.onNodeWithText("High").assertIsDisplayed()
        compose.onNodeWithText("Delivery").assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true")
            File(compose.activity.cacheDir, "chud-fixture-request-details.png").outputStream().use {
                compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        compose.onNodeWithText("Workshop.txt").performScrollTo().assertIsDisplayed()
        for (value in listOf(captured.operationId, parent, conversation, file.id, file.fileId,
            "Outbox state", "Bridge message updates", "Provider status", "Requested reply parent", "RAW_TRANSPORT_ONLY_FIXTURE"))
            compose.onNodeWithText(value, substring = true).assertDoesNotExist()
        compose.onNodeWithText("Read ChatGPT message").performScrollTo().performClick()
        compose.onNodeWithText("Received text").assertIsDisplayed()
        compose.onNodeWithText("Readable returned text.").assertIsDisplayed()
        compose.onNodeWithText("RAW_TRANSPORT_ONLY_FIXTURE").assertDoesNotExist()
        compose.onNodeWithText("opaque-reply-fixture").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.runOnIdle {
            assertEquals(1, submissions); assertTrue(turns.messageUpdates > 0)
            assertEquals("RAW_TRANSPORT_ONLY_FIXTURE", turns.messages.single { it.id == "opaque-reply-fixture" }.blocks.single().originalPayload)
            SqliteTurnJournal(context, database).use {
                val pending = requireNotNull(it.unfinished(account))
                assertEquals(TurnState.ACCEPTANCE_UNKNOWN, pending.state)
                assertEquals(captured.operationId, pending.request.operationId)
                assertEquals(file.fileId, pending.request.configuration?.files?.single()?.fileId)
            }
        }
    }
}
