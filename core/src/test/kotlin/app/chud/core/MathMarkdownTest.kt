package app.chud.core

import org.commonmark.node.Node
import org.commonmark.node.Text
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import kotlin.test.*

class MathMarkdownTest {
    private val parser = Parser.builder().customBlockParserFactory(MathBlockParserFactory)
        .customInlineContentParserFactory(MathInlineParser).includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES).build()
    private fun nodes(source: String): List<Node> = buildList {
        fun collect(node: Node) { add(node); generateSequence(node.firstChild) { it.next }.forEach(::collect) }
        collect(parser.parse(source))
    }
    @Test fun inlineDelimitersKeepExactTexAndTheirOriginalPositions() {
        val source = "😀 Before \\(\\frac{1}{2}\\), then \$x^2\$ after."
        val math = nodes(source).filterIsInstance<InlineMath>()
        assertEquals(listOf("\\frac{1}{2}", "x^2"), math.map { it.formula.latex })
        assertTrue(math.none { it.formula.display })
        math.forEach { node ->
            val span = node.sourceSpans.single()
            assertEquals(node.source, source.substring(span.inputIndex, span.inputIndex + span.length))
        }
        assertEquals("\\(\\frac{1}{2}\\)", math.first().source)
    }
    @Test fun displayBlocksKeepMatricesBlankLinesAndContainerStructure() {
        val source = "> \\[\n> \\begin{pmatrix}1 & 2 \\\\ 3 & 4\\end{pmatrix}\n> \n> \\]\n\n- \$\$a+b\$\$\n\nAfter."
        val math = nodes(source).filterIsInstance<DisplayMath>()
        assertEquals(2, math.size)
        assertTrue(math.all { it.formula?.display == true })
        assertTrue(math.first().formula!!.latex.contains("\\begin{pmatrix}1 & 2 \\\\ 3 & 4\\end{pmatrix}"))
        assertEquals("a+b", math.last().formula!!.latex)
        assertTrue(nodes(source).filterIsInstance<Text>().any { it.literal == "After." })
    }
    @Test fun codeAndCurrencyRemainLiteralAndEscapedDelimitersDoNotOpenMath() {
        val source = "Prices \$5 and \$10. Code `\\(x\\)` and `\$x\$`. Escaped \\\\(x\\\\).\n\n```tex\n\\[x\\]\n\$\$y\$\$\n```\n\n    \$\$z\$\$"
        assertTrue(nodes(source).none { it is InlineMath || it is DisplayMath })
        assertTrue(nodes("\$x\$2 and \$ x\$ and \$x \$").none { it is InlineMath })
        val valid = nodes("Prices \$5 and \$10, then \$x\$.").filterIsInstance<InlineMath>()
        assertEquals(listOf("x"), valid.map { it.formula.latex })
    }
    @Test fun streamingIncompleteSourceStaysAvailableAndCompletesOnTheNextSnapshot() {
        val before = "\\[\n\\frac{a}{b}"
        val pending = nodes(before).filterIsInstance<DisplayMath>().single()
        assertNull(pending.formula)
        assertEquals(before, pending.source)
        val complete = nodes(before + "\n\\]").filterIsInstance<DisplayMath>().single()
        assertEquals("\n\\frac{a}{b}\n", complete.formula?.latex)
        assertEquals(before + "\n\\]", complete.source)
        assertTrue(nodes("A \\(x + ").none { it is InlineMath })
    }
    @Test fun quotedDollarsAndDisplayInAParagraphHaveUnambiguousBoundaries() {
        val source = "Before \\[x^2\\] after. And \$\\text{\\\$5}\$ now."
        val math = nodes(source).filterIsInstance<InlineMath>()
        assertEquals(2, math.size)
        assertTrue(math.first().formula.display)
        assertEquals("\\text{\\\$5}", math.last().formula.latex)
        assertEquals(1, nodes("\$\$x\$\$ after text").filterIsInstance<InlineMath>().size)
    }

    @Test fun mathLiteralsCannotCreateFileImageOrCitationActionsDuringOtherProjections() {
        val source = "\\(\\text{[fake](sandbox:/mnt/data/fake.zip)}\\)\n\n\$\$\n\\text{![fake](sandbox:/mnt/data/fake.png)}\n\$\$\n\n[real](sandbox:/mnt/data/real.zip)"
        val media = markdownMedia(source)
        assertEquals(listOf("sandbox:/mnt/data/real.zip"), media.files.map { it.href })
        assertTrue(media.images.isEmpty())
        val marker = "\uE200cite\uE202turn0search0\uE201"
        val math = "\\(\\text{$marker}\\)"
        val message = ConversationMessage("reply", "revision", null, listOf(ConversationBlock("text", "", math,
            citations = listOf(CitationAnchor(math.indexOf(marker), math.indexOf(marker) + marker.length, 0, marker)))),
            references = listOf(MessageReference("webpage", null, null, marker,
                listOf(CitationSource("A source", null, "https://example.org/", null)), "{}")))
        assertTrue(message.textWithSources().startsWith(math))
        assertEquals(math, message.blocks.single().displayText)
    }
}
