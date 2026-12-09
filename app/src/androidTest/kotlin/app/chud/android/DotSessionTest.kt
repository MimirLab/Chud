package app.chud.android

import app.chud.core.provider.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal fun fixtureDot(account: String, text: String = "Fixture Dot reply", paused: Boolean = false, writable: Boolean = false): ProviderDot = ProviderResponse.parse("""{
 "scope":"$account","payload":{
 "profile":{"id":"fixture-account~fixture-dot","active_root_thread_id":"00000000-0000-4000-8000-000000000061","display_name":"Fixture Dot"},
 "record":{"id":"fixture-account~fixture-dot","messaging_room_id":"fixture-room","is_paused":$paused},
 "room":{"id":"fixture-room","creator_account_user_id":"fixture-owner"${if(writable)""", "type":"DM","app_source":"chatgpt:messaging","aeon_id":"fixture-account~fixture-dot"""" else ""}},
 "page":{"items":[{"id":"fixture-message","created_at":"2026-12-07T12:00:00Z","account_user_id":"fixture-dot","content":{"text":"$text","attachments":[{"id":"opaque-file","name":"Fixture.txt","future":{"exact":true}}]}}]}}}
 """).dot()

class DotSessionTest {
    @Test fun refreshKeepsTheVisitViewOnTransientFailureButAccessDenialClearsIt() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val account = "a".repeat(64)
            var failure = 0
            val feed = object : ProjectFixtureFeed() {
                override suspend fun dot(scope: String): ProviderDot {
                    if (failure != 0) throw ProviderReadFailure(failure)
                    return fixtureDot(scope)
                }
            }
            val jobs = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
            val session = DotSession(feed, jobs) { error("Unexpected invalidation $it") }
            try {
                session.open(account, 1); session.refresh(); await { !session.refreshing }
                assertNotNull(session.snapshot)
                failure=503;session.refresh();await { !session.refreshing }
                assertNotNull(session.snapshot);assertNotNull(session.error)
                failure=403;session.refresh();await { !session.refreshing }
                assertNull(session.snapshot);assertTrue(session.isOpen)
                session.close();assertNull(session.error);assertFalse(session.isOpen)
            } finally { jobs.cancel() }
        }
    }

    @Test fun lateOldAuthenticationFailureCannotInvalidateANewWorkspaceVisit() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            val failures=mutableListOf<Int>()
            val feed=object:ProjectFixtureFeed(){ override suspend fun dot(scope:String):ProviderDot {
                if(scope=="a".repeat(64))return withContext(NonCancellable){entered.complete(Unit);release.await();throw ProviderReadFailure(401)}
                return fixtureDot(scope)
            }}
            val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
            val session=DotSession(feed,jobs,failures::add)
            try {
                session.open("a".repeat(64),1);session.refresh();entered.await()
                session.close();session.open("b".repeat(64),2);session.refresh();await{!session.refreshing}
                release.complete(Unit);delay(100)
                assertEquals("b".repeat(64),session.snapshot?.scope);assertTrue(failures.isEmpty())
            } finally {release.complete(Unit);session.close();jobs.cancel()}
        }
    }

    @Test fun wrongResponseScopeClosesTheVisitAndInvalidatesTheWorkspace() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val failures=mutableListOf<Int>()
            val feed=object:ProjectFixtureFeed(){override suspend fun dot(scope:String)=fixtureDot("b".repeat(64))}
            val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
            val session=DotSession(feed,jobs,failures::add)
            try {
                session.open("a".repeat(64),1);session.refresh();await{!session.refreshing}
                assertFalse(session.isOpen);assertNull(session.snapshot);assertEquals(listOf(409),failures)
            } finally {jobs.cancel()}
        }
    }

    @Test fun closingTheVisitDiscardsBodiesAndRejectsLateReadsEvenWithinTheSameAccount() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var calls=0
            val feed=object:ProjectFixtureFeed(){override suspend fun dot(scope:String):ProviderDot {
                calls++;return withContext(NonCancellable){entered.complete(Unit);release.await();fixtureDot(scope)}
            }}
            val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
            val session=DotSession(feed,jobs){error("Unexpected invalidation")}
            try {
                session.open("a".repeat(64),1);session.refresh();entered.await();session.close()
                session.open("a".repeat(64),2);release.complete(Unit);delay(100)
                assertTrue(session.isOpen);assertNull(session.snapshot);assertFalse(session.refreshing)
                session.close();session.refresh();assertEquals(1,calls)
            } finally {release.complete(Unit);session.close();jobs.cancel()}
        }
    }

    @Test fun backgroundPauseCancelsTheOldReadButRetainsTheVisitForAFreshForegroundRefresh() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var calls=0
            val feed=object:ProjectFixtureFeed(){override suspend fun dot(scope:String):ProviderDot {
                calls++
                if(calls==2)return withContext(NonCancellable){entered.complete(Unit);release.await();fixtureDot(scope,"Stale background reply")}
                return fixtureDot(scope,if(calls==1)"Original visit" else "Fresh foreground reply")
            }}
            val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
            val session=DotSession(feed,jobs){error("Unexpected invalidation")}
            try {
                session.open("a".repeat(64),1);session.refresh();await{!session.refreshing}
                session.refresh();entered.await();session.pause();release.complete(Unit);delay(100)
                assertTrue(session.isOpen);assertEquals("Original visit",session.snapshot?.messages?.single()?.text)
                session.refresh();await{!session.refreshing}
                assertEquals("Fresh foreground reply",session.snapshot?.messages?.single()?.text)
            } finally {release.complete(Unit);session.close();jobs.cancel()}
        }
    }

    private suspend fun await(test:()->Boolean)=withTimeout(5_000){while(!test())delay(10)}
}
