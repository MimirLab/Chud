package app.chud.android

import android.os.SystemClock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import app.chud.core.ChatGptDestination
import app.chud.core.ChatGptLink
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.ModelCatalogue
import app.chud.core.provider.ProviderArchiveUpdate
import app.chud.core.provider.ProviderConversation
import app.chud.core.provider.ProviderSharedLink
import app.chud.core.provider.ProviderHistoryMatch
import app.chud.core.provider.ProviderInstructions
import app.chud.core.provider.ProviderModel
import app.chud.core.provider.ProviderProject
import app.chud.core.provider.ProviderThread
import app.chud.core.provider.ProviderTitleUpdate
import app.chud.core.provider.ProviderUsage
import app.chud.core.provider.writingSaveTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

internal data class MessageJump(val id: String, val sequence: Long)
internal data class ConversationTitleTarget(val scope: String, val generation: Long, val id: String, val previous: String?)
internal data class ConversationArchiveTarget(
    val scope: String, val generation: Long, val id: String, val title: String?, val archived: Boolean,
)
internal data class ReaderSelection(val link: ChatGptLink.Reader, val title: String?) {
    val id: String get() = link.id
    val shared: Boolean get() = link is ChatGptLink.SharedConversation || link is ChatGptLink.SharedPost
}

internal class NativeWorkspaceState(private val source: ConversationFeed, private val scope: CoroutineScope, projectCache: ProjectCache? = null) {
    private val deletedConversations = mutableStateMapOf<String, Set<String>>()
    fun conversationDeleted(account: String, id: String) = id in deletedConversations[account].orEmpty()
    val projectDirectory = ProjectDirectory(source, scope, projectCache,
        allowsConversation = { account, id -> !conversationDeleted(account, id) }, invalidated = ::invalidateAccount)
    val plugins = PluginCatalog(source, scope, ::invalidateAccount)
    val composerTools = ComposerToolDirectory(source, scope)
    val dot = DotSession(source, scope, ::invalidateAccount)
    val subagents = SubagentSession(source, scope, ::invalidateAccount)
    var branchDraft by mutableStateOf<NativeBranchDraft?>(null)
        private set
    private data class PendingDestination(val link: ChatGptLink.AccountDestination, val scope: String?)
    private sealed interface Location {
        data class Reader(val selection: ReaderSelection) : Location
        data class SettingsReaderOrigin(val page: ChatGptSettingsPage, val parent: ChatGptSettingsPage, val behind: Location?) : Location
        data object Projects : Location
        data class Project(val item: ProviderProject) : Location
    }

    var conversations by mutableStateOf<List<ProviderConversation>>(emptyList())
        private set
    var thread by mutableStateOf<ProviderThread?>(null)
        private set
    var selected by mutableStateOf<ReaderSelection?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var needsSignIn by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var nextOffset by mutableStateOf<Int?>(null)
        private set
    var accountScope by mutableStateOf<String?>(null)
        private set
    var workspaceGeneration by mutableStateOf(0L)
        private set
    var conversationRevision by mutableLongStateOf(0L)
        private set
    var archiveRevision by mutableLongStateOf(0L)
        private set
    var accountInvalidated by mutableStateOf(false)
        private set
    var modelsOpen by mutableStateOf(false)
        private set
    var modelCatalogue by mutableStateOf<ModelCatalogue?>(null)
        private set
    var modelError by mutableStateOf<String?>(null)
        private set
    var connectionOpen by mutableStateOf(false)
        private set
    var settingsPage by mutableStateOf<ChatGptSettingsPage?>(null)
        private set
    private var settingsParent = ChatGptSettingsPage.INDEX
    var linkNotice by mutableStateOf<String?>(null)
        private set
    var messageJump by mutableStateOf<MessageJump?>(null)
        private set
    var projectsOpen by mutableStateOf(false)
        private set
    var selectedProject by mutableStateOf<ProviderProject?>(null)
        private set
    val projects get() = projectDirectory.projects.snapshot.items
    val projectConversations get() = selectedProject?.let { projectDirectory.chats(it.id).snapshot.items }.orEmpty()
    val projectCursor get() = selectedProject?.let { projectDirectory.chats(it.id).snapshot.nextCursor }
        ?: if (selectedProject == null) projectDirectory.projects.snapshot.nextCursor else null
    val projectLoading get() = selectedProject?.let { projectDirectory.chats(it.id).refreshing } ?: projectDirectory.projects.refreshing
    val projectError get() = selectedProject?.let { projectDirectory.chats(it.id).error } ?: if (selectedProject == null) projectDirectory.projects.error else null
    private val linkedHistory = ArrayDeque<Location>()
    private var pendingDestination: PendingDestination? = null
    private var messageJumpSequence = 0L
    private var modelRequest: Job? = null
    private var nextModelRefresh = 0L
    private var request: Job? = null
    private var requestNumber = 0L

    fun refresh() {
        subagents.close()
        dot.close()
        branchDraft = null
        workspaceGeneration++
        plugins.bind(null, workspaceGeneration)
        composerTools.bind(null, workspaceGeneration)
        selected = null
        thread = null
        clearProjects()
        linkedHistory.clear()
        messageJump = null
        conversations = emptyList()
        accountScope = null
        nextOffset = null
        needsSignIn = false
        resetModelCatalogue()
        loadPage(0)
    }

    fun followLink(input: String, openExternal: ((ChatGptLink.External) -> Boolean)? = null) {
        followDestination(ChatGptDestination.classify(input), openExternal)
    }

