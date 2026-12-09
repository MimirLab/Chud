package app.chud.android

import android.content.Context
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.chud.core.*
import app.chud.core.provider.ProviderStreamStatus
import app.chud.core.provider.ProviderThread
import kotlinx.coroutines.*
import java.security.MessageDigest
import java.util.UUID

internal data class QueuedRecovery(val composer: ComposerSession, val origin: ComposerAddress)

/** Actual local jobs establish liveness. A persisted lease or its age cannot do that. */
private object QueueJobs {
    private val owners = mutableMapOf<String, () -> Boolean>()
    fun register(owner: String, live: () -> Boolean) { owners[owner] = live }
    fun live(owner: String): Boolean {
        val live = owners[owner]?.invoke() == true
        if (!live) owners.remove(owner)
        return live
    }
}

internal class QueuedPromptSession(
    private val context: Context, private val workspace: NativeWorkspaceState,
    private val turns: NativeTurnSession, private val jobs: CoroutineScope, private val database: String,
) {
    private val store = QueuedPromptStore(context, database)
    private val owner = UUID.randomUUID().toString()
    private var account: String? = null
    private var generation = -1L
    private var enqueueJob: Job? = null
    private var round = 0
    var items by mutableStateOf<List<QueuedHeader>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var enqueuing by mutableStateOf(false)
        private set
    var processing by mutableStateOf(false)
        private set
    var stopping by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set

    fun matchesScope(account: String?, generation: Long): Boolean = account != null && current(account, generation)
    fun activate(account: String?, generation: Long) { if (account != null && current(account, generation)) ready = true }

    suspend fun restore(account: String?, generation: Long): QueuedRecovery? {
        enqueueJob?.cancelAndJoin()
        this.account = account
        this.generation = generation
        items = emptyList(); error = null; enqueuing = false; processing = false; stopping = false; ready = false; round = 0
        if (account == null) return null
        return try {
            refresh()
            recoverAbandonedPreparations()
            val pending = io { SqliteTurnJournal(context, database).use { it.unfinished(account) } }
            val id = pending?.request?.configuration?.queuedDraftId ?: return null
            val item = io { store.inspect(account, account, id) } ?: error("Queued recovery is unavailable")
            check(item.bound == QueueDependency.Local(pending.request.scope, pending.request.operationId))
            val composer = snapshot(item.draft, allowConsumed = pending.state == TurnState.ACKNOWLEDGED)
            QueuedRecovery(composer, item.draft.origin)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Chud couldn’t restore the queue. Its messages remain saved."; null }
    }

    fun enqueue(entry: ComposerControlsState, field: TextFieldState, composer: ComposerSession, source: ComposerDraftStore,
                dependency: QueueDependency, project: String?, expectedGeneration: Long = generation) {
        val account = account ?: return
        val generation = generation
        if (!ready || expectedGeneration != generation || !current(account, generation) || enqueuing || stopping || !entry.loaded || entry.busy || field.text.isBlank() || entry.address.scope != account) return
        val text = field.text.toString()
        val files = entry.files.toList()
        val frozenContext = entry.context.copy(disabledPluginIds = entry.context.disabledPluginIds?.toList())
        val model = workspace.modelCatalogue?.activeModel(entry.choice)
        val preference = entry.choice?.effort ?: model?.defaultEffort
        val effort = model?.effort(preference)
        if (model == null || workspace.modelCatalogue?.let { it.allows(model.id) || it.defaultModel?.id == model.id } != true ||
            preference != null && effort?.available != true) {
            error = "Choose an available model and effort before queueing."
            return
        }
        val choice = ComposerModelChoice(model.id, model.title, effort?.id, effort?.label)
        val draft = QueuedDraft(UUID.randomUUID().toString(), text, entry.address, choice, model.workMode, project, files.map { it.queueFingerprint() }, tool = entry.tool)
        enqueuing = true; entry.busy = true; error = null
        enqueueJob = jobs.launch {
            var saved = false
            try {
                source.snapshotTo(entry.address, snapshotStore(draft), ComposerDraftSnapshot(choice, files, frozenContext, draft.tool), draft.snapshot)
                if (!current(account, generation)) return@launch
                io { store.enqueue(account, account, dependency, draft) }
                saved = true
                if (!current(account, generation)) return@launch
                if (field.text.contentEquals(text)) field.setTextAndPlaceCursorAtEnd("")
                composer.removeSentFiles(entry, files.map { it.id })
                refresh()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (current(account, generation)) {
                    // SQLite completion can itself fail. Read this exact identity before
                    // deciding whether enqueue failed or giving it another identity.
                    val receipt = runCatching { io { store.inspect(account, account, draft.id) } }.getOrNull()
                    saved = saved || receipt?.draft == draft
                    error = if (saved) "The message is queued. Chud couldn’t finish clearing its original draft."
                        else "Chud couldn’t save the queued message. Your draft and files are still here."
                    refreshSafely()
                }
            } finally {
                entry.busy = false
                if (current(account, generation)) enqueuing = false
            }
        }
    }

    suspend fun step() {
        val account = account ?: return
        val generation = generation
        if (!ready || !current(account, generation) || enqueuing || processing || stopping) return
        try {
            refresh()
            recoverAbandonedPreparations()
            val pending = turns.pending
            val queued = pending?.request?.configuration?.queuedDraftId
            if (turns.occupied) {
                if (queued == null || turns.running) return
                val item = items.firstOrNull { it.id == queued } ?: return
                if (pending.state != TurnState.READY) turns.checkResponse(allowTransmit = false)
                else if (item.chain.pause == null) {
                    if (turns.error != null) io { store.pauseIfUnpaused(item.chain, QueuePause.PREPARATION) }
                    else {
                        val resolved = resolve(item)
                        if (resolved is QueuedReplyResolution.Ready && resolved.conversation == pending.request.configuration?.conversationId &&
                            resolved.parent == pending.request.parentMessageId) turns.checkResponse()
                        else if (resolved is QueuedReplyResolution.Changed) io { store.pauseIfUnpaused(item.chain, QueuePause.CONTEXT) }
                    }
                }
                return
            }
            for (item in items.filter { it.phase == QueuedPhase.BOUND }) io { store.finishBound(account, account, item.id) }
            refresh()
            val heads = items.groupBy { it.chain.id }.values.map { chain -> chain.minBy { it.position } }
                .filter { it.phase == QueuedPhase.QUEUED && it.chain.pause == null }
            if (heads.isEmpty()) return
            val head = heads[Math.floorMod(round++, heads.size)]
            when (val resolved = resolve(head)) {
                is QueuedReplyResolution.Changed -> io { store.pauseIfUnpaused(head.chain, QueuePause.CONTEXT) }
                is QueuedReplyResolution.Waiting -> if (resolved.reason == QueuedReplyWait.FAILED)
                    io { store.pauseIfUnpaused(head.chain, QueuePause.CONTEXT) }
                is QueuedReplyResolution.Ready -> {
                    processing = true
                    val item = io { store.inspect(account, account, head.id) } ?: return
                    val composer = snapshot(item.draft)
                    val entry = composer.entry(item.draft.origin)
                    if (!current(account, generation)) return
                    QueueJobs.register(owner) { turns.hasQueueJob(owner) }
                    turns.send(entry, TextFieldState(item.draft.text), composer, queued = QueuedSendPlan(store, item, owner, resolved))
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current(account, generation)) error = "Chud couldn’t check the queue. Saved messages will wait." }
        finally { if (current(account, generation)) processing = false }
    }

    fun pause(chain: QueuedChain) = action(chain) { store.pause(chain, QueuePause.USER) }

    suspend fun conversationDeleted(scope: String, id: String) {
        if (account == scope) enqueueJob?.join()
        io { store.pauseConversation(scope, id) }
        if (account == scope) refresh()
    }

    fun resume(chain: QueuedChain) = action(chain) {
        if (stopping) store.pauseAll(chain.account, chain.workspace)
        store.pause(chain, null)
        withContext(Dispatchers.Main.immediate) {
            stopping = false
            val queued = turns.pending?.request?.configuration?.queuedDraftId
            if (queued != null && items.any { it.id == queued && it.chain.id == chain.id } && turns.pending?.state == TurnState.READY && !turns.running)
                turns.checkResponse()
        }
    }

    fun cancel(item: QueuedHeader) = action(item.chain) { store.cancel(item.chain.account, item.chain.workspace, item.id) }
    fun move(item: QueuedHeader, direction: Int) = action(item.chain) { store.move(item.chain.account, item.chain.workspace, item.id, direction) }
    fun stopResponse() {
        val account = account ?: return
        val generation = generation
        if (!current(account, generation) || stopping) return
        stopping = true
        jobs.launch {
            try {
                enqueueJob?.join()
                io { store.pauseAll(account, account) }
                if (current(account, generation)) { turns.stop(); stopping = false; refresh() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (current(account, generation)) {
                    turns.stop()
                    error = "The queue is held here because its pause could not be saved. Resume it explicitly to continue."
                }
            }
        }
    }

    suspend fun inspect(item: QueuedHeader): QueuedDraft? {
        check(current(item.chain.workspace, generation))
        return io { store.inspect(item.chain.account, item.chain.workspace, item.id)?.draft }
    }

    private suspend fun resolve(item: QueuedRecord): QueuedReplyResolution {
        val account = requireNotNull(account)
        val dependency = io { store.dependency(item) }
        return when (dependency) {
            is QueueDependency.Remote -> {
                val thread = workspace.turnThread(account, generation, dependency.anchor.conversation)
                thread.resolveQueuedReply(dependency.anchor, workspace.turnStreamStatus(account, generation, thread.id))
            }
            is QueueDependency.Local -> {
                val reference = io { SqliteTurnJournal(context, database).use { journal ->
                    val pending = journal.inspectFrozen(dependency.scope, dependency.operation)
                    Triple(pending, journal.finished(dependency.scope, dependency.operation), pending?.let {
                        journal.remoteConversation(dependency.scope, dependency.operation) ?: it.request.configuration?.conversationId
                    })
                } }
                val pending = reference.first ?: return QueuedReplyResolution.Changed(QueuedReplyChange.PROMPT)
                if (!reference.second) return QueuedReplyResolution.Waiting(QueuedReplyWait.RUNNING)
                if (pending.state != TurnState.ACKNOWLEDGED) return QueuedReplyResolution.Changed(QueuedReplyChange.PROMPT)
                val conversation = reference.third ?: return QueuedReplyResolution.Waiting(QueuedReplyWait.SAVING)
                val thread = workspace.turnThread(account, generation, conversation)
                val request = pending.request
                if (!thread.containsInput(request.operationId, request.parentMessageId, request.text))
                    return QueuedReplyResolution.Changed(QueuedReplyChange.PROMPT)
                val anchor = thread.queuedReplyAnchor(request.operationId) ?: return QueuedReplyResolution.Changed(QueuedReplyChange.BRANCH)
                val controls = io { SqliteTurnJournal(context, "$database.steering").use { it.confirmedInstructions(account, conversation) } }
                val verified = mutableSetOf<String>()
                for (control in controls) {
                    val target = control.configuration?.steering ?: continue
                    if (thread.inputBelongsToTurn(request.operationId, target.promptNode, verified))
                        thread.confirmedInstruction(control)?.let { verified.add(it.sourceMessageId) }
                }
                thread.resolveQueuedReply(anchor, workspace.turnStreamStatus(account, generation, conversation), verified)
            }
        }
    }

    private suspend fun recoverAbandonedPreparations() {
        for (header in items.filter { it.phase == QueuedPhase.PREPARING }) {
            val nonce = header.lease ?: error("Queued preparation has no identity")
            val owner = header.owner ?: error("Queued preparation has no owner")
            if (QueueJobs.live(owner)) continue
            val item = io { store.inspect(header.chain.account, header.chain.workspace, header.id) } ?: continue
            val destination = QueuedReplyResolution.Ready(requireNotNull(header.targetConversation), requireNotNull(header.targetParent))
            io { store.releasePreparation(QueueLease(item, nonce, owner, destination), null) }
        }
    }

    private suspend fun snapshot(draft: QueuedDraft, allowConsumed: Boolean = false): ComposerSession {
        val store = snapshotStore(draft)
        check(store.snapshotOwner(draft.origin) == draft.snapshot)
        val composer = ComposerSession(store)
        val entry = composer.entry(draft.origin)
        composer.load(entry)
        check(entry.loaded && entry.choice == draft.choice && entry.tool == draft.tool)
        val actual = entry.files.associateBy { it.id }
        check(actual.size == entry.files.size && actual.keys.all { key -> draft.files.any { it.id == key } })
        entry.files = draft.files.mapNotNull { expected ->
            actual[expected.id]?.also { check(it.queueFingerprint() == expected) } ?: run { check(allowConsumed); null }
        }
        return composer
    }

    private fun snapshotStore(draft: QueuedDraft): ComposerDraftStore {
        val account = MessageDigest.getInstance("SHA-256").digest(draft.origin.scope.toByteArray()).joinToString("") { "%02x".format(it) }
        return ComposerDraftStore(context, "$database-queued-composers/$account/${draft.snapshot}")
    }

    private fun action(chain: QueuedChain, operation: suspend () -> Any?) {
        val account = account ?: return
        val generation = generation
        if (chain.account != account || chain.workspace != account) return
        jobs.launch {
            try { if (current(account, generation)) { io { operation() }; refresh() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (current(account, generation)) error = "Chud couldn’t update the queue. Its saved state is unchanged." }
        }
    }

    private suspend fun refresh() {
        val account = account ?: return
        val generation = generation
        val values = io { store.list(account, account) }
        if (current(account, generation)) items = values
    }
    private suspend fun refreshSafely() { try { refresh() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { } }
    private fun current(account: String, generation: Long) = this.account == account && this.generation == generation &&
        workspace.accountScope == account && workspace.workspaceGeneration == generation
    private suspend fun <T> io(operation: suspend () -> T): T = withContext(Dispatchers.IO) { operation() }
}
