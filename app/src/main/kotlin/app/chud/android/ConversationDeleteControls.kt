package app.chud.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun ConversationDeleteStatus(session: ConversationDeleteSession) {
    if (!session.ready || session.pending != null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text(session.error ?: if (!session.ready) "Loading chat actions…" else "A chat deletion needs checking.",
                style = MaterialTheme.typography.bodySmall)
            if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else TextButton(onClick = { if (!session.ready) session.restore() else session.reopen() }) {
                Text(if (!session.ready) "Retry" else "Review deletion")
            }
        }
    }
}

@Composable
internal fun ConversationDeleteDialog(session: ConversationDeleteSession) {
    if (!session.dialog) return
    val target = session.target ?: return
    val pending = session.pending
    val uncertain = pending?.phase in setOf(ConversationDeletePhase.UNKNOWN, ConversationDeletePhase.DELETED)
    AlertDialog(
        onDismissRequest = session::close,
        title = { Text(if (uncertain) "Check chat deletion" else "Delete chat?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                target.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                Text("This removes the chat from your ChatGPT account. You can’t restore it.")
                if (session.filesAvailable == true) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !session.busy && (!uncertain || session.stillPresent)) {
                        session.chooseFiles(!session.deleteFiles)
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = session.deleteFiles, onCheckedChange = session::chooseFiles,
                            enabled = !session.busy && (!uncertain || session.stillPresent))
                        Text("Also delete files uploaded or created in this chat", Modifier.weight(1f))
                    }
                    Text("Those files move to Trash. Files from other chats in Library or a Space are kept.", style = MaterialTheme.typography.bodySmall)
                }
                if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                session.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!session.busy && session.filesAvailable == null && !uncertain) {
                    TextButton(onClick = session::loadOptions) { Text("Retry preparation") }
                }
            }
        },
        confirmButton = {
            FlowRow {
                if (uncertain) TextButton(onClick = session::check, enabled = !session.busy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("check_chat_deletion")) { Text("Check status") }
                if (!uncertain || session.stillPresent) TextButton(onClick = session::delete, enabled = session.canDelete,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("confirm_chat_deletion"),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete chat") }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (!session.busy && pending?.phase == ConversationDeletePhase.READY) session.cancelUnsent() else session.close() },
                modifier = Modifier.heightIn(min = 48.dp)) { Text(if (uncertain || session.busy) "Close" else "Cancel") }
        },
    )
}
