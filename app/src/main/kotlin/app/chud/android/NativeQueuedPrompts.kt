package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun NativeQueuedPrompts(queue: QueuedPromptSession, account: String?, generation: Long) {
    // Restore initializes scope asynchronously. Observe readiness before returning,
    // so Compose cannot skip this panel forever after the initial empty scope.
    if (!queue.ready || !queue.matchesScope(account, generation)) return
    var open by remember(account, generation) { mutableStateOf(false) }
    var inspecting by remember(account, generation) { mutableStateOf<QueuedDraft?>(null) }
    var inspectionError by remember(account, generation) { mutableStateOf<String?>(null) }
    val jobs = rememberCoroutineScope()
    val context = LocalContext.current
    if (queue.items.isEmpty() && !queue.enqueuing && queue.error == null && !open && inspecting == null) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("queued_messages_status"), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Open queued messages" }) {
            Text(if (queue.enqueuing) "Saving queued message…" else "Queued messages · ${queue.items.size}")
        }
        if (queue.items.any { it.chain.pause != null }) Text("Paused", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.labelMedium)
    }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("Queued messages") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Saved on this device. Messages send in order while Chud is active.", style = MaterialTheme.typography.bodySmall)
            queue.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("queued_messages_list"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((_, chain) in queue.items.groupBy { it.chain.id }) {
                    val first = chain.minBy { it.position }
                    item(key = "chain-${first.chain.id}") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Conversation queue", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
                            TextButton(onClick = { if (first.chain.pause == null) queue.pause(first.chain) else queue.resume(first.chain) }) {
                                Text(if (first.chain.pause == null) "Pause" else "Resume")
                            }
                        }
                        first.chain.pause?.let { reason -> Text(when (reason) {
                            QueuePause.USER -> "Paused"
                            QueuePause.PREPARATION -> "Check the model, effort or attachments before continuing."
                            QueuePause.CONTEXT -> "The preceding task or branch changed. Review this queue."
                            QueuePause.RECOVERY -> "Review this queue before continuing."
                        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    items(chain.sortedBy { it.position }, key = { it.id }) { item ->
                        Column(Modifier.fillMaxWidth().testTag("queued_message_${item.id}")) {
                            Text(item.preview, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(item.choice.title, item.choice.effortLabel, item.tool?.title).joinToString(" · "), style = MaterialTheme.typography.labelMedium)
                            if (item.fileCount > 0) Text("${item.fileCount} attached ${if (item.fileCount == 1) "file" else "files"}", style = MaterialTheme.typography.bodySmall)
                            Text(when (item.phase) {
                                QueuedPhase.QUEUED -> "Waiting"
                                QueuedPhase.PREPARING -> "Preparing message…"
                                QueuedPhase.BOUND -> "Checking the saved message and reply"
                                QueuedPhase.FINISHED -> "Completed"
                                QueuedPhase.CANCELLED -> "Removed"
                            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { jobs.launch {
                                    try { inspecting = queue.inspect(item); inspectionError = null }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { inspectionError = "Chud couldn’t open the saved message." }
                                } }) { Text("Inspect") }
                                if (item.phase == QueuedPhase.QUEUED) {
                                    TextButton(onClick = { queue.move(item, -1) }, modifier = Modifier.semantics { contentDescription = "Move queued message up" }) { Text("Up") }
                                    TextButton(onClick = { queue.move(item, 1) }, modifier = Modifier.semantics { contentDescription = "Move queued message down" }) { Text("Down") }
                                    TextButton(onClick = { queue.cancel(item) }, modifier = Modifier.semantics { contentDescription = "Remove queued message" }) { Text("Remove") }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
            inspectionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } })
    inspecting?.let { draft ->
        val parts = remember(draft.id, draft.text) { draft.text.chunked(4096).withIndex().toList() }
        AlertDialog(onDismissRequest = { inspecting = null }, title = { Text("Queued message") }, text = {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            item { Text(listOfNotNull(draft.choice.title, draft.choice.effortLabel, draft.tool?.title).joinToString(" · "), style = MaterialTheme.typography.labelLarge) }
            items(parts, key = { it.index }) { part -> SelectionContainer { Text(part.value) } }
            items(draft.files, key = { it.id }) { file -> Text(file.name, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = { TextButton(onClick = { inspecting = null }) { Text("Close") } }, dismissButton = {
        TextButton(onClick = {
            try { copyChatText(context, "Queued message", draft.text) }
            catch (_: Exception) { inspectionError = "Android couldn’t copy the complete message. Its saved text is unchanged." }
        }) { Text("Copy text") }
    }) }
}
