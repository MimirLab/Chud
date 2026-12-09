package app.chud.core

import org.commonmark.node.*
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import org.commonmark.parser.block.*

/** A Markdown container, never HTML or an executable provider widget. */
class WritingDirective internal constructor(
    val name: String,
    val attributes: Map<String, String>,
    val malformedAttributes: Boolean,
    val opening: Int,
    val markerLength: Int,
    internal val headerStart: Int,
    internal val parentOffset: Int,
    internal val headerEnd: Int,
    internal val parentPrefix: String,
    internal val parentPadding: Int,
) : CustomBlock() {
    var closing: Int? = null
        internal set
    var closingEnd: Int? = null
        internal set
    internal val bodyLines = mutableListOf<WritingBodyLine>()
}

internal data class WritingBodyLine(val lineStart: Int, val start: Int, val end: Int, val padding: Int)

/** Exact boundaries belong only to locally projected saved bodies, never arbitrary Markdown. */
class WritingBlockParserFactory(private val boundaries: Map<Int, Int> = emptyMap()) : AbstractBlockParserFactory() {
    override fun tryStart(state: ParserState, matchedBlockParser: MatchedBlockParser): BlockStart? {
        if (state.indent >= 4) return BlockStart.none()
        val line = state.line
        val text = line.content.toString().substring(state.nextNonSpaceIndex).trimEnd(' ', '\t')
        var markers = 0
        while (markers < text.length && text[markers] == ':') markers++
        if (markers < 3) return BlockStart.none()
        val name = listOf("writing", "contextList").firstOrNull { text.startsWith(it, markers) } ?: return BlockStart.none()
        val suffix = text.substring(markers + name.length)
        val incomplete = suffix.startsWith('{') && !suffix.endsWith('}')
        val raw = if (suffix.isEmpty()) "" else if (suffix.startsWith('{')) suffix.substring(1, if (incomplete) suffix.length else suffix.length - 1)
            else return BlockStart.none()
        val parsed = writingAttributes(raw)
        val parentPadding = (state.column - physicalColumn(line.content, state.index)).coerceIn(0, 3)
        val block = WritingDirective(name, parsed.first, parsed.second || incomplete,
            line.sourceSpan.inputIndex + state.nextNonSpaceIndex, markers, line.sourceSpan.inputIndex,
            line.sourceSpan.inputIndex + state.index, line.sourceSpan.inputIndex + line.content.length,
            line.content.toString().substring(0, state.index).map { if (it == '>' || it == '\t') it else ' ' }.joinToString("") + " ".repeat(parentPadding), parentPadding)
        return BlockStart.of(WritingParser(block, boundaries[block.opening])).atIndex(line.content.length)
    }
}

private class WritingParser(private val directive: WritingDirective, private val boundary: Int?) : AbstractBlockParser() {
    override fun getBlock() = directive
    override fun isContainer() = true
    override fun canContain(childBlock: Block) = true
    override fun tryContinue(state: ParserState): BlockContinue? {
        val active = state.activeBlockParser.block
        val closest = generateSequence(active) { it.parent }.filterIsInstance<WritingDirective>().firstOrNull()
        val literal = active is FencedCodeBlock || active is IndentedCodeBlock || active is HtmlBlock || active is DisplayMath && !active.closed
        val remaining = state.line.content.toString().substring(state.nextNonSpaceIndex).trimEnd()
        val atBoundary = boundary != null && state.line.sourceSpan.inputIndex == boundary
        if (atBoundary || boundary == null && !literal && state.indent < 4 && (closest === directive || closest != null && closest.markerLength < directive.markerLength) &&
            remaining.length == directive.markerLength && remaining.all { it == ':' }) {
            directive.closing = state.line.sourceSpan.inputIndex + state.nextNonSpaceIndex
            directive.closingEnd = state.line.sourceSpan.inputIndex + state.line.content.length
            return BlockContinue.finished()
        }
        // The parent parser has already consumed its quote/list prefix. Preserve a partly
        // consumed tab's remaining columns rather than reimplementing Markdown indentation.
        val physicalColumn = physicalColumn(state.line.content, state.index)
        var start = state.index
        val padding = if (state.line.content.getOrNull(start) == '\t' && state.column > physicalColumn) {
            start++
            physicalColumn + 4 - physicalColumn % 4 - state.column
        } else 0
        directive.bodyLines += WritingBodyLine(state.line.sourceSpan.inputIndex,
            state.line.sourceSpan.inputIndex + start, state.line.sourceSpan.inputIndex + state.line.content.length, padding)
        return BlockContinue.atColumn(state.column)
    }
}

