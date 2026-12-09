package app.chud.core.provider

import app.chud.core.ConversationMessage
import app.chud.core.WritingDocument

/** A readable message binding, not a Library filename or account-wide file authority. */
data class WritingLibraryTarget(
    val conversation: String, val head: String, val node: String, val message: String,
    val key: String, val library: String, val sourceDigest: String,
)

fun ConversationMessage.writingLibraryTarget(conversation: String, head: String, document: WritingDocument): WritingLibraryTarget? {
    if (isHidden || isOptimistic || authorRole != "assistant" || document.content == null) return null
    val key = document.key ?: return null
    val record = writingBlocks.records[key] ?: return null
    val library = record.libraryFileId?.takeIf(libraryReference::matches) ?: return null
    val block = blocks.singleOrNull { document in it.documents } ?: return null
    val digest = block.sourceDigest ?: return null
    return WritingLibraryTarget(conversation, head, id, sourceMessageId, key, library, digest)
}

data class WritingLibraryVersion(val file: String, val number: Long)
interface WritingLibraryText {
    val version: WritingLibraryVersion
    val content: String?
}
data class WritingLibraryObservation(override val version: WritingLibraryVersion, override val content: String?) : WritingLibraryText
data class WritingLibraryPreview(override val version: WritingLibraryVersion, override val content: String?, val truncated: Boolean) : WritingLibraryText
data class WritingLibraryRevision(val version: WritingLibraryVersion, val current: Boolean)
data class WritingLibraryHistory(val items: List<WritingLibraryRevision>, val nextCursor: String?)
/** Historical text is never a current editor observation or a Save base. */
data class WritingLibraryHistorical(val version: WritingLibraryVersion, val content: String)
const val WRITING_PREVIEW_BYTES = 64 * 1024

private val libraryReference = Regex("[A-Za-z0-9_-]{1,192}")

fun ProviderResponse.writingLibraryHistory(target: WritingLibraryTarget, cursor: String?): WritingLibraryHistory {
    require(payload.string("library") == target.library && payload.string("source_digest") == target.sourceDigest)
    val rows = requireNotNull(payload.get("items")).also { require(it.isJsonArray && it.asJsonArray.size() <= 20) }.asJsonArray
    val items = rows.map { value ->
        require(value.isJsonObject)
        val row = value.asJsonObject
        val version = libraryVersion(row.string("file"), row.get("version"))
        WritingLibraryRevision(version, requireNotNull(row.boolean("current")))
    }
    require(items.map { it.version.number }.distinct().size == items.size)
    require(items.count { it.current } <= 1)
    val next = payload.get("cursor")?.takeUnless { it.isJsonNull }?.let {
        require(it.isJsonPrimitive && it.asJsonPrimitive.isString)
        it.asString.also { value -> require(value.isNotEmpty() && value.length <= 4096 && value != cursor) }
    }
    require(next == null || items.isNotEmpty())
    return WritingLibraryHistory(items, next)
}

fun ProviderResponse.writingLibraryHistorical(target: WritingLibraryTarget, selected: WritingLibraryVersion): WritingLibraryHistorical {
    require(payload.boolean("historical") == true && payload.boolean("unchanged") != true)
    val value = writingLibraryText(target, null)
    require(value.version == selected && payload.boolean("preview") != true && payload.boolean("truncated") != true)
    return WritingLibraryHistorical(value.version, requireNotNull(value.content))
}

fun ProviderResponse.writingLibrary(target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryObservation {
    require(payload.boolean("preview") != true && payload.boolean("truncated") != true && payload.boolean("historical") != true)
    return writingLibraryText(target, known)
}

fun ProviderResponse.writingLibraryPreview(target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryPreview {
    require(payload.boolean("preview") == true && payload.boolean("historical") != true)
    val value = writingLibraryText(target, known)
    val truncated = if (value.content == null) {
        require(!payload.has("truncated")); false
    } else requireNotNull(payload.boolean("truncated"))
    require(value.content == null || value.content.toByteArray(Charsets.UTF_8).size <= WRITING_PREVIEW_BYTES)
    return WritingLibraryPreview(value.version, value.content, truncated)
}

private fun ProviderResponse.writingLibraryText(target: WritingLibraryTarget, known: WritingLibraryVersion?): WritingLibraryObservation {
    require(payload.string("library") == target.library && payload.string("source_digest") == target.sourceDigest)
    val version = libraryVersion(payload.string("file"), payload.get("version"))
    val content = payload.get("content")?.takeUnless { it.isJsonNull }?.let {
        require(it.isJsonPrimitive && it.asJsonPrimitive.isString)
        it.asString
    }
    if (payload.boolean("unchanged") == true) require(content == null && known == version)
    else require(content != null)
    return WritingLibraryObservation(version, content)
}

private fun libraryVersion(file: String?, value: com.google.gson.JsonElement?): WritingLibraryVersion {
    val name = requireNotNull(file).also { require(libraryReference.matches(it)) }
    val raw = requireNotNull(value).also { require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber) }
    val number = raw.asDouble.also { require(it.isFinite() && it >= 0 && it <= 9007199254740991.0 && it % 1.0 == 0.0) }.toLong()
    return WritingLibraryVersion(name, number)
}
