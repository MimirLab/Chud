package app.chud.core.provider

import app.chud.core.*
import com.google.gson.JsonParser
import kotlin.test.*

class WritingProjectionTest {
    private fun catalogue(content: String, extra: String = "") = JsonParser.parseString("""{"writing_blocks":{"doc":{"index":0,"content":${com.google.gson.Gson().toJson(content)},"title":"Workshop notes"$extra}}}""").asJsonObject.writingBlockCatalogue()
    private fun block(text: String) = ConversationBlock("text", com.google.gson.Gson().toJson(text), text)

    @Test fun actualContainersRetainRichChildrenAndSourceRangesWhileCodeAndHtmlStayInert() {
        val text = """Before 🛠
:::writing{id="doc" title="Draft"}
# Heading

```text
:::
:::writing{id="in-code"}
```

| A | B |
|---|---|
| C | D |
:::
After

    :::writing{id="indented"}
    literal
    :::

<div>
:::writing{id="html"}
</div>
"""
        val directives = writingDirectives(text)
        assertEquals(listOf("doc"), directives.map { it.attributes["id"] })
        val document = listOf(block(text)).withWritingBlocks(WritingBlockCatalogue.Empty).single().documents.single()
        assertTrue(document.closed)
        assertTrue(document.content!!.startsWith("# Heading\n"))
        assertTrue(document.content!!.endsWith("| C | D |"))
        assertEquals("# Heading", text.substring(document.bodyStart, document.bodyStart + 9))
        assertEquals(":::", text.substring(document.bodyEnd, document.bodyEnd + 3))
    }

    @Test fun savedBodyDrivesNativeTextAndMediaWithoutChangingOriginalPayload() {
        val original = "Lead\n:::writing{id=\"doc\" title=\"Draft\"}\nOld text\n:::\nTail"
        val saved = "# Saved\n\n[Download](sandbox:/mnt/data/synthetic.txt)\n\n![Figure](sandbox:/mnt/data/synthetic.png)"
        val source = block(original)
        val projected = listOf(source).withWritingBlocks(catalogue(saved)).single()
        assertEquals(source.originalPayload, projected.originalPayload)
        assertFalse(projected.displayText!!.contains("Old text"))
        assertEquals(saved, projected.documents.single().content)
        assertEquals("Workshop notes", projected.documents.single().title)
        assertTrue(projected.displayText!!.endsWith("\nTail"))
        val media = markdownMedia(projected.displayText!!, projected.sourceDigest)
        assertEquals("synthetic.txt", media.files.single().name)
        assertEquals("Figure", media.images.single().alt)
        assertEquals(writingSourceDigest(original, catalogue(saved)), media.files.single().sourceDigest)
        assertNotEquals(projected.sourceDigest, writingSourceDigest(original, catalogue(saved + "!")))
    }

    @Test fun metadataOnlyDocumentsAppendOnceInStableOrderAndLiteralClosersCannotEscapeTheirContainer() {
        val saved = "Intro\n:::\nLiteral delimiter\n::::\nEnd"
        val projected = listOf(block("Explanation"), block("More")).withWritingBlocks(catalogue(saved))
        assertTrue(projected.first().documents.isEmpty())
        val document = projected.last().documents.single()
        assertEquals(saved, document.content)
        assertTrue(document.closed)
        assertEquals("More", projected[1].displayText)
        assertTrue(projected.last().displayText!!.startsWith(":::::writing"))
        val replaced = listOf(block(":::writing{id=\"doc\"}\nOld\n:::")).withWritingBlocks(catalogue(saved)).single()
        assertEquals(saved, replaced.documents.single().content)
        assertEquals(1, writingDirectives(replaced.displayText!!).size)
        assertEquals(saved, emptyList<ConversationBlock>().withWritingBlocks(catalogue(saved)).single().documents.single().content)
        val nested = listOf(block("Reply")).withWritingBlocks(catalogue("Intro\n:::writing{id=\"nested\"}\nBody")).last()
        assertTrue(nested.documents.first().closed)
        assertFalse(nested.documents.last().closed)
    }

    @Test fun anUnreadableSavedMapCannotDisplayTheOldDocumentAsCurrent() {
        val text = "Lead\n:::writing{id=\"doc\"}\nPrivate stale text [File](sandbox:/old.txt)\n:::\nTail"
        val projected = listOf(block(text)).withWritingBlocks(WritingBlockCatalogue.Unavailable).single()
        assertNull(projected.documents.single().content)
        assertFalse(projected.displayText!!.contains("Private stale text"))
        assertFalse(projected.displayText!!.contains("sandbox:/old.txt"))
        assertTrue(projected.displayText!!.startsWith("Lead\n"))
        assertTrue(projected.displayText!!.endsWith("\nTail"))
        assertEquals("writing_unavailable", listOf(block("Reply")).withWritingBlocks(WritingBlockCatalogue.Unavailable).last().kind)
    }

