package app.chud.core.provider

import com.google.gson.JsonObject

/** The editable document is separate from the Markdown body saved in its original reply. */
@ConsistentCopyVisibility
data class WritingBlockRecord internal constructor(
    val key: String,
    val id: String?,
    val index: Long,
    val content: String,
    val title: String?,
    val variant: String?,
    val subject: String?,
    val recipient: String?,
    val cc: String?,
    val bcc: String?,
    val libraryFileId: String?,
    /** Page-managed documents have a different persistence contract. */
    val pageLinked: Boolean,
    /** Missing and explicit null have different stream-merge meanings. */
    internal val presentFields: Set<String>,
)

enum class WritingBlockAvailability { ABSENT, AVAILABLE, UNAVAILABLE }

@ConsistentCopyVisibility
data class WritingBlockCatalogue internal constructor(
    val availability: WritingBlockAvailability,
    val records: Map<String, WritingBlockRecord>,
) {
    companion object {
        val Empty = WritingBlockCatalogue(WritingBlockAvailability.ABSENT, emptyMap())
        val Unavailable = WritingBlockCatalogue(WritingBlockAvailability.UNAVAILABLE, emptyMap())
    }
}

private val writingTextFields = listOf("id", "variant", "title", "subject", "recipient", "cc", "bcc", "library_file_id")
private const val SAFE_INTEGER = 9007199254740991.0

/** Admit the consumed record fields together. Arbitrary metadata remains in the provider context. */
internal fun JsonObject.writingBlockCatalogue(): WritingBlockCatalogue {
    val value = get("writing_blocks")?.takeUnless { it.isJsonNull } ?: return WritingBlockCatalogue.Empty
    if (!value.isJsonObject) return WritingBlockCatalogue.Unavailable
    val result = linkedMapOf<String, WritingBlockRecord>()
    for ((key, element) in value.asJsonObject.entrySet()) {
        if (!element.isJsonObject) return WritingBlockCatalogue.Unavailable
        val source = element.asJsonObject
        val content = source.get("content")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?: return WritingBlockCatalogue.Unavailable
        val ordinal = source.get("index")?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
            ?: return WritingBlockCatalogue.Unavailable
        val index = try {
            when {
                ordinal.isNumber -> ordinal.asDouble
                ordinal.isString && ordinal.asString.isNotEmpty() && ordinal.asString.all { it in '0'..'9' } -> ordinal.asString.toDouble()
                else -> null
            }?.takeIf { it.isFinite() && kotlin.math.abs(it) <= SAFE_INTEGER && it % 1.0 == 0.0 }?.toLong()
        } catch (_: NumberFormatException) { null }
        if (index == null) return WritingBlockCatalogue.Unavailable
        val fields = linkedMapOf<String, String?>()
        for (field in writingTextFields) {
            val raw = source.get(field)?.takeUnless { it.isJsonNull }
            if (raw != null && (!raw.isJsonPrimitive || !raw.asJsonPrimitive.isString)) return WritingBlockCatalogue.Unavailable
            fields[field] = raw?.asString
        }
        val metadata = source.get("metadata")?.takeUnless { it.isJsonNull }
        if (metadata != null && !metadata.isJsonObject) return WritingBlockCatalogue.Unavailable
        val present = (writingTextFields + "page_id").filterTo(mutableSetOf(), source::has)
        val headers = listOf("subject", "recipient", "cc", "bcc")
        for (field in headers) if (metadata?.asJsonObject?.has(field) == true) {
            val raw = metadata.asJsonObject.get(field)
            if (!raw.isJsonNull && (!raw.isJsonPrimitive || !raw.asJsonPrimitive.isString)) return WritingBlockCatalogue.Unavailable
            fields[field] = raw.takeUnless { it.isJsonNull }?.asString
            present += field
        }
        metadata?.asJsonObject?.get("contacts")?.takeIf { it.isJsonObject }?.asJsonObject?.let { contacts ->
            for (field in listOf("recipient", "cc", "bcc")) {
                fields[field] = contacts.get(field)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { entry ->
                    entry.takeIf { it.isJsonObject }?.asJsonObject?.get("email")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                }?.joinToString(", ").orEmpty()
                present += field
            }
        }
        result[key] = WritingBlockRecord(key, fields["id"], index, content, fields["title"], fields["variant"], fields["subject"],
            fields["recipient"], fields["cc"], fields["bcc"], fields["library_file_id"],
            source.get("page_id")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.isNotEmpty() } == true,
            present)
    }
    return if (result.isEmpty()) WritingBlockCatalogue.Empty else WritingBlockCatalogue(WritingBlockAvailability.AVAILABLE, result)
}

@ConsistentCopyVisibility
data class WritingBlockPatch internal constructor(val message: String, val catalogue: WritingBlockCatalogue)

fun ProviderResponse.writingBlockPatch(): WritingBlockPatch? {
    val patch = payload.get("patch")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    if (patch.get("type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString != "writing_blocks_metadata_patch") return null
    val message = patch.get("message_id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() } ?: return null
    val catalogue = patch.writingBlockCatalogue().takeIf { it.availability == WritingBlockAvailability.AVAILABLE } ?: return null
    return WritingBlockPatch(message, catalogue)
}

/** Existing saved fields win over stream hints, including explicit null. Full snapshots replace this state. */
internal fun WritingBlockRecord.preserveOver(incoming: WritingBlockRecord): WritingBlockRecord {
    fun field(name: String, current: String?, update: String?) = if (name in presentFields) current else update
    return copy(id = field("id", id, incoming.id), title = field("title", title, incoming.title),
        variant = field("variant", variant, incoming.variant), subject = field("subject", subject, incoming.subject),
        recipient = field("recipient", recipient, incoming.recipient), cc = field("cc", cc, incoming.cc), bcc = field("bcc", bcc, incoming.bcc),
        libraryFileId = field("library_file_id", libraryFileId, incoming.libraryFileId),
        pageLinked = if ("page_id" in presentFields) pageLinked else incoming.pageLinked, presentFields = presentFields + incoming.presentFields)
}
