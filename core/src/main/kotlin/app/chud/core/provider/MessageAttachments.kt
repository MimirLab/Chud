package app.chud.core.provider

import app.chud.core.AttachmentReference
import app.chud.core.MessageAttachment
import com.google.gson.JsonElement
import com.google.gson.JsonObject

private val fileIdentity = Regex("[A-Za-z0-9_-]{1,192}")
private val fileMime = Regex("[a-zA-Z0-9][a-zA-Z0-9!#$&^_.+-]{0,62}/[a-zA-Z0-9][a-zA-Z0-9!#$&^_.+-]{0,126}")

internal fun JsonObject.messageAttachments(): List<MessageAttachment> {
    val entries = get("attachments")?.takeUnless(JsonElement::isJsonNull) ?: return emptyList()
    val values = if (entries.isJsonArray) entries.asJsonArray.toList() else listOf(entries)
    return values.map { original ->
        val value = original.takeIf(JsonElement::isJsonObject)?.asJsonObject
        val ids = listOf("id", "file_id").filter { value?.has(it) == true && value.get(it)?.isJsonNull == false }
            .map { value?.string(it) }
        val library = value?.get("library_file_id")?.takeUnless(JsonElement::isJsonNull)
        val libraryId = value?.string("library_file_id")
        val reference = if (entries.isJsonArray && ids.isNotEmpty() && ids.all { it != null && fileIdentity.matches(it) } && ids.distinct().size == 1 &&
            (library == null || libraryId != null && fileIdentity.matches(libraryId))) AttachmentReference(ids.first()!!, libraryId) else null
        val name = value?.string("name")?.takeIf { it.isNotEmpty() && it.length <= 4096 && it.none(Char::isISOControl) }
        val mime = value?.string("mime_type")?.takeIf(fileMime::matches)
        val sizes = listOf("size", "file_size").mapNotNull { key ->
            val number = value?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            runCatching { number?.asBigDecimal?.longValueExact() }.getOrNull()?.takeIf { it in 0..9_007_199_254_740_991L }
        }.distinct()
        MessageAttachment(name, mime, sizes.singleOrNull(), reference, original.toString())
    }
}
