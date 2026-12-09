package app.chud.android

import android.content.Context
import android.media.MediaRecorder
import android.os.SystemClock
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

internal data class DictationRecording(val id: String, val audio: ByteArray, val durationMillis: Long)

internal const val DICTATION_LIMIT_MILLIS = 240_000L
internal const val DICTATION_MAX_BYTES = 2_000_000

internal interface DictationInput {
    fun start(interrupted: () -> Unit)
    fun finish(): DictationRecording
    fun cancel()
}

internal class DictationCapture(context: Context) : DictationInput {
    private val context = context.applicationContext
    private data class Active(
        val id: String, val recorder: MediaRecorder, val storage: RandomAccessFile, val startedAt: Long,
    )
    private var active: Active? = null

    override fun start(interrupted: () -> Unit) {
        check(active == null)
        val path = File.createTempFile("dictation-", ".m4a", context.cacheDir)
        val storage = try {
            RandomAccessFile(path, "rw")
        } finally {
            path.delete()
        }
        var recorder: MediaRecorder? = null
        try {
            check(!path.exists())
            recorder = MediaRecorder(context)
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(16_000)
            recorder.setAudioEncodingBitRate(48_000)
            recorder.setOutputFile(storage.fd)
            recorder.setMaxDuration((DICTATION_LIMIT_MILLIS + 10_000).toInt())
            recorder.setMaxFileSize(DICTATION_MAX_BYTES.toLong())
            recorder.setOnErrorListener { _, _, _ -> interrupted() }
            recorder.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                ) interrupted()
            }
            recorder.prepare()
            recorder.start()
            active = Active(UUID.randomUUID().toString(), recorder, storage, SystemClock.elapsedRealtime())
        } catch (failure: Exception) {
            recorder?.release()
            storage.close()
            throw failure
        }
    }

    override fun finish(): DictationRecording {
        val clip = checkNotNull(active)
        active = null
        val duration = (SystemClock.elapsedRealtime() - clip.startedAt).coerceAtMost(300_000L)
        return clip.storage.use { storage ->
            try {
                clip.recorder.stop()
            } finally {
                clip.recorder.release()
            }
            val size = storage.length()
            require(size in 1..DICTATION_MAX_BYTES.toLong() && duration >= 250L)
            storage.seek(0)
            val audio = ByteArray(size.toInt()).also { storage.readFully(it) }
            DictationRecording(clip.id, audio, duration)
        }
    }

    override fun cancel() {
        val clip = active ?: return
        active = null
        clip.storage.use { clip.recorder.release() }
    }
}
