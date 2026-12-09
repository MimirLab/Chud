package app.chud.core

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScopedHistoryReplayTest {
    private val scope = ConversationKey("test-account", "test-workspace", "test-thread")
    private val originalCitation = """{"type":"tool_extension","content":"  Synthetic citation  ","offset":5}"""
    private val root = message("root", null)
    private val earlier = message("earlier", "root")
    private val selected = message("selected", "earlier", ConversationBlock("unknown", originalCitation))
    private val alternate = message("alternate", "earlier")

    @Test
    fun streamsSelectedAncestryAndRetainsOtherBranchesAndRawBlocks() = runBlocking {
        val pages = source(
            HistoryPage(scope, selected.id, null, "second", listOf(selected, alternate)),
            HistoryPage(scope, selected.id, "second", null, listOf(root, earlier, selected)),
        )
        val (partial, complete) = pages.history(scope).toList()
        assertFalse(partial.arePagesComplete)
        assertFalse(partial.isSelectedAncestryComplete)
        assertEquals(listOf("selected"), partial.selectedAncestry.map { it.id })
        assertTrue(complete.arePagesComplete)
        assertTrue(complete.isSelectedAncestryComplete)
        assertEquals(listOf("root", "earlier", "selected"), complete.selectedAncestry.map { it.id })
        assertEquals(setOf("root", "earlier", "selected", "alternate"), complete.messages.map { it.id }.toSet())
        assertEquals(originalCitation, complete.selectedAncestry.last().blocks.single().originalPayload)
    }

    @Test
    fun leavesAnInterruptedFeedIncomplete() = runBlocking {
        val feed = source(HistoryPage(scope, root.id, null, "resume", listOf(root)))
        val partial = feed.history(scope).toList().single()
        assertTrue(partial.isSelectedAncestryComplete)
        assertFalse(partial.arePagesComplete)
        assertEquals("resume", partial.nextCursor)
    }

    @Test
    fun refusesWrongScopeAndOutOfOrderPages() = runBlocking {
        val first = HistoryPage(scope, root.id, null, "second", listOf(root))
        val wrongScope = HistoryPage(scope.copy(workspace = "other"), root.id, "second", null, emptyList())
        assertFailsWith<IllegalArgumentException> { source(first, wrongScope).history(scope).toList() }
        val outOfOrder = HistoryPage(scope, root.id, "third", null, emptyList())
        assertFailsWith<IllegalArgumentException> { source(first, outOfOrder).history(scope).toList() }
        Unit
    }

    @Test
    fun syntheticScopeIsCheckedBeforeInvokingThePageSource() = runBlocking {
        var requests = 0
        val probe = ScopedHistoryProbe(scope) {
            requests += 1
            flowOf(HistoryPage(scope, root.id, null, null, listOf(root)))
        }
        assertFailsWith<IllegalArgumentException> {
            probe.history(scope.copy(account = "different-account")).toList()
        }
        assertFailsWith<IllegalArgumentException> {
            probe.history(scope.copy(conversation = "different-thread")).toList()
        }
        assertEquals(0, requests)
        assertEquals(listOf(root), probe.history(scope).toList().single().selectedAncestry)
        assertEquals(1, requests)
    }

    @Test
    fun refusesMissingAncestorsCyclesAndCursorLoops() = runBlocking {
        val missing = HistoryPage(scope, selected.id, null, null, listOf(selected))
        assertFailsWith<IllegalArgumentException> { source(missing).history(scope).toList() }
        val cycle = HistoryPage(scope, root.id, null, null, listOf(root.copy(parent = root.id)))
        assertFailsWith<IllegalArgumentException> { source(cycle).history(scope).toList() }
        val first = HistoryPage(scope, root.id, null, "loop", listOf(root))
        val repeated = HistoryPage(scope, root.id, "loop", "loop", emptyList())
        assertFailsWith<IllegalArgumentException> { source(first, repeated).history(scope).toList() }
        Unit
    }

    @Test
    fun preservesASelectedAncestryAcrossFiveHundredMessages() = runBlocking {
        val all = (0 until 500).map { index ->
            message("message-$index", if (index == 0) null else "message-${index - 1}")
        }
        val reversedPages = all.reversed().chunked(50)
        val pages = reversedPages.mapIndexed { index, messages ->
            HistoryPage(
                scope,
                all.last().id,
                if (index == 0) null else "page-$index",
                if (index == reversedPages.lastIndex) null else "page-${index + 1}",
                messages,
            )
        }
        val history = source(*pages.toTypedArray()).history(scope).toList().last()
        assertEquals(all, history.selectedAncestry)
    }

    private fun source(vararg pages: HistoryPage) = ConversationPageSource { flowOf(*pages) }

    private fun message(id: String, parent: String?, vararg blocks: ConversationBlock) =
        ConversationMessage(id, "revision-$id", parent, blocks.toList())
}
