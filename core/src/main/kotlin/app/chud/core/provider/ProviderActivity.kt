package app.chud.core.provider

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.net.URI

enum class ActivityKind { SUMMARY, GROUP, TOOL, AGENT, AGENT_ACTION, STREAM }
enum class ActivityState { ACTIVE, WAITING, REQUESTED, INACTIVE, COMPLETE, FAILED, INTERRUPTED, UNKNOWN }

data class ActivityResource(val title: String, val url: String)

data class ProviderActivity(
    val key: String,
    val kind: ActivityKind,
    val title: String,
    val state: ActivityState,
    val text: String? = null,
    val sourceMessageId: String? = null,
    val parentMessageId: String? = null,
    val providerStatus: String? = null,
    val callId: String? = null,
    val threadId: String? = null,
    val senderThreadId: String? = null,
    val receiverThreadIds: List<String> = emptyList(),
    val model: String? = null,
    val action: String? = null,
    val queries: List<String> = emptyList(),
    val resources: List<ActivityResource> = emptyList(),
    val parentActivityKey: String? = null,
    val toolName: String? = null,
    val connectorId: String? = null,
    val requestText: String? = null,
)

data class ActivityEntry(
    val activity: ProviderActivity,
    val firstReceivedMs: Long?,
    val updatedMs: Long?,
    val updates: Int = 1,
)

/** Reduce ordered snapshots without turning a missing final event into a completed operation. */
fun List<ActivityEntry>.receiveActivities(updates: List<ProviderActivity>, elapsedMs: Long?, sourceMessageId: String? = null): List<ActivityEntry> {
    val keys = updates.mapTo(hashSetOf(), ProviderActivity::key)
    val entries = filterNot { sourceMessageId != null && it.activity.sourceMessageId == sourceMessageId && it.activity.key !in keys }
        .associateByTo(linkedMapOf()) { it.activity.key }
    for (update in updates) {
        val previous = entries[update.key]
        val merged = if (update.kind == ActivityKind.AGENT && update.title == "Agent" && previous != null)
            update.copy(title = previous.activity.title) else update
        if (previous?.activity == merged) continue
        entries[update.key] = ActivityEntry(merged, previous?.firstReceivedMs ?: elapsedMs, elapsedMs, (previous?.updates ?: 0) + 1)
    }
    return entries.values.toList().let { if (it == this) this else it }
}

data class ActivityRow(val entry: ActivityEntry, val depth: Int)

/** Hierarchy comes only from explicit sender/receiver threads or message parents. Cycles stay flat. */
fun List<ActivityEntry>.activityRows(): List<ActivityRow> {
    val entries = associateBy { it.activity.key }
    val agents = filter { it.activity.kind == ActivityKind.AGENT }.associateBy { it.activity.threadId }
    val spawns = buildMap {
        for (entry in this@activityRows) if (entry.activity.kind == ActivityKind.AGENT_ACTION && entry.activity.action == "spawnAgent") {
            for (receiver in entry.activity.receiverThreadIds) putIfAbsent(receiver, entry.activity.key)
        }
    }
    val sources = filter { it.activity.kind in setOf(ActivityKind.TOOL, ActivityKind.AGENT_ACTION) }.groupBy { it.activity.sourceMessageId }
    val parents = associate { entry ->
        val item = entry.activity
        val parent = when {
            item.parentActivityKey != null -> item.parentActivityKey
            item.kind == ActivityKind.AGENT -> spawns[item.threadId]
            item.senderThreadId != null -> agents[item.senderThreadId]?.activity?.key
            item.parentMessageId != null -> sources[item.parentMessageId]?.singleOrNull()?.activity?.key
            else -> null
        }
        item.key to parent?.takeIf { it != item.key && it in entries }
    }
    val safeParents = parents.toMutableMap()
    val resolved = mutableSetOf<String>()
    for (key in parents.keys) {
        val path = linkedSetOf<String>()
        var ancestor: String? = key
        while (ancestor != null && ancestor !in resolved && path.add(ancestor)) ancestor = parents[ancestor]
        if (ancestor != null && ancestor in path) {
            for (cyclic in path.dropWhile { it != ancestor }) safeParents[cyclic] = null
        }
        resolved += path
    }
    val children = groupBy { safeParents[it.activity.key] }
    val rows = mutableListOf<ActivityRow>()
    // Iterative traversal also handles a very deep provider hierarchy without using the call stack.
    val stack = ArrayDeque<Pair<ActivityEntry, Int>>()
    for (entry in children[null].orEmpty().asReversed()) stack.addLast(entry to 0)
    while (stack.isNotEmpty()) {
        val (entry, depth) = stack.removeLast()
        rows += ActivityRow(entry, depth)
        for (child in children[entry.activity.key].orEmpty().asReversed()) stack.addLast(child to depth + 1)
    }
    check(rows.size == entries.size)
    return rows
}

