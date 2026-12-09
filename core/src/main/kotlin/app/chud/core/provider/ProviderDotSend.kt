package app.chud.core.provider

import java.util.UUID

data class DotMessageTarget(val dot: String, val room: String, val owner: String)
fun ProviderDotIdentity.messageTarget() = DotMessageTarget(dot, room, owner)
data class DotSendIntent(val scope: String, val operation: String, val target: DotMessageTarget, val text: String) {
    init {
        require(scope.matches(Regex("[0-9a-f]{64}")) && UUID.fromString(operation).toString() == operation)
        require(target.dot.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}~[A-Za-z0-9][A-Za-z0-9_-]{0,63}")))
        require(target.room.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")))
        require(target.owner.isNotBlank() && target.owner.length <= 512 && target.owner.none(Char::isISOControl))
        require(text.isNotBlank() && text.length <= 512 * 1024)
    }
}
data class DotSendResult(val message: String? = null, val refused: Boolean = false)

/** A separate room read confirms this exact request, author and plain-text body. */
fun ProviderResponse.dotDelivery(intent: DotSendIntent, receipt: String? = null): String? {
    require(scope == intent.scope)
    val target = requireNotNull(payload.get("target")?.takeIf { it.isJsonObject }?.asJsonObject)
    require(listOf("dot" to intent.target.dot, "room" to intent.target.room, "owner" to intent.target.owner)
        .all { (key,value) -> target.string(key) == value })
    val raw = payload.get("message") ?: error("Missing observation")
    if (raw.isJsonNull) return null
    val message = raw.asJsonObject
    val id = requireNotNull(message.string("id")).also { require(it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl)) }
    require(receipt == null || receipt == id)
    require(message.string("request_id") == intent.operation && message.string("account_user_id") == intent.target.owner)
    require(message.get("deleted_at")?.isJsonNull != false)
    val content = requireNotNull(message.get("content")?.takeIf { it.isJsonObject }?.asJsonObject)
    val attachments = content.get("attachments")
    require(content.string("text") == intent.text && (attachments == null || attachments.isJsonNull || attachments.isJsonArray && attachments.asJsonArray.size() == 0))
    require(message.string("role") in setOf(null, "user") && (message.string("room_id") == null || message.string("room_id") == intent.target.room))
    return id
}
