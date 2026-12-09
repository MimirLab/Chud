package app.chud.core.provider

import app.chud.core.AttachmentReference
import kotlin.test.*

class MessageAttachmentsTest {
    private fun thread(metadata: String, author: String = "user", channel: String? = null) = ProviderResponse.parse(
        """{"scope":"${"a".repeat(64)}","payload":{"id":"00000000-0000-4000-8000-a00000001025","current_node":"input","mapping":{
            "input":{"message":{"id":"source","author":{"role":"$author"},"channel":${channel?.let { "\"$it\"" } ?: "null"},"metadata":$metadata}}
        }}}""",
    ).thread("00000000-0000-4000-8000-a00000001025")

    @Test fun metadataFilesSurviveAnAttachmentOnlyMessageWithoutConflatingEqualNames() {
        val message = thread("""{"attachments":[
            {"id":"file-one","library_file_id":"node-one","name":"Report.txt","mime_type":"text/plain","size":20,"future":{"retained":true}},
            {"file_id":"file-two","name":"Report.txt","mime_type":"text/plain","file_size":0},
            {"id":"file-one","library_file_id":"node-one","name":"Report.txt","mime_type":"text/plain","size":20}
        ]}""").visibleMessages().single()
        assertTrue(message.blocks.isEmpty())
        assertEquals(3, message.attachments.size)
        assertEquals(2, message.attachments.map { it.key }.distinct().size)
        assertEquals(AttachmentReference("file-one", "node-one"), message.attachments.first().reference)
        assertEquals(20L, message.attachments.first().byteCount)
        assertTrue(message.attachments.first().originalPayload.contains("future"))
        assertEquals(0L, message.attachments[1].byteCount)
        assertEquals("file-two", message.attachments[1].reference?.fileId)
        assertEquals(message.attachments.first().key, message.attachments.last().key)
        assertFalse(message.attachments.last().originalPayload.contains("future"))
    }

    @Test fun malformedAndConflictingReceiptsRemainVisibleWithoutDownloadAuthority() {
        val files = thread("""{"attachments":[
            {"id":"file-one","file_id":"file-other","name":"Conflicting.txt"},
            {"id":"../escape","name":"Unsafe ID.txt"},
            {"id":"file-one","library_file_id":42,"name":"Unknown library.txt"},
            {"name":"Missing.txt","size":-1},"legacy-unknown"
        ]}""").visibleMessages().single().attachments
        assertEquals(5, files.size)
        assertTrue(files.all { it.reference == null })
        assertEquals("\"legacy-unknown\"", files.last().originalPayload)
        assertNull(files[3].byteCount)
        val unknownShape = thread("""{"attachments":{"id":"file-one","name":"Unknown.txt"}}""").visibleMessages().single().attachments.single()
        assertEquals("Unknown.txt", unknownShape.name)
        assertNull(unknownShape.reference)
    }

    @Test fun hiddenProgressAndToolMetadataCannotCreateOrdinaryAttachmentActions() {
        val metadata = """{"attachments":[{"id":"file-one","name":"Visible.txt"}]}"""
        assertTrue(thread(metadata, "assistant", "analysis").visibleMessages().isEmpty())
        assertTrue(thread(metadata, "tool").visibleMessages().isEmpty())
        assertEquals(1, thread(metadata, "assistant", "final").visibleMessages().single().attachments.size)
        assertTrue(thread("""{"is_visually_hidden_from_conversation":true,"attachments":[{"id":"file-one"}]}""").visibleMessages().isEmpty())
    }
}
