package app.chud.android

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chud.core.provider.ProviderCursorPage
import app.chud.core.provider.ProviderHistoryMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay

internal const val HISTORY_QUERY_LIMIT = 512

@Composable
internal fun rememberHistorySearch(workspace: NativeWorkspaceState, entered: String, visible: Boolean): HistorySearch {
    val account = workspace.accountScope
    val generation = workspace.workspaceGeneration
    val query = entered.trim()
    val search = remember(account, generation, workspace.conversationRevision, query) {
        HistorySearch(query.length > HISTORY_QUERY_LIMIT)
    }
    LaunchedEffect(search, search.pending, visible) {
        if (visible && account != null && query.isNotEmpty() && search.pending != null) {
            search.load { cursor -> workspace.searchChats(account, generation, query, cursor) }
        }
    }
    return search
}

internal class HistorySearch(tooLong: Boolean) {
    data class PageRequest(val cursor: String?, val debounce: Boolean = false)
    var pending by mutableStateOf(if (tooLong) null else PageRequest(null, debounce = true))
        private set
    var matches by mutableStateOf<List<ProviderHistoryMatch>>(emptyList())
        private set
    var next by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf(if (tooLong) "Use $HISTORY_QUERY_LIMIT characters or fewer." else null)
        private set
    private var failed: PageRequest? by mutableStateOf(null)
    private val consumedCursors = mutableSetOf<String>()
    val canRetry: Boolean get() = failed != null

    suspend fun load(fetch: suspend (String?) -> ProviderCursorPage<ProviderHistoryMatch>) {
        val request = pending ?: return
        if (request.debounce) delay(325)
        try {
            val page = fetch(request.cursor)
            request.cursor?.let(consumedCursors::add)
            matches = (matches + page.items).distinctBy { it.conversation.id }
            next = page.nextCursor?.takeUnless(consumedCursors::contains)
        } catch (_: TimeoutCancellationException) {
            fail(request, "ChatGPT took too long to search your chats.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ProviderReadFailure) {
            val message = when (failure.code) {
                401, 409 -> "Check your ChatGPT connection to search your chats."
                429 -> "ChatGPT is limiting searches. Try again shortly."
                else -> "ChatGPT couldn’t search your chats."
            }
            fail(request, message)
        } catch (_: Exception) {
            fail(request, "Chud couldn’t read the search results.")
        }
        pending = null
    }

    private fun fail(request: PageRequest, message: String) {
        failed = request.copy(debounce = false)
        error = message
    }

    fun retry() {
        val retry = failed ?: return
        error = null
        failed = null
        pending = retry
    }

    fun loadMore() {
        if (pending == null && failed == null) next?.let { pending = PageRequest(it) }
    }
}

internal fun LazyListScope.historySearchResults(
    search: HistorySearch,
    selected: String?,
    open: (ProviderHistoryMatch) -> Unit,
) {
    items(search.matches, key = { it.conversation.id }) { match ->
        ConversationLink(match.conversation, selected = selected == match.conversation.id, onClick = { open(match) }, supportingContent = {
            if (match.archived) Text("Archived", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            match.snippet?.let { snippet ->
                Text(
                    snippet, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
            }
        })
    }
    item {
        val error = search.error
        when {
            search.pending != null -> {
                if (search.matches.isEmpty()) {
                    Text("Searching chats…", Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            }
            error != null -> {
                Text(error, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
                if (search.canRetry) TextButton(onClick = search::retry) { Text("Retry search") }
            }
            search.next != null -> TextButton(onClick = search::loadMore) { Text("More results") }
            search.matches.isEmpty() -> Text(
                "No matching chats", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
