package app.chud.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.ConversationArchiveOutcome
import app.chud.core.provider.ProviderConversation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ArchivedChatSettings(workspace: NativeWorkspaceState, requestDelete: ((ConversationDeleteTarget) -> Unit)? = null) {
    val account = workspace.accountScope
    if (account == null) {
        Column(Modifier.padding(20.dp)) {
            Text("Connect ChatGPT to see your archived chats.")
            TextButton(onClick = { workspace.showSettings(ChatGptSettingsPage.ACCOUNT) }) { Text("Open account settings") }
        }
        return
    }
    val generation = workspace.workspaceGeneration
    val revision = workspace.archiveRevision
    var rows by remember(account, generation, revision) { mutableStateOf<List<ProviderConversation>>(emptyList()) }
    var nextOffset by remember(account, generation, revision) { mutableStateOf<Int?>(null) }
    var offset by remember(account, generation, revision) { mutableIntStateOf(0) }
    var attempt by remember(account, generation, revision) { mutableIntStateOf(0) }
    var loading by remember(account, generation, revision) { mutableStateOf(true) }
    var error by remember(account, generation, revision) { mutableStateOf<String?>(null) }
    var restore by remember(account, generation) { mutableStateOf<ConversationArchiveTarget?>(null) }

    LaunchedEffect(account, generation, revision, offset, attempt) {
        loading = true
        error = null
        try {
            val page = workspace.archivedChats(account, generation, offset)
            rows = ((if (offset == 0) emptyList() else rows) + page.items).distinctBy(ProviderConversation::id)
            nextOffset = page.nextOffset?.takeIf { it > offset }
        } catch (_: TimeoutCancellationException) {
            error = "ChatGPT took too long to return archived chats."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ProviderReadFailure) {
            error = if (failure.code == 401 || failure.code == 409) "Check your ChatGPT connection to load archived chats."
            else "ChatGPT couldn’t load archived chats."
        } catch (_: Exception) {
            error = "Chud couldn’t read the archived chats."
        } finally {
            loading = false
        }
    }

    LazyColumn(Modifier.fillMaxSize().testTag("archived_chats"), contentPadding = PaddingValues(vertical = 12.dp)) {
        items(rows, key = ProviderConversation::id) { chat ->
            val title = chat.title ?: "Conversation"
            ListItem(
                headlineContent = {
                    Text(
                        title, modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { workspace.openArchived(chat, account, generation) }
                            .padding(vertical = 14.dp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                },
                supportingContent = {
                    FlowRow {
                    TextButton(
                        onClick = { restore = ConversationArchiveTarget(account, generation, chat.id, chat.title, archived = false) },
                        modifier = Modifier.semantics { contentDescription = "Restore $title" },
                    ) { Text("Restore") }
                    if (requestDelete != null) TextButton(onClick = { workspace.deleteTarget(chat)?.let(requestDelete) },
                        modifier = Modifier.semantics { contentDescription = "Delete $title" },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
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
                    nextOffset != null -> TextButton(onClick = {
                        nextOffset?.let { loading = true; offset = it }
                    }) { Text("Load more archived chats") }
                    rows.isEmpty() -> Text("No archived chats", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    restore?.takeIf(workspace::canChangeArchive)?.let { target ->
        ConversationArchiveDialog(workspace, target) { restore = null }
    }
}

@Composable
internal fun ConversationArchiveDialog(
    workspace: NativeWorkspaceState,
    target: ConversationArchiveTarget,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val action = if (target.archived) "Archive chat" else "Restore chat"
    val effect = if (target.archived) "This moves the chat out of your history." else "This moves the chat back into your history."
    var busy by remember(target) { mutableStateOf(false) }
    var checkStatus by remember(target) { mutableStateOf(false) }
    var error by remember(target) { mutableStateOf<String?>(null) }

    fun submit() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                if (checkStatus) {
                    if (workspace.checkArchived(target) == target.archived) close()
                    else {
                        checkStatus = false
                        error = "ChatGPT still shows this chat as ${if (target.archived) "active" else "archived"}."
                    }
                } else {
                    when (workspace.setArchived(target).outcome) {
                        ConversationArchiveOutcome.CONFIRMED -> close()
                        ConversationArchiveOutcome.DECLINED -> error = "ChatGPT declined the change."
                        ConversationArchiveOutcome.UNCONFIRMED -> {
                            checkStatus = true
                            error = "Chud couldn’t confirm the change. Check the chat’s status before retrying."
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                checkStatus = true
                error = "ChatGPT took too long to respond. Check the chat’s status before retrying."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ProviderReadFailure) {
                checkStatus = true
                error = if (failure.code == 401 || failure.code == 409) "Check your ChatGPT connection."
                else "Chud couldn’t verify the chat’s status."
            } catch (_: Exception) {
                checkStatus = true
                error = "Chud couldn’t verify the chat’s status."
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text(action) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                target.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                Text(effect)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = ::submit, modifier = Modifier.testTag("confirm_archive_change")) {
                Text(if (checkStatus) "Check status" else if (target.archived) "Archive" else "Restore")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } },
    )
}
