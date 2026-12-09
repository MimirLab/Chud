package app.chud.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.chud.core.provider.ProviderDot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

/** A visit-owned server view, never a queue or mutation authority. */
internal class DotSession(
    private val source: ConversationFeed, private val jobs: CoroutineScope,
    private val invalidate: (Int) -> Unit,
) {
    var isOpen by mutableStateOf(false)
        private set
    var snapshot by mutableStateOf<ProviderDot?>(null)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var account: String? = null
    private var generation = 0L
    private var serial = 0L
    private var request: Job? = null

    fun open(scope: String, workspaceGeneration: Long) {
        if (isOpen && account == scope && generation == workspaceGeneration) return
        close()
        account = scope
        generation = workspaceGeneration
        isOpen = true
    }

    fun pause() {
        serial++
        request?.cancel(); request = null
        refreshing = false
    }

    fun close() {
        pause()
        account = null
        snapshot = null
        error = null
        isOpen = false
    }

    fun refresh() {
        val scope = account ?: return
        if (!isOpen || refreshing) return
        val version = ++serial
        refreshing = true
        request = jobs.launch {
            try {
                val result = source.dot(scope)
                if (version != serial) return@launch
                if (result.scope != scope) throw ProviderReadFailure(409)
                snapshot = result
                error = null
            } catch (_: TimeoutCancellationException) {
                if (version == serial) error = "Dot is taking longer to respond. Try refreshing."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ProviderReadFailure) {
                if (version != serial) return@launch
                if (failure.code == 401 || failure.code == 409) { close(); invalidate(failure.code) }
                else {
                    if (failure.code == 403 || failure.code == 404 || failure.code == 412) snapshot = null
                    error = when (failure.code) {
                        403 -> "Dot access is unavailable in this workspace."
                        404 -> "No Dot was found in this workspace."
                        412 -> "Chud couldn’t verify this Dot’s workspace."
                        else -> "Chud couldn’t refresh your Dot."
                    }
                }
            } catch (_: Exception) {
                if (version == serial) error = "Chud couldn’t read this Dot response."
            } finally {
                if (version == serial) { refreshing = false; request = null }
            }
        }
    }
}