/** Only explicit display summaries and activity metadata enter this projection; raw analysis never does. */
fun ProviderResponse.messageActivities(): List<ProviderActivity> {
    val message = payload.obj("message") ?: return emptyList()
    return message.providerActivities()
}

fun ProviderResponse.messageHidesActivity(): Boolean = payload.obj("message")?.hidesActivity() == true

internal fun JsonObject.hidesActivity(): Boolean = obj("metadata")?.label("reasoning_recap_type") == "hide_all"

fun Set<String>.receiveActivityVisibility(source: String?, hidesActivity: Boolean?): Set<String> = when {
    source == null || hidesActivity == null -> this
    hidesActivity && source !in this -> this + source
    !hidesActivity && source in this -> this - source
    else -> this
}

internal fun JsonObject.providerActivities(graphParent: String? = null): List<ProviderActivity> {
    val message = this
    val id = message.label("id") ?: return emptyList()
    val role = message.obj("author")?.label("role")
    if (role != "assistant" && role != "tool") return emptyList()
    val metadata = message.obj("metadata")
    if (metadata?.booleanValue("is_visually_hidden_reasoning_group") == true ||
        metadata?.label("reasoning_recap_type") == "hide_all" ||
        metadata?.label("summary_type") == "raw_cot") return emptyList()
    val parent = graphParent ?: metadata?.label("parent_id")
    val status = message.label("status")
    val state = activityState(status)
    val agents = metadata?.agentActivities(id, parent).orEmpty()
    // Agent control messages are hidden from the ordinary transcript. The
    // first-party agent view projects their explicit metadata independently.
    if (metadata?.booleanValue("is_visually_hidden_from_conversation") == true) return agents
    val content = message.obj("content")
    val kind = content?.label("content_type")
    val rows = mutableListOf<ProviderActivity>()
    fun add(key: String, title: String, text: String?, observationState: ActivityState = state) {
        rows += ProviderActivity(key, ActivityKind.SUMMARY, title, observationState, text, id, parent, status)
    }
    val exposedSummary = metadata?.label("summary_type") != "raw_cot" && metadata?.label("reasoning_recap_type") != "hide_all"
    if (exposedSummary && kind == "thoughts") {
        content?.array("thoughts")?.forEachIndexed { index, element ->
            val thought = element.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return@forEachIndexed
            val summary = thought.displayText("summary") ?: return@forEachIndexed
            add("summary:$id:$index", "Thinking", summary,
                if (thought.booleanValue("finished") == true) ActivityState.COMPLETE else state)
        }
    } else if (exposedSummary && kind == "reasoning_recap") {
        content?.displayText("content")?.let { add("recap:$id", "Thinking summary", it) }
    } else if (exposedSummary && role == "assistant" &&
        (message.label("channel") == "commentary" || metadata?.booleanValue("is_thinking_preamble_message") == true) &&
        message.label("recipient").let { it == null || it == "all" } && metadata?.label("reasoning_status") == null && kind == "text") {
        val text = content?.array("parts")?.mapNotNull { it.takeIf { part -> part.isJsonPrimitive && part.asJsonPrimitive.isString }?.asString }
            ?.joinToString("\n")?.takeIf(String::isNotBlank)
        if (text != null) add("preamble:$id", "Progress", text)
    } else if (exposedSummary) {
        val titles = metadata?.array("rich_reasoning_titles") ?: metadata?.array("reasoning_titles")
        val title = titles?.mapNotNull { it.takeIf { value -> value.isJsonPrimitive && value.asJsonPrimitive.isString }?.asString }
            ?.lastOrNull { it.isNotBlank() }
        if (title != null) add("summary:$id", "Thinking", title)
    }
    val recipient = message.label("recipient")?.takeUnless { it == "all" }
    val tool = if (role == "tool") message.obj("author")?.label("name") else recipient
    if (tool != null) rows += ProviderActivity("tool:$id", ActivityKind.TOOL,
        if (role == "tool") "$tool result" else tool,
        if (role != "tool" && state == ActivityState.COMPLETE) ActivityState.REQUESTED else state,
        sourceMessageId = id, parentMessageId = parent, providerStatus = status)

    rows += agents
    metadata?.obj("dil_v2_reasoning")?.obj("appData")?.let { display ->
        if (display.get("version")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isNumber && it.asString == "1" } != true) return@let
        val displayed = mutableListOf<ProviderActivity>()
        display.array("items")?.forEach { element ->
            val item = element.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return@forEach
            val type = item.label("type")?.takeIf { it in setOf("web_search", "connector_call", "code_execution") } ?: return@forEach
            val itemId = item.label("id") ?: return@forEach
            val active = item.booleanValue("isActive")
            val queries = item.array("queries")?.mapNotNull {
                it.takeIf { value -> value.isJsonPrimitive && value.asJsonPrimitive.isString }?.asString?.takeIf(String::isNotBlank)
            }.orEmpty().distinct()
            val resources = item.array("resources")?.mapNotNull { resource ->
                val source = resource.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return@mapNotNull null
                val url = source.displayText("url")?.takeIf { value -> runCatching {
                    val parsed = URI(value)
                    parsed.scheme == "https" && parsed.host != null && parsed.userInfo == null
                }.getOrDefault(false) } ?: return@mapNotNull null
                ActivityResource(source.displayText("title") ?: URI(url).host, url)
            }.orEmpty().distinctBy(ActivityResource::url)
            val label = item.displayText("label") ?: when (type) {
                "web_search" -> "Web search"
                "connector_call" -> "Connected app"
                else -> "Running code"
            }
            displayed += ProviderActivity("display:$id:$itemId", ActivityKind.TOOL, label,
                when (active) { true -> ActivityState.ACTIVE; false -> ActivityState.INACTIVE; null -> ActivityState.UNKNOWN },
                sourceMessageId = id, parentMessageId = parent, providerStatus = active?.let { "isActive=$it" }, callId = itemId,
                action = type, queries = queries, resources = resources,
                toolName = item.label("toolName"), connectorId = item.label("connectorId"))
        }
        if (displayed.isNotEmpty()) {
            val summary = rows.lastOrNull { it.kind == ActivityKind.SUMMARY && it.sourceMessageId == id }
            val caption = summary?.text ?: display.displayText("title") ?: display.displayText("current_status")
            if (caption != null) {
                summary?.let(rows::remove)
                val group = "display-group:$id"
                rows += ProviderActivity(group, ActivityKind.GROUP, caption, state,
                    sourceMessageId = id, parentMessageId = parent, providerStatus = status)
                rows += displayed.map { it.copy(parentActivityKey = group) }
            } else rows += displayed
            rows.removeAll { it.key == "tool:$id" }
        }
    }
    return rows
}

