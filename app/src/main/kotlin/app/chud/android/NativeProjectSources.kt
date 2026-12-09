package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import app.chud.core.ReplyActionTarget

@Composable
internal fun ProjectSourceAction(session: ProjectSourcesSession, target: ReplyActionTarget) {
    val project = target.project ?: return
    if (!target.source.canSave) return
    val selected = session.selected(target)
    val pending = session.pending
    val same = pending?.intent?.target?.let { it.conversation == target.conversation && it.message == target.message && it.project == project } == true
    val failed = session.error(project) != null
    val description = when {
        same -> "Check project source change"
        failed -> "Refresh project sources"
        selected?.isNotEmpty() == true -> "Remove from project sources"
        else -> "Add to project sources"
    }
    val label = when {
        same && session.busy -> "Updating sources…"
        same -> "Check sources"
        selected == null && !failed -> "Project sources…"
        failed -> "Retry sources"
        selected.isNullOrEmpty() -> "Add to sources"
        else -> "Remove from sources"
    }
    TextButton(onClick = {
        when {
            same && pending?.phase == ProjectSourcePhase.READY -> session.retryReady()
            same -> session.check()
            failed -> session.refresh(project)
            else -> session.toggle(target)
        }
    }, enabled = !session.busy && (failed || same || selected != null && pending == null),
        modifier = Modifier.semantics { contentDescription = description }) { Text(label) }
}

@Composable
internal fun ProjectSourceStatus(session: ProjectSourcesSession) {
    val saved = session.pending
    if (saved == null && session.error == null) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            session.pendingDescription()?.let { Text(it, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            Text(session.error ?: if (session.busy) "Updating project sources…" else "A project-source change needs checking.",
                style = MaterialTheme.typography.bodySmall)
            if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Row {
                if (saved?.phase == ProjectSourcePhase.READY) {
                    TextButton(onClick = session::retryReady) { Text("Retry unsent change") }
                    TextButton(onClick = session::cancelReady) { Text("Cancel") }
                } else if (saved?.phase == ProjectSourcePhase.UNKNOWN) {
                    TextButton(onClick = session::check) { Text("Check sources") }
                    if (session.checked) TextButton(onClick = session::keepCurrent) { Text("Keep current sources") }
                } else TextButton(onClick = session::dismissError) { Text("Dismiss") }
            }
        }
    }
}
