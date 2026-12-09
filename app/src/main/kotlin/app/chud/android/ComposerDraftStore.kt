package app.chud.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import app.chud.core.provider.ProviderLibraryFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ComposerAddress(val scope: String, val conversation: String? = null, val parent: String? = null) {
    init {
        require(scope.isNotBlank())
        require((conversation == null && parent == null) || (!conversation.isNullOrBlank() && !parent.isNullOrBlank()))
    }

    fun identity() = arrayOf(scope, conversation.orEmpty(), parent.orEmpty())
}

internal data class ComposerModelChoice(
    val model: String,
    val title: String,
    val effort: String? = null,
    val effortLabel: String? = null,
)

internal const val LIBRARY_UPLOAD_MAX_BYTES = 20 * 1024 * 1024
internal val ATTACHMENT_SIZE_MESSAGE = "Chud supports attachments up to ${LIBRARY_UPLOAD_MAX_BYTES / (1024 * 1024)} MiB."
internal class AttachmentTooLarge : IOException(ATTACHMENT_SIZE_MESSAGE)

internal enum class AttachmentUploadState { ALLOCATION_UNKNOWN, ALLOCATED, CONFIRMED, REFUSED }

internal data class AttachmentUpload(
    val fileId: String? = null, val libraryId: String? = null,
    val state: AttachmentUploadState = if (fileId == null) AttachmentUploadState.ALLOCATION_UNKNOWN else AttachmentUploadState.ALLOCATED,
) {
    val confirmed: Boolean get() = state == AttachmentUploadState.CONFIRMED
    init {
        when (state) {
            AttachmentUploadState.ALLOCATION_UNKNOWN, AttachmentUploadState.REFUSED -> require(fileId == null && libraryId == null)
            AttachmentUploadState.ALLOCATED -> require(!fileId.isNullOrBlank())
            AttachmentUploadState.CONFIRMED -> require(!fileId.isNullOrBlank() && !libraryId.isNullOrBlank())
        }
    }
}

internal sealed interface ComposerAttachment {
    val id: String
    val name: String
    val mime: String

    data class Local(
        override val id: String,
        override val name: String,
        override val mime: String,
        val byteCount: Long,
        val sha256: String,
        val upload: AttachmentUpload? = null,
    ) : ComposerAttachment

    data class Library(override val id: String, val file: ProviderLibraryFile) : ComposerAttachment {
        override val name: String get() = file.name
        override val mime: String get() = file.mime
    }
}

internal data class ComposerDraftSnapshot(val choice: ComposerModelChoice?, val attachments: List<ComposerAttachment>,
                                        val context: ComposerNewChatContext = ComposerNewChatContext(),
                                        val tool: app.chud.core.ComposerToolChoice? = null)

internal class ComposerDraftStore(context: Context, directory: String = "composer-drafts") {
    private val resolver = context.applicationContext.contentResolver
    private val root = File(context.noBackupFilesDir, directory)

    suspend fun read(address: ComposerAddress): ComposerDraftSnapshot = access(address) { directory ->
        directory.listFiles()?.filter { it.name.startsWith(".pending-") || it.name.startsWith(".removed-") }
            ?.forEach { it.deleteRecursively() }
        val options = AtomicFile(File(directory, "options"))
        val choice = try {
            val value = decode(options.readFully(), address.identity() + "options")
            value.optString("model").takeIf(String::isNotBlank)?.let { model ->
                ComposerModelChoice(model, value.getString("title"), value.optional("effort"), value.optional("effortLabel"))
            }
        } catch (_: FileNotFoundException) {
            null
        }
        val attachments = directory.listFiles().orEmpty().filter { it.isDirectory && attachmentId.matches(it.name) }
            .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            .map { readAttachment(address, it) }
        val context = try {
            val file = AtomicFile(File(directory, "context"))
            require(file.baseFile.length() <= 1024 * 1024)
            ComposerNewChatContext.fromJson(decode(file.readFully(), address.identity() + "new-chat-context"))
        } catch (_: FileNotFoundException) { ComposerNewChatContext() }
        val tool = try {
            val file = AtomicFile(File(directory, "tool")); require(file.baseFile.length() <= 8192)
            val value = decode(file.readFully(), address.identity() + "composer-tool")
            value.asComposerTool()
        } catch (_: FileNotFoundException) { null }
        ComposerDraftSnapshot(choice, attachments, context, tool)
    }

