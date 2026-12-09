package app.chud.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.chud.core.provider.ProviderSharedLink
import app.chud.core.provider.SharedLinkRemovalState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Removal is explicit; restored or uncertain operations can only be checked until reviewed. */
internal class SharedLinkRemovalSession(
    private val workspace: NativeWorkspaceState,
    private val jobs: CoroutineScope,
    private val journal: SharedLinkRemovalJournal,
    private val removed: (String) -> Unit,
) {
    var pending by mutableStateOf<PendingSharedLinkRemoval?>(null); private set
    var selected by mutableStateOf<ProviderSharedLink?>(null); private set
    var dialog by mutableStateOf(false); private set
    var ready by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var stillShared by mutableStateOf(false); private set
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var job: Job? = null

    fun bind(scope: String?, sessionGeneration: Long) {
        if (account == scope && generation == sessionGeneration) return
        epoch++; job?.cancel(); account = scope; generation = sessionGeneration
        pending = null; selected = null; dialog = false; ready = false; busy = false; error = null; stillShared = false
        if (scope != null) restore()
    }

    fun restore() { if (current()) launch { pending = journal.read(requireNotNull(account)); ready = true } }
    private fun current() = account != null && account == workspace.accountScope && generation == workspace.workspaceGeneration
    private fun active(link: ProviderSharedLink) = dialog && current() && selected?.id == link.id && selected?.workspaceLink == link.workspaceLink

    fun open(link: ProviderSharedLink) {
        if (!current() || !ready || busy || pending?.intent?.id?.let { it != link.id } == true) return
        selected = link; dialog = true; stillShared = false; error = null
    }

    fun reopen() {
        val saved = pending ?: return
        open(ProviderSharedLink(saved.intent.id, null, null, saved.intent.workspaceLink))
    }

    fun close() { dialog = false; stillShared = false }
    val canRemove get() = ready && !busy && selected?.let(::active) == true &&
        (pending == null || pending?.phase == SharedLinkRemovalPhase.READY || stillShared)

    fun remove() {
        if (!canRemove) return
        val link = selected ?: return
        val previous = pending
        val intent = SharedLinkRemovalIntent(requireNotNull(account), generation, UUID.randomUUID().toString(), link.id, link.workspaceLink)
        launch {
            require(active(link))
            if (previous != null) check(journal.clear(previous.intent, onlyReady = previous.phase == SharedLinkRemovalPhase.READY))
            pending = journal.stage(intent)
            stillShared = false
            val result = try {
                workspace.removeSharedLink(intent, generation) {
                    if (!active(link)) false else {
                        val claimed = journal.claim(intent)
                        if (claimed) pending = PendingSharedLinkRemoval(intent, SharedLinkRemovalPhase.UNKNOWN)
                        claimed && active(link)
                    }
                }
            } catch (failure: ProviderReadFailure) {
                if (failure.code != 404) throw failure
                verify(intent)
                return@launch
            }
            if (result.refused) {
                check(journal.clear(intent))
                pending = null
                error = "ChatGPT declined this removal. Check your connection and access before trying again."
            } else verify(intent)
        }
    }

    fun check() {
        val intent = pending?.intent ?: return
        stillShared = false
        launch { verify(intent) }
    }

    private suspend fun verify(intent: SharedLinkRemovalIntent) {
        val observation = workspace.sharedLinkRemoval(intent.scope, generation, intent.id, intent.workspaceLink)
        when (observation) {
            SharedLinkRemovalState.REMOVED -> {
                check(journal.clear(intent))
                pending = null; dialog = false; selected = null; stillShared = false; error = null
                removed(intent.id)
            }
            SharedLinkRemovalState.SHARED -> {
                stillShared = true
                error = "The link is still shared. You can choose Remove link again."
            }
            SharedLinkRemovalState.UNCONFIRMED -> {
                stillShared = false
                error = "Removal isn’t confirmed yet. Check again before making another change."
            }
        }
    }

    fun cancelUnsent() {
        val saved = pending ?: return
        if (saved.phase != SharedLinkRemovalPhase.READY) return
        launch {
            if (journal.clear(saved.intent, onlyReady = true)) { pending = null; dialog = false; selected = null }
            else pending = journal.read(saved.intent.scope)
        }
    }

    fun dispose() { epoch++; job?.cancel(); dialog = false; busy = false }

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
                    error = if (!ready) "Couldn’t read saved removal state. Try loading it again."
                        else if (pending?.phase == SharedLinkRemovalPhase.UNKNOWN) "Removal needs checking. It won’t be sent again automatically."
                        else "Couldn’t remove this link. Check its status or try again."
                }
            } finally { if (token == epoch) busy = false }
        }
    }
}
