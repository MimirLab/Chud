package app.chud.core.provider

import app.chud.core.*
import java.security.MessageDigest

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

/** Fresh file checks bind the original part and its saved overrides, not a second Markdown parser. */
fun writingSourceDigest(text: String, catalogue: WritingBlockCatalogue): String {
    if (catalogue.availability == WritingBlockAvailability.ABSENT) return sha256(text)
    require(catalogue.availability == WritingBlockAvailability.AVAILABLE)
    return sha256(buildString {
        append("chud-writing-source-v1\n").append(sha256(text)).append('\n')
        catalogue.records.toSortedMap().forEach { (key, record) ->
            append(sha256(key)).append(':').append(record.index).append(':')
                .append(if (record.id == null) "-" else sha256(record.id)).append(':').append(sha256(record.content)).append('\n')
        }
    })
}

private data class WritingEdit(val start: Int, val end: Int, val text: String, val boundaries: Map<Int, Int>)

/** Resolve once before rendering, source actions and media extraction. Original payloads stay intact. */
internal fun List<ConversationBlock>.withWritingBlocks(catalogue: WritingBlockCatalogue): List<ConversationBlock> {
    val originals = map { block -> if (block.kind == "text") block.displayText?.let(::writingDirectives).orEmpty() else emptyList() }
    val hasDirectives = originals.any { it.isNotEmpty() }
    if (!hasDirectives && catalogue.availability == WritingBlockAvailability.ABSENT) return this
    val appendAt = if (!hasDirectives && catalogue.availability == WritingBlockAvailability.AVAILABLE)
        indexOfLast { it.kind == "text" && it.displayText != null } else -1
    var ordinal = 0
    val projected = mapIndexed { part, block ->
        val original = block.displayText
        if (block.kind != "text" || original == null) return@mapIndexed listOf(block)
        val directives = originals[part]
        val edits = mutableListOf<WritingEdit>()
        for (directive in directives) {
            val index = ordinal++
            // A replacement of an enclosing document already includes its complete nested content.
            if (edits.any { directive.opening in it.start until it.end }) continue
            val record = directive.record(catalogue, index)
            if (record == null && catalogue.availability != WritingBlockAvailability.UNAVAILABLE) continue
            val body = record?.content.orEmpty()
            if (record != null && directive.closing != null && directive.body(original) == body) continue
            val end = directive.sourceEnd()
            val headerEnd = original.indexOf('\n', directive.opening).let { if (it < 0) original.length else it }
            val header = original.substring(directive.opening, headerEnd).trimEnd('\r')
            val prefix = directive.parentPrefix
            val markers = ":".repeat(maxOf(directive.markerLength, delimiterLength(body)))
            val value = markers + header.drop(directive.markerLength) + "\n" +
                body.split('\n').joinToString("\n") { prefix + it } + "\n" + prefix + markers
            edits += WritingEdit(directive.opening, end, value, mapOf(0 to value.lastIndexOf('\n') + 1))
        }
        val resolved = projectWritingBlock(block, original, edits, catalogue, originals.take(part).sumOf { it.size })
        if (part == appendAt) listOf(resolved, appendedWritingBlock(catalogue, original)) else listOf(resolved)
    }.flatten()
    return when {
        !hasDirectives && catalogue.availability == WritingBlockAvailability.UNAVAILABLE -> projected + ConversationBlock("writing_unavailable", "null")
        !hasDirectives && catalogue.availability == WritingBlockAvailability.AVAILABLE && appendAt < 0 ->
            projected + appendedWritingBlock(catalogue, "")
        else -> projected
    }
}

/** A separate Markdown root keeps an unfinished ordinary reply leaf out of appended documents. */
private fun appendedWritingBlock(catalogue: WritingBlockCatalogue, source: String): ConversationBlock {
    val boundaries = linkedMapOf<Int, Int>()
    val text = buildString {
        catalogue.records.values.sortedWith(compareBy<WritingBlockRecord> { it.index }.thenBy { it.key }).forEachIndexed { index, record ->
            if (index > 0) append("\n\n")
            val start = length
            val delimiter = ":".repeat(delimiterLength(record.content))
            append(delimiter).append("writing{id=\"").append(escapeAttribute(record.key)).append("\"}\n")
            append(record.content).append('\n')
            boundaries[start] = length
            append(delimiter)
        }
    }
    return projectWritingBlock(ConversationBlock("text", "null", ""), "", listOf(WritingEdit(0, 0, text, boundaries)), catalogue, 0)
        .copy(sourceDigest = writingSourceDigest(source, catalogue))
}

