package app.chud.android

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class ReplyDraftSession {
    private val drafts = mutableMapOf<Pair<DraftConversation, String>, InlineReplyDraft>()
    private val replyPoints = mutableMapOf<DraftConversation, ReplyComposerPoint>()

    fun replyPoint(conversation: DraftConversation, head: String?): ReplyComposerPoint =
        replyPoints.getOrPut(conversation) { ReplyComposerPoint(head) }

    fun entry(conversation: DraftConversation, parent: String): InlineReplyDraft =
        drafts.getOrPut(conversation to parent) { InlineReplyDraft() }

    fun didSave(conversation: DraftConversation, parent: String, text: String?) {
        drafts.filter { (key, entry) -> key.first == conversation && (entry.savedParent == parent || key.second == parent && !entry.loaded) }
            .values.forEach { it.replaceSaved(text, parent) }
    }
}

internal class ReplyComposerPoint(head: String?, follow: Boolean = true) {
    var storageParent by mutableStateOf(head)
        private set
    var parent by mutableStateOf(head)
        private set
    var follows by mutableStateOf(follow)
        private set

    fun observe(thread: app.chud.core.provider.ProviderThread, head: String?) {
        if (follows && (parent == null || thread.hasAncestor(requireNotNull(parent), head))) follow(head)
    }

    fun follow(head: String?) {
        parent = head
        follows = true
        if (storageParent == null) storageParent = head
    }

    fun select(head: String, follow: Boolean) {
        storageParent = head
        parent = head
        follows = follow
    }
}

internal class InlineReplyDraft {
    val field = TextFieldState()
    var saved by mutableStateOf<String?>(null)
        private set
    var savedParent by mutableStateOf<String?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    fun recordSave(text: String, parent: String? = null) {
        saved = text
        savedParent = parent
    }

    fun replaceSaved(text: String?, parent: String? = null) {
        if (!loaded || field.text.contentEquals(saved.orEmpty())) field.setTextAndPlaceCursorAtEnd(text.orEmpty())
        saved = text
        savedParent = parent
        loaded = true
    }
}

internal fun copyChatText(context: Context, label: String, text: String) {
    val clip = ClipData.newPlainText(label, text)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DraftField(
    field: TextFieldState,
    placeholder: String,
    tag: String,
    action: WorkspaceGlyph,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
) {
    val host = LocalComposerExpansionHost.current
    TextField(
        state = field,
        modifier = modifier.fillMaxWidth().testTag(tag).onFocusChanged { host?.focus(field, it.isFocused) },
        enabled = enabled,
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = if (expanded) Int.MAX_VALUE else 5),
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = { Text(placeholder) },
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            disabledContainerColor = Color.Transparent,
        ),
        trailingIcon = if (expanded) null else {
            @Composable {
            Box(Modifier.padding(end = 4.dp)) {
                MekIconButton(action,actionLabel,onAction,enabled=actionEnabled)
            }
            }
        },
    )
}