private fun JsonObject.agentActivities(id: String, parent: String?): List<ProviderActivity> {
    val rows = mutableListOf<ProviderActivity>()
    obj("codex_collab_agent_tool_call")?.let { call ->
        val callId = call.label("id") ?: return@let
        val action = call.label("tool") ?: return@let
        val title = agentActions[action] ?: return@let
        val callStatus = call.label("status")
        val sender = call.label("senderThreadId")
        val receivers = call.array("receiverThreadIds")?.mapNotNull { it.asLabel() }.orEmpty().distinct()
        rows += ProviderActivity("call:$callId", ActivityKind.AGENT_ACTION, title, activityState(callStatus),
            sourceMessageId = id, parentMessageId = parent, providerStatus = callStatus, callId = callId,
            senderThreadId = sender, receiverThreadIds = receivers, model = call.label("model"), action = action,
            requestText = call.displayText("prompt"))
        call.obj("agentsStates")?.entrySet()?.forEach { (thread, value) ->
            val agent = value.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return@forEach
            val agentStatus = agent.label("status")
            rows += ProviderActivity("agent:$thread", ActivityKind.AGENT, "Agent", activityState(agentStatus),
                text = agent.displayText("message"), sourceMessageId = id, providerStatus = agentStatus, callId = callId, threadId = thread)
        }
    }
    obj("codex_sub_agent_activity")?.let { agent ->
        val thread = agent.label("agentThreadId") ?: return@let
        val event = agent.label("id") ?: return@let
        val agentStatus = agent.label("kind")?.takeIf { it in setOf("started", "interacted", "completed", "interrupted") } ?: return@let
        rows += ProviderActivity("agent:$thread", ActivityKind.AGENT, agent.label("agentPath")?.agentDisplayName() ?: "Agent",
            activityState(agentStatus), sourceMessageId = id, parentMessageId = parent,
            providerStatus = agentStatus, callId = event, threadId = thread)
    }
    return rows
}

