package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.chud.core.MessageReference

@Composable
internal fun ReplySources(
    references: List<MessageReference>, selected: MessageReference?, openLink: (String) -> Unit,
    showAll: () -> Unit, close: () -> Unit,
) {
    val shown = selected?.let(::listOf) ?: references.filter { it.isWebCitation }
    AlertDialog(
        modifier = Modifier.testTag("reply_sources"), onDismissRequest = close,
        title = { Text("Sources") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                itemsIndexed(shown) { _, reference ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val number = references.indexOf(reference) + 1
                        Text("Citation $number", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (reference.sources.isEmpty()) Text("Source details unavailable", style = MaterialTheme.typography.bodyMedium)
                        reference.sources.forEachIndexed { index, source ->
                            Column(Modifier.fillMaxWidth().testTag("citation_${number}_source_$index"), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                SelectionContainer {
                                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        if (source.supporting) Text("Supporting source", style = MaterialTheme.typography.labelSmall)
                                        Text(source.title?.takeIf(String::isNotBlank) ?: source.attribution?.takeIf(String::isNotBlank) ?: "Untitled source",
                                            style = MaterialTheme.typography.titleSmall)
                                        source.attribution?.takeIf { it.isNotBlank() && it != source.title }?.let {
                                            Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        source.destination?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                        source.snippet?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                                    }
                                }
                                val destination = source.destination
                                TextButton(enabled = destination != null, onClick = { destination?.let(openLink) },
                                    modifier = Modifier.testTag("citation_${number}_open_$index")) {
                                    Text(if (destination != null) "Open source" else "Link unavailable")
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        dismissButton = { if (selected != null) TextButton(onClick = showAll) { Text("All sources") } },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}
