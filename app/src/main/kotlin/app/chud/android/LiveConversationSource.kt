package app.chud.android

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.net.toUri
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebMessagePortCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.chud.core.provider.ProviderConversation
import app.chud.core.provider.ProviderArchiveUpdate
import app.chud.core.provider.ProviderConversationPage
import app.chud.core.provider.ProviderCursorPage
import app.chud.core.provider.ProviderDataControls
import app.chud.core.provider.ProviderSharedLinkPage
import app.chud.core.provider.ProviderTrainingUpdate
import app.chud.core.provider.ProviderHistoryMatch
import app.chud.core.provider.InstructionField
import app.chud.core.provider.ProviderInstructions
import app.chud.core.provider.ProviderInstructionsUpdate
import app.chud.core.provider.ProviderMemorySettings
import app.chud.core.provider.ProviderSavedMemories
import app.chud.core.provider.ProviderLibraryFile
import app.chud.core.provider.ProviderLibraryUpload
import app.chud.core.provider.ProviderModel
import app.chud.core.provider.ModelCatalogue
import app.chud.core.provider.ProviderResponse
import app.chud.core.provider.ProviderThread
import app.chud.core.provider.ProviderProject
import app.chud.core.provider.ProviderTitleUpdate
import app.chud.core.provider.ProviderUsage
import app.chud.core.provider.ProviderVoiceCatalogue
import app.chud.core.provider.ProviderVoiceUpdate
import app.chud.core.provider.archiveUpdate
import app.chud.core.provider.conversations
import app.chud.core.provider.dataControls
import app.chud.core.provider.instructions
import app.chud.core.provider.instructionsUpdate
import app.chud.core.provider.memorySettings
import app.chud.core.provider.savedMemories
import app.chud.core.provider.historyMatches
import app.chud.core.provider.libraryFiles
import app.chud.core.provider.libraryUpload
import app.chud.core.provider.WritingLibraryTarget
import app.chud.core.provider.CanvasTarget
import app.chud.core.provider.CanvasDocument
import app.chud.core.provider.canvasDocument
import app.chud.core.provider.WritingLibraryVersion
import app.chud.core.provider.WritingLibraryObservation
import app.chud.core.provider.writingLibrary
import app.chud.core.provider.writingLibraryPreview
import app.chud.core.provider.WritingLibraryPreview
import app.chud.core.provider.WritingLibraryHistory
import app.chud.core.provider.WritingLibraryHistorical
import app.chud.core.provider.writingLibraryHistory
import app.chud.core.provider.writingLibraryHistorical
import app.chud.core.provider.modelCatalogue
import app.chud.core.provider.composerTools
import app.chud.core.provider.projectThreads
import app.chud.core.provider.projects
import app.chud.core.provider.plugins
import app.chud.core.provider.ProviderPlugin
import app.chud.core.provider.ProviderProjectSource
import app.chud.core.provider.projectSources
import app.chud.core.provider.ProviderProjectDetails
import app.chud.core.provider.projectDetails
import app.chud.core.provider.sharedThread
import app.chud.core.provider.sharedPostThread
import app.chud.core.provider.shareAudience
import app.chud.core.provider.ownedShareIds
import app.chud.core.provider.sharedLinks
import app.chud.core.provider.sharedLinkRemoval
import app.chud.core.provider.conversationDeleteFilesAvailable
import app.chud.core.provider.conversationDeleted
import app.chud.core.provider.thread
import app.chud.core.provider.temporaryChatPersonalization
import app.chud.core.provider.streamStatus
import app.chud.core.provider.titleUpdate
import app.chud.core.provider.trainingUpdate
import app.chud.core.provider.transcription
import app.chud.core.provider.usage
import app.chud.core.provider.dot
import app.chud.core.provider.dotDelivery
import app.chud.core.provider.subagentTurns
import app.chud.core.provider.voiceUpdate
import app.chud.core.provider.voices
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal interface ConversationFeed {
    val followsConversations: Boolean get() = false
    suspend fun streamStatus(id: String, scope: String): app.chud.core.provider.ProviderStreamStatus = app.chud.core.provider.ProviderStreamStatus.UNKNOWN
    suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd = throw ProviderReadFailure(-3)
    suspend fun changes(scope: String, id: String, observe: suspend (TurnStreamEvent) -> Unit): Unit = kotlinx.coroutines.awaitCancellation()
    suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd =
        throw ProviderReadFailure(-3)
    suspend fun steer(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd =
        throw ProviderReadFailure(-3)
    fun stopTurn() {}
    suspend fun regenerate(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd = throw ProviderReadFailure(-3)
    fun stopRegeneration() {}
    suspend fun session(): String = list(0, null).scope
    suspend fun transcribe(address: ComposerAddress, recording: DictationRecording): String
    suspend fun list(offset: Int, scope: String?): ProviderConversationPage
    suspend fun search(scope: String, query: String, cursor: String?): ProviderCursorPage<ProviderHistoryMatch>
    suspend fun archived(offset: Int, scope: String): ProviderConversationPage
    suspend fun thread(id: String, scope: String): ProviderThread
    suspend fun renameThread(id: String, scope: String, previous: String?, title: String): ProviderTitleUpdate
    suspend fun setArchived(id: String, scope: String, archived: Boolean): ProviderArchiveUpdate
    suspend fun conversationDeleteOptions(scope: String): Boolean = throw ProviderReadFailure(-3)
    suspend fun deleteConversation(intent: ConversationDeleteIntent, grant: suspend () -> Boolean): ConversationDeleteOutcome = throw ProviderReadFailure(-3)
    suspend fun conversationDeletion(scope: String, id: String): ConversationDeletionState = throw ProviderReadFailure(-3)
    suspend fun saveTemporaryChat(intent: TemporaryChatSaveIntent, grant: suspend () -> Boolean): TemporaryChatSaveResult = throw ProviderReadFailure(-3)
    suspend fun temporaryChatPersonalization(scope: String): app.chud.core.provider.TemporaryChatPersonalization = throw ProviderReadFailure(-3)
    suspend fun models(scope: String): List<ProviderModel>
    suspend fun modelCatalogue(scope: String): ModelCatalogue = ModelCatalogue(models(scope))
    suspend fun cachedModelCatalogue(scope: String): ModelCatalogue? = null
    suspend fun usage(scope: String): ProviderUsage
    suspend fun dot(scope: String): app.chud.core.provider.ProviderDot = throw ProviderReadFailure(-3)
    suspend fun sendDot(intent: app.chud.core.provider.DotSendIntent, grant: suspend () -> Boolean): app.chud.core.provider.DotSendResult = throw ProviderReadFailure(-3)
    suspend fun dotDelivery(intent: app.chud.core.provider.DotSendIntent, receipt: String?): String? = throw ProviderReadFailure(-3)
    suspend fun subagentTurns(scope: String, target: app.chud.core.provider.ProviderSubagentSource): app.chud.core.provider.ProviderSubagentSnapshot = throw ProviderReadFailure(-3)
    suspend fun voices(scope: String): ProviderVoiceCatalogue
    suspend fun setVoice(scope: String, voice: String): ProviderVoiceUpdate
    suspend fun dataControls(scope: String): ProviderDataControls
    suspend fun setTrainingPreference(scope: String, allowed: Boolean): ProviderTrainingUpdate
    suspend fun instructions(scope: String): ProviderInstructions
    suspend fun updateInstructions(scope: String, before: ProviderInstructions, edited: ProviderInstructions): ProviderInstructionsUpdate
    suspend fun memorySettings(scope: String): ProviderMemorySettings
    suspend fun savedMemories(scope: String): ProviderSavedMemories
    suspend fun sharedLinks(scope: String, offset: Int): ProviderSharedLinkPage
    suspend fun removeSharedLink(intent: SharedLinkRemovalIntent, grant: suspend () -> Boolean): ReplyShareDeleteResult = throw ProviderReadFailure(-3)
    suspend fun sharedLinkRemoval(scope: String, id: String, workspaceLink: Boolean): app.chud.core.provider.SharedLinkRemovalState = throw ProviderReadFailure(-3)
    suspend fun sharedThread(id: String, scope: String): ProviderThread
    suspend fun sharedPost(id: String, scope: String): ProviderThread = throw ProviderReadFailure(-3)
    suspend fun shareAudience(scope: String): app.chud.core.ShareAudience = throw ProviderReadFailure(-3)
    suspend fun ownedShareIds(scope: String, kind: app.chud.core.ReplyShareKind): Set<String> = throw ProviderReadFailure(-3)
    suspend fun createReplyShare(intent: ReplyShareIntent, grant: suspend () -> Boolean): ReplyShareResult = throw ProviderReadFailure(-3)
    suspend fun deleteReplyShare(intent: ReplyShareDeleteIntent, grant: suspend () -> Boolean): ReplyShareDeleteResult = throw ProviderReadFailure(-3)
    suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject>
    suspend fun projectThreads(id: String, scope: String, cursor: String?): ProviderCursorPage<ProviderConversation>
    suspend fun plugins(scope: String, cursor: String?): ProviderCursorPage<ProviderPlugin> = throw ProviderReadFailure(-3)
    suspend fun projectSources(scope: String, project: String, cursor: String?): ProviderCursorPage<ProviderProjectSource> = throw ProviderReadFailure(-3)
    suspend fun changeProjectSource(intent: ProjectSourceIntent, grant: suspend () -> Boolean): ProjectSourceMutationResult = throw ProviderReadFailure(-3)

    suspend fun projectDetails(scope: String, id: String): ProviderProjectDetails = throw ProviderReadFailure(-3)
    suspend fun createProject(intent: ProjectCreateIntent, grant: suspend () -> Boolean): ProjectCreateResult = throw ProviderReadFailure(-3)
    suspend fun libraryFiles(scope: String, cursor: String?): ProviderCursorPage<ProviderLibraryFile>
    suspend fun uploadToLibrary(
        address: ComposerAddress, attachment: ComposerAttachment.Local, body: ByteArray,
        checkpoint: suspend (AttachmentUpload) -> Unit,
    ): ProviderLibraryUpload
    suspend fun libraryNode(scope: String, libraryId: String, fileId: String): ProviderLibraryFile
    suspend fun writingLibrary(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryObservation = throw ProviderReadFailure(-3)
    suspend fun canvasDocument(scope: String, target: CanvasTarget, known: String?): CanvasDocument = throw ProviderReadFailure(-3)
    suspend fun writingLibraryPreview(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryPreview = throw ProviderReadFailure(-3)
    suspend fun writingLibraryHistory(scope: String, target: WritingLibraryTarget, cursor: String?): WritingLibraryHistory = throw ProviderReadFailure(-3)
    suspend fun writingLibraryHistorical(scope: String, target: WritingLibraryTarget, cursor: String?, version: WritingLibraryVersion): WritingLibraryHistorical = throw ProviderReadFailure(-3)
    suspend fun saveWriting(intent: WritingSaveIntent, content: String, firstEmailHeaders: app.chud.core.WritingEmailHeaders? = null, grant: suspend () -> Boolean): WritingSaveResult = throw ProviderReadFailure(-3)
    suspend fun restoreWriting(intent: WritingSaveIntent, cursor: String?, grant: suspend () -> Boolean): WritingSaveResult = throw ProviderReadFailure(-3)
    suspend fun writingSaveObservation(scope: String, target: app.chud.core.provider.WritingSaveTarget, checkEmailHeaders: Boolean = false): WritingSaveObservation = throw ProviderReadFailure(-3)
    suspend fun composerTools(scope: String, target: app.chud.core.provider.ComposerToolsTarget): app.chud.core.provider.ProviderComposerTools = throw ProviderReadFailure(-3)
    suspend fun cachedComposerTools(scope: String): app.chud.core.provider.ProviderComposerTools? = null
    suspend fun embeddedImage(target: EmbeddedImageTarget): ByteArray
    suspend fun downloadFile(target: ReplyFileTarget, maximum: Long,
        metadata: (ReplyFileMetadata) -> Unit, write: suspend (ByteArray) -> Unit): Long = throw ProviderReadFailure(-3)
}

internal class ProviderReadFailure(val code: Int) : RuntimeException("Conversation request failed")
internal class LibraryUploadFailure(val stage: String, val code: Int, val reason: String?, val refused: Boolean) :
    RuntimeException("Library upload failed")

internal data class ConversationFollowTarget(val scope: String, val conversation: String, val head: String, val prompt: String, val topic: String? = null, val exchange: String? = null)

internal data class ReadAloudTarget(val scope: String, val conversation: String, val message: String)
internal data class EmbeddedImageTarget(
    val scope: String,
    val conversation: String,
    val head: String,
    val node: String,
    val message: String,
    val pointer: String,
    val shared: Boolean,
    val file: app.chud.core.ConversationFile? = null,
    val post: String? = null,
    val librarySource: WritingLibraryMediaSource? = null,
) {
    init { require(librarySource == null || file != null && !shared && post == null && librarySource.matches(conversation, head, node, message)) }
}

/** A current document version, separate from the original reply's asset receipts. */
internal data class WritingLibraryMediaSource(val target: WritingLibraryTarget, val version: WritingLibraryVersion) {
    fun matches(conversation: String, head: String, node: String, message: String) =
        target.conversation == conversation && target.head == head && target.node == node && target.message == message
}

internal sealed interface ReplyFileTarget {
    val scope: String
    val conversation: String
    val head: String
    val node: String
    val message: String
    val shared: Boolean
    val name: String
    val post: String? get() = null
}

internal data class GeneratedFileTarget(
    override val scope: String, override val conversation: String, override val head: String, override val node: String, override val message: String,
    val file: app.chud.core.ConversationFile, override val shared: Boolean, val preview: Boolean = false, override val post: String? = null,
    val librarySource: WritingLibraryMediaSource? = null,
) : ReplyFileTarget {
    init { require(librarySource == null || !shared && post == null && librarySource.matches(conversation, head, node, message)) }
    override val name: String get() = file.name
}

internal data class AttachmentFileTarget(
    override val scope: String, override val conversation: String, override val head: String, override val node: String, override val message: String,
    val attachment: app.chud.core.MessageAttachment, override val shared: Boolean, override val post: String? = null,
) : ReplyFileTarget {
    init { require(attachment.reference != null) }
    override val name: String get() = attachment.displayName
}
internal data class ReplyFileMetadata(val mime: String, val length: Long?)

internal class LiveConversationSource(private val context: Context, private val runtimeBacked: Boolean = false) : ConversationFeed {
    private var turnTransport: LiveTurnTransport? = null
    private var steeringTransport: LiveTurnTransport? = null
    private var followTransport: LiveTurnTransport? = null
    private var changeTransport: LiveTurnTransport? = null
    private var regenerationTransport: LiveTurnTransport? = null
    private var replyShareTransport: LiveConversationSource? = null
    private var conversationActionTransport: LiveConversationSource? = null
    private val conversationActionLock = Mutex()
    private var documentReadTransport: LiveConversationSource? = null
    private val documentReadLock = Mutex()
    private var writingSaveTransport: LiveConversationSource? = null
    private val writingSaveLock = Mutex()
    private val composerToolsLock = Mutex()
    private var composerToolsTransport: LiveConversationSource? = null
    private var dotMessageTransport: LiveConversationSource? = null
    private val document get() = if (runtimeBacked) "https://chatgpt.com/" else DOCUMENT
    override val followsConversations = true

    override suspend fun changes(scope: String, id: String, observe: suspend (TurnStreamEvent) -> Unit) {
        check(changeTransport == null)
        val transport = LiveTurnTransport(context)
        changeTransport = transport
        try {
            val result = transport.changes(scope, id, observe)
            if (result.status == 401 || result.status == 409) throw ProviderReadFailure(result.status)
        }
        finally { if (changeTransport === transport) changeTransport = null }
    }

    override suspend fun streamStatus(id: String, scope: String) =
        read(JSONObject().put("kind", "streamStatus").put("id", id), scope).streamStatus()

    override suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
        check(followTransport == null)
        val transport = LiveTurnTransport(context)
        followTransport = transport
        try { return transport.follow(target, observe) }
        finally { if (followTransport === transport) followTransport = null }
    }

    override suspend fun submit(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
        check(turnTransport == null)
        val transport = LiveTurnTransport(context)
        turnTransport = transport
        try {
            return transport.submit(request, observe)
        } finally {
            if (turnTransport === transport) turnTransport = null
        }
    }

    override fun stopTurn() { turnTransport?.stop() }
    override suspend fun regenerate(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
        require(request.configuration?.regeneration != null)
        check(regenerationTransport == null)
        val transport = LiveTurnTransport(context)
        regenerationTransport = transport
        try { return transport.submit(request, observe) }
        finally { if (regenerationTransport === transport) regenerationTransport = null }
    }
    override fun stopRegeneration() { regenerationTransport?.stop() }
    override suspend fun steer(request: app.chud.core.TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
        require(request.configuration?.steering != null)
        check(steeringTransport == null)
        val transport = LiveTurnTransport(context)
        steeringTransport = transport
        try { return transport.submit(request, observe) }
        finally { if (steeringTransport === transport) steeringTransport = null }
    }
    private val lock = Mutex()
    private var imageTransport: LiveConversationSource? = null
    private val origin = "https://chatgpt.com".toUri()
    private val ui = Handler(Looper.getMainLooper())
    private val script by lazy { context.providerScript("conversation-source.js") }
    private var view: WebView? = null
    private var readiness: CompletableDeferred<Unit>? = null
    private var closeRequest: (() -> Unit)? = null
    private var closed = false

    override suspend fun session(): String = read(JSONObject().put("kind", "session"), null).scope

    override suspend fun search(scope: String, query: String, cursor: String?): ProviderCursorPage<ProviderHistoryMatch> {
        val request = JSONObject().put("kind", "search").put("query", query).put("cursor", cursor)
        val packet = read(request, scope, cancelRemote = true)
        return withContext(Dispatchers.Default) { packet.historyMatches() }
    }

    override suspend fun list(offset: Int, scope: String?): ProviderConversationPage {
        val packet = read(JSONObject().put("kind", "list").put("offset", offset), scope)
        return withContext(Dispatchers.Default) { packet.conversations(offset, PAGE_SIZE) }
    }

    override suspend fun archived(offset: Int, scope: String): ProviderConversationPage {
        val request = JSONObject().put("kind", "list").put("offset", offset).put("archived", true)
        val packet = read(request, scope)
        return withContext(Dispatchers.Default) { packet.conversations(offset, PAGE_SIZE, archived = true) }
    }

    override suspend fun thread(id: String, scope: String): ProviderThread {
        val packet = read(JSONObject().put("kind", "thread").put("id", id), scope)
        return withContext(Dispatchers.Default) { packet.thread(id) }
    }

    override suspend fun renameThread(id: String, scope: String, previous: String?, title: String): ProviderTitleUpdate {
        val request = JSONObject().put("kind", "renameConversation").put("id", id)
            .put("previous", previous ?: JSONObject.NULL).put("title", title)
        val packet = read(request, scope)
        return withContext(Dispatchers.Default) { packet.titleUpdate(id, title) }
    }

    override suspend fun setArchived(id: String, scope: String, archived: Boolean): ProviderArchiveUpdate {
        val request = JSONObject().put("kind", "archiveConversation").put("id", id).put("archived", archived)
        val packet = read(request, scope)
        return withContext(Dispatchers.Default) { packet.archiveUpdate(id, archived) }
    }

    override suspend fun conversationDeleteOptions(scope: String): Boolean = conversationActionRuntime { transport ->
        val packet = transport.read(JSONObject().put("kind", "conversationDeleteOptions"), scope)
        packet.conversationDeleteFilesAvailable()
    }

    override suspend fun deleteConversation(intent: ConversationDeleteIntent, grant: suspend () -> Boolean): ConversationDeleteOutcome = conversationActionRuntime { transport ->
        val value = transport.permittedAction(JSONObject().put("kind", "deleteConversation").put("operation", intent.operation)
            .put("intent", intent.json()), intent.scope, intent.operation, grant)
        require(value.getString("id") == intent.id)
        ConversationDeleteOutcome.valueOf(value.getString("outcome").uppercase()).also {
            require(it == ConversationDeleteOutcome.REFUSED || value.getBoolean("dispatched"))
        }
    }

    override suspend fun conversationDeletion(scope: String, id: String): ConversationDeletionState = conversationActionRuntime { transport ->
        if (transport.read(JSONObject().put("kind", "conversationDeletion").put("id", id), scope).conversationDeleted(id))
            ConversationDeletionState.DELETED else ConversationDeletionState.PRESENT
    }

    override suspend fun saveTemporaryChat(intent: TemporaryChatSaveIntent, grant: suspend () -> Boolean): TemporaryChatSaveResult = conversationActionRuntime { transport ->
        val value = transport.permittedAction(JSONObject().put("kind", "saveTemporaryChat").put("operation", intent.operation)
            .put("intent", intent.json()), intent.scope, intent.operation, grant)
        val id = value.optString("conversation").takeUnless { value.isNull("conversation") }
        val refused = value.getBoolean("refused")
        require(id == null || !refused && value.getBoolean("dispatched"))
        if (id != null) require(id.matches(Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)))
        TemporaryChatSaveResult(id, refused)
    }

    override suspend fun temporaryChatPersonalization(scope: String): app.chud.core.provider.TemporaryChatPersonalization = conversationActionRuntime {
        it.read(JSONObject().put("kind", "temporaryChatPersonalization"), scope).temporaryChatPersonalization()
    }

    private suspend fun <T> conversationActionRuntime(block: suspend (LiveConversationSource) -> T): T = conversationActionLock.withLock {
        check(!runtimeBacked && !closed)
        val transport = withContext(Dispatchers.Main.immediate) { LiveConversationSource(context, runtimeBacked = true) }
        conversationActionTransport = transport
        try { block(transport) }
        finally { withContext(NonCancellable + Dispatchers.Main.immediate) {
            transport.close(); if (conversationActionTransport === transport) conversationActionTransport = null
        } }
    }

    override suspend fun models(scope: String): List<ProviderModel> = modelCatalogue(scope).models

    override suspend fun composerTools(scope: String, target: app.chud.core.provider.ComposerToolsTarget): app.chud.core.provider.ProviderComposerTools = composerToolsLock.withLock {
        if (closed) throw ProviderReadFailure(0)
        val transport = LiveConversationSource(context, runtimeBacked = true); composerToolsTransport = transport
        try {
            val request = JSONObject().put("kind", "composerTools").put("target", target.json())
            val wire = transport.readWire(request, scope, cancelRemote = true)
            val result = withContext(Dispatchers.Default) { decode(wire, scope).composerTools(target) }
            if (wire.toByteArray(Charsets.UTF_8).size <= 128 * 1024) withContext(Dispatchers.IO) {
                val file = composerToolsCache(scope)
                try {
                    val out = file.startWrite()
                    try { out.write(wire.toByteArray(Charsets.UTF_8)); file.finishWrite(out) }
                    catch (failure: IOException) { file.failWrite(out) }
                } catch (_: IOException) { /* A failed optional metadata cache does not discard live tools. */ }
            }
            result
        } finally { withContext(NonCancellable + Dispatchers.Main.immediate) {
            transport.close(); if (composerToolsTransport === transport) composerToolsTransport = null
        } }
    }

    override suspend fun cachedComposerTools(scope: String): app.chud.core.provider.ProviderComposerTools? = withContext(Dispatchers.IO) {
        val file = composerToolsCache(scope)
        if (!file.baseFile.isFile || file.baseFile.length() > 128 * 1024) return@withContext null
        runCatching {
            val wire = file.readFully().toString(Charsets.UTF_8)
            val value = JSONObject(wire).getJSONObject("payload").getJSONObject("target")
            val target = app.chud.core.provider.ComposerToolsTarget(value.getString("model"), if (value.isNull("project")) null else value.getString("project"),
                value.getBoolean("workMode"), value.getBoolean("temporary"))
            decode(wire, scope).composerTools(target)
        }.getOrNull()
    }
    private fun composerToolsCache(scope: String): AtomicFile {
        require(scope.matches(Regex("[a-f0-9]{64}")))
        // One last catalogue, not a durable inventory of models/projects or tool metadata.
        return AtomicFile(File(context.noBackupFilesDir, "composer-tools-$scope.json"))
    }

    override suspend fun modelCatalogue(scope: String): ModelCatalogue {
        val wire = readWire(JSONObject().put("kind", "models"), scope, cancelRemote = false)
        val catalogue = withContext(Dispatchers.Default) { decode(wire, scope).modelCatalogue() }
        if (wire.length <= MAX_MODEL_CACHE_BYTES) withContext(Dispatchers.IO) {
            val file = modelCache(scope)
            try {
                val stream = file.startWrite()
                try {
                    stream.write(wire.toByteArray(Charsets.UTF_8))
                    file.finishWrite(stream)
                } catch (failure: IOException) {
                    file.failWrite(stream)
                }
            } catch (_: IOException) {
                // The live catalogue remains usable if Android cannot update the local copy.
            }
        }
        return catalogue
    }

    override suspend fun cachedModelCatalogue(scope: String): ModelCatalogue? = withContext(Dispatchers.IO) {
        val file = modelCache(scope)
        if (!file.baseFile.isFile || file.baseFile.length() > MAX_MODEL_CACHE_BYTES) return@withContext null
        runCatching { decode(file.readFully().toString(Charsets.UTF_8), scope).modelCatalogue() }.getOrNull()
    }

    private fun modelCache(scope: String): AtomicFile {
        require(scope.length == 64 && scope.all { it in '0'..'9' || it in 'a'..'f' })
        return AtomicFile(File(context.noBackupFilesDir, "model-catalogue-$scope.json"))
    }

    override suspend fun usage(scope: String): ProviderUsage {
        val packet = read(JSONObject().put("kind", "usage"), scope)
        return withContext(Dispatchers.Default) { packet.usage() }
    }

    override suspend fun dot(scope: String): app.chud.core.provider.ProviderDot =
        read(JSONObject().put("kind", "dot"), scope, cancelRemote = true).dot()

    private fun dotTarget(target: app.chud.core.provider.DotMessageTarget) = JSONObject().put("dot", target.dot).put("room", target.room).put("owner", target.owner)
    override suspend fun sendDot(intent: app.chud.core.provider.DotSendIntent, grant: suspend () -> Boolean): app.chud.core.provider.DotSendResult {
        check(!runtimeBacked && dotMessageTransport == null)
        val transport = withContext(Dispatchers.Main.immediate) { LiveConversationSource(context, runtimeBacked = true) }
        dotMessageTransport = transport
        try { return transport.performDotSend(intent, grant) }
        finally { withContext(NonCancellable + Dispatchers.Main.immediate) {
            if (dotMessageTransport === transport) dotMessageTransport = null
            transport.close()
        } }
    }
    private suspend fun performDotSend(intent: app.chud.core.provider.DotSendIntent, grant: suspend () -> Boolean): app.chud.core.provider.DotSendResult {
        val payload = permittedAction(JSONObject().put("kind", "sendDotMessage").put("operation", intent.operation)
            .put("text", intent.text).put("target", dotTarget(intent.target)), intent.scope, intent.operation, grant)
        return app.chud.core.provider.DotSendResult(payload.optString("message").takeIf { it.isNotBlank() && it != "null" }, payload.optBoolean("refused"))
    }
    override suspend fun dotDelivery(intent: app.chud.core.provider.DotSendIntent, receipt: String?): String? {
        val response = read(JSONObject().put("kind", "dotDelivery").put("operation", intent.operation).put("text", intent.text)
            .put("target", dotTarget(intent.target)).put("receipt", receipt), intent.scope, cancelRemote = true)
        return withContext(Dispatchers.Default) { response.dotDelivery(intent, receipt) }
    }

    override suspend fun subagentTurns(scope: String, target: app.chud.core.provider.ProviderSubagentSource): app.chud.core.provider.ProviderSubagentSnapshot {
        if (!thread(target.conversation, scope).hasSubagentSource(target)) throw ProviderReadFailure(412)
        val source = JSONObject().put("conversation", target.conversation).put("head", target.head).put("node", target.node)
            .put("message", target.message).put("thread", target.thread).put("event", target.event)
        return read(JSONObject().put("kind", "subagentTurns").put("source", source), scope, cancelRemote = true).subagentTurns(target)
    }

    override suspend fun instructions(scope: String): ProviderInstructions =
        read(JSONObject().put("kind", "instructions"), scope, cancelRemote = true).instructions()

    override suspend fun updateInstructions(
        scope: String, before: ProviderInstructions, edited: ProviderInstructions,
    ): ProviderInstructionsUpdate {
        val expected = JSONObject()
        val changes = JSONObject()
        if (before.enabled != edited.enabled) {
            expected.put("enabled", requireNotNull(before.enabled))
            changes.put("enabled", requireNotNull(edited.enabled))
        }
        for (field in InstructionField.entries) {
            if (before[field] == edited[field]) continue
            expected.put(field.parameter, before[field])
            changes.put(field.parameter, edited[field])
        }
        val request = JSONObject().put("kind", "updateInstructions").put("expected", expected).put("changes", changes)
        return read(request, scope).instructionsUpdate()
    }

    override suspend fun memorySettings(scope: String): ProviderMemorySettings =
        read(JSONObject().put("kind", "memorySettings"), scope, cancelRemote = true).memorySettings()

    override suspend fun savedMemories(scope: String): ProviderSavedMemories =
        read(JSONObject().put("kind", "savedMemories"), scope, cancelRemote = true).savedMemories()

    override suspend fun voices(scope: String): ProviderVoiceCatalogue =
        read(JSONObject().put("kind", "voices"), scope).voices()

    override suspend fun setVoice(scope: String, voice: String): ProviderVoiceUpdate {
        val request = JSONObject().put("kind", "voicePreference").put("voice", voice)
        return read(request, scope).voiceUpdate(voice)
    }

    override suspend fun dataControls(scope: String): ProviderDataControls {
        val packet = read(JSONObject().put("kind", "dataControls"), scope)
        return packet.dataControls()
    }

    override suspend fun setTrainingPreference(scope: String, allowed: Boolean): ProviderTrainingUpdate {
        val request = JSONObject().put("kind", "trainingPreference").put("allowed", allowed)
        return read(request, scope).trainingUpdate(allowed)
    }

    override suspend fun sharedLinks(scope: String, offset: Int): ProviderSharedLinkPage {
        val request = JSONObject().put("kind", "sharedLinks").put("offset", offset)
        val packet = read(request, scope)
        return withContext(Dispatchers.Default) { packet.sharedLinks(offset, PAGE_SIZE) }
    }

    override suspend fun libraryFiles(scope: String, cursor: String?): ProviderCursorPage<ProviderLibraryFile> {
        val packet = read(JSONObject().put("kind", "library").put("cursor", cursor), scope)
        return withContext(Dispatchers.Default) { packet.libraryFiles() }
    }

    override suspend fun libraryNode(scope: String, libraryId: String, fileId: String): ProviderLibraryFile {
        val request = JSONObject().put("kind", "libraryNode").put("libraryId", libraryId).put("fileId", fileId)
        val node = read(request, scope).libraryFiles().items.single()
        check(node.id == libraryId && node.fileId == fileId)
        return node
    }

    override suspend fun writingLibrary(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryObservation =
        writingLibraryRead(scope, target, known, "writingLibrary") { writingLibrary(target, known) }

    override suspend fun canvasDocument(scope: String, target: CanvasTarget, known: String?): CanvasDocument = documentRead(scope,
        JSONObject().put("kind", "canvasDocument").put("id", target.conversation).put("head", target.head)
            .put("node", target.node).put("message", target.message).put("callNode", target.callNode).put("callMessage", target.callMessage)
            .put("document", target.document).put("sourceDigest", target.sourceDigest).put("known", known)) { canvasDocument(target, known) }

    override suspend fun writingLibraryPreview(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryPreview =
        writingLibraryRead(scope, target, known, "writingLibraryPreview") { writingLibraryPreview(target, known) }

    override suspend fun writingLibraryHistory(scope: String, target: WritingLibraryTarget, cursor: String?): WritingLibraryHistory =
        writingLibraryRead(scope, target, null, "writingLibraryHistory", { put("cursor", cursor) }) { writingLibraryHistory(target, cursor) }

    override suspend fun writingLibraryHistorical(scope: String, target: WritingLibraryTarget, cursor: String?, version: WritingLibraryVersion): WritingLibraryHistorical =
        writingLibraryRead(scope, target, null, "writingLibraryHistorical", {
            put("cursor", cursor); put("version", JSONObject().put("file", version.file).put("number", version.number))
        }) { writingLibraryHistorical(target, version) }

    private suspend fun <T> writingLibraryRead(scope: String, target: WritingLibraryTarget, known: WritingLibraryVersion?,
        kind: String, configure: JSONObject.() -> Unit = {}, decode: ProviderResponse.() -> T): T {
        val request = JSONObject().put("kind", kind).put("id", target.conversation).put("head", target.head)
            .put("node", target.node).put("message", target.message).put("key", target.key).put("library", target.library)
            .put("sourceDigest", target.sourceDigest)
        if (known != null) request.put("known", JSONObject().put("file", known.file).put("number", known.number))
        request.configure()
        return documentRead(scope, request, decode)
    }

    private suspend fun <T> documentRead(scope: String, request: JSONObject, decode: ProviderResponse.() -> T): T = documentReadLock.withLock {
        // A document transfer must not occupy the foreground conversation's request lane.
        if (closed) throw ProviderReadFailure(0)
        val transport = LiveConversationSource(context)
        documentReadTransport = transport
        try {
            transport.read(request, scope, cancelRemote = true).decode()
        } finally {
            if (documentReadTransport === transport) documentReadTransport = null
            withContext(NonCancellable + Dispatchers.Main.immediate) { transport.close() }
        }
    }

    override suspend fun saveWriting(intent: WritingSaveIntent, content: String, firstEmailHeaders: app.chud.core.WritingEmailHeaders?, grant: suspend () -> Boolean): WritingSaveResult {
        require(intent.restoreVersion == null)
        return changeWriting(intent, "saveWriting", { put("content", content).put("firstEmailHeaders", firstEmailHeaders?.json()) }, grant)
    }

    override suspend fun restoreWriting(intent: WritingSaveIntent, cursor: String?, grant: suspend () -> Boolean): WritingSaveResult {
        require(intent.restoreVersion != null)
        return changeWriting(intent, "restoreWriting", { put("cursor", cursor) }, grant)
    }

    private suspend fun changeWriting(intent: WritingSaveIntent, kind: String, configure: JSONObject.() -> Unit,
        grant: suspend () -> Boolean): WritingSaveResult = writingSaveLock.withLock {
        if (closed) throw ProviderReadFailure(0)
        val transport = LiveConversationSource(context); writingSaveTransport = transport
        try {
            val request = intent.target.json().put("kind", kind).put("operation", intent.operation).put("intent", intent.json()).apply(configure)
            val value = transport.permittedAction(request, intent.scope, intent.operation, grant)
            val acknowledged = value.getBoolean("acknowledged"); val refused = value.getBoolean("refused")
            val dispatched = value.getBoolean("dispatched")
            require(!acknowledged || dispatched && !refused)
            val number = if (value.isNull("restoredNumber")) null else value.get("restoredNumber").let { raw ->
                require(raw is Number)
                raw.toDouble().also { require(it.isFinite() && it in 0.0..9007199254740991.0 && it % 1.0 == 0.0) }.toLong()
            }
            require(number == null || intent.restoreVersion != null)
            WritingSaveResult(acknowledged, refused, dispatched, value.optInt("code"), value.optJSONObject("receipt")?.writingVersion(), number)
        } finally { withContext(NonCancellable + Dispatchers.Main.immediate) {
            transport.close(); if (writingSaveTransport === transport) writingSaveTransport = null
        } }
    }

    override suspend fun writingSaveObservation(scope: String, target: app.chud.core.provider.WritingSaveTarget, checkEmailHeaders: Boolean): WritingSaveObservation = writingSaveLock.withLock {
        if (closed) throw ProviderReadFailure(0)
        val transport = LiveConversationSource(context); writingSaveTransport = transport
        try {
            val packet = transport.readWire(target.json().put("kind", "writingSaveObservation").put("checkEmailHeaders", checkEmailHeaders), scope, cancelRemote = true)
            val data = JSONObject(packet).also { require(it.getString("scope") == scope) }.getJSONObject("payload")
            val digest = if (data.isNull("digest")) null else data.getString("digest").also { require(it.matches(Regex("[a-f0-9]{64}"))) }
            val headers = if (!data.has("emailHeadersDigest") || data.isNull("emailHeadersDigest")) null else data.getString("emailHeadersDigest").also {
                require(it.matches(Regex("[a-f0-9]{64}")))
            }
            WritingSaveObservation(digest, data.optJSONObject("version")?.writingVersion(), headers).also { require((target.library == null) == (it.version == null)) }
        } finally { withContext(NonCancellable + Dispatchers.Main.immediate) {
            transport.close(); if (writingSaveTransport === transport) writingSaveTransport = null
        } }
    }

    private fun JSONObject.writingVersion(): WritingLibraryVersion {
        val file = getString("file").also { require(it.matches(Regex("[A-Za-z0-9_-]{1,192}"))) }
        val raw = get("number"); require(raw is Number)
        val number = raw.toDouble().also { require(it.isFinite() && it in 0.0..9007199254740991.0 && it % 1.0 == 0.0) }.toLong()
        return WritingLibraryVersion(file, number)
    }

    override suspend fun embeddedImage(target: EmbeddedImageTarget): ByteArray = withContext(Dispatchers.Main.immediate) {
        if (closed) throw ProviderReadFailure(0)
        if (target.file != null) {
            require(target.pointer == target.file.href)
            val buffer = ByteArrayOutputStream()
            downloadFile(GeneratedFileTarget(target.scope, target.conversation, target.head, target.node, target.message,
                target.file, target.shared, preview = true, post = target.post, librarySource = target.librarySource), MAX_EMBEDDED_IMAGE_BYTES, { metadata ->
                if (metadata.mime !in setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/avif", "image/svg+xml", "application/octet-stream", "application/xml", "text/xml", "text/plain"))
                    throw ProviderReadFailure(-2)
            }) { buffer.write(it) }
            return@withContext buffer.toByteArray()
        }
        val transport = imageTransport ?: LiveConversationSource(context).also { imageTransport = it }
        transport.readEmbeddedImage(target)
    }

    override suspend fun downloadFile(target: ReplyFileTarget, maximum: Long,
        metadata: (ReplyFileMetadata) -> Unit, write: suspend (ByteArray) -> Unit): Long = withContext(Dispatchers.Main.immediate) {
        if (closed) throw ProviderReadFailure(0)
        val transport = LiveConversationSource(context)
        try { transport.readGeneratedFile(target, maximum, metadata, write) } finally { transport.close() }
    }

    private suspend fun readGeneratedFile(target: ReplyFileTarget, maximum: Long,
        metadata: (ReplyFileMetadata) -> Unit, write: suspend (ByteArray) -> Unit): Long = lock.withLock {
        require(maximum in 1..9_007_199_254_740_991L)
        requireMediaPort()
        val nonce = UUID.randomUUID().toString()
        val request = JSONObject().put("id", target.conversation)
            .put("head", target.head).put("node", target.node).put("message", target.message)
            .put("shared", target.shared).put("post", target.post).put("maximum", maximum)
        when (target) {
            is GeneratedFileTarget -> {
                request.put("kind", "generatedFile").put("href", target.file.href).put("path", target.file.path)
                    .put("sourceDigest", target.file.sourceDigest).put("preview", target.preview)
                target.librarySource?.let { source ->
                    request.put("kind", "writingLibraryFile").put("key", source.target.key).put("library", source.target.library)
                        .put("sourceDigest", source.target.sourceDigest).put("documentDigest", target.file.sourceDigest)
                        .put("version", JSONObject().put("file", source.version.file).put("number", source.version.number))
                }
            }
            is AttachmentFileTarget -> {
                val attachment = target.attachment
                val reference = checkNotNull(attachment.reference)
                request.put("kind", "messageAttachment").put("attachment", JSONObject()
                    .put("fileId", reference.fileId).put("libraryId", reference.libraryId ?: JSONObject.NULL)
                    .put("name", attachment.name ?: JSONObject.NULL).put("mime", attachment.mime ?: JSONObject.NULL)
                    .put("byteCount", attachment.byteCount ?: JSONObject.NULL))
            }
        }
        val browser = withTimeout(30_000) { start(request, target.scope, nonce) }
        val received = receiveBinary(browser, nonce, target.scope, maximum, allowEmpty = true, metadata = metadata, write = write)
        if (target is AttachmentFileTarget && target.attachment.byteCount?.let { it != received } == true) throw ProviderReadFailure(-2)
        received
    }

    private suspend fun readEmbeddedImage(target: EmbeddedImageTarget): ByteArray = lock.withLock {
        withTimeout(85_000) {
            requireMediaPort()
            val nonce = UUID.randomUUID().toString()
            val request = JSONObject().put("kind", "embeddedImage")
                .put("id", target.conversation).put("head", target.head).put("node", target.node)
                .put("message", target.message).put("pointer", target.pointer).put("shared", target.shared).put("post", target.post)
            val browser = start(request, target.scope, nonce)
            val buffer = ByteArrayOutputStream()
            receiveBinary(browser, nonce, target.scope, MAX_EMBEDDED_IMAGE_BYTES) { buffer.write(it) }
            buffer.toByteArray()
        }
    }

    override suspend fun sharedThread(id: String, scope: String): ProviderThread {
        val packet = read(JSONObject().put("kind", "shared").put("id", id), scope)
        return withContext(Dispatchers.Default) { packet.sharedThread(id) }
    }

    override suspend fun createReplyShare(intent: ReplyShareIntent, grant: suspend () -> Boolean): ReplyShareResult {
        val payload = shareAction(JSONObject().put("kind", "createReplyShare").put("intent", intent.json()), intent.scope, intent.operation, grant)
        return ReplyShareResult(payload.optJSONObject("receipt")?.replyShareReceipt(), payload.getBoolean("refused"), payload.getBoolean("dispatched"), payload.optInt("code"))
    }
    override suspend fun deleteReplyShare(intent: ReplyShareDeleteIntent, grant: suspend () -> Boolean): ReplyShareDeleteResult {
        val payload = shareAction(JSONObject().put("kind", "deleteReplyShare").put("intent", intent.json()), intent.scope, intent.operation, grant)
        return ReplyShareDeleteResult(payload.getBoolean("refused"), payload.getBoolean("dispatched"), payload.optInt("code"))
    }
    override suspend fun removeSharedLink(intent: SharedLinkRemovalIntent, grant: suspend () -> Boolean): ReplyShareDeleteResult {
        val payload = shareAction(JSONObject().put("kind", "removeSharedLink").put("intent", intent.json()), intent.scope, intent.operation, grant)
        return ReplyShareDeleteResult(payload.getBoolean("refused"), payload.getBoolean("dispatched"), payload.optInt("code"))
    }
    override suspend fun sharedLinkRemoval(scope: String, id: String, workspaceLink: Boolean): app.chud.core.provider.SharedLinkRemovalState {
        val packet = read(JSONObject().put("kind", "sharedLinkRemoval").put("id", id).put("workspaceLink", workspaceLink), scope)
        return withContext(Dispatchers.Default) { packet.sharedLinkRemoval(id, workspaceLink) }
    }
    private suspend fun shareAction(request: JSONObject, scope: String, operation: String, grant: suspend () -> Boolean): JSONObject {
        // Ready validation can read the primary source while this independent mutation transport awaits permission.
        check(replyShareTransport == null)
        val transport = LiveConversationSource(context); replyShareTransport = transport
        try { return transport.permittedAction(request.put("operation", operation), scope, operation, grant) }
        finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) {
            transport.close(); if (replyShareTransport === transport) replyShareTransport = null
        } }
    }
    override suspend fun sharedPost(id: String, scope: String): ProviderThread {
        val packet = read(JSONObject().put("kind", "sharedPost").put("id", id), scope)
        return withContext(Dispatchers.Default) { packet.sharedPostThread(id) }
    }
    override suspend fun ownedShareIds(scope: String, kind: app.chud.core.ReplyShareKind): Set<String> {
        val packet = read(JSONObject().put("kind", "ownedShareIds").put("shareKind", kind.name), scope)
        return withContext(Dispatchers.Default) { packet.ownedShareIds() }
    }
    override suspend fun shareAudience(scope: String): app.chud.core.ShareAudience {
        val packet = read(JSONObject().put("kind", "shareAudience"), scope)
        return withContext(Dispatchers.Default) { packet.shareAudience() }
    }
    override suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject> {
        val packet = read(JSONObject().put("kind", "projects").put("cursor", cursor), scope)
        return withContext(Dispatchers.Default) { packet.projects() }
    }

    override suspend fun plugins(scope: String, cursor: String?): ProviderCursorPage<ProviderPlugin> {
        val packet = read(JSONObject().put("kind", "plugins").put("cursor", cursor), scope)
        return withContext(Dispatchers.Default) { packet.plugins() }
    }

    override suspend fun projectDetails(scope: String, id: String): ProviderProjectDetails {
        val packet = read(JSONObject().put("kind", "projectDetails").put("id", id), scope)
        return withContext(Dispatchers.Default) { packet.projectDetails(id) }
    }

    override suspend fun createProject(intent: ProjectCreateIntent, grant: suspend () -> Boolean): ProjectCreateResult {
        val payload = permittedAction(JSONObject().put("kind", "createProject").put("operation", intent.operation)
            .put("name", intent.name).put("workMode", intent.workMode), intent.scope, intent.operation, grant)
        val project = payload.optJSONObject("project")?.let { ProviderProject(it.getString("id"), it.getString("title")) }
        return ProjectCreateResult(project, payload.getBoolean("refused"))
    }

    override suspend fun projectSources(scope: String, project: String, cursor: String?): ProviderCursorPage<ProviderProjectSource> {
        val packet = read(JSONObject().put("kind", "projectSources").put("id", project).put("cursor", cursor), scope)
        return withContext(Dispatchers.Default) { packet.projectSources() }
    }

    override suspend fun changeProjectSource(intent: ProjectSourceIntent, grant: suspend () -> Boolean): ProjectSourceMutationResult {
        val payload = permittedAction(JSONObject().put("kind", "changeProjectSource").put("operation", intent.operation)
            .put("target", intent.target.json()).put("remove", intent.remove?.json()), intent.scope, intent.operation, grant)
        return ProjectSourceMutationResult(payload.optJSONObject("receipt")?.projectSource(), payload.getBoolean("refused"),
            payload.getBoolean("dispatched"), payload.optInt("code", 0))
    }

    private suspend fun permittedAction(request: JSONObject, scope: String, operation: String, grant: suspend () -> Boolean): JSONObject = lock.withLock {
        withTimeout(60_000) { withContext(Dispatchers.Main.immediate) {
            val nonce = UUID.randomUUID().toString()
            val browser = start(request, scope, nonce)
            mediaPort(browser, nonce, capacity = 4) { native, incoming ->
                val ready = incoming.receive().data.orEmpty()
                if (!ready.startsWith("R")) throw ProviderReadFailure(frameCode(ready))
                val identity = JSONObject(ready.drop(1))
                if (identity.optString("scope") != scope || identity.optString("operation") != operation) throw ProviderReadFailure(409)
                if (!grant()) throw ProviderReadFailure(409)
                currentCoroutineContext().ensureActive()
                native.postMessage(WebMessageCompat("P"))
                val wire = StringBuilder()
                while (true) {
                    val frame = incoming.receive().data.orEmpty()
                    if (frame == "D") break
                    if (!frame.startsWith("C") || wire.length + frame.length > 32768) throw ProviderReadFailure(frameCode(frame))
                    wire.append(frame.drop(1))
                }
                val packet = JSONObject(wire.toString())
                if (packet.optString("scope") != scope) throw ProviderReadFailure(409)
                packet.getJSONObject("payload")
            }
        } }
    }

    override suspend fun projectThreads(id: String, scope: String, cursor: String?): ProviderCursorPage<ProviderConversation> {
        val packet = read(JSONObject().put("kind", "projectThreads").put("id", id).put("cursor", cursor), scope)
        return withContext(Dispatchers.Default) { packet.projectThreads(id) }
    }

    private suspend fun read(request: JSONObject, scope: String?, cancelRemote: Boolean = false): ProviderResponse {
        val wire = readWire(request, scope, cancelRemote)
        return withContext(Dispatchers.Default) { decode(wire, scope) }
    }

    private fun decode(wire: String, scope: String?): ProviderResponse =
        ProviderResponse.parse(wire).also { if (scope != null && it.scope != scope) throw ProviderReadFailure(409) }

    private suspend fun readWire(request: JSONObject, scope: String?, cancelRemote: Boolean): String {
        val nonce = UUID.randomUUID().toString()
        return lock.withLock {
            withTimeout(30_000) {
                withContext(Dispatchers.Main.immediate) {
                    val browser = start(request, scope, nonce)
                    receive(browser, nonce, cancelRemote)
                }
            }
        }
    }

    suspend fun readAloud(target: ReadAloudTarget, write: suspend (ByteArray) -> Unit): Long = lock.withLock {
        withContext(Dispatchers.Main.immediate) {
            requireMediaPort()
            val nonce = UUID.randomUUID().toString()
            val request = JSONObject().put("kind", "audio")
                .put("id", target.conversation).put("message", target.message)
            val browser = withTimeout(30_000) { start(request, target.scope, nonce) }
            receiveBinary(browser, nonce, target.scope, MAX_AUDIO_BYTES, write = write)
        }
    }

    override suspend fun transcribe(address: ComposerAddress, recording: DictationRecording): String {
        val audio = recording.audio
        if (audio.size !in 1..DICTATION_MAX_BYTES) throw ProviderReadFailure(-2)
        val nonce = UUID.randomUUID().toString()
        val request = JSONObject().put("kind", "dictation")
            .put("id", address.conversation).put("parent", address.parent)
            .put("length", audio.size).put("duration", recording.durationMillis)
            .put("sessionId", recording.id).put("attemptId", UUID.randomUUID().toString())
        val wire = lock.withLock {
            withTimeout(55_000) {
                withContext(Dispatchers.Main.immediate) {
                    requireMediaPort()
                    val browser = start(request, address.scope, nonce)
                    mediaPort(browser, nonce) { native, incoming ->
                        sendFileParts(native, incoming, address.scope, audio)
                        readMediaResult(incoming)
                    }
                }
            }
        }
        return withContext(Dispatchers.Default) { decode(wire, address.scope).transcription() }
    }

    override suspend fun uploadToLibrary(
        address: ComposerAddress, attachment: ComposerAttachment.Local, body: ByteArray,
        checkpoint: suspend (AttachmentUpload) -> Unit,
    ): ProviderLibraryUpload = withContext(Dispatchers.Main.immediate) {
        val transport = LiveConversationSource(context)
        try {
            transport.writeLibraryUpload(address, attachment, body, checkpoint)
        } finally {
            transport.close()
        }
    }

    internal suspend fun writeLibraryUpload(
        address: ComposerAddress, attachment: ComposerAttachment.Local, body: ByteArray,
        checkpoint: suspend (AttachmentUpload) -> Unit,
    ): ProviderLibraryUpload {
        require(body.size in 1..LIBRARY_UPLOAD_MAX_BYTES && attachment.byteCount == body.size.toLong())
        val nonce = UUID.randomUUID().toString()
        val request = JSONObject().put("kind", "libraryUpload")
            .put("id", address.conversation).put("parent", address.parent)
            .put("name", attachment.name).put("mime", attachment.mime).put("length", body.size)
            .put("uploadId", attachment.id).put("digest", attachment.sha256)
            .put("resume", attachment.upload != null && attachment.upload.state != AttachmentUploadState.REFUSED)
            .put("fileId", attachment.upload?.fileId)
        return lock.withLock {
            withTimeout(160_000) {
                withContext(Dispatchers.Main.immediate) {
                    requireMediaPort()
                    val browser = start(request, address.scope, nonce)
                    mediaPort(browser, nonce, capacity = 4) { native, incoming ->
                        fun failure(frame: String): RuntimeException {
                            if (frame.startsWith("U") && frame.length <= 512) {
                                val data = JSONObject(frame.drop(1))
                                val stage = data.getString("stage")
                                check(stage in setOf("preflight", "allocation", "destination", "transfer", "processing"))
                                val reason = (data.opt("reason") as? String)?.takeIf { it.matches(Regex("[a-z0-9_]{1,96}")) }
                                return LibraryUploadFailure(stage, data.getInt("code"), reason, data.optBoolean("refused"))
                            }
                            return ProviderReadFailure(frameCode(frame))
                        }
                        val ready = incoming.receive().data.orEmpty()
                        if (ready != "R" + address.scope) throw failure(ready)
                        if (attachment.upload == null || attachment.upload.state == AttachmentUploadState.REFUSED) checkpoint(AttachmentUpload())
                        native.postMessage(WebMessageCompat("P"))
                        val allocation = incoming.receive().data.orEmpty()
                        val fileId = allocation.drop(1)
                        if (!allocation.startsWith("F") || !LIBRARY_UPLOAD_ID.matches(fileId)) {
                            throw failure(allocation)
                        }
                        checkpoint(AttachmentUpload(fileId))
                        native.postMessage(WebMessageCompat("Q"))
                        sendFileParts(native, incoming, address.scope, body, ::failure)
                        val wire = readMediaResult(incoming) { frame ->
                            if (frame.startsWith("U")) throw failure(frame)
                            val libraryId = frame.drop(1)
                            if (!frame.startsWith("L") || !LIBRARY_UPLOAD_ID.matches(libraryId)) {
                                throw ProviderReadFailure(frameCode(frame))
                            }
                            checkpoint(AttachmentUpload(fileId, libraryId))
                        }
                        decode(wire, address.scope).libraryUpload().also { (resolvedFile, resolvedNode) ->
                            check(resolvedFile == fileId && (resolvedNode == null || LIBRARY_UPLOAD_ID.matches(resolvedNode)))
                        }
                    }
                }
            }
        }
    }

    private suspend fun sendFileParts(
        native: WebMessagePortCompat, incoming: ReceiveChannel<WebMessageCompat>, scope: String, body: ByteArray,
        failure: (String) -> RuntimeException = { ProviderReadFailure(frameCode(it)) },
    ) {
        val ready = incoming.receive().data.orEmpty()
        if (ready != "B" + scope) throw failure(ready)
        for (offset in body.indices step 65536) {
            native.postMessage(WebMessageCompat(body.copyOfRange(offset, minOf(offset + 65536, body.size))))
            val acknowledgment = incoming.receive().data.orEmpty()
            if (acknowledgment != "A") throw failure(acknowledgment)
        }
        native.postMessage(WebMessageCompat("D"))
    }

    private suspend fun readMediaResult(
        incoming: ReceiveChannel<WebMessageCompat>,
        intermediate: suspend (String) -> Unit = { throw ProviderReadFailure(frameCode(it)) },
    ): String {
        val response = StringBuilder()
        while (true) {
            val frame = incoming.receive().data.orEmpty()
            when {
                frame == "D" -> return response.toString()
                frame.startsWith("C") && response.length + frame.length <= MAX_MEDIA_RESULT_CHARS ->
                    response.append(frame, 1, frame.length)
                else -> intermediate(frame)
            }
        }
    }

    suspend fun verifyReadAloudReply(item: ReadAloudItem): app.chud.core.ConversationPrivacy? {
        val target = item.target
        val current = thread(target.conversation, target.scope)
        return withContext(Dispatchers.Default) {
            current.privacy.takeIf { current.visibleAssistantReply(item.node, target.message)?.let { it.speechEligible && it.readAloudRevision() == item.revision } == true }
        }
    }

    private suspend fun start(request: JSONObject, scope: String?, nonce: String): WebView {
        request.put("nonce", nonce)
        scope?.let { request.put("scope", it) }
        if (closed) throw ProviderReadFailure(0)
        val browser = view ?: createView()
        if (readiness == null || readiness?.isCancelled == true) {
            readiness = CompletableDeferred()
            browser.loadUrl(document)
        }
        requireNotNull(readiness).await()
        if (browser !== view || browser.url != document) throw ProviderReadFailure(0)
        if (evaluate(browser, "($script)($request)") != "true") throw ProviderReadFailure(0)
        return browser
    }

    private fun requireMediaPort() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)) throw ProviderReadFailure(-3)
    }

    private fun frameCode(frame: String) =
        frame.takeIf { it.startsWith("E") }?.drop(1)?.toIntOrNull() ?: -2

    private suspend fun receiveBinary(
        browser: WebView,
        nonce: String,
        scope: String,
        maximum: Long,
        allowEmpty: Boolean = false,
        metadata: (ReplyFileMetadata) -> Unit = {},
        write: suspend (ByteArray) -> Unit,
    ): Long = mediaPort(browser, nonce) { native, incoming ->
        val first = withTimeout(35_000) { incoming.receive() }
        val header = if (first.type == WebMessageCompat.TYPE_STRING) first.data.orEmpty() else ""
        if (!header.startsWith("M")) throw ProviderReadFailure(frameCode(header))
        val details = JSONObject(header.drop(1))
        if (details.optString("scope") != scope) throw ProviderReadFailure(409)
        val length = details.optString("length").toLongOrNull()
        val minimum = if (allowEmpty) 0L else 1L
        if (length != null && length !in minimum..maximum) throw ProviderReadFailure(-2)
        val mime = details.optString("mime").takeIf { it.matches(Regex("[a-zA-Z0-9!#$&^_.+-]+/[a-zA-Z0-9!#$&^_.+-]+")) }
            ?: "application/octet-stream"
        metadata(ReplyFileMetadata(mime, length))
        var total = 0L
        while (true) {
            val frame = withTimeout(30_000) { incoming.receive() }
            if (frame.type == WebMessageCompat.TYPE_ARRAY_BUFFER) {
                val bytes = frame.arrayBuffer
                total += bytes.size
                if (bytes.size !in 1..65536 || total > (length ?: maximum)) throw ProviderReadFailure(-2)
                write(bytes)
                native.postMessage(WebMessageCompat("A"))
            } else {
                val end = frame.data.orEmpty()
                if (end != "D" || total < minimum || (length != null && total != length)) throw ProviderReadFailure(frameCode(end))
                break
            }
        }
        total
    }

    // The media operations check WebView ArrayBuffer support before opening this port.
    @SuppressLint("RequiresFeature")
    private suspend fun <T> mediaPort(
        browser: WebView,
        nonce: String,
        capacity: Int = 2,
        exchange: suspend (WebMessagePortCompat, ReceiveChannel<WebMessageCompat>) -> T,
    ): T {
        val ports = WebViewCompat.createWebMessageChannel(browser)
        val native = ports[0]
        val incoming = Channel<WebMessageCompat>(capacity = capacity)
        closeRequest = { incoming.close(ProviderReadFailure(0)) }
        var handedOff = false
        try {
            native.setWebMessageCallback(object : WebMessagePortCompat.WebMessageCallbackCompat() {
                override fun onMessage(port: WebMessagePortCompat, message: WebMessageCompat?) {
                    if (message == null || incoming.trySend(message).isFailure) incoming.close(ProviderReadFailure(-2))
                }
            })
            WebViewCompat.postWebMessage(browser, WebMessageCompat(nonce, arrayOf(ports[1])), origin)
            handedOff = true
            return exchange(native, incoming)
        } finally {
            closeRequest = null
            incoming.cancel()
            if (handedOff) runCatching { native.postMessage(WebMessageCompat("X")) }
            else ports[1].close()
            native.close()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createView(): WebView = createProviderWebView(context).also { browser ->
        browser.visibility = View.INVISIBLE
        browser.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && request.url.toString() != document

            override fun onPageFinished(view: WebView, url: String) {
                if (view === this@LiveConversationSource.view && url == document && view.url == document) {
                    readiness?.complete(Unit)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) readiness?.completeExceptionally(ProviderReadFailure(0))
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === this@LiveConversationSource.view) releaseView()
                return true
            }
        }
        view = browser
    }

    private suspend fun evaluate(browser: WebView, expression: String): String? = suspendCancellableCoroutine { continuation ->
        browser.evaluateJavascript(expression) { if (continuation.isActive) continuation.resume(it) }
    }

    private suspend fun receive(browser: WebView, nonce: String, cancelRemote: Boolean): String = suspendCancellableCoroutine { continuation ->
        val ports = browser.createWebMessageChannel()
        val native = ports[0]
        val text = StringBuilder()
        val stop = {
            native.close()
            if (continuation.isActive) continuation.resumeWithException(ProviderReadFailure(0))
        }
        closeRequest = stop
        continuation.invokeOnCancellation {
            ui.post {
                if (closeRequest === stop) closeRequest = null
                if (cancelRemote) runCatching { native.postMessage(WebMessage("X")) }
                native.close()
            }
        }
        native.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                if (!continuation.isActive) return
                val frame = message.data.orEmpty()
                when {
                    frame.startsWith("C") && text.length + frame.length <= MAX_RESPONSE_CHARS -> text.append(frame, 1, frame.length)
                    frame == "D" -> {
                        closeRequest = null
                        native.close()
                        continuation.resume(text.toString())
                    }
                    else -> {
                        closeRequest = null
                        native.close()
                        val code = if (frame.startsWith("E")) frame.drop(1).toIntOrNull() ?: -1 else -1
                        continuation.resumeWithException(ProviderReadFailure(code))
                    }
                }
            }
        })
        try {
            browser.postWebMessage(WebMessage(nonce, arrayOf(ports[1])), origin)
        } catch (error: RuntimeException) {
            closeRequest = null
            ports[1].close()
            stop()
        }
    }

    fun close() {
        closed = true
        documentReadTransport?.close()
        documentReadTransport = null
        writingSaveTransport?.close()
        writingSaveTransport = null
        composerToolsTransport?.close()
        composerToolsTransport = null
        dotMessageTransport?.close()
        dotMessageTransport = null
        replyShareTransport?.close()
        replyShareTransport = null
        conversationActionTransport?.close()
        conversationActionTransport = null
        regenerationTransport?.close()
        regenerationTransport = null
        turnTransport?.close()
        steeringTransport?.close()
        steeringTransport = null
        followTransport?.close()
        followTransport = null
        changeTransport?.close()
        changeTransport = null
        turnTransport = null
        imageTransport?.close()
        imageTransport = null
        releaseView()
    }

    private fun releaseView() {
        closeRequest?.invoke()
        closeRequest = null
        readiness?.completeExceptionally(ProviderReadFailure(0))
        readiness = null
        view?.let { browser ->
            (browser.parent as? ViewGroup)?.removeView(browser)
            browser.destroy()
        }
        view = null
    }

    private companion object {
        const val DOCUMENT = "https://chatgpt.com/robots.txt"
        const val PAGE_SIZE = 25
        const val MAX_MODEL_CACHE_BYTES = 512 * 1024
        const val MAX_RESPONSE_CHARS = 32 * 1024 * 1024
        const val MAX_MEDIA_RESULT_CHARS = 128_000
        val LIBRARY_UPLOAD_ID = Regex("[a-zA-Z0-9_-]{1,192}")
        const val MAX_AUDIO_BYTES = 128L * 1024 * 1024
        const val MAX_EMBEDDED_IMAGE_BYTES = 20L * 1024 * 1024
    }
}
