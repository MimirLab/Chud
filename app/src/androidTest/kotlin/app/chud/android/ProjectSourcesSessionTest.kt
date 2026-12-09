package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ProjectSourcesSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val id = "00000000-0000-0000-0000-000000000001"
    private val project = "g-p-" + "1".repeat(32)
    private val record = ProviderProjectSource("source-1", id, "reply-source", "Synthetic saved reply")
    private fun thread() = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"conversation_id":"$id","gizmo_id":"$project","current_node":"reply","mapping":{
        "root":{"parent":null},"reply":{"parent":"root","message":{"id":"reply-source","author":{"role":"assistant"},"content":"Synthetic reply","end_turn":true,"metadata":{"can_save":true}}}}}}""").thread(id)
    private suspend fun until(test: () -> Boolean) = withTimeout(7_000) { while (!test()) delay(5) }
    private fun run(test: suspend CoroutineScope.(String) -> Unit) = runBlocking { withContext(Dispatchers.Main) {
        val name = "source-session-fixture-${UUID.randomUUID()}"; val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try { jobs.test(name) } finally { jobs.cancel(); File(context.noBackupFilesDir, name).deleteRecursively() }
    } }
    private open inner class Feed : ProjectFixtureFeed() {
        var rows = emptyList<ProviderProjectSource>(); var writes = 0
        override suspend fun thread(id: String, scope: String) = thread()
        override suspend fun projectSources(scope: String, project: String, cursor: String?) = ProviderCursorPage(rows, null)
        override suspend fun changeProjectSource(intent: ProjectSourceIntent, grant: suspend () -> Boolean): ProjectSourceMutationResult {
            check(grant()); writes++
            rows = if (intent.remove == null) listOf(record) else emptyList()
            return ProjectSourceMutationResult(if (intent.remove == null) record else null, false, true)
        }
    }
    private suspend fun CoroutineScope.open(feed: Feed, name: String): Triple<NativeWorkspaceState, ProjectSourcesSession, app.chud.core.ReplyActionTarget> {
        val workspace = NativeWorkspaceState(feed, this); workspace.refresh(); until { workspace.accountScope != null }
        workspace.open(ProviderConversation(id, "Synthetic source fixture")); until { workspace.thread != null }
        val session = ProjectSourcesSession(workspace, this, ProjectSourceJournal(context, name))
        session.bind(feed.account, workspace.workspaceGeneration); until { !session.busy }
        session.view(id, "reply"); session.refresh(project); until { session.items(project) != null }
        return Triple(workspace, session, requireNotNull(workspace.thread?.replyActionTarget("reply")))
    }
    @Test fun addThenRemoveUsesOneClaimEachAndConfirmsIndependentListMembership() = run { name ->
        val feed = Feed(); val (_, session, target) = open(feed, name)
        session.toggle(target); until { !session.busy }
        assertNull(session.pending); assertEquals(listOf(record), session.selected(target)); assertEquals(1, feed.writes)
        session.toggle(target); until { !session.busy }
        assertNull(session.pending); assertTrue(session.selected(target).orEmpty().isEmpty()); assertEquals(2, feed.writes)
    }
    @Test fun unknownRestoresWithoutPostingAndAReadCanConfirmTheExistingSource() = run { name ->
        val feed = object : Feed() {
            override suspend fun changeProjectSource(intent: ProjectSourceIntent, grant: suspend () -> Boolean): ProjectSourceMutationResult {
                check(grant()); writes++; rows = listOf(record); throw ProviderReadFailure(0)
            }
        }
        val (workspace, session, target) = open(feed, name)
        session.toggle(target); until { !session.busy }; assertEquals(ProjectSourcePhase.UNKNOWN, session.pending?.phase)
        val restored = ProjectSourcesSession(workspace, this, ProjectSourceJournal(context, name))
        restored.bind(feed.account, workspace.workspaceGeneration); until { !restored.busy }
        restored.view(id, "reply"); restored.toggle(target); assertEquals(1, feed.writes)
        restored.check(); until { !restored.busy }
        assertNull(restored.pending); assertEquals(listOf(record), restored.selected(target)); assertEquals(1, feed.writes)
    }
    @Test fun changingBranchBeforePermissionLeavesReadyAndOnlyAnExplicitRetryCanWrite() = run { name ->
        val entered = CompletableDeferred<Unit>(); val permit = CompletableDeferred<Unit>()
        val feed = object : Feed() {
            override suspend fun changeProjectSource(intent: ProjectSourceIntent, grant: suspend () -> Boolean): ProjectSourceMutationResult {
                entered.complete(Unit); permit.await(); return super.changeProjectSource(intent, grant)
            }
        }
        val (_, session, target) = open(feed, name)
        session.toggle(target); entered.await(); session.view(id, "other-branch"); permit.complete(Unit); until { !session.busy }
        assertEquals(0, feed.writes); assertEquals(ProjectSourcePhase.READY, session.pending?.phase)
        session.view(id, "reply"); session.retryReady(); until { !session.busy }
        assertEquals(1, feed.writes); assertNull(session.pending)
    }
    @Test fun aRefreshStartedBeforeTheMutationCannotEraseItsConfirmedMembership() = run { name ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var block = false
        val feed = object : Feed() {
            override suspend fun projectSources(scope: String, project: String, cursor: String?): ProviderCursorPage<ProviderProjectSource> {
                val original = rows
                if (block) { block = false; entered.complete(Unit); withContext(NonCancellable) { release.await() }; return ProviderCursorPage(original, null) }
                return ProviderCursorPage(rows, null)
            }
        }
        val (_, session, target) = open(feed, name)
        block = true; session.refresh(project); entered.await()
        session.toggle(target); until { !session.busy }
        assertEquals(listOf(record), session.selected(target))
        release.complete(Unit); delay(30)
        assertEquals(listOf(record), session.selected(target)); assertFalse(session.isRefreshing(project))
    }
    @Test fun explicitReviewAfterAnUnconfirmedReadKeepsCurrentStateWithoutReposting() = run { name ->
        val feed = object : Feed() {
            override suspend fun changeProjectSource(intent: ProjectSourceIntent, grant: suspend () -> Boolean): ProjectSourceMutationResult {
                check(grant()); writes++; throw ProviderReadFailure(0)
            }
        }
        val (_, session, target) = open(feed, name)
        session.toggle(target); until { !session.busy }; session.check(); until { !session.busy }
        assertTrue(session.checked); assertEquals(ProjectSourcePhase.UNKNOWN, session.pending?.phase)
        session.keepCurrent(); until { !session.busy }
        assertNull(session.pending); assertEquals(1, feed.writes)
        assertEquals(ProjectSourcePhase.REVIEWED, ProjectSourceJournal(context, name).read(feed.account)?.phase)
    }
}
