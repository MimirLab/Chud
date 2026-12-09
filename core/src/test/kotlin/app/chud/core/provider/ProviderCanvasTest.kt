package app.chud.core.provider

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.test.*

class ProviderCanvasTest {
    private val id = "00000000-0000-4000-8000-000000000089"
    private fun packet(change: (JsonObject) -> Unit = {}): ProviderResponse {
        val value = JsonParser.parseString("""{
          "conversation_id":"$id","current_node":"answer","mapping":{
            "root":{"parent":null,"message":null},
            "prompt":{"parent":"root","message":{"id":"prompt-msg","author":{"role":"user"},"content":{"content_type":"text","parts":["Make a document"]}}},
            "call":{"parent":"prompt","message":{"id":"call-msg","author":{"role":"assistant"},"recipient":"canmore.create_textdoc","channel":"analysis","content":{"content_type":"code","text":"{\"content\":\"Original tool text\"}"}}},
            "receipt":{"parent":"call","message":{"id":"receipt-msg","author":{"role":"tool","name":"canmore.create_textdoc"},"content":{"content_type":"text","parts":["Created"]},"metadata":{"canvas":{"textdoc_id":"canvas-a","title":"Workshop 🛠","textdoc_type":"document","version":2,"unused":{"opaque":"do-not-retain"}}}}},
            "answer":{"parent":"receipt","message":{"id":"answer-msg","author":{"role":"assistant"},"channel":"final","content":{"content_type":"text","parts":["The document is ready."]},"status":"finished_successfully","end_turn":true}}
          }}""").asJsonObject.apply(change)
        return ProviderResponse.parse(JsonObject().apply { addProperty("scope", "a".repeat(64)); add("payload", value) }.toString())
    }
    private fun JsonObject.message(node: String) = getAsJsonObject("mapping").getAsJsonObject(node).getAsJsonObject("message")
    private fun JsonObject.receipt() = message("receipt").getAsJsonObject("metadata").getAsJsonObject("canvas")

    @Test fun aDisclosedReceiptCreatesASeparateSourceBoundArtifactWithoutUnhidingCalls() {
        val thread = packet().thread(id)
        assertEquals(listOf("prompt", "answer"), thread.visibleMessages().map { it.id })
        val ref = thread.canvasDocuments().single()
        assertEquals("prompt", ref.anchor); assertEquals("Workshop 🛠", ref.title)
        assertEquals("canvas-a", ref.target.document); assertEquals("receipt", ref.target.node); assertEquals("receipt-msg", ref.target.message)
        assertEquals("call", ref.target.callNode); assertEquals("call-msg", ref.target.callMessage)
        assertEquals("a7ea942c6a672a147a8cf8d3f3f514cc335a690028203d5362b9b57c28d48119", ref.target.sourceDigest)
        assertFalse(ref.toString().contains("Original tool text")); assertFalse(ref.toString().contains("do-not-retain"))
        assertTrue(thread.canvasDocuments("prompt").isEmpty())
    }

    @Test fun onlyAMatchingParentCallAndSuccessfulTypedReceiptCanIdentifyAResource() {
        val changes: List<(JsonObject) -> Unit> = listOf(
            { it.message("call").addProperty("recipient", "canmore.update_textdoc") },
            { it.message("call").getAsJsonObject("author").addProperty("role", "user") },
            { it.message("receipt").getAsJsonObject("author").addProperty("name", "other.create_textdoc") },
            { it.receipt().addProperty("is_failure", true) },
            { it.receipt().addProperty("version", "2") },
            { it.receipt().addProperty("textdoc_id", "https://example.invalid/document") },
            { it.receipt().add("title", JsonObject()) },
            { it.message("call").addProperty("status", "finished_error") },
            { it.message("receipt").getAsJsonObject("metadata").addProperty("summary_type", "raw_cot") },
        )
        for (change in changes) assertTrue(packet(change).thread(id).canvasDocuments().isEmpty())
        assertTrue(packet().thread(id).copy(sharedSnapshot = true).canvasDocuments().isEmpty())
    }

    @Test fun selectedBranchAndCompleteAncestryControlTheArtifactList() {
        val thread = packet { value ->
            value.getAsJsonObject("mapping").add("other", JsonParser.parseString("""{"parent":"prompt","message":{"id":"other","author":{"role":"assistant"},"content":{"content_type":"text","parts":["Another branch"]}}}"""))
        }.thread(id)
        assertTrue(thread.canvasDocuments("other").isEmpty()); assertEquals(1, thread.canvasDocuments("answer").size)
        assertFailsWith<IllegalArgumentException> {
            packet { it.getAsJsonObject("mapping").getAsJsonObject("prompt").addProperty("parent", "missing") }.thread(id).canvasDocuments()
        }
    }

    @Test fun canonicalContentIsNotReconstructedFromTheOldCallAndUnchangedBodyStillUpdatesDisplayMetadata() {
        val target = packet().thread(id).canvasDocuments().single().target
        val body = "# Hand-edited document\n\nCanonical text. 🛠"
        fun result(content: String?, known: String?, change: (JsonObject) -> Unit = {}): CanvasDocument {
            val value = JsonObject().apply {
                addProperty("document", target.document); addProperty("source_digest", target.sourceDigest)
                addProperty("digest", writingBodyDigest(body)); addProperty("title", "Current title"); addProperty("type", "document")
                if (content == null) addProperty("unchanged", true) else addProperty("content", content)
                change(this)
            }
            val packet = ProviderResponse.parse(JsonObject().apply { addProperty("scope", "a".repeat(64)); add("payload", value) }.toString())
            return packet.canvasDocument(target, known)
        }
        assertEquals(body, result(body, null).content)
        val unchanged = result(null, writingBodyDigest(body)); assertNull(unchanged.content); assertEquals("Current title", unchanged.title)
        assertFails { result(null, "b".repeat(64)) }
        assertFails { result("Wrong body", null) }
        assertFails { result(body, null) { it.addProperty("document", "other") } }
        assertFails { result(body, null) { it.addProperty("source_digest", "0".repeat(64)) } }
        assertFails { result(body, null) { it.addProperty("unchanged", true) } }
        assertFails { result(body, null) { it.add("type", JsonObject()) } }
    }
}
