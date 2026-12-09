package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.provider.*
import kotlinx.coroutines.CancellationException

/** One page and one historical body, owned by this open visit. No mutation authority. */
internal class WritingHistorySession(
    private val readPage: suspend (WritingLibraryTarget, String?) -> WritingLibraryHistory,
    private val readBody: suspend (WritingLibraryTarget, String?, WritingLibraryVersion) -> WritingLibraryHistorical,
) {
    var target by mutableStateOf<WritingLibraryTarget?>(null); private set
    var page by mutableStateOf<WritingLibraryHistory?>(null); private set
    var cursor by mutableStateOf<String?>(null); private set
    var selected by mutableStateOf<WritingLibraryVersion?>(null); private set
    var body by mutableStateOf<WritingLibraryHistorical?>(null); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var serial = 0L

    fun bind(value: WritingLibraryTarget?) {
        val old = target; target = value
        if (old?.copy(head = value?.head ?: old.head) == value) return
        serial++; page = null; body = null; selected = null; cursor = null; busy = false; error = null
    }

    suspend fun load(cursor: String? = this.cursor) {
        val source = target ?: return
        if (busy) return
        val request = ++serial
        this.cursor = cursor; page = null; selected = null; body = null; error = null; busy = true
        try {
            val result = readPage(source, cursor)
            if (request == serial) page = result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (request == serial) error = "Couldn’t load document versions. Try again." }
        finally { if (request == serial) busy = false }
    }

    suspend fun open(version: WritingLibraryVersion) {
        val source = target ?: return
        if (busy || page?.items?.none { it.version == version } != false) return
        val request = ++serial
        selected = version; body = null; error = null; busy = true
        try {
            val result = readBody(source, cursor, version)
            check(result.version == version)
            if (request == serial) body = result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (request == serial) {
                if (failure is ProviderReadFailure && failure.code in setOf(401, 403, 404, 409, 410, 423)) page = null
                error = if (failure is ProviderReadFailure && failure.code == 413) "This version is larger than Chud can open here."
                    else "Couldn’t open this version. Reload versions to check its availability."
            }
        } finally { if (request == serial) busy = false }
    }

    fun closeBody() { serial++; selected = null; body = null; busy = false; error = null }
    fun cancelPending() { serial++; busy = false }
}