/** Move one editor/control composition within its original window and coroutine context. */
@Composable
private fun ExpandableDraftComposer(
    field: TextFieldState,
    contextActions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.(Boolean, FocusRequester, () -> Unit, () -> Unit) -> Unit,
) {
    val host = LocalComposerExpansionHost.current
    val expanded = host?.current?.owner === field
    var selectionToRestore by remember(field) { mutableStateOf<Pair<String, TextRange>?>(null) }
    val focus = remember(field) { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun retainSelection() {
        // Layout focus loss can collapse a selection while the editor moves.
        // Restore only the selection, only if no concurrent dictation/edit changed its text.
        selectionToRestore = field.text.toString() to field.selection
    }
    val collapse: () -> Unit = { keyboard?.hide(); retainSelection(); host?.dismiss(field) }
    val close by rememberUpdatedState(collapse)
    val current by rememberUpdatedState(content)
    val contextControls by rememberUpdatedState(contextActions)
    val editor = remember(field) { movableContentOf<Boolean, () -> Unit> { large, open ->
        Column(if (large) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
            current(large, focus, open, { close() })
        }
        LaunchedEffect(large) {
            if (large) focus.requestFocus()
            withFrameNanos { }
            selectionToRestore?.let { (text, range) ->
                if (field.text.contentEquals(text)) field.edit { selection = range }
            }
            selectionToRestore = null
        }
    } }
    fun open() {
        if (host == null) return
        retainSelection()
        host.open(field, { close() }) {
            ExpandedMessageSurface("Message", "expanded_composer", close = { close() }) {
                contextControls()
                editor(true, ::open)
            }
        }
    }
    DisposableEffect(field, host) { onDispose { host?.forget(field) } }
    if (!expanded) {
        Column(Modifier.fillMaxWidth()) {
            contextActions()
            DraftComposer { editor(false, ::open) }
        }
    }
}

@Composable
private fun ComposerFooter(
    expanded: Boolean, expand: () -> Unit, enabled: Boolean,
    action: WorkspaceGlyph, label: String, actionEnabled: Boolean, onAction: () -> Unit,
    secondaryStop: (() -> Unit)? = null,
    stopEnabled: Boolean = true,
    actions: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) { actions() }
        if (secondaryStop != null) WorkspaceIconButton(WorkspaceGlyph.STOP, "Stop response", secondaryStop, stopEnabled)
        Box(Modifier.padding(end = 6.dp, bottom = 5.dp)) {
            if (expanded) MekIconButton(action,label,onAction,enabled=actionEnabled)
            else WorkspaceIconButton(WorkspaceGlyph.FULLSCREEN, "Expand message", expand, enabled && LocalComposerExpansionHost.current != null)
        }
    }
}

@Composable
private fun DraftComposer(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().mekPlate(role=MekPlateRole.FRAME,cut=13.dp),
        shape = MekCutShape(13.dp,uneven=true),
        color = Color.Transparent,
    ) { Column(Modifier.padding(4.dp)) { content() } }
}

@Composable
internal fun HomePromptBar(
    field: TextFieldState, send: (() -> Unit)? = null, sendEnabled: Boolean = true, sendBlockedReason: String? = null,
    contextActions: @Composable () -> Unit = {},
    actions: @Composable () -> Unit,
) {
    val context = LocalContext.current
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = 660.dp).fillMaxWidth()) {
            ExpandableDraftComposer(field, contextActions) { expanded, focus, expand, collapse ->
                val action = if (send == null) WorkspaceGlyph.COPY else WorkspaceGlyph.SEND
                val label = if (send == null) "Copy prompt draft" else "Send message"
                val enabled = field.text.isNotBlank() && sendEnabled
                val submit: () -> Unit = if (send == null) ({ copyChatText(context, "Prompt draft", field.text.toString()) })
                    else ({ send(); if (expanded) collapse() })
                DraftField(
                    field, "Message ChatGPT…", "home_composer",
                    action, label, actionEnabled = enabled, onAction = submit,
                    expanded = expanded,
                    modifier = Modifier.then(if (expanded) Modifier.weight(1f) else Modifier).focusRequester(focus),
                )
                if (field.text.isNotBlank() && !sendEnabled && sendBlockedReason != null)
                    Text(sendBlockedReason, Modifier.padding(horizontal = 8.dp).testTag("composer_send_status"), style = MaterialTheme.typography.bodySmall)
                ComposerFooter(expanded, expand, true, action, label, enabled, submit, actions = actions)
            }
        }
    }
}

/** Adopt an initially unconnected editor without replacing its input connection or selection. */
internal class HomePromptSession {
    private var owner: String? = null
    private var field = TextFieldState()
    fun forAccount(account: String?): TextFieldState {
        if (owner != null && owner != account) field = TextFieldState()
        owner = account
        return field
    }
}

