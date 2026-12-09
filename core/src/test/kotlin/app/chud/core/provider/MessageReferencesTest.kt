package app.chud.core.provider

import app.chud.core.*
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.commonmark.node.Node
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import kotlin.test.*

class MessageReferencesTest {
    private val marker = "\uE200cite\uE202turn0search0\uE201"
    private fun reference(text: String, occurrence: Int = text.indexOf(marker), url: String = "https://example.org/source") = JsonObject().apply {
        addProperty("type", "grouped_webpages_v2")
        addProperty("start_idx", text.codePointCount(0, occurrence))
        addProperty("end_idx", text.codePointCount(0, occurrence + marker.length))
        addProperty("matched_text", marker)
        add("items", JsonArray().apply { add(JsonObject().apply {
            addProperty("title", "Source title"); addProperty("attribution", "Example"); addProperty("url", url)
            addProperty("snippet", "Quoted source context"); addProperty("unknown_future", "retained")
            add("supporting_websites", JsonArray().apply { add(JsonObject().apply { addProperty("url", "https://support.example.org/") }) })
        }) })
    }
    private fun parse(parts: List<String>, references: JsonArray, role: String = "assistant", channel: String = "final"): ConversationMessage {
        val message = JsonObject().apply {
            addProperty("id", "source"); add("author", JsonObject().apply { addProperty("role", role) }); addProperty("channel", channel)
            add("content", JsonObject().apply { addProperty("content_type", "text"); add("parts", JsonArray().apply { parts.forEach(::add) }) })
            add("metadata", JsonObject().apply { add("content_references", references) })
        }
        return ProviderResponse.parse(JsonObject().apply {
            addProperty("scope", "a".repeat(64)); add("payload", JsonObject().apply { add("message", message) })
        }.toString()).streamMessage()
    }
    private fun nodes(root: Node): List<Node> = buildList {
        fun collect(node: Node) { add(node); generateSequence(node.firstChild) { it.next }.forEach(::collect) }
        collect(root)
    }
    private val parser = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
        .customInlineContentParserFactory(CitationMarkerParser).build()

    @Test fun codePointPositionsKeepEmojiFormattingAndMultipartSourceIdentity() {
        val first = "😀 **A cited claim** "
        val second = "$marker and continuation."
        val message = parse(listOf(first, second), JsonArray().apply { add(reference(first + second)) })
        assertTrue(message.blocks[0].citations.isEmpty())
        val anchor = message.blocks[1].citations.single()
        assertEquals(0, anchor.start)
        assertEquals(marker.length, anchor.end)
        val node = nodes(parser.parse(second)).filterIsInstance<CitationMarker>().single()
        assertEquals(anchor, node.anchor(message.blocks[1].citations))
        val reference = message.references.single()
        assertEquals(2, reference.sources.size)
        assertTrue(reference.sources[1].supporting)
        assertTrue(reference.originalPayload.contains("unknown_future"))
        assertEquals("https://example.org/source", reference.sources.first().destination)
        assertEquals(listOf(first, second), message.blocks.map { it.displayText })
    }

    @Test fun onlyTheExactRepeatedMarkerPositionBecomesAnInlineCitation() {
        val text = "Unbound $marker, bound $marker."
        val message = parse(listOf(text), JsonArray().apply { add(reference(text, text.lastIndexOf(marker))) })
        val markers = nodes(parser.parse(text)).filterIsInstance<CitationMarker>()
        assertEquals(2, markers.size)
        assertNull(markers[0].anchor(message.blocks.single().citations))
        assertEquals(0, markers[1].anchor(message.blocks.single().citations)?.reference)
        val stale = reference(text).apply { addProperty("matched_text", "wrong") }
        assertTrue(parse(listOf(text), JsonArray().apply { add(stale) }).blocks.single().citations.isEmpty())
    }

    @Test fun codeAndExistingLinkOrImageLabelsNeverGainCitationActions() {
        val text = "`$marker`\n\n```text\n$marker\n```\n\n[$marker](https://example.net/) ![$marker](image.png)\n\n> **$marker**"
        val refs = JsonArray()
        var at = text.indexOf(marker)
        while (at >= 0) { refs.add(reference(text, at)); at = text.indexOf(marker, at + marker.length) }
        val message = parse(listOf(text), refs)
        val markers = nodes(parser.parse(text)).filterIsInstance<CitationMarker>()
        assertEquals(3, markers.size) // Code remains code, without marker nodes.
        assertNull(markers[0].anchor(message.blocks.single().citations))
        assertNull(markers[1].anchor(message.blocks.single().citations))
        assertEquals(4, markers[2].anchor(message.blocks.single().citations)?.reference)
    }

