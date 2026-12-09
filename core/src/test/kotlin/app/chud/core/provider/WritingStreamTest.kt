package app.chud.core.provider

import app.chud.core.*
import com.google.gson.Gson
import kotlin.test.*

class WritingStreamTest {
    private val gson = Gson()
    private val text = "Lead\n:::writing{id=\"doc\"}\nOriginal draft\n:::\nTail"
    private fun frame(records: String? = null, role: String = "assistant", extra: String = "", body: String = text): ConversationMessage =
        ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"message":{"id":"reply","author":{"role":"$role"},"content":{"content_type":"text","parts":[${gson.toJson(body)}]},"metadata":{${if (records == null) "" else "\"writing_blocks\":$records,"}"unused":null$extra}}}}""").streamMessage()
    private fun patch(records: String, message: String = "reply") = ProviderResponse.parse(
        """{"scope":"${"a".repeat(64)}","payload":{"patch":{"type":"writing_blocks_metadata_patch","message_id":"$message","writing_blocks":$records}}}""").writingBlockPatch()

    @Test fun aMetadataPatchUpdatesTheObservedDocumentWithoutAnotherFullMessage() {
        val original = frame()
        val saved = "# Updated\n\n[File](sandbox:/updated.txt)"
        val update = patch("""{"doc":{"index":0,"content":${gson.toJson(saved)},"title":"Updated title"}}""")!!
        val result = listOf(original).withWritingPatches(listOf(update)).single()
        assertEquals(saved, result.blocks.single().documents.single().content)
        assertEquals("Updated title", result.blocks.single().documents.single().title)
        assertEquals(original.blocks.single().originalPayload, result.blocks.single().originalPayload)
        assertEquals(listOf("updated.txt"), result.files.map { it.name })
        assertEquals(writingSourceDigest(text, result.writingBlocks), result.files.single().sourceDigest)
        assertSame(original.writingSourceBlocks, result.writingSourceBlocks)
        assertEquals(1, result.blocks.single().documents.size)
    }

    @Test fun userSavedFieldsWinAndAnExplicitNullCannotBecomeAnIncomingBinding() {
        val original = frame("""{"doc":{"index":0,"content":"Saved by user","subject":null,"library_file_id":null}}""")
        val update = patch("""{"doc":{"index":9,"content":"Older stream hint","title":"New title","subject":"Do not replace null","library_file_id":"another-file","variant":"document"}}""")!!
        val result = listOf(original).withWritingPatches(listOf(update)).single().writingBlocks.records.getValue("doc")
        assertEquals("Saved by user", result.content)
        assertEquals(0L, result.index)
        assertEquals("New title", result.title)
        assertEquals("document", result.variant)
        assertNull(result.subject)
        assertNull(result.libraryFileId)
    }

    @Test fun consecutivePatchesRetainEveryNewDocumentButNeverDuplicateTheirProjection() {
        val original = frame(body = "Reply without document headers")
        val updates = listOf(
            patch("""{"first":{"index":0,"content":"First document"}}""")!!,
            patch("""{"second":{"index":1,"content":"Second document"}}""")!!,
            patch("""{"first":{"index":0,"content":"Stale content","title":"First title"}}""")!!,
        )
        val result = listOf(original).withWritingPatches(updates).single()
        assertEquals(listOf("First document", "Second document"), result.blocks.flatMap { it.documents }.map { it.content })
        assertEquals("First title", result.blocks.flatMap { it.documents }.first().title)
        assertEquals(2, result.blocks.size)
        assertEquals("Reply without document headers", result.blocks.first().displayText)
        assertEquals(result, listOf(result).withWritingPatches(updates).single())
    }

    @Test fun malformedPatchesCannotPartiallyUpdateAVisibleSource() {
        for (records in listOf("{}", "null", "[]", """{"doc":{"index":0,"content":3}}""",
            """{"doc":{"index":0,"content":"Valid"},"bad":{}}""")) assertNull(patch(records), records)
        assertNull(patch("""{"doc":{"index":0,"content":"Valid"}}""", ""))
    }

    @Test fun hiddenOptimisticAndUserMessagesCannotAcquireDocumentContentFromAPatch() {
        val update = patch("""{"doc":{"index":0,"content":"Not a visible answer"}}""")!!
        for (source in listOf(frame(role = "user"), frame(extra = ",\"is_visually_hidden_from_conversation\":true"),
            frame(extra = ",\"codex_optimistic_steering_assistant\":true"))) {
            assertEquals(source, listOf(source).withWritingPatches(listOf(update)).single())
        }
        assertTrue(emptyList<ConversationMessage>().withWritingPatches(listOf(update)).isEmpty())
        val other = patch("""{"doc":{"index":0,"content":"Other message"}}""", "unobserved")!!
        val source = frame()
        assertSame(source, listOf(source).withWritingPatches(listOf(other)).single())
    }

    @Test fun aFreshFullSnapshotRetractsEarlierDocumentStateAndItsMedia() {
        val update = patch("""{"doc":{"index":0,"content":"[Old file](sandbox:/old.txt)"}}""")!!
        val prior = listOf(frame()).withWritingPatches(listOf(update)).single()
        assertEquals("old.txt", prior.files.single().name)
        val refreshed = frame(body = "A new full snapshot")
        assertTrue(refreshed.blocks.flatMap { it.documents }.isEmpty())
        assertTrue(refreshed.files.isEmpty())
        assertEquals(WritingBlockCatalogue.Empty, refreshed.writingBlocks)
    }
}