@Composable
internal fun DraftReplyBar(
    drafts: BranchDraftStore,
    conversation: DraftConversation,
    currentParent: String?,
    editor: ReplyDraftSession,
    send: ((TextFieldState) -> Unit)? = null,
    sendEnabled: Boolean = true,
    sendLabel: String = "Send message",
    sendBlockedReason: String? = null,
    draftParent: String? = currentParent,
    queue: ((TextFieldState) -> Unit)? = null,
    queueEnabled: Boolean = true,
    stop: (() -> Unit)? = null,
    stopEnabled: Boolean = true,
    stopReplacesSend: Boolean = true,
    actions: @Composable (TextFieldState, Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val entry = remember(editor, conversation, draftParent) { draftParent?.let { editor.entry(conversation, it) } }
    var hasSaved by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var savedList by remember { mutableStateOf<List<BranchDraft>?>(null) }
    var target by remember { mutableStateOf<DraftTarget?>(null) }
    var retry by remember(currentParent) { mutableStateOf(0) }

    LaunchedEffect(drafts, conversation) {
        try {
            hasSaved = drafts.hasSaved(conversation)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Chud couldn’t check saved drafts."
        }
    }

    LaunchedEffect(drafts, conversation, entry, retry) {
        if (entry == null || draftParent == null || entry.loaded) return@LaunchedEffect
        entry.error = null
        try {
            entry.replaceSaved(drafts.read(conversation, draftParent)?.text, draftParent)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            entry.error = "Chud couldn’t load this draft."
        }
    }

    fun open(read: suspend () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                read()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Chud couldn’t open the draft."
            } finally {
                busy = false
            }
        }
    }

    if (entry != null || hasSaved || error != null) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp), contentAlignment = Alignment.BottomCenter) {
            Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(bottom = 8.dp)) {
                (entry?.error ?: error)?.let { Text(it, Modifier.padding(vertical = 5.dp), color = MaterialTheme.colorScheme.error) }
                if (entry != null && currentParent != null) {
                    val canSave = entry.loaded && !entry.busy && entry.field.text.isNotBlank() &&
                        (currentParent != entry.savedParent || !entry.field.text.contentEquals(entry.saved.orEmpty()))
                    val saveDraft: () -> Unit = {
                        entry.busy = true
                        entry.error = null
                        val text = entry.field.text.toString()
                        scope.launch {
                            try {
                                drafts.save(conversation, currentParent, text)
                                entry.recordSave(text, currentParent)
                                hasSaved = true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                entry.error = "Chud couldn’t save the draft."
                            } finally { entry.busy = false }
                        }
                    }
                    ExpandableDraftComposer(entry.field) { expanded, focus, expand, collapse ->
                        val useStop = stop != null && (stopReplacesSend || entry.field.text.isBlank())
                        val action = if (useStop) WorkspaceGlyph.STOP else if (send == null) WorkspaceGlyph.SAVE else WorkspaceGlyph.SEND
                        val actionLabel = if (useStop) "Stop response" else if (send == null) "Save draft" else sendLabel
                        val actionEnabled = if (useStop) stopEnabled else if (send == null) canSave else entry.loaded && entry.field.text.isNotBlank() && sendEnabled
                        val submit: () -> Unit = if (useStop) requireNotNull(stop) else if (send == null) saveDraft else ({ send(entry.field); if (expanded) collapse() })
                        DraftField(
                            field = entry.field,
                            tag = "reply_composer",
                            enabled = entry.loaded,
                            placeholder = "Message ChatGPT…",
                            action = action, actionLabel = actionLabel, actionEnabled = actionEnabled, onAction = submit,
                            expanded = expanded,
                            modifier = Modifier.then(if (expanded) Modifier.weight(1f) else Modifier).focusRequester(focus),
                        )
                        if (!useStop && entry.field.text.isNotBlank() && !sendEnabled && sendBlockedReason != null)
                            Text(sendBlockedReason, Modifier.padding(horizontal = 8.dp).testTag("composer_send_status"), style = MaterialTheme.typography.bodySmall)
                        ComposerFooter(expanded, expand, entry.loaded, action, actionLabel, actionEnabled, submit,
                            secondaryStop = stop.takeUnless { useStop }, stopEnabled = stopEnabled) { actions(entry.field, entry.loaded) }
                        if (send != null && entry.field.text.isNotBlank() && queue != null)
                            TextButton(enabled = entry.loaded && queueEnabled,
                                modifier = Modifier.testTag("queue_message").semantics { contentDescription = "Queue message" },
                                onClick = { queue(entry.field) }) { Text("Queue message") }
                    }
                }
                if (hasSaved || (entry != null && !entry.loaded && entry.error != null)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasSaved) {
                            TextButton(enabled = !busy, onClick = {
                                keyboard?.hide()
                                open { savedList = drafts.saved(conversation) }
                            }) {
                                Text("Saved drafts")
                            }
                        }
                        if (entry != null && entry.loaded && entry.saved != null && currentParent == entry.savedParent && entry.field.text.contentEquals(entry.saved.orEmpty())) {
                            Text("Draft saved", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        }
                        if (entry != null && !entry.loaded && entry.error != null) {
                            TextButton(onClick = { retry++ }) { Text("Retry draft") }
                        }
                    }
                }
            }
        }
    }

    savedList?.let { saved ->
        AlertDialog(
            onDismissRequest = { savedList = null },
            title = { Text("Saved drafts") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    items(saved, key = BranchDraft::parent) { draft ->
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                savedList = null
                                target = DraftTarget(draft.parent, draft)
                            }.padding(vertical = 12.dp),
                        ) {
                            Text(draft.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (draft.parent == currentParent) "Current reply point" else "Different reply point",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { savedList = null }) { Text("Close") } },
        )
    }

    target?.let { selected ->
        DraftEditor(
            saved = selected.saved,
            onCurrentParent = selected.parent == currentParent,
            save = {
                drafts.save(conversation, selected.parent, it)
                editor.didSave(conversation, selected.parent, it)
            },
            delete = {
                drafts.delete(conversation, selected.parent)
                editor.didSave(conversation, selected.parent, null)
            },
            onCommitted = {
                target = null
                open { hasSaved = drafts.hasSaved(conversation) }
            },
            onDismiss = { target = null },
        )
    }
}