    fun followDestination(link: ChatGptLink, openExternal: ((ChatGptLink.External) -> Boolean)? = null) {
        if (link !is ChatGptLink.External) subagents.close()
        if (link !is ChatGptLink.External) dot.close()
        linkNotice = null
        when (link) {
            ChatGptLink.Home -> home()
            ChatGptLink.Connection -> showConnection()
            is ChatGptLink.Settings -> showSettings(link.page)
            is ChatGptLink.AccountDestination -> openAccountDestination(link)
            is ChatGptLink.External -> when {
                openExternal == null -> linkNotice = "Choose a ChatGPT link to open in Chud."
                !openExternal(link) -> linkNotice = "Android could not open the external link."
                else -> Unit
            }
            ChatGptLink.Unavailable -> linkNotice = "Chud doesn’t support this ChatGPT destination yet."
            ChatGptLink.Invalid -> linkNotice = "This link isn’t a supported web address."
        }
    }

    fun showConnection() {
        subagents.close()
        dot.close()
        if (modelsOpen) closeModels()
        connectionOpen = true
    }

    fun closeConnection() {
        connectionOpen = false
    }

    fun showSettings(page: ChatGptSettingsPage = ChatGptSettingsPage.INDEX) {
        subagents.close()
        dot.close()
        if (modelsOpen) closeModels()
        connectionOpen = false
        settingsParent = when {
            page == ChatGptSettingsPage.SAVED_MEMORIES -> ChatGptSettingsPage.PERSONALIZATION
            page == ChatGptSettingsPage.SHARED_LINKS ||
                (page == ChatGptSettingsPage.ARCHIVED_CHATS && settingsPage == ChatGptSettingsPage.DATA_CONTROLS) ->
                ChatGptSettingsPage.DATA_CONTROLS
            else -> ChatGptSettingsPage.INDEX
        }
        settingsPage = page
    }

    fun backSettings() {
        settingsPage = if (settingsPage == ChatGptSettingsPage.INDEX) null else settingsParent
        settingsParent = ChatGptSettingsPage.INDEX
    }

    fun settingsBackLabel(): String = when (settingsParent) {
        ChatGptSettingsPage.DATA_CONTROLS -> "Back to data controls"
        ChatGptSettingsPage.PERSONALIZATION -> "Back to personalization"
        else -> "Back to settings"
    }

    suspend fun dataControls(account: String, generation: Long) =
        inWorkspaceScope(account, generation) { source.dataControls(account) }

    suspend fun updateTraining(account: String, generation: Long, allowed: Boolean) =
        inWorkspaceScope(account, generation) { source.setTrainingPreference(account, allowed) }

    suspend fun instructions(account: String, generation: Long) =
        inWorkspaceScope(account, generation) { source.instructions(account) }

    suspend fun updateInstructions(
        account: String, generation: Long, before: ProviderInstructions, edited: ProviderInstructions,
    ) = inWorkspaceScope(account, generation) { source.updateInstructions(account, before, edited) }

    suspend fun memorySettings(account: String, generation: Long) =
        inWorkspaceScope(account, generation) { source.memorySettings(account) }

    suspend fun savedMemories(account: String, generation: Long) =
        inWorkspaceScope(account, generation) { source.savedMemories(account) }

    suspend fun sharedLinks(account: String, generation: Long, offset: Int) =
        inWorkspaceScope(account, generation) { source.sharedLinks(account, offset) }

    internal suspend fun removeSharedLink(intent: SharedLinkRemovalIntent, generation: Long, grant: suspend () -> Boolean) =
        inWorkspaceScope(intent.scope, generation) { check(intent.generation == generation); source.removeSharedLink(intent, grant) }

    internal suspend fun sharedLinkRemoval(account: String, generation: Long, id: String, workspaceLink: Boolean) =
        inWorkspaceScope(account, generation) { source.sharedLinkRemoval(account, id, workspaceLink) }

    internal suspend fun conversationDeleteOptions(account: String, generation: Long) =
        inWorkspaceScope(account, generation) { source.conversationDeleteOptions(account) }
    internal suspend fun deleteConversation(intent: ConversationDeleteIntent, generation: Long, grant: suspend () -> Boolean) =
        inWorkspaceScope(intent.scope, generation) { check(intent.generation == generation); source.deleteConversation(intent, grant) }
    internal suspend fun conversationDeletion(account: String, generation: Long, id: String) =
        inWorkspaceScope(account, generation) { source.conversationDeletion(account, id) }

    internal suspend fun saveTemporaryChat(intent: TemporaryChatSaveIntent, generation: Long, grant: suspend () -> Boolean) =
        inWorkspaceScope(intent.scope, generation) { source.saveTemporaryChat(intent, grant) }

    internal suspend fun temporaryChatPersonalization(account: String, generation: Long) =
        inWorkspaceScope(account, generation) { source.temporaryChatPersonalization(account) }

    fun deleteTarget(item: ProviderConversation): ConversationDeleteTarget? = accountScope?.let { account ->
        if (item.id == branchDraft?.id || conversationDeleted(account, item.id)) null
        else ConversationDeleteTarget(account, workspaceGeneration, item.id, item.title)
    }
    fun readerDeleteTarget(): ConversationDeleteTarget? = thread?.takeIf { selected?.shared == false && it.id == selected?.id }
        ?.let { deleteTarget(ProviderConversation(it.id, it.title)) }
    fun canDelete(target: ConversationDeleteTarget) = target.scope == accountScope && target.generation == workspaceGeneration

    suspend fun applyConversationDeletion(account: String, generation: Long, id: String) = inWorkspaceScope(account, generation) {
        deletedConversations[account] = deletedConversations[account].orEmpty() + id
        conversations = conversations.filterNot { it.id == id }
        if (selected?.id == id && selected?.shared == false) { subagents.close(); clearLocation() }
        conversationRevision++; archiveRevision++
        projectDirectory.forgetConversation(account, generation, id)
    }

