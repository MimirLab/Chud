package app.chud.core.provider

import app.chud.core.ConversationBlock
import app.chud.core.ConversationImage
import app.chud.core.ConversationMessage
import app.chud.core.ReplyGeneration
import app.chud.core.PendingQuestions
import app.chud.core.questionAnswers
import app.chud.core.traceAncestry
import app.chud.core.ReplyContinuation
import app.chud.core.QueuedReplyAnchor
import app.chud.core.QueuedReplyResolution
import app.chud.core.QueuedReplyChange
import app.chud.core.QueuedReplyWait
import app.chud.core.sameTask
import app.chud.core.confirmsQueuedResult
import app.chud.core.CompletionDisposition
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken

fun ProviderResponse.transcription(): String = requireNotNull(payload.string("text")).trim()

private val threadId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)
private val projectId = Regex("g-p-[0-9a-f]{32}", RegexOption.IGNORE_CASE)
private val imagePointer = Regex("(?:sediment://file_|file-service://file-)[A-Za-z0-9_-]{1,180}")

class ProviderResponse private constructor(val scope: String, internal val payload: JsonObject) {
    companion object {
        fun parse(wire: String): ProviderResponse {
            val root = JsonReader(wire.reader()).use { reader ->
                reader.strictness = Strictness.STRICT
                val value = JsonParser.parseReader(reader).asJsonObject
                require(reader.peek() == JsonToken.END_DOCUMENT)
                value
            }
            val scope = requireNotNull(root.string("scope"))
            require(scope.length == 64 && scope.all { it in '0'..'9' || it in 'a'..'f' })
            return ProviderResponse(scope, requireNotNull(root.objectAt("payload")))
        }
    }
}

data class ProviderConversation(val id: String, val title: String?)
data class ProviderHistoryMatch(
    val conversation: ProviderConversation,
    val message: String?,
    val snippet: String?,
    val archived: Boolean,
)
data class ProviderConversationPage(val scope: String, val items: List<ProviderConversation>, val nextOffset: Int?)
enum class ConversationTitleOutcome { CONFIRMED, CHANGED, DECLINED, UNCONFIRMED }
data class ProviderTitleUpdate(val outcome: ConversationTitleOutcome, val observation: ProviderConversation?)
enum class ConversationArchiveOutcome { CONFIRMED, DECLINED, UNCONFIRMED }
data class ProviderArchiveUpdate(val outcome: ConversationArchiveOutcome, val archived: Boolean?)

data class ProviderThinkingEffort(
    val id: String, val label: String, val description: String?, val available: Boolean = true,
)
data class ProviderModel(
    val id: String,
    val title: String,
    val description: String?,
    val efforts: List<ProviderThinkingEffort> = emptyList(),
    val defaultEffort: String? = null,
    val workMode: Boolean = false,
) {
    fun effort(id: String?): ProviderThinkingEffort? {
        if (id == null) return null
        efforts.firstOrNull { it.id == id }?.let { return it }
        val level = ThinkingLevel.fromId(id) ?: return null
        return efforts.firstOrNull { ThinkingLevel.fromId(it.id) == level }
    }
}
data class ProviderMessageLocation(val head: String, val index: Int)
data class ProviderProject(val id: String, val title: String?)
data class ProviderLibraryFile(val id: String, val fileId: String, val name: String, val mime: String)
data class ProviderLibraryUpload(val fileId: String, val libraryId: String?)
data class ProviderCursorPage<T>(val items: List<T>, val nextCursor: String?)

fun ProviderResponse.historyMatches(): ProviderCursorPage<ProviderHistoryMatch> {
    val items = requireNotNull(payload.array("items")).map { entry ->
        val row = entry.asJsonObject
        val id = requireNotNull(row.string("id")).also { require(threadId.matches(it)) }
        ProviderHistoryMatch(
            conversation = ProviderConversation(id, row.string("title")?.takeIf(String::isNotBlank)),
            message = row.string("message")?.takeIf(threadId::matches),
            snippet = row.string("snippet")?.trim()?.takeIf(String::isNotBlank),
            archived = row.flag("archived"),
        )
    }.distinctBy { it.conversation.id }
    return ProviderCursorPage(items, payload.cursor())
}

fun ProviderResponse.titleUpdate(requested: String, title: String): ProviderTitleUpdate {
    require(threadId.matches(requested) && payload.string("id") == requested)
    val outcome = when (payload.string("outcome")) {
        "confirmed" -> ConversationTitleOutcome.CONFIRMED
        "changed" -> ConversationTitleOutcome.CHANGED
        "declined" -> ConversationTitleOutcome.DECLINED
        "unconfirmed" -> ConversationTitleOutcome.UNCONFIRMED
        else -> error("Unknown title update result")
    }
    val observation = if (payload.flag("observed")) ProviderConversation(requested, payload.string("title")) else null
    if (outcome == ConversationTitleOutcome.CONFIRMED) require(observation?.title == title)
    if (outcome == ConversationTitleOutcome.CHANGED) require(observation != null && observation.title != title)
    return ProviderTitleUpdate(outcome, observation)
}

fun ProviderResponse.archiveUpdate(requested: String, desired: Boolean): ProviderArchiveUpdate {
    require(threadId.matches(requested) && payload.string("id") == requested)
    val outcome = when (payload.string("outcome")) {
        "confirmed" -> ConversationArchiveOutcome.CONFIRMED
        "declined" -> ConversationArchiveOutcome.DECLINED
        "unconfirmed" -> ConversationArchiveOutcome.UNCONFIRMED
        else -> error("Unknown archive update result")
    }
    val archived = payload.boolean("archived")
    require((archived == desired) == (outcome == ConversationArchiveOutcome.CONFIRMED))
    return ProviderArchiveUpdate(outcome, archived)
}

