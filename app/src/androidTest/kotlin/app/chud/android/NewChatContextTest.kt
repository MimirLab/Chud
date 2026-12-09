package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.ProviderProject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class NewChatContextTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "new-chat-context-fixture-${UUID.randomUUID()}"
    private val copied = "$name-snapshot"
    private val root = File(context.noBackupFilesDir, name)
    private val first = ComposerAddress("a".repeat(64))
    private fun project(n: Int) = ProviderProject("g-p-" + n.toString().padStart(32, '0'), "Synthetic project $n")
    @After fun clean() { root.deleteRecursively(); File(context.noBackupFilesDir, copied).deleteRecursively() }

    @Test fun projectPluginAndModelChangesPreserveEachOtherAndEveryStagedFile() = runBlocking {
        val store = ComposerDraftStore(context, name)
        val file = store.stage(first, "synthetic.txt", "text/plain", "Synthetic content".byteInputStream())
        val a = ComposerModelChoice("work-a", "Work A", "high", "High")
        val b = ComposerModelChoice("work-b", "Work B", "high", "High")
        store.choose(first, a)
        val selected = ComposerNewChatContext(project(1), listOf("plugin-off"))
        store.context(first, selected)
        store.choose(first, b)
        var read = ComposerDraftStore(context, name).read(first)
        assertEquals(selected, read.context)
        assertEquals(b, read.choice)
        assertEquals(listOf(file), read.attachments)
        store.context(first, selected.copy(project = null))
        read = store.read(first)
        assertNull(read.context.project)
        assertEquals(listOf("plugin-off"), read.context.disabledPluginIds)
        assertEquals(b, read.choice)
        assertEquals(listOf(file), read.attachments)
    }

    @Test fun aFrozenSnapshotRetainsContextWhileTheOrdinaryDraftChanges() = runBlocking {
        val store = ComposerDraftStore(context, name)
        val frozen = ComposerDraftStore(context, copied)
        val value = ComposerNewChatContext(project(1), listOf("plugin-off"))
        store.context(first, value)
        store.choose(first, ComposerModelChoice("work-a", "Work A"))
        store.snapshotTo(first, frozen, store.read(first), UUID.randomUUID().toString())
        store.context(first, ComposerNewChatContext(project(2), emptyList()))
        assertEquals(value, frozen.read(first).context)
        assertEquals(project(2), store.read(first).context.project)
        assertNull(ComposerDraftStore(context, name).read(ComposerAddress("b".repeat(64))).context.project)
    }

    @Test fun oldDraftsDefaultToNoExplicitContextAndCiphertextCannotMoveToAnotherWorkspace() = runBlocking {
        val store = ComposerDraftStore(context, name)
        assertEquals(ComposerNewChatContext(), store.read(first).context)
        store.context(first, ComposerNewChatContext(project(1), listOf("plugin-off")))
        fun directory(address: ComposerAddress): File {
            val bytes = address.identity().joinToString("") { "${it.length}:$it" }.toByteArray()
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            return File(root, hash)
        }
        val bytes = File(directory(first), "context").readBytes()
        assertFalse(bytes.toString(Charsets.UTF_8).contains("Synthetic project"))
        val other = ComposerAddress("b".repeat(64))
        store.read(other)
        File(directory(other), "context").writeBytes(bytes)
        val failure = runCatching { store.read(other) }.exceptionOrNull()
        assertNotNull("Workspace/schema-associated ciphertext must reject relocation", failure)
    }
}
