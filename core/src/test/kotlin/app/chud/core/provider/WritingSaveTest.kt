package app.chud.core.provider

import kotlin.test.*

class WritingSaveTest {
    private val conversation = "00000000-0000-4000-8000-000000000088"
    private fun source(record: String = """{"id":"doc","index":7,"content":"Saved","title":"Draft"}""") =
        ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"message":{"id":"message","author":{"role":"assistant"},
        "status":"finished_successfully","content":{"content_type":"text","parts":[":::writing{id=\"doc\"}\nOriginal\n:::"]},
        "metadata":{"writing_blocks":{"doc":$record}}}}}""").streamMessage()

    @Test fun savesUseTheRecordIndexRatherThanTheDisplayedOrdinal() {
        val message = source(); val document = message.blocks.single().documents.single()
        assertEquals(0, document.index)
        val target = message.writingSaveTarget(conversation, "head", document)!!
        assertEquals(7L, target.index); assertEquals("doc", target.recordId); assertTrue(target.recordPresent)
        assertEquals(message.blocks.single().sourceDigest, target.sourceDigest)
        assertTrue(target.sameDocument(target.copy(head = "next", sourceDigest = "b".repeat(64))))
        assertFalse(target.sameDocument(target.copy(library = "another")))
    }

    @Test fun pageManagedHiddenUnfinishedAndForeignDocumentsCannotBecomeMessageSaves() {
        val message = source(); val document = message.blocks.single().documents.single()
        for (changed in listOf(message.copy(isHidden = true), message.copy(isOptimistic = true), message.copy(authorRole = "user"), message.copy(status = "in_progress")))
            assertNull(changed.writingSaveTarget(conversation, "head", document))
        assertNull(message.writingSaveTarget(conversation, "head", document.copy(closed = false)))
        assertNull(message.writingSaveTarget(conversation, "head", document.copy(key = "other")))
        for (page in listOf("\"synthetic-page\"", "null", "7", "\"\"")) {
            val linked = source("""{"id":"doc","index":7,"content":"Saved","page_id":$page}""")
            val doc = linked.blocks.single().documents.single()
            assertEquals(page == "\"synthetic-page\"", doc.pageLinked)
            assertEquals(!doc.pageLinked, linked.writingSaveTarget(conversation, "head", doc) != null)
        }
    }

    @Test fun bodyDigestAndNullIdNormalizationSupportAnExplicitFirstSave() {
        val text = "🛠 e\u0301\n"; assertEquals(writingBodyDigest(text), writingBodyDigest(text)); assertNotEquals(writingBodyDigest(text), writingBodyDigest(text.trim()))
        val message = source("""{"index":0,"content":"Saved"}"""); val doc = message.blocks.single().documents.single()
        val target = message.writingSaveTarget(conversation, "head", doc)!!
        assertNull(target.recordId); assertTrue(target.sameDocument(target.copy(recordId = target.key)))
    }
    @Test fun rawEmailFirstSaveRequiresACompleteNativeHeaderProjection() {
        val message = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"message":{"id":"message","author":{"role":"assistant"},
            "content":{"content_type":"text","parts":[":::writing{id=\"email\" variant=\"email\" subject=\"Synthetic subject\"}\nEmail draft\n:::"]}}}}""").streamMessage()
        val document = message.blocks.single().documents.single()
        assertEquals("email", document.variant); assertEquals("Synthetic subject", document.emailHeaders?.subject)
        assertFalse(message.writingSaveTarget(conversation, "head", document)!!.recordPresent)
        assertNull(message.writingSaveTarget(conversation, "head", document.copy(firstSaveReady = false)))
        assertNull(message.writingSaveTarget(conversation, "head", document.copy(emailHeaders = null)))
    }
}
