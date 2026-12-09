package app.chud.android

import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ComposerToolDirectoryTest {
    private val target = ComposerToolsTarget("synthetic-model", null, false, false)
    private fun tools(target: ComposerToolsTarget = this.target, title: String = "Web search") = ProviderComposerTools(target,
        listOf(ProviderComposerTool("search", title, null, true, null)))
    private suspend fun until(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }
    private fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking { withContext(Dispatchers.Main) {
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { jobs.block() } finally { jobs.cancel() }
    } }
    @Test fun cachedControlsStayVisibleDuringRefreshAndRepeatedMenuOpenDoesNotReload() = run {
        val release = CompletableDeferred<Unit>(); var reads = 0
        val source = object : ProjectFixtureFeed() {
            override suspend fun cachedComposerTools(scope: String) = tools()
            override suspend fun composerTools(scope: String, target: ComposerToolsTarget): ProviderComposerTools { reads++; release.await(); return tools(target, "Fresh web search") }
        }
        val directory = ComposerToolDirectory(source, this); directory.bind(source.account, 1); directory.select(target)
        until { reads == 1 }; assertEquals("Web search", directory.snapshot?.tools?.single()?.title); assertTrue(directory.busy)
        release.complete(Unit); until { !directory.busy }; assertEquals("Fresh web search", directory.snapshot?.tools?.single()?.title)
        directory.refresh(); directory.select(target); assertEquals(1, reads)
    }
    @Test fun lateOldAccountResultsCannotReplaceTheCurrentOwnerOrItsBusyState() = run {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val source = object : ProjectFixtureFeed() {
            override suspend fun composerTools(scope: String, target: ComposerToolsTarget): ProviderComposerTools {
                if (scope == account) withContext(NonCancellable) { entered.complete(Unit); release.await() }
                return tools(target, if (scope == account) "Old account" else "Current account")
            }
        }
        val directory = ComposerToolDirectory(source, this); directory.bind(source.account, 1); directory.select(target); entered.await()
        directory.bind("b".repeat(64), 2); directory.select(target); until { !directory.busy }
        assertEquals("Current account", directory.snapshot?.tools?.single()?.title)
        release.complete(Unit); delay(30)
        assertEquals("Current account", directory.snapshot?.tools?.single()?.title); assertNull(directory.error)
    }
    @Test fun transientRefreshKeepsTheLastControlsButAccessDenialWithdrawsThem() = run {
        var failure: Int? = null
        val source = object : ProjectFixtureFeed() {
            override suspend fun composerTools(scope: String, target: ComposerToolsTarget): ProviderComposerTools { failure?.let { throw ProviderReadFailure(it) }; return tools(target) }
        }
        val directory = ComposerToolDirectory(source, this); directory.bind(source.account, 1); directory.select(target); until { !directory.busy }
        failure = 503; directory.refresh(true); until { !directory.busy }; assertNotNull(directory.snapshot)
        failure = 403; directory.refresh(true); until { !directory.busy }; assertNull(directory.snapshot); assertNotNull(directory.error)
    }
    @Test fun aLateDiskSnapshotCannotRestoreControlsAfterFreshAccessDenial() = run {
        val release = CompletableDeferred<Unit>(); var loaded = false
        val source = object : ProjectFixtureFeed() {
            override suspend fun cachedComposerTools(scope: String): ProviderComposerTools { release.await(); loaded = true; return tools() }
            override suspend fun composerTools(scope: String, target: ComposerToolsTarget): ProviderComposerTools = throw ProviderReadFailure(403)
        }
        val directory = ComposerToolDirectory(source, this); directory.bind(source.account, 1); directory.select(target); until { !directory.busy }
        assertNull(directory.snapshot); release.complete(Unit); until { loaded }; delay(20)
        assertNull("Old disk controls resurrected after access denial", directory.snapshot)
    }
}
