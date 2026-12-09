package app.chud.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.chud.core.ReplyGeneration
import app.chud.core.provider.ProviderModel
import kotlinx.coroutines.CancellationException

@Composable
internal fun ReplyDetailsDialog(
    generation: ReplyGeneration?,
    loadModels: suspend () -> List<ProviderModel>,
    dismiss: () -> Unit,
) {
    val catalogue by produceState(emptyMap<String, ProviderModel>(), generation != null) {
        if (generation != null) {
            try {
                value = loadModels().associateBy(ProviderModel::id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The reply's reported identifiers are already available.
            }
        }
    }
    val model = generation?.reportedModel ?: generation?.resolvedModel
    val resolved = generation?.resolvedModel?.takeUnless { it == model }
    val requested = generation?.requestedModel
    val defaultModel = generation?.conversationDefaultModel
    val effort = generation?.thinkingEffort
    val effortLabel = catalogue[model]?.efforts?.firstOrNull { it.id == effort }?.label
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Reply details") },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ReplyDetail("Reported model", model, catalogue[model]?.title)
                    if (resolved != null) ReplyDetail("Resolved model", resolved, catalogue[resolved]?.title)
                    ReplyDetail("Requested model", requested, catalogue[requested]?.title)
                    if (defaultModel != null) ReplyDetail("Conversation default", defaultModel, catalogue[defaultModel]?.title)
                    ReplyDetail("Thinking effort", effort, effortLabel)
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}

@Composable
private fun ReplyDetail(label: String, value: String?, displayName: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(displayName ?: value ?: "Unavailable", style = MaterialTheme.typography.bodyLarge)
        if (displayName != null && value != null && displayName != value) {
            Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
