package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.provider.*
import kotlinx.coroutines.*

/** Last-known controls stay visible during independent refresh. Eight visit contexts and one disk snapshot. */
internal class ComposerToolDirectory(private val source: ConversationFeed, private val jobs: CoroutineScope) {
    var target by mutableStateOf<ComposerToolsTarget?>(null); private set
    var snapshot by mutableStateOf<ProviderComposerTools?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var owner: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var serial = 0L
    private var cacheSerial = 0L
    private var job: Job? = null
    private var cacheJob: Job? = null
    private val visits = linkedMapOf<ComposerToolsTarget, Pair<ProviderComposerTools, Long>>()

    fun bind(scope: String?, sessionGeneration: Long) {
        if (scope == owner && generation == sessionGeneration) return
        epoch++; serial++; job?.cancel(); cacheJob?.cancel()
        owner = scope; generation = sessionGeneration; visits.clear(); snapshot = null; error = null; busy = false; target = null
        val token = epoch
        val cacheRequest = ++cacheSerial
        if (scope != null) cacheJob = jobs.launch {
            val cached = try { source.cachedComposerTools(scope) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            if (token == epoch && cacheRequest == cacheSerial && cached != null) {
                if (cached.target !in visits) visits[cached.target] = cached to 0L
                while (visits.size > 8) visits.remove(visits.keys.first())
                if (target == cached.target && snapshot == null) snapshot = cached
            }
        }
    }
    fun select(value: ComposerToolsTarget?) {
        if (target == value) return
        serial++; job?.cancel(); busy = false; error = null; target = value
        snapshot = value?.let { visits[it]?.first }
        if (value != null && owner != null) refresh()
    }
    fun refresh(force: Boolean = false) {
        val expected = target ?: return; val scope = owner ?: return
        if (busy || !force && visits[expected]?.second?.let { System.currentTimeMillis() - it < 5 * 60_000 } == true) return
        val token = epoch; val request = ++serial
        busy = true; error = null
        job = jobs.launch {
            try {
                val result = source.composerTools(scope, expected)
                require(result.target == expected)
                if (token == epoch && request == serial && target == expected) {
                    visits.remove(expected); visits[expected] = result to System.currentTimeMillis()
                    while (visits.size > 8) visits.remove(visits.keys.first())
                    snapshot = result
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (token == epoch && request == serial) {
                    if (failure is ProviderReadFailure && failure.code in setOf(401, 403, 404, 409, 423)) {
                        cacheSerial++; visits.remove(expected); snapshot = null
                    }
                    error = "Couldn’t refresh tools. Try again."
                }
            } finally { if (token == epoch && request == serial) busy = false }
        }
    }
    fun dispose() { epoch++; serial++; job?.cancel(); cacheJob?.cancel(); busy = false; snapshot = null; visits.clear() }
}
