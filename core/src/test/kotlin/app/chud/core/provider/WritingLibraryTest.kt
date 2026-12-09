package app.chud.core.provider

import kotlin.test.*

class WritingLibraryTest {
    private val conversation = "00000000-0000-4000-8000-000000000086"
    private fun message(library: String = "library-doc", extra: String = "") = ProviderResponse.parse("""{
        "scope":"${"a".repeat(64)}","payload":{"message":{"id":"message","author":{"role":"assistant"},
        "content":{"content_type":"text","parts":[":::writing{id=\"doc\"}\nPreview\n:::"]},
        "metadata":{"writing_blocks":{"doc":{"id":"doc","index":0,"content":"Saved preview","library_file_id":"$library"}}}$extra}}}
        """).streamMessage()
    private fun target() = message().let { it.writingLibraryTarget(conversation, "head", it.blocks.single().documents.single())!! }
    private fun packet(body: String) = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":$body}""")

    @Test fun aLibraryTargetRetainsExactMessageDocumentAndOriginalSourceProof() {
        val source = message(); val document = source.blocks.single().documents.single()
        val target = source.writingLibraryTarget(conversation, "head", document)!!
        assertEquals(conversation, target.conversation); assertEquals("head", target.head)
        assertEquals(source.id, target.node); assertEquals(source.sourceMessageId, target.message)
        assertEquals("doc", target.key); assertEquals("library-doc", target.library)
        assertEquals(source.blocks.single().sourceDigest, target.sourceDigest)
        assertNull(source.copy(isHidden = true).writingLibraryTarget(conversation, "head", document))
        assertNull(source.copy(isOptimistic = true).writingLibraryTarget(conversation, "head", document))
        assertNull(source.copy(authorRole = "user").writingLibraryTarget(conversation, "head", document))
        assertNull(source.writingLibraryTarget(conversation, "head", document.copy(key = "another")))
        val malformed = message("invalid/reference")
        assertNull(malformed.writingLibraryTarget(conversation, "head", malformed.blocks.single().documents.single()))
    }

    @Test fun changedAndUnchangedReadsKeepTheirVersionAndBodyMeanings() {
        val target = target()
        fun value(extra: String) = packet("""{"library":"${target.library}","source_digest":"${target.sourceDigest}","file":"file-current","version":3,$extra}""")
        val result = value(""""content":"Current body"""").writingLibrary(target, null)
        assertEquals(WritingLibraryVersion("file-current", 3), result.version)
        assertEquals("Current body", result.content)
        assertNull(value(""""unchanged":true""").writingLibrary(target, result.version).content)
        assertFailsWith<IllegalArgumentException> { value(""""unchanged":true""").writingLibrary(target, null) }
        assertFailsWith<IllegalArgumentException> { value(""""unchanged":true""").writingLibrary(target, result.version.copy(file = "other-file")) }
        assertFailsWith<IllegalArgumentException> { value(""""unchanged":true,"content":"Unexpected body"""").writingLibrary(target, result.version) }
    }

    @Test fun anotherSourceOrUnqualifiedRevisionCannotBecomeTheCurrentDocument() {
        val target = target()
        val valid = """{"library":"${target.library}","source_digest":"${target.sourceDigest}","file":"file-current","version":3,"content":""}"""
        val changes = listOf("\"library-doc\"" to "\"other-library\"", "\"${target.sourceDigest}\"" to "\"${"b".repeat(64)}\"",
            "\"file-current\"" to "\"invalid/file\"", "\"version\":3" to "\"version\":-1", "\"version\":3" to "\"version\":1.5",
            "\"version\":3" to "\"version\":9007199254740992", "\"version\":3" to "\"version\":\"3\"", "\"content\":\"\"" to "\"content\":7")
        for ((old, new) in changes) assertFailsWith<IllegalArgumentException>(new) { packet(valid.replace(old, new)).writingLibrary(target, null) }
        assertEquals("", packet(valid).writingLibrary(target, null).content)
    }

    @Test fun previewsKeepBoundedPrefixAndFullDocumentTypesSeparate() {
        val target = target()
        fun value(extra: String) = packet("""{"library":"${target.library}","source_digest":"${target.sourceDigest}","file":"file-current","version":3,$extra}""")
        val result = value(""""preview":true,"truncated":true,"content":"Current prefix"""").writingLibraryPreview(target, null)
        assertTrue(result.truncated); assertEquals("Current prefix", result.content)
        assertFailsWith<IllegalArgumentException> { value(""""preview":true,"truncated":true,"content":"Current prefix"""").writingLibrary(target, null) }
        assertFailsWith<IllegalArgumentException> { value(""""content":"Full body"""").writingLibraryPreview(target, null) }
        assertFailsWith<IllegalArgumentException> { value(""""preview":true,"content":"Missing truncation fact"""").writingLibraryPreview(target, null) }
        assertFailsWith<IllegalArgumentException> { value(""""preview":true,"truncated":false,"content":"${"🛠".repeat(WRITING_PREVIEW_BYTES / 4 + 1)}"""").writingLibraryPreview(target, null) }
        val unchanged = value(""""preview":true,"unchanged":true""").writingLibraryPreview(target, result.version)
        assertNull(unchanged.content)
        assertFailsWith<IllegalArgumentException> { value(""""preview":true,"unchanged":true""").writingLibraryPreview(target, null) }
    }
}
