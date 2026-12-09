package app.chud.android

import android.content.ContextWrapper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import app.chud.core.ConversationPrivacy
import org.junit.Test

@OptIn(UnstableApi::class)
class ReadAloudCaptureTest {
    private val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test
    fun readerWaitsForPublishedBytesAndFinishesAtVerifiedEnd() = runBlocking<Unit> {
        val file = File.createTempFile("audio-test-", ".partial", cache)
        val capture = ReadAloudCapture(file)
        val input = capture.sourceFactory().createDataSource()
        assertEquals(C.LENGTH_UNSET.toLong(), input.open(DataSpec(android.net.Uri.fromFile(file))))
        try {
            val received = ByteArray(3)
            val pending = async(Dispatchers.IO) { input.read(received, 0, received.size) }
            delay(60)
            assertFalse(pending.isCompleted)
            assertFalse("Fresh audio must have no named path", file.exists())
            capture.write(byteArrayOf(1, 2, 3))
            assertEquals(received.size, withTimeout(2_000) { pending.await() })
            assertArrayEquals(byteArrayOf(1, 2, 3), received)
            capture.finish()
            assertEquals(C.RESULT_END_OF_INPUT, input.read(received, 0, received.size))
        } finally {
            capture.close()
            input.close()
        }
    }

    @Test
    fun interruptionWakesReaderAndIsNotSuccessfulEndOfFile() = runBlocking<Unit> {
        val file = File.createTempFile("audio-test-", ".partial", cache)
        val capture = ReadAloudCapture(file)
        val input = capture.sourceFactory().createDataSource()
        input.open(DataSpec(android.net.Uri.fromFile(file)))
        try {
            val pending = async(Dispatchers.IO) {
                try {
                    input.read(ByteArray(1), 0, 1)
                    false
                } catch (_: IOException) {
                    true
                }
            }
            capture.interrupt()
            assertEquals(true, withTimeout(2_000) { pending.await() })
        } finally {
            input.close()
            capture.close()
        }
    }

    @Test
    fun keepingAudioPreservesOriginalBytesAndVersionScope() {
        val root = kotlin.io.path.createTempDirectory(cache.toPath(), "audio-fixture-").toFile()
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getNoBackupFilesDir() = root
            override fun getCacheDir() = root
        }
        val item = ReadAloudItem(ReadAloudTarget("fixture-workspace", "fixture-thread", "fixture-reply"), "v1", "Fixture", privacy = ConversationPrivacy.Ordinary)
        val bytes = byteArrayOf(7, 11, 13, 17, 19)
        try {
            val files = ReadAloudFiles(context)
            files.prepare(item).use { capture ->
                capture.write(bytes)
                capture.finish()
                files.save(item, capture)
            }
            ReadAloudFiles(context).prepare(item).use { retained ->
                assertTrue(retained.retained)
                assertArrayEquals(bytes, retained.inputStream().use { it.readBytes() })
            }
            files.prepare(item.copy(revision = "v2")).use { assertFalse(it.retained) }
            files.prepare(item.copy(target = item.target.copy(scope = "another-fixture"))).use { assertFalse(it.retained) }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun unlinkedCaptureSupportsIndependentReadersWhileMoreDataArrives() = runBlocking<Unit> {
        val path = File.createTempFile("unlinked-audio-", ".partial", cache)
        ReadAloudCapture(path).use { capture ->
            assertFalse(path.exists())
            assertNull(capture.retainedFile)
            val bytes = ByteArray(64 * 1024) { (it % 251).toByte() }
            suspend fun readFrom(start: Int): ByteArray = withContext(Dispatchers.IO) {
                val source = capture.sourceFactory().createDataSource()
                try {
                    source.open(DataSpec.Builder().setUri(capture.uri).setPosition(start.toLong()).build())
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(397)
                    while (true) {
                        val count = source.read(buffer, 0, buffer.size)
                        if (count == C.RESULT_END_OF_INPUT) break
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                } finally { source.close() }
            }
            val first = async { readFrom(0) }
            val second = async { readFrom(2_048) }
            val producing = async(Dispatchers.IO) {
                for (start in bytes.indices step 1_024) { capture.write(bytes.copyOfRange(start, start + 1_024)); delay(1) }
                capture.finish()
            }
            withTimeout(8_000) {
                producing.await()
                assertArrayEquals(bytes, first.await())
                assertArrayEquals(bytes.copyOfRange(2_048, bytes.size), second.await())
            }
            assertFalse(path.exists())
        }
    }

    @Test
    fun closingUnlinkedCaptureWakesWaitingReadersAndCannotAcceptMoreBytes() = runBlocking<Unit> {
        val path = File.createTempFile("unlinked-audio-", ".partial", cache)
        val capture = ReadAloudCapture(path)
        val reading = async(Dispatchers.IO) { runCatching { capture.waitForBytes(0) }.exceptionOrNull() }
        capture.close()
        assertTrue(withTimeout(2_000) { reading.await() } is IOException)
        assertTrue(runCatching { capture.write(byteArrayOf(1)) }.exceptionOrNull() is IllegalStateException)
        assertFalse(path.exists())
    }

    @Test
    fun queuesReferencesAndAcquiresNextReplyAfterPlayback() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "read-aloud-test-${UUID.randomUUID()}.db"
        val store = ReadAloudQueueStore(context, name)
        val data = silentWav(seconds = 1)
        val first = ReadAloudItem(ReadAloudTarget("fixture-workspace", "fixture-chat", "first"), "queue-v1", "First", privacy = ConversationPrivacy.Ordinary)
        val second = first.copy(target = first.target.copy(message = "second"), name = "Second")
        val requested = mutableListOf<ReadAloudTarget>()
        withContext(Dispatchers.Main) {
            val audio = ReadAloudPlayback(context, store, verifyReply = { ConversationPrivacy.Ordinary }) { target, write ->
                requested += target
                write(data)
                data.size.toLong()
            }
            try {
                audio.restrictTo(first.target.scope)
                audio.enqueue(first)
                audio.enqueue(second)
                audio.enqueue(second)
                withTimeout(5_000) {
                    while (audio.queue.size < 2) delay(20)
                }
                assertEquals(emptyList<ReadAloudTarget>(), requested)
                assertEquals(listOf(first, second), audio.queue)
                audio.changeSpeed(2f)
                audio.toggle()
                withTimeout(10_000) {
                    while (requested.size < 2 || audio.current != second || audio.positionMs < 100) delay(80)
                }
                assertEquals(listOf(first.target, second.target), requested)
                assertEquals(2f, audio.speed)
            } finally {
                audio.close()
                context.deleteDatabase(name)
            }
        }
    }

}

internal fun silentWav(seconds: Int): ByteArray {
    val sampleRate = 16_000
    val dataLength = sampleRate * seconds * 2
    return ByteBuffer.allocate(44 + dataLength).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray())
        putInt(dataLength + 36)
        put("WAVEfmt ".toByteArray())
        putInt(16)
        putShort(1)
        putShort(1)
        putInt(sampleRate)
        putInt(sampleRate * 2)
        putShort(2)
        putShort(16)
        put("data".toByteArray())
        putInt(dataLength)
    }.array()
}
