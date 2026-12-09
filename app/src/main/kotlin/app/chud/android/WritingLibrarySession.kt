package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.provider.*
import kotlinx.coroutines.CancellationException

/** Reading cache identity is the document binding; request freshness still uses the complete target. */
internal fun WritingLibraryTarget?.sameLibraryBinding(other: WritingLibraryTarget?): Boolean = this === other ||
    this != null && other != null && conversation == other.conversation && node == other.node && message == other.message &&
        key == other.key && library == other.library

/** One selected document's visit state. No body cache or file inventory survives the visit. */
internal class WritingLibrarySession<T : WritingLibraryText>(
    private val read: suspend (WritingLibraryTarget, WritingLibraryVersion?) -> T,
) {
    var target by mutableStateOf<WritingLibraryTarget?>(null); private set
    var observation by mutableStateOf<T?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var epoch = 0L
    private var serial = 0L

    fun bind(value: WritingLibraryTarget?) {
        val old = target
        target = value
        if (old?.copy(head = value?.head ?: old.head) == value) return
        epoch++; serial++
        if (!old.sameLibraryBinding(value)) observation = null
        error = null; busy = false
    }

    suspend fun refresh() {
        val source = target ?: return
        if (busy) return
        val generation = epoch
        val request = ++serial
        val previous = observation
        busy = true; error = null
        try {
            val result = read(source, previous?.version)
            if (generation != epoch || request != serial) return
            if (result.content != null) observation = result
            else check(previous?.version == result.version) { "Unqualified unchanged document" }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (generation != epoch || request != serial) return
            if (failure is ProviderReadFailure && failure.code in setOf(401, 403, 404, 409, 410, 423)) observation = null
            error = if (failure is ProviderReadFailure && failure.code == 413) "This document is larger than Chud can open here."
                else if (observation != null) "Couldn’t refresh the document. Showing the last loaded version."
                else "Couldn’t load the current document. Try again."
        } finally { if (generation == epoch && request == serial) busy = false }
    }
}
