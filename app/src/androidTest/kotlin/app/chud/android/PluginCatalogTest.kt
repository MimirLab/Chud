package app.chud.android

import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PluginCatalogTest {
    private val plugin = ProviderPlugin("synthetic", "Synthetic plugin", null, true, "ENABLED", false)
    private suspend fun until(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }
    private fun run(test: suspend CoroutineScope.() -> Unit) = runBlocking { withContext(Dispatchers.Main) {
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { jobs.test() } finally { jobs.cancel() }
    } }
    @Test fun inventoryWalksEveryPageAndRetainsTheLastCompleteListOnFailure() = run {
        var fail = false
        val calls = mutableListOf<String?>()
        val feed = object : ProjectFixtureFeed() {
            override suspend fun plugins(scope: String, cursor: String?): ProviderCursorPage<ProviderPlugin> {
                calls += cursor
                if (fail && cursor != null) throw ProviderReadFailure(503)
                return if (cursor == null) ProviderCursorPage(listOf(plugin), "second")
                    else ProviderCursorPage(listOf(plugin.copy(id = "second")), null)
            }
        }
        val catalog = PluginCatalog(feed, this) { error("Unexpected invalidation") }
        catalog.bind(feed.account, 1); catalog.refresh(); until { !catalog.refreshing }
        assertEquals(listOf(null, "second"), calls)
        assertEquals(2, catalog.items?.size)
        fail = true; catalog.refresh(); until { !catalog.refreshing }
        assertEquals(2, catalog.items?.size); assertNotNull(catalog.error)
    }
    @Test fun staleScopeFailuresCannotInvalidateOrReplaceAnotherAccount() = run {
        val release = CompletableDeferred<Unit>()
        val invalidations = mutableListOf<Int>()
        val feed = object : ProjectFixtureFeed() {
            override suspend fun plugins(scope: String, cursor: String?): ProviderCursorPage<ProviderPlugin> {
                if (scope == account) withContext(NonCancellable) { release.await(); throw ProviderReadFailure(401) }
                return ProviderCursorPage(listOf(plugin.copy(id = "new-account")), null)
            }
        }
        val catalog = PluginCatalog(feed, this, invalidations::add)
        catalog.bind(feed.account, 1); catalog.refresh()
        catalog.bind("b".repeat(64), 2); catalog.refresh(); until { !catalog.refreshing }
        release.complete(Unit); delay(20)
        assertEquals("new-account", catalog.items?.single()?.id); assertTrue(invalidations.isEmpty())
    }
    @Test fun aCyclicCursorDoesNotPublishAPartialInventoryAsComplete() = run {
        val feed = object : ProjectFixtureFeed() {
            override suspend fun plugins(scope: String, cursor: String?) = ProviderCursorPage(listOf(plugin), "cycle")
        }
        val catalog = PluginCatalog(feed, this) { error("Unexpected invalidation") }
        catalog.bind(feed.account, 1); catalog.refresh(); until { !catalog.refreshing }
        assertNull(catalog.items); assertNotNull(catalog.error)
    }
}
