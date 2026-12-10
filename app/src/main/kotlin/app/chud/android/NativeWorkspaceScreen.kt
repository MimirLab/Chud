package app.chud.android

import app.chud.core.textWithSources
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect

import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.media3.common.util.UnstableApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.chud.core.ChatGptDestination
import app.chud.core.ChatGptLink
import app.chud.core.ChatGptSettingsPage
import app.chud.core.ConversationMessage
import app.chud.core.replyGalleries
import app.chud.core.imagePreview
import app.chud.core.ConversationImage
import app.chud.core.provider.ProviderConversation
import app.chud.core.provider.ProviderModel
import app.chud.core.provider.ProviderThread
import app.chud.core.provider.writingLibraryTarget
import app.chud.core.provider.writingSaveTarget
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class CameraDraft(val session: ComposerSession, val entry: ComposerControlsState, val file: File)

@OptIn(UnstableApi::class)
@Composable
internal fun NativeWorkspaceScreen(
    workspace: NativeWorkspaceState,
    drafts: BranchDraftStore,
    signIn: () -> Unit,
    openExternal: (ChatGptLink.External) -> Boolean,
    audio: ReadAloudPlayback? = null,
    composerStore: ComposerDraftStore? = null,
    appearance: AppearancePreferences? = null,
    turnDatabase: String = "turn-outbox.db",
    conversationFollower: NativeConversationFollower? = null,
    shareLink: ((String) -> Unit)? = null,
) {
    NativeComposerExpansionHost {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var linkEntryOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val following = remember(workspace, conversationFollower) { conversationFollower ?: NativeConversationFollower(workspace) }
    val appearanceSettings = remember(context, appearance) { appearance ?: AppearancePreferences(context) }
    val keyboard = LocalSoftwareKeyboardController.current
    val account = workspace.accountScope
    val storage = remember(context, composerStore) { composerStore ?: ComposerDraftStore(context) }
    val generation = workspace.workspaceGeneration
    val turns = remember(workspace, turnDatabase) { NativeTurnSession(context, workspace, scope, turnDatabase) }
    val steering = remember(workspace, turnDatabase, following, turns) {
        NativeTurnSession(context, workspace, scope, "$turnDatabase.steering", steeringOnly = true,
            onInstructionAccepted = { request, thread -> turns.noteInstruction(request, thread); following.noteInstruction(request, thread) },
            streamTargetProvider = { thread -> turns.currentStreamTarget(thread) ?: following.currentStreamTarget(thread) })
    }
    val composer = remember(account, generation, storage) { ComposerSession(storage) }
    val queue = remember(workspace, turns, turnDatabase) { QueuedPromptSession(context, workspace, turns, scope, turnDatabase) }
    val regenerations = remember(workspace, turnDatabase) { RegenerationSession(context, workspace, scope,
        if (turnDatabase == "turn-outbox.db") "reply-regenerations.db" else "$turnDatabase.regenerations") {
            queue.ready && !queue.processing && !turns.occupied && !steering.occupied && !following.active
        } }
    LaunchedEffect(account, generation) { regenerations.bind(account, generation) }
    val deletions = remember(workspace, turns, steering, queue, regenerations, audio, turnDatabase) {
        ConversationDeleteSession(workspace, scope, ConversationDeleteJournal(context,
            if (turnDatabase == "turn-outbox.db") "conversation-deletions" else "$turnDatabase.deletions")) { owner, sessionGeneration, id ->
            workspace.applyConversationDeletion(owner, sessionGeneration, id)
            turns.conversationDeleted(owner, id)
            steering.conversationDeleted(owner, id)
            regenerations.conversationDeleted(owner, id)
            queue.conversationDeleted(owner, id)
            audio?.conversationDeleted(owner, id)
        }
    }
    LaunchedEffect(account, generation) { deletions.bind(account, generation) }
    DisposableEffect(deletions) { onDispose(deletions::dispose) }
    val temporarySaves = remember(workspace, turns, steering, regenerations, following, turnDatabase) {
        TemporaryChatSaveSession(workspace, scope, TemporaryChatSaveJournal(context,
            if (turnDatabase == "turn-outbox.db") "temporary-chat-save" else "$turnDatabase.temporary-save")) {
            !turns.occupied && !steering.occupied && !regenerations.occupied && !following.active
        }
    }
    LaunchedEffect(account, generation) { temporarySaves.bind(account, generation) }
    DisposableEffect(temporarySaves) { onDispose(temporarySaves::dispose) }
    val projectCreation = remember(workspace, turnDatabase) { NewProjectSession(workspace, scope,
        ProjectCreateJournal(context, if (turnDatabase == "turn-outbox.db") "project-actions" else "$turnDatabase.projects")) }
    LaunchedEffect(account, generation) { projectCreation.bind(account, generation) }
    val projectSources = remember(workspace, turnDatabase) { ProjectSourcesSession(workspace, scope,
        ProjectSourceJournal(context, if (turnDatabase == "turn-outbox.db") "project-source-actions" else "$turnDatabase.sources")) }
    LaunchedEffect(account, generation) { projectSources.bind(account, generation) }
    val shares = remember(workspace, turnDatabase) { ReplyShareSession(workspace, scope,
        ReplyShareJournal(context, if (turnDatabase == "turn-outbox.db") "reply-share-actions" else "$turnDatabase.shares")) }
    LaunchedEffect(account, generation) { shares.bind(account, generation) }
    val writingSaves = remember(workspace, turnDatabase) { WritingSaveSession(workspace, scope,
        WritingSaveJournal(context, if (turnDatabase == "turn-outbox.db") "writing-saves" else "$turnDatabase.writing-saves")) }
    LaunchedEffect(account, generation) { writingSaves.bind(account, generation) }
    DisposableEffect(writingSaves) { onDispose(writingSaves::dispose) }
    val branches = remember(workspace, turnDatabase) { BranchSession(workspace, scope) }
    LaunchedEffect(account, generation, composer) { branches.bind(account, generation, composer) }
    LaunchedEffect(turns.completed?.request?.operationId) {
        turns.completed?.request?.takeIf { it.configuration?.branchTarget != null }?.let { branches.saved(it.scope.conversation.conversation) }
    }
    LaunchedEffect(account, generation, composer) {
        val recovery = queue.restore(account, generation)
        turns.restore(account, generation, recovery?.composer ?: composer, recovery?.origin)
        queue.activate(account, generation)
    }
    val queueLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(account, generation, queue, queueLifecycle) {
        queueLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (!workspace.connectionOpen && regenerations.ready && !regenerations.occupied) queue.step()
                kotlinx.coroutines.delay(3_000)
            }
        }
    }
    LaunchedEffect(account, generation, composer) { steering.restore(account, generation, composer) }
    LaunchedEffect(account, generation, steering.pending?.request?.operationId) {
        while (steering.pending != null) {
            kotlinx.coroutines.delay(3_000)
            if (!steering.running && steering.pending?.state != app.chud.core.TurnState.READY) steering.checkResponse(allowTransmit = false)
        }
    }
    var modelTarget by remember(composer) { mutableStateOf<ComposerControlsState?>(null) }
    var renameTarget by remember(workspace, generation, workspace.selected?.id, workspace.selected?.shared) {
        mutableStateOf<ConversationTitleTarget?>(null)
    }
    var archiveTarget by remember(workspace, generation, workspace.selected?.id, workspace.selected?.shared) {
        mutableStateOf<ConversationArchiveTarget?>(null)
    }
    var fileTarget by remember { mutableStateOf<Pair<ComposerSession, ComposerControlsState>?>(null) }
    var cameraTarget by remember { mutableStateOf<CameraDraft?>(null) }
    var sketchTarget by remember(composer) { mutableStateOf<ComposerControlsState?>(null) }
    var libraryTarget by remember(composer) { mutableStateOf<ComposerControlsState?>(null) }
    var projectTarget by remember(composer) { mutableStateOf<ComposerControlsState?>(null) }
    var createProjectTarget by remember(composer) { mutableStateOf<ComposerControlsState?>(null) }
    var newChatFilesTarget by remember(composer) { mutableStateOf<ComposerControlsState?>(null) }
    var pluginsTarget by remember(composer) { mutableStateOf<ComposerControlsState?>(null) }
    LaunchedEffect(workspace.selected, workspace.projectsOpen, workspace.settingsPage, workspace.connectionOpen) {
        if (workspace.selected != null || workspace.projectsOpen || workspace.settingsPage != null || workspace.connectionOpen) {
            projectTarget = null; createProjectTarget = null; newChatFilesTarget = null; pluginsTarget = null
        }
    }
    var fileSelectionExpired by remember { mutableStateOf(false) }
    val receiveFiles: (List<Uri>) -> Unit = { documents ->
        val target = fileTarget
        fileTarget = null
        if (documents.isNotEmpty()) {
            if (target != null && target.first === composer && generation == workspace.workspaceGeneration) {
                scope.launch { composer.attach(target.second, documents) }
            } else {
                fileSelectionExpired = true
            }
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), receiveFiles)
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(), receiveFiles)
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
        val target = cameraTarget
        cameraTarget = null
        if (target == null) {
            if (captured) fileSelectionExpired = true
        } else if (!captured || target.session !== composer || generation != workspace.workspaceGeneration) {
            target.file.delete()
            if (captured) fileSelectionExpired = true
        } else {
            scope.launch {
                try {
                    composer.stageImage(target.entry, "Camera photo.jpg", "image/jpeg") {
                        val metadata = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(target.file.path, metadata)
                        check(metadata.outWidth > 0 && metadata.outHeight > 0 && metadata.outMimeType == "image/jpeg")
                        target.file.inputStream()
                    }
                } finally {
                    target.file.delete()
                }
            }
        }
    }
    fun chooseModel(entry: ComposerControlsState) {
        keyboard?.hide()
        modelTarget = entry
        workspace.openModels()
    }
    fun attachFiles(entry: ComposerControlsState, documentSource: ComposerDocumentSource) {
        if (fileTarget != null) return
        keyboard?.hide()
        fileTarget = composer to entry
        try {
            when (documentSource) {
                ComposerDocumentSource.PHOTOS -> photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                ComposerDocumentSource.FILES -> filePicker.launch(arrayOf("*/*"))
            }
        } catch (_: ActivityNotFoundException) {
            fileTarget = null
            entry.error = "Android couldn’t open the file picker."
        }
    }
    fun takePhoto(entry: ComposerControlsState) {
        if (cameraTarget != null) return
        keyboard?.hide()
        try {
            val directory = File(context.cacheDir, "composer-camera")
            check(directory.mkdirs() || directory.isDirectory)
            directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach(File::delete)
            val photo = File.createTempFile("photo-", ".jpg", directory)
            cameraTarget = CameraDraft(composer, entry, photo)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.composer.camera", photo)
            camera.launch(uri)
        } catch (_: Exception) {
            cameraTarget?.file?.delete()
            cameraTarget = null
            entry.error = "Chud couldn’t open the camera."
        }
    }
    val composerActions: @Composable (ComposerControlsState, TextFieldState, Boolean) -> Unit = { entry, field, editable ->
        val dictation = rememberComposerDictation(
            workspace, entry.address, generation, field,
            visible = !drawer.isOpen && workspace.settingsPage == null && !workspace.connectionOpen && !workspace.dot.isOpen && workspace.subagents.target == null &&
                renameTarget == null && archiveTarget == null && !deletions.dialog && !linkEntryOpen,
            enabled = editable && entry.loaded && !entry.busy,
            showError = { entry.error = it },
        )
        ComposerActions(
            entry, composer, workspace.modelCatalogue, ::chooseModel, ::attachFiles,
            camera = ::takePhoto,
            sketch = { selected ->
                keyboard?.hide()
                selected.error = null
                sketchTarget = selected
            },
            library = { selected ->
                keyboard?.hide()
                selected.error = null
                libraryTarget = selected
            },
            uploadLibraryFile = { file ->
                keyboard?.hide()
                composer.uploadLibraryFile(entry, file, workspace, generation)
            },
            retryLibraryTransfer = { file ->
                keyboard?.hide()
                composer.uploadLibraryFile(entry, file, workspace, generation, retryTransfer = true)
            },
            dictation = dictation,
            tools = workspace.composerTools,
            toolTarget = workspace.composerToolsTarget(entry),
            browseProjects = if (entry.address.conversation == null) ({ keyboard?.hide(); projectTarget = entry }) else null,
            modelPicker = {
                if (workspace.modelsOpen && modelTarget === entry) ComposerModelPicker(workspace, entry, composer)
            },
        )
    }
    val workspaceAudio = audio?.takeIf { it.belongsTo(account) }
    val conversationTitles = remember(workspace.conversations) {
        workspace.conversations.mapNotNull { item -> item.title?.let { item.id to it } }.toMap()
    }
    var activityOpen by remember(account, generation) { mutableStateOf(false) }
    val branchStatusVisible = turns.pending?.request?.takeIf { it.configuration?.branchTarget != null }?.scope?.conversation?.conversation != branches.draft?.id || branches.draft == null
    val activityCount = listOf(
        turns.occupied || turns.error != null || turns.completed != null && turns.visible(),
        steering.occupied || steering.error != null || steering.completed != null && steering.visible(),
        regenerations.pending != null || regenerations.error != null || regenerations.busy,
        queue.ready && queue.matchesScope(account, generation) && (queue.items.isNotEmpty() || queue.enqueuing || queue.error != null),
        projectSources.pending != null || projectSources.error != null,
        shares.unresolved || shares.error != null,
        account != null && (writingSaves.pending != null || writingSaves.notice != null || writingSaves.busy),
        account != null && (deletions.pending != null || deletions.error != null),
        account != null && (temporarySaves.pending != null || temporarySaves.error != null),
        branchStatusVisible && (branches.draft != null || branches.error != null || branches.busy),
        workspaceAudio?.let { it.current != null || it.queue.isNotEmpty() || it.queueError != null } == true,
    ).count { it }
    val editor = remember(account) { ReplyDraftSession() }
    val homePrompt = remember { HomePromptSession() }
    val promptDraft = remember(account) { homePrompt.forAccount(account) }
    val openHistory: () -> Unit = {
        keyboard?.hide()
        scope.launch { drawer.open() }
    }
    fun closeHistory() {
        keyboard?.hide()
        scope.launch { drawer.close() }
    }

    LaunchedEffect(audio, account, workspace.accountInvalidated) {
        if (account != null || workspace.accountInvalidated) audio?.restrictTo(account)
    }
    LaunchedEffect(workspace.needsSignIn) { if (workspace.needsSignIn && drawer.isOpen) drawer.close() }
    val mathWorker = remember(account, generation) { MathWorkerClient(context) }
    DisposableEffect(mathWorker) { onDispose(mathWorker::close) }
    val tableThread = workspace.thread
    val tableReader = remember(account, generation, tableThread?.id, appearanceSettings) {
        if (account != null && tableThread != null) TableLayoutReader(appearanceSettings.tables, account, tableThread.id, tableThread.privacy) else null
    }
    androidx.compose.runtime.SideEffect { tableThread?.let { tableReader?.updatePrivacy(it.privacy) } }
    CompositionLocalProvider(LocalMathWorker provides mathWorker, LocalTableLayoutPreferences provides appearanceSettings.tables,
        LocalTableLayoutReader provides tableReader,
        LocalWorkspaceActivity provides WorkspaceActivityAccess(activityCount) { keyboard?.hide(); activityOpen = true }) {
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ConversationHistoryDrawer(
                drawer = drawer,
                workspace = workspace,
                close = ::closeHistory,
                open = { item ->
                    if (workspace.selected?.id != item.id || workspace.thread == null) workspace.open(item)
                    closeHistory()
                },
                openProjects = {
                    closeHistory()
                    workspace.openProjects()
                },
                openProject = { project ->
                    closeHistory()
                    workspace.openProject(project)
                },
                openProjectChat = { project, item ->
                    closeHistory()
                    workspace.openProjectConversation(project, item)
                },
                openHome = {
                    closeHistory()
                    workspace.home()
                },
                openSettings = {
                    closeHistory()
                    workspace.showSettings(ChatGptSettingsPage.INDEX)
                },
                openDot = account?.let { { closeHistory(); keyboard?.hide(); workspace.subagents.close(); workspace.dot.open(it, generation) } },
                requestDelete = { item -> workspace.deleteTarget(item)?.let { closeHistory(); deletions.open(it) } },
                refresh = {
                    closeHistory()
                    workspace.refresh()
                },
            )
        },
    ) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize().testTag("workspace_surface")) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val pendingHome = turns.pending?.takeIf { turns.address?.conversation == null && turns.visible() }
                val thread = workspace.thread ?: pendingHome?.let {
                    ProviderThread(it.request.scope.conversation.conversation, "New chat", emptyList(), null, emptyMap())
                }
                val selected = workspace.selected ?: thread?.takeIf { pendingHome != null }?.let {
                    ReaderSelection(ChatGptLink.Conversation(it.id, null), it.title)
                }
                if (thread != null && account != null && selected != null) {
                    key(account, selected.link::class, thread.id) {
                        val images = remember(workspace, generation) {
                            ReplyImages(context) { target -> workspace.embeddedImage(target, generation) }
                        }
                        DisposableEffect(images) { onDispose { images.close() } }
                        NativeThreadScreen(
                            thread, selected.link, account, drafts, editor, openHistory, workspace::home,
                            { workspace.followLink(it, openExternal) },
                            workspaceAudio, conversationTitles, images,
                            composer, composerActions,
                            turns = turns,
                            steering = steering,
                            queue = queue,
                            composerStorage = storage,
                            loadReplyModels = { workspace.modelsForReplyDetails(account, generation) },
                            requestRename = {
                                keyboard?.hide()
                                renameTarget = workspace.titleTarget(thread.id)
                            },
                            requestArchive = {
                                keyboard?.hide()
                                archiveTarget = workspace.archiveTarget(thread.id)
                            },
                            requestDelete = workspace.readerDeleteTarget()?.let { target -> { keyboard?.hide(); deletions.open(target) } },
                            loading = workspace.loading,
                            error = workspace.error,
                            reload = workspace::reloadThread,
                            jump = workspace.messageJump,
                            completeJump = workspace::completeMessageJump,
                            following = following,
                            workspace = workspace,
                            projectSources = projectSources,
                            branches = branches,
                            regenerations = regenerations,
                            shares = shares,
                            writingSaves = writingSaves,
                            temporarySaves = temporarySaves,
                            generation = generation,
                        )
                    }
                } else if (workspace.projectsOpen && account != null) {
                    NativeProjects(workspace, openHistory)
                    if (workspaceAudio != null) ReadAloudQueueBar(workspaceAudio, conversationTitles)
                } else {
                    val title = selected?.let { it.title ?: "Conversation" }
                    WorkspaceHeader(title, openHistory, showHistory = !workspace.needsSignIn) {
                        if (selected != null) {
                            WorkspaceIconButton(WorkspaceGlyph.HOME, "Chat home", workspace::home)
                        } else {
                            if (account != null) {
                                WorkspaceIconButton(WorkspaceGlyph.ACCOUNT, "ChatGPT connection", workspace::showConnection)
                            }
                            WorkspaceIconButton(WorkspaceGlyph.SETTINGS, "Settings", { workspace.showSettings() },plated=true)
                        }
                    }
                    if (workspace.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (selected != null) {
                        workspace.error?.let {
                            ErrorStrip(it, onAction = workspace::reloadThread, action = "Retry")
                        }
                        Spacer(Modifier.weight(1f))
                    } else {
                        if (!workspace.connectionOpen) {
                            workspace.error?.let { ErrorStrip(it, workspace::refresh, action = "Retry connection") }
                        }
                        WorkspaceLanding(workspace, signIn, workspace::open)
                    }
                    if (workspaceAudio != null) ReadAloudQueueBar(workspaceAudio, conversationTitles)
                    if (selected == null) {
                        val entry = account?.let { remember(composer, account) { composer.entry(ComposerAddress(account)) } }
                        val sendBlock = when {
                            entry == null || account == null -> "Connect ChatGPT to send."
                            !queue.ready || !queue.matchesScope(account, generation) -> "Preparing saved messages…"
                            queue.processing -> "A queued message is sending."
                            turns.occupied -> "Review the pending message in Activity."
                            !regenerations.ready -> "Checking saved retries…"
                            regenerations.occupied -> "Review the pending retry in Activity."
                            !entry.loaded || entry.busy -> "Preparing the draft…"
                            !workspace.composerToolReady(entry) -> "The selected tool is unavailable. Choose another tool."
                            else -> null
                        }
                        HomePromptBar(promptDraft,
                            contextActions = {
                                NewChatContextBar(entry, entry?.let { workspace.modelCatalogue?.activeModel(it.choice)?.workMode } == true, workspace.plugins.items,
                                    project = { if (entry != null) { keyboard?.hide(); projectTarget = entry } },
                                    files = { if (entry != null) { keyboard?.hide(); newChatFilesTarget = entry } },
                                    selectPlugins = { if (entry != null) { keyboard?.hide(); pluginsTarget = entry } })
                            },
                            send = { if (entry != null) turns.send(entry, promptDraft, composer) },
                            sendEnabled = sendBlock == null, sendBlockedReason = sendBlock) {
                            if (entry != null) composerActions(entry, promptDraft, true)
                            else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                WorkspaceIconButton(WorkspaceGlyph.ADD, "Open composer actions", {}, enabled = false)
                                Text(if (workspace.loading) "Connecting…" else "Not connected",
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                WorkspaceIconButton(WorkspaceGlyph.MICROPHONE, "Dictate", {}, enabled = false)
                            }
                        }
                    }
                }
            }
        }
    }
    if (activityOpen) WorkspacePanel("Activity", { activityOpen = false }, "workspace_activity_panel") {
        if (activityCount == 0) Text("Nothing needs attention.", style = MaterialTheme.typography.bodyMedium)
        NativeTurnStatus(turns, queue::stopResponse, showDismiss = false)
        NativeTurnStatus(steering, showDismiss = false)
        RegenerationStatus(regenerations)
        NativeQueuedPrompts(queue, account, generation)
        ProjectSourceStatus(projectSources)
        ReplyShareStatus(shares)
        if (account != null && (writingSaves.pending != null || writingSaves.notice != null)) WritingSaveStatus(writingSaves)
        if (account != null) ConversationDeleteStatus(deletions)
        if (account != null) TemporaryChatSaveStatus(temporarySaves)
        if (branchStatusVisible) BranchStatus(branches)
        workspaceAudio?.takeIf { it.current != null || it.queue.isNotEmpty() || it.queueError != null }?.let { playback ->
            TextButton(onClick = { playback.showControls(); activityOpen = false }) { Text("Show audio controls") }
        }
    }
    }
    renameTarget?.takeIf(workspace::canEditTitle)?.let { target ->
        ConversationTitleDialog(workspace, target) { renameTarget = null }
    }
    archiveTarget?.takeIf(workspace::canChangeArchive)?.let { target ->
        ConversationArchiveDialog(workspace, target) { archiveTarget = null }
    }
    libraryTarget?.let { entry ->
        ComposerLibraryPicker(
            entry, composer,
            request = { cursor -> workspace.libraryFiles(entry.address.scope, generation, cursor) },
            dismiss = { libraryTarget = null },
        )
    }
    fun changeContext(entry: ComposerControlsState, value: ComposerNewChatContext, close: () -> Unit) {
        scope.launch {
            if (entry.address.scope != workspace.accountScope || generation != workspace.workspaceGeneration ||
                entry.address.conversation != null || workspace.selected != null || workspace.projectsOpen ||
                workspace.settingsPage != null || workspace.connectionOpen) return@launch
            if (composer.context(entry, value)) close()
        }
    }
    projectTarget?.let { entry ->
        NewChatProjectPicker(workspace.projectDirectory, entry.context.project,
            workspace.modelCatalogue?.activeModel(entry.choice)?.workMode == true, entry.busy,
            choose = { changeContext(entry, entry.context.copy(project = it)) { projectTarget = null } },
            create = { projectTarget = null; createProjectTarget = entry },
            close = { projectTarget = null }, error = entry.error)
    }
    createProjectTarget?.let { entry ->
        val workMode = workspace.modelCatalogue?.activeModel(entry.choice)?.workMode == true
        val value = projectCreation.pending
        val availability = value?.project?.id?.let(workspace.projectDirectory::availability)
        val canUse = availability?.let { !it.unavailable && it.details?.let { d -> if (workMode) d.supportsWork else d.chatCompatible } == true } == true
        NewProjectDialog(projectCreation, workMode, canUse,
            use = { created -> scope.launch {
                if (workspace.canCreateProject(entry.address.scope, generation) && composer.context(entry, entry.context.copy(project = created.project))) {
                    projectCreation.resolve(created); createProjectTarget = null
                }
            } },
            checkProjects = { createProjectTarget = null; projectTarget = entry }, close = { createProjectTarget = null })
    }
    pluginsTarget?.let { entry ->
        NewChatPluginPicker(workspace.plugins, entry.context.disabledPluginIds,
            workspace.modelCatalogue?.activeModel(entry.choice)?.workMode == true, entry.busy,
            apply = { changeContext(entry, entry.context.copy(disabledPluginIds = it)) { pluginsTarget = null } },
            close = { pluginsTarget = null }, error = entry.error)
    }
    newChatFilesTarget?.let { entry ->
        NewChatFilesPicker(entry,
            photos = { newChatFilesTarget = null; attachFiles(entry, ComposerDocumentSource.PHOTOS) },
            files = { newChatFilesTarget = null; attachFiles(entry, ComposerDocumentSource.FILES) },
            library = { newChatFilesTarget = null; libraryTarget = entry },
            remove = { scope.launch { composer.remove(entry, it) } }, close = { newChatFilesTarget = null })
    }
    sketchTarget?.let { entry ->
        ComposerSketch(busy = entry.busy, error = entry.error, close = { sketchTarget = null }) { strokes ->
            scope.launch {
                if (composer.stageImage(entry, "Sketch.png", "image/png") { sketchPng(strokes).inputStream() }) sketchTarget = null
            }
        }
    }
    if (workspace.connectionOpen) NativeConnectionDialog(workspace, workspace::closeConnection, signIn)
    ReplyShareDialog(shares, shareLink) { workspace.followLink(it, openExternal) }
    workspace.settingsPage?.let { page -> NativeSettingsDialog(workspace, page, appearanceSettings, signIn, openLink = { linkEntryOpen = true },
        requestDelete = deletions::open) }
    ConversationDeleteDialog(deletions)
    TemporaryChatSaveDialog(temporarySaves) { temporarySaves.close(); openHistory() }
    if (workspace.dot.isOpen) NativeDotWorkspace(workspace) { workspace.followLink(it, openExternal) }
    if (fileSelectionExpired) AlertDialog(
        onDismissRequest = { fileSelectionExpired = false },
        title = { Text("File selection expired") },
        text = { Text("Open the draft and select the files again.") },
        confirmButton = { TextButton(onClick = { fileSelectionExpired = false }) { Text("Close") } },
    )
    if (linkEntryOpen) NativeLinkEntry({ linkEntryOpen = false }) {
        linkEntryOpen = false
        workspace.followLink(app.chud.core.ChatGptDestination.browserAddress(it) ?: it)
    }
    workspace.linkNotice?.let { message ->
        AlertDialog(
            onDismissRequest = workspace::dismissLinkNotice,
            title = { Text("Link unavailable") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = workspace::dismissLinkNotice) { Text("Close") } },
        )
    }
    }
}

