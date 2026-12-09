package app.chud.android

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chud.core.provider.ModelCatalogue
import app.chud.core.provider.ProviderLibraryFile
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class ComposerDocumentSource { PHOTOS, FILES }

internal class ComposerControlsState(val address: ComposerAddress) {
    var loaded by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var choice by mutableStateOf<ComposerModelChoice?>(null)
    var files by mutableStateOf<List<ComposerAttachment>>(emptyList())
    var context by mutableStateOf(ComposerNewChatContext())
    var tool by mutableStateOf<app.chud.core.ComposerToolChoice?>(null)
    var error by mutableStateOf<String?>(null)
}

internal class ComposerSession(private val store: ComposerDraftStore) {
    private val entries = mutableMapOf<ComposerAddress, ComposerControlsState>()

    fun entry(address: ComposerAddress) = entries.getOrPut(address) { ComposerControlsState(address) }

    suspend fun snapshotOwner(address: ComposerAddress): String? = store.snapshotOwner(address)

    suspend fun load(entry: ComposerControlsState) {
        if (entry.loaded) return
        update(entry, "Chud couldn’t load the draft controls.") {
            val snapshot = store.read(entry.address)
            entry.choice = snapshot.choice
            entry.files = snapshot.attachments
            entry.context = snapshot.context
            entry.tool = snapshot.tool
            entry.loaded = true
        }
    }

    suspend fun choose(entry: ComposerControlsState, choice: ComposerModelChoice?): Boolean =
        update(entry, "Chud couldn’t save the model choice.") {
            store.choose(entry.address, choice)
            entry.choice = choice
        }

    suspend fun context(entry: ComposerControlsState, value: ComposerNewChatContext): Boolean =
        update(entry, "Chud couldn’t save the new-chat context.") {
            require(entry.address.conversation == null)
            store.context(entry.address, value)
            entry.context = value
        }

    suspend fun tool(entry: ComposerControlsState, value: app.chud.core.ComposerToolChoice?): Boolean =
        update(entry, "Chud couldn’t save the tool choice.") { store.tool(entry.address, value); entry.tool = value }

    suspend fun removeSentFiles(entry: ComposerControlsState, ids: List<String>) {
        for (id in ids) store.remove(entry.address, id)
        entry.files = entry.files.filterNot { it.id in ids }
    }

    suspend fun carryChoice(from: ComposerControlsState, address: ComposerAddress) {
        val choice = from.choice
        val tool = from.tool
        if (choice == null && tool == null) return
        val next = entry(address)
        while (next.busy) kotlinx.coroutines.delay(10)
        load(next)
        if (next.choice == null && choice != null) choose(next, choice)
        if (next.tool == null && tool != null) this.tool(next, tool)
    }

    suspend fun attach(entry: ComposerControlsState, documents: List<Uri>) {
        if (documents.isEmpty()) return
        update(entry, "Chud couldn’t stage the selected files.") {
            var failures = 0
            var oversized = false
            for (document in documents.distinct()) {
                try {
                    val attachment = store.attach(entry.address, document)
                    entry.files = entry.files + attachment
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: AttachmentTooLarge) {
                    failures++
                    oversized = true
                } catch (_: Exception) {
                    failures++
                }
            }
            if (failures != 0) {
                val summary = if (failures == 1) "One file couldn’t be staged." else "$failures files couldn’t be staged."
                entry.error = if (oversized) "$summary $ATTACHMENT_SIZE_MESSAGE" else summary
            }
        }
    }

    suspend fun remove(entry: ComposerControlsState, attachment: ComposerAttachment) {
        update(entry, "Chud couldn’t remove the attachment.") {
            store.remove(entry.address, attachment.id)
            entry.files = entry.files.filterNot { it.id == attachment.id }
        }
    }

    suspend fun stageImage(entry: ComposerControlsState, name: String, mime: String, open: () -> InputStream): Boolean =
        update(entry, "Chud couldn’t stage this image.") {
            val image = withContext(Dispatchers.IO) {
                open().use { store.stage(entry.address, name, mime, it) }
            }
            entry.files = entry.files + image
        }

    suspend fun stageLibraryFile(entry: ComposerControlsState, file: ProviderLibraryFile): Boolean =
        update(entry, "Chud couldn’t add this Library file.") {
            if (entry.files.filterIsInstance<ComposerAttachment.Local>().any {
                    it.upload?.let { receipt -> receipt.confirmed && receipt.fileId == file.fileId && receipt.libraryId == file.id } == true
                }
            ) return@update
            val reference = store.stageLibraryFile(entry.address, file)
            entry.files = (entry.files + reference).distinctBy(ComposerAttachment::id)
        }

