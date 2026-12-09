package app.chud.android

import androidx.compose.runtime.*
import java.util.UUID
import kotlinx.coroutines.*

/** A separate one-action journal; restoring the dialog never dispatches a request. */
internal class NewProjectSession(private val workspace: NativeWorkspaceState, private val jobs: CoroutineScope,
                                  private val journal: ProjectCreateJournal) {
    var pending by mutableStateOf<PendingProjectCreate?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var job: Job? = null
    fun bind(scope: String?, sessionGeneration: Long) {
        if (account == scope && generation == sessionGeneration) return
        epoch++; job?.cancel(); account = scope; generation = sessionGeneration
        pending = null; busy = false; error = null
        if (scope != null) launch { val saved = journal.read(scope); currentCoroutineContext().ensureActive(); pending = saved?.takeUnless { it.terminal } }
    }
    fun create(name: String, workMode: Boolean) {
        val scope = account ?: return
        if (pending != null || name.trim().length !in 1..50) return
        val intent = ProjectCreateIntent(scope, generation, UUID.randomUUID().toString(), name.trim(), workMode)
        launch {
            pending = journal.stage(intent)
            dispatch(intent)
        }
    }
    fun continueReady() { val value = pending ?: return; if (value.phase == ProjectCreatePhase.READY) launch { dispatch(value.intent) } }
    private suspend fun dispatch(intent: ProjectCreateIntent) {
        val result = workspace.createProject(intent, generation) { journal.claim(intent) }
        currentCoroutineContext().ensureActive()
        // Checkpoint the identity before any independent read or selection, including an uncertain readback.
        val received = journal.receipt(intent, result)
        pending = received.takeUnless { it.terminal }
        if (received.phase == ProjectCreatePhase.REFUSED) error = "ChatGPT couldn’t create this project. Check the name and try again."
        else if (received.phase == ProjectCreatePhase.RECEIPT) verify(received)
    }
    fun check() { val value = pending ?: return; launch {
        if (value.phase in setOf(ProjectCreatePhase.RECEIPT, ProjectCreatePhase.CONFIRMED)) verify(value)
        else if (value.phase == ProjectCreatePhase.UNKNOWN) workspace.projectDirectory.refreshProjects()
    } }
    private suspend fun verify(value: PendingProjectCreate) {
        val id = requireNotNull(value.project).id
        val details = workspace.projectDetails(value.intent.scope, generation, id)
        pending = journal.confirm(value.intent, details.project)
        workspace.projectDirectory.recordCreated(details)
    }
    suspend fun resolve(value: PendingProjectCreate) {
        if (value != pending || value.phase != ProjectCreatePhase.CONFIRMED) return
        journal.resolve(value.intent); pending = null; error = null
    }
    fun cancelReady() { val value = pending ?: return; if (value.phase == ProjectCreatePhase.READY) launch {
        journal.cancelReady(value.intent); pending = null
    } }
    fun reviewedUnknown() { val value = pending ?: return; if (value.phase == ProjectCreatePhase.UNKNOWN) launch {
        journal.reviewedUnknown(value.intent); pending = null
    } }
    private fun launch(block: suspend () -> Unit) {
        if (busy) return
        val token = epoch; val current = account ?: return
        busy = true; error = null
        job = jobs.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (token == epoch) {
                    // A timeout may follow a successful POST. Reload durable state, never downgrade it to READY.
                    val restored = try { journal.read(current)?.takeUnless { it.terminal } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { pending }
                    currentCoroutineContext().ensureActive()
                    if (token != epoch) return@launch
                    pending = restored
                    error = when (pending?.phase) {
                        ProjectCreatePhase.UNKNOWN -> "The creation result is unknown. Check projects before starting another."
                        ProjectCreatePhase.RECEIPT, ProjectCreatePhase.CONFIRMED -> "The project was created. Check its current availability to continue."
                        else -> "Couldn’t prepare project creation. Your draft is still here."
                    }
                }
            } finally { if (token == epoch) busy = false }
        }
    }
}
