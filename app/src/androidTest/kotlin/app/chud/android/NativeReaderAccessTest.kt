package app.chud.android

import app.chud.core.ChatGptLink
import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** No provider session or durable store: these exercise the production reader/follower state. */
class NativeReaderAccessTest {
    private val id = "00000000-0000-4000-8000-000000000071"
    private val otherId = "00000000-0000-4000-8000-000000000072"
    private fun graph(account: String, conversation: String = id) = ProviderResponse.parse("""{
        "scope":"$account","payload":{"conversation_id":"$conversation","title":"Synthetic access fixture",
        "current_node":"answer","mapping":{
        "prompt":{"message":{"id":"prompt","author":{"role":"user"},"content":"Synthetic question"}},
        "answer":{"parent":"prompt","message":{"id":"answer","author":{"role":"assistant"},
        "content":"Synthetic answer","status":"finished_successfully","end_turn":true}}}}}
        """).thread(conversation)

    private open inner class Feed : ProjectFixtureFeed() {
        var failure: Int? = null
        override suspend fun thread(id: String, scope: String): ProviderThread {
            failure?.let { throw ProviderReadFailure(it) }
            return graph(scope, id)
        }
        override suspend fun sharedThread(id: String, scope: String) = thread(id, scope)
        override suspend fun sharedPost(id: String, scope: String) = thread(id, scope)
    }

