package app.chud.android

import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import app.chud.core.ConversationPrivacy
import org.junit.Test

@OptIn(UnstableApi::class)
class ReadAloudRecoveryProbe {
    private val tag = "ChudQueueRecovery"
    private val first = ReadAloudItem(ReadAloudTarget("synthetic-recovery", "fixture-thread", "first"), "v1", "First", privacy = ConversationPrivacy.Ordinary)
    private val second = first.copy(target = first.target.copy(message = "second"), name = "Second")
    private val scope = first.target.scope

    @Test
    fun verifyRestart() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("recovery-phase")
        assumeNotNull(phase)
        val run = requireNotNull(args.getString("recovery-run")).also { require(it.matches(Regex("[a-z0-9]{6,32}"))) }
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.noBackupFilesDir, "audio-recovery-fixture-$run").apply { mkdirs() }
        val positionPreferences = "synthetic-read-aloud-position-$run"
        val database = "synthetic-read-aloud-$run.db"
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir(): File = root
            override fun getCacheDir(): File = root
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(positionPreferences, mode)
        }
        val store = ReadAloudQueueStore(base, database)
        val files = ReadAloudFiles(context)
        try {
            when (phase) {
                "seed" -> seed(context, store, files, run)
                "restore" -> restore(context, store, run)
                else -> error("Unknown fixture phase.")
            }
        } finally {
            if (phase == "restore") {
                base.deleteDatabase(database)
                base.deleteSharedPreferences(positionPreferences)
                root.deleteRecursively()
            }
        }
    }

    private suspend fun seed(context: Context, store: ReadAloudQueueStore, files: ReadAloudFiles, run: String) {
        val wave = silentWav(seconds = 12)
        withContext(Dispatchers.Main) {
            val audio = ReadAloudPlayback(context, store, verifyReply = { ConversationPrivacy.Ordinary }) { _, write ->
                write(wave)
                wave.size.toLong()
            }
            try {
                audio.restrictTo(scope)
                audio.enqueue(first)
                audio.enqueue(second)
                awaitCondition { audio.queue.size == 2 }
                audio.changeSpeed(1.25f)
                audio.toggle()
                awaitCondition { audio.current?.sameReply(first) == true && audio.seekable }
                if (audio.playRequested) audio.toggle()
                audio.seek(5_200)
                awaitCondition { audio.positionMs in 5_150L..5_250L }
                withTimeout(8_000) {
                    while (files.position(first) !in 5_150L..5_250L) delay(30)
                }
                assertEquals(2, store.load(scope).entries.size)
                Log.i(tag, "seed_ready run=$run pid=${Process.myPid()}")
                delay(55_000)
                error("The host must force-stop the synthetic fixture after the checkpoint.")
            } finally {
                audio.close()
            }
        }
    }

    private suspend fun restore(context: Context, store: ReadAloudQueueStore, run: String) {
        val wave = silentWav(seconds = 12)
        withContext(Dispatchers.Main) {
            var acquisitions = 0
            var validations = 0
            val audio = ReadAloudPlayback(context, store, verifyReply = {
                validations++
                ConversationPrivacy.Ordinary
            }) { _, write ->
                acquisitions++
                write(wave)
                wave.size.toLong()
            }
            try {
                audio.restrictTo(scope)
                awaitCondition { audio.queue.size == 2 && audio.speed == 1.25f }
                assertTrue(audio.queue[0].sameReply(first))
                assertTrue(audio.queue[1].sameReply(second))
                assertNull(audio.current)
                assertEquals(0, acquisitions)
                assertEquals(0, validations)
                audio.toggle()
                awaitCondition {
                    audio.current?.sameReply(first) == true && audio.captureState == AudioCaptureState.COMPLETE &&
                        audio.seekable && audio.positionMs >= 5_150
                }
                assertTrue(audio.positionMs < 7_000)
                assertEquals(1, acquisitions)
                assertEquals(1, validations)
                assertEquals(1, audio.queue.size)
                assertTrue(audio.queue.single().sameReply(second))
                Log.i(tag, "recovery_passed run=$run pid=${Process.myPid()}")
            } finally {
                audio.close()
            }
        }
    }

    private suspend fun awaitCondition(ready: () -> Boolean) = withTimeout(10_000) {
        while (!ready()) delay(40)
    }
}