    suspend fun uploadLibraryFile(
        entry: ComposerControlsState, file: ComposerAttachment.Local,
        workspace: NativeWorkspaceState, generation: Long,
        retryTransfer: Boolean = false,
    ) {
        update(entry, "Chud couldn’t complete the Library upload.") {
            var current = file
            suspend fun record(upload: AttachmentUpload) {
                current = store.updateUpload(entry.address, current, upload)
                entry.files = entry.files.map { if (it.id == current.id) current else it }
            }

            try {
                if (retryTransfer && current.upload?.fileId != null) {
                    val verified = workspace.checkLibraryUpload(entry.address, generation, checkNotNull(current.upload))
                    if (verified != null) {
                        record(AttachmentUpload(verified.fileId, verified.id, AttachmentUploadState.CONFIRMED))
                        return@update
                    }
                }
                if (current.upload == null || current.upload?.state == AttachmentUploadState.REFUSED || (retryTransfer && current.upload?.confirmed != true)) {
                    val body = store.uploadBody(entry.address, current)
                    try {
                        val result = workspace.uploadToLibrary(entry.address, generation, current, body, ::record)
                        check(current.upload?.fileId == result.fileId)
                        if (result.libraryId != null && current.upload?.libraryId == null) {
                            record(AttachmentUpload(result.fileId, result.libraryId))
                        }
                    } finally {
                        body.fill(0)
                    }
                }
                val pending = checkNotNull(current.upload)
                if (pending.fileId == null) {
                    entry.error = "The upload result is unknown. Review ChatGPT Library before replacing this attachment."
                    return@update
                }
                val verified = workspace.checkLibraryUpload(entry.address, generation, pending)
                if (verified != null) {
                    record(AttachmentUpload(verified.fileId, verified.id, AttachmentUploadState.CONFIRMED))
                } else {
                    entry.error = "Chud hasn’t confirmed this file in ChatGPT Library yet."
                }
            } catch (failure: LibraryUploadFailure) {
                if (failure.refused && current.upload?.state == AttachmentUploadState.ALLOCATION_UNKNOWN) {
                    record(AttachmentUpload(state = AttachmentUploadState.REFUSED))
                }
                entry.error = when {
                    failure.reason == "upload_checkpoint_unavailable" -> "Chud couldn’t keep the upload’s recovery data. Try again."
                    failure.reason == "upload_resume_unavailable" -> "This upload’s transfer receipt is unavailable. Check Library before replacing the attachment."
                    failure.code == 429 -> "ChatGPT’s upload limit was reached."
                    failure.refused -> "ChatGPT declined this upload. You can retry or choose another file."
                    current.upload?.fileId == null -> "The upload result is unknown. Review ChatGPT Library before replacing this attachment."
                    else -> "Chud couldn’t finish the upload. Check Library for this file."
                }
            } catch (timeout: TimeoutCancellationException) {
                entry.error = if (current.upload != null) "Upload timed out. Check Library for this file."
                    else "ChatGPT took too long to start the upload."
            } catch (failure: ProviderReadFailure) {
                entry.error = when {
                    failure.code == 401 || failure.code == 409 -> "Check your ChatGPT connection and try again."
                    failure.code == 429 -> "ChatGPT’s upload limit was reached."
                    current.upload != null -> "Chud couldn’t confirm the upload. Check Library for this file."
                    else -> "ChatGPT couldn’t start the Library upload."
                }
            }
        }
    }

    private suspend fun update(entry: ComposerControlsState, error: String, action: suspend () -> Unit): Boolean {
        if (entry.busy) return false
        entry.busy = true
        entry.error = null
        return try {
            action()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: AttachmentTooLarge) {
            entry.error = ATTACHMENT_SIZE_MESSAGE
            false
        } catch (_: Exception) {
            entry.error = error
            false
        } finally {
            entry.busy = false
        }
    }
}