    private fun run(test: suspend CoroutineScope.() -> Unit): Unit = runBlocking {
        withContext(Dispatchers.Main) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try { jobs.test() } finally { jobs.cancel() }
        }
    }
    private suspend fun await(test: () -> Boolean) = withTimeout(5_000) { while (!test()) delay(5) }
    private suspend fun ready(feed: Feed, jobs: CoroutineScope): NativeWorkspaceState {
        val workspace = NativeWorkspaceState(feed, jobs)
        workspace.refresh(); await { !workspace.loading && workspace.accountScope == feed.account }
        workspace.open(ProviderConversation(id, "Synthetic access fixture")); await { !workspace.loading }
        assertNotNull(workspace.thread)
        return workspace
    }

    @Test fun deniedMissingAndLockedRefreshesRemoveTheTranscriptUntilAFreshReadSucceeds() = run {
        val feed = Feed()
        val workspace = ready(feed, this)
        val generation = workspace.workspaceGeneration
        for (code in listOf(403, 404, 423)) {
            feed.failure = code; workspace.reloadThread(); await { !workspace.loading }
            assertNull("Old transcript remained after $code", workspace.thread)
            assertFalse(workspace.isFollowingTarget(feed.account, generation, id))
            assertNotNull(workspace.error)
            assertEquals(id, workspace.selected?.id)
            assertEquals(feed.account, workspace.accountScope)
            assertEquals(generation, workspace.workspaceGeneration)
            assertFalse(workspace.needsSignIn)
            // A queued late follower snapshot is not new access authority.
            workspace.updateFollowingThread(feed.account, generation, graph(feed.account))
            assertNull(workspace.thread)
            feed.failure = null; workspace.reloadThread(); await { !workspace.loading }
            assertEquals(id, workspace.thread?.id)
            assertNull(workspace.error)
        }
    }

    @Test fun sharedReadersApplyDenialToTheirOwnDestination() = run {
        val feed = Feed()
        val workspace = ready(feed, this)
        for (link in listOf(ChatGptLink.SharedConversation(id, null), ChatGptLink.SharedPost(id))) {
            feed.failure = null; workspace.followDestination(link); await { !workspace.loading }
            assertNotNull(workspace.thread)
            feed.failure = 404; workspace.reloadThread(); await { !workspace.loading }
            assertNull(workspace.thread)
            assertEquals(link, workspace.selected?.link)
            assertEquals(feed.account, workspace.accountScope)
        }
    }

    @Test fun networkRateLimitAndServerFailuresKeepTheUsableTranscript() = run {
        val feed = Feed()
        val workspace = ready(feed, this)
        val original = workspace.thread
        for (code in listOf(0, 429, 503)) {
            feed.failure = code; workspace.reloadThread(); await { !workspace.loading }
            assertSame(original, workspace.thread)
            assertNotNull(workspace.error)
            assertTrue(workspace.isFollowingTarget(feed.account, workspace.workspaceGeneration, id))
        }
    }

    @Test fun anOldNoncancellableDenialCannotClearANewerReader() = run {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val feed = object : Feed() {
            var held = false
            override suspend fun thread(id: String, scope: String): ProviderThread {
                if (held && id == this@NativeReaderAccessTest.id) return withContext(NonCancellable) {
                    entered.complete(Unit); release.await(); finished.complete(Unit); throw ProviderReadFailure(403)
                }
                return super.thread(id, scope)
            }
        }
        try {
            val workspace = ready(feed, this)
            feed.held = true; workspace.reloadThread(); entered.await()
            workspace.open(ProviderConversation(otherId, "Newer reader")); await { !workspace.loading }
            release.complete(Unit); finished.await(); yield()
            assertEquals(otherId, workspace.thread?.id)
            assertNull(workspace.error)
        } finally { release.complete(Unit) }
    }

    @Test fun aFollowerGraphDenialStopsObservationAndDiscardsItsPreview() = run {
        val release = CompletableDeferred<Unit>()
        var follows = 0
        val feed = object : Feed() {
            override val followsConversations = true
            override suspend fun streamStatus(id: String, scope: String) = ProviderStreamStatus.STREAMING
            override suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                follows++; observe(TurnStreamEvent.Connected)
                observe(TurnStreamEvent.Message(id, graph(account).visibleMessages().last()))
                release.await()
                failure = 403
                return TurnStreamEnd(false, "done")
            }
        }
        val workspace = ready(feed, this)
        val follower = NativeConversationFollower(workspace, 10, 20)
        val watching = launch { follower.watch(feed.account, workspace.workspaceGeneration, id) }
        try {
            await { follower.messages.isNotEmpty() }
            release.complete(Unit)
            withTimeout(5_000) { watching.join() }
            assertNull(workspace.thread)
            assertNotNull(workspace.error)
            assertFalse(follower.active)
            assertFalse(follower.connected)
            assertTrue(follower.messages.isEmpty())
            assertTrue(follower.activityRows.isEmpty())
            assertEquals(1, follows)
            assertEquals(feed.account, workspace.accountScope)
        } finally { release.complete(Unit); watching.cancelAndJoin() }
    }

    @Test fun aManualDenialRejectsLateEventsFromThePreviouslyAuthorizedStream() = run {
        val release = CompletableDeferred<Unit>()
        val rejected = CompletableDeferred<Boolean>()
        val feed = object : Feed() {
            override val followsConversations = true
            override suspend fun streamStatus(id: String, scope: String) = ProviderStreamStatus.STREAMING
            override suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Connected); release.await()
                rejected.complete(runCatching { observe(TurnStreamEvent.Message(id, graph(account).visibleMessages().last())) }.isFailure)
                return TurnStreamEnd(false, "closed")
            }
        }
        val workspace = ready(feed, this)
        val follower = NativeConversationFollower(workspace, 10, 20)
        val watching = launch { follower.watch(feed.account, workspace.workspaceGeneration, id) }
        try {
            await { follower.connected }
            feed.failure = 423; workspace.reloadThread(); await { !workspace.loading }
            release.complete(Unit)
            assertTrue(withTimeout(5_000) { rejected.await() })
            withTimeout(5_000) { watching.join() }
            assertNull(workspace.thread)
            assertTrue(follower.messages.isEmpty())
        } finally { release.complete(Unit); watching.cancelAndJoin() }
    }

    @Test fun writingPatchesUpdateTheObservedFollowerReplyWithoutInventingAnotherMessage() = run {
        val captured = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val feed = object : Feed() {
            override val followsConversations = true
            override suspend fun streamStatus(id: String, scope: String) = ProviderStreamStatus.STREAMING
            override suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
                observe(TurnStreamEvent.Connected)
                observe(TurnStreamEvent.Message(id, graph(account).visibleMessages().last()))
                fun patch(message: String) = requireNotNull(ProviderResponse.parse("""{"scope":"$account","payload":{"patch":{"type":"writing_blocks_metadata_patch","message_id":"$message","writing_blocks":{"doc":{"index":0,"content":"Updated followed document"}}}}}""").writingBlockPatch())
                observe(TurnStreamEvent.Writing(id, listOf(patch("answer"), patch("unobserved-message"))))
                captured.complete(Unit); release.await()
                return TurnStreamEnd(false, "closed")
            }
        }
        val workspace = ready(feed, this)
        val follower = NativeConversationFollower(workspace, 10, 20)
        val watching = launch { follower.watch(feed.account, workspace.workspaceGeneration, id) }
        try {
            withTimeout(5_000) { captured.await() }
            assertEquals("Updated followed document", follower.messages.single().blocks.flatMap { it.documents }.single().content)
            assertEquals("answer", follower.messages.single().sourceMessageId)
            assertTrue(follower.connected)
        } finally { release.complete(Unit); watching.cancelAndJoin() }
    }

    @Test fun aDeniedStatusEndpointDoesNotHideAStillReadableGraph() = run {
        val feed = object : Feed() {
            override val followsConversations = true
            var reads = 0
            override suspend fun streamStatus(id: String, scope: String): ProviderStreamStatus = throw ProviderReadFailure(403)
            override suspend fun thread(id: String, scope: String): ProviderThread {
                reads++
                return super.thread(id, scope).copy(title = "Fresh observation $reads")
            }
        }
        val workspace = ready(feed, this)
        val follower = NativeConversationFollower(workspace, 50, 5_000)
        val watching = launch { follower.watch(feed.account, workspace.workspaceGeneration, id) }
        try {
            await { workspace.thread?.title == "Fresh observation 2" }
            assertTrue(workspace.isFollowingTarget(feed.account, workspace.workspaceGeneration, id))
            assertFalse(follower.active)
            assertNotNull(follower.notice)
            assertNull(workspace.error)
        } finally { watching.cancelAndJoin() }
    }

    @Test fun statusDenialStillChecksTheGraphAndStopsWhenThatGraphIsDenied() = run {
        val feed = object : Feed() {
            override val followsConversations = true
            override suspend fun streamStatus(id: String, scope: String): ProviderStreamStatus = throw ProviderReadFailure(403)
        }
        val workspace = ready(feed, this)
        feed.failure = 423
        val follower = NativeConversationFollower(workspace, 10, 20)
        val watching = launch { follower.watch(feed.account, workspace.workspaceGeneration, id) }
        try {
            withTimeout(5_000) { watching.join() }
            assertNull(workspace.thread)
            assertNotNull(workspace.error)
            assertFalse(follower.active)
            assertEquals(feed.account, workspace.accountScope)
        } finally { watching.cancelAndJoin() }
    }
}