fun ProviderResponse.libraryFiles(): ProviderCursorPage<ProviderLibraryFile> {
    val files = requireNotNull(payload.array("items")).mapNotNull { item ->
        val file = item.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return@mapNotNull null
        val id = file.string("id")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return@mapNotNull null
        val fileId = file.string("file_id")?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return@mapNotNull null
        val name = file.string("name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        ProviderLibraryFile(id, fileId, name, file.string("mime_type")?.takeIf(String::isNotBlank) ?: "application/octet-stream")
    }.distinctBy { it.id to it.fileId }
    return ProviderCursorPage(files, payload.cursor())
}

fun ProviderResponse.libraryUpload(): ProviderLibraryUpload =
    ProviderLibraryUpload(requireNotNull(payload.string("file_id")), payload.string("library_id"))

fun ProviderResponse.projects(): ProviderCursorPage<ProviderProject> {
    val items = requireNotNull(payload.array("items")).mapNotNull { row ->
        val project = row.asJsonObject
        val id = project.string("id")?.takeIf(projectId::matches) ?: return@mapNotNull null
        ProviderProject(id, project.string("title")?.takeIf(String::isNotBlank))
    }.distinctBy(ProviderProject::id)
    return ProviderCursorPage(items, payload.cursor())
}

fun ProviderResponse.projectThreads(project: String): ProviderCursorPage<ProviderConversation> {
    require(projectId.matches(project))
    val items = requireNotNull(payload.array("items")).mapNotNull { row ->
        val conversation = row.asJsonObject
        require(conversation.string("project") == project)
        val id = requireNotNull(conversation.string("id"))
        require(threadId.matches(id))
        if (conversation.flag("archived")) null else ProviderConversation(id, conversation.string("title")?.takeIf(String::isNotBlank))
    }.distinctBy(ProviderConversation::id)
    return ProviderCursorPage(items, payload.cursor())
}

fun ProviderResponse.models(): List<ProviderModel> {
    val records = requireNotNull(payload.array("models"))
    val enabledInWork = payload.array("work_efforts")?.mapNotNull { option ->
        option.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.let(ThinkingLevel::fromId)
    }?.toSet()
    return records.map { item ->
        val model = item.asJsonObject
        val id = requireNotNull(model.string("slug")?.takeIf(String::isNotBlank))
        val title = model.string("title")?.takeIf(String::isNotBlank) ?: id
        val work = model.boolean("work_mode") == true
        val efforts = model.array("efforts")?.mapNotNull { option ->
            val effort = option.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return@mapNotNull null
            val effortId = effort.string("id")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val label = effort.string("label")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val level = ThinkingLevel.fromId(effortId)
            val enabled = effort.boolean("available") != false &&
                (!work || enabledInWork == null || level == null || level in enabledInWork)
            ProviderThinkingEffort(
                effortId, if (work && level != null) level.label else label,
                effort.string("description")?.takeIf(String::isNotBlank), enabled,
            )
        }.orEmpty().distinctBy(ProviderThinkingEffort::id)
        ProviderModel(
            id, title, model.string("description")?.takeIf(String::isNotBlank), efforts,
            model.string("default_effort")?.takeIf(String::isNotBlank), work,
        )
    }.distinctBy(ProviderModel::id)
}

fun ProviderResponse.conversations(offset: Int, pageSize: Int, archived: Boolean = false): ProviderConversationPage {
    val records = requireNotNull(payload.array("items"))
    val items = records.map { entry ->
        val row = entry.asJsonObject
        val id = requireNotNull(row.string("id"))
        require(threadId.matches(id))
        if (row.flag("archived") != archived) null else ProviderConversation(id, row.string("title")?.takeIf(String::isNotBlank))
    }.filterNotNull().distinctBy(ProviderConversation::id)
    val count = records.size()
    val next = Math.addExact(offset, count)
    val total = payload.int("total")
    val hasMore = count > 0 && if (total != null) next < total else count >= pageSize
    return ProviderConversationPage(scope, items, next.takeIf { hasMore })
}

data class ProviderThread(
    val id: String,
    val title: String?,
    val heads: List<String>,
    val selectedHead: String?,
    private val graph: Map<String, ConversationMessage>,
    val archived: Boolean? = null,
    val origin: String? = null,
    private val activities: Map<String, List<ProviderActivity>> = emptyMap(),
    val asyncStatus: String? = null,
    private val activityTiming: Map<String, ActivityTiming> = emptyMap(),
    private val hiddenActivity: Set<String> = emptySet(),
    val projectId: String? = null,
    val sharedPost: String? = null,
    val shareAudience: app.chud.core.ShareAudience? = null,
    val sharePublic: Boolean? = null,
    val shareVisible: Boolean? = null,
    val privacy: app.chud.core.ConversationPrivacy = app.chud.core.ConversationPrivacy.Unknown,
    val sharedSnapshot: Boolean = false,
) {
    fun hasNode(id: String): Boolean = id in graph
    fun subagentSource(activity: ProviderActivity, head: String? = selectedHead): ProviderSubagentSource? {
        val selected = head ?: return null
        if (sharedSnapshot || sharedPost != null || sharePublic != null || shareVisible != null || shareAudience != null || activity.kind != ActivityKind.AGENT) return null
        val identifier = Regex("[A-Za-z0-9_-]{1,192}")
        val thread = activity.threadId?.takeIf(identifier::matches) ?: return null
        val event = activity.callId?.takeIf(identifier::matches) ?: return null
        val segments = activitySegments(selected)
        val hiddenPrompts = segments.filter { it.second.id in hiddenActivity }.map { it.first }.toSet()
        val source = segments.singleOrNull { (prompt, message) ->
            prompt !in hiddenPrompts && message.sourceMessageId == activity.sourceMessageId && activities[message.id].orEmpty().any { known ->
                known.kind == ActivityKind.AGENT && known.key == activity.key && known.sourceMessageId == activity.sourceMessageId &&
                    known.threadId == thread && known.callId == event
            }
        }?.second ?: return null
        if (!identifier.matches(selected) || !identifier.matches(source.id) || !identifier.matches(source.sourceMessageId)) return null
        return ProviderSubagentSource(id, selected, source.id, source.sourceMessageId, thread, event)
    }
    fun hasSubagentSource(source: ProviderSubagentSource): Boolean {
        if (source.conversation != id || source.head !in graph) return false
        return activities[source.node].orEmpty().any { subagentSource(it, source.head) == source }
    }
    fun includesSelectedSubagentSource(source: ProviderSubagentSource, head: String? = selectedHead): Boolean =
        ancestry(head).any { it.id == source.head } && hasSubagentSource(source)
    fun subagentTask(source: ProviderSubagentSource): String? {
        if (!hasSubagentSource(source)) return null
        val segments = activitySegments(source.head)
        val index = segments.indexOfFirst { it.second.id == source.node }
        if (index < 0) return null
        val prompt = segments[index].first
        return segments.take(index + 1).filter { it.first == prompt }.flatMap { activities[it.second.id].orEmpty() }
            .lastOrNull { it.kind == ActivityKind.AGENT_ACTION && source.thread in it.receiverThreadIds && !it.requestText.isNullOrBlank() }?.requestText
    }
    fun regenerationTarget(node: String, head: String? = selectedHead): app.chud.core.RegenerationTarget? {
        val source = branchTarget(node, head) ?: return null
        val reply = graph[node]?.takeIf { it.canRegenerate } ?: return null
        if (graph.values.any { it.blocksRegeneration }) return null
        val path = ancestry(reply.id)
        val prompt = path.dropLast(1).lastOrNull { it.regenerationPromptSource != null } ?: return null
        if (prompt.id != prompt.sourceMessageId) return null
        val prefix = branchPrefix(prompt.id) ?: return null
        val existing = graph.values.map { it.sourceMessageId }.distinct().sorted()
        val count = prompt.providerChildCount ?: graph.values.count { it.parent == prompt.id }
        return runCatching { app.chud.core.RegenerationTarget(source, prompt.id, prompt.sourceMessageId,
            requireNotNull(prompt.regenerationPromptSource), prefix, existing, count, reply.generation) }.getOrNull()
    }

    fun canRegenerate(target: app.chud.core.RegenerationTarget): Boolean {
        if (id != target.source.reply.conversation || projectId != target.source.reply.project) return false
        val fresh = regenerationTarget(target.source.reply.node, target.source.reply.head) ?: return false
        return fresh.source.prefix == target.source.prefix && fresh.promptPrefix == target.promptPrefix &&
            fresh.promptMessage == target.promptMessage && com.google.gson.JsonParser.parseString(fresh.promptSource) == com.google.gson.JsonParser.parseString(target.promptSource) &&
            fresh.existingMessages == target.existingMessages && fresh.variantCount == target.variantCount && fresh.generation == target.generation
    }

    /** Only a newly observed stream identity can prove which sibling answer belongs to this retry. */
    fun regeneratedReplyHead(target: app.chud.core.RegenerationTarget, observed: String): String? = regeneratedReplyHead(target, listOf(observed))
    fun regeneratedReplyHead(target: app.chud.core.RegenerationTarget, observed: Collection<String>): String? {
        val candidates = observed.toSet() - target.existingMessages.toSet()
        if (id != target.source.reply.conversation || projectId != target.source.reply.project || candidates.isEmpty() ||
            branchPrefix(target.source.reply.head) != target.source.prefix || branchPrefix(target.promptNode) != target.promptPrefix) return null
        for (head in (listOfNotNull(selectedHead) + heads).distinct()) {
            val (path, complete) = traceAncestry(graph, head)
            if (!complete) continue
            val index = path.indexOfFirst { it.id == target.promptNode && it.sourceMessageId == target.promptMessage }
            if (index < 0) continue
            val tail = path.drop(index + 1)
            if (tail.isEmpty() || tail.first().sourceMessageId in target.existingMessages ||
                tail.any { it.authorRole == "user" || it.isOptimistic || it.sourceMessageId == target.source.reply.message } ||
                tail.none { it.sourceMessageId in candidates }) continue
            val final = tail.lastOrNull { !it.isHidden } ?: continue
            if (final.authorRole == "assistant" && final.terminal && final.status != "in_progress" &&
                final.completion in setOf(app.chud.core.CompletionDisposition.SUCCESS, app.chud.core.CompletionDisposition.INTERRUPTED)) return final.id
        }
        return null
    }
    fun shareTarget(node: String, head: String? = selectedHead): app.chud.core.ReplyShareTarget? {
        if (sharedPost != null || !threadId.matches(id)) return null
        val source = branchTarget(node, head) ?: return null
        val (path, complete) = traceAncestry(graph, node)
        if (!complete) return null
        val start = path.indexOfLast { it.authorRole == "user" && !it.isHidden }
        val reply = path.drop(start + 1).filter { !it.isHidden && it.authorRole == "assistant" }
        if (reply.isEmpty() || reply.any { it.shareSnapshot == null || it.isOptimistic || it.authorRole == "user" || it.status == "in_progress" }) return null
        val messages = reply.map { app.chud.core.SharedReplyMessage(it.id, it.sourceMessageId, requireNotNull(it.shareSnapshot)) }
        return runCatching { app.chud.core.ReplyShareTarget(source, messages, requireNotNull(app.chud.core.sharedBodyPrefix(path)), title) }.getOrNull()
    }
    fun canShare(target: app.chud.core.ReplyShareTarget): Boolean {
        val fresh = shareTarget(target.source.reply.node, target.source.reply.head) ?: return false
        return fresh.title == target.title && fresh.source.prefix == target.source.prefix && fresh.conversationPrefix == target.conversationPrefix && fresh.source.reply.message == target.source.reply.message &&
            fresh.source.reply.project == target.source.reply.project && fresh.messages.size == target.messages.size &&
            fresh.messages.zip(target.messages).all { (a, b) -> a.node == b.node && a.message == b.message && a.sameContent(b.snapshot) }
    }
    fun branchDraft(target: app.chud.core.BranchTarget, draftId: String): ProviderThread? {
        val fresh = branchTarget(target.reply.node, target.reply.head)
        if (id != target.reply.conversation || projectId != target.reply.project || fresh?.prefix != target.prefix || fresh.reply.message != target.reply.message) return null
        val (path, complete) = traceAncestry(graph, target.reply.node)
        if (!complete) return null
        val keys = path.map { it.id }.toSet()
        return copy(id = draftId, title = title?.let { "Branch of $it" } ?: "Branch draft", heads = listOf(target.reply.node),
            selectedHead = target.reply.node, graph = graph.filterKeys { it in keys }, activities = activities.filterKeys { it in keys },
            activityTiming = activityTiming.filterKeys { it in keys }, hiddenActivity = hiddenActivity.intersect(keys))
    }
    fun branchTarget(node: String, head: String? = selectedHead): app.chud.core.BranchTarget? {
        return branchTargets(head)[node]
    }

    /** One ancestry walk for all native reply controls, including long streaming conversations. */
    fun branchTargets(head: String? = selectedHead): Map<String, app.chud.core.BranchTarget> {
        if (head == null) return emptyMap()
        val (path, complete) = traceAncestry(graph, head)
        if (!complete) return emptyMap()
        val result = linkedMapOf<String, app.chud.core.BranchTarget>()
        val prefix = BranchPrefixBuilder()
        for (message in path.filterNot { it.isHidden }) {
            val fingerprint = message.branchFingerprint ?: return emptyMap()
            val proof = prefix.append(fingerprint)
            message.replyActionSource?.let { source ->
                result[message.id] = app.chud.core.BranchTarget(
                    app.chud.core.ReplyActionTarget(id, head, message.id, message.sourceMessageId, projectId, source), proof)
            }
        }
        return result
    }

    fun branchPrefix(head: String?): app.chud.core.BranchPrefix? {
        val (path, complete) = traceAncestry(graph, head)
        if (!complete) return null
        return fingerprintPrefix(path.filterNot { it.isHidden })
    }

    fun temporarySaveTarget(head: String? = selectedHead): app.chud.core.TemporaryChatSaveTarget? {
        if (sharedSnapshot || sharedPost != null || privacy.temporary != true || archived == true || head == null) return null
        return branchPrefix(head)?.let { app.chud.core.TemporaryChatSaveTarget(id, head, it) }
    }

    /** Only a returned save identity can select this destination; equal content cannot discover a chat. */
    fun confirmsTemporarySave(target: app.chud.core.TemporaryChatSaveTarget): String? {
        if (sharedSnapshot || sharedPost != null || privacy.temporary != false || archived == true) return null
        if (branchPrefix(target.head) == target.prefix) return target.head
        val (path, complete) = traceAncestry(graph, selectedHead)
        if (!complete) return null
        val copied = path.filterNot { it.isHidden }.take(target.prefix.visibleCount)
        return copied.lastOrNull()?.id?.takeIf { fingerprintPrefix(copied) == target.prefix }
    }

    fun confirmsBranch(target: app.chud.core.BranchTarget, receipt: app.chud.core.BranchReceipt): String? {
        if (id != receipt.conversation || id == target.reply.conversation || projectId != target.reply.project) return null
        receipt.head?.let { return it.takeIf { branchPrefix(it) == target.prefix } }
        // A known conversation can grow before readback. Select its copied prefix, never a guessed chat.
        val (path, complete) = traceAncestry(graph, selectedHead)
        if (!complete) return null
        val visible = path.filterNot { it.isHidden }.take(target.prefix.visibleCount)
        return visible.lastOrNull()?.id?.takeIf { fingerprintPrefix(visible) == target.prefix }
    }
    fun replyActionTarget(node: String, head: String? = selectedHead): app.chud.core.ReplyActionTarget? {
        if (head == null) return null
        val (path, complete) = traceAncestry(graph, head)
        if (!complete) return null
        val message = path.firstOrNull { it.id == node && !it.isHidden } ?: return null
        val source = message.replyActionSource ?: return null
        return app.chud.core.ReplyActionTarget(id, head, node, message.sourceMessageId, projectId, source)
    }
    /** Includes hidden progress nodes, but only on a complete saved ancestry. */
    fun hasAncestor(ancestor: String, head: String?): Boolean {
        val (path, complete) = traceAncestry(graph, head)
        return complete && path.any { it.id == ancestor }
    }

    fun queuedReplyAnchor(inputId: String? = null): QueuedReplyAnchor? {
        val head = selectedHead ?: return null
        val (branch, complete) = traceAncestry(graph, head)
        if (!complete || archived == true) return null
        val index = if (inputId == null) branch.indexOfLast { it.authorRole == "user" }
            else branch.indexOfFirst { it.authorRole == "user" && it.sourceMessageId == inputId }
        if (index < 0) return null
        val prompt = branch[index]
        if (prompt.isHidden || prompt.isOptimistic) return null
        val task = branch.drop(index).firstNotNullOfOrNull { message ->
            message.remoteTurn?.takeIf { !message.isOptimistic && it.sameTask(it) }
        }
        return QueuedReplyAnchor(id, prompt.id, prompt.sourceMessageId, if (inputId == null) head else prompt.id, origin, task)
    }

    /** Queue binding uses the selected saved path and status, never a sibling's first terminal. */
    fun resolveQueuedReply(anchor: QueuedReplyAnchor, status: ProviderStreamStatus,
                           verifiedInstructions: Set<String> = emptySet()): QueuedReplyResolution {
        if (id != anchor.conversation || origin != anchor.origin || archived == true)
            return QueuedReplyResolution.Changed(QueuedReplyChange.CONVERSATION)
        val head = selectedHead ?: return QueuedReplyResolution.Waiting(QueuedReplyWait.SAVING)
        val (branch, complete) = traceAncestry(graph, head)
        if (!complete || branch.none { it.id == anchor.head }) return QueuedReplyResolution.Changed(QueuedReplyChange.BRANCH)
        val index = branch.indexOfFirst { it.id == anchor.promptNode && it.sourceMessageId == anchor.promptMessage && it.authorRole == "user" }
        if (index < 0 || branch[index].isHidden || branch[index].isOptimistic)
            return QueuedReplyResolution.Changed(QueuedReplyChange.PROMPT)
        if (branch.indexOfFirst { it.id == anchor.head } < index) return QueuedReplyResolution.Changed(QueuedReplyChange.BRANCH)
        val run = ReplyContinuation(origin in setOf("tpp", "flora"), branch[index], verifiedInstructions)
        var task = anchor.task
        val rootTask = branch[index].remoteTurn?.takeIf { it.sameTask(it) }
        if (task != null && rootTask != null && !task.sameTask(rootTask)) return QueuedReplyResolution.Changed(QueuedReplyChange.TASK)
        task = task ?: rootTask
        var terminal = false
        var terminalFailed = false
        for (message in branch.drop(index + 1)) {
            if (!run.receive(message)) return QueuedReplyResolution.Changed(QueuedReplyChange.TASK)
            val identity = message.remoteTurn?.takeIf { !message.isOptimistic && it.sameTask(it) }
            if (identity != null) {
                if (task != null && !task.sameTask(identity)) return QueuedReplyResolution.Changed(QueuedReplyChange.TASK)
                task = task ?: identity
            }
            if (run.canComplete(message)) {
                terminal = task == null || task.confirmsQueuedResult(message.remoteTurn)
                terminalFailed = message.completion in setOf(CompletionDisposition.INTERRUPTED, CompletionDisposition.FAILED)
            }
        }
        return when (status) {
            ProviderStreamStatus.STREAMING -> QueuedReplyResolution.Waiting(QueuedReplyWait.RUNNING)
            ProviderStreamStatus.FAILED -> QueuedReplyResolution.Waiting(QueuedReplyWait.FAILED)
            ProviderStreamStatus.UNKNOWN, ProviderStreamStatus.UNAVAILABLE -> QueuedReplyResolution.Waiting(QueuedReplyWait.STATUS_UNAVAILABLE)
            ProviderStreamStatus.COMPLETE -> if (terminal && terminalFailed) QueuedReplyResolution.Waiting(QueuedReplyWait.FAILED)
                else if (terminal) QueuedReplyResolution.Ready(id, head)
                else QueuedReplyResolution.Waiting(QueuedReplyWait.SAVING)
        }
    }
    fun steeringTarget(): app.chud.core.TurnSteering? {
        if (origin !in setOf("tpp", "flora") || archived == true) return null
        val head = selectedHead ?: return null
        val branch = ancestry(head)
        val index = branch.indexOfLast { it.authorRole == "user" }
        if (index < 0) return null
        val user = branch[index]
        if (user.isHidden || user.isOptimistic || branch.drop(index + 1).any { !it.isHidden && it.authorRole == "assistant" && it.terminal }) return null
        // The provider walks the entire segment since this user, not a list filtered to users.
        // A hidden progress message can carry the task identity; its body remains unavailable.
        val source = branch.drop(index).lastOrNull { it.remoteTurn?.chime in 1..3 } ?: return null
        if (source.isOptimistic) return null
        val identity = requireNotNull(source.remoteTurn)
        return runCatching { app.chud.core.TurnSteering(id, head, source.id, source.sourceMessageId, identity, user.id, user.sourceMessageId) }.getOrNull()
    }

    fun canSteer(target: app.chud.core.TurnSteering): Boolean {
        val current = steeringTarget() ?: return false
        val branch = ancestry(selectedHead)
        return id == target.conversation && current.promptNode == target.promptNode && current.promptMessage == target.promptMessage &&
            current.identity.chime == target.identity.chime && (target.identity.chime != 3 || current.identity.turn == target.identity.turn) && current.identity.exchange == target.identity.exchange &&
            branch.any { it.id == target.anchor } && branch.any { it.id == target.sourceNode && it.sourceMessageId == target.sourceMessage &&
                it.remoteTurn == target.sourceIdentity && !it.isOptimistic }
    }

    fun steeringTargetFromStream(promptMessage: String, sourceMessage: String, identity: app.chud.core.RemoteTurnIdentity): app.chud.core.TurnSteering? {
        if (origin !in setOf("tpp", "flora") || archived == true) return null
        val head = selectedHead ?: return null
        val branch = ancestry(head)
        val index = branch.indexOfLast { it.authorRole == "user" }
        if (index < 0) return null
        val prompt = branch[index]
        if (prompt.sourceMessageId != promptMessage || prompt.isHidden || prompt.isOptimistic ||
            branch.drop(index + 1).any { !it.isHidden && it.authorRole == "assistant" && it.terminal }) return null
        val rootIdentity = prompt.remoteTurn ?: return null
        return runCatching { app.chud.core.TurnSteering(id, head, prompt.id, prompt.sourceMessageId, identity, prompt.id, prompt.sourceMessageId,
            app.chud.core.SteeringStreamProof(sourceMessage, identity, rootIdentity)) }.getOrNull()
    }

    /** Independent saved-input proof; an RPC acknowledgement never calls this authority into existence. */
    fun confirmedInstruction(request: app.chud.core.TurnRequest): ConversationMessage? {
        val target = request.configuration?.steering ?: return null
        val input = graph.values.singleOrNull { it.sourceMessageId == request.operationId && it.authorRole == "user" } ?: return null
        if (input.isHidden || input.isOptimistic ||
            input.blocks.mapNotNull(ConversationBlock::displayText).joinToString("\n") != request.text || !target.acceptsIdentity(input.remoteTurn)) return null
        val files = request.configuration.files
        val expectedFiles = files.map { listOf(it.fileId, it.libraryId, it.name, it.mime) }.groupingBy { it }.eachCount()
        val savedFiles = input.attachments.map { listOf(it.reference?.fileId, it.reference?.libraryId, it.name, it.mime) }.groupingBy { it }.eachCount()
        if (expectedFiles != savedFiles) return null
        return confirmedInstructionStructure(input, request.parentMessageId, target)
    }

    fun savedInstructionProof(request: app.chud.core.TurnRequest): app.chud.core.SavedInstructionProof? {
        val input = confirmedInstruction(request) ?: return null
        return app.chud.core.SavedInstructionProof(request.operationId, request.parentMessageId, input.id,
            input.parent ?: return null, input.branchFingerprint ?: return null, requireNotNull(request.configuration?.steering))
    }

    /** Requalify an earlier verified input against the fresh graph; the receipt alone is not authority. */
    fun confirmedInstruction(proof: app.chud.core.SavedInstructionProof): ConversationMessage? {
        val input = graph.values.singleOrNull { it.sourceMessageId == proof.operationId && it.authorRole == "user" } ?: return null
        if (input.id != proof.node || input.parent != proof.observedParent || input.branchFingerprint != proof.fingerprint) return null
        return confirmedInstructionStructure(input, proof.requestedParent, proof.target)
    }

    private fun confirmedInstructionStructure(input: ConversationMessage, parent: String, target: app.chud.core.TurnSteering): ConversationMessage? {
        if (id != target.conversation || input.isHidden || input.isOptimistic || !target.acceptsIdentity(input.remoteTurn)) return null
        val branch = ancestry(input.id)
        // The server inserts the instruction after current progress, which can advance past
        // the requested anchor while the RPC is in flight. Never cross another input/final.
        val anchor = branch.indexOfFirst { it.id == parent }
        if (anchor < 0 || anchor >= branch.lastIndex) return null
        val source = branch.singleOrNull { it.id == target.sourceNode && it.sourceMessageId == target.sourceMessage } ?: return null
        if (source.isOptimistic || source.remoteTurn != target.sourceIdentity) return null
        val prompt = branch.singleOrNull { it.id == target.promptNode && it.sourceMessageId == target.promptMessage && it.authorRole == "user" } ?: return null
        if (prompt.isHidden || prompt.isOptimistic || branch.indexOf(source) < branch.indexOf(prompt)) return null
        if (anchor < branch.indexOf(prompt)) return null
        if (branch.drop(branch.indexOf(prompt) + 1).dropLast(1).any { it.authorRole == "user" || !it.isHidden && it.authorRole == "assistant" && it.terminal }) return null
        return input
    }

    fun inputBelongsToTurn(inputId: String, node: String, verifiedInstructions: Set<String> = emptySet()): Boolean {
        val branch = ancestry(node)
        val start = branch.indexOfFirst { it.sourceMessageId == inputId && it.authorRole == "user" && !it.isHidden && !it.isOptimistic }
        if (start < 0) return false
        val run = ReplyContinuation(origin in setOf("tpp", "flora"), branch[start], verifiedInstructions)
        return branch.drop(start + 1).all { run.receive(it) && !run.canComplete(it) }
    }
    fun promptEdit(node: String, head: String? = selectedHead): app.chud.core.PromptEdit? = editSource(node, head, true)

    private fun editSource(node: String, head: String?, requireCurrent: Boolean): app.chud.core.PromptEdit? {
        if (head == null || archived == true) return null
        val work = origin == "tpp"
        if (work && requireCurrent && head != selectedHead) return null
        val message = ancestry(head).firstOrNull { it.id == node } ?: return null
        val source = message.editablePrompt ?: return null
        val parent = message.parent?.takeIf(graph::containsKey) ?: return null
        if (graph.values.count { it.sourceMessageId == message.sourceMessageId } != 1) return null
        if (work && message.sourceMessageId != node) return null
        return app.chud.core.PromptEdit(id, head, node, message.sourceMessageId, parent, source.source,
            if (work) app.chud.core.PromptEditMode.WORK_FOLLOWUP else app.chud.core.PromptEditMode.CHAT_BRANCH)
    }

    fun canSubmitEdit(edit: app.chud.core.PromptEdit): Boolean = retainsEditSource(edit) &&
        (edit.mode != app.chud.core.PromptEditMode.WORK_FOLLOWUP || edit.head == selectedHead)

    fun retainsEditSource(edit: app.chud.core.PromptEdit): Boolean {
        if (id != edit.conversation) return false
        val current = editSource(edit.node, edit.head, false) ?: return false
        return current.copy(source = edit.source) == edit &&
            JsonParser.parseString(current.source) == JsonParser.parseString(edit.source)
    }

    fun retainsEditedAttachments(edit: app.chud.core.PromptEdit, input: String): Boolean {
        val original = graph[edit.node] ?: return false
        val submitted = graph.values.singleOrNull { it.sourceMessageId == input && it.authorRole == "user" } ?: return false
        fun ConversationMessage.files() = attachments.map { listOf(it.reference, it.name, it.mime, it.byteCount) }
        fun ConversationMessage.images() = blocks.mapNotNull { it.image?.let { image -> listOf(image.assetPointer, image.width, image.height) } }
        return original.files() == submitted.files() && original.images() == submitted.images()
    }
    fun latestPrompt(head: String? = selectedHead): ConversationMessage? = ancestry(head).lastOrNull { it.authorRole == "user" && !it.isHidden }
    fun currentTurnExchange(): String? {
        val branch = ancestry(selectedHead)
        return branch.drop(branch.indexOfLast { it.authorRole == "user" }.coerceAtLeast(0)).asReversed().firstNotNullOfOrNull { it.remoteTurn?.exchange }
    }
    fun acceptsFollowPreview(prompt: String, anchor: String): Boolean {
        val branch = ancestry(selectedHead)
        return branch.any { it.id == anchor } && branch.lastOrNull { it.authorRole == "user" && !it.isHidden }?.sourceMessageId == prompt
    }

    /** Display projections remain separate from ordinary assistant replies, on their exact ancestry. */
    fun activityGroups(head: String? = selectedHead): Map<String?, List<ActivityRow>> {
        val groups = linkedMapOf<String?, List<ActivityEntry>>()
        val hidden = mutableSetOf<String?>()
        for ((prompt, message) in activitySegments(head)) {
            if (message.id in hiddenActivity) { hidden += prompt; groups[prompt] = emptyList() }
            if (prompt in hidden) continue
            val rows = activities[message.id].orEmpty()
            if (rows.isNotEmpty()) groups[prompt] = groups[prompt].orEmpty().receiveActivities(rows, null, message.sourceMessageId)
        }
        return groups.mapValues { it.value.activityRows() }
    }

    fun activityClocks(head: String? = selectedHead): Map<String?, ActivityClock> {
        val groups = linkedMapOf<String?, Map<String, ActivityTiming>>()
        val states = mutableMapOf<String?, ActivityState>()
        for ((prompt, message) in activitySegments(head)) {
            activityTiming[message.id]?.let { timing ->
                groups[prompt] = groups[prompt].orEmpty().receiveActivityTiming(message.sourceMessageId, timing)
            }
            if (message.authorRole == "assistant" && !message.isHidden && message.terminal) states[prompt] = when (message.completion) {
                CompletionDisposition.INTERRUPTED -> ActivityState.INTERRUPTED
                CompletionDisposition.FAILED -> ActivityState.FAILED
                else -> ActivityState.COMPLETE
            }
        }
        return (groups.keys + states.keys).associateWith { groups[it].orEmpty().activityClock().copy(state = states[it]) }
    }

    fun activityTimingSources(prompt: String?, head: String? = selectedHead): Map<String, ActivityTiming> =
        activitySegments(head).filter { it.first == prompt }.mapNotNull { (_, message) ->
            activityTiming[message.id]?.let { message.sourceMessageId to it }
        }.toMap()

    fun activityPromptId(sourceMessageId: String, head: String? = selectedHead): String? =
        activitySegments(head).firstOrNull { it.second.sourceMessageId == sourceMessageId }?.first

    fun activitySuppressionSources(prompt: String?, head: String? = selectedHead): Set<String> =
        activitySegments(head).filter { it.first == prompt && it.second.id in hiddenActivity }.mapTo(mutableSetOf()) { it.second.sourceMessageId }

    private fun activitySegments(head: String?): List<Pair<String?, ConversationMessage>> {
        var prompt: String? = null
        var continuation: ReplyContinuation? = null
        return ancestry(head).map { message ->
            if (message.authorRole == "user" && !message.isHidden) {
                if (continuation?.receive(message) != true) {
                    prompt = message.id
                    continuation = ReplyContinuation(origin in setOf("tpp", "flora"), message)
                }
            } else continuation?.receive(message)
            prompt to message
        }
    }

    private fun ancestry(head: String?): List<ConversationMessage> {
        val (messages, complete) = traceAncestry(graph, head)
        require(complete)
        return messages
    }
    fun containsInput(id: String, parent: String, text: String): Boolean = graph.values.any { message ->
        message.sourceMessageId == id && message.parent == parent && message.authorRole == "user" && !message.isHidden && !message.isOptimistic &&
            message.blocks.mapNotNull(ConversationBlock::displayText).joinToString("\n") == text
    }

    fun containsInputDigest(id: String, parent: String, digest: String): Boolean = graph.values.any { message ->
        message.sourceMessageId == id && message.parent == parent && message.authorRole == "user" && !message.isHidden && !message.isOptimistic &&
            app.chud.core.turnInputDigest(message.blocks.mapNotNull(ConversationBlock::displayText).joinToString("\n")) == digest
    }

    fun completedReplyHead(inputId: String, verifiedInstructions: Set<String> = emptySet()): String? {
        for (head in heads) {
            val branch = ancestry(head)
            val input = branch.indexOfFirst { it.sourceMessageId == inputId && it.authorRole == "user" }
            if (input < 0 || branch[input].isHidden || branch[input].isOptimistic) continue
            val run = ReplyContinuation(origin == "tpp" || origin == "flora", branch[input], verifiedInstructions)
            for (message in branch.drop(input + 1)) {
                if (!run.receive(message)) break
                if (run.canComplete(message)) return message.id
            }
        }
        return null
    }

    fun acceptsTurnPreview(inputId: String, parent: String, receivedMessages: Set<String>, head: String?, verifiedInstructions: Set<String> = emptySet()): Boolean {
        if (head == parent) return true
        val branch = ancestry(head)
        val input = branch.indexOfFirst { it.sourceMessageId == inputId && it.authorRole == "user" }
        if (input < 0 || branch[input].isHidden || branch[input].isOptimistic) return false
        val following = branch.drop(input + 1)
        val run = ReplyContinuation(origin == "tpp" || origin == "flora", branch[input], verifiedInstructions)
        return following.all { message -> run.receive(message) &&
            (message.isHidden || message.authorRole !in setOf("user", "assistant") || message.sourceMessageId in receivedMessages) }
    }

    /** A newly streamed instruction can extend this subscription only with exact task evidence. */
    fun acceptsFollowInput(prompt: String, incoming: ConversationMessage): Boolean {
        if (incoming.authorRole != "user") return false
        val branch = ancestry(selectedHead)
        val start = branch.indexOfFirst { it.authorRole == "user" && it.sourceMessageId == prompt }
        if (start < 0 || branch[start].isHidden || branch[start].isOptimistic) return false
        val run = ReplyContinuation(origin == "tpp" || origin == "flora", branch[start])
        for (message in branch.drop(start + 1)) {
            if (!run.receive(message) || run.canComplete(message)) return false
        }
        return run.receive(incoming)
    }
    fun visibleAssistantReply(node: String, messageId: String): ConversationMessage? = graph[node]?.takeIf {
        !it.isHidden && it.authorRole == "assistant" && it.sourceMessageId == messageId
    }

    fun visibleMessages(head: String? = selectedHead): List<ConversationMessage> {
        val (ancestry, complete) = traceAncestry(graph, head)
        require(complete)
        return ancestry.filterNot(ConversationMessage::isHidden)
    }

    fun canvasDocuments(head: String? = selectedHead): List<CanvasReference> {
        if (head == null || sharedSnapshot || sharedPost != null || sharePublic != null || shareVisible != null || shareAudience != null) return emptyList()
        return canvasReferences(id, head, ancestry(head))
    }

    fun pendingQuestions(head: String?, incoming: List<ConversationMessage> = emptyList()): List<PendingQuestions> {
        val (ancestry, complete) = traceAncestry(graph, head)
        require(complete)
        val updates = incoming.associateBy(ConversationMessage::sourceMessageId)
        val previous = ancestry.mapTo(hashSetOf(), ConversationMessage::sourceMessageId)
        return app.chud.core.provider.pendingQuestions(ancestry.map { updates[it.sourceMessageId] ?: it } + incoming.filter { it.sourceMessageId !in previous })
    }

    fun locateVisibleMessage(id: String, preferredHead: String?): ProviderMessageLocation? {
        val target = graph[id] ?: graph.values.singleOrNull { it.sourceMessageId == id } ?: return null
        if (target.isHidden) return null
        for (head in (listOfNotNull(preferredHead) + heads).distinct()) {
            val index = visibleMessages(head).indexOfFirst { it.id == target.id }
            if (index >= 0) return ProviderMessageLocation(head, index)
        }
        return null
    }
}

fun ProviderResponse.thread(requested: String): ProviderThread {
    require(threadId.matches(requested))
    return parsedThread(requested)
}
internal fun ProviderResponse.parsedThread(requested: String): ProviderThread {
    val responseId = payload.string("conversation_id") ?: payload.string("id")
    require(responseId == null || responseId.equals(requested, ignoreCase = true))
    val nodes = linkedMapOf<String, ConversationMessage>()
    val activities = linkedMapOf<String, List<ProviderActivity>>()
    val timing = linkedMapOf<String, ActivityTiming>()
    val hiddenActivity = mutableSetOf<String>()
    val mapping = payload.objectAt("mapping")
    if (mapping != null) {
        mapping.entrySet().forEach { (id, item) ->
            val node = item.asJsonObject
            require(id.isNotBlank() && (node.string("id") == null || node.string("id") == id))
            nodes[id] = parseMessage(id, node.string("parent"), node.objectAt("message")).copy(providerChildCount = node.array("children")?.size())
            node.objectAt("message")?.providerActivities(node.string("parent"))?.takeIf { it.isNotEmpty() }?.let { activities[id] = it }
            node.objectAt("message")?.activityTiming()?.let { timing[id] = it }
            if (node.objectAt("message")?.hidesActivity() == true) hiddenActivity += id
        }
    } else {
        val page = payload.objectAt("page_info")
        require(page?.flag("has_next_page") != true && page?.flag("has_previous_page") != true)
        var previous: String? = null
        requireNotNull(payload.array("messages")).forEach { item ->
            val message = item.asJsonObject
            val id = requireNotNull(message.string("id")).also { require(it.isNotBlank() && it !in nodes) }
            val parent = when {
                message.has("parent") -> message.string("parent")
                message.has("parent_id") -> message.string("parent_id")
                message.has("parent_message_id") -> message.string("parent_message_id")
                else -> previous
            }
            nodes[id] = parseMessage(id, parent, message)
            message.providerActivities(parent).takeIf { it.isNotEmpty() }?.let { activities[id] = it }
            message.activityTiming()?.let { timing[id] = it }
            if (message.hidesActivity()) hiddenActivity += id
            previous = id
        }
    }
    validateGraph(nodes)
    val parents = nodes.values.mapNotNull(ConversationMessage::parent).toHashSet()
    val heads = nodes.keys.filter { it !in parents }
    val selected = payload.string("current_node") ?: payload.string("current_message_id") ?: heads.singleOrNull()
    require(selected == null || selected in nodes)
    val branches = (listOfNotNull(selected) + heads).distinct()
    return ProviderThread(requested, payload.string("title"), branches, selected, nodes, payload.boolean("is_archived"), payload.string("conversation_origin"),
        activities, payload.string("async_status"), timing, hiddenActivity, payload.string("gizmo_id")?.takeIf(projectId::matches),
        privacy = app.chud.core.ConversationPrivacy(payload.boolean("is_temporary_chat"), payload.objectAt("chud_privacy")?.boolean("restricted")))
}

fun ProviderResponse.streamMessage(): ConversationMessage {
    val message = requireNotNull(payload.objectAt("message"))
    val id = requireNotNull(message.string("id")).also { require(it.isNotBlank()) }
    return parseMessage(id, null, message)
}
fun ProviderResponse.sharedThread(requested: String): ProviderThread {
    require(payload.string("conversation_id") == requested && payload.objectAt("mapping") != null)
    val thread = thread(requested)
    return thread.copy(heads = listOf(requireNotNull(thread.selectedHead)), sharePublic = payload.boolean("is_public"), shareVisible = payload.boolean("is_visible"),
        privacy = app.chud.core.ConversationPrivacy.Ordinary, sharedSnapshot = true)
}

private fun validateGraph(nodes: Map<String, ConversationMessage>) {
    val checked = hashSetOf<String>()
    for (id in nodes.keys) {
        val path = hashSetOf<String>()
        var next: String? = id
        while (next != null && next !in checked) {
            val node = requireNotNull(nodes[next])
            require(path.add(next))
            next = node.parent
        }
        checked += path
    }
}

private fun parseMessage(id: String, parent: String?, message: JsonObject?): ConversationMessage {
    val author = message?.objectAt("author")?.string("role") ?: message?.string("role") ?: "unknown"
    val metadata = message?.objectAt("metadata")
    val optimistic = metadata?.flag("codex_optimistic_steering_user") == true || metadata?.flag("codex_optimistic_steering_assistant") == true
    val content = message?.get("content")?.takeUnless(JsonElement::isJsonNull)
    val kind = content?.takeIf(JsonElement::isJsonObject)?.asJsonObject?.string("content_type")
    val channel = message?.string("channel")
    val toolImages = if (author == "tool" && channel != "analysis" && content != null)
        blocks(content).filter { it.image != null } else emptyList()
    val hidden = message == null || optimistic || author in setOf("system", "developer") || (author == "tool" && toolImages.isEmpty()) ||
        metadata?.flag("is_thinking_preamble_message") == true ||
        metadata?.flag("is_visually_hidden_from_conversation") == true ||
        metadata?.flag("is_visually_hidden_reasoning_group") == true || metadata?.string("summary_type") == "raw_cot" ||
        (author == "assistant" && (channel != null && channel != "final" || metadata?.string("reasoning_status") != null ||
            metadata?.has("codex_sub_agent_activity") == true || metadata?.has("codex_collab_agent_tool_call") == true ||
            metadata?.objectAt("dil_v2_reasoning") != null)) ||
        kind in setOf("thoughts", "reasoning_recap", "hidden_reasoning") ||
        (message.string("recipient")?.let { it != "all" } == true && toolImages.isEmpty())
    val messageId = message?.string("id")?.takeIf(String::isNotBlank) ?: id
    val widget = !hidden && author == "assistant" && kind == "text" && metadata?.objectAt("model_dil_v2") != null
    val readable = if (widget) metadata?.objectAt("model_dil_v2")?.string("fallbackMarkdown")?.takeIf(String::isNotBlank) else null
    val blocks = if (hidden || content == null) emptyList() else if (author == "tool") toolImages else if (readable != null)
        listOf(ConversationBlock("text", content.toString(), readable.replace(Regex("<escape>([\\s\\S]*?)</escape>"), "$1")))
        else if (widget) listOf(ConversationBlock("interactive", content.toString())) else blocks(content)
    val generation = if (!hidden && author == "assistant") metadata?.generation() else null
    val terminal = message?.flag("end_turn") == true ||
        metadata?.objectAt("finish_details")?.string("type") == "interrupted"
    val completion = when {
        metadata?.objectAt("finish_details")?.string("type") == "interrupted" -> CompletionDisposition.INTERRUPTED
        metadata?.flag("is_error") == true || kind in setOf("error", "system_error") ||
            message?.string("status") in setOf("failed", "error", "finished_error") -> CompletionDisposition.FAILED
        terminal && message?.string("status") == "finished_successfully" -> CompletionDisposition.SUCCESS
        else -> CompletionDisposition.UNKNOWN
    }
    val replies = if (author == "user") questionAnswers(blocks.mapNotNull(ConversationBlock::displayText).joinToString("\n")).orEmpty() else emptyList()
    val references = if (!hidden && author == "assistant") metadata?.messageReferences().orEmpty() else emptyList()
    val writing = if (!hidden && author == "assistant") metadata?.writingBlockCatalogue() ?: WritingBlockCatalogue.Empty else WritingBlockCatalogue.Empty
    val writingSource = if (!hidden && author == "assistant") blocks.withCitations(references, readable != null) else null
    val presentation = writingSource?.presentWriting(writing)
    val rendered = presentation?.blocks ?: blocks
    return ConversationMessage(id, messageId, parent, rendered, messageId, author, hidden, generation, terminal,
        message?.asyncQuestionRequest(), replies, metadata?.remoteTurnIdentity(), channel, message?.string("status"),
        presentation?.files.orEmpty(),
        if (!hidden && author in setOf("user", "assistant")) metadata?.messageAttachments().orEmpty() else emptyList(), references,
        if (!hidden && author == "user" && replies.isEmpty()) message?.editablePrompt() else null,
        optimistic, completion, if (!hidden && author == "assistant" && !optimistic &&
            message?.string("status") != "in_progress" && (terminal || message?.string("status") == "finished_successfully") &&
            message?.objectAt("author")?.string("name") == null && metadata?.flag("is_message_fragment") != true)
            message?.replyActionSource() else null, if (!hidden) message?.branchFingerprint() else null,
        if (!hidden && author == "user" && !optimistic && metadata?.flag("is_user_system_message") != true && metadata?.flag("is_contextual_retry_user_message") != true)
            message?.regenerationPromptSource() else null,
        !hidden && author == "assistant" && !optimistic && rendered.none { it.image != null } &&
            listOf("b1de6e2_s", "b1de6e2_rm", "n7jupd_message", "image_gen_async").none { key ->
                metadata?.get(key)?.let { !it.isJsonNull && it != com.google.gson.JsonPrimitive(false) } == true },
        null, message?.objectAt("author")?.string("name")?.startsWith("canmore.") == true,
        if (!hidden && !optimistic && author in setOf("user", "assistant", "tool")) {
            JsonObject().apply { for (key in listOf("author", "content", "channel", "recipient")) add(key, message.get(key) ?: com.google.gson.JsonNull.INSTANCE) }
                .toString().takeIf { it.length <= 1_000_000 }
        } else null,
        metadata?.get("model_dil_v2")?.let { it.isJsonNull } != false && writing.availability != WritingBlockAvailability.UNAVAILABLE,
        writing, writingSource, if (!optimistic) message?.canvasEvent() else null)
}

private fun JsonObject.regenerationPromptSource(): String? {
    val value = JsonObject()
    val meta = objectAt("metadata")
    for (key in listOf("author", "content", "channel", "recipient")) value.add(key, get(key) ?: com.google.gson.JsonNull.INSTANCE)
    value.add("metadata", JsonObject().apply {
        for (key in listOf("system_hints", "attachments", "content_references", "is_user_system_message", "is_contextual_retry_user_message"))
            add(key, meta?.get(key) ?: com.google.gson.JsonNull.INSTANCE)
    })
    return value.toString().takeIf { it.length <= 1_000_000 }
}

private fun fingerprintPrefix(visible: List<ConversationMessage>): app.chud.core.BranchPrefix? {
    if (visible.isEmpty() || visible.any { it.branchFingerprint == null }) return null
    val prefix = BranchPrefixBuilder()
    return visible.map { prefix.append(requireNotNull(it.branchFingerprint)) }.last()
}

private class BranchPrefixBuilder {
    private var previous = "branch-v1"
    private var count = 0
    private val digest = java.security.MessageDigest.getInstance("SHA-256")
    fun append(fingerprint: String): app.chud.core.BranchPrefix {
        previous = digest.digest("$previous\u0000$fingerprint".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        return app.chud.core.BranchPrefix(previous, ++count)
    }
}

private fun JsonObject.branchFingerprint(): String {
    val value = JsonObject()
    value.add("author", objectAt("author"))
    for (key in listOf("content", "channel", "recipient")) value.add(key, get(key) ?: com.google.gson.JsonNull.INSTANCE)
    val metadata = objectAt("metadata")
    value.add("attachments", metadata?.array("attachments")?.let { entries -> com.google.gson.JsonArray().apply {
        entries.forEach { item ->
            if (!item.isJsonObject) add(item) else add(JsonObject().apply {
                for (key in listOf("id", "file_id", "library_file_id", "name", "mime_type", "size", "file_size")) add(key, item.asJsonObject.get(key) ?: com.google.gson.JsonNull.INSTANCE)
            })
        }
    } } ?: com.google.gson.JsonNull.INSTANCE)
    value.add("references", metadata?.get("content_references") ?: com.google.gson.JsonNull.INSTANCE)
    fun sorted(item: JsonElement): JsonElement = when {
        item.isJsonObject -> JsonObject().apply { item.asJsonObject.keySet().sorted().forEach { add(it, sorted(item.asJsonObject.get(it))) } }
        item.isJsonArray -> JsonArray().apply { item.asJsonArray.forEach { add(sorted(it)) } }
        item.isJsonPrimitive && item.asJsonPrimitive.isNumber -> com.google.gson.JsonPrimitive(item.asBigDecimal.stripTrailingZeros())
        else -> item
    }
    return java.security.MessageDigest.getInstance("SHA-256").digest(sorted(value).toString().toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}

private fun JsonObject.replyActionSource(): app.chud.core.ReplyActionSource? {
    val value = JsonObject()
    for (key in listOf("author", "content", "channel", "recipient", "status", "end_turn")) value.add(key, get(key) ?: com.google.gson.JsonNull.INSTANCE)
    val metadata = objectAt("metadata")
    val flags = JsonObject()
    for (key in listOf("can_save", "is_message_fragment", "is_merged_message")) flags.add(key, metadata?.get(key) ?: com.google.gson.JsonNull.INSTANCE)
    value.add("metadata", flags)
    val snapshot = value.toString()
    return snapshot.takeIf { it.length <= 1_000_000 }?.let { app.chud.core.ReplyActionSource(it, metadata?.flag("can_save") == true) }
}

private fun JsonObject.editablePrompt(): app.chud.core.EditablePrompt? {
    val content = objectAt("content") ?: return null
    if (content.string("content_type") !in setOf("text", "multimodal_text")) return null
    val parts = content.array("parts") ?: return null
    if (parts.any { !(it.isJsonPrimitive && it.asJsonPrimitive.isString) &&
            !(content.string("content_type") == "multimodal_text" && it.isJsonObject && it.asJsonObject.string("content_type") == "image_asset_pointer") }) return null
    val metadata = objectAt("metadata")
    if (metadata?.string("targeted_reply") != null || metadata?.string("targeted_reply_label") != null ||
        metadata?.flag("codex_optimistic_steering_user") == true ||
        metadata?.array("attachments")?.any { it.isJsonObject && it.asJsonObject.flag("is_big_paste") } == true) return null
    val text = parts.filter { it.isJsonPrimitive && it.asJsonPrimitive.isString }.joinToString("\n") { it.asString }
    val snapshot = JsonObject()
    for (key in listOf("author", "content", "metadata", "channel", "recipient")) snapshot.add(key, get(key)?.deepCopy() ?: com.google.gson.JsonNull.INSTANCE)
    val source = snapshot.toString()
    return if (source.length <= 512 * 1024) app.chud.core.EditablePrompt(text, source) else null
}

private fun JsonObject.generation(): ReplyGeneration? {
    fun identifier(key: String): String? = string(key)?.takeIf { value ->
        value.isNotBlank() && value.length <= 256 && value.none(Char::isISOControl)
    }
    val reported = identifier("model_slug")
    val resolved = identifier("resolved_model_slug")
    val requested = identifier("requested_model_slug")
    val default = identifier("default_model_slug")
    val effort = identifier("thinking_effort")
    if (reported == null && resolved == null && requested == null && default == null && effort == null) return null
    return ReplyGeneration(reported, resolved, requested, default, effort)
}

private fun blocks(content: JsonElement): List<ConversationBlock> {
    if (content.isJsonPrimitive && content.asJsonPrimitive.isString) {
        return listOf(ConversationBlock("text", content.toString(), content.asString))
    }
    val value = content.takeIf(JsonElement::isJsonObject)?.asJsonObject
    val kind = value?.string("content_type") ?: value?.string("type") ?: "unknown"
    val parts = value?.array("parts") ?: content.takeIf(JsonElement::isJsonArray)?.asJsonArray
    if (parts != null && kind in setOf("text", "multimodal_text", "unknown")) {
        return parts.map { part ->
            val obj = part.takeIf(JsonElement::isJsonObject)?.asJsonObject
            val type = obj?.string("content_type") ?: obj?.string("type")
            val text = part.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: obj?.string("text")
            ConversationBlock(type ?: if (text != null) "text" else "unknown", part.toString(), text, obj?.image(type))
        }
    }
    return listOf(ConversationBlock(kind, content.toString(), value?.string("text"), value?.image(kind)))
}

private fun JsonObject.image(kind: String?): ConversationImage? {
    if (kind != "image_asset_pointer") return null
    val pointer = string("asset_pointer")?.takeIf(imagePointer::matches) ?: return null
    return ConversationImage(pointer, int("width")?.takeIf { it in 1..16_384 }, int("height")?.takeIf { it in 1..16_384 })
}

private fun JsonObject.objectAt(name: String): JsonObject? = get(name)?.takeIf(JsonElement::isJsonObject)?.asJsonObject
internal fun JsonObject.array(name: String): JsonArray? = get(name)?.takeIf(JsonElement::isJsonArray)?.asJsonArray
internal fun JsonObject.string(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
private fun JsonObject.cursor(): String? = string("cursor")?.takeIf(String::isNotBlank)?.also { require(it.length <= 4_096) }
private fun JsonObject.int(name: String): Int? = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
internal fun JsonObject.boolean(name: String): Boolean? = get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
private fun JsonObject.flag(name: String): Boolean = boolean(name) == true
