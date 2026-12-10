package app.chud.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import app.chud.core.ConversationPrivacy
import org.junit.Test

@OptIn(UnstableApi::class)
class ReadAloudMediaServiceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun playsScreenOffAfterActivityClosesAndHandlesMediaKeys() = runBlocking<Unit> {
        val scope = "synthetic-media-${UUID.randomUUID()}"
        val item = ReadAloudItem(ReadAloudTarget(scope, "fixture", "audio"), "retained-v1", "Private fixture caption", privacy = ConversationPrivacy.Ordinary, threadTitle = "Synthetic workshop")
        val nextItem = item.copy(target = item.target.copy(message = "next-audio"))
        val files = ReadAloudFiles(context)
        val data = silentWav(seconds = 22)
        val retained = withContext(Dispatchers.IO) {
            listOf(item, nextItem).map { fixture ->
                val capture = files.prepare(fixture)
                try {
                    capture.write(data)
                    capture.finish()
                    files.save(fixture, capture)
                    files.prepare(fixture).use { checkNotNull(it.retainedFile) }
                } finally {
                    capture.close()
                }
            }
        }
        val power = context.getSystemService(PowerManager::class.java)
        val wasInteractive = power.isInteractive
        val activity = ActivityScenario.launch(ComponentActivity::class.java)
        val connection = CompletableDeferred<ReadAloudPlayback>()
        val listener = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                connection.complete((service as ReadAloudService.LocalBinder).playback)
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        var localBound = false
        var playback: ReadAloudPlayback? = null
        var originalVerifier: Any? = null
        var controller: MediaController? = null
        try {
            activity.onActivity {
                localBound = it.bindService(ReadAloudService.bindIntent(it), listener, Context.BIND_AUTO_CREATE)
            }
            assertTrue(localBound)
            val current = withTimeout(8_000) { connection.await() }
            playback = current
            // Instrumentation-only substitution on this service instance. The production
            // APK has no switch or mutable verifier; real service checks use the provider.
            // This test qualifies OS/media behavior using only these two synthetic replies.
            val verifierField = ReadAloudPlayback::class.java.getDeclaredField("verifyReply").apply { isAccessible = true }
            withContext(Dispatchers.Main) {
                originalVerifier = verifierField.get(current)
                val syntheticVerifier: suspend (ReadAloudItem) -> ConversationPrivacy? = { candidate ->
                    ConversationPrivacy.Ordinary.takeIf { listOf(item, nextItem).any(candidate::sameReply) }
                }
                verifierField.set(current, syntheticVerifier)
            }
            assertFalse(shell("dumpsys activity services app.chud.android/.ReadAloudService").contains("isForeground=true"))
            withContext(Dispatchers.Main) {
                current.restrictTo(scope)
                current.enqueue(nextItem)
                current.play(item)
                withTimeout(10_000) { while (current.positionMs < 250 || current.captureState != AudioCaptureState.COMPLETE) delay(50) }
            }
            activity.onActivity {
                it.unbindService(listener)
                localBound = false
            }
            activity.close()

            shell("input keyevent KEYCODE_SLEEP")
            assertTrue("The emulator display did not sleep.", withTimeoutOrNull(6_000) {
                while (power.isInteractive) delay(50)
                true
            } == true)
            val foreground = shell("dumpsys activity services app.chud.android/.ReadAloudService")
            assertTrue(foreground.contains("isForeground=true"))
            withContext(Dispatchers.Main) {
                val offPosition = current.positionMs
                withTimeout(8_000) { while (current.positionMs < offPosition + 500) delay(50) }
            }
            assertFalse(power.isInteractive)

            val connect = withContext(Dispatchers.Main) {
                val token = SessionToken(context, ComponentName(context, ReadAloudService::class.java))
                MediaController.Builder(context, token).buildAsync()
            }
            val connected = withContext(Dispatchers.IO) { connect.get(8, TimeUnit.SECONDS) }
            controller = connected
            withContext(Dispatchers.Main) {
                assertEquals("Chud", connected.mediaMetadata.title?.toString())
                assertEquals("Synthetic workshop", connected.mediaMetadata.artist?.toString())
                assertFalse(connected.availableCommands.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS))
                assertFalse(connected.availableCommands.contains(Player.COMMAND_SET_MEDIA_ITEM))
            }

            shell("cmd media_session dispatch pause")
            val pausedAt = withContext(Dispatchers.Main) {
                assertTrue("Android did not deliver the pause command to Read Aloud.", withTimeoutOrNull(6_000) {
                    while (current.playRequested) delay(50)
                    true
                } == true)
                current.positionMs
            }
            delay(400)
            withContext(Dispatchers.Main) { assertTrue(current.positionMs <= pausedAt + 350) }
            shell("cmd media_session dispatch play")
            withContext(Dispatchers.Main) {
                withTimeout(8_000) { while (current.positionMs < pausedAt + 450) delay(50) }
                assertTrue(current.current?.sameReply(item) == true)
                assertEquals(AudioCaptureState.COMPLETE, current.captureState)
                connected.seekTo(21_300)
                withTimeout(8_000) {
                    while (current.current?.sameReply(nextItem) != true || current.positionMs < 250 ||
                        current.captureState != AudioCaptureState.COMPLETE) delay(50)
                }
            }
            assertFalse(power.isInteractive)
            assertTrue(shell("dumpsys activity services app.chud.android/.ReadAloudService").contains("isForeground=true"))
            Log.i("ChudMediaBackground", "screen_off=true foreground_service=true pause_resume=true same_retained_clip=true queue_handoff=true")
        } finally {
            if (localBound) activity.onActivity { it.unbindService(listener) }
            activity.close()
            withContext(Dispatchers.Main) {
                controller?.release()
                playback?.restrictTo(null)
                originalVerifier?.let { verifier ->
                    ReadAloudPlayback::class.java.getDeclaredField("verifyReply").apply { isAccessible = true }.set(playback, verifier)
                }
                context.stopService(Intent(context, ReadAloudService::class.java))
            }
            if (wasInteractive) shell("input keyevent KEYCODE_WAKEUP")
            withContext(Dispatchers.IO) { retained.forEach { it.delete() } }
        }
    }

    private suspend fun shell(command: String): String = withContext(Dispatchers.IO) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
    }
}
