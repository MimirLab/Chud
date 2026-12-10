package app.chud.android

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.*
import app.chud.core.*
import app.chud.core.provider.*
import java.util.UUID
import kotlinx.coroutines.*

/** Retry is a variant command. Its local operation ID must never masquerade as a submitted user input. */
internal class RegenerationSession(private val context: Context, private val workspace: NativeWorkspaceState,
    private val jobs: CoroutineScope, private val database: String = "reply-regenerations.db", private val canStart: () -> Boolean = { true }) {
    var pending by mutableStateOf<PendingTurn?>(null); private set
    var completed by mutableStateOf<PendingTurn?>(null); private set
    var completedHead by mutableStateOf<String?>(null); private set
    var published by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var ready by mutableStateOf(false); private set
    var checked by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var messages by mutableStateOf<List<ConversationMessage>>(emptyList()); private set
    var activityRows by mutableStateOf<List<ActivityRow>>(emptyList()); private set
    var activityClock by mutableStateOf(ActivityClock()); private set
    private var activity = emptyList<ActivityEntry>()
    private var timing = emptyMap<String, ActivityTiming>()
    private var hiddenActivity = emptySet<String>()
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var job: Job? = null
    private var view: Pair<String, String?>? = null
    private var observedMessages = emptySet<String>()
    val occupied: Boolean get() = busy || pending != null
    val description: String? get() = pending?.request?.configuration?.let { config ->
        val model = workspace.modelCatalogue?.models?.firstOrNull { it.id == config.model }
        listOfNotNull(model?.title ?: config.model, model?.effort(config.effort)?.label ?: config.effort).joinToString(" · ")
    }
    fun bind(scope: String?, sessionGeneration: Long) {
        if (account == scope && generation == sessionGeneration) return
        epoch++; job?.cancel(); account = scope; generation = sessionGeneration; view = null
        pending = null; completed = null; completedHead = null; published = false; busy = false; ready = false; checked = false; error = null
        messages = emptyList(); observedMessages = emptySet(); activity = emptyList(); activityRows = emptyList(); timing = emptyMap(); hiddenActivity = emptySet(); activityClock = ActivityClock()
        if (scope != null) restore()
    }
    fun restore() { val scope = account ?: return; if (!busy && !ready) launch {
        val restored = disk { journal -> journal.unfinished(scope)?.let { value ->
            require(value.request.configuration?.regeneration != null); journal.activate(value.request.scope)
            if (value.state == TurnState.REJECTED) { journal.finish(value.request.scope, value.request.operationId); null } else value
        } }
        observedMessages = restored?.let { value -> disk { it.observedRegenerationMessages(value.request).toSet() } } ?: emptySet()
        pending = restored; ready = true
        // An acknowledged result can settle from its captured identities without another variant.
        if (restored?.state == TurnState.ACKNOWLEDGED) verify(restored.request)
    } }
    fun view(conversation: String?, head: String?) { view = conversation?.let { it to head } }
    fun visible(): Boolean {
        val request = pending?.request ?: completed?.request ?: return false
        val target = request.configuration?.regeneration ?: return false
        return current(request) && workspace.canActOnReply(requireNotNull(account), generation, target.source.reply) &&
            view == (target.source.reply.conversation to target.source.reply.head)
    }
    private fun current(request: TurnRequest) = account == request.scope.conversation.workspace && account == workspace.accountScope && generation == workspace.workspaceGeneration
    private fun active(request: TurnRequest): Boolean = current(request) && canStart() &&
        request.configuration?.regeneration?.source?.reply?.let { workspace.canActOnReply(requireNotNull(account), generation, it) && view == (it.conversation to it.head) } == true

    fun retry(target: RegenerationTarget, choice: ComposerModelChoice?) {
        val scope = account ?: return
        if (!ready || occupied || !canStart() || !workspace.canActOnReply(scope, generation, target.source.reply) ||
            view != (target.source.reply.conversation to target.source.reply.head)) return
        completed = null; completedHead = null; published = false
        launch {
            workspace.modelsForReplyDetails(scope, generation)
            val catalogue = requireNotNull(workspace.modelCatalogue)
            val graph = workspace.turnThread(scope, generation, target.source.reply.conversation)
            require(graph.canRegenerate(target))
            val work = graph.origin in setOf("tpp", "flora")
            val eligible = catalogue.models.filter { it.workMode == work && (catalogue.allows(it.id) || catalogue.defaultModel?.id == it.id) }
            val reported = listOfNotNull(target.generation?.resolvedModel, target.generation?.reportedModel)
            val model = reported.firstNotNullOfOrNull { id -> eligible.firstOrNull { it.id == id } }
                ?: catalogue.activeModel(choice)?.takeIf { it in eligible } ?: eligible.firstOrNull() ?: throw ProviderReadFailure(415)
            val effort = model.effort(target.generation?.thinkingEffort)?.takeIf { it.available }
                ?: if (work) model.effort(model.defaultEffort)?.takeIf { it.available } else null
            val request = TurnRequest(UUID.randomUUID().toString(), TurnScope(ConversationKey(scope, scope, target.source.reply.conversation), generation),
                target.promptMessage, "", TurnConfiguration(model.id, effort?.id, model.workMode, target.source.reply.conversation,
                    target.source.reply.project, regeneration = target))
            if (!active(request)) throw ProviderReadFailure(409)
            disk { it.activate(request.scope); it.stage(request) }.also { pending = it }
            messages = emptyList(); observedMessages = emptySet(); activity = emptyList(); activityRows = emptyList()
            timing = emptyMap(); hiddenActivity = emptySet(); activityClock = ActivityClock()
            dispatch(request)
        }
    }
    fun retryReady() { val value = pending ?: return; if (value.state == TurnState.READY && ready && !busy) launch { dispatch(value.request) } }
    private suspend fun dispatch(request: TurnRequest) = coroutineScope {
        val target = requireNotNull(request.configuration?.regeneration)
        if (!active(request)) throw ProviderReadFailure(409)
        val prepared = CompletableDeferred<Unit>(); val permission = CompletableDeferred<Unit>()
        var stream: Deferred<TurnStreamEnd>? = null
        val provider = object : TurnProvider {
            override suspend fun prepare(request: TurnRequest) {
                stream = async {
                    val result = workspace.regenerate(request, generation) { event ->
                        if (event == TurnStreamEvent.Ready) {
                            if (!active(request)) throw ProviderReadFailure(409)
                            val fresh = workspace.turnThread(request.scope.conversation.workspace, generation, target.source.reply.conversation)
                            if (!fresh.canRegenerate(target)) throw ProviderReadFailure(409)
                            prepared.complete(Unit); permission.await()
                            if (!active(request)) throw ProviderReadFailure(409)
                        } else observe(request, event)
                    }
                    if (!prepared.isCompleted) prepared.completeExceptionally(ProviderReadFailure(if (result.issue == "regeneration_changed") 409 else result.status))
                    result
                }
                prepared.await()
            }
            override suspend fun transmit(request: TurnRequest): TurnReceipt? {
                permission.complete(Unit)
                val result = requireNotNull(stream).await()
                return if (!result.dispatched) TurnReceipt.Rejected(request.operationId, request.scope, request.parentMessageId, "not_dispatched") else null
            }
            override suspend fun reconcile(request: TurnRequest): TurnReceipt? = null
        }
        val journal = SqliteTurnJournal(context, database)
        try {
            ScopedTurnOutbox(request.scope, journal, provider).send(request.operationId)
            pending = disk { it.read(request.scope, request.operationId) }
            if (pending?.state == TurnState.REJECTED) {
                disk { it.finish(request.scope, request.operationId) }; pending = null
                error = "ChatGPT didn’t start this retry. The original reply and draft are still here."
            } else verify(request)
        } finally { stream?.cancel(); journal.close() }
    }
    private suspend fun observe(request: TurnRequest, event: TurnStreamEvent) {
        val target = requireNotNull(request.configuration?.regeneration)
        when (event) {
            is TurnStreamEvent.Message -> {
                require(event.conversation == target.source.reply.conversation)
                val message = event.message
                if (message.sourceMessageId in target.existingMessages || message.authorRole == "user" || message.isOptimistic) return
                if (message.sourceMessageId !in observedMessages) {
                    pending = disk { it.observeRegeneration(request, message.sourceMessageId) }
                    observedMessages = observedMessages + message.sourceMessageId
                }
                messages = messages.filterNot { it.sourceMessageId == message.sourceMessageId } + message
            }
            is TurnStreamEvent.Writing -> {
                require(event.conversation == target.source.reply.conversation)
                val observedGeneration = generation
                val before = messages
                val revised = withContext(Dispatchers.Default) { before.withWritingPatches(event.patches) }
                if (current(request) && generation == observedGeneration && messages === before) messages = revised
            }
            is TurnStreamEvent.Activity -> {
                require(event.conversation == target.source.reply.conversation)
                if (event.sourceMessageId in target.existingMessages) return
                hiddenActivity = hiddenActivity.receiveActivityVisibility(event.sourceMessageId, event.hidesActivity)
                activity = activity.receiveActivities(event.updates, SystemClock.elapsedRealtime(), event.sourceMessageId)
                activityRows = activity.filterNot { it.activity.sourceMessageId in hiddenActivity }.activityRows()
                timing = event.sourceMessageId?.let { timing.receiveActivityTiming(it, event.timing) } ?: timing
                activityClock = timing.activityClock()
            }
            TurnStreamEvent.StopFailed -> error = "ChatGPT hasn’t confirmed the stop. Check the new answer."
            else -> Unit
        }
    }
    fun check() { val value = pending ?: return; if (!busy && value.state != TurnState.READY) launch { verify(value.request) } }
    fun review() { val value = pending ?: return; if (!busy && value.state != TurnState.READY) launch {
        val location = workspace.branchOpenLocation(); val selectedView = view
        val graph = workspace.turnThread(value.request.scope.conversation.workspace, generation, value.request.scope.conversation.conversation)
        if (location != workspace.branchOpenLocation() || selectedView != view) throw ProviderReadFailure(409)
        workspace.displayTurn(value.request.scope.conversation.workspace, generation, graph, graph.projectId)
        checked = true
    } }
    private suspend fun verify(request: TurnRequest) {
        val target = requireNotNull(request.configuration?.regeneration)
        val saved = disk { it.read(request.scope, request.operationId) }
        val receipt = saved.receipt as? TurnReceipt.Accepted
        val graph = workspace.turnThread(request.scope.conversation.workspace, generation, target.source.reply.conversation)
        val observed = disk { it.observedRegenerationMessages(request) }
        val head = receipt?.let { graph.regeneratedReplyHead(target, observed) }
        if (head == null) { error = if (receipt == null) "Retry’s result is unknown. Review the current answers without sending again."
            else "The new answer isn’t confirmed yet. Check it again."; return }
        disk { it.finish(request.scope, request.operationId) }
        completed = saved; completedHead = head; published = visible()
        if (published) workspace.displayTurn(request.scope.conversation.workspace, generation, graph.copy(selectedHead = head), target.source.reply.project)
        pending = null; error = null
    }
    fun stop() { if (busy && pending?.state != TurnState.READY) account?.let { workspace.stopRegeneration(it, generation) } }
    suspend fun conversationDeleted(scope: String, id: String) {
        if (account == scope && listOfNotNull(pending, completed).any { it.request.configuration?.conversationId == id }) {
            val sessionGeneration = generation
            epoch++; job?.cancelAndJoin()
            if (account != scope || generation != sessionGeneration) { disk { it.retireConversation(scope, id) }; return }
            pending = null; completed = null; completedHead = null; messages = emptyList(); activityRows = emptyList()
            busy = false; checked = false; error = null
        }
        disk { it.retireConversation(scope, id) }
    }
    fun cancelReady() { val saved = pending ?: return; if (!busy && saved.state == TurnState.READY) launch {
        disk { it.finish(saved.request.scope, saved.request.operationId) }; pending = null
    } }
    fun reviewCurrent() { val saved = pending ?: return; if (!busy && checked) launch {
        // This closes local recovery after explicit review. It does not claim acceptance or create a receipt.
        disk { it.finish(saved.request.scope, saved.request.operationId) }; pending = null; error = null; messages = emptyList()
    } }
    fun openOriginal() { val target = pending?.request?.configuration?.regeneration ?: return
        if (pending?.request?.let(::current) == true) workspace.openRegenerationOriginal(target)
    }
    fun dismissError() { if (!busy && pending == null) error = null }
    private fun launch(block: suspend () -> Unit) {
        val scope = account ?: return
        if (busy) return
        val token = epoch; busy = true; error = null; checked = false
        job = jobs.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token != epoch) return@launch
                val stored = try { disk { it.unfinished(scope)?.takeIf { value -> value.request.configuration?.regeneration != null } } }
                    catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { pending }
                if (token == epoch) { pending = stored; error = if (stored?.state == TurnState.READY) "Couldn’t prepare this retry. Refresh the original reply before trying again."
                    else if (stored != null) "Retry needs checking. The original draft is unchanged."
                    else "Couldn’t retry this reply. Check the model and connection." }
            } finally { if (token == epoch) busy = false }
        }
    }
    private suspend fun <T> disk(block: (SqliteTurnJournal) -> T): T = withContext(Dispatchers.IO) {
        SqliteTurnJournal(context, database).use { block(it) }
    }
}
