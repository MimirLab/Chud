package app.chud.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.chud.core.provider.ConversationTitleOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ConversationTitleDialog(workspace: NativeWorkspaceState, target: ConversationTitleTarget, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var text by remember(target) { mutableStateOf(target.previous.orEmpty()) }
    var observedTitle by remember(target) { mutableStateOf(target.previous) }
    var busy by remember(target) { mutableStateOf(false) }
    var needsVerification by remember(target) { mutableStateOf(false) }
    var notice by remember(target) { mutableStateOf<String?>(null) }
    val proposed = text.trim()

    fun act(checkOnly: Boolean) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                if (checkOnly) {
                    val latest = workspace.checkTitle(target).title
                    if (latest == proposed) {
                        close()
                    } else {
                        observedTitle = latest
                        needsVerification = false
                        notice = "ChatGPT shows ${latest ?: "Untitled chat"}. Review your edit before saving."
                    }
                } else {
                    val result = workspace.renameTitle(target.copy(previous = observedTitle), proposed)
                    result.observation?.let { observedTitle = it.title }
                    when (result.outcome) {
                        ConversationTitleOutcome.CONFIRMED -> close()
                        ConversationTitleOutcome.CHANGED -> {
                            notice = "The title changed to ${observedTitle ?: "Untitled chat"}. Review your edit before saving."
                        }
                        ConversationTitleOutcome.DECLINED -> notice = "ChatGPT declined the title change."
                        ConversationTitleOutcome.UNCONFIRMED -> {
                            needsVerification = true
                            notice = "Chud couldn’t confirm the change. Check the current title before trying again."
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                needsVerification = true
                notice = "ChatGPT took too long to respond. Check the current title."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                needsVerification = true
                notice = "Chud couldn’t verify the chat title. Check your connection and try checking the title again."
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Rename chat") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    text, { text = it }, singleLine = true, enabled = !busy && !needsVerification,
                    label = { Text("Chat title") }, modifier = Modifier.fillMaxWidth().testTag("chat_title_input"),
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && (needsVerification || (proposed.isNotBlank() && proposed != observedTitle)),
                onClick = { act(needsVerification) },
            ) { Text(if (needsVerification) "Check title" else "Save title") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } },
    )
}
