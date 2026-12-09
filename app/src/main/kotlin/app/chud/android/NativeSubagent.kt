package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation

@Composable
internal fun NativeSubagent(session: SubagentSession, live: Boolean, openLink: (String) -> Unit) {
    val target = session.target ?: return
    val visit = session.visit
    val follow = live || session.snapshot?.turns?.lastOrNull()?.status in setOf("inProgress", "in_progress", "running", "pending")
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scroll = remember(visit) { ScrollState(0) }
    LaunchedEffect(target, visit, lifecycle, follow) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                session.refresh()
                if (follow) while (true) { delay(3_000); session.refresh() }
                else awaitCancellation()
            } finally { session.pause() }
        }
    }
    Dialog(onDismissRequest = session::close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize().testTag("subagent_workspace")) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    WorkspaceIconButton(WorkspaceGlyph.BACK, "Close agent thread", session::close)
                    Text(session.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = session::refresh, enabled = !session.refreshing) { Text("Refresh") }
                }
                Box(Modifier.fillMaxWidth().height(4.dp)) { if (session.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth()) }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    session.task?.let { Text("Task at this step", style = MaterialTheme.typography.labelLarge); SelectionContainer { NativeMarkdown(it, openLink) } }
                    Text("Latest update", style = MaterialTheme.typography.labelLarge)
                    session.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    val snapshot = session.snapshot
                    if (snapshot != null) {
                        if (snapshot.turns.isEmpty() || snapshot.turns.all { it.messages.isEmpty() }) Text("No display message is available yet.")
                        for (turn in snapshot.turns) {
                            Text(agentStatus(turn.status), style = MaterialTheme.typography.labelMedium)
                            for (message in turn.messages) {
                                Text(if (message.phase == "final_answer") "Final output" else "Agent update",
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                SelectionContainer { NativeMarkdown(message.text, openLink) }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun agentStatus(status: String?): String = when (status) {
    "completed" -> "Finished"
    "inProgress", "in_progress", "running" -> "Working"
    "pending" -> "Waiting"
    "failed", "error" -> "Failed"
    "interrupted", "cancelled", "canceled" -> "Stopped"
    else -> "Status unavailable"
}