    suspend fun context(address: ComposerAddress, context: ComposerNewChatContext) = access(address) { directory ->
        val file = AtomicFile(File(directory, "context"))
        val bytes = metadataCipher.seal(context.toJson().toString(), address.identity() + "new-chat-context")
        require(bytes.size <= 1024 * 1024)
        val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (failure: Exception) { file.failWrite(output); throw failure }
    }

    suspend fun choose(address: ComposerAddress, choice: ComposerModelChoice?) = access(address) { directory ->
        val options = AtomicFile(File(directory, "options"))
        val data = JSONObject().put("model", choice?.model).put("title", choice?.title)
            .put("effort", choice?.effort).put("effortLabel", choice?.effortLabel)
        val bytes = metadataCipher.seal(data.toString(), address.identity() + "options")
        val output = options.startWrite()
        try {
            output.write(bytes)
            options.finishWrite(output)
        } catch (failure: Exception) {
            options.failWrite(output)
            throw failure
        }
    }

    suspend fun tool(address: ComposerAddress, tool: app.chud.core.ComposerToolChoice?) = access(address) { directory ->
        val file = AtomicFile(File(directory, "tool"))
        if (tool == null) file.delete()
        else {
            val bytes = metadataCipher.seal(tool.json().toString(), address.identity() + "composer-tool")
            require(bytes.size <= 8192)
            val out = file.startWrite()
            try { out.write(bytes); file.finishWrite(out) } catch (failure: Exception) { file.failWrite(out); throw failure }
        }
    }