    suspend fun voiceCatalogue(account: String, generation: Long) =
        inWorkspaceScope(account, generation) { source.voices(account) }

    suspend fun updateVoice(account: String, generation: Long, voice: String) =
        inWorkspaceScope(account, generation) { source.setVoice(account, voice) }

    suspend fun transcribe(address: ComposerAddress, generation: Long, recording: DictationRecording) =
        inWorkspaceScope(address.scope, generation) { source.transcribe(address, recording) }

    suspend fun embeddedImage(target: EmbeddedImageTarget, generation: Long) =
        inWorkspaceScope(target.scope, generation) { source.embeddedImage(target) }

    suspend fun downloadFile(target: ReplyFileTarget, generation: Long, maximum: Long,
        metadata: (ReplyFileMetadata) -> Unit, write: suspend (ByteArray) -> Unit): Long =
        inWorkspaceScope(target.scope, generation) {
            source.downloadFile(target, maximum, { info ->
                if (target.scope != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
                metadata(info)
            }) { bytes ->
                if (target.scope != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
                write(bytes)
            }
        }

    suspend fun uploadToLibrary(
        address: ComposerAddress, generation: Long, file: ComposerAttachment.Local, body: ByteArray,
        checkpoint: suspend (AttachmentUpload) -> Unit,
    ) = inWorkspaceScope(address.scope, generation) {
        source.uploadToLibrary(address, file, body) { upload ->
            inWorkspaceScope(address.scope, generation) { checkpoint(upload) }
        }
    }

    suspend fun checkLibraryUpload(address: ComposerAddress, generation: Long, upload: AttachmentUpload) =
        inWorkspaceScope(address.scope, generation) {
            val fileId = upload.fileId ?: return@inWorkspaceScope null
            val node = upload.libraryId
            if (node != null) {
                try {
                    return@inWorkspaceScope source.libraryNode(address.scope, node, fileId)
                } catch (failure: ProviderReadFailure) {
                    if (failure.code != 404) throw failure
                }
            }
            var cursor: String? = null
            val visited = mutableSetOf<String?>()
            repeat(4) {
                if (!visited.add(cursor)) return@inWorkspaceScope null
                val page = source.libraryFiles(address.scope, cursor)
                page.items.firstOrNull { it.fileId == upload.fileId && (node == null || node == it.id) }
                    ?.let { return@inWorkspaceScope it }
                cursor = page.nextCursor ?: return@inWorkspaceScope null
            }
            null
        }

    private suspend fun <T> inWorkspaceScope(account: String, generation: Long, read: suspend () -> T): T {
        if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        val result = read()
        if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        return result
    }

    suspend fun usage(scope: String, generation: Long): ProviderUsage {
        if (scope != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        return source.usage(scope).also {
            if (scope != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        }
    }

    suspend fun sendDot(intent: app.chud.core.provider.DotSendIntent, generation: Long, grant: suspend ()->Boolean) =
        inWorkspaceScope(intent.scope,generation) { source.sendDot(intent) {
            intent.scope==accountScope && generation==workspaceGeneration && dot.isOpen && grant()
        } }
    suspend fun dotDelivery(intent: app.chud.core.provider.DotSendIntent, generation: Long, receipt: String?) =
        inWorkspaceScope(intent.scope,generation) { source.dotDelivery(intent,receipt) }

    fun dismissLinkNotice() {
        linkNotice = null
    }

    fun completeMessageJump(jump: MessageJump, found: Boolean) {
        if (messageJump != jump) return
        messageJump = null
        if (!found) linkNotice = "Chud couldn’t find the linked message in this conversation."
    }

    fun pendingNativeLink(): PendingNativeLink? = pendingDestination?.let { PendingNativeLink(it.link, it.scope) }

    fun followIncoming(delivery: IncomingLinkDelivery) {
        linkNotice = null
        pendingDestination = null
        if (delivery.target is ChatGptLink.AccountDestination) openAccountDestination(delivery.target, delivery.scope)
        else followDestination(delivery.target)
    }

    private fun openAccountDestination(link: ChatGptLink.AccountDestination, requiredScope: String? = null) {
        settingsPage = null
        if (accountScope == null) {
            pendingDestination = PendingDestination(link, requiredScope)
            if (!loading && !needsSignIn) refresh()
            return
        }
        if (requiredScope != null && requiredScope != accountScope) {
            linkNotice = "The link was opened in a different ChatGPT workspace."
            return
        }
        when (link) {
            is ChatGptLink.Reader -> openLinkedConversation(link)
            ChatGptLink.Projects -> openProjects()
            is ChatGptLink.Project -> openProject(projects.firstOrNull { it.id == link.id } ?: ProviderProject(link.id, null))
        }
    }

    private fun openLinkedConversation(link: ChatGptLink.Reader, titleHint: String? = null) {
        val previous = selected
        val shared = link is ChatGptLink.SharedConversation || link is ChatGptLink.SharedPost
        val same = previous != null && previous.id == link.id && previous.link::class == link::class
        if (!same || thread == null) {
            if (!same) rememberLocation()
            val title = if (link is ChatGptLink.SharedPost) "Shared reply" else if (shared) "Shared conversation" else titleHint ?: conversations.firstOrNull { it.id == link.id }?.title
            show(Location.Reader(ReaderSelection(link, title)))
        } else if (previous?.link != link) {
            selected = previous?.copy(link = link)
        }
        messageJump = link.messageId?.let { MessageJump(it, ++messageJumpSequence) }
    }

    suspend fun searchChats(account: String, generation: Long, query: String, cursor: String?) =
        source.search(account, query, cursor).also {
            if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        }.let { page -> page.copy(items = page.items.filterNot { conversationDeleted(account, it.conversation.id) }) }

    fun openSearchMatch(match: ProviderHistoryMatch, account: String, generation: Long) {
        if (accountScope != account || workspaceGeneration != generation) return
        linkNotice = null
        openLinkedConversation(ChatGptLink.Conversation(match.conversation.id, match.message), match.conversation.title)
    }

    fun checkConnection() {
        if (loading) return
        launchRequest(load = source::session) { current ->
            if (current == accountScope) {
                needsSignIn = false
            } else {
                accountInvalidated = accountScope != null
                refresh()
            }
        }
    }

    fun loadMore() {
        val offset = nextOffset ?: return
        if (!loading) loadPage(offset)
    }

    private fun loadPage(offset: Int, requiredScope: String? = if (offset == 0) null else accountScope) {
        launchRequest(load = { source.list(offset, requiredScope) }) { result ->
            if (requiredScope != null && requiredScope != result.scope) throw ProviderReadFailure(409)
            val newAccount = result.scope != accountScope
            val retained = if (offset == 0 || newAccount) emptyList() else conversations
            if (newAccount) resetModelCatalogue()
            accountScope = result.scope
            if (newAccount) {
                refreshModels()
                projectDirectory.bind(result.scope, workspaceGeneration)
                projectDirectory.refreshProjects()
                plugins.bind(result.scope, workspaceGeneration)
                composerTools.bind(result.scope, workspaceGeneration)
            }
            conversations = (retained + result.items).distinctBy(ProviderConversation::id).filterNot { conversationDeleted(result.scope, it.id) }
            nextOffset = result.nextOffset
            needsSignIn = false
            accountInvalidated = false
            val pending = pendingDestination
            pendingDestination = null
            if (pending != null) {
                if (pending.scope == null || pending.scope == result.scope) openAccountDestination(pending.link)
                else linkNotice = "The link was opened in a different ChatGPT workspace."
            }
        }
    }

    fun open(item: ProviderConversation) {
        if (accountScope == null) return
        linkedHistory.clear()
        show(Location.Reader(ReaderSelection(ChatGptLink.Conversation(item.id, null), item.title)))
    }

    suspend fun archivedChats(account: String, generation: Long, offset: Int) =
        source.archived(offset, account).also { page ->
            if (page.scope != account || account != accountScope || generation != workspaceGeneration) {
                throw ProviderReadFailure(409)
            }
        }.let { page -> page.copy(items = page.items.filterNot { conversationDeleted(account, it.id) }) }

    fun openArchived(item: ProviderConversation, account: String, generation: Long) {
        openSettingsReader(ChatGptSettingsPage.ARCHIVED_CHATS, account, generation,
            ReaderSelection(ChatGptLink.Conversation(item.id, null), item.title))
    }

    fun openSharedLink(item: ProviderSharedLink, account: String, generation: Long) {
        openSettingsReader(ChatGptSettingsPage.SHARED_LINKS, account, generation,
            ReaderSelection(ChatGptLink.SharedConversation(item.id, null, item.workspaceLink), item.title))
    }

    private fun openSettingsReader(page: ChatGptSettingsPage, account: String, generation: Long, reader: ReaderSelection) {
        if (settingsPage != page || accountScope != account || workspaceGeneration != generation) return
        linkedHistory.addLast(Location.SettingsReaderOrigin(page, settingsParent, currentLocation()))
        settingsPage = null
        show(Location.Reader(reader))
    }

    fun openProjects() {
        if (accountScope == null) return
        if (currentLocation() != Location.Projects) rememberLocation()
        show(Location.Projects)
    }

    fun openProject(item: ProviderProject) {
        if (accountScope == null) return
        if (currentLocation() != Location.Project(item)) rememberLocation()
        show(Location.Project(item))
    }

    fun openProjectConversation(project: ProviderProject, item: ProviderConversation) {
        if (accountScope == null) return
        val current = selected?.link as? ChatGptLink.Conversation
        if (thread != null && current?.id == item.id && current.projectId == project.id) return
        val projectLocation = Location.Project(project)
        if (currentLocation() != projectLocation) rememberLocation()
        linkedHistory.addLast(projectLocation)
        show(Location.Reader(ReaderSelection(ChatGptLink.Conversation(item.id, null, project.id), item.title)))
    }

    suspend fun libraryFiles(scope: String, generation: Long, cursor: String?) =
        source.libraryFiles(scope, cursor).also {
            if (scope != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        }

    suspend fun writingLibrary(scope: String, generation: Long, target: app.chud.core.provider.WritingLibraryTarget,
        known: app.chud.core.provider.WritingLibraryVersion?) = inWorkspaceScope(scope, generation) { source.writingLibrary(scope, target, known) }

    suspend fun canvasDocument(scope: String, generation: Long, target: app.chud.core.provider.CanvasTarget, known: String?) =
        inWorkspaceScope(scope, generation) { source.canvasDocument(scope, target, known) }

    suspend fun writingLibraryPreview(scope: String, generation: Long, target: app.chud.core.provider.WritingLibraryTarget,
        known: app.chud.core.provider.WritingLibraryVersion?) = inWorkspaceScope(scope, generation) { source.writingLibraryPreview(scope, target, known) }

    suspend fun writingLibraryHistory(scope: String, generation: Long, target: app.chud.core.provider.WritingLibraryTarget, cursor: String?) =
        inWorkspaceScope(scope, generation) { source.writingLibraryHistory(scope, target, cursor) }

    suspend fun writingLibraryHistorical(scope: String, generation: Long, target: app.chud.core.provider.WritingLibraryTarget, cursor: String?, version: app.chud.core.provider.WritingLibraryVersion) =
        inWorkspaceScope(scope, generation) { source.writingLibraryHistorical(scope, target, cursor, version) }

    internal fun composerToolsTarget(entry: ComposerControlsState): app.chud.core.provider.ComposerToolsTarget? {
        if (!entry.loaded || entry.address.scope != accountScope) return null
        val model = modelCatalogue.activeModel(entry.choice) ?: return null
        val chat = thread?.takeIf { it.id == entry.address.conversation }
        return app.chud.core.provider.ComposerToolsTarget(model.id,
            if (entry.address.conversation == null) entry.context.project?.id else chat?.projectId,
            model.workMode, entry.address.conversation != null && chat?.privacy?.temporary != false)
    }
    internal fun composerToolReady(entry: ComposerControlsState): Boolean = entry.tool == null ||
        composerTools.snapshot?.takeIf { it.target == composerToolsTarget(entry) }?.tools?.any { it.id == entry.tool?.id && it.available } == true

    internal suspend fun writingSaveTarget(scope: String, generation: Long, target: app.chud.core.provider.WritingSaveTarget,
        base: app.chud.core.provider.WritingSaveBase): app.chud.core.provider.WritingSaveTarget {
        val thread = turnThread(scope, generation, target.conversation)
        val message = thread.visibleMessages(target.head).singleOrNull { it.id == target.node && it.sourceMessageId == target.message } ?: throw ProviderReadFailure(409)
        val document = message.blocks.flatMap { it.documents }.singleOrNull { it.key == target.key } ?: throw ProviderReadFailure(409)
        val fresh = message.writingSaveTarget(target.conversation, target.head, document) ?: throw ProviderReadFailure(409)
        if (!target.sameDocument(fresh) || target.library == null && app.chud.core.provider.writingBodyDigest(requireNotNull(document.content)) != base.digest) throw ProviderReadFailure(409)
        return fresh
    }
    internal suspend fun saveWriting(intent: WritingSaveIntent, content: String, firstEmailHeaders: app.chud.core.WritingEmailHeaders? = null,
        grant: suspend () -> Boolean): WritingSaveResult {
        require(intent.restoreVersion == null)
        if (intent.scope != accountScope || intent.generation != workspaceGeneration) throw ProviderReadFailure(409)
        // A returned write receipt belongs to the original intent even if the selected account changed meanwhile.
        // Its caller commits it before deciding whether the current UI can display that result.
        return source.saveWriting(intent, content, firstEmailHeaders) {
            intent.scope == accountScope && intent.generation == workspaceGeneration && !conversationDeleted(intent.scope, intent.target.conversation) && grant()
        }
    }
    internal suspend fun restoreWriting(intent: WritingSaveIntent, cursor: String?, grant: suspend () -> Boolean): WritingSaveResult {
        require(intent.restoreVersion != null)
        if (intent.scope != accountScope || intent.generation != workspaceGeneration) throw ProviderReadFailure(409)
        return source.restoreWriting(intent, cursor) {
            intent.scope == accountScope && intent.generation == workspaceGeneration && !conversationDeleted(intent.scope, intent.target.conversation) && grant()
        }
    }
    internal suspend fun writingSaveObservation(scope: String, generation: Long, target: app.chud.core.provider.WritingSaveTarget, checkEmailHeaders: Boolean = false) =
        inWorkspaceScope(scope, generation) { source.writingSaveObservation(scope, target, checkEmailHeaders) }

    internal fun canCreateProject(scope: String, generation: Long) = scope == accountScope && generation == workspaceGeneration &&
        selected == null && !projectsOpen && settingsPage == null && !connectionOpen

    internal suspend fun createProject(intent: ProjectCreateIntent, generation: Long, grant: suspend () -> Boolean): ProjectCreateResult {
        if (!canCreateProject(intent.scope, generation)) throw ProviderReadFailure(409)
        return source.createProject(intent) { canCreateProject(intent.scope, generation) && grant() }
    }

    internal suspend fun projectDetails(scope: String, generation: Long, id: String) = source.projectDetails(scope, id).also {
        if (scope != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
    }

    internal suspend fun projectSources(account: String, generation: Long, project: String, cursor: String?) =
        inWorkspaceScope(account, generation) { source.projectSources(account, project, cursor) }

    internal suspend fun changeProjectSource(intent: ProjectSourceIntent, generation: Long, grant: suspend () -> Boolean): ProjectSourceMutationResult =
        inWorkspaceScope(intent.scope, generation) { source.changeProjectSource(intent, grant) }

    internal fun canActOnReply(account: String, generation: Long, target: app.chud.core.ReplyActionTarget): Boolean =
        accountScope == account && workspaceGeneration == generation && settingsPage == null && !connectionOpen &&
            selected?.shared == false && selected?.id == target.conversation && thread?.projectId == target.project && selected?.id != branchDraft?.id

    internal fun openBranchDraft(value: NativeBranchDraft) {
        if (value.scope != accountScope || value.generation != workspaceGeneration) return
        if (selected?.id == value.id) return
        rememberLocation()
        cancelRead(); branchDraft = value
        selected = ReaderSelection(ChatGptLink.Conversation(value.id, null, value.graph.projectId), value.graph.title)
        thread = value.graph; projectsOpen = false; settingsPage = null
    }

    internal fun discardBranchDraft(id: String?) { if (id == branchDraft?.id) { if (selected?.id == id) back(); branchDraft = null } }

    internal fun branchOpenLocation(): Any = Triple(currentLocation(), connectionOpen, workspaceGeneration)
    internal suspend fun ownedShareIds(account: String, generation: Long, kind: app.chud.core.ReplyShareKind) =
        inWorkspaceScope(account, generation) { source.ownedShareIds(account, kind) }
    internal suspend fun shareAudience(account: String, generation: Long) = inWorkspaceScope(account, generation) { source.shareAudience(account) }
    internal suspend fun createReplyShare(intent: ReplyShareIntent, generation: Long, grant: suspend () -> Boolean) =
        inWorkspaceScope(intent.scope, generation) { source.createReplyShare(intent, grant) }
    internal suspend fun shareSnapshot(account: String, generation: Long, receipt: app.chud.core.ReplyShareReceipt) = inWorkspaceScope(account, generation) {
        if (receipt.kind == app.chud.core.ReplyShareKind.REPLY) source.sharedPost(receipt.id, account) else source.sharedThread(receipt.id, account)
    }
    internal fun openShareOriginal(target: app.chud.core.ReplyShareTarget) {
        openLinkedConversation(ChatGptLink.Conversation(target.source.reply.conversation, target.source.reply.message, target.source.reply.project))
    }
    internal fun openRegenerationOriginal(target: app.chud.core.RegenerationTarget) {
        openLinkedConversation(ChatGptLink.Conversation(target.source.reply.conversation, target.source.reply.message, target.source.reply.project), null)
    }
    internal suspend fun regenerate(request: app.chud.core.TurnRequest, generation: Long, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd =
        inWorkspaceScope(request.scope.conversation.workspace, generation) {
            source.regenerate(request) { event ->
                if (request.scope.conversation.workspace != accountScope || generation != workspaceGeneration) throw kotlinx.coroutines.CancellationException("Workspace changed")
                observe(event)
            }
        }
    internal fun stopRegeneration(account: String, generation: Long) {
        if (account == accountScope && generation == workspaceGeneration) source.stopRegeneration()
    }

    private fun currentLocation(): Location? {
        val reader = selected
        return when {
            reader != null -> Location.Reader(reader)
            projectsOpen -> selectedProject?.let { Location.Project(it) } ?: Location.Projects
            else -> null
        }
    }

    private fun rememberLocation() {
        currentLocation()?.let { linkedHistory.addLast(it) }
    }

    private fun show(location: Location) {
        if (location is Location.Reader && !location.selection.shared && accountScope?.let { conversationDeleted(it, location.selection.id) } == true) {
            clearLocation(); linkNotice = "This chat was deleted."; return
        }
        if (location is Location.SettingsReaderOrigin) {
            if (location.behind != null) show(location.behind) else clearLocation()
            showSettings(location.page)
            settingsParent = location.parent
            return
        }
        cancelRead()
        pendingDestination = null
        messageJump = null
        modelsOpen = false
        connectionOpen = false
        selected = (location as? Location.Reader)?.selection
        thread = null
        selectedProject = (location as? Location.Project)?.item
        projectsOpen = location !is Location.Reader
        when (location) {
            is Location.Reader -> reloadThread()
            else -> reloadProjects()
        }
    }

    fun reloadProjects() {
        if (!projectsOpen) return
        selectedProject?.let { projectDirectory.refreshChats(it.id) } ?: projectDirectory.refreshProjects()
    }

    fun loadMoreProjects() {
        if (!projectsOpen) return
        selectedProject?.let { projectDirectory.moreChats(it.id) } ?: projectDirectory.moreProjects()
    }

    private fun clearProjects() {
        projectsOpen = false
        selectedProject = null
        projectDirectory.bind(null, workspaceGeneration)
    }

    fun reloadThread() {
        branchDraft?.takeIf { it.id == selected?.id }?.let { thread = it.graph; return }
        val current = accountScope ?: return
        val item = selected ?: return
        launchRequest(load = {
            when (item.link) {
                is ChatGptLink.SharedPost -> source.sharedPost(item.id, current)
                is ChatGptLink.SharedConversation -> source.sharedThread(item.id, current)
                is ChatGptLink.Conversation -> source.thread(item.id, current)
            }
        }, failed = { discardDeniedThread(it.code) }) { updated ->
            require(updated.id == item.id)
            if (!item.shared && conversationDeleted(current, item.id)) return@launchRequest
            thread = updated
        }
    }

    fun titleTarget(id: String): ConversationTitleTarget? {
        if (id == branchDraft?.id) return null
        val currentScope = accountScope ?: return null
        val current = thread?.takeIf { it.id == id } ?: return null
        val reader = selected?.link as? ChatGptLink.Conversation ?: return null
        if (reader.id != id) return null
        return ConversationTitleTarget(currentScope, workspaceGeneration, id, current.title)
    }

    fun canEditTitle(target: ConversationTitleTarget): Boolean =
        accountScope == target.scope && workspaceGeneration == target.generation &&
            (selected?.link as? ChatGptLink.Conversation)?.id == target.id && thread?.id == target.id

    suspend fun renameTitle(target: ConversationTitleTarget, title: String): ProviderTitleUpdate {
        if (!canEditTitle(target)) throw ProviderReadFailure(409)
        return source.renameThread(target.id, target.scope, target.previous, title).also { result ->
            if (!canEditTitle(target)) throw ProviderReadFailure(409)
            result.observation?.let { applyTitle(target.id, it) }
        }
    }

    suspend fun checkTitle(target: ConversationTitleTarget): ProviderConversation {
        if (!canEditTitle(target)) throw ProviderReadFailure(409)
        val updated = source.thread(target.id, target.scope)
        if (!canEditTitle(target)) throw ProviderReadFailure(409)
        return ProviderConversation(updated.id, updated.title).also { applyTitle(target.id, it) }
    }

    private fun applyTitle(id: String, observation: ProviderConversation) {
        require(observation.id == id)
        if (thread?.title != observation.title) conversationRevision++
        selected = selected?.copy(title = observation.title)
        thread = thread?.copy(title = observation.title)
        conversations = conversations.map { if (it.id == id) observation else it }
        projectDirectory.updateConversation(id, observation)
    }

    fun archiveTarget(id: String): ConversationArchiveTarget? {
        if (id == branchDraft?.id) return null
        val account = accountScope ?: return null
        val current = thread?.takeIf { it.id == id && selected?.id == id && selected?.shared == false } ?: return null
        val archived = current.archived ?: return null
        return ConversationArchiveTarget(account, workspaceGeneration, current.id, current.title, !archived)
    }

    fun canChangeArchive(target: ConversationArchiveTarget): Boolean =
        accountScope == target.scope && workspaceGeneration == target.generation &&
            (settingsPage == ChatGptSettingsPage.ARCHIVED_CHATS ||
                (selected?.id == target.id && selected?.shared == false && thread?.id == target.id))

    suspend fun setArchived(target: ConversationArchiveTarget): ProviderArchiveUpdate {
        if (!canChangeArchive(target)) throw ProviderReadFailure(409)
        return source.setArchived(target.id, target.scope, target.archived).also { result ->
            if (!canChangeArchive(target)) throw ProviderReadFailure(409)
            if (result.archived == target.archived) applyArchive(target)
        }
    }

    suspend fun checkArchived(target: ConversationArchiveTarget): Boolean {
        if (!canChangeArchive(target)) throw ProviderReadFailure(409)
        val updated = source.thread(target.id, target.scope)
        if (!canChangeArchive(target) || updated.id != target.id) throw ProviderReadFailure(409)
        val archived = updated.archived ?: throw ProviderReadFailure(-2)
        if (archived == target.archived) applyArchive(target)
        return archived
    }

    private fun applyArchive(target: ConversationArchiveTarget) {
        if (selected?.id == target.id && selected?.shared == false && thread?.id == target.id) {
            thread = thread?.copy(archived = target.archived)
        }
        if (target.archived) {
            conversations = conversations.filterNot { it.id == target.id }
            projectDirectory.updateConversation(target.id, null)
        }
        nextOffset = null
        conversationRevision++
        archiveRevision++
        loadPage(0, target.scope)
    }

    fun openModels() {
        if (accountScope == null) return
        modelsOpen = true
        refreshModels()
    }

    fun refreshModels(force: Boolean = false) {
        val account = accountScope ?: return
        if (modelRequest?.isActive == true || (!force && SystemClock.elapsedRealtime() < nextModelRefresh)) return
        val generation = workspaceGeneration
        modelError = null
        nextModelRefresh = SystemClock.elapsedRealtime() + 30_000L
        modelRequest = scope.launch {
            try {
                if (modelCatalogue == null) {
                    val cached = source.cachedModelCatalogue(account)
                    if (account == accountScope && generation == workspaceGeneration) modelCatalogue = cached
                }
                val fresh = source.modelCatalogue(account)
                if (account == accountScope && generation == workspaceGeneration) {
                    modelCatalogue = fresh
                    nextModelRefresh = SystemClock.elapsedRealtime() + 300_000L
                }
            } catch (_: TimeoutCancellationException) {
                if (modelCatalogue == null) modelError = "ChatGPT took too long to load models."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ProviderReadFailure) {
                if (account != accountScope || generation != workspaceGeneration) return@launch
                if (failure.code == 401 || failure.code == 409) modelCatalogue = null
                if (modelCatalogue == null) modelError = "Check your ChatGPT connection to load models."
            } catch (_: Exception) {
                if (modelCatalogue == null) modelError = "Chud couldn’t load models."
            }
        }
    }

    suspend fun modelsForReplyDetails(scope: String, generation: Long): List<ProviderModel> {
        if (scope != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        if (modelCatalogue == null) {
            refreshModels()
            modelRequest?.join()
        }
        if (scope != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        return modelCatalogue?.models.orEmpty()
    }

    suspend fun submitTurn(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
        val account = request.scope.conversation.workspace
        val generation = workspaceGeneration
        check(account == accountScope)
        request.configuration?.conversationId?.let { if (conversationDeleted(account, it)) throw ProviderReadFailure(410) }
        val guarded: suspend (TurnStreamEvent) -> Unit = { event ->
            if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
            observe(event)
        }
        return if (request.configuration?.steering != null) source.steer(request, guarded) else source.submit(request, guarded)
    }

    fun stopTurn() = source.stopTurn()

    val followsConversations: Boolean get() = source.followsConversations

    suspend fun conversationChanges(account: String, generation: Long, id: String, observe: suspend (TurnStreamEvent) -> Unit) {
        source.changes(account, id) { event ->
            if (!isFollowingTarget(account, generation, id)) throw CancellationException("Reader changed")
            observe(event)
        }
    }

    fun isFollowingTarget(account: String, generation: Long, id: String): Boolean =
        account == accountScope && generation == workspaceGeneration && selected?.id == id && thread?.id == id &&
            selected?.shared == false && branchDraft?.id != id

    /** Only a failed graph read for this live reader can withdraw its displayed snapshot. */
    fun rejectFollowingThread(account: String, generation: Long, id: String, code: Int) {
        if (!isFollowingTarget(account, generation, id) || !discardDeniedThread(code)) return
        cancelRead()
        error = readFailureMessage(code)
    }

    private fun discardDeniedThread(code: Int): Boolean {
        if (code != 403 && code != 404 && code != 423) return false
        thread = null
        messageJump = null
        return true
    }

    suspend fun streamStatus(account: String, generation: Long, id: String): app.chud.core.provider.ProviderStreamStatus {
        if (!isFollowingTarget(account, generation, id)) throw CancellationException("Reader changed")
        return source.streamStatus(id, account).also {
            if (!isFollowingTarget(account, generation, id)) throw CancellationException("Reader changed")
        }
    }

    suspend fun followConversation(target: ConversationFollowTarget, generation: Long, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
        if (!isFollowingTarget(target.scope, generation, target.conversation)) throw CancellationException("Reader changed")
        return source.follow(target) { event ->
            if (!isFollowingTarget(target.scope, generation, target.conversation)) throw CancellationException("Reader changed")
            observe(event)
        }
    }

    fun updateFollowingThread(account: String, generation: Long, updated: ProviderThread) {
        if (!isFollowingTarget(account, generation, updated.id)) return
        thread = updated
        conversations = conversations.map { if (it.id == updated.id) it.copy(title = updated.title) else it }
    }

    suspend fun turnThread(account: String, generation: Long, id: String): ProviderThread {
        if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        if (conversationDeleted(account, id)) throw ProviderReadFailure(410)
        return source.thread(id, account).also {
            if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
            if (conversationDeleted(account, id)) throw ProviderReadFailure(410)
        }
    }

    suspend fun turnStreamStatus(account: String, generation: Long, id: String): app.chud.core.provider.ProviderStreamStatus {
        if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        return source.streamStatus(id, account).also {
            if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        }
    }

    suspend fun turnHistory(account: String, generation: Long, offset: Int): app.chud.core.provider.ProviderConversationPage {
        if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        return source.list(offset, account).also {
            if (account != accountScope || generation != workspaceGeneration) throw ProviderReadFailure(409)
        }
    }

    fun displayTurn(account: String, generation: Long, updated: ProviderThread, project: String? = null) {
        if (account != accountScope || generation != workspaceGeneration || conversationDeleted(account, updated.id)) return
        if (selected?.id == branchDraft?.id && branchDraft != null && updated.id != branchDraft?.id) {
            updated.projectId?.let { projectDirectory.recordConversation(it, ProviderConversation(updated.id, updated.title)) }
            branchDraft = null
        }
        cancelRead()
        selected = ReaderSelection(ChatGptLink.Conversation(updated.id, null, project), updated.title)
        thread = updated
        conversations = listOf(ProviderConversation(updated.id, updated.title)) + conversations.filterNot { it.id == updated.id }
        projectsOpen = false
        settingsPage = null
    }

    fun closeModels() {
        modelsOpen = false
    }

    private fun resetModelCatalogue() {
        closeModels()
        modelRequest?.cancel()
        modelRequest = null
        modelCatalogue = null
        modelError = null
        nextModelRefresh = 0
    }

    private fun cancelRead() {
        requestNumber++
        request?.cancel()
        loading = false
        error = null
    }

    fun back() {
        if (currentLocation() == null) return
        val previous = linkedHistory.removeLastOrNull()
        if (previous != null) {
            show(previous)
            return
        }
        clearLocation()
    }

    private fun clearLocation() {
        cancelRead()
        pendingDestination = null
        messageJump = null
        selected = null
        thread = null
        projectsOpen = false
        selectedProject = null
    }

    fun home() {
        subagents.close()
        dot.close()
        if (modelsOpen) closeModels()
        settingsPage = null
        linkedHistory.clear()
        pendingDestination = null
        back()
    }

    private fun invalidateAccount(code: Int) {
        subagents.close()
        dot.close()
        branchDraft = null
        cancelRead()
        if (code == 401) {
            val link = when (val location = currentLocation()) {
                is Location.Reader -> when (val reader = location.selection.link) {
                    is ChatGptLink.Conversation -> reader.copy(messageId = messageJump?.id)
                    is ChatGptLink.SharedConversation -> reader.copy(messageId = messageJump?.id)
                    is ChatGptLink.SharedPost -> reader.copy(messageId = messageJump?.id)
                }
                is Location.Project -> ChatGptLink.Project(location.item.id)
                Location.Projects -> ChatGptLink.Projects
                is Location.SettingsReaderOrigin -> null
                null -> null
            }
            if (link != null) pendingDestination = PendingDestination(link, accountScope)
        } else {
            pendingDestination = null
        }
        linkedHistory.clear()
        messageJump = null
        conversations = emptyList()
        accountScope = null
        workspaceGeneration++
        accountInvalidated = true
        plugins.bind(null, workspaceGeneration)
        composerTools.bind(null, workspaceGeneration)
        selected = null
        thread = null
        clearProjects()
        nextOffset = null
        resetModelCatalogue()
        needsSignIn = code == 401
        if (!needsSignIn) error = "The active ChatGPT workspace changed. Reload to continue."
    }

    private fun <T> launchRequest(load: suspend () -> T, failed: (ProviderReadFailure) -> Unit = {}, publish: (T) -> Unit) {
        val number = ++requestNumber
        request?.cancel()
        error = null
        loading = true
        request = scope.launch {
            try {
                val loaded = load()
                if (number == requestNumber) publish(loaded)
            } catch (_: TimeoutCancellationException) {
                if (number == requestNumber) error = "ChatGPT took too long to respond."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ProviderReadFailure) {
                if (number != requestNumber) return@launch
                failed(failure)
                when (failure.code) {
                    401, 409 -> invalidateAccount(failure.code)
                    else -> error = readFailureMessage(failure.code)
                }
            } catch (_: Exception) {
                if (number == requestNumber) error = "Chud couldn’t render this conversation data."
            } finally {
                if (number == requestNumber) loading = false
            }
        }
    }

    private fun readFailureMessage(code: Int): String = when (code) {
        403 -> "ChatGPT declined this request. Reload or check your sign-in."
        404 -> "ChatGPT couldn’t find this conversation."
        423 -> "ChatGPT has locked access to this conversation. Try again after unlocking."
        429 -> "ChatGPT is limiting requests. Try again shortly."
        else -> "Chud couldn’t read this response."
    }
}
