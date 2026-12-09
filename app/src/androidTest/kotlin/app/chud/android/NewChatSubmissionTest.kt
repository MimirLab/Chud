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
                field.edit { replace(0, length, "Later prompt") }
                release.complete(Unit)
                val request = withTimeout(5_000) { captured.await() }
                assertEquals(first.id, request.configuration?.projectId)
                assertEquals(listOf("original-disabled"), request.configuration?.disabledPluginIds)
                assertEquals(model.id, request.configuration?.model)
                assertEquals("Original prompt", request.text)
                assertEquals("file-fixture", request.configuration?.files?.single()?.fileId)
                assertEquals(second, entry.context.project)
                assertEquals("Later prompt", field.text.toString())
            } finally { jobs.cancel() }
        } } finally { context.deleteDatabase("$name.db"); File(context.noBackupFilesDir, "$name.composer").deleteRecursively() }
    }
}