@Composable
internal fun ComposerActions(
    entry: ComposerControlsState,
    session: ComposerSession,
    catalogue: ModelCatalogue?,
    chooseModel: (ComposerControlsState) -> Unit,
    attach: (ComposerControlsState, ComposerDocumentSource) -> Unit,
    camera: (ComposerControlsState) -> Unit,
    sketch: (ComposerControlsState) -> Unit,
    library: (ComposerControlsState) -> Unit,
    uploadLibraryFile: suspend (ComposerAttachment.Local) -> Unit,
    retryLibraryTransfer: suspend (ComposerAttachment.Local) -> Unit,
    dictation: DictationActions,
    browseProjects: (() -> Unit)? = null,
    tools: ComposerToolDirectory? = null,
    toolTarget: app.chud.core.provider.ComposerToolsTarget? = null,
    modelPicker: @Composable () -> Unit,
) = key(entry) {
    val scope = rememberCoroutineScope()
    var menuOpen by remember(entry) { mutableStateOf(false) }
    var uploadTarget by remember { mutableStateOf<ComposerAttachment.Local?>(null) }
    var uploadJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(session, entry) { session.load(entry) }
    LaunchedEffect(tools, toolTarget, entry.address.scope) { tools?.select(toolTarget) }
    LaunchedEffect(menuOpen) { if (menuOpen) tools?.refresh() }
    val toolCatalogue = tools?.snapshot?.takeIf { it.target == toolTarget }
    entry.tool?.let { selected ->
        val available = toolCatalogue?.tools?.firstOrNull { it.id == selected.id }
        Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(available?.title ?: selected.title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            if (available?.available != true) Text(if (available == null && tools?.busy == true) "Checking…" else "Unavailable here",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            WorkspaceIconButton(WorkspaceGlyph.CLOSE, "Clear tool choice", { scope.launch { session.tool(entry, null) } }, !entry.busy)
        }
    }
    if (entry.files.isNotEmpty()) {
        LazyRow(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            contentPadding = PaddingValues(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(entry.files, key = ComposerAttachment::id) { attachment ->
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val local = attachment as? ComposerAttachment.Local
                        val open = if (local != null && local.upload?.confirmed != true) {
                            Modifier.clickable(enabled = !entry.busy) { uploadTarget = local }
                        } else Modifier
                        Column(Modifier.widthIn(max = 156.dp).then(open).padding(vertical = 5.dp)) {
                            Text(attachment.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                            Text(
                                when {
                                    attachment is ComposerAttachment.Library -> "Library reference"
                                    local?.upload?.confirmed == true -> "Uploaded to Library"
                                    local?.upload?.state == AttachmentUploadState.REFUSED -> "Upload declined"
                                    local?.upload?.state == AttachmentUploadState.ALLOCATION_UNKNOWN -> "Upload unconfirmed"
                                    local?.upload != null -> "Check Library"
                                    else -> "Staged locally"
                                },
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        WorkspaceIconButton(WorkspaceGlyph.CLOSE, "Remove ${attachment.name}", {
                            scope.launch { session.remove(entry, attachment) }
                        }, enabled = !entry.busy)
                    }
                }
            }
        }
    }
    uploadTarget?.let { selected ->
        val supported = selected.byteCount in 1..LIBRARY_UPLOAD_MAX_BYTES.toLong()
        val check = selected.upload != null && selected.upload.state != AttachmentUploadState.REFUSED
        AlertDialog(
            onDismissRequest = { uploadTarget = null },
            title = { Text(selected.name) },
            text = { Text(when {
                selected.upload?.state == AttachmentUploadState.ALLOCATION_UNKNOWN -> "ChatGPT may have started this upload, but Chud has no file receipt. Review Library before removing this attachment and choosing a replacement. Checking won’t upload it again."
                check -> "Check ChatGPT Library for this file."
                supported -> "Save a copy of this file to your ChatGPT Library."
                else -> "Chud can upload files from 1 byte to 20 MiB."
            }) },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("composer_library_upload_confirm"), enabled = check || supported, onClick = {
                    uploadTarget = null
                    uploadJob = scope.launch {
                        try {
                            uploadLibraryFile(selected)
                        } finally {
                            uploadJob = null
                        }
                    }
                }) { Text(if (check) "Check Library" else "Upload to Library") }
            },
            dismissButton = {
                Row {
                    if (check) TextButton(onClick = {
                        uploadTarget = null
                        uploadJob = scope.launch { try { retryLibraryTransfer(selected) } finally { uploadJob = null } }
                    }, modifier = Modifier.testTag("composer_library_transfer_retry")) { Text("Retry transfer") }
                    TextButton(onClick = { uploadTarget = null }) { Text("Cancel") }
                }
            },
        )
    }
    entry.error?.let { error ->
        Text(error, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
        if (!entry.loaded) TextButton(onClick = { scope.launch { session.load(entry) } }) { Text("Retry draft controls") }
    }
    uploadJob?.let { job ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Contacting ChatGPT Library…", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { job.cancel() }) { Text("Cancel") }
        }
    }
    if (dictation.state.phase != DictationPhase.IDLE) {
        DictationStatusRow(dictation.state)
    } else {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 8.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                MekIconButton(WorkspaceGlyph.ATTACH,"Open composer actions",{ menuOpen = true },
                    enabled=entry.loaded&&!entry.busy,active=false)
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, modifier = Modifier.widthIn(min = 180.dp).testTag("composer_actions_menu")) {
                    DropdownMenuItem(text = { Text("Photos") }, leadingIcon = { WorkspaceIcon(WorkspaceGlyph.PHOTO) }, onClick = {
                        menuOpen = false
                        attach(entry, ComposerDocumentSource.PHOTOS)
                    })
                    DropdownMenuItem(text = { Text("Files") }, leadingIcon = { WorkspaceIcon(WorkspaceGlyph.FILE) }, onClick = {
                        menuOpen = false
                        attach(entry, ComposerDocumentSource.FILES)
                    })
                    DropdownMenuItem(text = { Text("Add from library") }, leadingIcon = { WorkspaceIcon(WorkspaceGlyph.FOLDER) }, onClick = {
                        menuOpen = false
                        library(entry)
                    })
                    if (tools != null) {
                        DropdownMenuItem(text = { Text("Automatic tools") }, trailingIcon = { if (entry.tool == null) Text("✓", Modifier.semantics { contentDescription = "Selected" }) },
                            onClick = { menuOpen = false; scope.launch { session.tool(entry, null) } }, enabled = !entry.busy)
                        toolCatalogue?.tools?.forEach { tool ->
                            DropdownMenuItem(text = {
                                Column {
                                    Text(tool.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val detail = if (tool.available) tool.description else when (tool.unavailable) {
                                        app.chud.core.provider.ComposerToolUnavailable.ACCOUNT -> "Unavailable for this account"
                                        app.chud.core.provider.ComposerToolUnavailable.MODEL -> "Unavailable for this model"
                                        app.chud.core.provider.ComposerToolUnavailable.MODE -> "Unavailable in this chat"
                                        app.chud.core.provider.ComposerToolUnavailable.TEMPORARY -> "Unavailable in Temporary Chat"
                                        null -> null
                                    }
                                    detail?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall) }
                                }
                            }, leadingIcon = { WorkspaceIcon(when (tool.id) { "picture_v2" -> WorkspaceGlyph.PHOTO; "search" -> WorkspaceGlyph.SEARCH; "note" -> WorkspaceGlyph.FILE; else -> WorkspaceGlyph.CHAT }) },
                                trailingIcon = { if (entry.tool?.id == tool.id) Text("✓", Modifier.semantics { contentDescription = "Selected" }) },
                                enabled = !entry.busy && tool.available,
                                onClick = { menuOpen = false; scope.launch { session.tool(entry, app.chud.core.ComposerToolChoice(tool.id, tool.title)) } })
                        }
                        if (toolCatalogue == null || tools.error != null) DropdownMenuItem(text = { Text(if (tools.busy) "Loading tools…" else "Refresh tools") },
                            enabled = !tools.busy && toolTarget != null, onClick = { tools.refresh(force = true) })
                    }
                    DropdownMenuItem(text = { Text("Camera") }, leadingIcon = { WorkspaceIcon(WorkspaceGlyph.CAMERA) }, onClick = {
                        menuOpen = false
                        camera(entry)
                    })
                    DropdownMenuItem(text = { Text("Sketch") }, leadingIcon = { WorkspaceIcon(WorkspaceGlyph.SKETCH) }, onClick = {
                        menuOpen = false
                        sketch(entry)
                    })
                    if (browseProjects != null) DropdownMenuItem(
                        text = { Text("Browse projects") },
                        leadingIcon = { WorkspaceIcon(WorkspaceGlyph.FOLDER) },
                        onClick = { menuOpen = false; browseProjects() },
                    )
                }
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f, fill = false)) {
                    TextButton(
                        onClick = { chooseModel(entry) },
                        enabled = entry.loaded && !entry.busy,
                        modifier = Modifier.testTag("composer_model_choice"),
                    ) {
                        val choice = entry.choice
                        val active = catalogue.activeModel(choice)
                        Column(horizontalAlignment = Alignment.End, modifier = Modifier.widthIn(max = 196.dp)) {
                            Text(active?.title ?: choice?.title ?: "Model", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val effortId = choice?.effort ?: active?.defaultEffort
                            val resolved = active?.effort(effortId)
                            val effort = resolved?.label ?: choice?.effortLabel
                            if (effort != null) Text(
                                if (active != null && resolved?.available != true) "$effort · unavailable" else effort,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        WorkspaceIcon(WorkspaceGlyph.EXPAND)
                    }
                    modelPicker()
                }
                WorkspaceIconButton(WorkspaceGlyph.MICROPHONE, "Dictate", dictation.start, enabled = dictation.enabled)
            }
        }
        if (entry.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
