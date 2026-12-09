package app.chud.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import app.chud.core.ConversationMessage
import app.chud.core.PromptEdit
import app.chud.core.TurnRequest
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.collect

/** Focus an explicit edit once; a reader's drag takes ownership of the viewport. */
@Composable
internal fun FocusEditedTurn(request: TurnRequest?, completedMessage: String?, list: LazyListState, messages: List<ConversationMessage>): () -> Unit {
    val operation = request?.operationId
    var inputFocused by remember(operation) { mutableStateOf(false) }
    var replyFocused by remember(operation) { mutableStateOf(false) }
    var dragged by remember(operation) { mutableStateOf(false) }
    LaunchedEffect(list, operation) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) dragged = true }
    }
    LaunchedEffect(operation, messages.size) {
        if (operation != null && !inputFocused) {
            val index = messages.indexOfFirst { it.sourceMessageId == operation }
            if (index >= 0) { list.requestScrollToItem(index); inputFocused = true }
        }
    }
    LaunchedEffect(operation, completedMessage, messages.size) {
        if (operation != null && completedMessage != null && !replyFocused) {
            if (dragged) replyFocused = true
            else {
                val index = messages.indexOfFirst { it.sourceMessageId == completedMessage }
                if (index >= 0) { list.requestScrollToItem(index); replyFocused = true }
            }
        }
    }
    return { dragged = true }
}

internal class PromptEditDraft(val target: PromptEdit, val original: ConversationMessage) {
    val field = TextFieldState(requireNotNull(original.editablePrompt).text)
}

@Composable
internal fun NativePromptEdit(
    draft: PromptEditDraft,
    current: Boolean,
    canSend: Boolean,
    updated: ConversationMessage?,
    review: () -> Unit,
    dismiss: () -> Unit,
    send: () -> Unit,
    modelNotice: String? = null,
) {
    var reviewing by remember(draft) { mutableStateOf(false) }
    if (reviewing && updated != null) {
        AlertDialog(onDismissRequest = { reviewing = false }, title = { Text("Updated original prompt") }, text = {
            SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(updated.editablePrompt?.text.orEmpty())
                for (file in updated.attachments) Text(file.displayName, style = MaterialTheme.typography.labelMedium)
                Text("Your edited text will be kept. This updated source will be checked when you send.", style = MaterialTheme.typography.bodySmall)
            } }
        }, confirmButton = { TextButton(onClick = { reviewing = false; review() }) { Text("Keep my edit") } },
            dismissButton = { TextButton(onClick = { reviewing = false }) { Text("Back") } })
        return
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Edit prompt") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (draft.target.mode == app.chud.core.PromptEditMode.WORK_FOLLOWUP)
                "Sends a revised Work prompt from this point. The earlier prompt and its replies remain on the original branch."
                else "Starts a new branch. The original prompt and its replies remain available.", style = MaterialTheme.typography.bodyMedium)
            if (draft.original.attachments.isNotEmpty() || draft.original.blocks.any { it.image != null })
                Text("Original attachments are retained.", style = MaterialTheme.typography.labelMedium)
            modelNotice?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            OutlinedTextField(state = draft.field, modifier = Modifier.fillMaxWidth().testTag("edit_prompt_field"),
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 9))
            if (!current) {
                Text("The prompt or conversation changed, or is no longer editable.", color = MaterialTheme.colorScheme.error)
                if (updated != null) TextButton(onClick = { reviewing = true }) { Text("Review updated original") }
            }
        }
    }, confirmButton = {
        TextButton(onClick = send, enabled = current && canSend && draft.field.text.isNotBlank(),
            modifier = Modifier.testTag("edit_prompt_send")) { Text("Send") }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
