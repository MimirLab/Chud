package app.chud.android

import android.content.Context
import androidx.compose.foundation.text.input.TextFieldState
import androidx.test.core.app.ApplicationProvider
import app.chud.core.TurnRequest
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NewChatSubmissionTest {
    @Test fun writingPatchesUpdateAnObservedSendReplyWithoutSupplyingMessageAuthority(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "writing-send-fixture-${UUID.randomUUID()}"
        val conversation = "00000000-0000-4000-8000-000000000085"
        val captured = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val model = ProviderModel("writing-fixture", "Synthetic model", null)
        val feed = object : ProjectFixtureFeed() {
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Ready); observe(TurnStreamEvent.Dispatched); observe(TurnStreamEvent.Input(conversation))
                val message = ProviderResponse.parse("""{"scope":"$account","payload":{"message":{"id":"observed-reply","author":{"role":"assistant"},"content":"Original reply"}}}""").streamMessage()
                observe(TurnStreamEvent.Message(conversation, message))
                fun patch(id: String) = requireNotNull(ProviderResponse.parse("""{"scope":"$account","payload":{"patch":{"type":"writing_blocks_metadata_patch","message_id":"$id","writing_blocks":{"doc":{"index":0,"content":"Updated streamed document"}}}}}""").writingBlockPatch())
                observe(TurnStreamEvent.Writing(conversation, listOf(patch("observed-reply"), patch("unobserved-message"))))
                captured.complete(Unit); release.await()
                return TurnStreamEnd(true, "closed")
            }
        }
        try { withContext(Dispatchers.Main) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                val workspace = NativeWorkspaceState(feed, jobs); workspace.refresh()
                withTimeout(5_000) { while (workspace.modelCatalogue == null) delay(5) }
                val composer = ComposerSession(ComposerDraftStore(context, "$name.composer"))
                val entry = composer.entry(ComposerAddress(feed.account)); composer.load(entry)
                composer.choose(entry, ComposerModelChoice(model.id, model.title))
                val turns = NativeTurnSession(context, workspace, jobs, "$name.db")
                turns.restore(feed.account, workspace.workspaceGeneration, composer)
                turns.send(entry, TextFieldState("Synthetic question"), composer)
                withTimeout(5_000) { captured.await() }
                val reply = turns.messages.single { it.sourceMessageId == "observed-reply" }
                assertEquals("Updated streamed document", reply.blocks.flatMap { it.documents }.single().content)
                assertFalse(turns.messages.any { it.sourceMessageId == "unobserved-message" })
                assertEquals(1, turns.messageUpdates)
                assertEquals(1, turns.providerMessageIds.size)
            } finally { release.complete(Unit); jobs.cancel() }
        } } finally { context.deleteDatabase("$name.db"); File(context.noBackupFilesDir, "$name.composer").deleteRecursively() }
    }

    @Test fun sendFreezesProjectPluginsTextModelAndFilesBeforeAnAsynchronousUpload(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "new-chat-send-fixture-${UUID.randomUUID()}"
        val uploadEntered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val captured = CompletableDeferred<TurnRequest>()
        val model = ProviderModel("work-fixture", "Synthetic Work model", null, workMode = true)
        val first = ProviderProject("g-p-" + "1".repeat(32), "First project")
        val second = ProviderProject("g-p-" + "2".repeat(32), "Second project")
        val feed = object : ProjectFixtureFeed() {
            override suspend fun models(scope: String) = listOf(model)
            override suspend fun uploadToLibrary(address: ComposerAddress, attachment: ComposerAttachment.Local, body: ByteArray,
                                                  checkpoint: suspend (AttachmentUpload) -> Unit): ProviderLibraryUpload {
                uploadEntered.complete(Unit); release.await()
                checkpoint(AttachmentUpload("file-fixture", "library-fixture"))
                return ProviderLibraryUpload("file-fixture", "library-fixture")
            }
            override suspend fun libraryNode(scope: String, libraryId: String, fileId: String) = ProviderLibraryFile(libraryId, fileId, "Synthetic.txt", "text/plain")
            override suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                captured.complete(request)
                return TurnStreamEnd(false, "synthetic_no_dispatch")
            }
        }
        try { withContext(Dispatchers.Main) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                val workspace = NativeWorkspaceState(feed, jobs)
                workspace.refresh()
                withTimeout(5_000) { while (workspace.modelCatalogue == null) delay(5) }
                val address = ComposerAddress(feed.account)
                val store = ComposerDraftStore(context, "$name.composer")
                store.choose(address, ComposerModelChoice(model.id, model.title))
                store.context(address, ComposerNewChatContext(first, listOf("original-disabled")))
                val originalTool = app.chud.core.ComposerToolChoice("search", "Web search")
                store.tool(address, originalTool)
                store.stage(address, "Synthetic.txt", "text/plain", "Synthetic file bytes".byteInputStream())
                val composer = ComposerSession(store)
                val entry = composer.entry(address); composer.load(entry)
                val field = TextFieldState("Original prompt")
                val turns = NativeTurnSession(context, workspace, jobs, "$name.db")
                turns.restore(feed.account, workspace.workspaceGeneration, composer)
                turns.send(entry, field, composer)
                withTimeout(5_000) { uploadEntered.await() }
                // Simulate an independent draft-context update while upload owns its original file.
                entry.context = ComposerNewChatContext(second, emptyList())
                entry.choice = ComposerModelChoice("later-choice", "Later model")
                entry.tool = app.chud.core.ComposerToolChoice("picture_v2", "Create image")
                field.edit { replace(0, length, "Later prompt") }
                release.complete(Unit)
                val request = withTimeout(5_000) { captured.await() }
                assertEquals(first.id, request.configuration?.projectId)
                assertEquals(listOf("original-disabled"), request.configuration?.disabledPluginIds)
                assertEquals(model.id, request.configuration?.model)
                assertEquals(originalTool, request.configuration?.tool)
                assertEquals("Original prompt", request.text)
                assertEquals("file-fixture", request.configuration?.files?.single()?.fileId)
                assertEquals(second, entry.context.project)
                assertEquals("picture_v2", entry.tool?.id)
                assertEquals("Later prompt", field.text.toString())
            } finally { jobs.cancel() }
        } } finally { context.deleteDatabase("$name.db"); File(context.noBackupFilesDir, "$name.composer").deleteRecursively() }
    }
}
