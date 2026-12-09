package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun TemporaryChatSaveStatus(session: TemporaryChatSaveSession) {
    if (session.pending == null && session.error == null) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(session.error ?: when (session.pending?.phase) {
            TemporaryChatSavePhase.READY -> "Temporary chat save is ready for review."
            TemporaryChatSavePhase.CONFIRMED -> "Chat saved to your ChatGPT history."
            TemporaryChatSavePhase.RECEIPT -> "Checking the saved chat…"
            else -> "Temporary chat save needs checking."
        }, style = MaterialTheme.typography.bodySmall)
        if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = if (!session.ready) session::restore else if (session.pending == null) session::dismissError else session::reopen, enabled = !session.busy) {
            Text(if (!session.ready) "Retry saved state" else if (session.pending == null) "Dismiss" else "Review chat save")
        }
    }
}

@Composable
internal fun TemporaryChatSaveDialog(session: TemporaryChatSaveSession, history: () -> Unit) {
    if (!session.dialog) return
    var review by remember(session.pending?.intent?.operation) { mutableStateOf(false) }
    val phase = session.pending?.phase
    AlertDialog(onDismissRequest = session::close, title = { Text("Save temporary chat") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Save this selected branch to ChatGPT history. It becomes a regular chat and uses your account’s normal memory and training settings.")
            if (phase in setOf(TemporaryChatSavePhase.UNKNOWN, TemporaryChatSavePhase.RECEIPT)) {
                if (phase == TemporaryChatSavePhase.UNKNOWN) {
                    Text("The result is unknown. A saved copy may already exist even if this temporary chat is still open. Review history before starting another save.")
                    TextButton(onClick = history, enabled = !session.busy) { Text("Review history") }
                } else {
                    Text("ChatGPT returned a chat, but Chud hasn’t confirmed its selected branch. Open it to review a changed or unavailable result.")
                    TextButton(onClick = session::reviewReturnedChat, enabled = !session.busy) { Text("Review returned chat") }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(review, enabled = !session.busy, role = Role.Checkbox) { review = it }) {
                    Checkbox(checked = review, onCheckedChange = null, enabled = !session.busy)
                    Text("I reviewed the result and understand another save may make a second copy.", Modifier.weight(1f))
                }
                TextButton(onClick = session::finishReview, enabled = review && !session.busy) { Text("Finish review") }
            }
            if (phase == TemporaryChatSavePhase.CONFIRMED) Text("Chat saved. Opening it keeps your original draft with its original chat.")
            session.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (phase == TemporaryChatSavePhase.READY) TextButton(onClick = session::cancelUnsent, enabled = !session.busy) { Text("Cancel unsent save") }
        }
    }, confirmButton = {
        when (phase) {
            TemporaryChatSavePhase.CONFIRMED -> TextButton(onClick = session::openSaved, enabled = !session.busy) { Text("Open saved chat") }
            TemporaryChatSavePhase.RECEIPT, TemporaryChatSavePhase.UNKNOWN -> TextButton(onClick = session::check, enabled = !session.busy) {
                Text(if (phase == TemporaryChatSavePhase.UNKNOWN) "Check source chat" else "Check saved chat")
            }
            else -> TextButton(onClick = session::save, enabled = session.canSave) { Text("Save chat") }
        }
    }, dismissButton = { TextButton(onClick = session::close) { Text("Close") } })
}
