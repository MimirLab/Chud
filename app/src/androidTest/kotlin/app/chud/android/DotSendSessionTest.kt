package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.*
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DotSendSessionTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val scope="a".repeat(64)
    private val target=DotMessageTarget("fixture~dot","fixture-room","fixture-owner")
    private suspend fun idle(value:DotSendSession)=withTimeout(8_000){while(value.loading||value.busy)delay(5)}
    private fun run(test:suspend CoroutineScope.(DotSendJournal)->Unit)=runBlocking<Unit>{withContext(Dispatchers.Main){
        val name="dot-send-session-fixture-${UUID.randomUUID()}";val jobs=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        try{jobs.test(DotSendJournal(context,name))}finally{jobs.cancel();File(context.noBackupFilesDir,name).deleteRecursively()}
    }}
    @Test fun laterTypingSurvivesExactReadbackAndOnlyOneDispatchIsGranted()=run{journal->
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var sends=0;var refreshes=0
        val session=DotSendSession(scope,journal,this,{intent,grant->assertTrue(grant());sends++;assertEquals("First message",intent.text);DotSendResult("receipt")},
            {_,receipt->assertEquals("receipt",receipt);entered.complete(Unit);release.await();"receipt"},{true},{true},{refreshes++})
        try{session.restore();idle(session);session.draft="First message";session.submit(target);entered.await()
            session.draft="Later typing";session.submit(target);release.complete(Unit);idle(session)
            assertEquals(1,sends);assertEquals(1,refreshes);assertEquals("Later typing",session.draft)
            assertEquals(DotSendPhase.SENT,journal.read(scope)?.phase);assertNull(journal.read(scope)?.text)
        }finally{release.complete(Unit);session.close()}
    }
    @Test fun restartWithLostAcknowledgementOnlyReadsAndNeverResends()=run{journal->
        var sends=0;var delivered=false;var reads=0
        fun create()=DotSendSession(scope,journal,this,{_,grant->assertTrue(grant());sends++;throw IOException("Synthetic lost acknowledgement")},
            {_,_->reads++;if(delivered)"receipt" else null},{true},{true},{})
        val first=create();first.restore();idle(first);first.draft="First message";first.submit(target);idle(first)
        assertEquals(DotSendPhase.UNKNOWN,first.pending?.phase);first.close()
        val restored=create();try{restored.restore();idle(restored);assertEquals(1,sends);assertEquals(1,reads)
            restored.draft="Later typing";restored.submit(target);assertEquals(1,sends)
            delivered=true;restored.check();idle(restored);assertEquals(1,sends);assertEquals(2,reads)
            assertEquals(DotSendPhase.SENT,restored.pending?.phase);assertEquals("Later typing",restored.draft)
        }finally{restored.close()}
    }
    @Test fun readyRestorationWaitsForAnExplicitRetryAndWithholdsPermissionWhenUnavailable()=run{journal->
        val value=DotSendIntent(scope,UUID.randomUUID().toString(),target,"Frozen message");journal.stage(value)
        var starts=0;var writable=false
        val session=DotSendSession(scope,journal,this,{_,grant->starts++;assertTrue(grant());DotSendResult("receipt")},
            {_,_->"receipt"},{true},{writable},{})
        try{session.restore();idle(session);assertEquals(0,starts);assertEquals("Frozen message",session.draft)
            session.retryReady();assertEquals(0,starts);writable=true;session.retryReady();idle(session)
            assertEquals(1,starts);assertEquals(DotSendPhase.SENT,session.pending?.phase);assertEquals("",session.draft)
        }finally{session.close()}
    }
    @Test fun closeBeforePermissionCannotTransmitOrPublishALateResult()=run{journal->
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val finished=CompletableDeferred<Unit>();var sends=0;var refreshes=0
        val session=DotSendSession(scope,journal,this,{_,grant->withContext(NonCancellable){
            entered.complete(Unit);release.await();if(grant())sends++;finished.complete(Unit);DotSendResult()
        }},{_,_->error("A closed visit must not read")},{true},{true},{refreshes++})
        try{session.restore();idle(session);session.draft="First message";session.submit(target);entered.await();session.close()
            release.complete(Unit);finished.await();delay(25);assertEquals(0,sends);assertEquals(0,refreshes)
            assertNull(session.pending);assertEquals("",session.draft);assertEquals(DotSendPhase.READY,journal.read(scope)?.phase)
        }finally{release.complete(Unit);session.close()}
    }
    @Test fun accountDepartureDuringReadCannotConfirmOrRefreshTheNewWorkspace()=run{journal->
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();val finished=CompletableDeferred<Unit>();var active=true;var refreshes=0
        val session=DotSendSession(scope,journal,this,{_,grant->assertTrue(grant());DotSendResult("receipt")},
            {_,_->withContext(NonCancellable){entered.complete(Unit);release.await();finished.complete(Unit);"receipt"}},{active},{true},{refreshes++})
        try{session.restore();idle(session);session.draft="First message";session.submit(target);entered.await();active=false
            release.complete(Unit);finished.await();withTimeout(5_000){while(session.busy)delay(5)}
            assertEquals(0,refreshes);assertEquals(DotSendPhase.RECEIPT,journal.read(scope)?.phase)
            assertEquals("First message",session.draft)
        }finally{release.complete(Unit);session.close()}
    }
    @Test fun refusalAndExplicitDismissalDoNotInventDeliveryOrAutomaticallyRetry()=run{journal->
        var sends=0;var refused=true;var reads=0
        val session=DotSendSession(scope,journal,this,{_,grant->assertTrue(grant());sends++;DotSendResult(refused=refused)},
            {_,_->reads++;null},{true},{true},{error("No delivery was proved")})
        try{session.restore();idle(session);session.draft="First message";session.submit(target);idle(session)
            assertEquals(DotSendPhase.REFUSED,session.pending?.phase);assertEquals(0,reads);assertNull(journal.read(scope)?.text)
            refused=false;session.submit(target);idle(session);assertEquals(DotSendPhase.UNKNOWN,session.pending?.phase)
            session.dismiss();idle(session);assertEquals(DotSendPhase.DISMISSED,session.pending?.phase);assertNull(journal.read(scope)?.text)
            assertEquals(2,sends);assertEquals(1,reads)
        }finally{session.close()}
    }
}
