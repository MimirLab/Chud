package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BranchAction(session: BranchSession, create: () -> Unit) {
    TextButton(onClick = create, enabled = !session.busy && session.draft == null) { Text("Branch in new chat") }
}
@Composable
internal fun BranchStatus(session: BranchSession) {
    if (session.draft == null && session.error == null && !session.busy) return
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(session.error ?: if (session.busy) "Preparing branch…" else "Branch draft · Send a prompt to start the new chat.", style = MaterialTheme.typography.bodySmall)
            if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else FlowRow {
                if (session.draft != null) {
                    if (!session.isOpen) TextButton(onClick = session::open) { Text("Open branch draft") }
                    TextButton(onClick = session::discard) { Text("Discard branch draft") }
                } else TextButton(onClick = session::dismissError) { Text("Dismiss") }
            }
        }
    }
}
