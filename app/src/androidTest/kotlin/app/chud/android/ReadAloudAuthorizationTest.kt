package app.chud.android

import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import app.chud.core.ConversationPrivacy
import org.junit.Test

@OptIn(UnstableApi::class)
class ReadAloudAuthorizationTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val identity = "audio-authorization-${UUID.randomUUID()}"
    private val root = File(base.cacheDir, identity).apply { mkdirs() }
    private val context = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = root
        override fun getNoBackupFilesDir() = root
        override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(identity, mode)
    }
    private val database = "$identity.db"
    private val store = ReadAloudQueueStore(context, database)
    private val files = ReadAloudFiles(context)
    private val item = ReadAloudItem(ReadAloudTarget(identity, "fixture-thread", "fixture-reply"), "v1", "Fixture", privacy = ConversationPrivacy.Ordinary)

    @After fun cleanUp() {
        base.deleteDatabase(database)
        base.deleteSharedPreferences(identity)
        root.deleteRecursively()
    }

    @Test fun directAndRestoredQueuedRetainedClipsWaitForVerification() = runBlocking<Unit> {
        retain()
        for (queued in listOf(false, true)) withContext(Dispatchers.Main) {
            val entered = CompletableDeferred<Unit>()
            val allowed = CompletableDeferred<Boolean>()
            var acquisitions = 0
            val audio = ReadAloudPlayback(context, store, verifyReply = {
                assertTrue(it.sameReply(item))
                entered.complete(Unit)
                ConversationPrivacy.Ordinary.takeIf { allowed.await() }
            }) { _, _ -> acquisitions++; error("Retained fixture must not synthesize") }
            try {
                if (queued) store.update(identity) { listOf(item) }
                audio.restrictTo(identity)
                if (queued) { await { audio.queue.size == 1 }; audio.toggle() } else audio.play(item)
                withTimeout(5_000) { entered.await() }
                assertNull(audio.sessionPlayer().currentMediaItem)
                assertEquals(0L, audio.positionMs)
                assertEquals(0, acquisitions)
                allowed.complete(true)
                await { audio.captureState == AudioCaptureState.COMPLETE && audio.positionMs > 100 }
                assertNotNull(audio.sessionPlayer().currentMediaItem)
                assertEquals(0, acquisitions)
            } finally { audio.close() }
        }
    }

    @Test fun revokedRetainedReplyNeverReachesThePlayerOrSynthesis() = runBlocking<Unit> {
        retain()
        withContext(Dispatchers.Main) {
            var checks = 0
            val audio = ReadAloudPlayback(context, store, verifyReply = { checks++; null }) { _, _ ->
                error("Denied audio must not synthesize")
            }
            try {
                audio.restrictTo(identity)
                audio.play(item)
                await { audio.captureState == AudioCaptureState.FAILED }
                assertEquals(1, checks)
                assertNull(audio.sessionPlayer().currentMediaItem)
                assertFalse(audio.playRequested)
                assertEquals(0L, files.position(item))
                files.prepare(item).use { assertTrue(it.retained) } // No silent deletion of an explicit old save.
            } finally { audio.close() }
        }
    }

    @Test fun newCaptureIsNotCreatedBeforeTheExactReplyIsVerified() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val audio = ReadAloudPlayback(context, store, verifyReply = { null }) { _, _ ->
                error("Denied reply must not request synthesis")
            }
            try {
                audio.restrictTo(identity)
                audio.play(item)
                await { audio.captureState == AudioCaptureState.FAILED }
                assertFalse(File(root, "read-aloud").exists())
                assertNull(audio.sessionPlayer().currentMediaItem)
            } finally { audio.close() }
        }
    }

    @Test fun lateVerificationCannotAttachAfterWorkspaceDeparture() = runBlocking<Unit> {
        retain()
        withContext(Dispatchers.Main) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val settled = CompletableDeferred<Unit>()
            val audio = ReadAloudPlayback(context, store, verifyReply = {
                withContext(NonCancellable) {
                    entered.complete(Unit)
                    release.await()
                    settled.complete(Unit)
                    ConversationPrivacy.Ordinary
                }
            }) { _, _ -> error("Departed workspace must not acquire") }
            try {
                audio.restrictTo(identity)
                audio.play(item)
                withTimeout(5_000) { entered.await() }
                audio.restrictTo("other-$identity")
                release.complete(Unit)
                withTimeout(5_000) { settled.await() }
                delay(80)
                assertNull(audio.current)
                assertNull(audio.sessionPlayer().currentMediaItem)
                assertFalse(audio.playRequested)
            } finally { release.complete(Unit); audio.close() }
        }
    }

    @Test fun aFailedCheckCanRetryWithANewCheckAndReuseTheOriginalClip() = runBlocking<Unit> {
        retain()
        withContext(Dispatchers.Main) {
            var checks = 0
            val audio = ReadAloudPlayback(context, store, verifyReply = { ConversationPrivacy.Ordinary.takeIf { ++checks > 1 } }) { _, _ ->
                error("Verified retained fixture must not synthesize")
            }
            try {
                audio.restrictTo(identity)
                audio.play(item)
                await { audio.captureState == AudioCaptureState.FAILED }
                audio.toggle()
                await { audio.captureState == AudioCaptureState.COMPLETE && audio.positionMs > 100 }
                assertEquals(2, checks)
            } finally { audio.close() }
        }
    }

    @Test fun lockedOrUnavailableVerificationCannotFallBackToRetainedBytes() = runBlocking<Unit> {
        retain()
        for (code in listOf(401, 403, 404, 409, 423, 503)) withContext(Dispatchers.Main) {
            val audio = ReadAloudPlayback(context, store, verifyReply = { throw ProviderReadFailure(code) }) { _, _ ->
                error("Verification failure cannot acquire audio")
            }
            try {
                audio.restrictTo(identity)
                audio.play(item)
                await { audio.captureState == AudioCaptureState.FAILED }
                assertNull(audio.sessionPlayer().currentMediaItem)
                assertEquals(Player.STATE_IDLE, audio.sessionPlayer().playbackState)
                assertFalse(audio.playRequested)
            } finally { audio.close() }
        }
    }

    @Test fun nativeReplayAfterCompletionChecksAccessAgain() = runBlocking<Unit> {
        retain(seconds = 1)
        withContext(Dispatchers.Main) {
            var checks = 0
            val audio = ReadAloudPlayback(context, store, verifyReply = { ConversationPrivacy.Ordinary.takeIf { ++checks == 1 } }) { _, _ ->
                error("Retained fixture must not synthesize")
            }
            try {
                audio.restrictTo(identity)
                audio.play(item)
                await { audio.sessionPlayer().playbackState == Player.STATE_ENDED }
                assertEquals(1, checks)
                audio.toggle()
                await { audio.captureState == AudioCaptureState.FAILED }
                assertEquals(2, checks)
                assertNull(audio.sessionPlayer().currentMediaItem)
                assertFalse(audio.playRequested)
            } finally { audio.close() }
        }
    }

    private suspend fun retain(seconds: Int = 8) = withContext(Dispatchers.IO) {
        val capture = files.prepare(item)
        val bytes = silentWav(seconds)
        try {
            capture.write(bytes)
            capture.finish()
            files.save(item, capture)
        } finally { capture.close() }
    }

    @Test fun deletingAQueuedChatKeepsUnrelatedPlaybackAndRejectsLaterPlay() = runBlocking<Unit> {
        retain()
        val removed = item.copy(target = item.target.copy(conversation = "synthetic-deleted-thread"))
        withContext(Dispatchers.Main) {
            store.update(identity) { listOf(item, removed) }
            val audio = ReadAloudPlayback(context, store, verifyReply = { ConversationPrivacy.Ordinary }) { _, _ -> error("Retained fixture must not synthesize") }
            try {
                audio.restrictTo(identity); await { audio.queue.size == 2 }; audio.play(item)
                await { audio.captureState == AudioCaptureState.COMPLETE }
                audio.conversationDeleted(identity, removed.target.conversation)
                assertTrue(audio.current?.sameReply(item) == true)
                assertEquals(listOf(item.target.conversation), store.load(identity).entries.map { it.target.conversation })
                audio.play(removed); audio.enqueue(removed); delay(50)
                assertTrue(audio.current?.sameReply(item) == true); assertTrue(audio.queue.none { it.target.conversation == removed.target.conversation })
                audio.conversationDeleted(identity, item.target.conversation)
                assertNull(audio.current); assertNull(audio.sessionPlayer().currentMediaItem); assertTrue(audio.queue.isEmpty())
                audio.play(item); delay(50); assertNull(audio.current)
            } finally { audio.close() }
        }
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(8_000) { while (!condition()) delay(20) }
}
