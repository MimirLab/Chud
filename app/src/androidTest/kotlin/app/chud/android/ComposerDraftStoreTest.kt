package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.chud.core.provider.ProviderLibraryFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposerDraftStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val directory = "composer-fixture-${UUID.randomUUID()}"
    private val root = File(context.noBackupFilesDir, directory)

    @After
    fun removeFixture() {
        root.deleteRecursively()
    }

    @Test
    fun choiceAndAttachmentReopenOnlyInTheExactDraft() = runBlocking {
        val address = ComposerAddress("fixture-workspace", "fixture-thread", "first-head")
        val choice = ComposerModelChoice("adaptive", "Fixture Adaptive", "extended", "Extended")
        val store = ComposerDraftStore(context, directory)
        val file = store.stage(address, "fictional-notes.txt", "text/plain", "abc".byteInputStream())
        store.choose(address, choice)

        val reopened = ComposerDraftStore(context, directory)
        assertEquals(ComposerDraftSnapshot(choice, listOf(file)), reopened.read(address))
        assertEquals(3L, file.byteCount)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", file.sha256)
        for (other in listOf(address.copy(parent = "alternate"), address.copy(scope = "other-account"), ComposerAddress(address.scope))) {
            assertEquals(ComposerDraftSnapshot(null, emptyList()), reopened.read(other))
        }

        val contents = root.walkTopDown().filter(File::isFile).toList()
        assertEquals(3, contents.size)
        assertFalse(contents.first { it.name == "body" }.readBytes().contentEquals("abc".toByteArray()))
        assertFalse(contents.first { it.name == "metadata" }.readText().contains(file.name))
        assertFalse(contents.first { it.name == "options" }.readText().contains(choice.title))

        reopened.remove(address, file.id)
        reopened.choose(address, null)
        assertEquals(ComposerDraftSnapshot(null, emptyList()), store.read(address))
    }

    @Test
    fun allocationIntentAndExactReceiptSurviveReopenWithoutRegressing() = runBlocking {
        val address = ComposerAddress("workspace", "thread", "parent")
        val store = ComposerDraftStore(context, directory)
        var file = store.stage(address, "upload.txt", "text/plain", "Synthetic data".byteInputStream())
        file = store.updateUpload(address, file, AttachmentUpload())
        assertEquals(file, ComposerDraftStore(context, directory).read(address).attachments.single())
        file = store.updateUpload(address, file, AttachmentUpload(state = AttachmentUploadState.REFUSED))
        file = store.updateUpload(address, file, AttachmentUpload())
        file = store.updateUpload(address, file, AttachmentUpload("file-exact", "node-exact"))
        val allocated = file
        assertThrows(IllegalStateException::class.java) { runBlocking { store.updateUpload(address, allocated, AttachmentUpload("file-other", "node-exact")) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { store.updateUpload(address, allocated, AttachmentUpload("file-exact", "node-other")) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { store.updateUpload(address, allocated, AttachmentUpload()) } }
        file = store.updateUpload(address, file, AttachmentUpload("file-exact", "node-exact", AttachmentUploadState.CONFIRMED))
        assertEquals(file, ComposerDraftStore(context, directory).read(address).attachments.single())
        val confirmed = file
        assertThrows(IllegalStateException::class.java) { runBlocking { store.updateUpload(address, confirmed, AttachmentUpload("file-exact", "node-exact")) } }
        assertEquals(emptyList<ComposerAttachment>(), store.read(address.copy(parent = "other")).attachments)
    }

    @Test
    fun legacyUploadReceiptsReopenWithoutLosingTheirIdentity() = runBlocking {
        val address = ComposerAddress("legacy-workspace", "legacy-thread", "parent")
        val store = ComposerDraftStore(context, directory)
        val file = store.stage(address, "legacy.txt", "text/plain", "Original bytes".byteInputStream())
        val upload = File(root.walkTopDown().single { it.isDirectory && it.name == file.id }, "upload")
        val cipher = LocalTextCipher("app.chud.android.composer-metadata.v1")
        for (confirmed in listOf(false, true)) {
            // The encrypted v1 shape predates the explicit state field.
            val legacy = JSONObject().put("fileId", "file-legacy").put("confirmed", confirmed)
            if (confirmed) legacy.put("libraryId", "node-legacy")
            upload.writeBytes(cipher.seal(legacy.toString(), address.identity() + file.id + "upload"))
            val reopened = ComposerDraftStore(context, directory).read(address).attachments.single() as ComposerAttachment.Local
            assertEquals("file-legacy", reopened.upload?.fileId)
            assertEquals(if (confirmed) "node-legacy" else null, reopened.upload?.libraryId)
            assertEquals(if (confirmed) AttachmentUploadState.CONFIRMED else AttachmentUploadState.ALLOCATED, reopened.upload?.state)
        }
    }

    @Test
    fun libraryReferencesAreDurableAndNeverCreateAFileBody() = runBlocking {
        val address = ComposerAddress("workspace", "thread", "first")
        val file = ProviderLibraryFile("library-node", "file-id", "Library fixture", "text/plain")
        val store = ComposerDraftStore(context, directory)
        val reference = store.stageLibraryFile(address, file)
        assertEquals(reference, store.stageLibraryFile(address, file))
        assertEquals(listOf(reference), ComposerDraftStore(context, directory).read(address).attachments)
        assertEquals(emptyList<ComposerAttachment>(), store.read(address.copy(parent = "alternate")).attachments)
        assertFalse(root.walkTopDown().any { it.name == "body" })
        store.remove(address, reference.id)
        assertEquals(emptyList<ComposerAttachment>(), store.read(address).attachments)
    }

    @Test
    fun copyFailureDoesNotPublishPartialBytes() = runBlocking {
        val address = ComposerAddress("fixture-account")
        val store = ComposerDraftStore(context, directory)
        val broken = object : InputStream() {
            override fun read(): Int = error("Bulk read expected")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (buffer[offset] == 7.toByte()) throw IOException("Fixture disconnected")
                buffer[offset] = 7
                return 1
            }
        }
        val failure = assertThrows(IOException::class.java) {
            runBlocking { store.stage(address, "incomplete.txt", "text/plain", broken) }
        }
        assertNotNull(failure)
        assertNull(root.walkTopDown().firstOrNull(File::isFile))
        assertEquals(ComposerDraftSnapshot(null, emptyList()), store.read(address))
    }

    @Test
    fun oversizedInputStopsBeforePublishingAndPreservesExistingDraftReceipts() = runBlocking {
        val address = ComposerAddress("bounded-fixture", "thread", "head")
        val store = ComposerDraftStore(context, directory)
        val choice = ComposerModelChoice("fixture-model", "Fixture model", "high", "High")
        store.choose(address, choice)
        val original = store.stage(address, "Keep.txt", "text/plain", "Keep these bytes".byteInputStream())
        store.updateUpload(address, original, AttachmentUpload())
        val before = store.read(address)
        // A finite hostile stream keeps the old-build counterexample safe to run.
        val input = RepeatedInput(LIBRARY_UPLOAD_MAX_BYTES.toLong() + 1024 * 1024)
        assertThrows(IOException::class.java) {
            runBlocking { store.stage(address, "Too large.bin", "application/octet-stream", input) }
        }
        assertEquals(LIBRARY_UPLOAD_MAX_BYTES.toLong() + 1, input.consumed)
        assertEquals(before, ComposerDraftStore(context, directory).read(address))
        assertEquals(1, root.walkTopDown().count { it.name == "body" })
        assertFalse(root.walkTopDown().any { it.name.startsWith(".pending-") })
    }

    @Test
    fun anExactLimitInputStillRoundTripsWithItsOriginalDigest() = runBlocking {
        val address = ComposerAddress("exact-bound-fixture")
        val store = ComposerDraftStore(context, directory)
        val input = RepeatedInput(LIBRARY_UPLOAD_MAX_BYTES.toLong())
        val attachment = store.stage(address, "Exact.bin", "application/octet-stream", input)
        assertEquals(LIBRARY_UPLOAD_MAX_BYTES.toLong(), attachment.byteCount)
        assertEquals("9967cd5fffa2328e7451ace458479c60da382328bd8e6df681f0201361fb4916", attachment.sha256)
        val bytes = store.uploadBody(address, attachment)
        try {
            assertEquals(LIBRARY_UPLOAD_MAX_BYTES, bytes.size)
            assertEquals(true, bytes.all { it == 0x5a.toByte() })
        } finally { bytes.fill(0) }
    }

    @Test
    fun aRejectedImageKeepsTheComposerUsableAndExplainsTheSizeLimit() = runBlocking {
        val address = ComposerAddress("composer-size-fixture")
        val store = ComposerDraftStore(context, directory)
        val original = store.stage(address, "Original.txt", "text/plain", "Original".byteInputStream())
        val session = ComposerSession(store)
        val entry = session.entry(address)
        session.load(entry)
        val choice = ComposerModelChoice("fixture-model", "Fixture model", "high", "High")
        session.choose(entry, choice)
        val input = RepeatedInput(LIBRARY_UPLOAD_MAX_BYTES.toLong() + 1)
        assertFalse(session.stageImage(entry, "Oversized.png", "image/png") { input })
        assertFalse(entry.busy)
        assertEquals("Chud supports attachments up to 20 MiB.", entry.error)
        assertEquals(listOf(original), entry.files)
        assertEquals(choice, entry.choice)
        assertEquals(listOf(original), store.read(address).attachments)
        assertEquals(true, session.stageImage(entry, "Small.png", "image/png") { "Small fixture".byteInputStream() })
        assertNull(entry.error)
        assertEquals(2, entry.files.size)
        assertEquals(choice, entry.choice)
    }

    private class RepeatedInput(private val length: Long) : InputStream() {
        var consumed = 0L
            private set
        override fun read(): Int = if (consumed == length) -1 else { consumed++; 0x5a }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (consumed == this.length) return -1
            val count = minOf(length.toLong(), this.length - consumed).toInt()
            buffer.fill(0x5a.toByte(), offset, offset + count)
            consumed += count
            return count
        }
    }

    @Test
    fun aQueuedSnapshotOwnsEncryptedBytesAndIndependentUploadReceiptsAfterDraftRemoval() = runBlocking {
        val address = ComposerAddress("queue-fixture", "thread", "origin")
        val choice = ComposerModelChoice("fixture-work", "Fixture Work", "high", "High")
        val source = ComposerDraftStore(context, directory)
        val target = ComposerDraftStore(context, "$directory/queued-item")
        var local = source.stage(address, "Queued.txt", "text/plain", "Synthetic queued bytes".byteInputStream())
        local = source.updateUpload(address, local, AttachmentUpload("file-exact", "node-exact"))
        val library = source.stageLibraryFile(address, ProviderLibraryFile("other-node", "other-file", "Reference.txt", "text/plain"))
        source.choose(address, choice)
        val frozen = ComposerDraftSnapshot(choice, listOf(local, library))
        val owner = UUID.randomUUID().toString()
        source.snapshotTo(address, target, frozen, owner)
        assertEquals(owner, target.snapshotOwner(address))
        assertNull(source.snapshotOwner(address))
        local = source.updateUpload(address, local, AttachmentUpload("file-exact", "node-exact", AttachmentUploadState.CONFIRMED))
        source.choose(address, choice.copy(model = "later-model"))
        assertEquals(frozen, target.read(address))
        source.remove(address, local.id)
        source.remove(address, library.id)
        assertEquals(frozen, target.read(address))
        val queued = target.read(address).attachments.filterIsInstance<ComposerAttachment.Local>().single()
        assertEquals("Synthetic queued bytes", target.uploadBody(address, queued).decodeToString())
        assertEquals(AttachmentUploadState.ALLOCATED, queued.upload?.state)
        assertEquals(emptyList<ComposerAttachment>(), source.read(address).attachments)
        assertEquals("later-model", source.read(address).choice?.model)
        val bodies = root.walkTopDown().filter { it.name == "body" }.toList()
        assertEquals(1, bodies.size)
        assertFalse(bodies.single().readBytes().contentEquals("Synthetic queued bytes".toByteArray()))
        assertThrows(IllegalStateException::class.java) { runBlocking { source.snapshotTo(address, target, frozen) } }
        assertEquals(frozen, target.read(address))
    }

    @Test
    fun aChangedAttachmentCannotPublishAPartialQueueSnapshotOrRemoveTheDraft() = runBlocking {
        val address = ComposerAddress("queue-fixture", "thread", "origin")
        val source = ComposerDraftStore(context, directory)
        val targetRoot = File(root, "rejected-item")
        val target = ComposerDraftStore(context, "$directory/rejected-item")
        val first = source.stage(address, "First.txt", "text/plain", "First bytes".byteInputStream())
        val second = source.stage(address, "Second.txt", "text/plain", "Second bytes".byteInputStream())
        val original = source.read(address)
        val changed = original.copy(attachments = listOf(first, second.copy(byteCount = second.byteCount + 1)))
        assertThrows(IllegalStateException::class.java) { runBlocking { source.snapshotTo(address, target, changed) } }
        assertEquals(original, source.read(address))
        assertFalse(targetRoot.walkTopDown().any(File::isFile))
        assertFalse(targetRoot.listFiles().orEmpty().any { it.name.startsWith(".pending-") })
        assertEquals(ComposerDraftSnapshot(null, emptyList()), target.read(address))
    }
}