private data class DraftTarget(val parent: String, val saved: BranchDraft?)
private enum class DraftConfirmation { DISCARD_CHANGES, DELETE_DRAFT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DraftEditor(
    saved: BranchDraft?,
    onCurrentParent: Boolean,
    save: suspend (String) -> Unit,
    delete: suspend () -> Unit,
    onCommitted: () -> Unit,
    onDismiss: () -> Unit,
) {
    val original = saved?.text.orEmpty()
    val field = remember { TextFieldState(initialText = original) }
    val scope = rememberCoroutineScope()
    var confirmation by remember { mutableStateOf<DraftConfirmation?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val changed = !field.text.contentEquals(original)

    fun requestDismiss() {
        if (!saving) {
            if (changed) confirmation = DraftConfirmation.DISCARD_CHANGES else onDismiss()
        }
    }

    fun commit(change: suspend () -> Unit) {
        saving = true
        error = null
        scope.launch {
            try {
                change()
                onCommitted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Chud couldn’t update this draft. Your edits are still here."
            } finally {
                saving = false
            }
        }
    }

    val confirming = confirmation
    if (confirming != null) {
        val deleting = confirming == DraftConfirmation.DELETE_DRAFT
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(if (deleting) "Delete saved draft?" else "Discard unsaved changes?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    if (deleting) commit(delete) else onDismiss()
                }) { Text(if (deleting) "Delete draft" else "Discard changes") }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Keep editing") } },
        )
    } else {
        AlertDialog(
            onDismissRequest = ::requestDismiss,
            title = { Text("Draft reply") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!onCurrentParent) Text("This draft is saved for a different reply point.")
                    OutlinedTextField(
                        state = field,
                        label = { Text("Reply draft") },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !saving,
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 6),
                    )
                    Text("Save on this device.", style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !saving && changed && field.text.isNotBlank(),
                    onClick = {
                        val text = field.text.toString()
                        commit { save(text) }
                    },
                ) { Text("Save draft") }
            },
            dismissButton = {
                if (saved != null) TextButton(enabled = !saving, onClick = { confirmation = DraftConfirmation.DELETE_DRAFT }) {
                    Text("Delete")
                }
                TextButton(enabled = !saving, onClick = ::requestDismiss) { Text("Close") }
            },
        )
    }
}
