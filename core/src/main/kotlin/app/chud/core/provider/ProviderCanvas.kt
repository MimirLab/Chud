package app.chud.core.provider

import app.chud.core.ConversationMessage
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Canvas control identity only. Hidden call text is never copied into the native transcript. */
sealed interface CanvasEvent {
    val command: String
    data class Call(override val command: String) : CanvasEvent
    data class Receipt(override val command: String, val document: String, val title: String?, val type: String?, val version: Long?) : CanvasEvent
}

data class CanvasTarget(
    val conversation: String, val head: String, val node: String, val message: String,
    val callNode: String, val callMessage: String, val document: String, val sourceDigest: String,
)
data class CanvasReference(val target: CanvasTarget, val anchor: String?, val title: String?, val type: String?)
/** One current resource observation, distinct from the version at a historical tool receipt. */
data class CanvasDocument(val document: String, val title: String?, val type: String?, val digest: String, val content: String?)

private val canvasCommands = setOf("canmore.create_textdoc", "canmore.update_textdoc", "canmore.comment_textdoc")
private val canvasId = Regex("[A-Za-z0-9_-]{1,192}")

internal fun JsonObject.canvasEvent(): CanvasEvent? {
    val author = get("author")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val role = author.canvasString("role")
    val metadata = get("metadata")?.takeIf { it.isJsonObject }?.asJsonObject
    if (metadata?.canvasString("summary_type") == "raw_cot" || get("is_optimistic")?.toString() == "true" ||
        get("status")?.let { it.isJsonPrimitive && it.asString in setOf("failed", "error", "finished_error") } == true) return null
    if (role == "assistant") return canvasString("recipient")?.takeIf { it in canvasCommands }?.let { CanvasEvent.Call(it) }
    if (role != "tool") return null
    val name = author.canvasString("name")?.takeIf { it in canvasCommands } ?: return null
    val data = metadata?.get("canvas")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val failure = data.get("is_failure")?.takeUnless { it.isJsonNull }
    if (failure != null && (!failure.isJsonPrimitive || !failure.asJsonPrimitive.isBoolean || failure.asBoolean)) return null
    val document = data.canvasString("textdoc_id")?.takeIf(canvasId::matches) ?: return null
    fun field(key: String, maximum: Int): String? {
        val value = data.get(key)?.takeUnless { it.isJsonNull } ?: return null
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.length <= maximum)
        return value.asString
    }
    return runCatching { CanvasEvent.Receipt(name, document, field("title", 8192), field("textdoc_type", 128), data.canvasVersion("version")) }.getOrNull()
}

/** Complete selected ancestry supplies the call/receipt pair and the native placement anchor. */
internal fun canvasReferences(conversation: String, head: String, path: List<ConversationMessage>): List<CanvasReference> {
    var anchor: String? = null
    val result = linkedMapOf<Pair<String?, String>, CanvasReference>()
    for ((index, message) in path.withIndex()) {
        if (!message.isHidden) anchor = message.id
        val receipt = message.canvasEvent as? CanvasEvent.Receipt ?: continue
        val call = path.getOrNull(index - 1) ?: continue
        if (message.isOptimistic || call.isOptimistic || message.parent != call.id || call.canvasEvent != CanvasEvent.Call(receipt.command)) continue
        val source = CanvasTarget(conversation, head, message.id, message.sourceMessageId, call.id, call.sourceMessageId,
            receipt.document, canvasSourceDigest(receipt))
        result[anchor to receipt.document] = CanvasReference(source, anchor, receipt.title, receipt.type)
    }
    return result.values.toList()
}

internal fun canvasSourceDigest(value: CanvasEvent.Receipt): String = writingBodyDigest("chud-canvas-source-v1\n" +
    listOf(value.command, value.document, value.title, value.type, value.version?.toString()).joinToString("\n") {
        if (it == null) "-" else writingBodyDigest(it)
    })

fun ProviderResponse.canvasDocument(target: CanvasTarget, known: String?): CanvasDocument {
    require(payload.canvasString("document") == target.document && payload.canvasString("source_digest") == target.sourceDigest)
    val digest = requireNotNull(payload.canvasString("digest")).also { require(it.matches(Regex("[a-f0-9]{64}"))) }
    val unchanged = payload.get("unchanged")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true
    fun string(key: String, max: Int): String? {
        val raw = payload.get(key)?.takeUnless { it.isJsonNull } ?: return null
        require(raw.isJsonPrimitive && raw.asJsonPrimitive.isString && raw.asString.length <= max)
        return raw.asString
    }
    val content = string("content", 16 * 1024 * 1024)
    if (unchanged) require(content == null && digest == known)
    else require(content != null && content.toByteArray(Charsets.UTF_8).size <= 16 * 1024 * 1024 && writingBodyDigest(content) == digest)
    return CanvasDocument(target.document, string("title", 8192), string("type", 128), digest, content)
}

private fun JsonObject.canvasString(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
private fun JsonObject.canvasVersion(key: String): Long? {
    val value = get(key)?.takeUnless(JsonElement::isJsonNull) ?: return null
    require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber)
    return value.asDouble.also { require(it.isFinite() && it in 0.0..9007199254740991.0 && it % 1.0 == 0.0) }.toLong()
}