private fun projectWritingBlock(block: ConversationBlock, original: String, edits: List<WritingEdit>,
                                catalogue: WritingBlockCatalogue, ordinalBase: Int): ConversationBlock {
    val boundaries = linkedMapOf<Int, Int>()
    var shift = 0
    for (edit in edits) {
        edit.boundaries.forEach { (start, end) -> boundaries[edit.start + shift + start] = edit.start + shift + end }
        shift += edit.text.length - (edit.end - edit.start)
    }
    val text = StringBuilder(original).apply { edits.asReversed().forEach { replace(it.start, it.end, it.text) } }.toString()
    val anchors = block.citations.mapNotNull { anchor ->
        if (edits.any { it.start < anchor.end && it.end > anchor.start }) null else {
            val offset = edits.filter { it.end <= anchor.start }.sumOf { it.text.length - (it.end - it.start) }
            anchor.copy(start = anchor.start + offset, end = anchor.end + offset)
        }
    }
    val documents = writingDirectives(text, boundaries).mapIndexed { local, directive ->
        val index = ordinalBase + local
        val record = directive.record(catalogue, index)
        val content = if (catalogue.availability == WritingBlockAvailability.UNAVAILABLE) null else record?.content ?: directive.body(text)
        val variant = record?.variant ?: directive.attributes["variant"]
        val email = if (variant != "email" || catalogue.availability == WritingBlockAvailability.UNAVAILABLE) null else {
            fun field(name: String, value: String?) = if (record != null && name in record.presentFields) value else directive.attributes[name]
            if (record == null) directive.emailHeaders() else WritingEmailHeaders(field("subject", record.subject), field("recipient", record.recipient),
                field("cc", record.cc), field("bcc", record.bcc))
        }
        WritingDocument(record?.key ?: directive.attributes["id"], index, record?.title ?: record?.subject ?: directive.attributes["title"],
            variant, content, directive.opening, directive.bodyStart(text), directive.bodyEnd(text),
            directive.closing != null, record?.libraryFileId, directive.opening in boundaries, record?.pageLinked == true, email,
            variant != "email" || !directive.malformedAttributes && "metadata" !in directive.attributes)
    }
    return block.copy(displayText = text, citations = anchors, documents = documents,
        sourceDigest = if (catalogue.availability == WritingBlockAvailability.UNAVAILABLE) null else writingSourceDigest(original, catalogue))
}

private fun WritingDirective.record(catalogue: WritingBlockCatalogue, index: Int): WritingBlockRecord? =
    attributes["id"]?.let { catalogue.records[it] } ?: if (malformedAttributes && "id" !in attributes)
        catalogue.records.values.singleOrNull { it.index == index.toLong() } else null

private fun delimiterLength(text: String): Int = maxOf(3, text.lineSequence().map { it.trim().takeWhile { c -> c == ':' }.length }.maxOrNull()?.plus(1) ?: 3)
private fun escapeAttribute(value: String): String = value.replace("&", "&amp;").replace("\\", "\\\\").replace("\"", "\\\"")
    .replace("\n", "&#10;").replace("\r", "&#13;")

internal data class WritingPresentation(val blocks: List<ConversationBlock>, val files: List<ConversationFile>)

internal fun List<ConversationBlock>.presentWriting(catalogue: WritingBlockCatalogue): WritingPresentation {
    val files = mutableListOf<ConversationFile>()
    val projected = withWritingBlocks(catalogue).map { block ->
        if (block.kind != "text" || block.displayText == null || catalogue.availability == WritingBlockAvailability.UNAVAILABLE) block else {
            val media = markdownMedia(block.displayText, block.sourceDigest, block.documents)
            files += media.files
            block.copy(markdownImages = media.images)
        }
    }
    return WritingPresentation(projected, files.distinctBy { it.href })
}

/** Patches may revise an observed visible source, but cannot invent a message or an acceptance receipt. */
fun List<ConversationMessage>.withWritingPatches(patches: List<WritingBlockPatch>): List<ConversationMessage> {
    val byMessage = patches.groupBy { it.message }
    return map { message ->
        val updates = byMessage[message.sourceMessageId]
        val source = message.writingSourceBlocks
        if (updates == null || source == null || message.authorRole != "assistant" || message.isHidden || message.isOptimistic) message else {
            val records = message.writingBlocks.records.toMutableMap()
            for (patch in updates) for ((key, incoming) in patch.catalogue.records) records[key] = records[key]?.preserveOver(incoming) ?: incoming
            val catalogue = WritingBlockCatalogue(WritingBlockAvailability.AVAILABLE, records)
            if (catalogue == message.writingBlocks) message else {
                val presentation = source.presentWriting(catalogue)
                message.copy(blocks = presentation.blocks, files = presentation.files, writingBlocks = catalogue)
            }
        }
    }
}
