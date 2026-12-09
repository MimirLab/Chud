package app.chud.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import app.chud.core.provider.ProviderSubagentSource
import app.chud.core.provider.ProviderSubagentSnapshot
import kotlinx.coroutines.*

/** A scoped, visit-only observation of the agent thread's latest turn. */
internal class SubagentSession(private val source: ConversationFeed, private val jobs: CoroutineScope,
    private val invalidate: (Int) -> Unit) {
    var target by mutableStateOf<ProviderSubagentSource?>(null)
        private set
    var title by mutableStateOf("Agent")
        private set
    var task by mutableStateOf<String?>(null)
        private set
    var snapshot by mutableStateOf<ProviderSubagentSnapshot?>(null)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var visit by mutableLongStateOf(0L)
        private set
    private var account: String? = null
    private var generation = 0L
    private var serial = 0L
    private var request: Job? = null

    fun open(scope: String, workspaceGeneration: Long, source: ProviderSubagentSource, label: String, assignment: String? = null) {
        close()
        account = scope; generation = workspaceGeneration; target = source; title = label; task = assignment
    }
    fun matches(scope: String?, workspaceGeneration: Long) = account == scope && generation == workspaceGeneration
    fun validate(expectedVisit: Long, scope: String?, workspaceGeneration: Long, expected: ProviderSubagentSource, selected: Boolean) {
        if (visit == expectedVisit && target == expected && (!matches(scope, workspaceGeneration) || !selected)) close()
    }
    fun pause() { serial++; request?.cancel(); request = null; refreshing = false }
    fun close() { visit++; pause(); account = null; target = null; snapshot = null; error = null; title = "Agent"; task = null }
    fun refresh() {
        val scope = account ?: return
        val selected = target ?: return
        if (refreshing) return
        val version = ++serial
        refreshing = true
        request = jobs.launch {
            try {
                val result = source.subagentTurns(scope, selected)
                if (serial != version) return@launch
                if (result.scope != scope) throw ProviderReadFailure(409)
                if (result.source != selected) throw ProviderReadFailure(412)
                snapshot = result; error = null
            } catch (_: TimeoutCancellationException) {
                if (serial == version) error = "Agent details are taking longer to respond. Try refreshing."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: ProviderReadFailure) {
                if (serial != version) return@launch
                if (failure.code in listOf(401, 409)) { close(); invalidate(failure.code) }
                else {
                    if (failure.code in listOf(403, 404, 412)) snapshot = null
                    error = when (failure.code) {
                        403, 404 -> "This agent thread isn’t available."
                        412 -> "This activity has changed. Open its current agent details."
                        else -> "Chud couldn’t refresh the agent thread."
                    }
                }
            } catch (_: Exception) {
                if (serial == version) error = "Chud couldn’t read this agent response."
            } finally { if (serial == version) { refreshing = false; request = null } }
        }
    }
}
