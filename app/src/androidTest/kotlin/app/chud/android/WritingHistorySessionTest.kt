package app.chud.android

import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class WritingHistorySessionTest {
    private val target = WritingLibraryTarget("00000000-0000-4000-8000-000000000086", "head", "node", "message", "doc", "library-doc", "a".repeat(64))
    private val version = WritingLibraryVersion("file-old", 1)
    private val page = WritingLibraryHistory(listOf(WritingLibraryRevision(version, false)), "older")
    @Test fun historyUsesOnlyTheSelectedPageAndRetainsOneBody() = runBlocking { withContext(Dispatchers.Main) {
        val cursors = mutableListOf<String?>(); var reads = 0
        val session = WritingHistorySession({ _, cursor -> cursors += cursor; page }, { _, cursor, selected ->
            assertEquals("older", cursor); reads++; WritingLibraryHistorical(selected, "Old text")
        })
        session.bind(target); session.load(); assertEquals(listOf<String?>(null), cursors); assertEquals(0, reads)
        session.open(version.copy(file = "unlisted")); assertEquals(0, reads)
        session.load("older"); session.open(version); assertEquals("Old text", session.body?.content)
        session.cancelPending(); assertEquals("Old text", session.body?.content); assertNotNull(session.page)
        session.closeBody(); assertNull(session.body); assertNotNull(session.page)
        session.bind(null); assertNull(session.page); assertNull(session.body); assertNull(session.selected)
    } }
    @Test fun lateBodiesAndFailuresCannotEnterANewVisitOrUndoItsBusyState() = runBlocking { withContext(Dispatchers.Main) {
        for (fail in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val session = WritingHistorySession({ _, _ -> page }, { _, _, selected -> withContext(NonCancellable) {
                entered.complete(Unit); release.await()
                if (fail) throw ProviderReadFailure(403)
                WritingLibraryHistorical(selected, "Old body")
            } })
            session.bind(target); session.load(); val old = launch { session.open(version) }; withTimeout(5_000) { entered.await() }
            session.bind(target.copy(key = "other", library = "other-library")); session.load()
            release.complete(Unit); old.join()
            assertNull(session.body); assertNull(session.error); assertNotNull(session.page); assertFalse(session.busy)
        }
    } }
    @Test fun denialRetractsMembershipAndCancelledReadsLeaveNoHistoricalBody() = runBlocking { withContext(Dispatchers.Main) {
        var code = 403
        val entered = CompletableDeferred<Unit>()
        val session = WritingHistorySession({ _, _ -> page }, { _, _, _ ->
            if (code != 0) throw ProviderReadFailure(code)
            entered.complete(Unit); awaitCancellation()
        })
        session.bind(target); session.load(); session.open(version)
        assertNull(session.page); assertNull(session.body); assertNotNull(session.error)
        session.load(); code = 0
        val pending = launch { session.open(version) }; withTimeout(5_000) { entered.await() }; pending.cancelAndJoin()
        assertNull(session.body); assertFalse(session.busy)
        session.bind(target.copy(sourceDigest = "b".repeat(64)))
        assertNull(session.page); assertNull(session.selected)
    } }
}
