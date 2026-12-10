package app.chud.android

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.chud.core.audio.AdtsTimeline
import app.chud.core.ConversationMessage
import app.chud.core.ConversationPrivacy
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.io.InputStream
import java.util.UUID
import java.util.WeakHashMap
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A growing descriptor; fresh captures have no filename after construction. */
@UnstableApi
internal class ReadAloudCapture(file: File, val retained: Boolean = false) : AutoCloseable {
    val uri: Uri = Uri.parse("chud-audio:" + UUID.randomUUID())
    val retainedFile: File? = file.takeIf { retained }
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val storage = RandomAccessFile(file, if (retained) "r" else "rw").also { opened ->
        if (!retained && !file.delete()) { opened.close(); error("Could not unlink audio capture") }
    }
    private var written = if (retained) storage.length() else 0L
    private var complete = retained
    private var interrupted = false
    private var closed = false

    @Volatile
    var adtsTimeline: AdtsTimeline? = null
        private set

    val length: Long get() = lock.withLock { if (complete) written else C.LENGTH_UNSET.toLong() }

    fun write(bytes: ByteArray) = lock.withLock {
        check(!retained && !complete && !interrupted && !closed)
        storage.seek(written)
        storage.write(bytes)
        written = Math.addExact(written, bytes.size.toLong())
        changed.signalAll()
    }

    fun finish() = lock.withLock {
        check(!interrupted && !closed && written > 0L)
        if (!retained) storage.fd.sync()
        complete = true
        changed.signalAll()
    }

    fun interrupt() = lock.withLock {
        interrupted = true
        changed.signalAll()
    }

    override fun close() = lock.withLock {
        if (!closed) {
            closed = true
            interrupted = true
            changed.signalAll()
            storage.close()
        }
    }

    fun indexAdts() {
        adtsTimeline = try { inputStream().use(AdtsTimeline::read) } catch (_: IOException) { null }
    }

    fun inputStream(): InputStream {
        val limit = lock.withLock { written }
        return object : InputStream() {
            private var position = 0L
            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 255
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (position == limit) return -1
                val count = readAt(position, buffer, offset, minOf(length.toLong(), limit - position).toInt())
                if (count <= 0) throw EOFException("Captured audio is incomplete")
                position += count
                return count
            }
        }
    }

    fun waitForBytes(position: Long): Long = lock.withLock {
        try {
            while (position >= written && !complete && !interrupted) changed.await()
        } catch (cause: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Read Aloud playback interrupted").apply { initCause(cause) }
        }
        if (interrupted || closed) throw IOException("Read Aloud capture interrupted")
        if (position > written) throw EOFException("Position exceeds the completed audio file")
        written - position
    }

    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = lock.withLock {
        if (interrupted || closed) throw IOException("Read Aloud capture interrupted")
        storage.seek(position)
        storage.read(buffer, offset, length)
    }

    fun sourceFactory(): DataSource.Factory = DataSource.Factory { ReadAloudDataSource(this) }
}

@UnstableApi
private class ReadAloudDataSource(private val capture: ReadAloudCapture) : BaseDataSource(false) {
    private var opened = false
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        position = dataSpec.position
        val total = capture.length
        if (total != C.LENGTH_UNSET.toLong() && position > total) throw EOFException("Cannot seek beyond Read Aloud")
        remaining = when {
            total == C.LENGTH_UNSET.toLong() -> dataSpec.length
            dataSpec.length == C.LENGTH_UNSET.toLong() -> total - position
            else -> minOf(dataSpec.length, total - position)
        }
        opened = true
        uri = dataSpec.uri
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        check(opened)
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val available = capture.waitForBytes(position)
        if (available == 0L) return C.RESULT_END_OF_INPUT
        val limit = if (remaining == C.LENGTH_UNSET.toLong()) length.toLong() else minOf(remaining, length.toLong())
        val count = capture.readAt(position, buffer, offset, minOf(limit, available).toInt())
        if (count <= 0) throw EOFException("Published Read Aloud bytes are absent")
        position += count
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        if (opened) { opened = false; transferEnded() }
    }
}

