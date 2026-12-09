package app.chud.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
@OptIn(ExperimentalLayoutApi::class)
internal fun SharedLinkSettings(workspace: NativeWorkspaceState, removalJournal: SharedLinkRemovalJournal? = null) {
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
    var reloadPages by remember(account, generation) { mutableIntStateOf(1) }
    var notice by remember(account, generation) { mutableStateOf<String?>(null) }
    val jobs = rememberCoroutineScope()
    val journal = removalJournal ?: remember(context) { SharedLinkRemovalJournal(context.applicationContext) }
    val removal = remember(workspace, journal, account, generation) {
        SharedLinkRemovalSession(workspace, jobs, journal) { id ->
            links = links.filterNot { it.id == id }
            if (copied == id) copied = null
            notice = "Shared link removed."
            reloadPages = maxOf(1, (links.size + 24) / 25)
            offset = 0; attempt++
        }
    }
    LaunchedEffect(removal, account, generation) { removal.bind(account, generation) }
    DisposableEffect(removal) { onDispose { removal.dispose() } }

    LaunchedEffect(account, generation, offset, attempt) {
        loading = true
        error = null
        try {
            var position = offset
            val received = mutableListOf<ProviderSharedLink>()
            var continuation: Int? = null
            for (pageIndex in 0 until (if (offset == 0) reloadPages else 1)) {
                val page = workspace.sharedLinks(account, generation, position)
                received += page.links
                continuation = page.nextOffset?.also { check(it > position) }
                position = continuation ?: break
            }
            links = ((if (offset == 0) emptyList() else links) + received).distinctBy(ProviderSharedLink::id)
            next = continuation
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
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Shared conversations", style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = !loading, onClick = {
                    reloadPages = maxOf(1, (links.size + 24) / 25)
                    offset = 0; attempt++
                }) { Text("Refresh links") }
                notice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                if (removal.pending != null) {
                    Text(if (removal.pending?.phase == SharedLinkRemovalPhase.UNKNOWN) "A link removal needs checking." else "A link removal wasn’t sent.")
                    TextButton(enabled = !removal.busy, onClick = removal::reopen) { Text("Review removal") }
                } else if (!removal.ready && removal.error != null) {
                    Text(requireNotNull(removal.error), color = MaterialTheme.colorScheme.error)
                    TextButton(enabled = !removal.busy, onClick = removal::restore) { Text("Reload removal state") }
                }
            }
        }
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
                supportingContent = {
                    Column {
                        date?.let { Text(it) }
                        Text(if (link.workspaceLink) "Workspace link" else "Public link")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = {
                                    if (workspace.accountScope == account && workspace.workspaceGeneration == generation) {
                                        val path = if (link.workspaceLink) "share/e/" else "share/"
                                        copyChatText(context, "ChatGPT shared link", "https://chatgpt.com/$path${link.id}")
                                        copied = link.id
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Copy link for $title" },
                            ) { Text(if (copied == link.id) "Copied" else "Copy link") }
                            TextButton(
                                enabled = removal.ready && !removal.busy && (removal.pending == null || removal.pending?.intent?.id == link.id),
                                onClick = { removal.open(link) },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Remove shared link for $title" },
                            ) { Text("Remove link") }
                        }
                    }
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
    if (removal.dialog) SharedLinkRemovalDialog(removal)
}

@Composable
private fun SharedLinkRemovalDialog(removal: SharedLinkRemovalSession) {
    AlertDialog(
        modifier = Modifier.testTag("shared_link_removal_dialog"),
        onDismissRequest = removal::close,
        title = { Text("Remove shared link?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(removal.selected?.title ?: "Shared conversation", style = MaterialTheme.typography.titleMedium)
                Text("Stops future access through this link. Your original conversation and any copies other people saved remain.")
                if (removal.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                removal.error?.let { Text(it, color = if (removal.stillShared) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) }
                if (removal.pending != null && removal.canRemove) {
                    TextButton(enabled = !removal.busy, onClick = removal::check) { Text("Check removal") }
                }
                if (removal.pending?.phase == SharedLinkRemovalPhase.READY) {
                    TextButton(enabled = !removal.busy, onClick = removal::cancelUnsent) { Text("Cancel unsent removal") }
                }
            }
        },
        confirmButton = {
            if (removal.canRemove) Button(
                modifier = Modifier.heightIn(min = 48.dp).testTag("confirm_shared_link_removal"),
                onClick = removal::remove,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text("Remove link") }
            else TextButton(modifier = Modifier.heightIn(min = 48.dp).testTag("confirm_shared_link_removal"), enabled = !removal.busy && removal.pending != null, onClick = removal::check) { Text("Check removal") }
        },
        dismissButton = { TextButton(onClick = removal::close) { Text(if (removal.pending == null) "Cancel" else "Close") } },
    )
}

private fun sharedDate(value: String?): String? = value?.let {
    runCatching { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date.from(Instant.parse(it))) }.getOrNull()
}
