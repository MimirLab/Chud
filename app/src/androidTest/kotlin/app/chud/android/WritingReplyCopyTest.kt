package app.chud.android

import app.chud.core.provider.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WritingReplyCopyTest {
    private fun message(count: Int): app.chud.core.ConversationMessage {
        val records = JSONObject()
        val text = (0 until count).joinToString("\n\n") { index ->
            records.put("doc-$index", JSONObject().put("index", index).put("content", "Obsolete preview").put("library_file_id", "library-$index"))
            ":::writing{id=\"doc-$index\"}\nOriginal\n:::"
        }
        return ProviderResponse.parse(JSONObject().put("scope", "a".repeat(64)).put("payload", JSONObject().put("message",
            JSONObject().put("id", "reply").put("author", JSONObject().put("role", "assistant"))
                .put("content", JSONObject().put("content_type", "text").put("parts", JSONArray().put(text)))
                .put("metadata", JSONObject().put("writing_blocks", records)))).toString()).streamMessage()
    }
    @Test fun explicitCopyReadsFullBodiesAndCannotFallBackToAnOldPreview() = runBlocking {
        val source = message(1); var reads = 0
        val copied = currentWritingReplyCopy(source, "00000000-0000-4000-8000-000000000086", "head") { target, known ->
            reads++; assertEquals("doc-0", target.key); assertNull(known)
            WritingLibraryObservation(WritingLibraryVersion("file-current", 2), "Full current document beyond any preview")
        }
        assertEquals(1, reads); assertEquals("Full current document beyond any preview", copied)
        try {
            currentWritingReplyCopy(source, "00000000-0000-4000-8000-000000000086", "head") { _, _ -> throw ProviderReadFailure(403) }
            fail("Denied current content was replaced by an old preview")
        } catch (_: ProviderReadFailure) { }
    }
    @Test fun multipleCompleteDocumentsCannotOverflowTheBoundedClipboardPreparation() = runBlocking {
        val source = message(2); val body = "x".repeat(9 * 1024 * 1024); var reads = 0
        try {
            currentWritingReplyCopy(source, "00000000-0000-4000-8000-000000000086", "head") { _, _ ->
                reads++; WritingLibraryObservation(WritingLibraryVersion("file-current", 2), body)
            }
            fail("Aggregate current-document copy exceeded the preparation bound")
        } catch (_: WritingReplyCopyTooLarge) { assertEquals(2, reads) }
    }
}
