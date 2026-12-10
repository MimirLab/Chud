package app.chud.android

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.AdtsExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class AudioCaptureState { CONNECTING, RECEIVING, COMPLETE, FAILED }

@UnstableApi
internal class ReadAloudPlayback(
    context: Context,
    private val queueStore: ReadAloudQueueStore = ReadAloudQueueStore(context),
    private val verifyReply: suspend (ReadAloudItem) -> app.chud.core.ConversationPrivacy?,
    private val requestForeground: () -> Boolean = { true },
    private val onPreparing: () -> Unit = {},
    private val onIdle: () -> Unit = {},
    private val acquire: suspend (ReadAloudTarget, suspend (ByteArray) -> Unit) -> Long,
) {
    private val context = context.applicationContext
    private val files = ReadAloudFiles(context)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queueCommands = Mutex()
    private var audioJob: Job? = null
    private var capture: ReadAloudCapture? = null
    private var player: ExoPlayer? = null
    private val deletedConversations = mutableSetOf<Pair<String, String>>()
    private var workspace by mutableStateOf<String?>(null)
    private var workspaceGeneration = 0L
    private var reader: String? = null
    private var readerGeneration = 0L
    private var operation = 0L
    private var entries = emptyList<ReadAloudItem>()
    private var queuedCurrent: ReadAloudItem? = null
    private var finishedOperation: Long? = null
    private var lastCheckpointMs = 0L
    private var lastSavedPosition: Long? = null

    var current by mutableStateOf<ReadAloudItem?>(null)
        private set
    var controlsHidden by mutableStateOf(false)
        private set
    var controlsExpanded by mutableStateOf(false)

    fun hideControls() { controlsHidden = true; controlsExpanded = false }
    fun showControls() { controlsHidden = false }
    var queue by mutableStateOf<List<ReadAloudItem>>(emptyList())
        private set
    var captureState by mutableStateOf(AudioCaptureState.CONNECTING)
        private set
    var playRequested by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var bufferedPositionMs by mutableLongStateOf(0L)
        private set
    var seekable by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var queueError by mutableStateOf<String?>(null)
        private set

    fun belongsTo(scope: String?): Boolean = scope != null && workspace == scope

    fun enterConversation(scope: String, conversation: String) {
        if (workspace != scope || reader == conversation) return
        reader = conversation
        readerGeneration++
        workspaceCommand { activeScope, generation ->
            val saved = queueStore.load(activeScope)
            if (generation == workspaceGeneration) showEntries(saved.entries)
        }
    }

    fun leaveConversation(scope: String, conversation: String) {
        if (workspace != scope) return
        if (reader == conversation) { reader = null; readerGeneration++ }
        queueStore.forgetConversation(scope, conversation)
        entries = entries.filterNot { it.target.conversation == conversation && !it.privacy.permitsAutomaticPersistence }
        if (current?.let { it.target.conversation == conversation && !it.privacy.permitsAutomaticPersistence } == true) stop()
        else publishQueue()
        workspaceCommand { activeScope, generation ->
            val updated = queueStore.update(activeScope) { latest ->
                latest.filterNot { it.target.conversation == conversation && !it.privacy.permitsAutomaticPersistence }
            }
            if (generation == workspaceGeneration) showEntries(updated)
        }
    }

    fun sessionPlayer(): Player = player ?: createPlayer()

    fun restrictTo(scope: String?) {
        if (workspace == scope) return
        controlsHidden = false; controlsExpanded = false
        stop()
        queueStore.forgetSession()
        reader = null
        readerGeneration++
        entries = emptyList()
        queue = emptyList()
        workspace = scope
        workspaceGeneration++
        queueError = null
        applySpeed(1f)
        workspaceCommand { activeScope, generation ->
            val saved = queueStore.load(activeScope)
            if (generation == workspaceGeneration) {
                showEntries(saved.entries)
                applySpeed(saved.speed)
            }
        }
    }

    fun play(item: ReadAloudItem) {
        if (item.target.scope to item.target.conversation in deletedConversations) return
        if (item.target.scope != workspace || !beginPlaybackRequest()) return
        showControls()
        val requested = operation
        workspaceCommand(settlePreparation = true) { activeScope, generation ->
            if (operation != requested) return@workspaceCommand
            if (current?.matches(item) == true) {
                resume()
                return@workspaceCommand
            }
            if (entries.none(item::sameReply)) {
                start(item, queued = false)
                return@workspaceCommand
            }
            val updated = queueStore.update(activeScope) { latest ->
                val queued = latest.firstOrNull(item::sameReply)
                if (queued == null) latest else listOf(queued) + latest.filterNot(item::sameReply)
            }
            if (generation == workspaceGeneration) {
                showEntries(updated, item)
                if (operation == requested) start(item, queued = entries.firstOrNull()?.sameReply(item) == true)
            }
        }
    }

    fun enqueue(item: ReadAloudItem) {
        if (item.target.scope to item.target.conversation in deletedConversations) return
        if (item.target.scope != workspace) return
        val visit = readerGeneration
        workspaceCommand { activeScope, generation ->
            if (current?.sameReply(item) == true) return@workspaceCommand
            val privacy = verifyReply(item) ?: throw ProviderReadFailure(-4)
            if (item.target.scope to item.target.conversation in deletedConversations) return@workspaceCommand
            if (generation != workspaceGeneration) return@workspaceCommand
            if (!privacy.permitsAutomaticPersistence && (reader != item.target.conversation || visit != readerGeneration)) return@workspaceCommand
            val verified = item.copy(privacy = privacy)
            val updated = queueStore.update(activeScope) {
                if (it.any(item::sameReply)) it.map { old -> if (old.sameReply(item)) verified else old } else it + verified
            }
            if (generation == workspaceGeneration) showEntries(updated, verified)
        }
    }

    fun remove(item: ReadAloudItem) {
        if (item.target.scope != workspace) return
        workspaceCommand { activeScope, generation ->
            val updated = queueStore.update(activeScope) { it.filterNot(item::sameReply) }
            if (generation == workspaceGeneration) showEntries(updated)
        }
    }

    fun next() {
        if (queue.isNotEmpty() && beginPlaybackRequest()) advance(operation, finished = false)
    }

    private fun advance(requested: Long, finished: Boolean) {
        workspaceCommand(settlePreparation = !finished) { activeScope, generation ->
            if (operation != requested || (finished && player?.playbackState != Player.STATE_ENDED)) return@workspaceCommand
            val currentEntry = queuedCurrent
            val updated = queueStore.update(activeScope) { latest ->
                val remaining = latest.filterNot { currentEntry?.sameReply(it) == true }
                if (finished || remaining.isNotEmpty()) remaining else latest
            }
            if (generation != workspaceGeneration) return@workspaceCommand
            showEntries(updated)
            if (operation != requested || (finished && player?.playbackState != Player.STATE_ENDED)) return@workspaceCommand
            val next = queue.firstOrNull()
            if (next != null) start(next, queued = true)
            else if (finished) {
                queuedCurrent = null
                publishQueue()
            }
        }
    }

    private fun workspaceCommand(settlePreparation: Boolean = false, action: suspend (String, Long) -> Unit) {
        val scope = workspace ?: return
        val generation = workspaceGeneration
        main.launch {
            queueCommands.withLock {
                if (generation != workspaceGeneration) return@withLock
                queueError = null
                try {
                    action(scope, generation)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (generation == workspaceGeneration) queueError = "Chud couldn’t update the Read Aloud queue."
                } finally {
                    if (settlePreparation && !playRequested) onIdle()
                }
            }
        }
    }

    private fun showEntries(updated: List<ReadAloudItem>, named: ReadAloudItem? = null) {
        val known = listOfNotNull(named, current) + entries
        entries = updated.filter { it.target.scope to it.target.conversation !in deletedConversations &&
            (it.privacy.permitsAutomaticPersistence || it.target.conversation == reader) }.map { item ->
            val label = known.firstOrNull { it.sameReply(item) && it.name.isNotBlank() }
            if (label == null) item else item.copy(name = label.name, threadTitle = label.threadTitle)
        }
        publishQueue()
    }

    private fun publishQueue() {
        queue = entries.filterNot { queuedCurrent?.sameReply(it) == true }
    }

    fun toggle() {
        showControls()
        if (current == null) {
            next()
        } else if (playRequested) {
            pause()
        } else if (beginPlaybackRequest()) {
            resume()
        }
    }

    private fun beginPlaybackRequest(): Boolean {
        if (requestForeground()) return true
        if (current == null) queueError = "Android couldn’t start Read Aloud."
        else error = "Android couldn’t start Read Aloud."
        return false
    }

    private fun pause() {
        playRequested = false
        player?.pause()
        rememberPosition()
        onIdle()
    }

    private fun resume() {
        if (captureState == AudioCaptureState.FAILED || player?.playbackState == Player.STATE_ENDED) {
            val queued = queuedCurrent != null
            current?.let { start(it, queued) }
            return
        }
        playRequested = true
        player?.let {
            it.play()
        }
    }

    fun seek(position: Long) {
        val active = player ?: return
        if (seekable) active.seekTo(position.coerceIn(0, durationMs))
    }

    fun changeSpeed(multiplier: Float) {
        workspaceCommand { activeScope, generation ->
            queueStore.saveSpeed(activeScope, multiplier)
            if (generation == workspaceGeneration) applySpeed(multiplier)
        }
    }

    private fun applySpeed(multiplier: Float) {
        speed = multiplier
        player?.setPlaybackSpeed(multiplier)
    }

    fun stop() {
        clearCurrent()
        onIdle()
    }

    suspend fun conversationDeleted(scope: String, id: String) {
        deletedConversations.add(scope to id)
        if (workspace == scope && current?.target?.conversation == id) stop()
        queueCommands.withLock {
            val updated = queueStore.update(scope) { items -> items.filterNot { it.target.conversation == id } }
            if (workspace == scope) showEntries(updated)
        }
    }

    fun close() {
        stop()
        queueStore.forgetSession()
        main.cancel()
        player?.release()
        player = null
    }

    private fun start(item: ReadAloudItem, queued: Boolean) {
        if (item.target.scope to item.target.conversation in deletedConversations) return
        onPreparing()
        clearCurrent()
        current = item
        queuedCurrent = item.takeIf { queued }
        publishQueue()
        playRequested = true
        val request = operation
        val visit = readerGeneration
        audioJob = main.launch {
            var prepared: ReadAloudCapture? = null
            try {
                // A retained clip is data, not continuing authority to read its source.
                // Recheck direct plays, queue recovery and retries before even opening it.
                val privacy = verifyReply(item) ?: throw ProviderReadFailure(-4)
                coroutineContext.ensureActive()
                if (request != operation || item.target.scope != workspace) return@launch
                if (!privacy.permitsAutomaticPersistence && (reader != item.target.conversation || visit != readerGeneration)) {
                    stop()
                    return@launch
                }
                val verified = item.copy(privacy = privacy)
                current = verified
                if (queued) queueCommands.withLock {
                    if (request != operation) return@withLock
                    val updated = queueStore.update(item.target.scope) { latest -> latest.map { old -> if (old.sameReply(item)) verified else old } }
                    if (request == operation) { queuedCurrent = verified; showEntries(updated, verified) }
                }
                coroutineContext.ensureActive()
                if (request != operation) return@launch
                val resumeAt = files.position(verified).coerceAtLeast(0)
                val audio = withContext(Dispatchers.IO) { files.prepare(verified).also { prepared = it } }
                coroutineContext.ensureActive()
                capture = audio
                positionMs = resumeAt
                if (audio.retained) {
                    captureState = AudioCaptureState.COMPLETE
                    attach(audio, resumeAt)
                } else {
                    receive(verified, audio, resumeAt)
                }
            } catch (timeout: TimeoutCancellationException) {
                fail(request, "ChatGPT took too long to return the audio.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ProviderReadFailure) {
                fail(request, when (failure.code) {
                    401 -> "Sign in to ChatGPT to play this reply."
                    403, 404, 423 -> "This reply is unavailable or locked in ChatGPT."
                    409 -> "The active ChatGPT workspace changed."
                    429 -> "ChatGPT is limiting Read Aloud requests. Try again shortly."
                    -3 -> "Update Android System WebView to play Read Aloud."
                    -4 -> "This reply changed. Open the conversation to queue its latest version."
                    else -> "Read Aloud was interrupted."
                })
            } catch (_: Exception) {
                fail(request, "Chud couldn’t open the Read Aloud audio.")
            } finally {
                // Cancellation can discard a withContext result before it becomes capture.
                prepared?.takeIf { it !== capture }?.close()
            }
        }
    }

    private suspend fun receive(item: ReadAloudItem, audio: ReadAloudCapture, resumeAt: Long) {
        acquire(item.target) { bytes ->
            withContext(Dispatchers.IO) { audio.write(bytes) }
            if (captureState == AudioCaptureState.CONNECTING) {
                captureState = AudioCaptureState.RECEIVING
                if (resumeAt == 0L) attach(audio, 0)
            }
        }
        withContext(Dispatchers.IO) { audio.indexAdts(); audio.finish() }
        captureState = AudioCaptureState.COMPLETE
        if (resumeAt > 0 || !ownsMedia(player)) attach(audio, resumeAt)
        refreshProgress()
    }

    private fun attach(audio: ReadAloudCapture, position: Long) {
        val active = player ?: createPlayer()
        val media = MediaItem.Builder()
            .setUri(audio.uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Chud").setArtist(current?.threadTitle ?: current?.name?.ifBlank { "Conversation" } ?: "Conversation").build())
            .build()
        val extractors = ExtractorsFactory {
            DefaultExtractorsFactory().createExtractors().map { extractor ->
                if (extractor is AdtsExtractor) AdtsSeekExtractor(extractor, audio) else extractor
            }.toTypedArray()
        }
        val input = ProgressiveMediaSource.Factory(audio.sourceFactory(), extractors).createMediaSource(media)
        val duration = audio.adtsTimeline?.durationUs?.div(1_000)
        active.setMediaSource(input, if (duration != null) position.coerceIn(0, duration) else position)
        active.playWhenReady = playRequested
        active.prepare()
    }

    private fun createPlayer(): ExoPlayer {
        val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
        return ExoPlayer.Builder(context).setAudioAttributes(audio, true).setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL).build().also { active ->
            player = active
            active.setPlaybackSpeed(speed)
            active.addListener(object : Player.Listener {
                override fun onEvents(source: Player, events: Player.Events) {
                    if (!ownsMedia(source)) return
                    refreshProgress()
                    if (source.playbackState == Player.STATE_ENDED) {
                        playRequested = false
                        rememberPosition()
                        if (captureState == AudioCaptureState.COMPLETE && finishedOperation != operation) {
                            finishedOperation = operation
                            advance(operation, finished = true)
                        }
                    } else if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                        playRequested = source.playWhenReady
                    }
                    if (events.contains(Player.EVENT_POSITION_DISCONTINUITY) || !source.playWhenReady) rememberPosition()
                }

                override fun onPlayerError(failure: PlaybackException) {
                    if (ownsMedia(active) && captureState != AudioCaptureState.FAILED) {
                        audioJob?.cancel()
                        fail(operation, "Android couldn’t play the Read Aloud audio.")
                    }
                }
            })
            main.launch {
                while (true) {
                    delay(250)
                    if (current != null) {
                        refreshProgress()
                        if (SystemClock.elapsedRealtime() - lastCheckpointMs >= 4_000L) rememberPosition()
                    }
                }
            }
        }
    }

    private fun ownsMedia(source: Player?): Boolean {
        val audio = capture ?: return false
        return current != null && source?.currentMediaItem?.localConfiguration?.uri == audio.uri
    }

    private fun refreshProgress() {
        val active = player ?: return
        if (!ownsMedia(active)) return
        positionMs = active.currentPosition.coerceAtLeast(0)
        durationMs = capture?.adtsTimeline?.durationUs?.div(1000) ?: active.duration.coerceAtLeast(0)
        bufferedPositionMs = if (captureState == AudioCaptureState.COMPLETE && durationMs > 0) durationMs
            else active.bufferedPosition.coerceAtLeast(positionMs)
        seekable = captureState == AudioCaptureState.COMPLETE && durationMs > 0 && active.isCurrentMediaItemSeekable
    }

    private fun fail(request: Long, message: String) {
        if (request != operation) return
        captureState = AudioCaptureState.FAILED
        error = message
        playRequested = false
        capture?.interrupt()
        player?.pause()
        onIdle()
    }

    private fun rememberPosition() {
        val item = current ?: return
        val active = player ?: return
        if (!ownsMedia(active)) return
        val position = if (active.playbackState == Player.STATE_ENDED) 0L else active.currentPosition.coerceAtLeast(0)
        if (position == lastSavedPosition) return
        lastSavedPosition = position
        lastCheckpointMs = SystemClock.elapsedRealtime()
        val request = operation
        files.savePosition(item, position) {
            main.launch {
                if (request == operation) {
                    lastSavedPosition = null
                    error = "Chud couldn’t save the listening position."
                }
            }
        }
    }

    private fun clearCurrent() {
        rememberPosition()
        operation++
        current = null
        queuedCurrent = null
        publishQueue()
        val previous = capture
        capture = null
        previous?.interrupt()
        audioJob?.cancel()
        audioJob = null
        player?.stop()
        player?.clearMediaItems()
        previous?.close()
        playRequested = false
        captureState = AudioCaptureState.CONNECTING
        positionMs = 0
        lastSavedPosition = null
        lastCheckpointMs = SystemClock.elapsedRealtime()
        durationMs = 0
        bufferedPositionMs = 0
        seekable = false
        error = null
    }
}
