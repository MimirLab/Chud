package app.chud.android

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.chud.core.ConversationBlock
import app.chud.core.ConversationKey
import app.chud.core.ConversationMessage
import app.chud.core.PendingTurn
import app.chud.core.ScopedTurnOutbox
import app.chud.core.TurnConfiguration
import app.chud.core.TurnFile
import app.chud.core.TurnProvider
import app.chud.core.TurnReceipt
import app.chud.core.TurnRequest
import app.chud.core.TurnScope
import app.chud.core.TurnState
import app.chud.core.QuestionReply
import app.chud.core.ChatGptLink
import app.chud.core.sameTask
import app.chud.core.provider.ProviderThread
import app.chud.core.provider.streamMessage
import app.chud.core.provider.withWritingPatches
import app.chud.core.provider.ActivityEntry
import app.chud.core.provider.receiveActivities
import app.chud.core.provider.ActivityRow
import app.chud.core.provider.activityRows
import app.chud.core.provider.ActivityTiming
import app.chud.core.provider.ActivityClock
import app.chud.core.provider.receiveActivityTiming
import app.chud.core.provider.activityClock
import app.chud.core.provider.receiveActivityVisibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private class TemporaryChatUnconfirmed : RuntimeException()
private const val TEMPORARY_UNCONFIRMED = "ChatGPT hasn’t confirmed this as a Temporary Chat. Check the response before continuing."

