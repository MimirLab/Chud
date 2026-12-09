package app.chud.android

import android.database.sqlite.SQLiteConstraintException
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import app.chud.core.ConversationPrivacy
import org.junit.Test

@OptIn(UnstableApi::class)
class ReadAloudQueueStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = "read-aloud-queue-test-${UUID.randomUUID()}.db"
    private val store = ReadAloudQueueStore(context, database)
    private val first = ReadAloudItem(ReadAloudTarget("fixture-workspace-a", "fixture-thread", "first"), "v1", "First", privacy = ConversationPrivacy.Ordinary)
    private val second = first.copy(target = first.target.copy(message = "second"), name = "Second")
    private val other = first.copy(target = first.target.copy(scope = "fixture-workspace-b"), name = "Other")
    private val scope = first.target.scope

    @After
    fun cleanUp() {
        context.deleteDatabase(database)
    }

    @Test
    fun queueReplacementIsAtomicAndWorkspaceSpecific() = runBlocking {
        store.update(scope) { listOf(first, second) }
        store.update(other.target.scope) { listOf(other) }
        store.saveSpeed(scope, 1.25f)
        val failure = runCatching { store.update(scope) { listOf(second, second) } }.exceptionOrNull()
        assertTrue(failure is SQLiteConstraintException)

        val reopened = ReadAloudQueueStore(context, database)
        assertEquals(listOf(first.copy(name = ""), second.copy(name = "")), reopened.load(scope).entries)
        assertEquals(1.25f, reopened.load(scope).speed)
        assertEquals(listOf(other.copy(name = "")), reopened.load(other.target.scope).entries)
        assertEquals(1f, reopened.load(other.target.scope).speed)
    }

    @Test
    fun restoredReferenceWaitsAndRejectsAVersionThatNoLongerMatches() = runBlocking {
        store.update(scope) { listOf(first, second) }
        withContext(Dispatchers.Main) {
            val verified = mutableListOf<ReadAloudItem>()
            var acquisitions = 0
            val audio = ReadAloudPlayback(context, store, verifyReply = {
                verified += it
                null
            }) { _, _ ->
                acquisitions++
                throw AssertionError("A changed reply must never acquire audio")
            }
            try {
                audio.restrictTo(scope)
                withTimeout(5_000) { while (audio.queue.size != 2) delay(20) }
                assertNull(audio.current)
                assertTrue(verified.isEmpty())
                assertEquals(0, acquisitions)
                audio.toggle()
                withTimeout(5_000) { while (audio.captureState != AudioCaptureState.FAILED) delay(20) }
                assertEquals(listOf(first.copy(name = "")), verified)
                assertEquals(0, acquisitions)

                audio.stop()
                assertEquals(listOf(first.copy(name = ""), second.copy(name = "")), audio.queue)
                audio.restrictTo(other.target.scope)
                assertTrue(audio.queue.isEmpty())
            } finally {
                audio.close()
            }
        }
    }
}
