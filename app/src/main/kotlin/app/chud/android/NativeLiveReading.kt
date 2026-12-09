package app.chud.android

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import app.chud.core.ConversationMessage
import app.chud.core.TurnRequest

/** New submissions own their input/first-output reveal until the reader takes the viewport. */
@Composable
internal fun FocusLiveTurn(request: TurnRequest?, list: LazyListState, messages: List<ConversationMessage>): () -> Unit {
    val operation = request?.operationId
    var inputFocused by remember(operation) { mutableStateOf(false) }
    var outputFocused by remember(operation) { mutableStateOf(false) }
    var readerOwned by remember(operation) { mutableStateOf(false) }
    val input = messages.indexOfFirst { it.sourceMessageId == operation }
    val output = if (input < 0) -1 else messages.indices.firstOrNull { index -> index > input && !messages[index].isHidden &&
        (messages[index].authorRole == "assistant" && messages[index].blocks.isNotEmpty() ||
            messages[index].authorRole == "tool" && messages[index].blocks.any { it.image != null }) } ?: -1
    LaunchedEffect(list, operation) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) readerOwned = true }
    }
    LaunchedEffect(operation, input) {
        if (operation != null && input >= 0 && !inputFocused) {
            if (!readerOwned) list.requestScrollToItem(input)
            inputFocused = true
        }
    }
    LaunchedEffect(operation, output) {
        if (operation != null && output >= 0 && !outputFocused) {
            if (!readerOwned) {
                val viewport = (list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset).coerceAtLeast(0)
                // Reveal the beginning of the answer without discarding all preceding progress.
                list.requestScrollToItem(output, -viewport / 2)
            }
            outputFocused = true
        }
    }
    return { readerOwned = true }
}