internal data class ReadAloudItem(
    val target: ReadAloudTarget,
    val revision: String,
    val name: String,
    val node: String = target.message,
    val privacy: ConversationPrivacy = ConversationPrivacy.Unknown,
    val threadTitle: String? = null,
) {
    fun sameReply(other: ReadAloudItem): Boolean = target == other.target && revision == other.revision
}

internal fun ConversationMessage.readAloudRevision(): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (block in blocks) {
        hash.update(block.originalPayload.toByteArray())
        hash.update(0)
        // Message text can remain unchanged while its saved document is edited.
        if (block.documents.isNotEmpty()) {
            hash.update(block.sourceDigest.orEmpty().toByteArray())
            hash.update(0)
        }
    }
    return hash.digest().toHexString()
}

@UnstableApi
internal class ReadAloudFiles(context: Context) {
    private val cache = File(context.cacheDir, "read-aloud")
    private val retained = File(context.noBackupFilesDir, "read-aloud")
    private val positions = context.getSharedPreferences("read-aloud-positions", Context.MODE_PRIVATE)
    private val decisions = synchronized(decisionsByStore) { decisionsByStore.getOrPut(positions) { ConcurrentHashMap() } }

    fun prepare(item: ReadAloudItem): ReadAloudCapture {
        val existing = file(item)
        if (item.privacy.permitsAutomaticPersistence && decisions[key(item)]?.permitsAutomaticPersistence != false &&
            existing.isFile && existing.length() > 0L) return ReadAloudCapture(existing, retained = true).also {
            it.indexAdts()
        }
        check(cache.isDirectory || cache.mkdirs())
        return ReadAloudCapture(File.createTempFile("clip-", ".partial", cache))
    }

    fun save(item: ReadAloudItem, capture: ReadAloudCapture) {
        require(item.privacy.permitsAutomaticPersistence)
        require(capture.length > 0L)
        check(retained.isDirectory || retained.mkdirs())
        val stage = File.createTempFile("audio-", ".partial", retained)
        try {
            capture.inputStream().use { original ->
                FileOutputStream(stage).use { copy ->
                    check(original.copyTo(copy) == capture.length)
                    copy.fd.sync()
                }
            }
            Files.move(stage.toPath(), file(item).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            stage.delete()
        }
    }

    suspend fun position(item: ReadAloudItem): Long {
        val key = key(item)
        decisions[key] = item.privacy
        return withContext(positionDispatcher) {
            if (decisions[key]?.permitsAutomaticPersistence == true) positions.getLong(key, 0)
            else { if (positions.contains(key)) positions.edit().remove(key).commit(); 0L }
        }
    }

    fun savePosition(item: ReadAloudItem, positionMs: Long, failed: () -> Unit): Job {
        val key = key(item)
        return positionWrites.launch {
            if (item.privacy.permitsAutomaticPersistence && decisions[key]?.permitsAutomaticPersistence == true) {
                if (!positions.edit().putLong(key, positionMs).commit()) failed()
            } else if (positions.contains(key) && !positions.edit().remove(key).commit()) failed()
        }
    }

    private fun file(item: ReadAloudItem) = File(retained, key(item) + ".audio")

    private fun key(item: ReadAloudItem): String {
        val target = item.target
        val identity = listOf(target.scope, target.conversation, target.message, item.revision)
            .joinToString(separator = "") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).toHexString()
    }

    private companion object {
        val decisionsByStore = WeakHashMap<SharedPreferences, ConcurrentHashMap<String, ConversationPrivacy>>()
        val positionDispatcher = Dispatchers.IO.limitedParallelism(1)
        val positionWrites = CoroutineScope(SupervisorJob() + positionDispatcher)
    }
}
