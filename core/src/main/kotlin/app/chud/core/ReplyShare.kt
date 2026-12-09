package app.chud.core

import com.google.gson.JsonParser
import java.net.URI

enum class ReplyShareKind { REPLY, CONVERSATION }
enum class ShareAudience { PUBLIC, WORKSPACE }
data class SharedReplyMessage(val node: String, val message: String, val snapshot: String) {
    init { require(listOf(node, message).all { it.isNotBlank() && it.length <= 256 }); require(snapshot.length in 1..1_000_000) }
    fun sameContent(value: String): Boolean = runCatching { JsonParser.parseString(snapshot) == JsonParser.parseString(value) }.getOrDefault(false)
}
data class ReplyShareTarget(val source: BranchTarget, val messages: List<SharedReplyMessage>, val conversationPrefix: BranchPrefix, val title: String? = null) {
    init {
        require(messages.isNotEmpty() && messages.size <= 1024 && messages.map { it.message }.distinct().size == messages.size)
        require(messages.last().node == source.reply.node && messages.last().message == source.reply.message)
    }
}
data class ReplyShareLink(val id: String, val url: String, val kind: ReplyShareKind, val audience: ShareAudience) {
    init {
        require(validSharePostId(id) && (kind != ReplyShareKind.CONVERSATION || id.matches(Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}"))))
        val uri = URI(url)
        val path = if (kind == ReplyShareKind.REPLY) "/s/$id" else "/share/${if (audience == ShareAudience.WORKSPACE) "e/" else ""}$id"
        require(uri.scheme == "https" && uri.rawAuthority == "chatgpt.com" && uri.rawPath == path && uri.rawQuery == null && uri.rawFragment == null)
    }
}
fun validSharePostId(id: String) = id.matches(Regex("[A-Za-z0-9_-]{1,128}")) && !id.startsWith("cx_")

/** Content proof for a public snapshot excludes private attachment/reference metadata. */
fun sharedBodyPrefix(messages: List<ConversationMessage>, absentAuthorNameAsNull: Boolean = false): BranchPrefix? {
    val visible = messages.filterNot { it.isHidden }
    if (visible.isEmpty() || visible.any { it.shareSnapshot == null }) return null
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    fun sorted(value: com.google.gson.JsonElement): com.google.gson.JsonElement = when {
        value.isJsonObject -> com.google.gson.JsonObject().apply { value.asJsonObject.keySet().sorted().forEach { add(it, sorted(value.asJsonObject.get(it))) } }
        value.isJsonArray -> com.google.gson.JsonArray().apply { value.asJsonArray.forEach { add(sorted(it)) } }
        value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> com.google.gson.JsonPrimitive(value.asBigDecimal.stripTrailingZeros())
        else -> value
    }
    var previous = "share-body-v1"
    visible.forEach { message ->
        val projection = JsonParser.parseString(requireNotNull(message.shareSnapshot)).asJsonObject
        if (absentAuthorNameAsNull) projection.get("author")?.takeIf { it.isJsonObject }?.asJsonObject?.let { author ->
            if (!author.has("name")) author.add("name", com.google.gson.JsonNull.INSTANCE)
        }
        val body = sorted(projection).toString()
        previous = digest.digest((previous + "\u0000" + body).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    return BranchPrefix(previous, visible.size)
}

data class ReplyShareReceipt(val id: String, val kind: ReplyShareKind) {
    init {
        require(validSharePostId(id))
        require(kind != ReplyShareKind.CONVERSATION || id.matches(Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")))
    }
    fun link(audience: ShareAudience): ReplyShareLink = ReplyShareLink(id,
        if (kind == ReplyShareKind.REPLY) "https://chatgpt.com/s/$id" else "https://chatgpt.com/share/${if (audience == ShareAudience.WORKSPACE) "e/" else ""}$id",kind,audience)
}
