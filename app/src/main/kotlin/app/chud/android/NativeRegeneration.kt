package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.chud.core.TurnState

@Composable
internal fun RegenerateAction(session: RegenerationSession, allowed: Boolean, retry: () -> Unit) {
    TextButton(onClick = retry, enabled = allowed && session.ready && !session.occupied,
        modifier = Modifier.semantics { contentDescription = "Retry reply" }) { Text("Retry") }
}
@Composable
internal fun RegenerationStatus(session: RegenerationSession) {
    val saved = session.pending
    if (saved == null && session.error == null && (!session.ready || !session.busy)) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            session.description?.let { Text("Retry · $it", style = MaterialTheme.typography.labelMedium) }
            Text(session.error ?: if (session.busy && saved != null && saved.state != TurnState.READY) "Generating another answer…"
                else if (session.busy) "Preparing another answer…" else "This retry needs checking.", style = MaterialTheme.typography.bodySmall)
            if (session.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (saved != null && saved.state != TurnState.READY) TextButton(onClick = session::stop) { Text("Stop retry") }
            } else FlowRow {
                when (saved?.state) {
                    TurnState.READY -> {
                        TextButton(onClick = session::openOriginal) { Text("Open original reply") }
                        TextButton(onClick = session::retryReady) { Text("Retry unsent request") }
                        TextButton(onClick = session::cancelReady) { Text("Cancel retry") }
                    }
                    TurnState.ACCEPTANCE_UNKNOWN, TurnState.ACKNOWLEDGED -> {
                        TextButton(onClick = session::check) { Text("Check new answer") }
                        TextButton(onClick = session::review) { Text("Review current answers") }
                        if (session.checked) TextButton(onClick = session::reviewCurrent) { Text("Keep current answers") }
                    }
                    else -> if (!session.ready) TextButton(onClick = session::restore) { Text("Reload retry recovery") }
                        else TextButton(onClick = session::dismissError) { Text("Dismiss") }
                }
            }
        }
    }
}
