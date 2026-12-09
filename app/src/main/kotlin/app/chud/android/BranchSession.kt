package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.BranchTarget
import app.chud.core.provider.ProviderThread
import java.util.UUID
import kotlinx.coroutines.*

/** Branch preparation is effect-free. Only an explicit prompt creates the provider conversation. */
internal data class NativeBranchDraft(val scope: String, val generation: Long, val id: String, val target: BranchTarget,
                                      val graph: ProviderThread, val choice: ComposerModelChoice?)
internal class BranchSession(private val workspace: NativeWorkspaceState, private val jobs: CoroutineScope) {
    var draft by mutableStateOf<NativeBranchDraft?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var job: Job? = null
    private var composer: ComposerSession? = null
    private var view: Pair<String, String?>? = null
    val isOpen: Boolean get() = draft?.id?.let { workspace.selected?.id == it } == true
    fun bind(scope: String?, sessionGeneration: Long, session: ComposerSession) {
        if (account == scope && generation == sessionGeneration && composer === session) return
        epoch++; job?.cancel(); account = scope; generation = sessionGeneration; composer = session
        draft = null; busy = false; error = null; view = null
    }
    fun view(conversation: String?, head: String?) { view = conversation?.let { it to head } }
    fun create(target: BranchTarget, choice: ComposerModelChoice?) {
        val current = account ?: return
        if (busy || draft != null || !workspace.canActOnReply(current, generation, target.reply) ||
            view != (target.reply.conversation to target.reply.head)) return
        launch {
            val graph = workspace.turnThread(current, generation, target.reply.conversation)
            val id = UUID.randomUUID().toString()
            val copy = graph.branchDraft(target, id) ?: throw ProviderReadFailure(409)
            draft = NativeBranchDraft(current, generation, id, target, copy, choice)
            if (workspace.canActOnReply(current, generation, target.reply) && view == (target.reply.conversation to target.reply.head)) openDraft()
        }
    }
    fun open() { if (draft != null) launch { openDraft() } }
    private suspend fun openDraft() {
        val value = draft ?: return
        val location = workspace.branchOpenLocation(); val selectedView = view
        val session = requireNotNull(composer); val entry = session.entry(ComposerAddress(value.scope, value.id, value.target.reply.node))
        withTimeout(10_000) { while (entry.busy) delay(10) }
        session.load(entry)
        check(entry.loaded)
        if (entry.choice == null && value.choice != null) check(session.choose(entry, value.choice))
        if (location == workspace.branchOpenLocation() && selectedView == view) workspace.openBranchDraft(value)
    }
    fun discard() { if (!busy) { workspace.discardBranchDraft(draft?.id); draft = null; error = null } }
    fun saved(id: String) { if (draft?.id == id) draft = null }
    fun dismissError() { if (!busy) error = null }
    private fun launch(block: suspend () -> Unit) {
        if (busy) return
        val token = epoch; busy = true; error = null
        job = jobs.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (token == epoch) error = "Couldn’t prepare this branch. Refresh the selected reply and try again." }
            finally { if (token == epoch) busy = false }
        }
    }
}
