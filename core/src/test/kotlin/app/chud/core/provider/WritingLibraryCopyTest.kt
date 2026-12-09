package app.chud.core.provider

import app.chud.core.*
import com.google.gson.Gson
import kotlin.test.*

class WritingLibraryCopyTest {
    private fun message(text: String, body: String = "Old Library body") = ProviderResponse.parse("""{
        "scope":"${"a".repeat(64)}","payload":{"message":{"id":"reply","author":{"role":"assistant"},
        "content":{"content_type":"text","parts":[${Gson().toJson(text)}]},
        "metadata":{"writing_blocks":{"doc":{"index":0,"content":${Gson().toJson(body)},"library_file_id":"library-doc"}}}}}}
    """).streamMessage()

    @Test fun currentLibraryCopyReplacesOnlyItsDocumentAndCannotSwallowTheFollowingReply() {
        val source = "Before\n\n:::writing{id=\"doc\"}\nOld draft\n:::\n\nAfter\n\n[Reply file](sandbox:/reply.txt)"
        val original = message(source)
        val loaded = "# Current Library body\n\n```text\nUnfinished current code"
        val copied = original.textWithSources(mapOf("doc" to loaded))
        assertEquals("Before\n\n$loaded\n\nAfter\n\n[Reply file](sandbox:/reply.txt)", copied)
        assertFalse(copied.contains("Old Library body")); assertFalse(copied.contains(":::writing"))
        assertTrue(original.textWithSources().contains("Old Library body"))
        assertEquals(source, Gson().fromJson(original.writingSourceBlocks!!.single().originalPayload, String::class.java))
    }

    @Test fun quotedAndNestedDocumentsRetainTheirParentWithoutAnOldNestedOverride() {
        val source = "> :::writing{id=\"doc\"}\n> Old body\n> :::\n\nAfter"
        val original = message(source)
        val loaded = "# Current\n\n:::writing{id=\"nested\"}\nCurrent nested content\n:::"
        val copied = original.textWithSources(mapOf("doc" to loaded))
        assertEquals("> # Current\n> \n> Current nested content\n> \n\nAfter", copied)
        assertFalse(copied.contains("Old Library body")); assertFalse(copied.contains("writing{"))
        assertEquals("\n\nAfter", original.textWithSources(mapOf("doc" to "")).removePrefix("> "))
    }

    @Test fun oldLibraryPreviewMediaCannotEnterTheOwnedCurrentReplyGallery() {
        val original = message(":::writing{id=\"doc\"}\nDraft\n:::\n\n[Current reply image](sandbox:/reply.png)",
            body = "![Obsolete document image](sandbox:/library.png)\n\n[Obsolete file](sandbox:/library.txt)")
        assertEquals("library-doc", original.files.single { it.name == "library.txt" }.writingLibrary)
        assertNull(original.files.single { it.name == "reply.png" }.writingLibrary)
        assertEquals(setOf("sandbox:/library.png", "sandbox:/reply.png"), listOf(original).replyGalleries().values.flatten().map { it.image.assetPointer }.toSet())
        assertEquals(listOf("sandbox:/reply.png"), listOf(original).replyGalleries(includeLibraryPreviews = false).values.flatten().map { it.image.assetPointer })
    }
}
