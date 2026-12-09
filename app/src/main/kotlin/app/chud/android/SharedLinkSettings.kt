package app.chud.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chud.core.provider.ProviderSharedLink
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

@Composable
internal fun SharedLinkSettings(workspace: NativeWorkspaceState) {
    val account = workspace.accountScope
    if (account == null) {
        DataControlsConnection(workspace)
        return
    }
    val generation = workspace.workspaceGeneration
    val context = LocalContext.current
    var links by remember(account, generation) { mutableStateOf<List<ProviderSharedLink>>(emptyList()) }
    var offset by remember(account, generation) { mutableIntStateOf(0) }
    var next by remember(account, generation) { mutableStateOf<Int?>(null) }
    var attempt by remember(account, generation) { mutableIntStateOf(0) }
    var loading by remember(account, generation) { mutableStateOf(true) }
    var error by remember(account, generation) { mutableStateOf<String?>(null) }
    var copied by remember(account, generation) { mutableStateOf<String?>(null) }

    LaunchedEffect(account, generation, offset, attempt) {
        loading = true
        error = null
        try {
            val page = workspace.sharedLinks(account, generation, offset)
            links = ((if (offset == 0) emptyList() else links) + page.links).distinctBy(ProviderSharedLink::id)
            next = page.nextOffset?.takeIf { it > offset }
        } catch (_: TimeoutCancellationException) {
            error = "ChatGPT took too long to return shared links."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "ChatGPT couldn’t load shared links."
        } finally {
            loading = false
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("shared_conversation_links"), contentPadding = PaddingValues(vertical = 12.dp)) {
        items(links, key = ProviderSharedLink::id) { link ->
            val title = link.title ?: "Conversation"
            val date = remember(link.createdAt) { sharedDate(link.createdAt) }
            ListItem(
                headlineContent = {
                    Text(
                        title,
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
                            workspace.openSharedLink(link, account, generation)
                        }.padding(vertical = 10.dp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                },
                supportingContent = date?.let { { Text(it) } },
                trailingContent = {
                    TextButton(
                        onClick = {
                            if (workspace.accountScope == account && workspace.workspaceGeneration == generation) {
                                val path = if (link.workspaceLink) "share/e/" else "share/"
                                copyChatText(context, "ChatGPT shared link", "https://chatgpt.com/$path${link.id}")
                                copied = link.id
                            }
                        },
                        modifier = Modifier.semantics { contentDescription = "Copy link for $title" },
                    ) { Text(if (copied == link.id) "Copied" else "Copy link") }
                },
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                val failure = error
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    failure != null -> {
                        Text(failure, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { loading = true; attempt++ }) { Text("Retry") }
                    }
                    next != null -> TextButton(onClick = { next?.let { loading = true; offset = it } }) { Text("More links") }
                    links.isEmpty() -> Text("No shared conversations", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun sharedDate(value: String?): String? = value?.let {
    runCatching { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date.from(Instant.parse(it))) }.getOrNull()
}
