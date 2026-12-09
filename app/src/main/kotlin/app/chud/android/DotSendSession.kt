package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.provider.*
import java.util.UUID
import kotlinx.coroutines.*

internal class DotSendSession(private val scope: String, private val journal: DotSendJournal, private val jobs: CoroutineScope,
    private val send: suspend (DotSendIntent,suspend ()->Boolean)->DotSendResult,
    private val read: suspend (DotSendIntent,String?)->String?,
    private val active: ()->Boolean,
    private val available: (DotMessageTarget)->Boolean,
    private val confirmed: ()->Unit) {
    var draft by mutableStateOf("")
    var pending by mutableStateOf<PendingDotSend?>(null);private set
    var busy by mutableStateOf(false);private set
    var loading by mutableStateOf(true);private set
    var notice by mutableStateOf<String?>(null);private set
    private var serial=0L
    private var job:Job?=null
    private var open=true

    fun restore()=launch {
        val saved=journal.read(scope);if(!current())return@launch;pending=saved;loading=false
        val value=pending
        if(value!=null && !value.terminal){
            if(value.phase==DotSendPhase.READY){if(draft.isEmpty())draft=requireNotNull(value.text);notice="This message hasn’t been sent."}
            else verify(value.intent())
        }
    }
    fun submit(target: DotMessageTarget) {
        if(loading||busy||draft.isBlank()||pending?.terminal==false||!available(target))return
        val intent=runCatching{DotSendIntent(scope,UUID.randomUUID().toString(),target,draft)}.getOrElse{notice="This message is too long to send.";return}
        launch{val staged=journal.stage(intent);if(current()){pending=staged;dispatch(intent)}}
    }
    fun retryReady(){val value=pending?:return;if(value.phase==DotSendPhase.READY&&available(value.target))launch{dispatch(value.intent())}}
    fun check(){val value=pending?:return;if(!value.terminal&&value.phase!=DotSendPhase.READY)launch{verify(value.intent())}}
    fun cancelReady(){val value=pending?:return;if(value.phase==DotSendPhase.READY)launch{val result=journal.cancel(value.intent());if(current()){pending=result;notice=null}}}
    fun dismiss(){val value=pending?:return;if(value.phase in setOf(DotSendPhase.UNKNOWN,DotSendPhase.RECEIPT))launch{
        val result=journal.dismiss(value.intent());if(current()){pending=result;notice="The earlier message’s delivery remains unconfirmed."}
    }}
    private suspend fun dispatch(intent: DotSendIntent) {
        if(!current()||!available(intent.target))return
        notice="Sending…"
        val result=send(intent){current()&&available(intent.target)&&journal.claim(intent)&&current()&&available(intent.target)}
        val receipt=result.message
        val saved=if(result.refused)journal.refuse(intent) else if(receipt!=null)journal.receipt(intent,receipt) else journal.read(scope)
        if(!current())return
        pending=saved
        if(result.refused){notice="The message wasn’t accepted. Refresh your Dot before trying again.";return}
        verify(intent)
    }
    private suspend fun verify(intent: DotSendIntent) {
        if(!current())return
        notice="Checking delivery…"
        val message=read(intent,pending?.receipt)
        if(!current())return
        if(message==null){notice="Delivery hasn’t been confirmed. Check the conversation before sending again.";return}
        val saved=journal.confirm(intent,message);if(!current())return;pending=saved
        if(draft==intent.text)draft=""
        notice="Sent";confirmed()
    }
    fun close(){open=false;serial++;job?.cancel();job=null;busy=false;draft="";pending=null;notice=null}
    private fun current()=open&&active()
    private fun launch(block:suspend ()->Unit) {
        if(!current()||busy)return
        val version=++serial;busy=true
        job=jobs.launch{
            try{block()}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){if(current()&&version==serial){
                val saved=runCatching{journal.read(scope)}.getOrNull();if(!current())return@launch;pending=saved
                notice=if(pending?.phase==DotSendPhase.READY)"The message wasn’t sent. Refresh your Dot before trying again."
                    else "Delivery hasn’t been confirmed. Check the conversation before sending again."
            }}
            finally{if(open&&version==serial){busy=false;loading=false;job=null}}
        }
    }
}
