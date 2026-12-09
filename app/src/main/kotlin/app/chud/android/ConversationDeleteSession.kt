package app.chud.android

import androidx.compose.runtime.*
import java.util.UUID
import kotlinx.coroutines.*

/** One explicit deletion at a time. Restoration never grants a second provider mutation. */
internal class ConversationDeleteSession(
    private val workspace: NativeWorkspaceState,
    private val jobs: CoroutineScope,
    private val journal: ConversationDeleteJournal,
    private val cleanup: suspend (String, Long, String) -> Unit,
) {
    var pending by mutableStateOf<PendingConversationDelete?>(null); private set
    var target by mutableStateOf<ConversationDeleteTarget?>(null); private set
    var dialog by mutableStateOf(false); private set
    var ready by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var filesAvailable by mutableStateOf<Boolean?>(null); private set
    var deleteFiles by mutableStateOf(true); private set
    var stillPresent by mutableStateOf(false); private set
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var job: Job? = null

    fun bind(scope: String?, sessionGeneration: Long) {
        if (account == scope && generation == sessionGeneration) return
        epoch++; job?.cancel(); account = scope; generation = sessionGeneration
        pending = null; target = null; dialog = false; ready = false; busy = false; error = null; filesAvailable = null; stillPresent = false
        if (scope != null) restore()
    }
    private fun current() = account != null && account == workspace.accountScope && generation == workspace.workspaceGeneration
    private fun active(value: ConversationDeleteTarget) = current() && dialog && target == value && workspace.canDelete(value)

    fun restore() = launch {
        pending = journal.read(requireNotNull(account)); ready = true
        pending?.takeIf { it.phase == ConversationDeletePhase.DELETED }?.let { finish(it.intent) }
    }

    fun open(value: ConversationDeleteTarget) {
        if (!ready || busy || !current() || !workspace.canDelete(value)) return
        val old = pending
        if (old != null && old.intent.id != value.id) { error = "Check the unfinished chat deletion first."; return }
        target = value; dialog = true; filesAvailable = null; deleteFiles = old?.intent?.deleteFiles ?: deleteFiles; stillPresent = false; error = null
        if (old?.phase == ConversationDeletePhase.UNKNOWN) return
        loadOptions()
    }
    fun reopen() { pending?.intent?.let { open(ConversationDeleteTarget(it.scope, generation, it.id, null)) } }
    fun close() { dialog = false; stillPresent = false }
    fun chooseFiles(value: Boolean) { if (!busy && filesAvailable == true) deleteFiles = value }
    fun loadOptions() {
        val value = target ?: return
        launch {
            val available = workspace.conversationDeleteOptions(value.scope, value.generation)
            if (active(value)) { filesAvailable = available; if (!available) deleteFiles = false }
        }
    }
    val canDelete get() = target?.let(::active) == true && ready && !busy && filesAvailable != null &&
        (pending == null || pending?.phase == ConversationDeletePhase.READY || stillPresent)

    fun delete() {
        if (!canDelete) return
        val value = requireNotNull(target)
        val old = pending
        val intent = ConversationDeleteIntent(value.scope, generation, UUID.randomUUID().toString(), value.id, deleteFiles)
        launch {
            check(active(value))
            if (old != null) check(journal.clear(old.intent, expectedPhase = old.phase))
            pending = journal.stage(intent); stillPresent = false
            when (workspace.deleteConversation(intent, generation) {
                if (!active(value)) false else journal.claim(intent).also { claimed ->
                    if (claimed) pending = PendingConversationDelete(intent, ConversationDeletePhase.UNKNOWN)
                } && active(value)
            }) {
                ConversationDeleteOutcome.DELETED -> {
                    journal.confirm(intent); pending = PendingConversationDelete(intent, ConversationDeletePhase.DELETED)
                    finish(intent)
                }
                ConversationDeleteOutcome.REFUSED -> {
                    check(journal.clear(intent)); pending = null
                    filesAvailable = null
                    error = "ChatGPT declined this deletion. Prepare again and review your access and file choice."
                }
                ConversationDeleteOutcome.UNKNOWN -> error = "Deletion isn’t confirmed. Check its status before trying again."
            }
        }
    }
    fun check() {
        val saved = pending ?: return
        launch {
            if (saved.phase == ConversationDeletePhase.DELETED) { finish(saved.intent); return@launch }
            when (workspace.conversationDeletion(saved.intent.scope, generation, saved.intent.id)) {
                ConversationDeletionState.DELETED -> {
                    // This proves the chat is deleted, not the final disposition of each associated file.
                    journal.confirm(saved.intent); pending = saved.copy(phase = ConversationDeletePhase.DELETED)
                    finish(saved.intent)
                }
                ConversationDeletionState.PRESENT -> {
                    stillPresent = true
                    filesAvailable = workspace.conversationDeleteOptions(saved.intent.scope, generation)
                    if (filesAvailable != true) deleteFiles = false
                    error = "The chat is still present. Review the file choice before selecting Delete chat again."
                }
            }
        }
    }
    private suspend fun finish(intent: ConversationDeleteIntent) {
        check(current())
        cleanup(intent.scope, generation, intent.id)
        check(current() && journal.clear(intent))
        pending = null; target = null; dialog = false; error = null; stillPresent = false
    }
    fun cancelUnsent() {
        val saved = pending?.takeIf { it.phase == ConversationDeletePhase.READY } ?: return
        launch { if (journal.clear(saved.intent, onlyReady = true)) { pending = null; dialog = false; target = null } else pending = journal.read(saved.intent.scope) }
    }
    fun dispose() { epoch++; job?.cancel(); busy = false; dialog = false }
    private fun launch(block: suspend () -> Unit) {
        if (!current() || busy) return
        val token = epoch
        val scope = requireNotNull(account)
        busy = true; error = null
        job = jobs.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == epoch && current()) {
                    try { pending = journal.read(scope) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { ready = false }
                    error = when {
                        !ready -> "Couldn’t read the saved deletion. Try loading it again."
                        pending?.phase == ConversationDeletePhase.DELETED -> "The chat is deleted. Chud still needs to finish local cleanup."
                        pending?.phase == ConversationDeletePhase.UNKNOWN -> "Deletion needs checking. It won’t be sent again automatically."
                        else -> "Couldn’t prepare this deletion. Try again."
                    }
                }
            } finally { if (token == epoch) busy = false }
        }
    }
}