    /** A queue owns its own immutable bytes and checkpoints at the same authenticated origin. */
    suspend fun snapshotTo(address: ComposerAddress, target: ComposerDraftStore, snapshot: ComposerDraftSnapshot, owner: String? = null) = access(address) { source ->
        val destination = target.directory(address)
        require(source.canonicalFile != destination.canonicalFile)
        check(!destination.exists()) { "The queued snapshot already exists." }
        check(target.root.mkdirs() || target.root.isDirectory)
        val pending = File(target.root, ".pending-queue-${UUID.randomUUID()}")
        check(pending.mkdir())
        try {
            val choice = snapshot.choice
            val options = JSONObject().put("model", choice?.model).put("title", choice?.title)
                .put("effort", choice?.effort).put("effortLabel", choice?.effortLabel)
            FileOutputStream(File(pending, "options")).use { output ->
                output.write(metadataCipher.seal(options.toString(), address.identity() + "options"))
                output.fd.sync()
            }
            FileOutputStream(File(pending, "context")).use { output ->
                output.write(metadataCipher.seal(snapshot.context.toJson().toString(), address.identity() + "new-chat-context"))
                output.fd.sync()
            }
            snapshot.tool?.let { tool ->
                FileOutputStream(File(pending, "tool")).use { output ->
                    output.write(metadataCipher.seal(tool.json().toString(), address.identity() + "composer-tool"))
                    output.fd.sync()
                }
            }
            if (owner != null) {
                require(UUID.fromString(owner).toString() == owner)
                FileOutputStream(File(pending, "owner")).use { output ->
                    output.write(metadataCipher.seal(owner, address.identity() + "queue-owner"))
                    output.fd.sync()
                }
            }
            require(snapshot.attachments.map { it.id }.distinct().size == snapshot.attachments.size)
            for (file in snapshot.attachments) {
                coroutineContext.ensureActive()
                require(attachmentId.matches(file.id))
                val original = File(source, file.id)
                check(readAttachment(address, original) == file) { "The staged attachment changed." }
                val owned = File(pending, file.id)
                check(owned.mkdir())
                for (name in listOf("metadata", "body", "upload")) {
                    val from = File(original, name)
                    if (!from.isFile) continue
                    val to = File(owned, name)
                    // Bodies and metadata are immutable. A checkpoint is copied so even
                    // independent AtomicFile recovery cannot change another owner's receipt.
                    val linked = if (name == "upload") false else try {
                        Files.createLink(to.toPath(), from.toPath())
                        true
                    } catch (_: UnsupportedOperationException) { false }
                    catch (_: java.io.IOException) { false }
                    if (!linked) from.inputStream().use { input ->
                        FileOutputStream(to).use { output ->
                            val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = input.read(bytes)
                                if (count < 0) break
                                if (count > 0) output.write(bytes, 0, count)
                            }
                            output.fd.sync()
                        }
                    }
                }
                syncDirectory(owned)
            }
            syncDirectory(pending)
            coroutineContext.ensureActive()
            Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            syncDirectory(target.root)
        } finally {
            if (pending.exists()) pending.deleteRecursively()
        }
    }

    suspend fun snapshotOwner(address: ComposerAddress): String? = access(address) { directory ->
        val file = File(directory, "owner")
        if (!file.isFile) null else metadataCipher.open(file.readBytes(), address.identity() + "queue-owner")
    }

    suspend fun attach(address: ComposerAddress, uri: Uri): ComposerAttachment {
        require(uri.scheme == "content")
        return withContext(Dispatchers.IO) {
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf(String::isNotBlank) else null
            } ?: "Attachment"
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            checkNotNull(resolver.openInputStream(uri)).use { input -> stage(address, name, mime, input) }
        }
    }

    suspend fun stage(address: ComposerAddress, name: String, mime: String, input: InputStream): ComposerAttachment.Local =
        access(address) { directory ->
            val id = UUID.randomUUID().toString()
            val identity = address.identity() + id
            publishAttachment(directory, id, identity) { pending ->
                val body = File(pending, "body")
                val cipher = bodyCipher.sealingCipher(identity)
                var size = 0L
                val digest = MessageDigest.getInstance("SHA-256")
                FileOutputStream(body).use { output ->
                    output.write(cipher.iv)
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        // Probe at most one byte beyond the accepted body, including streams
                        // with absent or dishonest size metadata. Never encrypt the excess.
                        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), LIBRARY_UPLOAD_MAX_BYTES - size + 1).toInt())
                        if (count < 0) break
                        if (count == 0) continue
                        if (count > LIBRARY_UPLOAD_MAX_BYTES - size) throw AttachmentTooLarge()
                        digest.update(buffer, 0, count)
                        cipher.update(buffer, 0, count)?.let(output::write)
                        size = Math.addExact(size, count.toLong())
                    }
                    output.write(cipher.doFinal())
                    output.fd.sync()
                }
                val attachment = ComposerAttachment.Local(id, name, mime, size, digest.digest().hex())
                val metadata = JSONObject().put("name", name).put("mime", mime).put("size", size).put("sha256", attachment.sha256)
                attachment to metadata
            }
        }

    suspend fun stageLibraryFile(address: ComposerAddress, file: ProviderLibraryFile): ComposerAttachment.Library = access(address) { directory ->
        val key = "library:${file.id.length}:${file.id}${file.fileId}"
        val id = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).hex()
        val existing = File(directory, id)
        if (existing.isDirectory) return@access readAttachment(address, existing) as ComposerAttachment.Library
        publishAttachment(directory, id, address.identity() + id) {
            val metadata = JSONObject().put("name", file.name).put("mime", file.mime)
                .put("libraryId", file.id).put("fileId", file.fileId)
            ComposerAttachment.Library(id, file) to metadata
        }
    }

    suspend fun uploadBody(address: ComposerAddress, file: ComposerAttachment.Local): ByteArray = access(address) { directory ->
        require(attachmentId.matches(file.id) && file.byteCount in 1..LIBRARY_UPLOAD_MAX_BYTES.toLong())
        val entry = File(directory, file.id)
        check(readAttachment(address, entry) == file)
        val body = bodyCipher.openBytes(File(entry, "body").readBytes(), address.identity() + file.id)
        if (body.size.toLong() != file.byteCount || MessageDigest.getInstance("SHA-256").digest(body).hex() != file.sha256) {
            body.fill(0)
            error("The staged attachment does not match its recorded content.")
        }
        body
    }

    suspend fun updateUpload(
        address: ComposerAddress, file: ComposerAttachment.Local, upload: AttachmentUpload,
    ): ComposerAttachment.Local = access(address) { directory ->
        require(attachmentId.matches(file.id))
        val entry = File(directory, file.id)
        check(readAttachment(address, entry) == file)
        val previous = file.upload
        check(previous?.fileId == null || previous.fileId == upload.fileId)
        check(previous?.libraryId == null || previous.libraryId == upload.libraryId)
        check(previous?.confirmed != true || upload.confirmed)
        check(previous?.state != AttachmentUploadState.REFUSED || upload.state in setOf(AttachmentUploadState.REFUSED, AttachmentUploadState.ALLOCATION_UNKNOWN))
        val checkpoint = AtomicFile(File(entry, "upload"))
        val value = JSONObject().put("fileId", upload.fileId).put("libraryId", upload.libraryId)
            .put("confirmed", upload.confirmed).put("state", upload.state.name)
        val bytes = metadataCipher.seal(value.toString(), address.identity() + file.id + "upload")
        val output = checkpoint.startWrite()
        try {
            output.write(bytes)
            checkpoint.finishWrite(output)
        } catch (failure: Exception) {
            checkpoint.failWrite(output)
            throw failure
        }
        file.copy(upload = upload)
    }

    private suspend fun <T : ComposerAttachment> publishAttachment(
        directory: File,
        id: String,
        identity: Array<String>,
        prepare: suspend (File) -> Pair<T, JSONObject>,
    ): T {
        val pending = File(directory, ".pending-$id")
        check(pending.mkdir())
        try {
            val (attachment, metadata) = prepare(pending)
            FileOutputStream(File(pending, "metadata")).use { output ->
                output.write(metadataCipher.seal(metadata.toString(), identity))
                output.fd.sync()
            }
            coroutineContext.ensureActive()
            Files.move(pending.toPath(), File(directory, id).toPath(), StandardCopyOption.ATOMIC_MOVE)
            return attachment
        } finally {
            if (pending.exists()) pending.deleteRecursively()
        }
    }

    suspend fun remove(address: ComposerAddress, id: String): Unit = access(address) { directory ->
        require(attachmentId.matches(id))
        val attached = File(directory, id)
        if (attached.exists()) {
            val removed = File(directory, ".removed-$id")
            Files.move(attached.toPath(), removed.toPath(), StandardCopyOption.ATOMIC_MOVE)
            removed.deleteRecursively()
        }
    }

    private fun readAttachment(address: ComposerAddress, directory: File): ComposerAttachment {
        val id = directory.name
        val value = decode(File(directory, "metadata").readBytes(), address.identity() + id)
        val name = value.getString("name")
        val mime = value.getString("mime")
        val libraryId = value.optional("libraryId")
        if (libraryId != null) return ComposerAttachment.Library(id, ProviderLibraryFile(libraryId, value.getString("fileId"), name, mime))
        val size = value.getLong("size")
        val body = File(directory, "body")
        check(size >= 0 && body.isFile && body.length() == Math.addExact(size, 28L))
        val checkpoint = try {
            decode(AtomicFile(File(directory, "upload")).readFully(), address.identity() + id + "upload")
        } catch (_: FileNotFoundException) {
            null
        }
        val upload = checkpoint?.let {
            val state = it.optional("state")?.let(AttachmentUploadState::valueOf)
                ?: if (it.getBoolean("confirmed")) AttachmentUploadState.CONFIRMED else AttachmentUploadState.ALLOCATED
            AttachmentUpload(it.optional("fileId"), it.optional("libraryId"), state)
        }
        return ComposerAttachment.Local(id, name, mime, size, value.getString("sha256"), upload)
    }

    private suspend fun <T> access(address: ComposerAddress, operation: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        storage.withLock {
            val directory = directory(address)
            check(directory.mkdirs() || directory.isDirectory)
            operation(directory)
        }
    }

    private fun directory(address: ComposerAddress): File {
        val identity = address.identity().joinToString("") { "${it.length}:$it" }
        return File(root, MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).hex())
    }

    private fun syncDirectory(directory: File) {
        check(directory.isDirectory)
        val descriptor = Os.open(directory.absolutePath, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
        try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
    }

    private fun decode(bytes: ByteArray, identity: Array<String>) = JSONObject(metadataCipher.open(bytes, identity))

    private fun JSONObject.optional(name: String): String? = optString(name).takeIf { !isNull(name) && it.isNotBlank() }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        val storage = Mutex()
        val attachmentId = Regex("(?:[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}|[0-9a-f]{64})")
        val metadataCipher = LocalTextCipher("app.chud.android.composer-metadata.v1")
        val bodyCipher = LocalTextCipher("app.chud.android.composer-attachment.v1")
    }
}