    @Test fun citationsOutsideEditsShiftByUtf16AndOldReceiptsInsideEditedTextDoNotAcquireAuthority() {
        val text = "🛠\n:::writing{id=\"doc\"}\nOld a\n:::\nAfter b"
        val inside = text.indexOf("a"); val after = text.indexOf("b")
        val source = block(text).copy(citations = listOf(CitationAnchor(inside, inside + "a".length, 0, "a"), CitationAnchor(after, after + "b".length, 1, "b")))
        val projected = listOf(source).withWritingBlocks(catalogue("New 🛠 content")).single()
        val anchor = projected.citations.single()
        assertEquals(1, anchor.reference)
        assertEquals("b", projected.displayText!!.substring(anchor.start, anchor.end))
    }

    @Test fun nestedContainersCloseIndependentlyAndAnUnclosedStreamStillHasReadableContent() {
        val text = ":::writing{id=\"outer\"}\nOuter\n:::writing{id=\"inner\"}\nInner\n:::\nTail\n:::"
        val directives = writingDirectives(text)
        assertEquals(listOf("outer", "inner"), directives.map { it.attributes["id"] })
        assertTrue(directives.all { it.closing != null })
        assertTrue(directives.first().closing!! > directives.last().closing!!)
        val streamed = listOf(block(":::writing{id=\"doc\"}\nPartial")).withWritingBlocks(WritingBlockCatalogue.Empty).single().documents.single()
        assertFalse(streamed.closed)
        assertEquals("Partial", streamed.content)
    }

    @Test fun mediaUsesTheSameContainerGrammarAndCannotPromoteIndentedCodeToAnAction() {
        val source = ":::writing{id=\"doc\"}\n    [Inert](sandbox:/inert.txt)\n\n[Actual](sandbox:/actual.txt) a\n:::"
        val result = listOf(block(source)).withWritingBlocks(WritingBlockCatalogue.Empty).single()
        val oldLinks = mutableListOf<String>()
        org.commonmark.parser.Parser.builder().build().parse(source).accept(object : org.commonmark.node.AbstractVisitor() {
            override fun visit(link: org.commonmark.node.Link) { oldLinks += link.destination }
        })
        assertTrue("sandbox:/inert.txt" in oldLinks) // Default grammar treats the header + indented line as one paragraph.
        assertEquals(listOf("actual.txt"), markdownMedia(result.displayText!!).files.map { it.name })
        val marker = "a"
        val position = source.indexOf(marker)
        val unchanged = block(source).copy(citations = listOf(CitationAnchor(position, position + marker.length, 0, marker)))
        val saved = catalogue("    [Inert](sandbox:/inert.txt)\n\n[Actual](sandbox:/actual.txt) a")
        assertEquals(unchanged.citations, listOf(unchanged).withWritingBlocks(saved).single().citations)
    }

    @Test fun copyOmitsProtocolAttributesWhileKeepingDocumentMarkdownAndLiteralCode() {
        val text = "Lead\n:::writing{id=\"opaque-source\"}\n# Notes\n\n```text\n:::writing{id=\"literal-code\"}\n```\n:::\nTail"
        val copy = ConversationMessage("node", "revision", null, listOf(block(text))).textWithSources()
        assertFalse(copy.contains("opaque-source"))
        assertEquals("Lead\n# Notes\n\n```text\n:::writing{id=\"literal-code\"}\n```\nTail", copy)
    }

    @Test fun escapedAndMalformedHeadersUseDeterministicAttributesAndLegacyOrdinalFallback() {
        val source = ":::writing{id=\"doc\" title=\"A \\\"quoted\\\" &amp; named draft\"}\nBody\n:::"
        assertEquals("A \"quoted\" & named draft", writingDirectives(source).single().attributes["title"])
        val legacy = listOf(block(":::writing{unparseable header}\nOld\n:::")).withWritingBlocks(catalogue("Saved"))
        assertEquals("Saved", legacy.single().documents.single().content)
        val absentId = listOf(block(":::writing{title=\"A valid header without an ID\"}\nKeep this\n:::")).withWritingBlocks(catalogue("Other"))
        assertEquals("Keep this", absentId.single().documents.single().content)
        val malformed = ":::writing{title=\"" + "\\\\".repeat(100_000) + "}\nBody\n:::"
        assertTrue(writingDirectives(malformed).single().malformedAttributes)
    }

