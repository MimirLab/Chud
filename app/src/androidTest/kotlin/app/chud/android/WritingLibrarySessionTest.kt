package app.chud.android

import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class WritingLibrarySessionTest {
    private val target = WritingLibraryTarget("00000000-0000-4000-8000-000000000086", "head", "node", "message", "doc", "library-doc", "a".repeat(64))
    private val version = WritingLibraryVersion("file-current", 1)

    @Test fun unchangedReadsAndChangingPreviewsKeepTheLoadedBodyButBindingChangesDoNot() = runBlocking {
        withContext(Dispatchers.Main) {
            var failure: Int? = null
            val knowns = mutableListOf<WritingLibraryVersion?>()
            val session = WritingLibrarySession { _, known ->
                knowns += known
                failure?.let { throw ProviderReadFailure(it) }
                WritingLibraryObservation(version, if (known == null) "Current document" else null)
            }
            session.bind(target); session.refresh()
            assertEquals("Current document", session.observation?.content)
            session.bind(target.copy(head = "newer-head")); session.refresh()
            assertEquals(listOf(null, version), knowns)
            assertEquals("Current document", session.observation?.content)
            failure = 503; session.refresh()
            assertEquals("Current document", session.observation?.content)
            assertTrue(session.error!!.contains("last loaded"))
            for (code in listOf(401, 403, 404, 409, 410, 423)) {
                failure = null; session.refresh(); assertNotNull(session.observation)
                failure = code; session.refresh(); assertNull("Denied document remained for $code", session.observation)
            }
            failure = null; session.refresh(); assertNotNull(session.observation)
            session.bind(target.copy(sourceDigest = "b".repeat(64)))
            assertEquals("Current document", session.observation?.content)
            session.refresh(); assertEquals(version, knowns.last())
            session.bind(target.copy(message = "another-message", sourceDigest = "b".repeat(64)))
            assertNull(session.observation)
            assertNull(session.error)
            session.bind(null); session.refresh()
            assertNull(session.observation); assertFalse(session.busy)
        }
    }

    @Test fun lateOldBodiesFailuresAndFinalizersCannotReplaceAnotherDocumentVisit() = runBlocking {
        withContext(Dispatchers.Main) {
            for (failOld in listOf(false, true)) {
                val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
                val session = WritingLibrarySession { source, _ ->
                    if (source.key == "doc") withContext(NonCancellable) {
                        entered.complete(Unit); release.await()
                        if (failOld) throw ProviderReadFailure(403)
                        WritingLibraryObservation(version, "Old body")
                    } else WritingLibraryObservation(version.copy(file = "file-next"), "New body")
                }
                session.bind(target)
                val old = launch { session.refresh() }
                withTimeout(5_000) { entered.await() }
                session.bind(target.copy(key = "next", library = "library-next")); session.refresh()
                assertEquals("New body", session.observation?.content)
                release.complete(Unit); old.join()
                assertEquals("New body", session.observation?.content)
                assertNull(session.error); assertFalse(session.busy)
                session.bind(null)
            }
        }
    }

    @Test fun stoppingAnInFlightRefreshPreservesOnlyTheAlreadyLoadedVersion() = runBlocking {
        withContext(Dispatchers.Main) {
            val entered = CompletableDeferred<Unit>()
            var calls = 0
            val session = WritingLibrarySession { _, _ ->
                if (++calls == 1) WritingLibraryObservation(version, "Loaded body") else {
                    entered.complete(Unit); awaitCancellation()
                }
            }
            session.bind(target); session.refresh()
            val refresh = launch { session.refresh() }
            withTimeout(5_000) { entered.await() }
            refresh.cancelAndJoin()
            assertFalse(session.busy); assertNull(session.error)
            assertEquals("Loaded body", session.observation?.content)
            session.bind(null); assertNull(session.observation)
        }
    }
}
