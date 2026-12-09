package app.chud.android

import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange
import app.chud.core.provider.WritingLibraryVersion
import app.chud.core.provider.WritingSaveBase
import app.chud.core.provider.writingBodyDigest

/** One visit's independent editor. Remote refresh and Save acknowledgment never replace later typing. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal class WritingEditorState {
    val field = TextFieldState()
    var active by mutableStateOf(false); private set
    var preview by mutableStateOf(false); private set
    var base by mutableStateOf<String?>(null); private set
    var version by mutableStateOf<WritingLibraryVersion?>(null); private set
    var remoteChanged by mutableStateOf(false); private set
    private var lastObserved: Pair<String?, WritingLibraryVersion?>? = null
    private var awaitingHydration: Pair<String?, WritingLibraryVersion?>? = null
    val dirty get() = active && field.text.toString() != base

    fun open(body: String, currentVersion: WritingLibraryVersion?) {
        check(!active)
        replace(body); base = body; version = currentVersion
        active = true; preview = false; remoteChanged = false
        lastObserved = body to currentVersion; awaitingHydration = null
    }

    fun observe(body: String?, currentVersion: WritingLibraryVersion?) {
        if (!active) return
        val observed = body to currentVersion
        lastObserved = observed
        if (awaitingHydration == observed) return
        awaitingHydration = null
        if (body == base) version = currentVersion
        remoteChanged = body == null || body != base || currentVersion != version
    }

    fun saved(submitted: String, savedVersion: WritingLibraryVersion?) {
        check(active)
        base = submitted; version = savedVersion; remoteChanged = false
        awaitingHydration = lastObserved?.takeIf { it.first != submitted || it.second != savedVersion }
    }

    fun reload(body: String, currentVersion: WritingLibraryVersion?) {
        check(active)
        replace(body); base = body; version = currentVersion; remoteChanged = false
        lastObserved = body to currentVersion; awaitingHydration = null
    }

    fun close() { active = false; preview = false; base = null; version = null; replace(""); remoteChanged = false; lastObserved = null; awaitingHydration = null }
    fun togglePreview() { preview = !preview }
    fun saveBase() = WritingSaveBase(writingBodyDigest(requireNotNull(base)), version)

    private fun replace(body: String) {
        field.edit { replace(0, length, body); selection = TextRange(0) }
        field.undoState.clearHistory()
    }

    /** Public edit() on the pinned Compose version records a separate undo step. */
    fun inline(marker: String) {
        field.edit {
            val start = selection.min; val end = selection.max
            val before = asCharSequence().toString()
            val stars = before.take(start).takeLastWhile { it == '*' }.length
            val unmark = (marker != "*" || stars % 2 == 1) && start >= marker.length && end + marker.length <= length &&
                before.substring(start - marker.length, start) == marker && before.substring(end, end + marker.length) == marker
            if (unmark) {
                delete(end, end + marker.length); delete(start - marker.length, start)
                selection = TextRange(start - marker.length, end - marker.length)
            } else {
                insert(end, marker); insert(start, marker)
                selection = TextRange(start + marker.length, end + marker.length)
            }
        }
    }

    fun lines(prefix: String) {
        field.edit {
            val text = asCharSequence().toString()
            val start = text.lastIndexOf('\n', (selection.min - 1).coerceAtLeast(-1)) + 1
            // A selection ending at the next line's start does not include that line.
            val last = if (selection.max > selection.min && text.getOrNull(selection.max - 1) == '\n') selection.max - 1 else selection.max
            val end = text.indexOf('\n', last).takeIf { it >= 0 } ?: length
            val source = text.substring(start, end).split('\n')
            val remove = source.all { it.startsWith(prefix) }
            val replacement = source.joinToString("\n") { if (remove) it.removePrefix(prefix) else prefix + it }
            replace(start, end, replacement)
            selection = TextRange(start, start + replacement.length)
        }
    }
}
