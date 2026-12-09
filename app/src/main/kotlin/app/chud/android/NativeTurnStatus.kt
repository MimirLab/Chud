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
import app.chud.core.textWithSources

@Composable
internal fun NativeTurnStatus(turns: NativeTurnSession, stop: () -> Unit = turns::stop, showDismiss: Boolean = true) {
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
            if (request != null) TextButton(onClick = { details = true }) { Text(if (turns.isSteering) "Instruction details" else "Request details") }
            if (showDismiss && !turns.occupied) TextButton(onClick = { turns.dismissError(); turns.dismissCompleted() }) { Text("Dismiss") }
        }
    }
    if (details && request != null) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text(if (turns.isSteering) "Instruction details" else "Request details") },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val message = turns.messages.firstOrNull { it.id == inspected && it.id in turns.providerMessageIds }
                        ?.takeUnless { it.isHidden || it.isOptimistic }
                    if (message != null) {
                        TextButton(onClick = { inspected = null }) { Text("Back to request") }
                        Detail(if (message.authorRole == "user") "Sent text" else "Received text", message.textWithSources())
                    } else {
                        val model = turns.requestedModel(request)
                        Detail("Requested model", model?.title ?: request.configuration?.model ?: "Unreported")
                        Detail("Submitted text", request.text)
                        Detail("Requested effort", model?.effort(request.configuration?.effort)?.label ?: request.configuration?.effort ?: "Model default")
                        Detail("Delivery", when {
                            finished != null -> if (turns.isSteering) "Instruction accepted" else "Reply confirmed"
                            turns.inputVerified -> "Received by ChatGPT"
                            turns.pending?.state == TurnState.READY -> "Not sent"
                            turns.dispatchObserved -> "Sent; checking the response"
                            else -> "Unconfirmed; check the response before sending again"
                        })
                        Detail("Saved input", if (turns.inputVerified) "Verified in conversation" else "Awaiting verification")
                        if (!turns.isSteering) Detail("Saved reply", if (finished != null) "Verified in conversation" else "Awaiting verification")
                        else {
                            Detail("Instruction state", if (finished != null) "Accepted in conversation; the task continues independently" else "Awaiting saved-input verification")
                        }
                        val timing = listOf("Bridge ready" to "Connection ready", "First activity" to "First activity",
                            "First visible reply" to "First reply", "Saved input verified" to "Input confirmed",
                            "Saved reply verified" to "Reply confirmed", "Saved instruction verified" to "Instruction accepted")
                            .mapNotNull { (key, label) -> turns.timings[key]?.let { "$label · ${deliveryElapsed(it)}" } }
                        if (timing.isNotEmpty()) Detail("Time since Send on this device", timing.joinToString("\n"))
                        turns.error?.let { Detail("Status", it) }
                        for (file in request.configuration?.files.orEmpty()) {
                            Detail("Attached file", file.name)
                        }
                        for (item in turns.messages.filter { !it.isHidden && !it.isOptimistic && it.id in turns.providerMessageIds &&
                            it.blocks.any { block -> !block.displayText.isNullOrBlank() } }) {
                            TextButton(onClick = { inspected = item.id }) {
                                Text(if (item.authorRole == "user") "Read sent message" else "Read ChatGPT message")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { details = false }) { Text("Close") } },
    )
}

private fun deliveryElapsed(milliseconds: Long): String = if (milliseconds < 60_000)
    String.format(java.util.Locale.getDefault(), "%.1f s", milliseconds / 1000.0)
else "${milliseconds / 60_000} min ${milliseconds / 1000 % 60} s"

@Composable
private fun Detail(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
