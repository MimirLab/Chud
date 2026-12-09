package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.chud.core.ConversationBlock
import app.chud.core.WritingDocument
import app.chud.core.provider.*
import kotlinx.coroutines.*

private data class WritingRestoreProposal(val target: WritingSaveTarget, val current: WritingLibraryObservation,
    val historical: WritingLibraryHistorical, val cursor: String?)

@Composable
internal fun NativeWritingHistory(
    document: WritingDocument,
    target: WritingLibraryTarget?,
    readPage: suspend (WritingLibraryTarget, String?) -> WritingLibraryHistory,
    readBody: suspend (WritingLibraryTarget, String?, WritingLibraryVersion) -> WritingLibraryHistorical,
    openLink: (String) -> Unit,
    close: () -> Unit,
    saveTarget: WritingSaveTarget? = null,
    saves: WritingSaveSession? = null,
    current: WritingLibraryObservation? = null,
    refreshCurrent: () -> Unit = {},
    currentBusy: Boolean = false,
) {
    val pages by rememberUpdatedState(readPage)
    val bodies by rememberUpdatedState(readBody)
    val source by rememberUpdatedState(target)
    val session = remember { WritingHistorySession({ t, c -> pages(t, c) }, { t, c, v -> bodies(t, c, v) }) }
    var jobs by remember { mutableStateOf<CoroutineScope?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var proposal by remember(target?.copy(head = "")) { mutableStateOf<WritingRestoreProposal?>(null) }
    SideEffect { session.bind(target) }
    DisposableEffect(session) { onDispose { session.bind(null) } }
    LaunchedEffect(target?.copy(head = ""), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            session.bind(source)
            jobs = this
            try { if (session.page == null) session.load(); awaitCancellation() }
            finally { jobs = null; session.cancelPending() }
        }
    }
    ExpandedMessageWindow("Document versions", "writing_history", close) {
        if (session.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Browse saved versions without changing the current document.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
        session.error?.let { Text(it, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { jobs?.launch { session.load(null) } }, enabled = jobs != null && target != null && !session.busy) { Text("Newest versions") }
            TextButton(onClick = { jobs?.launch { session.load() } }, enabled = jobs != null && target != null && !session.busy) { Text("Reload versions") }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            val page = session.page
            if (page?.items?.isEmpty() == true) Text("No saved versions are available.", Modifier.padding(12.dp))
            for (revision in page?.items.orEmpty()) {
                OutlinedButton(onClick = { jobs?.launch { session.open(revision.version) } }, enabled = jobs != null && !session.busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Version ${revision.version.number}" + if (revision.current) " · Current when loaded" else "", Modifier.fillMaxWidth())
                }
            }
            page?.nextCursor?.let { next ->
                TextButton(onClick = { jobs?.launch { session.load(next) } }, enabled = jobs != null && !session.busy, modifier = Modifier.fillMaxWidth()) { Text("Older versions") }
            }
        }
    }
    session.body?.takeIf { session.target.sameLibraryBinding(target) }?.let { historical ->
        // A new text-only source has no original-message image, citation or sandbox receipts.
        NativeWritingDocument(ConversationBlock("text", ""), document.copy(
            title = "${document.title ?: "Document"} · Version ${historical.version.number}", content = historical.content,
            libraryFileId = null, pageLinked = false), openLink, session::closeBody,
            readOnlyNotice = "Saved version · Read only", windowTag = "writing_history_document", documentActions = {
                if (saves != null && saveTarget != null && saveTarget.libraryTarget().sameLibraryBinding(target)) {
                    Text(if (currentBusy) "Refreshing current document…" else current?.let { "Current saved version ${it.version.number}" }
                        ?: "Current document isn’t loaded.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { current?.let { proposal = WritingRestoreProposal(saveTarget, it, historical, session.cursor) } },
                        enabled = current?.content != null && historical.version.number != current.version.number &&
                            saves.ready && !saves.busy && saves.pending == null) { Text("Restore this version") }
                    TextButton(onClick = refreshCurrent, enabled = !currentBusy) { Text("Refresh current") }
                    }
                    WritingSaveStatus(saves)
                }
            })
    }
    proposal?.let { choice ->
        AlertDialog(onDismissRequest = { proposal = null }, title = { Text("Restore version ${choice.historical.version.number}?") },
            text = { Text("Replace current version ${choice.current.version.number} with this saved version? Unsaved edits remain in your editor.") },
            confirmButton = { TextButton(onClick = {
                proposal = null
                saves?.restoreVersion(choice.target, choice.current, choice.historical, choice.cursor)
            }, enabled = saves?.ready == true && !saves.busy && saves.pending == null) { Text("Restore version") } },
            dismissButton = { TextButton(onClick = { proposal = null }) { Text("Keep current") } })
    }
}
