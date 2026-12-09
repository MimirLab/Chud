package app.chud.android

import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.text.TextRange
import android.content.Context
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal open class ProjectFixtureFeed : FixtureFeed() {
    val account = "a".repeat(64)
    override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(account, emptyList(), null)
    override suspend fun models(scope: String) = emptyList<ProviderModel>()
    override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected thread read")
}

class ProjectDirectoryTest {
    private fun project(n: Int) = ProviderProject("g-p-" + n.toString(16).padStart(32, '0'), "Synthetic folder $n")
    private fun chat(n: Int, title: String = "Synthetic chat $n") = ProviderConversation("00000000-0000-0000-0000-" + n.toString().padStart(12, '0'), title)
    private suspend fun until(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }
    private fun run(test: suspend CoroutineScope.() -> Unit) = runBlocking {
        withContext(Dispatchers.Main) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try { jobs.test() } finally { jobs.cancel() }
        }
    }

    @Test fun walksAllProjectPagesAndCoalescesConcurrentRefreshes() = run {
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<String?>()
        val feed = object : ProjectFixtureFeed() {
            override suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject> {
                calls += cursor
                if (cursor == null) release.await()
                return when (cursor) {
                    null -> ProviderCursorPage(listOf(project(1), project(2)), "page-2")
                    "page-2" -> ProviderCursorPage(listOf(project(2), project(3), project(4)), "page-3")
                    "page-3" -> ProviderCursorPage(listOf(project(5), project(6)), null)
                    else -> error("Unexpected cursor")
                }
            }
        }
        val directory = ProjectDirectory(feed, this) { error("No invalidation expected") }
        directory.bind(feed.account, 1)
        directory.refreshProjects(); directory.refreshProjects()
        assertEquals(listOf<String?>(null), calls)
        release.complete(Unit)
        until { !directory.projects.refreshing }
        assertEquals(listOf(null, "page-2", "page-3"), calls)
        assertEquals((1..6).map(::project), directory.projects.snapshot.items)
        assertEquals(3, directory.projects.snapshot.pages)
        assertNull(directory.projects.snapshot.nextCursor)
    }

    @Test fun cachedTailRemainsUntilFreshPaginationCompletesAndErrorsDoNotClaimAnEmptyList() = run {
        var refresh = false
        val release = CompletableDeferred<Unit>()
        val feed = object : ProjectFixtureFeed() {
            override suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject> {
                if (refresh && cursor == "second") { release.await(); throw ProviderReadFailure(503) }
                return if (cursor == null) ProviderCursorPage(listOf(project(1)), "second") else ProviderCursorPage(listOf(project(6)), null)
            }
        }
        val directory = ProjectDirectory(feed, this) { error("No invalidation expected") }
        directory.bind(feed.account, 1); directory.refreshProjects()
        until { !directory.projects.refreshing }
        refresh = true; directory.refreshProjects()
        assertEquals(listOf(project(1), project(6)), directory.projects.snapshot.items)
        release.complete(Unit)
        until { !directory.projects.refreshing }
        assertNotNull(directory.projects.error)
        assertEquals(listOf(project(1), project(6)), directory.projects.snapshot.items)
        assertTrue(directory.projects.snapshot.loaded)
    }

    @Test fun eachProjectRetainsItsOwnLoadedPagesAndRefreshesThatDepthWithFreshCursors() = run {
        val calls = mutableListOf<Pair<String, String?>>()
        var updated = false
        val feed = object : ProjectFixtureFeed() {
            override suspend fun projectThreads(id: String, scope: String, cursor: String?): ProviderCursorPage<ProviderConversation> {
                calls += id to cursor
                val base = if (id == project(1).id) 1 else 5
                return if (cursor == null) ProviderCursorPage(listOf(chat(base, if (updated) "Updated" else "Original")), if (updated) "new-second" else "old-second")
                else ProviderCursorPage(listOf(chat(base + 1)), "third")
            }
        }
        val directory = ProjectDirectory(feed, this) { error("No invalidation expected") }
        directory.bind(feed.account, 1)
        directory.refreshChats(project(1).id)
        until { !directory.chats(project(1).id).refreshing }
        directory.moreChats(project(1).id)
        until { !directory.chats(project(1).id).refreshing }
        directory.refreshChats(project(2).id)
        until { !directory.chats(project(2).id).refreshing }
        assertEquals(2, directory.chats(project(1).id).snapshot.items.size)
        assertEquals(1, directory.chats(project(2).id).snapshot.items.size)
        updated = true; calls.clear(); directory.refreshChats(project(1).id)
        until { !directory.chats(project(1).id).refreshing }
        assertEquals(listOf(project(1).id to null, project(1).id to "new-second"), calls)
        assertEquals("Updated", directory.chats(project(1).id).snapshot.items.first().title)
        assertEquals("Original", directory.chats(project(2).id).snapshot.items.first().title)
    }

    @Test fun repeatedCursorStaysAnExplicitPartialFailureAndCanBeRetried() = run {
        var valid = false
        val feed = object : ProjectFixtureFeed() {
            override suspend fun projects(scope: String, cursor: String?) = ProviderCursorPage(listOf(project(if (cursor == null) 1 else 2)), if (cursor == null || !valid) "again" else null)
        }
        val directory = ProjectDirectory(feed, this) { error("No invalidation expected") }
        directory.bind(feed.account, 1); directory.refreshProjects()
        until { !directory.projects.refreshing }
        assertNotNull(directory.projects.error)
        assertEquals("again", directory.projects.snapshot.nextCursor)
        valid = true; directory.refreshProjects()
        until { !directory.projects.refreshing }
        assertNull(directory.projects.error)
        assertNull(directory.projects.snapshot.nextCursor)
        assertEquals(2, directory.projects.snapshot.items.size)
    }

    @Test fun aLateReadFromAnOldGenerationCannotPublishOrInvalidateTheNewWorkspace() = run {
        val release = CompletableDeferred<Unit>()
        val invalidations = mutableListOf<Int>()
        val feed = object : ProjectFixtureFeed() {
            override suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject> {
                if (scope == account) withContext(NonCancellable) { release.await(); throw ProviderReadFailure(401) }
                return ProviderCursorPage(listOf(project(9)), null)
            }
        }
        val directory = ProjectDirectory(feed, this, invalidated = invalidations::add)
        directory.bind(feed.account, 1); directory.refreshProjects()
        directory.bind("b".repeat(64), 2); directory.refreshProjects()
        until { !directory.projects.refreshing }
        release.complete(Unit); delay(20)
        assertEquals(listOf(project(9)), directory.projects.snapshot.items)
        assertTrue(invalidations.isEmpty())
    }

    @Test fun aLockedProjectDoesNotInvalidateTheAccountOrBlockOtherProjectCapabilities() = run {
        val invalidations = mutableListOf<Int>()
        val feed = object : ProjectFixtureFeed() {
            override suspend fun projectDetails(scope: String, id: String): ProviderProjectDetails {
                if (id == project(1).id) throw ProviderReadFailure(423)
                return ProviderProjectDetails(project(2), "global", true, true, true)
            }
        }
        val directory = ProjectDirectory(feed, this, invalidated = invalidations::add)
        directory.bind(feed.account, 1)
        directory.refreshDetails(project(1).id); directory.refreshDetails(project(2).id)
        until { !directory.availability(project(1).id).refreshing && !directory.availability(project(2).id).refreshing }
        assertEquals(423, directory.availability(project(1).id).code)
        assertTrue(directory.availability(project(1).id).unavailable)
        assertTrue(directory.availability(project(2).id).details?.supportsWork == true)
        assertTrue(invalidations.isEmpty())
    }

    @Test fun encryptedMetadataRoundTripsAndCannotBeReadUnderAnotherWorkspaceOrAfterCorruption() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = "project-fixture-${UUID.randomUUID()}"
        val root = File(context.noBackupFilesDir, directory)
        try {
            val cache = ProjectCacheStore(context, directory)
            val account = "a".repeat(64)
            val saved = CachedProjects(ProjectSnapshot(listOf(project(6)), null, 1), mapOf(project(6).id to ProjectSnapshot(listOf(chat(1)), "next", 2, setOf("first"))), mapOf(project(6).id to ProviderProjectDetails(project(6), "global", true, true, true)))
            cache.save(account, saved)
            assertEquals(saved, cache.load(account))
            val bytes = File(root, "$account.bin").readBytes()
            assertFalse(bytes.toString(Charsets.UTF_8).contains("Synthetic"))
            val other = "b".repeat(64)
            File(root, "$other.bin").writeBytes(bytes)
            assertNull(cache.load(other))
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            File(root, "$account.bin").writeBytes(bytes)
            assertNull(cache.load(account))
        } finally { root.deleteRecursively() }
    }

    @Test fun hydrationPrecedesRefreshSoTheCachedTailDoesNotDisappearBehindAFirstFreshPage() = run {
        val disk = CompletableDeferred<Unit>()
        val network = CompletableDeferred<Unit>()
        var calls = 0
        val cached = CachedProjects(ProjectSnapshot(listOf(project(1), project(6)), null, 2, setOf("old-second")), emptyMap())
        val cache = object : ProjectCache {
            override suspend fun load(scope: String): CachedProjects? { disk.await(); return cached }
            override suspend fun save(scope: String, value: CachedProjects) {}
        }
        val feed = object : ProjectFixtureFeed() {
            override suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject> {
                calls++
                if (cursor == null) return ProviderCursorPage(listOf(project(1)), "new-second")
                network.await()
                return ProviderCursorPage(listOf(project(7)), null)
            }
        }
        val directory = ProjectDirectory(feed, this, cache) { error("No invalidation expected") }
        directory.bind(feed.account, 1); directory.refreshProjects()
        assertEquals(0, calls)
        disk.complete(Unit)
        until { calls == 2 }
        assertEquals(cached.projects.items, directory.projects.snapshot.items)
        network.complete(Unit)
        until { !directory.projects.refreshing }
        assertEquals(listOf(project(1), project(7)), directory.projects.snapshot.items)
    }

    @Test fun confirmedConversationChangeRejectsAnOlderReadAndItsFinalizerCannotClearANewerRefresh() = run {
        val old = CompletableDeferred<Unit>()
        val latest = CompletableDeferred<Unit>()
        var calls = 0
        val feed = object : ProjectFixtureFeed() {
            override suspend fun projectThreads(id: String, scope: String, cursor: String?): ProviderCursorPage<ProviderConversation> {
                calls++
                return when (calls) {
                    1 -> ProviderCursorPage(listOf(chat(1, "Original")), null)
                    2 -> withContext(NonCancellable) { old.await(); ProviderCursorPage(listOf(chat(1, "Stale")), null) }
                    else -> { latest.await(); ProviderCursorPage(listOf(chat(1, "Latest provider title")), null) }
                }
            }
        }
        val directory = ProjectDirectory(feed, this) { error("No invalidation expected") }
        directory.bind(feed.account, 1)
        directory.refreshChats(project(1).id)
        until { !directory.chats(project(1).id).refreshing }
        directory.refreshChats(project(1).id)
        directory.updateConversation(chat(1).id, chat(1, "Confirmed rename"))
        directory.refreshChats(project(1).id)
        old.complete(Unit); delay(20)
        assertTrue(directory.chats(project(1).id).refreshing)
        assertEquals("Confirmed rename", directory.chats(project(1).id).snapshot.items.single().title)
        latest.complete(Unit)
        until { !directory.chats(project(1).id).refreshing }
        assertEquals("Latest provider title", directory.chats(project(1).id).snapshot.items.single().title)
    }

    @Test fun initiallyUnconnectedEditorKeepsItsSelectionButAnAccountChangeCannotCarryPriorText() = run {
        val home = HomePromptSession()
        val initial = home.forAccount(null)
        initial.edit { replace(0, length, "A synthetic unfinished draft"); selection = TextRange(2, 11) }
        assertSame(initial, home.forAccount("a".repeat(64)))
        assertEquals(TextRange(2, 11), initial.selection)
        val changed = home.forAccount("b".repeat(64))
        assertNotSame(initial, changed)
        assertTrue(changed.text.isEmpty())
        changed.edit { replace(0, length, "Second workspace draft") }
        val signedOut = home.forAccount(null)
        assertTrue(signedOut.text.isEmpty())
        assertNotSame(changed, signedOut)
        signedOut.edit { replace(0, length, "An explicitly new unconnected draft") }
        assertSame(signedOut, home.forAccount("c".repeat(64)))
    }
}