@Composable
private fun ColumnScope.NativeProjects(workspace: NativeWorkspaceState, openHistory: () -> Unit) {
    val project = workspace.selectedProject
    WorkspaceHeader(if (project == null) "Projects" else project.title ?: "Project conversations", openHistory) {
        WorkspaceIconButton(WorkspaceGlyph.HOME, "Chat home", workspace::home)
    }
    if (workspace.projectLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    workspace.projectError?.let { ErrorStrip(it, workspace::reloadProjects, "Retry") }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("native_project_list"), contentPadding = PaddingValues(14.dp)) {
        if (project == null) {
            items(workspace.projects, key = { it.id }) { item ->
                TextButton(onClick = { workspace.openProject(item) }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title ?: "Untitled project", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        WorkspaceIcon(WorkspaceGlyph.RIGHT)
                    }
                }
            }
            if (!workspace.projectLoading && workspace.projectError == null && workspace.projects.isEmpty()) item {
                Text("No projects in this workspace.", Modifier.padding(10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            items(workspace.projectConversations, key = { it.id }) { item ->
                ConversationLink(item, trailingArrow = true) { workspace.openProjectConversation(project, item) }
            }
            if (!workspace.projectLoading && workspace.projectError == null && workspace.projectConversations.isEmpty()) item {
                Text("No conversations in this project.", Modifier.padding(10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (workspace.projectCursor != null) item {
            TextButton(onClick = workspace::loadMoreProjects, enabled = !workspace.projectLoading) { Text("Load more") }
        }
    }
}

@Composable
private fun NativeLinkEntry(close: () -> Unit, open: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Open ChatGPT link") },
        text = {
            OutlinedTextField(
                url,
                { url = it },
                label = { Text("ChatGPT link") },
                singleLine = true,
                modifier = Modifier.testTag("chatgpt_link_input"),
            )
        },
        confirmButton = {
            TextButton(onClick = { open(url) }, enabled = url.isNotBlank()) { Text("Open in Chud") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun NativeConnectionDialog(workspace: NativeWorkspaceState, close: () -> Unit, signIn: () -> Unit) {
    val connected = workspace.accountScope != null
    AlertDialog(
        onDismissRequest = close,
        title = { Text("ChatGPT connection") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(androidx.compose.ui.res.stringResource(R.string.chud_identity))
                Text(androidx.compose.ui.res.stringResource(R.string.chud_service_credit))
            when {
                workspace.loading -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Checking your ChatGPT session")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                workspace.error != null -> Text(workspace.error.orEmpty())
                connected -> Text("Connected to ChatGPT")
                else -> Text("Sign in to load your chats in Chud.")
            }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !workspace.loading,
                onClick = {
                    if (connected) {
                        workspace.checkConnection()
                    } else {
                        close()
                        signIn()
                    }
                },
            ) { Text(if (connected) "Check connection" else "Continue with ChatGPT") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun WorkspaceHeader(
    title: String?,
    openHistory: () -> Unit,
    showHistory: Boolean = true,
    actions: @Composable () -> Unit = {},
) {
    MekToolbar(brand=title==null,
        leading=if(showHistory)({WorkspaceIconButton(WorkspaceGlyph.HISTORY,"Open history",openHistory,plated=true)})else null,
        title={
            if(title==null)ChudWordmark()
            else Column {
                Text(title,Modifier.testTag("workspace_title").semantics{heading()},style=MaterialTheme.typography.titleMedium,
                    fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text("Chud · parody client", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },actions={WorkspaceActivityButton(); actions()})
}

@Composable
private fun ColumnScope.WorkspaceLanding(
    workspace: NativeWorkspaceState,
    signIn: () -> Unit,
    open: (ProviderConversation) -> Unit,
) {
    Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp).testTag("workspace_landing"), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 380.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (workspace.needsSignIn) {
                Text(androidx.compose.ui.res.stringResource(R.string.chud_identity),
                    style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(androidx.compose.ui.res.stringResource(R.string.chud_service_credit),
                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(16.dp))
            if (workspace.needsSignIn) {
                Text("Connect ChatGPT", style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(8.dp))
                Text("Sign in to load your chats in Chud.", textAlign = TextAlign.Center)
                Spacer(Modifier.height(14.dp))
                Button(onClick = signIn) { Text("Continue with ChatGPT") }
                TextButton(onClick = workspace::checkConnection, enabled = !workspace.loading) { Text("Check connection") }
            } else {
                Text(
                    "Wot’s the plan?",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge,
                    fontFamily = ChudStencilFont,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text("Start a chat. Build something.",style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant,textAlign=TextAlign.Center)
                if (workspace.conversations.isNotEmpty()) {
                    Spacer(Modifier.height(32.dp))
                    Column(Modifier.fillMaxWidth()) {
                        MekSectionLabel("Recent chats",Modifier.padding(bottom=10.dp).semantics { heading() })
                        workspace.conversations.take(3).forEach { conversation ->
                            ConversationLink(conversation, trailingArrow = true) { open(conversation) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorStrip(message: String, onAction: () -> Unit, action: String) {
    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(message, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onAction) { Text(action) }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ColumnScope.NativeThreadScreen(
    thread: ProviderThread,
    destination: ChatGptLink.Reader,
    account: String,
    drafts: BranchDraftStore,
    editor: ReplyDraftSession,
    openHistory: () -> Unit,
    openHome: () -> Unit,
    openLink: (String) -> Unit,
    audio: ReadAloudPlayback?,
    conversationTitles: Map<String, String>,
    images: ReplyImages,
    composer: ComposerSession,
    composerActions: @Composable (ComposerControlsState, TextFieldState, Boolean) -> Unit,
    turns: NativeTurnSession,
    steering: NativeTurnSession,
    queue: QueuedPromptSession,
    composerStorage: ComposerDraftStore,
    loadReplyModels: suspend () -> List<ProviderModel>,
    requestRename: () -> Unit,
    requestArchive: () -> Unit,
    requestDelete: (() -> Unit)?,
    loading: Boolean,
    error: String?,
    reload: () -> Unit,
    jump: MessageJump?,
    completeJump: (MessageJump, Boolean) -> Unit,
    following: NativeConversationFollower,
    workspace: NativeWorkspaceState,
    projectSources: ProjectSourcesSession,
    branches: BranchSession,
    regenerations: RegenerationSession,
    shares: ReplyShareSession,
    writingSaves: WritingSaveSession,
    temporarySaves: TemporaryChatSaveSession,
    generation: Long,
) {
    val shared = destination is ChatGptLink.SharedConversation || destination is ChatGptLink.SharedPost
    val branchDraft = workspace.branchDraft?.takeIf { it.id == thread.id }
    val sourceConversation = branchDraft?.target?.reply?.conversation ?: thread.id
    val conversationPath = when (destination) {
        is ChatGptLink.Conversation -> destination.projectId?.let { "g/$it/c/${thread.id}" } ?: "c/${thread.id}"
        is ChatGptLink.SharedConversation -> if (destination.workspaceLink) "share/e/${thread.id}" else "share/${thread.id}"
        is ChatGptLink.SharedPost -> "s/${thread.id}"
    }
    // Storage identity stays fixed while typing, selecting files or dictating. The
    // submission point can follow descendants without re-encrypting staged files.
    val reply = remember(editor, account, thread.id, shared) {
        if (shared) ReplyComposerPoint(thread.selectedHead, false) else editor.replyPoint(DraftConversation(account, thread.id), thread.selectedHead)
    }
    var alternateHead by rememberSaveable { mutableStateOf(reply.parent.takeIf { !reply.follows && it != thread.selectedHead }) }
    val head = alternateHead?.takeIf(thread::hasNode) ?: thread.selectedHead
    LaunchedEffect(temporarySaves, thread.id, head) { temporarySaves.view(thread.id, head) }
    DisposableEffect(temporarySaves, thread.id) { onDispose { temporarySaves.view(null, null) } }
    val currentCopyContext by rememberUpdatedState(Triple(account, generation, sourceConversation to head))
    val branchTargets = remember(thread, head, shared, branchDraft) { if (shared || branchDraft != null) emptyMap() else thread.branchTargets(head) }
    LaunchedEffect(thread.id, head, thread.projectId) {
        projectSources.view(if (shared || branchDraft != null) null else thread.id, head)
        branches.view(if (shared) null else thread.id, head)
        regenerations.view(if (shared || branchDraft != null) null else thread.id, head)
        shares.view(if (shared || branchDraft != null) null else thread.id, head)
        if (!shared && branchDraft == null) thread.projectId?.let(projectSources::refresh)
    }
    DisposableEffect(projectSources, thread.id) { onDispose { projectSources.view(null, null) } }
    DisposableEffect(branches, thread.id) { onDispose { branches.view(null, null) } }
    DisposableEffect(regenerations, thread.id) { onDispose { regenerations.view(null, null) } }
    DisposableEffect(shares, thread.id) { onDispose { shares.view(null, null) } }
    LaunchedEffect(regenerations.completed?.request?.operationId) {
        if (regenerations.published && regenerations.completed?.request?.configuration?.conversationId == thread.id) alternateHead = null
    }
    val replyParent = reply.storageParent
    val replyPoint = reply.parent
    val priorControls = replyParent?.let { composer.entry(ComposerAddress(account, thread.id, it)) }
    var submittedEarlierParent by remember { mutableStateOf<String?>(null) }
    var editedBranch by remember { mutableStateOf<app.chud.core.PromptEdit?>(null) }
    LaunchedEffect(thread, head, replyPoint, reply.follows) { reply.observe(thread, head) }
    LaunchedEffect(turns.completed?.request?.operationId) {
        if (submittedEarlierParent != null && turns.completed?.request?.parentMessageId == submittedEarlierParent) {
            alternateHead = null
            // Editing a prompt changes the reader's branch, not the separate
            // ordinary draft's intended continuation.
            if (turns.completed?.request?.configuration?.promptEdit == null) reply.follow(thread.selectedHead)
            submittedEarlierParent = null
        }
    }
    LaunchedEffect(turns.occupied, turns.completed?.request?.operationId, editedBranch) {
        val edit = editedBranch
        if (edit != null && !turns.occupied) {
            if (turns.completed?.request?.configuration?.promptEdit != edit) {
                alternateHead = edit.head.takeUnless { it == thread.selectedHead }
                submittedEarlierParent = null
            }
            editedBranch = null
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(account, generation, thread.id, shared, alternateHead, turns.occupied, regenerations.occupied, lifecycle, workspace.settingsPage, workspace.connectionOpen, workspace.dot.isOpen) {
        if (!shared && branchDraft == null && alternateHead == null && !turns.occupied && !regenerations.occupied && workspace.settingsPage == null && !workspace.connectionOpen && !workspace.dot.isOpen) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            following.watch(account, generation, thread.id)
        }
    }
    val watching = following.watching(account, generation, thread.id)
    val followed = following.target?.takeIf { watching && !shared && alternateHead == null && it.scope == account && it.conversation == thread.id &&
        thread.acceptsFollowPreview(it.prompt, it.head) }
    val externallyActive = watching && !turns.occupied && alternateHead == null && !shared && following.active
    val knownTask = thread.steeringTarget() != null || turns.currentStreamTarget(thread) != null || following.currentStreamTarget(thread) != null
    val activeTask = !shared && alternateHead == null && knownTask && thread.origin in setOf("tpp", "flora") &&
        (externallyActive || turns.occupied && turns.pending?.state != app.chud.core.TurnState.READY && turns.visible() && turns.remoteConversation == thread.id)
    val instructionMode = activeTask && replyPoint?.let { thread.hasAncestor(it, head) } == true
    var detailsNode by remember(head) { mutableStateOf<String?>(null) }
    var branchesOpen by remember { mutableStateOf(false) }
    var toolsOpen by remember { mutableStateOf(false) }
    var findOpen by rememberSaveable { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val readingKey = if (shared) conversationPath else thread.id
    val keyboard = LocalSoftwareKeyboardController.current
    val marks = remember(context, account, readingKey, generation) { NativeReadingMark(context, account, readingKey, thread.privacy) }
    val subagents = workspace.subagents
    val agentTarget = subagents.target
    val agentVisit = subagents.visit
    LaunchedEffect(account, generation, thread, head, shared, agentTarget, agentVisit) {
        if (agentTarget != null) {
            val selectedSource = withContext(Dispatchers.Default) { !shared && thread.includesSelectedSubagentSource(agentTarget, head) }
            subagents.validate(agentVisit, account, generation, agentTarget, selectedSource)
        }
    }
    DisposableEffect(subagents, account, generation, thread.id) {
        onDispose {
            if (subagents.matches(account, generation) && subagents.target?.conversation == thread.id) subagents.close()
        }
    }
    val openAgent: ((app.chud.core.provider.ProviderActivity) -> Boolean)? = if (shared) null else { item ->
        val source = runCatching { thread.subagentSource(item, head) }.getOrNull()
        if (source == null || workspace.accountScope != account || workspace.workspaceGeneration != generation) false
        else { keyboard?.hide(); subagents.open(account, generation, source, item.title, thread.subagentTask(source)); true }
    }
    if (agentTarget != null) NativeSubagent(subagents, externallyActive || turns.transmitting || regenerations.busy, openLink)
    androidx.compose.runtime.SideEffect { marks.updatePrivacy(thread.privacy) }
    androidx.compose.runtime.DisposableEffect(audio, account, sourceConversation, generation) {
        if (!shared) audio?.enterConversation(account, sourceConversation)
        onDispose { if (!shared) audio?.leaveConversation(account, sourceConversation) }
    }
    val downloadFile = rememberReplyFileDownload(workspace, generation)
    val baseMessages = remember(thread, head) { thread.visibleMessages(head) }
    val canvasReferences = remember(thread, head) { thread.canvasDocuments(head) }
    val canvasGroups = remember(canvasReferences) { canvasReferences.groupBy { it.anchor } }
    val editDrafts = remember(account, generation, thread.id) { mutableMapOf<String, PromptEditDraft>() }
    var activeEdit by remember(account, generation, thread.id) { mutableStateOf<PromptEditDraft?>(null) }
    activeEdit?.let { draft ->
        val workEdit = draft.target.mode == app.chud.core.PromptEditMode.WORK_FOLLOWUP
        val reviewHead = if (workEdit) thread.selectedHead else draft.target.head
        val updatedTarget = thread.promptEdit(draft.target.node, reviewHead)
        val updatedMessage = thread.visibleMessages(reviewHead).firstOrNull { it.id == draft.target.node }?.takeIf { updatedTarget != null }
        val compatibleModel = workspace.modelCatalogue?.activeModel(priorControls?.choice)?.workMode?.let { it == workEdit } != false
        NativePromptEdit(draft, current = thread.canSubmitEdit(draft.target),
            canSend = queue.ready && queue.matchesScope(account, generation) && !queue.processing && compatibleModel &&
                !turns.occupied && !regenerations.occupied && !externallyActive && priorControls?.loaded == true && !priorControls.busy,
            modelNotice = if (compatibleModel) null else "Choose a ${if (workEdit) "Work" else "Chat"} model in the composer to edit this prompt.",
            updated = updatedMessage, review = {
                if (updatedTarget != null && updatedMessage != null) {
                    val replacement = PromptEditDraft(updatedTarget, updatedMessage)
                    replacement.field.edit { replace(0, length, draft.field.text.toString()) }
                    editDrafts[draft.target.node] = replacement
                    activeEdit = replacement
                }
            },
            dismiss = { activeEdit = null }, send = {
                priorControls?.let { entry ->
                    alternateHead = draft.target.submissionParent
                    submittedEarlierParent = draft.target.submissionParent
                    editedBranch = draft.target
                    turns.send(entry, draft.field, composer, promptEdit = draft.target)
                    activeEdit = null
                }
            })
    }
    val activityRequest = turns.pending?.request ?: turns.completed?.request
    val pending = turns.pending?.request
    val previewBranch = pending != null && (thread.acceptsTurnPreview(pending.operationId, pending.parentMessageId, turns.providerMessageIds, head, turns.verifiedInstructions) ||
        (turns.address?.conversation == null && thread.id == pending.scope.conversation.conversation && thread.heads.isEmpty()))
    val regenerationTarget = regenerations.pending?.request?.configuration?.regeneration?.takeIf { regenerations.visible() }
    val regenerationPreview = regenerationTarget != null && (regenerations.messages.isNotEmpty() || regenerations.activityRows.isNotEmpty())
    val incoming = if (regenerationPreview) regenerations.messages.filterNot(ConversationMessage::isHidden)
        else if (previewBranch && turns.visible()) turns.messages.filterNot(ConversationMessage::isHidden)
        else if (followed != null) following.messages.filterNot(ConversationMessage::isHidden) else emptyList()
    val questionIncoming = if (followed != null && !turns.occupied) following.messages else if (previewBranch && turns.visible()) turns.messages.filter { message ->
        message.authorRole != "user" || message.sourceMessageId in turns.providerMessageIds ||
            (message.sourceMessageId == pending?.operationId && turns.pending?.state == app.chud.core.TurnState.ACKNOWLEDGED)
    }.map { it.copy(blocks = emptyList(), generation = null, terminal = false) } else emptyList()
    val questions = remember(thread, head, questionIncoming) { thread.pendingQuestions(head, questionIncoming) }
    val forms = remember(account, thread.id) { mutableMapOf<String, QuestionFormState>() }
    val currentQuestions = questions.firstOrNull().takeUnless { shared }
    val form = currentQuestions?.let { forms.getOrPut(it.request.itemId) { QuestionFormState(it.request) } }

    var historicalActivity by remember(account, thread.id, head) { mutableStateOf<Map<String?, List<app.chud.core.provider.ActivityRow>>>(emptyMap()) }
    var historicalClocks by remember(account, thread.id, head) { mutableStateOf<Map<String?, app.chud.core.provider.ActivityClock>>(emptyMap()) }
    LaunchedEffect(thread, head) {
        val (rows, clocks) = withContext(Dispatchers.Default) { thread.activityGroups(head) to thread.activityClocks(head) }
        historicalActivity = rows; historicalClocks = clocks
    }
    val followedActivityPrompt = remember(thread, head, followed?.prompt) { followed?.let { thread.activityPromptId(it.prompt, head) } }
    val messages = remember(baseMessages, incoming, regenerationPreview, regenerationTarget) {
        val base = if (regenerationPreview) baseMessages.take(baseMessages.indexOfFirst { it.id == regenerationTarget?.promptNode } + 1) else baseMessages
        val updated = incoming.associateBy(ConversationMessage::sourceMessageId)
        base.map { previous -> updated[previous.sourceMessageId]?.copy(id = previous.id, parent = previous.parent) ?: previous } +
            incoming.filter { item -> base.none { it.sourceMessageId == item.sourceMessageId } }
    }
    val galleries = remember(messages, shared) { messages.replyGalleries(includeLibraryPreviews = shared) }
    // The reading view outlives lazy-row recycling, but never its source or workspace.
    var expandedPrompt by remember(account, thread.id, generation) { mutableStateOf<ExpandedPromptView?>(null) }
    var expandedDocument by remember(account, thread.id, generation) { mutableStateOf<ExpandedWritingView?>(null) }
    var expandedCanvas by remember(account, thread.id, generation) { mutableStateOf<app.chud.core.provider.CanvasTarget?>(null) }
    val canvasView = expandedCanvas?.let { selected ->
        canvasReferences.firstOrNull { it.target.sameCanvasBinding(selected) }?.let { origin ->
            canvasReferences.lastOrNull { it.target.document == origin.target.document }
        }
    }
    LaunchedEffect(canvasReferences, expandedCanvas) { if (expandedCanvas != null && canvasView == null) expandedCanvas = null }
    canvasView?.let { current ->
        key(account, generation, thread.id, current.target.document) {
            NativeCanvasDocument(current, { target, known -> workspace.canvasDocument(account, generation, target, known) },
                openLink, { expandedCanvas = null })
        }
    }
    val writingPreviewPermits = remember(account, sourceConversation, generation) { kotlinx.coroutines.sync.Semaphore(4) }
    val promptView = expandedPrompt?.takeIf { selected -> messages.any(selected::matches) }
    LaunchedEffect(messages, expandedPrompt) { if (expandedPrompt != null && promptView == null) expandedPrompt = null }
    val galleryStates = remember(account, thread.id, generation) { mutableMapOf<String, ReplyGalleryState>() }
    var activeGallery by remember(account, thread.id, generation) { mutableStateOf<String?>(null) }
    val galleryGroups = remember(galleries) { galleries.map { (anchor, sources) -> (sources.first().galleryId ?: anchor) to sources }.toMap() }
    val imageGroups = remember(galleryGroups) { galleryGroups.flatMap { (identity, sources) ->
        sources.map { (it.node to it.image.assetPointer) to identity }
    }.toMap() }
    LaunchedEffect(galleryGroups.keys) { if (activeGallery !in galleryGroups) activeGallery = null }
    activeGallery?.let { anchor ->
        val sources = galleryGroups[anchor]
        if (sources != null && head != null) ReplyGalleryViewer(images, sources, { source ->
            EmbeddedImageTarget(account, sourceConversation, head, source.node, source.message, source.image.assetPointer, shared, source.image.file, post = thread.sharedPost)
        }, "ChatGPT image", galleryStates.getOrPut(anchor) { ReplyGalleryState(sources.first().key) },
            save = { source ->
                source.image.file?.let { file ->
                    activeGallery = null
                    downloadFile(GeneratedFileTarget(account, sourceConversation, head, source.node, source.message, file, shared, post = thread.sharedPost))
                }
            }) { activeGallery = null }
    }

    val showActivity = !shared && turns.visible() && (incoming.isNotEmpty() ||
        (turns.completed != null && baseMessages.any { it.authorRole == "assistant" && it.sourceMessageId == turns.completedMessageId }))
    messages.firstOrNull { it.id == detailsNode && it.authorRole == "assistant" }?.let { inspected ->
        ReplyDetailsDialog(inspected.generation, loadReplyModels) { detailsNode = null }
    }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = latestMessageStart(messages.size))
    val ownEdit = (turns.pending?.request ?: turns.completed?.request)?.takeIf {
        it.configuration?.promptEdit != null && it.configuration?.conversationId == thread.id && turns.visible()
    }
    val editReaderNavigated = FocusEditedTurn(ownEdit, turns.completedMessageId.takeIf { turns.completed?.request?.operationId == ownEdit?.operationId }, list, messages)
    var followedSubmission by remember { mutableStateOf<String?>(null) }
    val pendingLive = turns.pending?.request?.takeIf { it.configuration?.promptEdit == null && turns.visible() }
    LaunchedEffect(pendingLive?.operationId) { pendingLive?.let { followedSubmission = it.operationId } }
    val ownLive = (pendingLive ?: turns.completed?.request?.takeIf { it.operationId == followedSubmission })?.takeIf {
        !shared && it.configuration?.promptEdit == null && turns.visible() &&
            (it.configuration?.conversationId == thread.id || it.configuration?.conversationId == null &&
                (turns.remoteConversation == thread.id || it.scope.conversation.conversation == thread.id))
    }
    val liveReaderNavigated = FocusLiveTurn(ownLive, list, messages)
    val readerNavigated = { editReaderNavigated(); liveReaderNavigated() }
    val onReaderScroll by rememberUpdatedState(readerNavigated)
    val readingScroll = remember { object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && available != Offset.Zero) onReaderScroll()
            return Offset.Zero
        }
    } }
    LaunchedEffect(thread, jump) {
        if (jump == null) return@LaunchedEffect
        readerNavigated()
        val location = thread.locateVisibleMessage(jump.id, head)
        if (location != null) {
            alternateHead = location.head.takeUnless { it == thread.selectedHead }
            list.requestScrollToItem(location.index)
        }
        completeJump(jump, location != null)
    }
    val latestHidden by remember(list, messages.lastIndex) {
        derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it < messages.lastIndex } == true }
    }
    val matches = remember(messages, query) {
        if (query.isBlank()) emptyList() else messages.indices.filter { index ->
            messages[index].blocks.any { it.displayText?.contains(query, ignoreCase = true) == true }
        }
    }
    WorkspaceHeader(thread.title ?: "Conversation", openHistory) {
        WorkspaceIconButton(WorkspaceGlyph.HOME, "Chat home", openHome)
        Box {
            WorkspaceIconButton(WorkspaceGlyph.OPTIONS, "Reading tools", { toolsOpen = true },plated=true)
            DropdownMenu(expanded = toolsOpen, onDismissRequest = { toolsOpen = false }) {
                DropdownMenuItem(text = { Text("Refresh conversation") }, enabled = !loading, onClick = {
                    toolsOpen = false
                    reload()
                })
                if (!shared && branchDraft == null) DropdownMenuItem(text = { Text("Rename chat") }, enabled = !loading, onClick = {
                    toolsOpen = false
                    requestRename()
                })
                if (!shared && branchDraft == null) thread.temporarySaveTarget(head)?.let { saveTarget ->
                    DropdownMenuItem(text = { Text("Save temporary chat") },
                        enabled = !loading && !turns.occupied && !steering.occupied && !regenerations.occupied && !following.active,
                        onClick = { toolsOpen = false; temporarySaves.open(saveTarget) })
                }
                if (!shared && branchDraft == null && thread.archived != null) DropdownMenuItem(
                    text = { Text(if (thread.archived == true) "Restore chat" else "Archive chat") },
                    enabled = !loading,
                    onClick = {
                        toolsOpen = false
                        requestArchive()
                    },
                )
                if (!shared && branchDraft == null && requestDelete != null) DropdownMenuItem(text = { Text("Delete chat", color = MaterialTheme.colorScheme.error) }, enabled = !loading, onClick = {
                    toolsOpen = false; requestDelete()
                })
                if (form != null) DropdownMenuItem(text = { Text("Answer ChatGPT’s question") }, modifier = Modifier.testTag("reopen_questions"), onClick = {
                    toolsOpen = false; form.expanded = true
                })
                DropdownMenuItem(text = { Text("Find in conversation") }, onClick = { toolsOpen = false; findOpen = true })
                for (forward in listOf(false, true)) {
                    val next = if (forward) {
                        messages.indices.firstOrNull { it > list.firstVisibleItemIndex && messages[it].authorRole == "user" }
                    } else {
                        messages.indices.lastOrNull { it < list.firstVisibleItemIndex && messages[it].authorRole == "user" }
                    }
                    DropdownMenuItem(
                        text = { Text(if (forward) "Next prompt" else "Previous prompt") }, enabled = next != null,
                        onClick = { toolsOpen = false; readerNavigated(); next?.let { scope.launch { list.scrollToItem(it) } } },
                    )
                }
                DropdownMenuItem(text = { Column {
                    Text("Save reading position")
                    if (!thread.privacy.permitsAutomaticPersistence) Text("For this visit", style = MaterialTheme.typography.labelSmall)
                } }, enabled = messages.isNotEmpty(), onClick = {
                    toolsOpen = false
                    messages.getOrNull(list.firstVisibleItemIndex)?.let { marks.save(it.id, list.firstVisibleItemScrollOffset) }
                })
                val mark = marks.position
                val index = messages.indexOfFirst { it.id == mark?.first }
                DropdownMenuItem(text = { Text("Return to saved position") }, enabled = index >= 0, onClick = {
                    toolsOpen = false
                    readerNavigated()
                    if (mark != null && index >= 0) scope.launch { list.scrollToItem(index, mark.second) }
                })
                if (mark != null) DropdownMenuItem(text = { Text("Clear saved position") }, onClick = { toolsOpen = false; marks.clear() })
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Copy conversation link") }, onClick = {
                    toolsOpen = false
                    copyChatText(context, "ChatGPT conversation link", ChatGptDestination.HOME + conversationPath)
                })
            }
        }
    }
    if (shared) Text("Shared conversation", Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (thread.heads.size > 1) {
        Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 12.dp)) {
            TextButton(
                onClick = { branchesOpen = true },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            ) {
                Text(if (head == null) "Branches" else if (head !in thread.heads) "Earlier reply" else "Branch ${thread.heads.indexOf(head) + 1}")
                Text(" ▾")
            }
            DropdownMenu(expanded = branchesOpen, onDismissRequest = { branchesOpen = false }) {
                thread.heads.forEachIndexed { index, option ->
                    DropdownMenuItem(
                        text = { Text(if (option == thread.selectedHead) "Current branch" else "Branch ${index + 1}") },
                        onClick = {
                            branchesOpen = false
                            readerNavigated()
                            if (ownEdit != null && turns.occupied) {
                                submittedEarlierParent = null
                                editedBranch = null
                                alternateHead = option
                            } else alternateHead = option.takeUnless { it == thread.selectedHead }
                            reply.select(option, option == thread.selectedHead)
                            scope.launch { list.scrollToItem(latestMessageStart(thread.visibleMessages(option).size)) }
                        },
                    )
                }
            }
        }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (watching && (externallyActive || following.notice != null)) Text(following.notice ?: if (following.connected) "ChatGPT is responding · Live" else "Connecting to the active reply…",
        Modifier.padding(horizontal = 18.dp, vertical = 4.dp).testTag("conversation_follow_status"),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    error?.let { ErrorStrip(it, onAction = reload, action = "Retry refresh") }
    if (findOpen) {
        AlertDialog(onDismissRequest = { findOpen = false }, title = { Text("Find in conversation") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, label = { Text("Search text") }, singleLine = true)
                if (query.isNotBlank()) Text(if (matches.isEmpty()) "No matching messages" else "${matches.size} matching messages")
            }
        }, confirmButton = {
            TextButton(enabled = matches.isNotEmpty(), onClick = {
                findOpen = false
                readerNavigated()
                val next = matches.firstOrNull { it > list.firstVisibleItemIndex } ?: matches.first()
                scope.launch { list.scrollToItem(next) }
            }) { Text("Go to match") }
        }, dismissButton = { TextButton(onClick = { findOpen = false }) { Text("Close") } })
    }
    if (messages.isEmpty() && canvasReferences.isEmpty()) Text(if (head == null && thread.heads.isNotEmpty()) "Choose a branch to view its messages." else "No visible messages.",
        Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Box(Modifier.fillMaxWidth().weight(1f).nestedScroll(readingScroll)) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().testTag("native_message_list"),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            if (messages.isEmpty() && historicalActivity[null]?.isNotEmpty() == true) item("unanchored-activity") {
                NativeActivityTimeline(historicalActivity.getValue(null), false, openLink,
                    clock = historicalClocks[null] ?: app.chud.core.provider.ActivityClock(), openAgent = openAgent)
            }
            if (messages.isEmpty() && canvasGroups[null]?.isNotEmpty() == true) item("unanchored-canvas") {
                canvasGroups.getValue(null).forEach { reference -> NativeCanvasCard(reference) { expandedCanvas = reference.target } }
            }
            itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                if (index == 0) canvasGroups[null]?.forEach { reference -> NativeCanvasCard(reference) { expandedCanvas = reference.target } }
                if (index == 0) historicalActivity[null]?.let { NativeActivityTimeline(it, false, openLink, Modifier.padding(bottom = 12.dp),
                    clock = historicalClocks[null] ?: app.chud.core.provider.ActivityClock(), openAgent = openAgent) }
                val target = ReadAloudTarget(account, sourceConversation, message.sourceMessageId)
                val currentAudio = audio?.current?.takeIf { it.target == target && it.node == message.id && !shared }
                val ownsPlayback = currentAudio != null && remember(message, currentAudio.revision) {
                    message.readAloudRevision() == currentAudio.revision
                }
                val playbackAction = when {
                    !ownsPlayback -> ReplyPlaybackAction.PLAY
                    audio?.captureState == AudioCaptureState.FAILED -> ReplyPlaybackAction.RETRY
                    audio?.playRequested == true -> ReplyPlaybackAction.PAUSE
                    else -> ReplyPlaybackAction.RESUME
                }
                val playAudio: ((Boolean) -> Unit)? = if (!shared && audio != null && message.speechEligible && message.authorRole == "assistant" &&
                    incoming.none { it.sourceMessageId == message.sourceMessageId } &&
                    message.blocks.any { !it.displayText.isNullOrBlank() }
                ) { queued ->
                    scope.launch {
                        val revision = withContext(Dispatchers.Default) { message.readAloudRevision() }
                        val item = ReadAloudItem(
                            target,
                            revision,
                            "${thread.title ?: "Conversation"} · Message ${index + 1}",
                            node = message.id,
                            privacy = thread.privacy,
                            threadTitle = thread.title,
                        )
                        when {
                            queued -> audio.enqueue(item)
                            audio.current?.matches(item) == true -> audio.toggle()
                            else -> audio.play(item)
                        }
                    }
                } else null
                ConversationTurn(
                    message, { href ->
                        val file = message.files.firstOrNull { it.href == href }
                        if (file != null && head != null) {
                            val anchor = imageGroups[message.id to file.href]
                            val source = galleryGroups[anchor]?.firstOrNull { it.node == message.id && it.image.assetPointer == file.href }
                            if (file.imagePreview() != null && anchor != null && source != null) {
                                galleryStates.getOrPut(anchor) { ReplyGalleryState(source.key) }.selected = source.key
                                activeGallery = anchor
                            } else downloadFile(GeneratedFileTarget(account, sourceConversation, head, message.id, message.sourceMessageId, file, shared, post = thread.sharedPost))
                        } else openLink(href)
                    }, playbackAction, playAudio,
                    downloadAttachment = if (head != null && incoming.none { it.sourceMessageId == message.sourceMessageId }) {
                        { attachment ->
                            if (attachment.reference != null) downloadFile(AttachmentFileTarget(account, sourceConversation, head,
                                message.id, message.sourceMessageId, attachment, shared, post = thread.sharedPost))
                        }
                    } else null,
                    imageAnchor = galleries[message.id]?.firstOrNull()?.image,
                    renderImage = { asset ->
                        val gallery = galleries[message.id]
                        if (head != null && gallery != null && gallery.first().image == asset) {
                            ReplyGallery(images, gallery, { source ->
                                EmbeddedImageTarget(account, sourceConversation, head, source.node, source.message,
                                    source.image.assetPointer, shared, source.image.file, post = thread.sharedPost)
                            }, if (message.authorRole == "user") "Image attachment" else "ChatGPT image",
                                galleryStates.getOrPut(gallery.first().galleryId ?: message.id) { ReplyGalleryState(gallery.first().key) },
                                { activeGallery = gallery.first().galleryId ?: message.id })
                        }
                    },
                    renderInlineImage = { asset ->
                        val anchor = imageGroups[message.id to asset.assetPointer]
                        val gallery = galleryGroups[anchor]
                        val source = gallery?.firstOrNull { it.node == message.id && it.image.assetPointer == asset.assetPointer }
                        if (head != null && anchor != null && source != null) ReplyInlineImage(images,
                            EmbeddedImageTarget(account, sourceConversation, head, source.node, source.message, asset.assetPointer, shared, asset.file, post = thread.sharedPost), asset) {
                            galleryStates.getOrPut(anchor) { ReplyGalleryState(source.key) }.selected = source.key
                            activeGallery = anchor
                        }
                    },
                    readDocument = { _, document -> expandedDocument = ExpandedWritingView(message.id, message.sourceMessageId, document.key, document.index) },
                    copyReply = if (!shared && head != null) {
                        {
                            val expected = Triple(account, generation, sourceConversation to head)
                            val content = currentWritingReplyCopy(message, sourceConversation, head) { target, known ->
                                workspace.writingLibrary(account, generation, target, known)
                            }
                            check(currentCopyContext == expected)
                            content
                        }
                    } else null,
                    libraryPreview = if (!shared) { document ->
                        NativeWritingPreview(if (head != null) message.writingLibraryTarget(sourceConversation, head, document) else null,
                            writingPreviewPermits, expandedDocument == null && activeGallery == null,
                            load = { target, known -> workspace.writingLibraryPreview(account, generation, target, known) }, openLink = openLink)
                    } else null,
                    editPrompt = if (!shared && branchDraft == null && !turns.occupied && !regenerations.occupied && !externallyActive && incoming.none { it.sourceMessageId == message.sourceMessageId })
                        thread.promptEdit(message.id, head)?.let { target -> {
                            val saved = editDrafts[message.id]
                            val draft = if (saved == null || saved.field.text.isBlank()) PromptEditDraft(target, message)
                                else saved
                            editDrafts[message.id] = draft
                            activeEdit = draft
                        } } else null,
                    sourceAction = if (!shared && branchDraft == null && incoming.none { it.sourceMessageId == message.sourceMessageId })
                        thread.replyActionTarget(message.id, head)?.takeIf { it.project != null && it.source.canSave }?.let { target ->
                            { ProjectSourceAction(projectSources, target) }
                        } else null,
                    branchAction = if (!shared && incoming.none { it.sourceMessageId == message.sourceMessageId })
                        branchTargets[message.id]?.let { target ->
                            { BranchAction(branches) { branches.create(target, priorControls?.choice) } }
                        } else null,
                    shareAction = if (!shared && branchDraft == null && incoming.none { it.sourceMessageId == message.sourceMessageId })
                        branchTargets[message.id]?.let { target -> { ReplyShareAction(shares, target) } } else null,
                    retryAction = if (!shared && branchDraft == null && message.completion == app.chud.core.CompletionDisposition.FAILED && incoming.none { it.sourceMessageId == message.sourceMessageId })
                        remember(thread, head, message.id) { thread.regenerationTarget(message.id, head) }?.let { target ->
                            { RegenerateAction(regenerations, !turns.occupied && !externallyActive && !steering.occupied) { regenerations.retry(target, priorControls?.choice) } }
                        } else null,
                    readPrompt = { content -> expandedPrompt = ExpandedPromptView(message, content) },
                ) {
                    keyboard?.hide()
                    detailsNode = message.id
                }
                if (showActivity && message.sourceMessageId == activityRequest?.operationId) {
                    key(activityRequest?.operationId) {
                        NativeActivityTimeline(turns.activityRows, turns.transmitting, openLink, Modifier.padding(top = 12.dp),
                            clock = turns.activityClock, finished = turns.completed != null, openAgent = openAgent)
                    }
                } else if (regenerationPreview && message.id == regenerationTarget?.promptNode) {
                    NativeActivityTimeline(regenerations.activityRows, regenerations.busy, openLink, Modifier.padding(top = 12.dp), clock = regenerations.activityClock, openAgent = openAgent)
                } else if (followed != null && (message.id == followedActivityPrompt || followedActivityPrompt == null && message.sourceMessageId == followed.prompt)) {
                    key(followedActivityPrompt ?: followed.prompt) { NativeActivityTimeline(following.activityRows, externallyActive, openLink, Modifier.padding(top = 12.dp),
                        clock = following.activityClock, openAgent = openAgent) }
                } else historicalActivity[message.id]?.let { rows ->
                    key(message.id) { NativeActivityTimeline(rows, false, openLink, Modifier.padding(top = 12.dp),
                        clock = historicalClocks[message.id] ?: app.chud.core.provider.ActivityClock(), openAgent = openAgent) }
                }
                canvasGroups[message.id]?.forEach { reference ->
                    key(reference.target.node, reference.target.document) { NativeCanvasCard(reference) { expandedCanvas = reference.target } }
                }
            }
        }
        if (latestHidden) {
            FilledTonalIconButton(
                onClick = { scope.launch { list.animateScrollToItem(messages.lastIndex) } },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                    .semantics { contentDescription = "Jump to latest message" },
            ) { WorkspaceIcon(WorkspaceGlyph.DOWN) }
        }
    }
    if (audio != null) {
        ReadAloudQueueBar(audio, conversationTitles)
    }
    if (!shared) {
        val questionEntry = remember(composer, account, thread.id, head) {
            head?.let { composer.entry(ComposerAddress(account, thread.id, it)) }
        }
        val entry = remember(composer, account, thread.id, replyParent) {
            replyParent?.let { composer.entry(ComposerAddress(account, thread.id, it)) }
        }
        val queueDependency = turns.pending?.request?.takeIf { turns.visible() && turns.remoteConversation == thread.id }
            ?.let { QueueDependency.Local(it.scope, it.operationId) }
            ?: thread.queuedReplyAnchor()?.let { QueueDependency.Remote(it) }
        val queueHere = alternateHead == null && (externallyActive || turns.occupied && turns.visible() && turns.remoteConversation == thread.id) &&
            replyPoint?.let { thread.hasAncestor(it, head) } == true && queueDependency != null
        var questionModels by remember(account, thread.id) { mutableStateOf<List<ProviderModel>>(emptyList()) }
        LaunchedEffect(questionEntry, currentQuestions?.request?.model) {
            if (questionEntry != null && currentQuestions != null) {
                composer.load(questionEntry)
                try { questionModels = loadReplyModels() }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { /* Submission keeps the normal scoped catalogue check. */ }
            }
        }
        if (currentQuestions != null && form != null) {
            val requested = currentQuestions.request
            val selectedModel = questionEntry?.choice?.model ?: requested.model
            val selectedEffort = questionEntry?.choice?.effort ?: requested.effort?.takeIf { questionEntry?.choice == null }
            val model = questionModels.firstOrNull { it.id == selectedModel }
            val label = listOfNotNull(model?.title ?: selectedModel, model?.effort(selectedEffort)?.label).joinToString(" · ").takeIf(String::isNotBlank)
            val answerSession = if (activeTask) steering else turns
            NativeQuestions(currentQuestions, form, canSend = queue.ready && queue.matchesScope(account, generation) &&
                !queue.processing && questionEntry?.loaded == true && !questionEntry.busy &&
                !regenerations.occupied && (activeTask || !externallyActive && !steering.occupied) && answerSession.canAnswerQuestion(requested),
                taskModel = label, refresh = reload, send = { reply -> if (questionEntry != null) answerSession.answerQuestion(questionEntry, composer, reply) },
                blockedReason = when {
                    !queue.ready || !queue.matchesScope(account, generation) -> "Checking saved requests…"
                    queue.processing -> "A queued message is sending."
                    questionEntry?.loaded != true || questionEntry.busy -> "Loading answer controls…"
                    regenerations.occupied -> "A retry needs attention in Activity."
                    steering.occupied && !activeTask -> "An instruction needs attention in Activity."
                    externallyActive && !activeTask -> "Wait for the current response to finish."
                    !answerSession.canAnswerQuestion(requested) -> "A saved request needs attention in Activity."
                    else -> null
                })
        }
        run {
            if (instructionMode) Text("Send an instruction to the running task", Modifier.padding(horizontal = 18.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (replyPoint != null && replyPoint != head) Text("Draft at an earlier reply point", Modifier.padding(horizontal = 18.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val sendBlock = when {
                !queue.ready || !queue.matchesScope(account, generation) -> "Preparing saved messages…"
                queue.processing -> "A queued message is sending."
                steering.occupied -> "Review the pending instruction in Activity."
                !regenerations.ready -> "Checking saved retries…"
                regenerations.occupied -> "Review the pending retry in Activity."
                !instructionMode && turns.occupied -> "Review the pending message in Activity."
                !instructionMode && externallyActive -> "ChatGPT is still replying."
                entry?.loaded != true || entry.busy -> "Preparing the draft…"
                !instructionMode && !workspace.composerToolReady(entry) -> "The selected tool is unavailable. Choose another tool."
                else -> null
            }
            DraftReplyBar(drafts, DraftConversation(account, thread.id), replyPoint, editor, draftParent = replyParent,
                send = { field -> if (entry != null) {
                    if (instructionMode) steering.send(entry, field, composer) else {
                        if (replyPoint != head) { alternateHead = replyPoint; submittedEarlierParent = replyPoint }
                        turns.send(entry, field, composer, replyParent = replyPoint)
                    }
                } },
                sendEnabled = sendBlock == null, sendBlockedReason = sendBlock,
                sendLabel = if (instructionMode) "Send instruction" else "Send message",
                stop = if (turns.transmitting && turns.visible()) queue::stopResponse
                    else if (regenerations.busy && regenerations.pending?.request?.configuration?.conversationId == thread.id &&
                        regenerations.pending?.state != app.chud.core.TurnState.READY) regenerations::stop else null,
                stopEnabled = !turns.stopping,
                stopReplacesSend = !instructionMode,
                queue = if (queueHere && entry != null && queueDependency != null) { field ->
                    queue.enqueue(entry, field, composer, composerStorage, queueDependency,
                        thread.projectId ?: (destination as? ChatGptLink.Conversation)?.projectId, generation)
                } else null,
                queueEnabled = queue.ready && queue.matchesScope(account, generation) && !queue.enqueuing && !queue.stopping &&
                    !steering.occupied && !regenerations.occupied && entry?.loaded == true && !entry.busy,
            ) { field, loaded ->
                if (entry != null) composerActions(entry, field, loaded)
            }
        }
    }
    promptView?.content?.invoke { expandedPrompt = null }
    expandedDocument?.let { selected ->
        val source = messages.firstOrNull { it.id == selected.node && it.sourceMessageId == selected.message }
        val candidates = source?.blocks?.flatMap { block -> block.documents.map { block to it } }.orEmpty()
            .filter { (_, document) -> if (selected.key == null) document.index == selected.index else document.key == selected.key }
        val current = candidates.firstOrNull { it.second.index == selected.index } ?: candidates.singleOrNull()
        LaunchedEffect(selected, current?.second?.key, current?.second?.index) {
            if (current != null && selected.key == null && current.second.key != null)
                expandedDocument = selected.copy(key = current.second.key, index = current.second.index)
        }
        if (source != null && current != null) NativeWritingDocument(current.first, current.second,
            openLink = { href ->
                val file = source.files.firstOrNull { it.href == href }
                if (file != null && head != null) downloadFile(GeneratedFileTarget(account, sourceConversation, head,
                    source.id, source.sourceMessageId, file, shared, post = thread.sharedPost)) else openLink(href)
            }, close = { expandedDocument = null }, references = source.references, fileLinks = source.files.map { it.href }.toSet(),
            media = if (!shared && thread.sharedPost == null) WritingDocumentMedia(account, images, downloadFile) else null,
            libraryTarget = if (!shared && head != null) source.writingLibraryTarget(sourceConversation, head, current.second) else null,
            loadLibrary = if (!shared) { target, known -> workspace.writingLibrary(account, generation, target, known) } else null,
            loadHistory = if (!shared) { target, cursor -> workspace.writingLibraryHistory(account, generation, target, cursor) } else null,
            loadHistorical = if (!shared) { target, cursor, version -> workspace.writingLibraryHistorical(account, generation, target, cursor, version) } else null,
            openHistoryLink = openLink,
            saveTarget = if (!shared && branchDraft == null && head != null) source.writingSaveTarget(sourceConversation, head, current.second) else null,
            saves = if (!shared && branchDraft == null) writingSaves else null,
            renderImage = { asset ->
                if (head != null) ReplyInlineImage(images, EmbeddedImageTarget(account, sourceConversation, head, source.id,
                    source.sourceMessageId, asset.assetPointer, shared, asset.file, post = thread.sharedPost), asset) {
                    val anchor = imageGroups[source.id to asset.assetPointer]
                    val selected = galleryGroups[anchor]?.firstOrNull { it.node == source.id && it.image.assetPointer == asset.assetPointer }
                    if (anchor != null && selected != null) {
                        galleryStates.getOrPut(anchor) { ReplyGalleryState(selected.key) }.selected = selected.key
                        expandedDocument = null; activeGallery = anchor
                    }
                }
            })
        else LaunchedEffect(selected) { expandedDocument = null }
    }
}

private data class ExpandedWritingView(val node: String, val message: String, val key: String?, val index: Int)

private typealias PromptReaderContent = @Composable (() -> Unit) -> Unit
private data class ExpandedPromptView(val source: ConversationMessage, val content: PromptReaderContent) {
    // Status/timing changes do not replace the content the user is reading.
    fun matches(current: ConversationMessage): Boolean = current.authorRole == "user" && !current.isHidden &&
        current.id == source.id && current.sourceMessageId == source.sourceMessageId && current.parent == source.parent &&
        current.blocks == source.blocks && current.attachments == source.attachments && current.files == source.files &&
        current.questionReplies == source.questionReplies && current.references == source.references
}

private fun latestMessageStart(count: Int): Int = if (count > 3) count - 1 else 0

private enum class ReplyPlaybackAction(val label: String, val glyph: WorkspaceGlyph = WorkspaceGlyph.SPEAKER) {
    PLAY("Read aloud"),
    PAUSE("Pause audio", WorkspaceGlyph.PAUSE),
    RESUME("Resume audio"),
    RETRY("Retry audio"),
}

@OptIn(UnstableApi::class)
@Composable
private fun ConversationTurn(
    message: ConversationMessage,
    openLink: (String) -> Unit,
    playbackAction: ReplyPlaybackAction,
    playAudio: ((Boolean) -> Unit)?,
    downloadAttachment: ((app.chud.core.MessageAttachment) -> Unit)?,
    imageAnchor: ConversationImage?,
    renderImage: @Composable (ConversationImage) -> Unit,
    renderInlineImage: @Composable (ConversationImage) -> Unit,
    editPrompt: (() -> Unit)?,
    readDocument: (app.chud.core.ConversationBlock, app.chud.core.WritingDocument) -> Unit,
    libraryPreview: (@Composable (app.chud.core.WritingDocument) -> Unit)? = null,
    copyReply: (suspend () -> String)? = null,
    sourceAction: @Composable (() -> Unit)? = null,
    branchAction: @Composable (() -> Unit)? = null,
    retryAction: @Composable (() -> Unit)? = null,
    shareAction: @Composable (() -> Unit)? = null,
    readPrompt: (PromptReaderContent) -> Unit,
    openDetails: () -> Unit,
) {
    val user = message.authorRole == "user"
    val context = LocalContext.current
    Box(Modifier.fillMaxWidth().testTag("native_message"), contentAlignment = Alignment.TopCenter) {
        BoxWithConstraints(Modifier.widthIn(max = 660.dp).fillMaxWidth()) {
            if (user) {
                val promptText = if (message.questionReplies.isNotEmpty())
                    message.questionReplies.joinToString("\n\n") { "${it.question}\n${it.answer}" }
                    else message.blocks.mapNotNull { it.displayText }.joinToString("\n")
                val promptContent: @Composable () -> Unit = {
                    MessageAttachmentCards(message.attachments, downloadAttachment)
                    if (message.questionReplies.isNotEmpty()) for (answer in message.questionReplies) {
                        Text(answer.question, style = MaterialTheme.typography.labelMedium)
                        Text(answer.answer, style = MaterialTheme.typography.bodyLarge)
                    } else MessageContent(message, openLink, imageAnchor, renderImage, renderInlineImage)
                }
                val bubble = MekCutShape(10.dp)
                Column(Modifier.align(Alignment.TopEnd).widthIn(max = maxWidth * 0.84f), horizontalAlignment = Alignment.End) {
                SelectionContainer(Modifier.semantics { contentDescription = "Your message" }) {
                    Column(
                        Modifier
                            .background(MaterialTheme.colorScheme.secondaryContainer, bubble)
                            .padding(horizontal = 15.dp, vertical = 11.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        promptContent()
                    }
                }
                    Row {
                        if (message.blocks.any { !it.displayText.isNullOrBlank() }) WorkspaceIconButton(WorkspaceGlyph.COPY, "Copy prompt", {
                            copyChatText(context, "ChatGPT prompt", promptText)
                        })
                        if (promptText.isNotBlank()) WorkspaceIconButton(WorkspaceGlyph.FULLSCREEN, "Expand prompt", {
                            readPrompt { close ->
                                ExpandedMessageWindow("Your message", "expanded_prompt", close = close,
                                    actions = { WorkspaceIconButton(WorkspaceGlyph.COPY, "Copy prompt", { copyChatText(context, "ChatGPT prompt", promptText) }) }) {
                                    SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { promptContent() }
                                    }
                                }
                            }
                        })
                        if (editPrompt != null) TextButton(onClick = editPrompt) { Text("Edit") }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (message.authorRole != "assistant" && message.blocks.none { it.image != null }) {
                        Text(
                            message.authorRole.replaceFirstChar { it.uppercase() },
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    SelectionContainer {
                        Column(
                            Modifier.semantics { if (message.authorRole == "assistant") contentDescription = "ChatGPT reply" },
                            verticalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            MessageAttachmentCards(message.attachments, downloadAttachment)
                            MessageContent(message, openLink, imageAnchor, renderImage, renderInlineImage, readDocument, libraryPreview)
                        }
                    }
                    if (message.authorRole == "assistant" && (sourceAction != null || branchAction != null || shareAction != null || message.generation != null || message.blocks.any { !it.displayText.isNullOrBlank() })) {
                        ReplyActions(message, playbackAction, playAudio, openDetails, sourceAction, branchAction, retryAction, shareAction, copyReply)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplyActions(
    message: ConversationMessage,
    playbackAction: ReplyPlaybackAction,
    playAudio: ((Boolean) -> Unit)?,
    openDetails: () -> Unit,
    sourceAction: @Composable (() -> Unit)? = null,
    branchAction: @Composable (() -> Unit)? = null,
    retryAction: @Composable (() -> Unit)? = null,
    shareAction: @Composable (() -> Unit)? = null,
    copyReply: (suspend () -> String)? = null,
) {
    val context = LocalContext.current
    val jobs = rememberCoroutineScope()
    val currentMessage by rememberUpdatedState(message)
    var copyJob by remember(message.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var copyError by remember(message.id) { mutableStateOf<String?>(null) }
    var options by remember { mutableStateOf(false) }
    FlowRow(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (message.blocks.any { !it.displayText.isNullOrBlank() }) {
            WorkspaceIconButton(WorkspaceGlyph.COPY, "Copy reply", {
                val source = message
                copyError = null
                val task = jobs.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        val text = copyReply?.invoke() ?: source.textWithSources()
                        if (currentMessage != source) copyError = "The reply changed. Copy it again."
                        else copyChatText(context, "ChatGPT reply", text)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (failure: Exception) { copyError = if (failure is WritingReplyCopyTooLarge)
                        "This reply is too large to copy at once. Open a document to copy or download it."
                        else "Couldn’t load the current document for Copy. Open it or try again." }
                }
                copyJob = task
                task.invokeOnCompletion { if (copyJob === task) copyJob = null }
                task.start()
            }, enabled = copyJob == null)
        }
        if (playAudio != null) {
            WorkspaceIconButton(playbackAction.glyph, playbackAction.label, { playAudio(false) })
        }
        Box {
            WorkspaceIconButton(WorkspaceGlyph.OPTIONS, "More reply actions", { options = true })
            DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                DropdownMenuItem(text = { Text("Reply details") }, onClick = {
                    options = false
                    openDetails()
                })
                if (playAudio != null) DropdownMenuItem(text = { Text("Queue audio") }, onClick = {
                    options = false
                    playAudio(true)
                })
            }
        }
        sourceAction?.invoke()
        branchAction?.invoke()
        retryAction?.invoke()
        shareAction?.invoke()
        if (copyJob != null) TextButton(onClick = { copyJob?.cancel() }) { Text("Cancel Copy") }
        copyError?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun MessageContent(
    message: ConversationMessage,
    openLink: (String) -> Unit,
    imageAnchor: ConversationImage?,
    renderImage: @Composable (ConversationImage) -> Unit,
    renderInlineImage: @Composable (ConversationImage) -> Unit,
    readDocument: ((app.chud.core.ConversationBlock, app.chud.core.WritingDocument) -> Unit)? = null,
    libraryPreview: (@Composable (app.chud.core.WritingDocument) -> Unit)? = null,
) {
    val anchorBlock = message.blocks.indexOfFirst { it.image == imageAnchor && imageAnchor != null || imageAnchor in it.markdownImages }
    var showSources by remember(message.id) { mutableStateOf(false) }
    var selectedSource by remember(message.id) { mutableStateOf<app.chud.core.MessageReference?>(null) }
    LaunchedEffect(message.references) {
        if (message.references.none { it.isWebCitation } || selectedSource != null && selectedSource !in message.references) {
            showSources = false; selectedSource = null
        }
    }
    message.blocks.forEachIndexed { index, block ->
        val image = block.image
        when {
            image != null -> if (index == anchorBlock) renderImage(image)
            block.kind in setOf("code", "execution_output") && block.displayText != null -> CodePanel(block.displayText.orEmpty())
            block.displayText != null -> NativeMarkdown(block.displayText.orEmpty(), openLink, message.files.map { it.href }.toSet(),
                block.markdownImages, imageAnchor.takeIf { index == anchorBlock }, renderImage, renderInlineImage,
                block.citations, { reference ->
                    message.references.getOrNull(reference)?.let { selectedSource = it; showSources = true }
                }, documents = block.documents, openDocument = readDocument?.let { open -> { document -> open(block, document) } },
                libraryPreview = libraryPreview, tableOwner = "message:${message.sourceMessageId}:block:$index",
                writingTableOwner = "writing:${message.sourceMessageId}")
            else -> Text(when (block.kind) {
                "image_asset_pointer" -> "Image attachment"
                "audio_asset_pointer" -> "Audio attachment"
                "interactive" -> "A readable version of this interactive reply isn’t available yet."
                "writing_unavailable" -> "Saved document unavailable. Refresh this conversation to try again."
                else -> "Content unavailable in this view"
            }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (message.references.any { it.isWebCitation }) {
        TextButton(onClick = { selectedSource = null; showSources = true }, modifier = Modifier.testTag("reply_sources_button")) { Text("Sources") }
    }
    if (showSources && (selectedSource == null || selectedSource in message.references)) ReplySources(
        message.references, selectedSource, openLink, { selectedSource = null }, { showSources = false },
    )
}

