package app.chud.android

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.chud.core.ConversationMessage
import app.chud.core.sameTask
import app.chud.core.provider.ActivityEntry
import app.chud.core.provider.ActivityRow
import app.chud.core.provider.ProviderStreamStatus
import app.chud.core.provider.ProviderThread
import app.chud.core.provider.activityRows
import app.chud.core.provider.receiveActivities
import app.chud.core.provider.ActivityTiming
import app.chud.core.provider.ActivityClock
import app.chud.core.provider.receiveActivityTiming
import app.chud.core.provider.activityClock
import app.chud.core.provider.receiveActivityVisibility
import app.chud.core.provider.withWritingPatches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** Foreground reader subscription. It can only read/resume; it never stages or submits a prompt. */
internal class NativeConversationFollower(
    private val workspace: NativeWorkspaceState,
    private val pollMs: Long = 3_000,
    private val snapshotMs: Long = 10_000,
) {
    private data class Location(val account: String, val generation: Long, val id: String)
    private var location by mutableStateOf<Location?>(null)
    fun watching(account: String, generation: Long, id: String): Boolean = location == Location(account, generation, id)
    var target by mutableStateOf<ConversationFollowTarget?>(null)
        private set
    var active by mutableStateOf(false)
        private set
    var listening by mutableStateOf(false)
        private set
    var connected by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var messages by mutableStateOf<List<ConversationMessage>>(emptyList())
        private set
    var activityRows by mutableStateOf<List<ActivityRow>>(emptyList())
        private set
    private var entries = emptyList<ActivityEntry>()
    private var timing = emptyMap<String, ActivityTiming>()
    private var activitySuppression = emptySet<String>()
    var activityClock by mutableStateOf(ActivityClock())
        private set
    private var verifiedInstructions = emptySet<String>()
    private var streamedTaskIdentities by mutableStateOf<List<Pair<String, app.chud.core.RemoteTurnIdentity>>>(emptyList())
    private var epoch = 0L

    fun currentStreamTarget(thread: ProviderThread): app.chud.core.TurnSteering? {
        val following = target ?: return null
        val location = location ?: return null
        if (!workspace.isFollowingTarget(location.account, location.generation, thread.id) || !active) return null
        return streamedTaskIdentities.asReversed().firstNotNullOfOrNull { (source, identity) ->
            thread.steeringTargetFromStream(following.prompt, source, identity)
        }
    }

    fun noteInstruction(request: app.chud.core.TurnRequest, thread: ProviderThread) {
        val location = location ?: return
        val following = target ?: return
        val steering = request.configuration?.steering ?: return
        if (request.scope.conversation.workspace != location.account || thread.id != location.id ||
            !thread.inputBelongsToTurn(following.prompt, steering.promptNode, verifiedInstructions)) return
        val input = thread.confirmedInstruction(request) ?: return
        verifiedInstructions = verifiedInstructions + input.sourceMessageId
        if (messages.none { it.sourceMessageId == input.sourceMessageId }) messages = messages + input
    }

    suspend fun watch(account: String, generation: Long, id: String): Unit = coroutineScope {
        if (!workspace.followsConversations) return@coroutineScope
        val run = ++epoch
        verifiedInstructions = emptySet()
        streamedTaskIdentities = emptyList()
        location = Location(account, generation, id)
        var nextSnapshot = 0L
        var retryMs = pollMs
        var blockedResume: Pair<String, String?>? = null
        var retryResumeAt = 0L
        fun current() = run == epoch && location == Location(account, generation, id) && workspace.isFollowingTarget(account, generation, id)
        val changed = Channel<Unit>(Channel.CONFLATED)
        var handoff: TurnStreamEvent.Handoff? = null
        val updates = launch {
            var retry = 1_000L
            while (currentCoroutineContext().isActive && current()) {
                try {
                    workspace.conversationChanges(account, generation, id) { event ->
                        if (!current()) throw CancellationException("Reader changed")
                        when (event) {
                            is TurnStreamEvent.FeedState -> listening = event.connected
                            is TurnStreamEvent.Handoff -> {
                                require(event.conversation == id)
                                handoff = event
                                changed.trySend(Unit)
                            }
                            is TurnStreamEvent.Changed -> { require(event.conversation == id); changed.trySend(Unit) }
                            else -> Unit
                        }
                    }
                    listening = false
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    listening = false
                    if (failure is ProviderReadFailure && failure.code in setOf(401, 409)) workspace.checkConnection()
                }
                delay(retry)
                retry = (retry * 2).coerceAtMost(30_000)
            }
        }
        suspend fun snapshot(): ProviderThread {
            val read = try {
                workspace.turnThread(account, generation, id)
            } catch (failure: ProviderReadFailure) {
                if (current()) workspace.rejectFollowingThread(account, generation, id, failure.code)
                throw failure
            }
            if (!current()) throw CancellationException("Reader changed")
            workspace.updateFollowingThread(account, generation, read)
            nextSnapshot = SystemClock.elapsedRealtime() + snapshotMs
            return read
        }
        try {
            while (currentCoroutineContext().isActive && current()) {
                try {
                    if (changed.tryReceive().isSuccess) nextSnapshot = 0
                    val status = try {
                        workspace.streamStatus(account, generation, id)
                    } catch (failure: ProviderReadFailure) {
                        if (failure.code != 403 && failure.code != 404 && failure.code != 423) throw failure
                        // A status endpoint can be unavailable while the saved graph is still readable.
                        // Keep the normal snapshot cadence; only its own denial withdraws the graph.
                        ProviderStreamStatus.UNAVAILABLE
                    }
                    if (!current()) return@coroutineScope
                    active = status == ProviderStreamStatus.STREAMING
                    notice = if (status == ProviderStreamStatus.UNKNOWN || status == ProviderStreamStatus.UNAVAILABLE)
                        "Live status unavailable. Checking for new results." else if (!active) null else notice
                    if (active) {
                        val saved = if (SystemClock.elapsedRealtime() >= nextSnapshot) snapshot() else workspace.thread ?: snapshot()
                        val prompt = saved.latestPrompt()
                        val head = saved.selectedHead
                        if (prompt != null && head != null) {
                            val exchange = saved.currentTurnExchange()
                            val offered = handoff?.takeIf { it.exchange == exchange }
                            val request = ConversationFollowTarget(account, id, head, prompt.sourceMessageId, offered?.topic, offered?.exchange)
                            val key = request.prompt to request.topic
                            if (blockedResume == key && SystemClock.elapsedRealtime() < retryResumeAt) {
                                notice = "Live stream unavailable. Checking saved progress."
                                if (withTimeoutOrNull(pollMs) { changed.receive(); true } == true) nextSnapshot = 0
                                continue
                            }
                            target = request
                            notice = null
                            messages = emptyList()
                            val activityPrompt = saved.activityPromptId(prompt.sourceMessageId) ?: prompt.id
                            timing = withContext(Dispatchers.Default) { saved.activityTimingSources(activityPrompt) }
                            activitySuppression = withContext(Dispatchers.Default) { saved.activitySuppressionSources(activityPrompt) }
                            activityClock = withContext(Dispatchers.Default) { saved.activityClocks()[activityPrompt] ?: ActivityClock() }
                            entries = withContext(Dispatchers.Default) { saved.activityGroups()[activityPrompt].orEmpty().map(ActivityRow::entry) }
                            activityRows = withContext(Dispatchers.Default) { entries.activityRows() }
                            val end = workspace.followConversation(request, generation) { event ->
                                if (!current()) throw CancellationException("Reader changed")
                                when (event) {
                                    TurnStreamEvent.Connected -> connected = true
                                    is TurnStreamEvent.Message -> {
                                        connected = true
                                        require(event.conversation == id)
                                        val identity = event.message.remoteTurn
                                        streamedTaskIdentities = streamedTaskIdentities.filterNot { it.first == event.message.sourceMessageId }.let { previous ->
                                            if (!event.message.isOptimistic && identity != null && identity.chime == 3 && identity.sameTask(identity))
                                                (previous + (event.message.sourceMessageId to identity)).takeLast(8) else previous
                                        }
                                        // An accepted same-task Work instruction keeps the current stream alive.
                                        // Other prompts need a fresh subscription and graph observation.
                                        if (event.message.authorRole == "user" && event.message.sourceMessageId != request.prompt &&
                                            event.message.sourceMessageId !in verifiedInstructions &&
                                            !saved.acceptsFollowInput(request.prompt, event.message))
                                            throw ProviderReadFailure(412)
                                        val index = messages.indexOfFirst { it.sourceMessageId == event.message.sourceMessageId }
                                        messages = if (index < 0) messages + event.message else messages.toMutableList().also { it[index] = event.message }
                                    }
                                    is TurnStreamEvent.Writing -> {
                                        require(event.conversation == id)
                                        val before = messages
                                        val revised = withContext(Dispatchers.Default) { before.withWritingPatches(event.patches) }
                                        if (current() && messages === before) messages = revised
                                    }
                                    is TurnStreamEvent.Activity -> {
                                        connected = true
                                        require(event.conversation == id)
                                        val visibility = activitySuppression.receiveActivityVisibility(event.sourceMessageId, event.hidesActivity)
                                        val reduced = withContext(Dispatchers.Default) {
                                            entries.receiveActivities(event.updates, null, event.sourceMessageId).let {
                                                it to if (visibility.isEmpty()) it.activityRows() else emptyList()
                                            }
                                        }
                                        entries = reduced.first
                                        activityRows = reduced.second
                                        activitySuppression = visibility
                                        timing = event.sourceMessageId?.let { timing.receiveActivityTiming(it, event.timing) } ?: timing
                                        activityClock = withContext(Dispatchers.Default) { timing.activityClock() }
                                    }
                                    else -> Unit
                                }
                            }
                            connected = false
                            if (end.status == 401 || end.status == 409) throw ProviderReadFailure(end.status)
                            if (end.reason == "resume_unavailable") {
                                blockedResume = key
                                retryResumeAt = SystemClock.elapsedRealtime() + 30_000
                            } else blockedResume = null
                            snapshot()
                            messages = emptyList()
                            target = null
                            activityRows = emptyList()
                            if (end.reason !in setOf("done", "inactive", "closed"))
                                notice = "Live updates interrupted. Reconnecting…"
                        }
                    } else if (target != null || SystemClock.elapsedRealtime() >= nextSnapshot) {
                        snapshot()
                        messages = emptyList()
                        target = null
                        activityRows = emptyList()
                    }
                    retryMs = pollMs
                    if (withTimeoutOrNull(pollMs) { changed.receive(); true } == true) nextSnapshot = 0
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (!current()) return@coroutineScope
                    connected = false
                    notice = "Live updates interrupted. Retrying…"
                    if (failure is ProviderReadFailure && failure.code in setOf(401, 409)) workspace.checkConnection()
                    delay(retryMs)
                    retryMs = (retryMs * 2).coerceAtMost(30_000)
                    nextSnapshot = 0
                }
            }
        } finally {
            updates.cancel()
            changed.close()
            if (run == epoch) {
                location = null
                listening = false
                target = null
                active = false
                connected = false
                notice = null
                messages = emptyList()
                entries = emptyList()
                activityRows = emptyList()
                timing = emptyMap()
                activitySuppression = emptySet()
                activityClock = ActivityClock()
            }
        }
    }
}
