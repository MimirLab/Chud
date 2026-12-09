package app.chud.core.provider

import kotlin.test.*

class WritingLibraryHistoryTest {
    private val target = WritingLibraryTarget("00000000-0000-4000-8000-000000000086", "head", "node", "message", "doc", "library-doc", "a".repeat(64))
    private fun packet(fields: String) = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"library":"library-doc","source_digest":"${target.sourceDigest}",$fields}}""")
    private val row = """{"file":"file-2","version":2,"current":true}"""
    @Test fun pagesRetainOnlyUsableVersionsAndPagination() {
        val value = packet(""""items":[$row,{"file":"file-1","version":1,"current":false}],"cursor":"older"""").writingLibraryHistory(target, null)
        assertEquals(listOf(2L, 1L), value.items.map { it.version.number })
        assertTrue(value.items.first().current); assertFalse(value.items.last().current); assertEquals("older", value.nextCursor)
        assertEquals(emptyList(), packet(""""items":[],"cursor":null""").writingLibraryHistory(target, null).items)
        val reused = packet(""""items":[$row,{"file":"file-2","version":1,"current":false}]""").writingLibraryHistory(target, null)
        assertEquals(2, reused.items.size) // Content-file reuse does not merge distinct revisions.
    }
    @Test fun malformedAmbiguousAndUnboundedPagesCannotBecomeHistory() {
        for (fields in listOf("\"items\":[$row,$row]", "\"items\":[$row],\"cursor\":\"same\"", "\"items\":[],\"cursor\":\"older\"",
            "\"items\":[$row],\"cursor\":7", "\"items\":[$row],\"cursor\":\"\"",
            """"items":[${(1..21).joinToString(",") { """{"file":"file-$it","version":$it,"current":false}""" }}]""")) {
            assertFailsWith<IllegalArgumentException>(fields) { packet(fields).writingLibraryHistory(target, "same") }
        }
        for ((a, b) in listOf("\"version\":2" to "\"version\":1.5", "\"version\":2" to "\"version\":\"2\"",
            "\"file-2\"" to "\"invalid/file\"", "\"current\":true" to "\"current\":\"true\"")) {
            assertFailsWith<IllegalArgumentException>(b) { packet("\"items\":[${row.replace(a,b)}]").writingLibraryHistory(target, null) }
        }
        assertFailsWith<IllegalArgumentException> { packet("\"items\":[$row]").writingLibraryHistory(target.copy(library = "other"), null) }
        assertFailsWith<IllegalArgumentException> { packet("\"items\":[$row]").writingLibraryHistory(target.copy(sourceDigest = "b".repeat(64)), null) }
    }
    @Test fun historicalTextIsExactAndCannotSupplyACurrentEditorObservation() {
        val selected = WritingLibraryVersion("file-1", 1)
        val value = packet(""""historical":true,"file":"file-1","version":1,"content":"Saved old text"""")
        assertEquals("Saved old text", value.writingLibraryHistorical(target, selected).content)
        assertFailsWith<IllegalArgumentException> { value.writingLibrary(target, null) }
        assertFailsWith<IllegalArgumentException> { value.writingLibraryPreview(target, null) }
        assertFailsWith<IllegalArgumentException> { value.writingLibraryHistorical(target, selected.copy(file = "other")) }
        assertFailsWith<IllegalArgumentException> { value.writingLibraryHistorical(target, selected.copy(number = 2)) }
        assertFailsWith<IllegalArgumentException> { packet(""""file":"file-1","version":1,"content":"Unqualified"""").writingLibraryHistorical(target, selected) }
    }
}
