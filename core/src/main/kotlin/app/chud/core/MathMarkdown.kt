package app.chud.core

import org.commonmark.node.CustomBlock
import org.commonmark.node.CustomNode
import org.commonmark.parser.SourceLine
import org.commonmark.parser.beta.InlineContentParser
import org.commonmark.parser.beta.InlineContentParserFactory
import org.commonmark.parser.beta.ParsedInline
import org.commonmark.parser.block.*

data class MathFormula(val latex: String, val display: Boolean)
class InlineMath(val formula: MathFormula, val source: String) : CustomNode()

class DisplayMath : CustomBlock() {
    internal val raw = StringBuilder()
    internal val body = StringBuilder()
    internal var closed = false
    val source: String get() = raw.toString()
    val formula: MathFormula? get() = if (closed) MathFormula(body.toString(), true) else null
}

/** Delimiters only: no rewriting of source text and no execution of TeX commands. */
object MathInlineParser : InlineContentParserFactory {
    override fun getTriggerCharacters() = setOf('$', '\\')
    override fun create() = InlineContentParser { state ->
        val scanner = state.scanner()
        val start = scanner.position()
        val open = when {
            scanner.next("\\(") -> "\\("
            scanner.next("\\[") -> "\\["
            scanner.next("$$") -> "$$"
            scanner.next('$') -> "$"
            else -> return@InlineContentParser ParsedInline.none()
        }
        val close = when (open) { "\\(" -> "\\)"; "\\[" -> "\\]"; else -> open }
        if (scanner.peek() == '$' || open == "$" && (scanner.peek().isWhitespace() || !scanner.hasNext()))
            return@InlineContentParser ParsedInline.none()
        val body = scanner.position()
        var previous = '\u0000'
        var length = 0
        var braces = 0
        while (scanner.hasNext() && length <= 65_536) {
            val end = scanner.position()
            if (scanner.next(close)) {
                if (open == "$" && (previous.isWhitespace() || scanner.peek().isDigit())) return@InlineContentParser ParsedInline.none()
                val latex = scanner.getSource(body, end).content
                if (latex.isBlank()) return@InlineContentParser ParsedInline.none()
                return@InlineContentParser ParsedInline.of(
                    InlineMath(MathFormula(latex, open == "$$" || open == "\\["), scanner.getSource(start, scanner.position()).content),
                    scanner.position(),
                )
            }
            previous = scanner.peek()
            if (open == "$" && (previous == '\n' || previous == '\r')) return@InlineContentParser ParsedInline.none()
            if (open == "$" && previous == '`' && braces == 0) return@InlineContentParser ParsedInline.none()
            if (previous == '{') braces++
            if (previous == '}') braces--
            scanner.next()
            length++
            if (previous == '\\' && scanner.hasNext()) { previous = scanner.peek(); scanner.next(); length++ }
        }
        ParsedInline.none()
    }
}

object MathBlockParserFactory : AbstractBlockParserFactory() {
    override fun tryStart(state: ParserState, matchedBlockParser: MatchedBlockParser): BlockStart? {
        if (state.indent >= 4) return BlockStart.none()
        val text = state.line.content.toString().substring(state.nextNonSpaceIndex)
        val open = when { text.startsWith("\\[") -> "\\["; text.startsWith("$$") && !text.startsWith("$$$") -> "$$"; else -> return BlockStart.none() }
        val close = if (open == "\\[") "\\]" else "$$"
        val end = mathClose(text, close, open.length)
        if (end >= 0 && text.substring(end + close.length).isNotBlank()) return BlockStart.none()
        return BlockStart.of(MathBlockParser(open, close)).atIndex(state.nextNonSpaceIndex)
    }
}

private class MathBlockParser(private val open: String, private val close: String) : AbstractBlockParser() {
    private val math = DisplayMath()
    private var first = true
    override fun getBlock() = math
    override fun tryContinue(state: ParserState): BlockContinue? =
        if (math.closed) BlockContinue.none() else BlockContinue.atIndex(state.index)
    override fun addLine(line: SourceLine) {
        val text = line.content.toString()
        if (!first) math.raw.append('\n')
        math.raw.append(text)
        val value = if (first) text.removePrefix(open) else text
        if (!first) math.body.append('\n')
        first = false
        val end = mathClose(value, close, 0)
        if (end >= 0 && value.substring(end + close.length).isBlank()) {
            math.body.append(value.substring(0, end))
            math.closed = true
        } else math.body.append(value)
    }
}

private fun mathClose(text: String, close: String, from: Int): Int {
    var i = from
    while (i < text.length) {
        if (text.startsWith(close, i)) return i
        i += if (text[i] == '\\' && i + 1 < text.length) 2 else 1
    }
    return -1
}
