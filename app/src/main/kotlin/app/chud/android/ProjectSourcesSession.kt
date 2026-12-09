package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.ReplyActionTarget
import app.chud.core.provider.ProviderProjectSource
import java.util.UUID
import kotlinx.coroutines.*

/** Account-scoped display catalogue and separately journaled one-shot reply changes. */
internal class ProjectSourcesSession(private val workspace: NativeWorkspaceState, private val jobs: CoroutineScope,
                                     private val journal: ProjectSourceJournal) {
    private val catalog = mutableStateMapOf<String, List<ProviderProjectSource>>()
    private val refreshing = mutableStateMapOf<String, Boolean>()
    private val errors = mutableStateMapOf<String, String>()
    private val reads = mutableMapOf<String, Job>()
    private val serials = mutableMapOf<String, Long>()
    var pending by mutableStateOf<PendingProjectSource?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var checked by mutableStateOf(false); private set
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var action: Job? = null
    private var view: Pair<String, String?>? = null

    fun bind(scope: String?, sessionGeneration: Long) {
        if (scope == account && generation == sessionGeneration) return
        epoch++; action?.cancel(); reads.values.forEach { it.cancel() }
        account = scope; generation = sessionGeneration; view = null
        catalog.clear(); refreshing.clear(); errors.clear(); reads.clear(); serials.clear()
        pending = null; busy = false; error = null; checked = false
        if (scope != null) launch { pending = journal.read(scope)?.takeUnless { it.terminal } }
    }
    fun view(conversation: String?, head: String?) { view = conversation?.let { it to head } }
    fun items(project: String) = catalog[project]
    fun isRefreshing(project: String) = refreshing[project] == true
    fun error(project: String) = errors[project]
    fun pendingDescription(): String? {
        val saved = pending ?: return null
        val target = saved.intent.target
        val project = workspace.projects.firstOrNull { it.id == target.project }?.title ?: "project sources"
        val chat = workspace.thread?.takeIf { it.id == target.conversation }?.title
            ?: workspace.conversations.firstOrNull { it.id == target.conversation }?.title
        return (if (saved.intent.remove == null) "Save reply to $project" else "Remove saved reply from $project") +
            (chat?.let { " · $it" } ?: "")
    }
    fun selected(target: ReplyActionTarget) = target.project?.let { catalog[it] }?.filter { it.conversation == target.conversation && it.message == target.message }
    private fun canGrant(intent: ProjectSourceIntent) = workspace.canActOnReply(intent.scope, generation, intent.target) &&
        view == (intent.target.conversation to intent.target.head)

    fun refresh(project: String) {
        val current = account ?: return
        if (isRefreshing(project)) return
        val token = epoch; val number = (serials[project] ?: 0) + 1; serials[project] = number
        refreshing[project] = true; errors.remove(project)
        reads[project] = jobs.launch {
            try {
                val items = fetch(current, generation, project)
                currentCoroutineContext().ensureActive()
                if (token == epoch && serials[project] == number) catalog[project] = items
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (token == epoch && serials[project] == number) errors[project] = "Couldn’t update project sources." }
            finally { if (token == epoch && serials[project] == number) refreshing[project] = false }
        }
    }
    fun toggle(target: ReplyActionTarget) {
        val current = account ?: return
        if (pending != null || !target.source.canSave || !workspace.canActOnReply(current, generation, target)) return
        val matches = selected(target) ?: return
        if (matches.size > 1) { error = "This reply has multiple saved copies. Refresh project sources to review its current state."; return }
        val intent = ProjectSourceIntent(current, generation, UUID.randomUUID().toString(), target, matches.singleOrNull())
        launch { pending = journal.stage(intent); dispatch(intent) }
    }
    fun retryReady() { val saved = pending ?: return; if (saved.phase == ProjectSourcePhase.READY) launch { dispatch(saved.intent) } }
    private suspend fun dispatch(intent: ProjectSourceIntent) {
        if (!canGrant(intent)) throw ProviderReadFailure(409)
        val result = workspace.changeProjectSource(intent, generation) {
            if (!canGrant(intent)) false else journal.claim(intent) && canGrant(intent)
        }
        val received = journal.receipt(intent, result)
        pending = received.takeUnless { it.terminal }
        if (result.refused) error = when (result.code) {
            429 -> "This project has reached its saved-response limit. Remove a source before adding another."
            401, 403, 409 -> "The reply or project access changed. Refresh before trying again."
            else -> "ChatGPT declined this project-source change."
        } else checkSaved(received)
    }
    fun check() { val saved = pending ?: return; if (saved.phase == ProjectSourcePhase.UNKNOWN) launch { checkSaved(saved) } }
    private suspend fun checkSaved(saved: PendingProjectSource) {
        val intent = saved.intent; val target = intent.target; val project = requireNotNull(target.project)
        // A refresh that began before the mutation cannot overwrite its independent observation.
        serials[project] = (serials[project] ?: 0) + 1; reads[project]?.cancel(); refreshing[project] = false
        val fresh = fetch(intent.scope, generation, project)
        val graph = workspace.turnThread(intent.scope, generation, target.conversation)
        val observed = graph.replyActionTarget(target.node, target.head)
        val unchanged = observed?.project == project && observed.source.sameContent(target.source)
        catalog[project] = fresh; errors.remove(project); checked = true
        if (!unchanged) { error = "The original reply changed. Review the current sources before continuing."; return }
        val matching = fresh.filter { it.conversation == target.conversation && it.message == target.message }
        val added = if (saved.receipt != null) matching.singleOrNull { it.id == saved.receipt.id } else matching.singleOrNull()
        val complete = if (intent.remove != null) fresh.none { it.id == intent.remove.id } else added != null
        if (complete) { journal.confirm(intent, if (intent.remove == null) added else null); pending = null; error = null; checked = false }
        else error = "The change isn’t confirmed yet. Check sources again or keep their current state."
    }
    fun cancelReady() { val saved = pending ?: return; if (saved.phase == ProjectSourcePhase.READY) launch {
        journal.cancel(saved.intent); pending = null; error = null
    } }
    fun keepCurrent() { val saved = pending ?: return; if (saved.phase == ProjectSourcePhase.UNKNOWN && checked) launch {
        journal.reviewed(saved.intent); pending = null; error = null; checked = false
    } }
    fun dismissError() { if (!busy && pending == null) error = null }
    private suspend fun fetch(scope: String, generation: Long, project: String): List<ProviderProjectSource> {
        val rows = linkedMapOf<String, ProviderProjectSource>(); val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val page = workspace.projectSources(scope, generation, project, cursor)
            page.items.forEach { value ->
                val old = rows[value.id]; require(old == null || old.conversation == value.conversation && old.message == value.message)
                rows[value.id] = value
            }
            cursor = page.nextCursor
            require(cursor == null || seen.add(cursor!!))
        } while (cursor != null)
        return rows.values.toList()
    }
    private fun launch(block: suspend () -> Unit) {
        val current = account ?: return
        if (busy) return
        val token = epoch; busy = true; error = null; checked = false
        action = jobs.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token != epoch) return@launch
                val stored = try { journal.read(current)?.takeUnless { it.terminal } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { pending }
                currentCoroutineContext().ensureActive()
                if (token == epoch) {
                    pending = stored
                    error = if (stored?.phase == ProjectSourcePhase.UNKNOWN) "The project-source result is unknown. Check sources without sending again."
                        else "Couldn’t prepare this project-source change. The reply and draft are still here."
                }
            } finally { if (token == epoch) busy = false }
        }
    }
}
