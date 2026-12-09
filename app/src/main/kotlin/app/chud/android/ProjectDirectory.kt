package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.provider.*
import kotlinx.coroutines.*

internal data class ProjectSnapshot<T>(
    val items: List<T> = emptyList(), val nextCursor: String? = null,
    val pages: Int = 0, val consumedCursors: Set<String> = emptySet(),
) { val loaded get() = pages > 0 }

internal class ProjectListing<T> {
    var snapshot by mutableStateOf(ProjectSnapshot<T>()); internal set
    var refreshing by mutableStateOf(false); internal set
    var error by mutableStateOf<String?>(null); internal set
    internal var job: Job? = null
    internal var serial = 0L
}

internal data class ProjectAvailability(val details: ProviderProjectDetails? = null, val code: Int? = null, val refreshing: Boolean = false) {
    val unavailable get() = code in setOf(401, 403, 404, 409, 423)
}

/** One scoped source for the drawer and project workspace, independent of reader requests. */
internal class ProjectDirectory(
    private val source: ConversationFeed, private val jobs: CoroutineScope,
    private val cache: ProjectCache? = null,
    private val allowsConversation: (String, String) -> Boolean = { _, _ -> true }, private val invalidated: (Int) -> Unit,
) {
    val projects = ProjectListing<ProviderProject>()
    private val children = mutableStateMapOf<String, ProjectListing<ProviderConversation>>()
    private val detailStates = mutableStateMapOf<String, ProjectAvailability>()
    private val detailJobs = mutableMapOf<String, Job>()
    var expandedId by mutableStateOf<String?>(null)
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var hydrate: Job? = null
    private var writer: Job? = null

    fun chats(id: String) = children.getOrPut(id) { ProjectListing() }

    fun bind(scope: String?, sessionGeneration: Long) {
        if (account == scope && generation == sessionGeneration) return
        epoch++
        hydrate?.cancel(); writer?.cancel(); projects.job?.cancel()
        children.values.forEach { it.job?.cancel() }
        detailJobs.values.forEach { it.cancel() }; detailJobs.clear(); detailStates.clear()
        account = scope; generation = sessionGeneration
        projects.snapshot = ProjectSnapshot(); projects.refreshing = false; projects.error = null
        children.clear(); expandedId = null
        if (scope == null || cache == null) return
        val token = epoch
        hydrate = jobs.launch {
            val saved = try { cache.load(scope) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null } ?: return@launch
            if (token != epoch) return@launch
            if (!projects.snapshot.loaded) projects.snapshot = saved.projects
            saved.chats.forEach { (id, page) -> chats(id).let { if (!it.snapshot.loaded) it.snapshot = page.copy(items = page.items.filter { allowsConversation(scope, it.id) }) } }
            saved.details.forEach { (id, details) ->
                val current = detailStates[id] ?: ProjectAvailability()
                if (current.details == null && current.code == null) detailStates[id] = current.copy(details = details)
            }
        }
    }

    fun availability(id: String) = detailStates[id] ?: ProjectAvailability()

    fun refreshDetails(id: String, force: Boolean = false) {
        val current = account ?: return
        val previous = availability(id)
        if (detailJobs[id]?.isActive == true || !force && (previous.details != null || previous.code != null)) return
        val token = epoch
        detailStates[id] = previous.copy(refreshing = true)
        detailJobs[id] = jobs.launch {
            try {
                hydrate?.join()
                val details = source.projectDetails(current, id)
                currentCoroutineContext().ensureActive()
                if (token != epoch) return@launch
                require(details.project.id == id)
                detailStates[id] = ProjectAvailability(details)
                persist()
            } catch (_: TimeoutCancellationException) {
                if (token == epoch) detailStates[id] = availability(id).copy(code = 0, refreshing = false)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: ProviderReadFailure) {
                if (token != epoch) return@launch
                if (failure.code == 401 || failure.code == 409) invalidated(failure.code)
                else detailStates[id] = availability(id).copy(code = failure.code, refreshing = false)
            } catch (_: Exception) {
                if (token == epoch) detailStates[id] = availability(id).copy(code = -2, refreshing = false)
            }
        }
    }

    fun refreshProjects() = refresh(projects, { it.id }, Int.MAX_VALUE) { scope, cursor -> source.projects(scope, cursor) }
    fun refreshChats(project: String) {
        val entry = chats(project)
        refresh(entry, { it.id }, entry.snapshot.pages.coerceAtLeast(1)) { scope, cursor -> source.projectThreads(project, scope, cursor).let { it.copy(items = it.items.filter { chat -> allowsConversation(scope, chat.id) }) } }
    }
    fun moreProjects() = more(projects, { it.id }) { scope, cursor -> source.projects(scope, cursor) }
    fun moreChats(project: String) = more(chats(project), { it.id }) { scope, cursor -> source.projectThreads(project, scope, cursor).let { it.copy(items = it.items.filter { chat -> allowsConversation(scope, chat.id) }) } }

    suspend fun forgetConversation(scope: String, sessionGeneration: Long, id: String) {
        check(account == scope && generation == sessionGeneration)
        val token = epoch
        hydrate?.join()
        check(token == epoch)
        writer?.cancelAndJoin()
        check(token == epoch)
        cache?.invalidate(scope)
        check(token == epoch)
        updateConversation(id, null)
        writer?.join()
        check(token == epoch)
    }

    fun recordCreated(details: ProviderProjectDetails) {
        // A list read started before creation must not erase the confirmed resource.
        projects.serial++; projects.job?.cancel(); projects.refreshing = false
        if (projects.snapshot.loaded) projects.snapshot = projects.snapshot.copy(
            items = (listOf(details.project) + projects.snapshot.items).distinctBy { it.id })
        detailStates[details.project.id] = ProjectAvailability(details)
        persist()
        refreshProjects()
    }

    fun recordConversation(project: String, value: ProviderConversation) {
        if (account?.let { allowsConversation(it, value.id) } != true) return
        val entry = chats(project)
        entry.serial++; entry.job?.cancel(); entry.refreshing = false
        if (entry.snapshot.loaded) entry.snapshot = entry.snapshot.copy(items = (listOf(value) + entry.snapshot.items).distinctBy { it.id })
        persist(); refreshChats(project)
    }

    fun updateConversation(id: String, observation: ProviderConversation?) {
        children.values.forEach { entry ->
            entry.serial++; entry.job?.cancel(); entry.refreshing = false
            entry.snapshot = entry.snapshot.copy(items = entry.snapshot.items.mapNotNull { if (it.id == id) observation else it })
        }
        persist()
    }

    private fun <T> refresh(entry: ProjectListing<T>, key: (T) -> String, pageCount: Int, fetch: suspend (String, String?) -> ProviderCursorPage<T>) {
        startRead(entry) { scope, current ->
            val retained = entry.snapshot.loaded
            var fresh = ProjectSnapshot<T>()
            do {
                fresh = append(fresh, fetch(scope, fresh.nextCursor), key)
                currentCoroutineContext().ensureActive()
                if (!current()) return@startRead
                // Do not make a cached tail disappear while rebuilding its pagination chain.
                if (!retained) { entry.snapshot = fresh; persist() }
            } while (fresh.nextCursor != null && fresh.pages < pageCount)
            entry.snapshot = fresh
            persist()
        }
    }

    private fun <T> more(entry: ProjectListing<T>, key: (T) -> String, fetch: suspend (String, String?) -> ProviderCursorPage<T>) {
        if (entry.snapshot.nextCursor == null) return
        startRead(entry) { scope, current ->
            val original = entry.snapshot
            val fresh = append(original, fetch(scope, original.nextCursor), key)
            currentCoroutineContext().ensureActive()
            if (!current()) return@startRead
            entry.snapshot = fresh; persist()
        }
    }

    private fun <T> append(previous: ProjectSnapshot<T>, page: ProviderCursorPage<T>, key: (T) -> String): ProjectSnapshot<T> {
        val consumed = previous.consumedCursors + listOfNotNull(previous.nextCursor)
        require(page.nextCursor == null || page.nextCursor !in consumed) { "Repeated project cursor" }
        return ProjectSnapshot((previous.items + page.items).distinctBy(key), page.nextCursor, previous.pages + 1, consumed)
    }

    private fun <T> startRead(entry: ProjectListing<T>, read: suspend (String, () -> Boolean) -> Unit) {
        val current = account ?: return
        if (entry.refreshing) return
        val token = epoch
        val serial = ++entry.serial
        val valid = { token == epoch && serial == entry.serial }
        entry.refreshing = true; entry.error = null
        entry.job = jobs.launch {
            try {
                hydrate?.join()
                if (valid()) read(current, valid)
            }
            catch (_: TimeoutCancellationException) {
                if (valid()) entry.error = "ChatGPT took too long to update this list."
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: ProviderReadFailure) {
                if (!valid()) return@launch
                if (failure.code == 401 || failure.code == 409) invalidated(failure.code)
                else entry.error = "Couldn’t update this list. Your last results are still available."
            } catch (_: Exception) {
                if (valid()) entry.error = "Couldn’t update this list. Your last results are still available."
            } finally { if (valid()) entry.refreshing = false }
        }
    }

    private fun persist() {
        val current = account ?: return
        if (cache == null) return
        val saved = CachedProjects(projects.snapshot, children.mapValues { it.value.snapshot }.filterValues { it.loaded },
            detailStates.mapNotNull { (id, state) -> state.details?.let { id to it } }.toMap())
        writer?.cancel()
        writer = jobs.launch { cache.save(current, saved) }
    }
}