private fun physicalColumn(line: CharSequence, end: Int): Int {
    var column = 0
    for (index in 0 until end) column += if (line[index] == '\t') 4 - column % 4 else 1
    return column
}

/** One forward pass, including malformed and escape-heavy provider headers. */
private fun writingAttributes(raw: String): Pair<Map<String, String>, Boolean> {
    val result = linkedMapOf<String, String>()
    var index = 0
    fun space() { while (index < raw.length && raw[index].isWhitespace()) index++ }
    fun letter(value: Char) = value in 'a'..'z' || value in 'A'..'Z' || value == '_'
    while (index < raw.length) {
        space()
        if (index == raw.length) break
        if (!letter(raw[index])) return result to true
        val start = index++
        while (index < raw.length && (letter(raw[index]) || raw[index] in '0'..'9' || raw[index] in ":-")) index++
        val name = raw.substring(start, index)
        space()
        if (index == raw.length || raw[index++] != '=') return result to true
        space()
        if (index == raw.length) return result to true
        val quote = raw[index].takeIf { it in "\"'" }
        val value = StringBuilder()
        if (quote != null) {
            index++
            while (index < raw.length && raw[index] != quote) {
                val character = raw[index++]
                if (character == '\\' && index < raw.length && raw[index] in "\\\"'") value.append(raw[index++]) else value.append(character)
            }
            if (index == raw.length) return result to true
            index++
        } else {
            while (index < raw.length && !raw[index].isWhitespace() && raw[index] !in "}\",'") value.append(raw[index++])
            if (value.isEmpty()) return result to true
        }
        result.putIfAbsent(name, value.toString().replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&#10;", "\n").replace("&#13;", "\r").replace("&amp;", "&"))
        if (index < raw.length && !raw[index].isWhitespace()) return result to true
    }
    return result to false
}

private fun writingParser(boundaries: Map<Int, Int>) = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
    .customBlockParserFactory(MathBlockParserFactory).customBlockParserFactory(WritingBlockParserFactory(boundaries)).build()
private val writingParser = writingParser(emptyMap())

/** Source positions are UTF-16, matching CommonMark and Android selection offsets. */
fun writingDirectives(text: String, boundaries: Map<Int, Int> = emptyMap()): List<WritingDirective> {
    return markdownDirectives(text, boundaries).filter { it.name == "writing" }
}

private fun markdownDirectives(text: String, boundaries: Map<Int, Int>): List<WritingDirective> {
    if (!text.contains(":::")) return emptyList()
    val result = mutableListOf<WritingDirective>()
    (if (boundaries.isEmpty()) writingParser else writingParser(boundaries)).parse(text).accept(object : AbstractVisitor() {
        override fun visit(customBlock: CustomBlock) {
            if (customBlock is WritingDirective) result += customBlock
            super.visit(customBlock)
        }
    })
    return result
}

/** Copy readable Markdown, without leaking the document container's protocol attributes. */
fun writingMarkdownForCopy(text: String, boundaries: Map<Int, Int> = emptyMap(), documents: List<WritingDocument> = emptyList()): String =
    applyMarkdownReplacements(text, writingMarkupCuts(text, boundaries, documents))

internal data class MarkdownReplacement(val start: Int, val end: Int, val replacement: String = "")
internal fun applyMarkdownReplacements(text: String, cuts: List<MarkdownReplacement>): String = StringBuilder(text).apply {
    cuts.sortedByDescending { it.start }.forEach { replace(it.start, it.end, it.replacement) }
}.toString()

internal fun writingMarkupCuts(text: String, boundaries: Map<Int, Int>, documents: List<WritingDocument> = emptyList()): List<MarkdownReplacement> =
    markdownDirectives(text, boundaries).flatMap { directive ->
        buildList {
            val first = directive.bodyLines.firstOrNull()
            val document = documents.firstOrNull { it.opening == directive.opening }
            val email = if (document == null) directive.emailHeaders() else document.emailHeaders
            val headers = email?.text()?.takeIf { it.isNotEmpty() }?.let {
                it.lineSequence().joinToString("\n" + directive.parentPrefix) +
                    if (first == null) "\n" else "\n" + directive.parentPrefix + "\n" + directive.parentPrefix
            }.orEmpty()
            add(if (first == null) MarkdownReplacement(if (headers.isEmpty()) directive.headerStart else directive.parentOffset,
                directive.bodyStart(text), headers)
                else MarkdownReplacement(directive.parentOffset, first.start, headers + " ".repeat(directive.parentPadding + first.padding)))
            val closing = directive.closing
            val end = directive.closingEnd
            if (closing != null && end != null) {
                var through = end
                if (text.getOrNull(through) == '\r') through++
                if (text.getOrNull(through) == '\n') through++
                add(MarkdownReplacement(directive.bodyEnd(text), through))
            }
        }
    }

data class WritingDocument(
    val key: String?,
    val index: Int,
    val title: String?,
    val variant: String?,
    val content: String?,
    val opening: Int,
    val bodyStart: Int,
    val bodyEnd: Int,
    val closed: Boolean,
    val libraryFileId: String?,
    val bounded: Boolean = false,
    val pageLinked: Boolean = false,
    val emailHeaders: WritingEmailHeaders? = null,
    val firstSaveReady: Boolean = true,
)

/** Only consumed draft headers; contacts, sender accounts and provider actions are not archived here. */
data class WritingEmailHeaders(val subject: String?, val recipient: String?, val cc: String?, val bcc: String?) {
    fun text(): String = listOf("To" to recipient, "Cc" to cc, "Bcc" to bcc, "Subject" to subject)
        .filter { !it.second.isNullOrEmpty() }.joinToString("\n") { "${it.first}: ${it.second}" }
    fun withBody(body: String): String = text().let { if (it.isEmpty()) body else it + "\n\n" + body }
}

internal fun WritingDirective.emailHeaders(): WritingEmailHeaders? = if (malformedAttributes || attributes["variant"] != "email") null
    else WritingEmailHeaders(attributes["subject"], attributes["recipient"], attributes["cc"], attributes["bcc"])

fun List<WritingDocument>.writingBoundaries(): Map<Int, Int> = filter { it.bounded && it.closed }.associate { it.opening to it.bodyEnd }

internal fun WritingDirective.bodyStart(text: String): Int = text.indexOf('\n', opening).let { if (it < 0) text.length else it + 1 }
internal fun WritingDirective.sourceEnd(): Int = closingEnd ?: bodyLines.lastOrNull()?.end ?: headerEnd
internal fun WritingDirective.bodyEnd(text: String): Int = closing?.let { text.lastIndexOf('\n', it - 1) + 1 } ?: run {
    var end = sourceEnd()
    if (text.getOrNull(end) == '\r') end++
    if (text.getOrNull(end) == '\n') end++
    maxOf(bodyStart(text), end)
}

internal fun WritingDirective.body(text: String): String = buildString {
    bodyLines.forEachIndexed { index, line ->
        if (index > 0) append(text, bodyLines[index - 1].end, line.lineStart)
        repeat(line.padding) { append(' ') }
        append(text, line.start, line.end)
    }
}
