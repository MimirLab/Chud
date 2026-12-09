package app.chud.core

import org.commonmark.node.CustomNode
import org.commonmark.parser.beta.InlineContentParser
import org.commonmark.parser.beta.InlineContentParserFactory
import org.commonmark.parser.beta.ParsedInline
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

/** Inert tokenization only. The original source span and typed receipt authorize display binding. */
class CitationMarker(val literal: String) : CustomNode()

object CitationMarkerParser : InlineContentParserFactory {
    override fun getTriggerCharacters() = setOf('\uE200')
    override fun create() = InlineContentParser { state ->
        val scanner = state.scanner()
        val start = scanner.position()
        if (!scanner.next('\uE200')) return@InlineContentParser ParsedInline.none()
        var length = 1
        while (scanner.hasNext() && scanner.peek() != '\uE201' && scanner.peek() != '\n' && scanner.peek() != '\r' && length < 4096) {
            scanner.next()
            length++
        }
        if (length == 1 || !scanner.next('\uE201')) return@InlineContentParser ParsedInline.none()
        ParsedInline.of(CitationMarker(scanner.getSource(start, scanner.position()).content), scanner.position())
    }
}

fun CitationMarker.anchor(citations: List<CitationAnchor>): CitationAnchor? {
    val span = sourceSpans.singleOrNull() ?: return null
    if (generateSequence(parent) { it.parent }.any { it is org.commonmark.node.Link || it is org.commonmark.node.Image }) return null
    return citations.singleOrNull { it.start == span.inputIndex && it.end == span.inputIndex + span.length && it.marker == literal }
}

private fun citationCopyParser(boundaries: Map<Int, Int>) = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
    .customBlockParserFactory(WritingBlockParserFactory(boundaries))
    .customBlockParserFactory(MathBlockParserFactory).customInlineContentParserFactory(MathInlineParser)
    .customInlineContentParserFactory(CitationMarkerParser).build()
private val citationCopyParser = citationCopyParser(emptyMap())

/** Keep source Markdown and code, with readable citation labels and explicit original destinations. */
fun ConversationMessage.textWithSources(libraryBodies: Map<String, String> = emptyMap()): String {
    val replacedReferences = mutableSetOf<Int>()
    val retainedReferences = mutableSetOf<Int>()
    val text = blocks.mapNotNull { block ->
        block.displayText?.let { original ->
            val boundaries = block.documents.writingBoundaries()
            if (block.citations.isEmpty() && block.documents.none { it.libraryFileId != null && it.key in libraryBodies })
                return@let writingMarkdownForCopy(original, boundaries, block.documents)
            val anchors = mutableListOf<CitationAnchor>()
            val documents = mutableListOf<MarkdownReplacement>()
            fun visit(node: org.commonmark.node.Node) {
                if (node is WritingDirective) {
                    val document = block.documents.firstOrNull { it.opening == node.opening && it.libraryFileId != null }
                    val current = document?.key?.let(libraryBodies::get)
                    if (current != null) {
                        // Copy each current body independently, without parsing it as part of the
                        // surrounding reply or inheriting that reply's old citation receipts.
                        val plain = writingMarkdownForCopy(current)
                        val body = document.emailHeaders?.withBody(plain) ?: plain
                        documents += MarkdownReplacement(node.parentOffset, node.sourceEnd(),
                            " ".repeat(node.parentPadding) + body.split('\n').joinToString("\n" + node.parentPrefix))
                        return
                    }
                }
                if (node is CitationMarker) node.anchor(block.citations)?.let(anchors::add)
                generateSequence(node.firstChild) { it.next }.forEach(::visit)
            }
            visit((if (boundaries.isEmpty()) citationCopyParser else citationCopyParser(boundaries)).parse(original))
            for (anchor in block.citations) {
                if (documents.any { it.start < anchor.end && it.end > anchor.start }) replacedReferences += anchor.reference
                else retainedReferences += anchor.reference
            }
            // All ranges refer to the same original text; citation shortening must not move a document boundary.
            applyMarkdownReplacements(original, documents + writingMarkupCuts(original, boundaries, block.documents).filterNot { cut ->
                documents.any { it.start < cut.end && it.end > cut.start }
            } + anchors.map { MarkdownReplacement(it.start, it.end, "[${it.reference + 1}]") })
        }
    }.joinToString("\n\n")
    val notes = references.mapIndexedNotNull { index, reference ->
        if (!reference.isWebCitation) return@mapIndexedNotNull null
        if (index in replacedReferences && index !in retainedReferences) return@mapIndexedNotNull null
        val sources = reference.sources.filter { it.destination != null }.distinctBy { it.destination to it.title }.map { source ->
            val label = source.title?.takeIf(String::isNotBlank) ?: source.attribution?.takeIf(String::isNotBlank)
            if (label == null) source.destination!! else "$label — ${source.destination}"
        }
        "[${index + 1}] ${sources.joinToString("; ").ifEmpty { "Source details unavailable" }}"
    }
    return if (notes.isEmpty()) text else text + "\n\nSources\n" + notes.joinToString("\n")
}
