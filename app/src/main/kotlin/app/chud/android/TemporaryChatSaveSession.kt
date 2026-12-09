package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.ChatGptLink
import app.chud.core.TemporaryChatSaveTarget
import app.chud.core.provider.ProviderThread
import java.util.UUID
import kotlinx.coroutines.*

/** Restoration can inspect a known receipt; it never repeats an uncertain Save POST. */
internal class TemporaryChatSaveSession(
    private val workspace: NativeWorkspaceState,
    private val jobs: CoroutineScope,
    private val journal: TemporaryChatSaveJournal,
    private val idle: () -> Boolean,
) {
    var pending by mutableStateOf<PendingTemporaryChatSave?>(null); private set
    var target by mutableStateOf<TemporaryChatSaveTarget?>(null); private set
    var dialog by mutableStateOf(false); private set
    var ready by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var job: Job? = null
    private var reader: Pair<String, String?>? = null

    fun bind(scope: String?, sessionGeneration: Long) {
        if (scope == account && sessionGeneration == generation) return
        epoch++; job?.cancel(); account = scope; generation = sessionGeneration
        pending = null; target = null; dialog = false; ready = false; busy = false; error = null; reader = null
        if (scope != null) restore()
    }
    private fun current() = account != null && account == workspace.accountScope && generation == workspace.workspaceGeneration
    private fun active(value: TemporaryChatSaveTarget) = current() && dialog && target == value &&
        reader == (value.conversation to value.head) && workspace.selected?.id == value.conversation &&
        workspace.selected?.shared == false && workspace.thread?.temporarySaveTarget(value.head) == value && idle()
    fun view(conversation: String?, head: String?) {
        reader = conversation?.let { it to head }
        if (target?.let { reader != (it.conversation to it.head) } == true) dialog = false
    }
    fun restore() = launch {
        pending = journal.read(requireNotNull(account))?.takeUnless { it.terminal }; ready = true
    }
    fun open(value: TemporaryChatSaveTarget) {
        if (!ready || busy || !current()) return
        val old = pending
        if (old != null && old.intent.target != value) { error = "Review the unfinished chat save first."; return }
        target = value; dialog = true; error = null
        if (old == null && !active(value)) { target = null; dialog = false }
    }
    fun reopen() {
        if (!ready || busy || !current()) return
        pending?.let { target = it.intent.target; dialog = true; error = null }
    }
    fun close() { dialog = false }
    val canSave get() = ready && !busy && target?.let(::active) == true &&
        (pending == null || pending?.phase == TemporaryChatSavePhase.READY)

    fun save() {
        if (!canSave) return
        val value = requireNotNull(target)
        launch {
            val fresh = workspace.turnThread(requireNotNull(account), generation, value.conversation)
            if (!active(value) || fresh.temporarySaveTarget(value.head) != value) throw ProviderReadFailure(412)
            val intent = pending?.intent ?: TemporaryChatSaveIntent(requireNotNull(account), UUID.randomUUID().toString(), value)
            pending = journal.stage(intent)
            val result = workspace.saveTemporaryChat(intent, generation) {
                active(value) && journal.claim(intent).also { if (it) pending = PendingTemporaryChatSave(intent, TemporaryChatSavePhase.UNKNOWN) } && active(value)
            }
            // The returned identity is recoverable before any graph read, UI navigation or independent qualification.
            val saved = withContext(NonCancellable) { journal.receipt(intent, result) }
            currentCoroutineContext().ensureActive()
            pending = saved.takeUnless { it.terminal }
            when (saved.phase) {
                TemporaryChatSavePhase.RECEIPT -> verify(saved)
                TemporaryChatSavePhase.REFUSED -> error = "ChatGPT declined this save. Refresh the temporary chat before trying again."
                else -> error = "The save result is unknown. Check history before starting another save."
            }
        }
    }
    private suspend fun verify(value: PendingTemporaryChatSave): ProviderThread {
        val id = requireNotNull(value.conversation)
        val thread = workspace.turnThread(value.intent.scope, generation, id)
        val head = thread.takeIf { it.id == id }?.confirmsTemporarySave(value.intent.target) ?: throw ProviderReadFailure(412)
        currentCoroutineContext().ensureActive()
        check(current())
        pending = journal.confirm(value.intent, head)
        return thread.copy(selectedHead = head)
    }
    fun check() {
        val value = pending ?: return
        launch {
            if (value.phase in setOf(TemporaryChatSavePhase.RECEIPT, TemporaryChatSavePhase.CONFIRMED)) verify(value)
            else if (value.phase == TemporaryChatSavePhase.UNKNOWN) {
                // A still-present source does not rule out a separately saved destination.
                workspace.turnThread(value.intent.scope, generation, value.intent.target.conversation)
                error = "No saved-chat identity was received. Review history; Chud won’t send this save again automatically."
            }
        }
    }
    fun openSaved() {
        val value = pending?.takeIf { it.phase == TemporaryChatSavePhase.CONFIRMED } ?: return
        launch {
            val id = requireNotNull(value.conversation)
            val thread = workspace.turnThread(value.intent.scope, generation, id)
            check(thread.id == id)
            check(current())
            // Normal same-chat link navigation preserves its reader snapshot. Publish this fresh
            // authorized observation first so an in-place conversion also updates privacy immediately.
            workspace.updateFollowingThread(value.intent.scope, generation, thread)
            // Confirmation proves the saved prefix. Opening its known identity uses the normal native
            // reader even if the chat subsequently grows, changes branch or is archived elsewhere.
            workspace.followDestination(ChatGptLink.Conversation(id, value.head))
            journal.resolve(value.intent); pending = null; target = null; dialog = false
        }
    }
    fun cancelUnsent() {
        val value = pending?.takeIf { it.phase == TemporaryChatSavePhase.READY } ?: return
        launch { journal.cancelReady(value.intent); pending = null; target = null; dialog = false }
    }
    fun reviewReturnedChat() {
        val value = pending?.takeIf { it.phase == TemporaryChatSavePhase.RECEIPT } ?: return
        if (!current() || busy) return
        val id = requireNotNull(value.conversation)
        val same = workspace.selected?.id == id && workspace.selected?.shared == false
        dialog = false
        workspace.followDestination(ChatGptLink.Conversation(id, null))
        if (same) workspace.reloadThread()
    }
    fun finishReview() {
        val value = pending?.takeIf { it.phase in setOf(TemporaryChatSavePhase.UNKNOWN, TemporaryChatSavePhase.RECEIPT) } ?: return
        launch { journal.finishReview(value.intent, value.phase); pending = null; target = null; dialog = false }
    }
    fun dismissError() { if (!busy) error = null }
    fun dispose() { epoch++; job?.cancel(); busy = false; dialog = false }
    private fun launch(action: suspend () -> Unit) {
        if (!current() || busy) return
        val token = epoch; val owner = requireNotNull(account)
        busy = true; error = null
        job = jobs.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == epoch && current()) {
                    try { pending = journal.read(owner)?.takeUnless { it.terminal } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { ready = false }
                    error = when (pending?.phase) {
                        TemporaryChatSavePhase.UNKNOWN -> "The save result needs checking. It won’t be sent again automatically."
                        TemporaryChatSavePhase.RECEIPT, TemporaryChatSavePhase.CONFIRMED -> "A saved-chat identity was received. Check the saved chat to continue."
                        else -> "Couldn’t prepare this save. Refresh the temporary chat and wait for its reply to finish."
                    }
                }
            } finally { if (token == epoch) busy = false }
        }
    }
}