internal class NativeTurnSession(
    private val context: Context,
    private val workspace: NativeWorkspaceState,
    private val scope: CoroutineScope,
    private val database: String = "turn-outbox.db",
    private val steeringOnly: Boolean = false,
    private val onInstructionAccepted: (TurnRequest, ProviderThread) -> Unit = { _, _ -> },
    private val streamTargetProvider: (ProviderThread) -> app.chud.core.TurnSteering? = { null },
) {
    private var streamedTaskIdentities by mutableStateOf<List<Pair<String, app.chud.core.RemoteTurnIdentity>>>(emptyList())
    val isSteering: Boolean get() = steeringOnly
    var verifiedInstructions by mutableStateOf<Set<String>>(emptySet())
        private set
    var pending by mutableStateOf<PendingTurn?>(null)
        private set
    var messages by mutableStateOf<List<ConversationMessage>>(emptyList())
        private set
    var activity by mutableStateOf<List<ActivityEntry>>(emptyList())
        private set
    var activityRows by mutableStateOf<List<ActivityRow>>(emptyList())
        private set
    private var activityTiming = emptyMap<String, ActivityTiming>()
    private var activitySuppression = emptySet<String>()
    var activityClock by mutableStateOf(ActivityClock())
        private set
    var remoteConversation by mutableStateOf<String?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var stopping by mutableStateOf(false)
        private set
    var transmitting by mutableStateOf(false)
        private set
    var completed by mutableStateOf<PendingTurn?>(null)
        private set
    var completedMessageId by mutableStateOf<String?>(null)
        private set
    var inputVerified by mutableStateOf(false)
        private set
    var dispatchObserved by mutableStateOf(false)
        private set
    var end by mutableStateOf<TurnStreamEnd?>(null)
        private set
    var providerMessageIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var messageUpdates by mutableStateOf(0)
        private set
    var timings by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    private var startedAt: Long? = null
    var address by mutableStateOf<ComposerAddress?>(null)
        private set
    private var job: Job? = null
    private var snapshotJob: Job? = null
    private var account: String? = null
    private var generation = -1L
    private var field: TextFieldState? = null
    private var controls: ComposerControlsState? = null
    private var composer: ComposerSession? = null
    private var queuedOwner: String? = null

    fun hasQueueJob(owner: String): Boolean = queuedOwner == owner && job?.isCompleted == false

    val occupied: Boolean get() = running || pending != null

    fun requestedModel(request: TurnRequest): app.chud.core.provider.ProviderModel? =
        if (request.scope.conversation.workspace != workspace.accountScope) null
        else workspace.modelCatalogue?.models?.firstOrNull { it.id == request.configuration?.model }

    fun canAnswerQuestion(reply: app.chud.core.AsyncQuestionRequest): Boolean = !occupied ||
        (!running && pending?.request?.scope?.conversation?.workspace == workspace.accountScope &&
            pending?.state == TurnState.READY && pending?.request?.configuration?.questionReply?.request?.let {
            it.itemId == reply.itemId && it.sourceMessageId == reply.sourceMessageId
        } == true)

    fun answerQuestion(entry: ComposerControlsState, composer: ComposerSession, reply: QuestionReply) {
        if (!canAnswerQuestion(reply.request) || entry.address.scope != workspace.accountScope) return
        val saved = pending?.takeIf { it.state == TurnState.READY }?.request
        if (saved == null) {
            send(entry, TextFieldState(reply.messageText()), composer, reply)
            return
        }
        val account = workspace.accountScope ?: return
        val generation = workspace.workspaceGeneration
        running = true
        job = scope.launch {
            try {
                storage { it.finish(saved.scope, saved.operationId) }
                if (!current(account, generation)) return@launch
                pending = null
                running = false
                send(entry, TextFieldState(reply.messageText()), composer, reply)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current(account, generation)) { running = false; error = "Chud couldn’t update the saved answer." }
            }
        }
    }

    suspend fun restore(account: String?, generation: Long, session: ComposerSession? = null, queueOrigin: ComposerAddress? = null) {
        try {
            restoreState(account, generation, session, queueOrigin)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Chud couldn’t restore the saved message."
        }
    }

    private suspend fun restoreState(account: String?, generation: Long, session: ComposerSession?, queueOrigin: ComposerAddress?) {
        if (this.account == account && this.generation == generation &&
            !(queueOrigin != null && controls == null && pending?.request?.configuration?.queuedDraftId != null)) return
        job?.cancelAndJoin()
        snapshotJob?.cancelAndJoin()
        this.account = account
        this.generation = generation
        pending = null
        verifiedInstructions = emptySet()
        streamedTaskIdentities = emptyList()
        messages = emptyList()
        activity = emptyList()
        activityRows = emptyList()
        activityTiming = emptyMap()
        activitySuppression = emptySet()
        activityClock = ActivityClock()
        remoteConversation = null
        running = false
        error = null
        completed = null
        completedMessageId = null
        inputVerified = false
        dispatchObserved = false
        end = null
        providerMessageIds = emptySet()
        messageUpdates = 0
        timings = emptyMap()
        startedAt = null
        address = null
        field = null
        controls = null
        composer = session
        queuedOwner = null
        if (account == null) return
        val restored = storage { it.unfinished(account) } ?: return
        if (!current(account, generation)) return
        storage { it.activate(restored.request.scope) }
        pending = restored
        if (restored.request.configuration == null) {
            error = "An older saved request needs review before it can be sent."
            return
        }
        val config = requireNotNull(restored.request.configuration)
        val queuedId = config.queuedDraftId
        check((config.steering != null) == steeringOnly)
        if (config.queuedDraftId != null && (queueOrigin == null || queueOrigin.scope != account || session == null)) {
            error = "The queued message needs its saved draft to recover. Open the queue before continuing."
            return
        }
        if (config.queuedDraftId != null) {
            val queued = withContext(Dispatchers.IO) { QueuedPromptStore(context, database).inspect(account, account, requireNotNull(queuedId)) }
            if (queued?.phase != QueuedPhase.BOUND || queued.bound != QueueDependency.Local(restored.request.scope, restored.request.operationId) ||
                queued.draft.origin != queueOrigin || session?.snapshotOwner(requireNotNull(queueOrigin)) != queued.draft.snapshot) {
                error = "The queued message's saved files could not be verified. Open the queue to recover it."
                return
            }
        }
        address = if (config.branchTarget != null) ComposerAddress(account, restored.request.scope.conversation.conversation, config.composerParent ?: restored.request.parentMessageId)
            else if (config.conversationId == null) ComposerAddress(account)
            else if (queuedId != null) ComposerAddress(account, config.conversationId, restored.request.parentMessageId)
            else ComposerAddress(account, config.conversationId, config.composerParent ?: restored.request.parentMessageId)
        controls = session?.entry(if (config.queuedDraftId != null) requireNotNull(queueOrigin) else requireNotNull(address))?.also { session.load(it) }
        controls?.takeIf { it.choice == null && current(account, generation) }?.let { entry ->
            val model = workspace.modelCatalogue?.models?.firstOrNull { it.id == config.model }
            session?.choose(entry, ComposerModelChoice(config.model, model?.title ?: config.model,
                config.effort, model?.effort(config.effort)?.label))
        }
        remoteConversation = storage { it.remoteConversation(restored.request.scope, restored.request.operationId) }
        messages = listOf(inputPreview(restored.request))
        if (restored.state != TurnState.READY) checkResponse()
    }

    fun send(entry: ComposerControlsState, field: TextFieldState, composer: ComposerSession, questionReply: QuestionReply? = null,
             promptEdit: app.chud.core.PromptEdit? = null, replyParent: String? = null, queued: QueuedSendPlan? = null) {
        if (occupied || !entry.loaded || entry.busy || field.text.isBlank()) return
        if (replyParent != null && (replyParent.isBlank() || entry.address.conversation == null ||
                steeringOnly || promptEdit != null || questionReply != null)) return
        snapshotJob?.cancel()
        snapshotJob = null
        verifiedInstructions = emptySet()
        streamedTaskIdentities = emptyList()
        val account = workspace.accountScope ?: return
        val generation = workspace.workspaceGeneration
        val text = field.text.toString().let { if (promptEdit == null) it else it.trim() }
        if (queued != null && (steeringOnly || promptEdit != null || questionReply != null || replyParent != null ||
                queued.item.chain.account != account || queued.item.chain.workspace != account || queued.item.draft.origin != entry.address ||
                queued.item.draft.text != text || queued.item.draft.choice != entry.choice || queued.item.draft.tool != entry.tool ||
                queued.item.draft.files != entry.files.map { it.queueFingerprint() })) {
            error = "The queued draft changed. Review the queue before sending."
            return
        }
        this.account = account
        this.generation = generation
        val choice = entry.choice
        val tool = if (steeringOnly || promptEdit != null || questionReply != null) null else entry.tool
        val branch = workspace.branchDraft?.takeIf { it.id == entry.address.conversation }
        if (branch != null && (workspace.selected?.id != branch.id || steeringOnly || promptEdit != null || questionReply != null || queued != null)) return
        val projectAtSend = if (queued != null) queued.item.draft.project else if (entry.address.conversation == null) entry.context.project?.id else
            workspace.thread?.takeIf { it.id == entry.address.conversation }?.projectId ?:
                (workspace.selected?.link as? ChatGptLink.Conversation)?.takeIf { it.id == entry.address.conversation }?.projectId
        val pluginPreference = if (queued == null && entry.address.conversation == null) entry.context.disabledPluginIds?.toList() else null
        val files = if (questionReply == null && promptEdit == null) entry.files.toList() else emptyList()
        if (questionReply != null && (entry.address.conversation == null || text != questionReply.messageText())) return
        if (promptEdit != null && (questionReply != null || entry.address.conversation != promptEdit.conversation)) return
        this.field = field
        this.controls = entry
        this.composer = composer
        address = queued?.destination?.let { ComposerAddress(account, it.conversation, it.parent) }
            ?: entry.address.copy(parent = promptEdit?.submissionParent ?: entry.address.parent)
        error = null
        completed = null
        completedMessageId = null
        inputVerified = false
        dispatchObserved = false
        end = null
        providerMessageIds = emptySet()
        messageUpdates = 0
        timings = emptyMap()
        startedAt = SystemClock.elapsedRealtime()
        stopping = false
        remoteConversation = if (branch != null) null else queued?.destination?.conversation ?: entry.address.conversation
        messages = emptyList()
        activity = emptyList()
        activityRows = emptyList()
        activityTiming = emptyMap()
        activitySuppression = emptySet()
        activityClock = ActivityClock()
        running = true
        queuedOwner = queued?.owner
        workspace.closeModels()
        job = scope.launch {
            var lease: QueueLease? = null
            var failedPreparation = false
            try {
                if (queued != null) {
                    check(current(account, generation))
                    if (composer.snapshotOwner(entry.address) != queued.item.draft.snapshot) throw ProviderReadFailure(417)
                    lease = withContext(Dispatchers.IO) { queued.store.prepare(account, account, queued.item.id, queued.item.revision,
                        queued.owner, queued.destination) } ?: throw ProviderReadFailure(417)
                }
                workspace.modelsForReplyDetails(account, generation)
                val catalogue = workspace.modelCatalogue ?: error("Models unavailable")
                val model = (if (choice == null && questionReply?.request?.model != null)
                    catalogue.models.firstOrNull { it.id == questionReply.request.model } else catalogue.activeModel(choice)) ?: error("Model unavailable")
                check(catalogue.allows(model.id) || catalogue.defaultModel?.id == model.id)
                val preference = choice?.effort ?: questionReply?.request?.effort?.takeIf { choice == null }
                val effort = model.effort(preference)
                if (steeringOnly && !model.workMode) throw ProviderReadFailure(415)
                if (preference != null && (queued != null || model.efforts.isNotEmpty()) && effort?.available != true) error("Effort unavailable")
                if (replyParent != null && replyParent != entry.address.parent) {
                    val thread = workspace.turnThread(account, generation, requireNotNull(entry.address.conversation))
                    if (!thread.hasAncestor(requireNotNull(entry.address.parent), replyParent)) throw ProviderReadFailure(416)
                }
                queued?.destination?.let { destination ->
                    val thread = workspace.turnThread(account, generation, destination.conversation)
                    if (thread.selectedHead != destination.parent || entry.address.conversation != null &&
                        (entry.address.conversation != destination.conversation || !thread.hasAncestor(requireNotNull(entry.address.parent), destination.parent)) ||
                        workspace.turnStreamStatus(account, generation, destination.conversation) != app.chud.core.provider.ProviderStreamStatus.COMPLETE)
                        throw ProviderReadFailure(418)
                }
                val uploaded = files.map { file ->
                    when (file) {
                        is ComposerAttachment.Library -> TurnFile(file.file.fileId, file.file.id, file.name, file.mime, file.id)
                        is ComposerAttachment.Local -> {
                            if (file.upload?.confirmed != true) composer.uploadLibraryFile(entry, file, workspace, generation)
                            val updated = entry.files.filterIsInstance<ComposerAttachment.Local>().singleOrNull { it.id == file.id }
                            val upload = checkNotNull(updated?.upload?.takeIf { it.confirmed })
                            TurnFile(checkNotNull(upload.fileId), checkNotNull(upload.libraryId), file.name, file.mime, file.id)
                        }
                    }
                }
                check(current(account, generation) && entry.address.scope == account)
                branch?.let {
                    val fresh = workspace.turnThread(account, generation, it.target.reply.conversation)
                    if (fresh.branchDraft(it.target, it.id) == null) throw ProviderReadFailure(409)
                }
                val steering = if (steeringOnly) {
                    val id = entry.address.conversation ?: throw ProviderReadFailure(414)
                    val thread = workspace.turnThread(account, generation, id)
                    val target = thread.steeringTarget() ?: streamTargetProvider(thread) ?: throw ProviderReadFailure(414)
                    if (workspace.turnStreamStatus(account, generation, id) != app.chud.core.provider.ProviderStreamStatus.STREAMING)
                        throw ProviderReadFailure(414)
                    target
                } else null
                val conversation = if (branch != null) null else queued?.destination?.conversation ?: entry.address.conversation
                val request = TurnRequest(
                    lease?.nonce ?: UUID.randomUUID().toString(),
                    TurnScope(ConversationKey(account, account, branch?.id ?: conversation ?: UUID.randomUUID().toString()), generation),
                    queued?.destination?.parent ?: steering?.anchor ?: promptEdit?.submissionParent ?: replyParent ?: entry.address.parent ?: UUID.randomUUID().toString(), text,
                    TurnConfiguration(model.id, effort?.id, model.workMode, conversation, projectAtSend, uploaded, questionReply, promptEdit, steering,
                        if (queued != null || steeringOnly || replyParent != null && replyParent != entry.address.parent) entry.address.parent else null,
                        queued?.item?.id, if (model.workMode) pluginPreference else null, branch?.target, tool = tool),
                )
                if (queued != null) storage { queued.store.bind(it, requireNotNull(lease), request) }
                else storage { it.activate(request.scope); it.stage(request) }
                pending = storage { it.read(request.scope, request.operationId) }
                messages = listOf(inputPreview(request))
                transmit(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failedPreparation = true
                if (current(account, generation)) error = if (failure is TemporaryChatUnconfirmed) TEMPORARY_UNCONFIRMED
                else if ((failure as? ProviderReadFailure)?.code == 416)
                    "The reply point changed. Refresh the conversation and review your draft."
                else if ((failure as? ProviderReadFailure)?.code in setOf(417, 418)) preparationError(failure)
                else if (steeringOnly && pending == null) preparationError(failure) else if (pending == null)
                    entry.error ?: "Check the model, effort, and attachments before sending."
                else if (pending?.state == TurnState.READY) preparationError(failure)
                else "The connection was interrupted. Check the response before sending again."
            } finally {
                try {
                    if (queued != null && lease != null) withContext(NonCancellable + Dispatchers.IO) {
                        queued.store.releasePreparation(requireNotNull(lease), if (failedPreparation) QueuePause.PREPARATION else null)
                    }
                } catch (_: Exception) {
                    if (current(account, generation)) error = "Chud couldn’t update queue recovery. Check the queue before continuing."
                } finally { if (current(account, generation)) running = false }
            }
        }
    }

    private fun preparationError(failure: Exception): String = when (end?.issue) {
        "temporary_options_changed" -> "Temporary Chat options changed. Review your selection before sending."
        "temporary_changed" -> "This temporary chat changed. Refresh it before sending."
        "branch_changed" -> "The branch source changed. Refresh the original reply before starting this chat."
        "project_locked" -> "This project is locked in ChatGPT. Choose another project or unlock it before sending."
        "project_invalid", "project_unavailable", "project_changed" -> "The selected project is unavailable. Review the new-chat project before sending."
        "project_work_unavailable" -> "This project can’t host a Work chat. Choose another project or a Chat model."
        "project_chat_unavailable" -> "This project type can’t host this chat. Choose another project."
        "plugin_configuration" -> "Plugin choices apply to new Work chats. Review the selected model and plugins."
        "plugin_unavailable" -> "The installed plugins changed. Review the plugin selection before sending."
        else -> when ((failure as? ProviderReadFailure)?.code) {
        417 -> "The queued message changed or was paused. Review the queue before continuing."
        418 -> "The conversation changed or is still responding. Review the queued message's reply point."
        414 -> "The running task changed or finished. Refresh the conversation and review your instruction."
        415 -> "Choose a Work model before sending an instruction to this task."
        413 -> when (end?.issue) {
            "edit_head" -> "The Work conversation moved to another reply. Refresh it and review the edit."
            "edit_active" -> "ChatGPT is still responding. Wait for it to finish before sending this edit."
            "edit_attachments" -> "This edit would change the original attachments. Keep their references or review the prompt."
            else -> "The original prompt changed or is no longer editable. Refresh the conversation before trying again."
        }
        412 -> "ChatGPT changed or answered this question. Refresh it to review the current request."
        else -> "ChatGPT couldn’t prepare the message. Check the connection, model, effort, and files."
        }
    }

    private suspend fun transmit(request: TurnRequest) = coroutineScope {
        val ready = CompletableDeferred<Unit>()
        val permit = CompletableDeferred<Unit>()
        var task: Deferred<TurnStreamEnd>? = null
        val provider = object : TurnProvider {
            override suspend fun prepare(request: TurnRequest) {
                task = async {
                    val result = workspace.submitTurn(request) { event ->
                        if (event == TurnStreamEvent.Ready) {
                            request.configuration?.branchTarget?.let { target ->
                                val graph = workspace.turnThread(request.scope.conversation.workspace, generation, target.reply.conversation)
                                if (graph.branchDraft(target, request.scope.conversation.conversation) == null) throw ProviderReadFailure(409)
                            }
                            request.configuration?.steering?.takeIf { it.streamProof != null }?.let { target ->
                                val thread = workspace.turnThread(request.scope.conversation.workspace, generation, target.conversation)
                                val live = streamTargetProvider(thread)
                                if (!thread.canSteer(target) && (live == null || live.conversation != target.conversation ||
                                        live.promptMessage != target.promptMessage || live.identity.turn != target.identity.turn ||
                                        live.identity.chime != target.identity.chime || live.identity.exchange != target.identity.exchange)) throw ProviderReadFailure(414)
                            }
                            mark("Bridge ready")
                            ready.complete(Unit)
                            permit.await()
                        } else observe(request, event)
                    }
                    if (!ready.isCompleted) {
                        end = result
                        mark("Preparation ended")
                        ready.completeExceptionally(ProviderReadFailure(when (result.reason) {
                            "question_changed" -> 412
                            "edit_changed" -> 413
                            "steer_changed" -> 414
                            "queue_changed" -> 418
                            else -> -2
                        }))
                    }
                    result
                }.also { stream ->
                    stream.invokeOnCompletion { failure ->
                        if (!ready.isCompleted) ready.completeExceptionally(failure ?: ProviderReadFailure(-2))
                    }
                }
                ready.await()
            }

            override suspend fun transmit(request: TurnRequest): TurnReceipt? {
                pending = storage { it.read(request.scope, request.operationId) }
                transmitting = true
                permit.complete(Unit)
                val result = try { requireNotNull(task).await() } finally { transmitting = false }
                end = result
                mark("Stream ended")
                if (!result.dispatched) return TurnReceipt.Rejected(request.operationId, request.scope, request.parentMessageId, "not_dispatched")
                if (result.reason !in setOf("done", "steer_acknowledged")) error = "The connection ended. Checking the saved response."
                return storage { it.read(request.scope, request.operationId).receipt }
            }

            override suspend fun reconcile(request: TurnRequest): TurnReceipt? = null
        }
        try {
            val result = SqliteTurnJournal(context, database).use { store ->
                ScopedTurnOutbox(request.scope, store, provider).send(request.operationId)
            }
            pending = result
            if (result.state == TurnState.REJECTED) {
                storage { it.finish(request.scope, request.operationId) }
                pending = null
                messages = emptyList()
                error = if (end?.issue == "temporary_options_changed") "Temporary Chat options changed. Review your selection before sending."
                    else if (end?.issue == "temporary_changed") "This temporary chat changed. Refresh it before sending."
                    else "ChatGPT couldn’t send this request. Your draft is still here."
                return@coroutineScope
            }
            for (attempt in 0..4) {
                if (readResponse(request)) return@coroutineScope
                delay(700)
            }
            error = if (steeringOnly) "Instruction acceptance is unconfirmed. Chud will check without sending it again."
                else "The reply is still pending. Check the response to continue."
        } finally {
            task?.cancel()
        }
    }

    private suspend fun observe(request: TurnRequest, event: TurnStreamEvent) {
        when (event) {
            TurnStreamEvent.Ready, TurnStreamEvent.Connected -> Unit
            is TurnStreamEvent.FeedState, is TurnStreamEvent.Handoff, is TurnStreamEvent.Changed -> Unit
            TurnStreamEvent.Dispatched -> {
                dispatchObserved = true
                mark("Dispatch observed")
            }
            is TurnStreamEvent.Input -> {
                requireConversation(request, event.conversation)
                storage { it.checkpointConversation(request.scope, request.operationId, event.conversation) }
                remoteConversation = event.conversation
                mark("Input acknowledgment")
                acknowledge(request)
                if (!steeringOnly && !inputVerified && snapshotJob?.isActive != true) snapshotJob = scope.launch {
                    for (attempt in 0..4) {
                        try {
                            val thread = workspace.turnThread(request.scope.conversation.workspace, generation, event.conversation)
                            if (pending?.request?.operationId != request.operationId || !current(request.scope.conversation.workspace, generation)) return@launch
                            if (matchesProject(request, thread) && thread.containsInput(request.operationId, request.parentMessageId, request.text)) {
                                inputVerified = true
                                val input = thread.visibleMessages().firstOrNull { it.sourceMessageId == request.operationId && it.authorRole == "user" } ?: return@launch
                                controls?.let { entry -> composer?.carryChoice(entry, ComposerAddress(entry.address.scope, thread.id, input.id)) }
                                // The stream owns its in-flight reply. An early graph can already
                                // contain a later result that this observer has not received yet.
                                val reading = thread.copy(selectedHead = input.id)
                                if (transmitting && pending?.request?.operationId == request.operationId && visible())
                                    workspace.displayTurn(request.scope.conversation.workspace, generation, reading, request.configuration?.projectId)
                                return@launch
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* The original stream and its final readback remain authoritative. */ }
                        delay(400)
                    }
                }
            }
            is TurnStreamEvent.Message -> {
                requireConversation(request, event.conversation)
                val message = event.message
                streamedTaskIdentities = streamedTaskIdentities.filterNot { it.first == message.sourceMessageId }.let { previous ->
                    val identity = message.remoteTurn
                    if (!message.isOptimistic && identity != null && identity.chime == 3 && identity.sameTask(identity))
                        (previous + (message.sourceMessageId to identity)).takeLast(8) else previous
                }
                messageUpdates++
                if (remoteConversation == null) {
                    storage { it.checkpointConversation(request.scope, request.operationId, event.conversation) }
                    remoteConversation = event.conversation
                }
                if (!event.message.isHidden || event.message.questionRequest != null || messages.any { it.id == event.message.id }) {
                    if (event.message.authorRole == "assistant" && event.message.blocks.isNotEmpty()) mark("First visible reply")
                    providerMessageIds = providerMessageIds + event.message.id
                    val index = messages.indexOfFirst { it.id == event.message.id }
                    messages = if (index < 0) messages + event.message else messages.toMutableList().apply { set(index, event.message) }
                }
            }
            is TurnStreamEvent.Writing -> {
                requireConversation(request, event.conversation)
                val observedGeneration = generation
                val before = messages
                val revised = withContext(Dispatchers.Default) { before.withWritingPatches(event.patches) }
                if (current(request.scope.conversation.workspace, observedGeneration) && messages === before) messages = revised
            }
            is TurnStreamEvent.Activity -> {
                requireConversation(request, event.conversation)
                val times = event.sourceMessageId?.let { activityTiming.receiveActivityTiming(it, event.timing) } ?: activityTiming
                val visibility = activitySuppression.receiveActivityVisibility(event.sourceMessageId, event.hidesActivity)
                if (event.updates.isEmpty() && activity.none { it.activity.sourceMessageId == event.sourceMessageId } &&
                    times === activityTiming && visibility === activitySuppression) return
                if (remoteConversation == null) {
                    storage { it.checkpointConversation(request.scope, request.operationId, event.conversation) }
                    remoteConversation = event.conversation
                }
                val elapsed = startedAt?.let { SystemClock.elapsedRealtime() - it }
                val previous = activity
                val previousRows = activityRows
                val (entries, rows, clock) = withContext(Dispatchers.Default) {
                    val entries = previous.receiveActivities(event.updates, elapsed, event.sourceMessageId)
                    val rows = if (visibility.isNotEmpty()) emptyList() else if (entries === previous && visibility === activitySuppression)
                        previousRows else entries.activityRows()
                    Triple(entries, rows, times.activityClock())
                }
                activity = entries
                activityRows = rows
                activityTiming = times
                activitySuppression = visibility
                activityClock = clock
                if (event.updates.isNotEmpty()) mark("First activity")
            }
            TurnStreamEvent.StopFailed -> error = "ChatGPT hasn’t confirmed the stop. Check the response."
        }
    }

    private fun requireConversation(request: TurnRequest, id: String) {
        check(request.configuration?.conversationId?.let { it == id } != false)
        check(remoteConversation?.let { it == id } != false)
    }

    private suspend fun acknowledge(request: TurnRequest) {
        val current = storage { it.read(request.scope, request.operationId) }
        if (current.state == TurnState.ACCEPTANCE_UNKNOWN) {
            pending = storage { it.settle(TurnReceipt.Accepted(request.operationId, request.scope, request.parentMessageId, request.operationId)) }
        }
        if (current.state == TurnState.ACCEPTANCE_UNKNOWN) {
            field?.let { if (it.text.toString().let { text -> if (request.configuration?.promptEdit == null) text else text.trim() } == request.text)
                it.setTextAndPlaceCursorAtEnd("") }
        }
        if (current.state == TurnState.ACCEPTANCE_UNKNOWN || current.state == TurnState.ACKNOWLEDGED) {
            controls?.let { entry ->
                composer?.removeSentFiles(entry, request.configuration?.files.orEmpty().mapNotNull(TurnFile::attachmentId))
            }
        }
    }

    fun checkResponse(allowTransmit: Boolean = true) {
        val request = pending?.request ?: return
        if (!allowTransmit && pending?.state == TurnState.READY) return
        if (request.configuration == null) {
            error = "This older request has no saved model configuration. Review its text in Transmission details."
            return
        }
        if (running) return
        val account = workspace.accountScope ?: return
        val generation = workspace.workspaceGeneration
        running = true
        error = null
        job = scope.launch {
            try {
                if (pending?.state == TurnState.READY) transmit(request)
                else if (!readResponse(request)) error = if (steeringOnly) "Instruction acceptance is still unconfirmed. It has not been sent again."
                    else "No completed response was found yet. This request will stay saved."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = if (failure is TemporaryChatUnconfirmed) TEMPORARY_UNCONFIRMED
                    else if (pending?.state == TurnState.READY) preparationError(failure)
                    else "Chud couldn’t check the saved response. Try checking again."
            } finally {
                if (current(account, generation)) running = false
            }
        }
    }

    private suspend fun readResponse(request: TurnRequest): Boolean {
        val account = request.scope.conversation.workspace
        val candidates = remoteConversation?.let { listOf(it) }
            ?: request.configuration?.conversationId?.let { listOf(it) }
        if (candidates != null) return reconcileThread(request, workspace.turnThread(account, generation, candidates.single()))
        var offset = 0
        do {
            val page = workspace.turnHistory(account, generation, offset)
            for (item in page.items) {
                if (reconcileThread(request, workspace.turnThread(account, generation, item.id))) return true
            }
            offset = page.nextOffset ?: return false
        } while (current(account, generation))
        return false
    }

    private suspend fun reconcileThread(request: TurnRequest, thread: ProviderThread): Boolean {
        if (request.configuration?.temporaryChat != null && thread.privacy.temporary != true) throw TemporaryChatUnconfirmed()
        if (!matchesProject(request, thread)) return false
        if (request.configuration?.steering != null) {
            val input = thread.confirmedInstruction(request) ?: return false
            inputVerified = true
            mark("Saved instruction verified")
            storage { it.checkpointConversation(request.scope, request.operationId, thread.id) }
            remoteConversation = thread.id
            acknowledge(request)
            pending = storage { it.verifyInputParent(request.scope, request.operationId, requireNotNull(input.parent)) }
            completed = pending
            storage { it.finish(request.scope, request.operationId, thread.savedInstructionProof(request)) }
            onInstructionAccepted(request, thread)
            pending = null
            error = null
            return true
        }
        if (request.configuration?.promptEdit?.let { !thread.retainsEditSource(it) || !thread.retainsEditedAttachments(it, request.operationId) } == true) return false
        if (!thread.containsInput(request.operationId, request.parentMessageId, request.text)) return false
        inputVerified = true
        mark("Saved input verified")
        storage { it.checkpointConversation(request.scope, request.operationId, thread.id) }
        remoteConversation = thread.id
        acknowledge(request)
        val steeringDatabase = "$database.steering"
        if (context.getDatabasePath(steeringDatabase).isFile) {
            val controls = withContext(Dispatchers.IO) { SqliteTurnJournal(context, steeringDatabase).use {
                it.confirmedInstructions(request.scope.conversation.workspace, thread.id)
            } }
            for (control in controls) noteInstruction(control, thread)
        }
        val head = thread.completedReplyHead(request.operationId, verifiedInstructions)
        val display = thread.copy(selectedHead = head ?: thread.selectedHead, heads = (listOfNotNull(head) + thread.heads).distinct())
        if (head != null) controls?.let { entry ->
            composer?.carryChoice(entry, ComposerAddress(entry.address.scope, thread.id, head))
        }
        if (visible()) workspace.displayTurn(request.scope.conversation.workspace, generation, display, request.configuration?.projectId)
        if (head == null) return false
        val prompt = display.visibleMessages(head).firstOrNull { it.sourceMessageId == request.operationId && it.authorRole == "user" }
        display.activityClocks(head)[prompt?.id]?.let { activityClock = it }
        completed = storage { it.read(request.scope, request.operationId) }
        storage { it.finish(request.scope, request.operationId) }
        completedMessageId = display.visibleMessages(head).lastOrNull()?.sourceMessageId
        mark("Saved reply verified")
        pending = null
        error = null
        stopping = false
        return true
    }

    private fun matchesProject(request: TurnRequest, thread: ProviderThread): Boolean {
        val config = request.configuration ?: return true
        config.branchTarget?.let { target ->
            if (thread.confirmsBranch(target, app.chud.core.BranchReceipt(thread.id, target.reply.node)) == null) return false
        }
        return config.conversationId != null && config.projectId == null || config.projectId == thread.projectId
    }

    fun noteInstruction(request: TurnRequest, thread: ProviderThread) {
        if (request.configuration?.steering == null) return
        noteInstruction(InstructionReference.Intent(request), thread)
    }

    private fun noteInstruction(reference: InstructionReference, thread: ProviderThread) {
        val original = pending?.request ?: return
        val target = reference.target
        if (reference.scope.conversation.workspace != original.scope.conversation.workspace || remoteConversation != thread.id ||
            !thread.inputBelongsToTurn(original.operationId, target.promptNode, verifiedInstructions)) return
        val input = reference.confirmed(thread) ?: return
        verifiedInstructions = verifiedInstructions + input.sourceMessageId
        providerMessageIds = providerMessageIds + input.sourceMessageId
        val index = messages.indexOfFirst { it.sourceMessageId == input.sourceMessageId }
        messages = if (index < 0) messages + input else messages.toMutableList().apply { set(index, input) }
    }

    fun currentStreamTarget(thread: ProviderThread): app.chud.core.TurnSteering? {
        val original = pending?.takeIf { it.state != TurnState.READY }?.request ?: return null
        if (steeringOnly || remoteConversation != thread.id || account?.let { current(it, generation) } != true) return null
        return streamedTaskIdentities.asReversed().firstNotNullOfOrNull { (source, identity) ->
            thread.steeringTargetFromStream(original.operationId, source, identity)
        }
    }

    fun visible(): Boolean {
        if (account?.let { current(it, generation) } != true || workspace.settingsPage != null || workspace.connectionOpen || workspace.projectsOpen) return false
        val address = address ?: return false
        return if (address.conversation == null) workspace.selected == null || workspace.selected?.id == remoteConversation
        else (workspace.selected?.id == address.conversation ||
            (pending?.request ?: completed?.request)?.configuration?.branchTarget != null && workspace.selected?.id == remoteConversation) && workspace.selected?.shared == false
    }

    fun stop() {
        if (steeringOnly || !transmitting || pending == null) return
        stopping = true
        workspace.stopTurn()
    }

    suspend fun conversationDeleted(account: String, id: String) {
        val matches = this.account == account && (remoteConversation == id || address?.conversation == id ||
            listOfNotNull(pending?.request, completed?.request).any { it.scope.conversation.conversation == id || it.configuration?.conversationId == id }
        )
        if (matches) {
            val sessionGeneration = generation
            job?.cancelAndJoin(); snapshotJob?.cancelAndJoin()
            if (this.account != account || generation != sessionGeneration) { storage { it.retireConversation(account, id) }; return }
            pending = null; completed = null; completedMessageId = null; remoteConversation = null; address = null
            messages = emptyList(); activity = emptyList(); activityRows = emptyList(); activityTiming = emptyMap(); activitySuppression = emptySet()
            activityClock = ActivityClock(); running = false; transmitting = false; stopping = false; error = null
            controls = null; field = null; queuedOwner = null
        }
        storage { it.retireConversation(account, id) }
    }

    fun openResponse() {
        remoteConversation?.let { workspace.followLink("https://chatgpt.com/c/$it") }
    }

    fun dismissError() { if (!occupied) error = null }
    fun dismissCompleted() {
        completed = null
        completedMessageId = null
        if (pending == null) {
            messages = emptyList(); activity = emptyList(); activityRows = emptyList()
            activityTiming = emptyMap(); activitySuppression = emptySet(); activityClock = ActivityClock()
        }
    }

    fun cancelUnsent() {
        val current = pending?.takeIf { it.state == TurnState.READY && !running } ?: return
        running = true
        job = scope.launch {
            try {
                storage { it.finish(current.request.scope, current.request.operationId) }
                pending = null
                messages = emptyList()
                error = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Chud couldn’t cancel the saved message. Try again."
            } finally { running = false }
        }
    }

    private fun current(account: String, generation: Long): Boolean =
        workspace.accountScope == account && workspace.workspaceGeneration == generation

    private fun mark(name: String) {
        val start = startedAt ?: return
        if (name !in timings) timings = timings + (name to (SystemClock.elapsedRealtime() - start))
    }

    private suspend fun <T> storage(action: (SqliteTurnJournal) -> T): T = withContext(Dispatchers.IO) {
        SqliteTurnJournal(context, database).use(action)
    }

    private fun inputPreview(request: TurnRequest): ConversationMessage {
        request.configuration?.promptEdit?.let { edit ->
            val original = org.json.JSONObject(edit.source).put("id", request.operationId)
            val packet = org.json.JSONObject().put("scope", request.scope.conversation.workspace)
                .put("payload", org.json.JSONObject().put("message", original))
            val source = app.chud.core.provider.ProviderResponse.parse(packet.toString()).streamMessage()
            return source.copy(parent = null, blocks = source.blocks.filter { it.image != null } + ConversationBlock("text", "", request.text),
                editablePrompt = null)
        }
        return ConversationMessage(
        request.operationId, request.operationId, null,
        listOf(ConversationBlock("text", "", request.text)), authorRole = "user",
        questionReplies = request.configuration?.questionReply?.answers.orEmpty(),
        attachments = request.configuration?.files.orEmpty().map { file ->
            app.chud.core.MessageAttachment(file.name, file.mime, null,
                app.chud.core.AttachmentReference(file.fileId, file.libraryId), "")
        },
    )
    }
}