fun ProviderResponse.streamActivities(): List<ProviderActivity> {
    val event = payload.obj("update") ?: return emptyList()
    val type = event.label("type") ?: return emptyList()
    val title = when (type) {
        "async-status" -> "Task status"
        "main-stream-complete" -> "Main stream finished"
        "response-terminated" -> "Response terminated"
        "complete" -> "Response stream finished"
        else -> return emptyList()
    }
    val status = event.label("status")
    val state = when (type) {
        "complete", "main-stream-complete" -> ActivityState.COMPLETE
        "response-terminated" -> ActivityState.INTERRUPTED
        else -> activityState(status)
    }
    return listOf(ProviderActivity("stream:$type", ActivityKind.STREAM, title, state, providerStatus = status))
}

private val agentActions = mapOf("spawnAgent" to "Spawn agent", "sendInput" to "Send input", "resumeAgent" to "Resume agent",
    "wait" to "Wait for agents", "closeAgent" to "Close agent", "sendMessage" to "Send message", "followupTask" to "Follow up",
    "interruptAgent" to "Interrupt agent", "listAgents" to "List agents")

private fun String.agentDisplayName(): String? {
    val name = split('/').lastOrNull { it.isNotBlank() && it != "root" }?.trim() ?: return null
    if (name.matches(Regex("(?i)[0-9a-f-]{16,}"))) return null
    return name.replace(Regex("[_-]+"), " ").replace(Regex("\\s+"), " ").trim()
        .takeIf(String::isNotBlank)?.replaceFirstChar { it.titlecase() }
}

private fun activityState(status: String?): ActivityState = when (status) {
    "in_progress", "inProgress", "running", "started", "interacted", "STREAMING" -> ActivityState.ACTIVE
    "pendingInit", "waiting" -> ActivityState.WAITING
    "finished_successfully", "completed", "shutdown" -> ActivityState.COMPLETE
    "failed", "errored", "notFound" -> ActivityState.FAILED
    "interrupted" -> ActivityState.INTERRUPTED
    else -> ActivityState.UNKNOWN
}

private fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf(JsonElement::isJsonObject)?.asJsonObject
private fun JsonObject.label(key: String): String? = get(key)?.asLabel()
private fun JsonElement.asLabel(): String? = takeIf { isJsonPrimitive && asJsonPrimitive.isString }?.asString
    ?.takeIf { it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl) }
private fun JsonObject.displayText(key: String): String? = get(key)
    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf(String::isNotBlank)
private fun JsonObject.booleanValue(key: String): Boolean? = get(key)
    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