    @Test fun theFreshJavaScriptVerifierAndNativeMediaShareTheSameSourceFingerprint() {
        val source = ":::writing{id=\"doc\"}\nOriginal document\n:::"
        val record = catalogue("[Packet](sandbox:/mnt/data/fixture.zip)", ",\"id\":\"doc\"")
        assertEquals("029d365bf673e49f7472b7a879d1131bd3135690645fcadf356f58307dd5a629", writingSourceDigest(source, record))
    }

    @Test fun anUnclosedDocumentEndsAtItsMarkdownParentWithoutConsumingTheFollowingReply() {
        val text = "> :::writing{id=\"doc\"}\n> Inside\n\nOutside the document"
        val original = listOf(block(text)).withWritingBlocks(WritingBlockCatalogue.Empty).single()
        assertEquals("Inside", original.documents.single().content)
        assertEquals("> Inside\n\nOutside the document", writingMarkdownForCopy(text))
        val updated = listOf(block(text)).withWritingBlocks(catalogue("Saved body")).single()
        assertTrue(updated.displayText!!.endsWith("\n\nOutside the document"))
        assertEquals("Saved body", updated.documents.single().content)
    }

    @Test fun aPartlyConsumedListTabKeepsTheSameMarkdownMeaningInTheExpandedDocument() {
        val text = "- :::writing{id=\"doc\"}\n\tA line\n  :::"
        val document = listOf(block(text)).withWritingBlocks(WritingBlockCatalogue.Empty).single().documents.single()
        assertEquals("  A line", document.content) // List consumes two of the tab's four columns.
        assertTrue(document.closed)
    }

    @Test fun displayMathKeepsItsLiteralDirectiveExamplesWithoutEndingTheDocument() {
        val text = ":::writing{id=\"doc\"}\n\$\$\n:::writing{id=\"math-literal\"}\n:::\n\$\$\nAfter formula\n:::"
        assertEquals(listOf("doc"), writingDirectives(text).map { it.attributes["id"] })
        val document = listOf(block(text)).withWritingBlocks(WritingBlockCatalogue.Empty).single().documents.single()
        assertTrue(document.closed)
        assertTrue(document.content!!.endsWith("After formula"))
        assertTrue(writingMarkdownForCopy(text).contains(":::writing{id=\"math-literal\"}"))
    }

    @Test fun savedUnfinishedLeavesCannotConsumeTheFollowingReplyOrChangeItsActions() {
        for (prefix in listOf("```text", "\$\$", "<script>", "<!--")) {
            val saved = "# Saved\n\n$prefix\n[Inert](sandbox:/inert.txt)\n:::"
            val original = "Lead a\n:::writing{id=\"doc\"}\nOld\n:::\n\n[Actual](sandbox:/actual.txt) b"
            val anchors = listOf("a", "b").mapIndexed { index, marker ->
                val start = original.indexOf(marker)
                CitationAnchor(start, start + marker.length, index, marker)
            }
            val projected = listOf(block(original).copy(citations = anchors)).withWritingBlocks(catalogue(saved)).single()
            val boundaries = projected.documents.writingBoundaries()
            val directive = writingDirectives(projected.displayText!!, boundaries).single()
            assertNotNull(directive.closing, prefix)
            assertEquals(saved, directive.body(projected.displayText!!), prefix)
            assertEquals(listOf("actual.txt"), markdownMedia(projected.displayText!!, projected.sourceDigest, projected.documents).files.map { it.name }, prefix)
            val copy = ConversationMessage("node", "revision", null, listOf(projected)).textWithSources()
            assertEquals("Lead [1]\n$saved\n\n[Actual](sandbox:/actual.txt) [2]", copy, prefix)
        }
    }

    @Test fun appendedDocumentsHaveTheirOwnRootEvenWhenTheReplyEndsWithUnfinishedCode() {
        val original = "An example:\n\n```text\nLiteral code"
        val saved = "# Saved document\n\n[Actual](sandbox:/actual.txt)"
        val result = listOf(block(original)).withWritingBlocks(catalogue(saved))
        assertEquals(original, result.first().displayText)
        val appended = result.last()
        assertEquals(saved, appended.documents.single().content)
        assertTrue(appended.documents.single().closed)
        assertEquals(listOf("actual.txt"), markdownMedia(appended.displayText!!, appended.sourceDigest, appended.documents).files.map { it.name })
        assertEquals(writingSourceDigest(original, catalogue(saved)), appended.sourceDigest)
        assertEquals("null", appended.originalPayload)
    }
}
