package app.chud.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chud.core.provider.ProviderCursorPage
import app.chud.core.provider.ProviderLibraryFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ComposerLibraryPicker(
    entry: ComposerControlsState,
    session: ComposerSession,
    request: suspend (String?) -> ProviderCursorPage<ProviderLibraryFile>,
    dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var files by remember(entry) { mutableStateOf<List<ProviderLibraryFile>>(emptyList()) }
    var cursor by remember(entry) { mutableStateOf<String?>(null) }
    var loading by remember(entry) { mutableStateOf(true) }
    var error by remember(entry) { mutableStateOf<String?>(null) }
    var query by remember(entry) { mutableStateOf("") }
    val added = entry.files.mapNotNull { attachment ->
        when (attachment) {
            is ComposerAttachment.Library -> attachment.file.id to attachment.file.fileId
            is ComposerAttachment.Local -> attachment.upload?.takeIf { it.confirmed }?.let { it.libraryId to it.fileId }
        }
    }.toSet()

    suspend fun load(next: String?) {
        loading = true
        error = null
        try {
            val page = request(next)
            files = (files + page.items).distinctBy { it.id to it.fileId }
            cursor = page.nextCursor?.takeUnless { it == next }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ProviderReadFailure) {
            error = when (failure.code) {
                401, 409 -> "Check your ChatGPT connection and try again."
                else -> "ChatGPT Library is unavailable right now."
            }
        } catch (_: Exception) {
            error = "Chud couldn’t read the Library."
        } finally {
            loading = false
        }
    }

    LaunchedEffect(entry) { load(null) }
    AlertDialog(
        onDismissRequest = { if (!entry.busy) dismiss() },
        title = { Text("Add from library") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, label = { Text("Filter loaded files") }, singleLine = true)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                val filtered = files.filter { it.name.contains(query.trim(), ignoreCase = true) }
                if (!loading && error == null && filtered.isEmpty()) Text(
                    if (files.isEmpty()) "No files loaded." else "No matching files loaded.",
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    items(filtered, key = { it.id.length.toString() + ":" + it.id + it.fileId }) { file ->
                        val attached = (file.id to file.fileId) in added
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !entry.busy && !attached,
                            onClick = { scope.launch { if (session.stageLibraryFile(entry, file)) dismiss() } },
                        ) { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth()) }
                    }
                }
                val next = cursor
                if (next != null || error != null) TextButton(
                    enabled = !loading && !entry.busy,
                    onClick = { scope.launch { load(next) } },
                ) { Text(if (error == null) "Load more files" else "Retry") }
                (entry.error ?: error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = !entry.busy, onClick = dismiss) { Text("Close") } },
    )
}
