package app.chud.core.provider

import com.google.gson.JsonObject
import java.time.Instant

/** These identities are deliberately separate from ordinary conversation graph nodes. */
data class ProviderDotIdentity(val dot: String, val thread: String, val room: String, val owner: String)
data class ProviderDotAttachment(val name: String?, val originalPayload: String)
data class ProviderDotMessage(
    val id: String, val createdAt: Instant, val sender: String, val text: String?,
    val attachments: List<ProviderDotAttachment>, val originalPayload: String,
)
data class ProviderDot(
    val scope: String, val identity: ProviderDotIdentity, val name: String?, val paused: Boolean,
    val messages: List<ProviderDotMessage>, val nextCursor: String?,
    val sendAvailable: Boolean = false,
)

fun ProviderResponse.dot(): ProviderDot {
    fun JsonObject.objectField(name: String) = requireNotNull(get(name)?.takeIf { it.isJsonObject }?.asJsonObject)
    fun JsonObject.id(name: String, maximum: Int = 512): String = requireNotNull(string(name)).also {
        require(it.isNotBlank() && it.length <= maximum && it.none(Char::isISOControl))
    }
    val profile = payload.objectField("profile")
    val record = payload.objectField("record")
    val room = payload.objectField("room")
    val page = payload.objectField("page")
    val dot = profile.id("id", 129).also { require(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}~[A-Za-z0-9][A-Za-z0-9_-]{0,63}").matches(it)) }
    val thread = profile.id("active_root_thread_id", 64).also { require(Regex("[0-9A-Fa-f-]{8,64}").matches(it)) }
    val roomId = record.id("messaging_room_id", 128).also { require(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}").matches(it)) }
    require(record.id("id") == dot)
    room.get("id")?.takeUnless { it.isJsonNull }?.let { require(room.string("id") == roomId) }
    val owner = room.id("creator_account_user_id")
    val paused = requireNotNull(record.boolean("is_paused"))
    val rows = requireNotNull(page.array("items")).also { require(it.size() <= 32) }
    val seen = mutableSetOf<String>()
    val messages = rows.mapNotNull { value ->
        val row = value.asJsonObject
        val id = row.id("id").also { require(seen.add(it)) }
        val created = Instant.parse(row.id("created_at", 128))
        val sender = row.id("account_user_id")
        if (row.get("deleted_at")?.isJsonNull == false) return@mapNotNull null
        val content = row.get("content")?.takeIf { it.isJsonObject }?.asJsonObject
        val text = content?.string("text")?.also { require(it.length <= 512 * 1024) }
        val attachments = content?.array("attachments")?.map { attachment ->
            val objectValue = attachment.takeIf { it.isJsonObject }?.asJsonObject
            ProviderDotAttachment(objectValue?.string("name") ?: objectValue?.string("filename"), attachment.toString())
        }.orEmpty().also { require(it.size <= 128) }
        ProviderDotMessage(id, created, sender, text, attachments, row.toString())
    }.sortedBy { it.createdAt }
    val cursor = page.string("next_cursor")?.takeIf { it.isNotBlank() }?.also { require(it.length <= 4096) }
    return ProviderDot(scope, ProviderDotIdentity(dot, thread, roomId, owner), profile.string("display_name")?.takeIf { it.isNotBlank() }, paused, messages, cursor,
        room.string("type") == "DM" && room.string("app_source") == "chatgpt:messaging" && room.string("aeon_id") == dot)
}
