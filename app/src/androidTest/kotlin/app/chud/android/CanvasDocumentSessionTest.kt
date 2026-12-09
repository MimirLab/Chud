package app.chud.android

import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CanvasDocumentSessionTest {
    private val target = CanvasTarget("00000000-0000-4000-8000-000000000089", "head", "receipt", "receipt-message",
        "call", "call-message", "canvas-a", "a".repeat(64))
    private fun body(source: CanvasTarget = target, text: String = "Canonical body", title: String = "Workshop") =
        CanvasDocument(source.document, title, "document", writingBodyDigest(text), text)

    @Test fun refreshKeepsAnUnchangedBodyUpdatesItsTitleAndWithdrawsDeniedContent() = runBlocking {
        withContext(Dispatchers.Main) {
            val knowns = mutableListOf<String?>(); var failure: Int? = null
            val session = CanvasDocumentSession { _, known ->
                knowns += known; failure?.let { throw ProviderReadFailure(it) }
                body(title = if (known == null) "Workshop" else "Revised title").let { if (known != null) it.copy(content = null) else it }
            }
            session.bind(target); session.refresh()
            assertEquals("Canonical body", session.observation?.content)
            session.bind(target.copy(head = "new-head")); session.refresh()
            assertEquals(listOf(null, writingBodyDigest("Canonical body")), knowns)
            assertEquals("Revised title", session.observation?.title)
            assertEquals("Canonical body", session.observation?.content)
            failure = 503; session.refresh()
            assertEquals("Canonical body", session.observation?.content); assertTrue(session.error!!.contains("last loaded"))
            for (code in listOf(401, 403, 404, 409, 410, 413, 423)) {
                failure = null; session.refresh(); assertNotNull(session.observation)
                failure = code; session.refresh(); assertNull("Denied body remained for $code", session.observation)
            }
            failure = null; session.refresh()
            session.bind(target.copy(sourceDigest = "b".repeat(64))); session.refresh()
            assertEquals(writingBodyDigest("Canonical body"), knowns.last())
            session.bind(target.copy(message = "another-message"))
            assertNull(session.observation); assertNull(session.error)
            session.bind(null); session.refresh(); assertFalse(session.busy)
        }
    }

    @Test fun oldBodiesFailuresAndFinalizersCannotEscapeTheirDocumentVisit() = runBlocking {
        withContext(Dispatchers.Main) {
            for (failOld in listOf(false, true)) {
                val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
                val session = CanvasDocumentSession { source, _ ->
                    if (source.document == target.document) withContext(NonCancellable) {
                        entered.complete(Unit); release.await()
                        if (failOld) throw ProviderReadFailure(403)
                        body()
                    } else body(source, "New body")
                }
                session.bind(target); val old = launch { session.refresh() }
                withTimeout(5_000) { entered.await() }
                session.bind(target.copy(document = "canvas-b")); session.refresh()
                assertEquals("New body", session.observation?.content)
                release.complete(Unit); old.join()
                assertEquals("New body", session.observation?.content); assertNull(session.error); assertFalse(session.busy)
                session.bind(null); assertNull(session.observation)
            }
        }
    }

    @Test fun cancelledAndMalformedRefreshesCannotInventACompleteObservation() = runBlocking {
        withContext(Dispatchers.Main) {
            var calls = 0; val entered = CompletableDeferred<Unit>()
            val session = CanvasDocumentSession { _, _ ->
                when (++calls) {
                    1 -> body().copy(content = null)
                    2 -> body()
                    else -> { entered.complete(Unit); awaitCancellation() }
                }
            }
            session.bind(target); session.refresh(); assertNull(session.observation); assertNotNull(session.error)
            session.refresh(); assertEquals("Canonical body", session.observation?.content)
            val active = launch { session.refresh() }; withTimeout(5_000) { entered.await() }
            active.cancelAndJoin(); assertFalse(session.busy); assertNull(session.error)
            assertEquals("Canonical body", session.observation?.content)
            session.bind(null); assertNull(session.observation)
        }
    }
}
