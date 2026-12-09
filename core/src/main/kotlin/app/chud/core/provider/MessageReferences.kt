package app.chud.core.provider

import app.chud.core.CitationAnchor
import app.chud.core.CitationSource
import app.chud.core.ConversationBlock
import app.chud.core.MessageReference
import com.google.gson.JsonElement
import com.google.gson.JsonObject

internal fun JsonObject.messageReferences(): List<MessageReference> {
    val raw = get("content_references")?.takeUnless(JsonElement::isJsonNull) ?: return emptyList()
    return (if (raw.isJsonArray) raw.asJsonArray.toList() else listOf(raw)).map { entry ->
        val value = entry.objectValue()
        val kind = value?.string("type")?.takeIf { raw.isJsonArray }
        val sources = if (!raw.isJsonArray) emptyList() else when (kind) {
            "webpage", "webpage_extended" -> listOfNotNull(value)
            "grouped_webpages", "grouped_webpages_v2", "grouped_webpages_model_predicted_fallback" ->
                value?.array("items")?.toList().orEmpty().ifEmpty { value?.array("fallback_items")?.toList().orEmpty() }.mapNotNull { it.objectValue() }
            "sources_footnote" -> value?.array("sources")?.mapNotNull { it.objectValue() }.orEmpty()
            "url" -> listOfNotNull(value?.get("item")?.objectValue())
            else -> emptyList()
        }.flatMap { source ->
            listOf(source.citationSource(false)) + source.array("supporting_websites")?.mapNotNull { it.objectValue()?.citationSource(true) }.orEmpty()
        }
        MessageReference(kind, value?.referenceIndex("start_idx"), value?.referenceIndex("end_idx"),
            value?.string("matched_text"), sources, entry.toString())
    }
}

private fun JsonElement.objectValue(): JsonObject? = takeIf(JsonElement::isJsonObject)?.asJsonObject
private fun JsonObject.referenceIndex(key: String): Int? {
    val value = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber } ?: return null
    return runCatching { value.asBigDecimal.intValueExact() }.getOrNull()?.takeIf { it >= 0 }
}
private fun JsonObject.citationSource(supporting: Boolean) = CitationSource(
    string("title"), string("attribution"), string("url"), string("snippet"), supporting,
)

/** The first-party text content is its string parts joined without a separator. */
internal fun List<ConversationBlock>.withCitations(references: List<MessageReference>, readableWidget: Boolean = false): List<ConversationBlock> {
    if (references.isEmpty()) return this
    // Object-shaped text and multimodal parts have no qualified indexing contract here.
    if (any { it.kind != "text" || it.displayText == null || !readableWidget && !it.originalPayload.startsWith('"') }) return this
    val text = joinToString("") { it.displayText.orEmpty() }
    val pointCount = text.codePointCount(0, text.length)
    val candidates = references.mapIndexedNotNull { index, reference ->
        val start = reference.start ?: return@mapIndexedNotNull null
        val end = reference.end ?: return@mapIndexedNotNull null
        val marker = reference.matchedText ?: return@mapIndexedNotNull null
        if (!reference.isWebCitation || start >= end || end > pointCount || marker.length > 4096 ||
            !marker.startsWith('\uE200') || !marker.endsWith('\uE201') || marker.length < 3 ||
            marker.dropLast(1).contains('\uE201') || marker.any { it == '\n' || it == '\r' }) return@mapIndexedNotNull null
        val left = text.offsetByCodePoints(0, start)
        val right = text.offsetByCodePoints(left, end - start)
        if (text.substring(left, right) != marker) return@mapIndexedNotNull null
        CitationAnchor(left, right, index, marker)
    }.sortedBy { it.start }
    // Conflicting/overlapping receipts cannot silently select a destination.
    val qualified = candidates.filterIndexed { i, anchor ->
        (i == 0 || candidates[i - 1].end <= anchor.start) &&
            (i == candidates.lastIndex || candidates[i + 1].start >= anchor.end)
    }
    var offset = 0
    return map { block ->
        val start = offset
        offset += block.displayText.orEmpty().length
        block.copy(citations = qualified.filter { it.start >= start && it.end <= offset }
            .map { it.copy(start = it.start - start, end = it.end - start) })
    }
}
