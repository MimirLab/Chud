package app.chud.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.chud.core.TurnState

@Composable
internal fun NativeTurnStatus(turns: NativeTurnSession, stop: () -> Unit = turns::stop) {
    val finished = turns.completed?.takeIf { turns.visible() }
    if (!turns.occupied && turns.error == null && finished == null) return
    val request = turns.pending?.request ?: finished?.request
    val queued = request?.configuration?.queuedDraftId != null
    var details by remember(request?.operationId) { mutableStateOf(false) }
    var inspected by remember(request?.operationId) { mutableStateOf<String?>(null) }
    val active = turns.occupied || turns.error != null
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
        .testTag(if (active) "native_turn_status" else "transmission_details")) {
        if (active) {
            val text = turns.error ?: when {
                turns.isSteering && turns.running -> "Sending instruction…"
                turns.isSteering && turns.pending?.state != TurnState.READY -> "Checking instruction acceptance…"
                turns.stopping -> "Stopping response…"
                turns.running && turns.pending == null -> "Preparing message…"
                turns.running && turns.pending?.state == TurnState.READY -> "Connecting to ChatGPT…"
                turns.running -> "ChatGPT is responding…"
                turns.pending?.state == TurnState.READY && queued -> "Queued message is waiting. Open queued messages to resume."
                turns.pending?.state == TurnState.READY -> "Your saved message is ready to send."
                else -> "Check the response to continue."
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (turns.running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        } else if (turns.isSteering && finished != null) {
            Text("Instruction accepted", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (turns.transmitting && !turns.isSteering) TextButton(onClick = stop, enabled = !turns.stopping) { Text("Stop response") }
            if (turns.pending != null && !turns.running && !(queued && turns.pending?.state == TurnState.READY)) TextButton(onClick = { turns.checkResponse() }) {
                Text(if (turns.pending?.state == TurnState.READY) { if (turns.isSteering) "Send saved instruction" else "Send saved message" }
                    else if (turns.isSteering) "Check instruction" else "Check response")
            }
            if (turns.pending?.state == TurnState.READY && !turns.running) {
                TextButton(onClick = turns::cancelUnsent) { Text("Cancel unsent message") }
            }
            if (turns.remoteConversation != null && !turns.visible()) TextButton(onClick = turns::openResponse) { Text("Open chat") }
            if (request != null) TextButton(onClick = { details = true }) { Text(if (turns.isSteering) "Instruction details" else "Transmission details") }
            if (!turns.occupied) TextButton(onClick = { turns.dismissError(); turns.dismissCompleted() }) { Text("Dismiss") }
        }
    }
    if (details && request != null) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text(if (turns.isSteering) "Instruction details" else "Transmission details") },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val message = turns.messages.firstOrNull { it.id == inspected && it.id in turns.providerMessageIds }
                    if (message != null) {
                        TextButton(onClick = { inspected = null }) { Text("Back to transmission") }
                        Detail("Provider message ID", message.sourceMessageId)
                        Detail("Author", message.authorRole)
                        for ((index, block) in message.blocks.withIndex()) {
                            Detail("Block ${index + 1} received content", block.originalPayload)
                            Detail("Native block type", block.kind)
                            block.displayText?.let { Detail("Native text", it) }
                            block.image?.let { Detail("Image reference", it.assetPointer) }
                        }
                    } else {
                        Detail("Requested model", request.configuration?.model ?: "Unreported")
                        Detail("Submitted text", request.text)
                        Detail("Requested effort", request.configuration?.effort ?: "Model default")
                        Detail("Outbox state", (turns.pending ?: finished)?.state?.name?.lowercase()?.replace('_', ' ') ?: "Unreported")
                        Detail("Dispatch event", if (turns.dispatchObserved) "Observed" else "Unobserved")
                        Detail("Saved input", if (turns.inputVerified) "Verified in conversation" else "Awaiting verification")
                        if (!turns.isSteering) Detail("Saved reply", if (finished != null) "Verified in conversation" else "Awaiting verification")
                        else request.configuration?.steering?.let { target ->
                            Detail("Instruction target", target.asyncTaskId)
                            Detail("Task source message", target.sourceMessage)
                            target.identity.turn?.let { Detail("Provider task ID", it) }
                            Detail("Instruction state", if (finished != null) "Accepted in conversation; the task continues independently" else "Awaiting saved-input verification")
                        }
                        Detail("Stream ending", turns.end?.reason ?: "Unreported")
                        Detail("Bridge message updates", turns.messageUpdates.toString())
                        if (turns.timings.isNotEmpty()) {
                            Detail("Client elapsed times", turns.timings.entries.joinToString("\n") { "${it.key} · ${it.value} ms" })
                        }
                        turns.end?.status?.takeIf { it != 0 }?.let { Detail("Provider status", it.toString()) }
                        Detail("Message ID", request.operationId)
                        Detail("Requested reply parent", request.parentMessageId)
                        ((turns.pending ?: finished)?.receipt as? app.chud.core.TurnReceipt.Accepted)?.observedParentMessageId?.let {
                            Detail("Parent verified at acceptance", it)
                        }
                        Detail("Conversation ID", turns.remoteConversation ?: request.configuration?.conversationId ?: "Awaiting provider")
                        for (file in request.configuration?.files.orEmpty()) {
                            Detail(file.name, "${file.mime}\nFile ${file.fileId}\nLibrary ${file.libraryId}")
                        }
                        for (item in turns.messages.filter { it.id in turns.providerMessageIds }) {
                            TextButton(onClick = { inspected = item.id }) {
                                Text("Inspect ${item.authorRole} message")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { details = false }) { Text("Close") } },
    )
}

@Composable
private fun Detail(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
