package app.chud.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.chud.core.ConversationBlock
import app.chud.core.WritingDocument
import app.chud.core.provider.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*

/** Visit-only document view. Export uses the existing unlinked capture and Android's chosen URI. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NativeWritingDocument(
    block: ConversationBlock,
    document: WritingDocument,
    openLink: (String) -> Unit,
    close: () -> Unit,
    renderImage: @Composable (app.chud.core.ConversationImage) -> Unit = {},
    references: List<app.chud.core.MessageReference> = emptyList(),
    fileLinks: Set<String> = emptySet(),
    libraryTarget: WritingLibraryTarget? = null,
    loadLibrary: (suspend (WritingLibraryTarget, WritingLibraryVersion?) -> WritingLibraryObservation)? = null,
    saveTarget: WritingSaveTarget? = null,
    saves: WritingSaveSession? = null,
    loadHistory: (suspend (WritingLibraryTarget, String?) -> WritingLibraryHistory)? = null,
    loadHistorical: (suspend (WritingLibraryTarget, String?, WritingLibraryVersion) -> WritingLibraryHistorical)? = null,
    openHistoryLink: (String) -> Unit = openLink,
    readOnlyNotice: String? = null,
    windowTag: String = "writing_document",
    documentActions: @Composable () -> Unit = {},
    media: WritingDocumentMedia? = null,
) {
    val context = LocalContext.current
    val jobs = rememberCoroutineScope()
    val outline = remember { MarkdownOutline() }
    var showOutline by remember { mutableStateOf(false) }
    var capture by remember { mutableStateOf<ReplyFileCapture?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var sourcesOpen by remember { mutableStateOf(false) }
    var selectedSource by remember { mutableStateOf<app.chud.core.MessageReference?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    val editor = remember(document.key, if (document.key == null) document.index else 0, saveTarget?.node) { WritingEditorState() }
    var confirmDiscard by remember(editor) { mutableStateOf(false) }
    var leaveAfterDiscard by remember(editor) { mutableStateOf(false) }
    var confirmReload by remember(editor) { mutableStateOf(false) }
    var submitted by remember(editor) { mutableStateOf<String?>(null) }
    val readLibrary by rememberUpdatedState(loadLibrary)
    val target by rememberUpdatedState(libraryTarget)
    val library = remember { WritingLibrarySession { source, known -> requireNotNull(readLibrary)(source, known) } }
    val libraryBacked = loadLibrary != null && document.libraryFileId != null
    val sourceIdentity = libraryTarget?.copy(head = "")
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var libraryRefresh by remember { mutableIntStateOf(0) }
    SideEffect { library.bind(if (libraryBacked) libraryTarget else null) }
    DisposableEffect(library) { onDispose { library.bind(null) } }
    LaunchedEffect(libraryBacked, sourceIdentity, lifecycle, libraryRefresh) {
        if (libraryBacked) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { library.bind(target); library.refresh(); delay(15_000) }
        }
    }
    val chooseLocation = rememberLauncherForActivityResult(SaveReplyFile()) { uri ->
        val ready = capture
        if (uri == null || ready == null) { ready?.close(); capture = null; busy = false }
        else jobs.launch {
            try { ready.save(context, uri); notice = "Document downloaded." }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice = "Couldn’t save the document. Choose Download to try again." }
            finally { ready.close(); capture = null; busy = false }
        }
    }
    DisposableEffect(Unit) { onDispose { capture?.close(); capture = null } }
    val libraryObservation = library.observation.takeIf { library.target.sameLibraryBinding(libraryTarget) }
    val loadedBody = if (libraryBacked) libraryObservation?.content else document.content
    val loadedVersion = libraryObservation?.version
    SideEffect { editor.observe(loadedBody, loadedVersion) }
    val completion = saves?.completion
    LaunchedEffect(completion?.intent?.operation) {
        if (completion != null && saveTarget?.sameDocument(completion.intent.target) == true) {
            if (completion.intent.restoreVersion != null) { showHistory = false; libraryRefresh++ }
            else if (editor.active) submitted?.takeIf { writingBodyDigest(it) == completion.intent.submittedDigest }
                ?.let { editor.saved(it, completion.receipt ?: loadedVersion) }
        }
    }
    val body = if (editor.active) editor.field.text.toString() else loadedBody
    var headersExpanded by remember(document.key, editor.active) { mutableStateOf(!editor.active) }
    fun copyBody(value: String): String = app.chud.core.writingMarkdownForCopy(value).let { plain -> document.emailHeaders?.withBody(plain) ?: plain }
    val closeDocument = { if (editor.dirty) { leaveAfterDiscard = true; confirmDiscard = true } else close() }
    ExpandedMessageWindow(document.title?.takeIf { it.isNotBlank() } ?: if (document.variant == "email") "Email draft" else "Document",
        windowTag, closeDocument, actions = {
            if (libraryBacked) WorkspaceIconButton(WorkspaceGlyph.REFRESH, "Refresh document", { jobs.launch { library.refresh() } }, libraryTarget != null && !library.busy)
            WorkspaceIconButton(WorkspaceGlyph.COPY, "Copy document", { if (body != null) copyChatText(context, "ChatGPT document", copyBody(body)) }, body != null)
            WorkspaceIconButton(WorkspaceGlyph.DOWNLOAD, "Download document", {
                if (body != null && !busy) {
                    busy = true; notice = null
                    jobs.launch {
                        try {
                            val ready = ReplyFileCapture(context)
                            capture = ready
                            withContext(Dispatchers.IO) { ready.write((if (document.variant == "email") copyBody(body) else body).toByteArray(Charsets.UTF_8)) }
                            chooseLocation.launch(ReplySaveName((document.title?.takeIf { it.isNotBlank() } ?: "ChatGPT document") + ".md", "text/markdown"))
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { capture?.close(); capture = null; busy = false; notice = "Couldn’t prepare the document download." }
                    }
                }
            }, body != null && !busy)
        }) {
        if (busy || libraryBacked && library.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (document.variant == "email") {
            val email = document.emailHeaders
            if (email == null) Text("Email headers unavailable.", Modifier.padding(16.dp), style = MaterialTheme.typography.labelMedium)
            else if (email.text().isEmpty()) Text("No email headers provided.", Modifier.padding(16.dp), style = MaterialTheme.typography.labelMedium)
            else Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                TextButton(onClick = { headersExpanded = !headersExpanded }) { Text(if (headersExpanded) "Hide email headers" else "Show email headers") }
                if (headersExpanded) SelectionContainer {
                    WritingEmailHeaderRows(email, Modifier.fillMaxWidth().heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState()).testTag("writing_email_headers"))
                }
                if (editor.active) Text("Headers are read-only", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (libraryBacked) Text(library.error ?: if (libraryObservation != null) "Saved in Library" else if (libraryTarget == null)
            "This document is still arriving." else "Loading current document…", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium)
        notice?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium) }
        readOnlyNotice?.let { Text(it, Modifier.padding(16.dp), style = MaterialTheme.typography.labelMedium) }
        documentActions()
        if (libraryBacked && loadHistory != null && loadHistorical != null) TextButton(onClick = { showHistory = true }, enabled = libraryTarget != null) { Text("Version history") }
        if (saves != null && saveTarget != null) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!editor.active) TextButton(onClick = { loadedBody?.let { editor.open(it, loadedVersion) } }, enabled = loadedBody != null) { Text("Edit document") }
                else {
                    TextButton(onClick = editor::togglePreview) { Text(if (editor.preview) "Edit" else "Preview") }
                    TextButton(onClick = {
                        val snapshot = editor.field.text.toString(); submitted = snapshot
                        saves.save(saveTarget, editor.saveBase(), snapshot, if (!saveTarget.recordPresent) document.emailHeaders else null)
                    }, enabled = editor.dirty && !editor.remoteChanged && saves.ready && !saves.busy && saves.pending == null &&
                        (!libraryBacked || editor.version != null)) { Text("Save") }
                    TextButton(onClick = { if (editor.dirty) { leaveAfterDiscard = false; confirmDiscard = true } else editor.close() }) { Text("Stop editing") }
                }
            }
            if (editor.active) {
                Text(if (editor.dirty) "Unsaved changes" else "All changes saved", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                if (editor.remoteChanged) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("The current document changed. Your draft is preserved.", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { confirmReload = true }, enabled = loadedBody != null) { Text("Review current") }
                }
            }
            WritingSaveStatus(saves)
        } else if (document.pageLinked) Text("This document is managed as a Page. Editing isn’t available here yet.", Modifier.padding(16.dp), style = MaterialTheme.typography.labelMedium)
        else if (document.variant == "email" && !document.firstSaveReady) Text("Editing isn’t available for this email format yet.",
            Modifier.padding(16.dp), style = MaterialTheme.typography.labelMedium)
        if (editor.active && !editor.preview) {
            Column(Modifier.weight(1f).fillMaxWidth().imePadding()) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { editor.field.undoState.undo() }, enabled = editor.field.undoState.canUndo) { Text("Undo") }
                    TextButton(onClick = { editor.field.undoState.redo() }, enabled = editor.field.undoState.canRedo) { Text("Redo") }
                    TextButton(onClick = { editor.inline("**") }) { Text("Bold") }
                    TextButton(onClick = { editor.inline("*") }) { Text("Italic") }
                    TextButton(onClick = { editor.lines("## ") }) { Text("Heading") }
                    TextButton(onClick = { editor.lines("- ") }) { Text("List") }
                    TextButton(onClick = { editor.lines("> ") }) { Text("Quote") }
                }
                TextField(editor.field, Modifier.weight(1f).fillMaxWidth().testTag("writing_editor"),
                    lineLimits = TextFieldLineLimits.MultiLine(), textStyle = MaterialTheme.typography.bodyLarge,
                    colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            }
        } else {
        if (body != null && outline.headings.isNotEmpty()) TextButton(onClick = { showOutline = true }, Modifier.testTag("writing_contents")) { Text("Contents") }
        if (body == null && !libraryBacked) Text("Saved document unavailable. Refresh this conversation to try again.", Modifier.padding(16.dp))
        else if (body == null) Spacer(Modifier.weight(1f))
        else CompositionLocalProvider(LocalBringIntoViewSpec provides object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = offset
        }) { SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp)) {
            val exactBody = block.displayText?.substring(document.bodyStart, document.bodyEnd)?.removeSuffix("\n")?.removeSuffix("\r") == body
            val citations = if (!exactBody) emptyList() else block.citations.filter { it.start >= document.bodyStart && it.end <= document.bodyEnd }
                .map { it.copy(start = it.start - document.bodyStart, end = it.end - document.bodyStart) }
            if (libraryBacked && body == loadedBody && libraryTarget != null && loadedVersion != null && media != null)
                NativeWritingLibraryBody(body, WritingLibraryMediaSource(libraryTarget, loadedVersion), media, openLink, outline)
            else NativeMarkdown(body, openLink, fileLinks = if (libraryBacked || !exactBody) emptySet() else fileLinks,
                images = if (libraryBacked || !exactBody) emptyList() else block.markdownImages, imageAnchor = null, renderImage = renderImage,
                renderInlineImage = renderImage, citations = citations, openCitation = { index ->
                    references.getOrNull(index)?.let { selectedSource = it; sourcesOpen = true }
                }, outline = outline, writing = true,
                tableOwner = "writing:${libraryTarget?.message ?: saveTarget?.message ?: "view"}:${document.key ?: document.index}")
        } }
        if (references.any { it.isWebCitation }) TextButton(onClick = { selectedSource = null; sourcesOpen = true }) { Text("Reply sources") }
        }
    }
    if (confirmDiscard) AlertDialog(onDismissRequest = { confirmDiscard = false }, title = { Text("Keep editing?") },
        text = { Text("This document has unsaved changes. Save or download them before leaving to keep them.") },
        confirmButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false; editor.close(); if (leaveAfterDiscard) close() }) { Text("Discard changes") } })
    if (confirmReload) AlertDialog(onDismissRequest = { confirmReload = false }, title = { Text("Use current document?") },
        text = { Text("This replaces your local draft with the currently loaded document. Download your draft first if you want to keep both.") },
        confirmButton = { TextButton(onClick = { loadedBody?.let { editor.reload(it, loadedVersion) }; confirmReload = false }) { Text("Use current") } },
        dismissButton = { TextButton(onClick = { confirmReload = false }) { Text("Keep draft") } })
    if (sourcesOpen) ReplySources(references, selectedSource, openLink, { selectedSource = null }, { sourcesOpen = false })
    if (showHistory && loadHistory != null && loadHistorical != null) NativeWritingHistory(document, libraryTarget, loadHistory,
        loadHistorical, openHistoryLink, { showHistory = false }, saveTarget, saves, libraryObservation, { libraryRefresh++ }, library.busy)
    if (showOutline) AlertDialog(onDismissRequest = { showOutline = false }, title = { Text("Contents") }, text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            for (heading in outline.headings) TextButton(onClick = {
                showOutline = false
                jobs.launch { outline.anchors[heading.position]?.bringIntoView() }
            }, modifier = Modifier.fillMaxWidth().padding(start = ((heading.level - 1) * 8).coerceAtMost(32).dp)) { Text(heading.label, Modifier.fillMaxWidth()) }
        }
    }, confirmButton = { TextButton(onClick = { showOutline = false }) { Text("Close") } })
}

/** Shared readable fields, independent of the body editor's text and Undo history. */
@Composable
internal fun WritingEmailHeaderRows(headers: app.chud.core.WritingEmailHeaders, modifier: Modifier = Modifier, compact: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val fields = listOf("To" to headers.recipient, "Cc" to headers.cc, "Bcc" to headers.bcc, "Subject" to headers.subject)
        for ((label, value) in fields) if (!value.isNullOrEmpty() && (!compact || label == "To" || label == "Subject")) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(label, Modifier.widthIn(min = 48.dp), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun WritingSaveStatus(saves: WritingSaveSession) {
    val action = if (saves.pending?.intent?.restoreVersion != null) "Restore" else "Save"
    if (saves.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (!saves.ready || saves.pending != null || saves.notice != null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(saves.notice ?: when (saves.pending?.phase) {
                WritingSavePhase.UNKNOWN -> "Document $action needs checking."
                WritingSavePhase.READY -> "A document $action was prepared but not sent."
                WritingSavePhase.SAVED -> "Document change acknowledged. Finish checking its local state."
                null -> "Loading document change state…"
            }, style = MaterialTheme.typography.labelMedium)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (!saves.ready || saves.pending?.phase == WritingSavePhase.SAVED) TextButton(onClick = saves::restore, enabled = !saves.busy) { Text("Load document state") }
                if (saves.pending?.phase == WritingSavePhase.UNKNOWN) TextButton(onClick = saves::check, enabled = !saves.busy) { Text("Check $action") }
                if (saves.pending?.phase == WritingSavePhase.READY) TextButton(onClick = saves::cancelUnsent, enabled = !saves.busy) { Text("Cancel unsent $action") }
                if (saves.canReview) TextButton(onClick = saves::reviewCurrent) { Text("Review current document") }
                if (saves.pending == null && saves.ready && !saves.busy) TextButton(onClick = saves::dismissNotice) { Text("Dismiss") }
            }
        }
    }
}
