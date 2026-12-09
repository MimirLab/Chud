package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.provider.ProviderPlugin
import kotlinx.coroutines.*

/** Installed catalogue only; selection remains an independent draft preference. */
internal class PluginCatalog(
    private val source: ConversationFeed, private val jobs: CoroutineScope, private val invalidated: (Int) -> Unit,
) {
    var items by mutableStateOf<List<ProviderPlugin>?>(null); private set
    var refreshing by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var account: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var job: Job? = null

    fun bind(scope: String?, sessionGeneration: Long) {
        if (account == scope && generation == sessionGeneration) return
        epoch++; job?.cancel()
        account = scope; generation = sessionGeneration
        items = null; refreshing = false; error = null
    }
    fun refresh() {
        val current = account ?: return
        if (refreshing) return
        val token = epoch
        refreshing = true; error = null
        job = jobs.launch {
            try {
                val fresh = linkedMapOf<String, ProviderPlugin>()
                val consumed = mutableSetOf<String>()
                var cursor: String? = null
                do {
                    val page = source.plugins(current, cursor)
                    currentCoroutineContext().ensureActive()
                    if (token != epoch) return@launch
                    page.items.forEach { fresh.putIfAbsent(it.id, it) }
                    cursor = page.nextCursor
                    require(cursor == null || consumed.add(cursor!!)) { "Repeated plugin cursor" }
                } while (cursor != null)
                items = fresh.values.toList()
            } catch (_: TimeoutCancellationException) {
                if (token == epoch) error = "ChatGPT took too long to update plugins."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: ProviderReadFailure) {
                if (token != epoch) return@launch
                if (failure.code == 401 || failure.code == 409) invalidated(failure.code)
                else error = "Couldn’t update the installed plugins."
            } catch (_: Exception) {
                if (token == epoch) error = "Couldn’t read the installed plugin catalogue."
            } finally { if (token == epoch) refreshing = false }
        }
    }
}
