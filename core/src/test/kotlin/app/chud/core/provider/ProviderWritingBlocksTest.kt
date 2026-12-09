package app.chud.core.provider

import com.google.gson.JsonParser
import kotlin.test.*

class ProviderWritingBlocksTest {
    private fun catalogue(value: String) = JsonParser.parseString("""{"writing_blocks":$value}""").asJsonObject.writingBlockCatalogue()

    @Test fun savedDocumentContentIsIndependentOfTheOriginalReply() {
        val block = catalogue("""{"document":{"id":"document","index":"0","title":"Workshop notes","content":"Edited document\n🛠","variant":"standard","metadata":{"tone":"plain"},"updated_at":"2026-01-01T12:00:00Z"}}""").records.getValue("document")
        assertEquals("Edited document\n🛠", block.content)
        assertEquals(0L, block.index)
        assertEquals(setOf("id", "title", "variant"), block.presentFields)
        assertEquals("Edited document\n🛠", block.content)
    }

    @Test fun aMalformedEntryDoesNotLeaveAPartiallyTrustedDocumentMap() {
        val valid = """"valid":{"index":0,"content":"Saved"}"""
        for (bad in listOf("null", "[]", "1", "{}", """{"index":1,"content":7}""", """{"index":1,"content":"Text","title":false}""", """{"index":1,"content":"Text","metadata":[]}""")) {
            val result = catalogue("""{$valid,"bad":$bad}""")
            assertEquals(WritingBlockAvailability.UNAVAILABLE, result.availability, bad)
            assertTrue(result.records.isEmpty())
        }
    }

    @Test fun numericAndStringIndexesFollowTheProviderSafeIntegerContract() {
        for (index in listOf("0", "1.0", "-1", "\"001\"", "9007199254740991")) {
            assertEquals(WritingBlockAvailability.AVAILABLE, catalogue("""{"doc":{"index":$index,"content":""}}""").availability, index)
        }
        for (index in listOf("null", "true", "1.5", "9007199254740992", "1e99999", "\"-1\"", "\"\"", "\"1.0\"", "[]")) {
            assertEquals(WritingBlockAvailability.UNAVAILABLE, catalogue("""{"doc":{"index":$index,"content":""}}""").availability, index)
        }
    }

    @Test fun consumedFieldsAndRequiredMetadataSurviveWithoutAnUnrelatedFieldArchive() {
        val block = catalogue("""{"doc":{"index":0,"content":"Body","id":null,"variant":"email","subject":"A subject","recipient":"reader@example.invalid","cc":null,"library_file_id":"synthetic-library-file","metadata":{"__proto__":{"bad":true},"format":{"version":2}},"__proto__":{"bad":true},"provider_extension":{"enabled":true}}}""").records.getValue("doc")
        assertNull(block.id)
        assertEquals("A subject", block.subject)
        assertEquals("reader@example.invalid", block.recipient)
        assertEquals(setOf("id", "variant", "subject", "recipient", "cc", "library_file_id"), block.presentFields)
        assertEquals("synthetic-library-file", block.libraryFileId)
    }

    @Test fun absentAndEmptyCataloguesDifferFromUnreadableSavedOverrides() {
        for (value in listOf("null", "{}")) assertEquals(WritingBlockAvailability.ABSENT, catalogue(value).availability)
        for (value in listOf("[]", "true", "\"text\"")) assertEquals(WritingBlockAvailability.UNAVAILABLE, catalogue(value).availability)
    }

    @Test fun visibleSnapshotAndStreamMessagesShareTheProjectionWhileHiddenMessagesDoNotAcquireIt() {
        val id = "00000000-0000-4000-8000-000000000081"
        fun message(channel: String) = """{"id":"message","author":{"role":"assistant"},"channel":"$channel","content":{"content_type":"text","parts":["Original reply"]},"metadata":{"writing_blocks":{"doc":{"index":0,"content":"Updated document"}}}}"""
        val scope = "a".repeat(64)
        val snapshot = ProviderResponse.parse("""{"scope":"$scope","payload":{"conversation_id":"$id","current_node":"node","mapping":{"node":{"parent":null,"message":${message("final")}}}}}""").thread(id).visibleMessages().single()
        val stream = ProviderResponse.parse("""{"scope":"$scope","payload":{"message":${message("final")}}}""").streamMessage()
        assertEquals(snapshot.writingBlocks, stream.writingBlocks)
        assertEquals("Updated document", stream.writingBlocks.records.getValue("doc").content)
        assertEquals("Original reply", stream.blocks.first().displayText)
        assertEquals("Updated document", stream.blocks.last().documents.single().content)
        val hidden = ProviderResponse.parse("""{"scope":"$scope","payload":{"message":${message("analysis")}}}""").streamMessage()
        assertTrue(hidden.isHidden)
        assertEquals(WritingBlockCatalogue.Empty, hidden.writingBlocks)
    }
}