    @Test fun malformedAndOverlappingReferencesRetainRawDataWithoutGuessingDestinations() {
        val text = "Claim $marker"
        val first = reference(text)
        val duplicate = reference(text, url = "https://other.example.net/")
        val malformed = reference(text).apply { addProperty("start_idx", 0.5); addProperty("end_idx", "24") }
        val refs = JsonArray().apply { add(first); add(duplicate); add(malformed); add("future-reference") }
        val message = parse(listOf(text), refs)
        assertEquals(4, message.references.size)
        assertTrue(message.blocks.single().citations.isEmpty())
        assertEquals("\"future-reference\"", message.references.last().originalPayload)
        assertNull(message.references[2].start)
        assertNull(message.references[2].end)
        assertFalse(message.references.last().isWebCitation)
        assertEquals("javascript:alert(1)", parse(listOf(text), JsonArray().apply { add(reference(text, url = "javascript:alert(1)")) })
            .references.single().sources.first().url)
        assertNull(parse(listOf(text), JsonArray().apply { add(reference(text, url = "javascript:alert(1)")) })
            .references.single().sources.first().destination)
    }

    @Test fun unknownAndFootnoteReferencesRemainIndependentOfHiddenAndRetractedContent() {
        val text = "Claim $marker"
        val footnote = JsonObject().apply {
            addProperty("type", "sources_footnote"); addProperty("start_idx", 0); addProperty("end_idx", 0)
            add("sources", JsonArray().apply { add(JsonObject().apply { addProperty("url", "https://example.org/footnote") }) })
        }
        val refs = JsonArray().apply { add(reference(text)); add(footnote) }
        assertEquals(2, parse(listOf(text), refs).references.size)
        assertTrue(parse(listOf(text), refs, channel = "analysis").references.isEmpty())
        assertTrue(parse(listOf(text), refs, role = "user").references.isEmpty())
        assertTrue(parse(listOf("Replaced reply"), refs).blocks.single().citations.isEmpty())
        assertTrue(parse(listOf(text), JsonArray()).references.isEmpty())
        val unterminated = "\uE200cite\uE202incomplete"
        assertTrue(nodes(parser.parse(unterminated)).none { it is CitationMarker })
    }

    @Test fun copyingKeepsCodeExactAndAddsReadableCitationsAndOriginalDestinations() {
        val text = "Code `$marker`, claim $marker."
        val url = "https://example.org/paper?version=2&part=a%2Fb#figure-3"
        val message = parse(listOf(text), JsonArray().apply { add(reference(text, text.lastIndexOf(marker), url)) })
        val copied = message.textWithSources()
        assertTrue(copied.startsWith("Code `$marker`, claim [1]."))
        assertTrue(copied.contains("[1] Source title — $url"))
        assertTrue(copied.contains("https://support.example.org/"))
        assertEquals(text, message.blocks.single().displayText)
        val invalidShape = JsonObject().apply { add("content_references", reference(text)) }.messageReferences().single()
        assertFalse(invalidShape.isWebCitation)
        assertTrue(invalidShape.sources.isEmpty())
        assertTrue(invalidShape.originalPayload.contains("grouped_webpages_v2"))
    }

    @Test fun otherProviderMarkerFamiliesUseTheSameExactWebReferenceWithoutExecutingTheirPayload() {
        val urlMarker = "\uE200url\uE202private-pointer\uE201"
        val text = "Claim $urlMarker"
        val ref = reference("Claim $marker").apply {
            addProperty("matched_text", urlMarker); addProperty("end_idx", text.length)
        }
        val message = parse(listOf(text), JsonArray().apply { add(ref) })
        val node = nodes(parser.parse(text)).filterIsInstance<CitationMarker>().single()
        assertEquals(message.blocks.single().citations.single(), node.anchor(message.blocks.single().citations))
        assertTrue(message.textWithSources().startsWith("Claim [1]"))
        assertFalse(message.textWithSources().contains("private-pointer"))
        assertEquals("https://example.org/source", message.references.single().sources.first().destination)
    }
}
