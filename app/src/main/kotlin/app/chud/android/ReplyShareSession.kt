package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.*
import app.chud.core.provider.*
import java.util.UUID
import kotlinx.coroutines.*

/** A share is an account mutation followed by independent snapshot proof, then an explicit local distribution action. */
internal class ReplyShareSession(private val workspace:NativeWorkspaceState,private val jobs:CoroutineScope,private val journal:ReplyShareJournal) {
    var pending by mutableStateOf<PendingReplyShare?>(null);private set
    var target by mutableStateOf<ReplyShareTarget?>(null);private set
    var preview by mutableStateOf<ProviderThread?>(null);private set
    var kind by mutableStateOf(ReplyShareKind.REPLY);private set
    var audience by mutableStateOf<ShareAudience?>(null);private set
    var verified by mutableStateOf<ReplyShareLink?>(null);private set
    var dialog by mutableStateOf(false);private set
    var busy by mutableStateOf(false);private set
    var ready by mutableStateOf(false);private set
    var reviewed by mutableStateOf(false);private set
    var error by mutableStateOf<String?>(null);private set
    private var account:String?=null
    private var generation=-1L
    private var epoch=0L
    private var job:Job?=null
    private var view:Pair<String,String?>?=null
    val unresolved get()=pending?.terminal==false
    val canCreate get()=ready&&!busy&&!unresolved&&verified==null&&target!=null&&audience!=null&&target?.let(::active)==true
    fun bind(scope:String?,sessionGeneration:Long) {
        if(account==scope&&generation==sessionGeneration)return
        epoch++;job?.cancel();account=scope;generation=sessionGeneration;view=null
        pending=null;target=null;preview=null;audience=null;verified=null;dialog=false;busy=false;ready=false;reviewed=false;error=null
        if(scope!=null)restore()
    }
    fun restore(){val scope=account?:return;if(!busy&&!ready)launch{pending=journal.read(scope);ready=true}}
    fun view(conversation:String?,head:String?){
        view=conversation?.let{it to head}
        if(dialog&&target?.let{view!=(it.source.reply.conversation to it.source.reply.head)}==true)dialog=false
    }
    private fun current()=account!=null&&account==workspace.accountScope&&generation==workspace.workspaceGeneration
    private fun active(value:ReplyShareTarget)=dialog&&current()&&workspace.canActOnReply(requireNotNull(account),generation,value.source.reply)&&
        view==(value.source.reply.conversation to value.source.reply.head)
    fun open(source:BranchTarget) {
        if(!ready||busy||!current())return
        if(unresolved){reopen();return}
        dialog=true;verified=null;target=null;preview=null;audience=null
        launch {
            val scope=requireNotNull(account);val graph=workspace.turnThread(scope,generation,source.reply.conversation)
            val frozen=requireNotNull(graph.shareTarget(source.reply.node,source.reply.head))
            require(frozen.source.prefix==source.prefix&&frozen.source.reply.message==source.reply.message&&active(frozen))
            target=frozen;preview=graph;audience=workspace.shareAudience(scope,generation)
            require(active(frozen));reuse(frozen)
        }
    }
    fun choose(value:ReplyShareKind){if(busy||unresolved||kind==value)return;kind=value;verified=null
        target?.let{frozen->launch{reuse(frozen)}}
    }
    private suspend fun reuse(frozen:ReplyShareTarget) {
        val saved=journal.known(requireNotNull(account),frozen,kind,requireNotNull(audience))
        if(saved!=null){pending=journal.select(saved);checkSaved(saved)}else pending=null
    }
    fun create(){if(!canCreate)return
        val frozen=target?:return;val scope=account?:return;val selectedAudience=audience?:return
        launch{
            require(active(frozen))
            val intent=ReplyShareIntent(scope,generation,UUID.randomUUID().toString(),frozen,kind,selectedAudience)
            pending=journal.stage(intent);dispatch(intent)
        }
    }
    fun retryReady(){val saved=pending?:return;if(saved.phase==ReplySharePhase.READY&&!busy)launch{dispatch(saved.intent)}}
    private suspend fun dispatch(intent:ReplyShareIntent) {
        require(active(intent.target))
        val result=workspace.createReplyShare(intent,generation){
            if(!active(intent.target))false else {
                val graph=workspace.turnThread(intent.scope,generation,intent.target.source.reply.conversation)
                if(!graph.canShare(intent.target)||workspace.shareAudience(intent.scope,generation)!=intent.audience||!active(intent.target))false
                else journal.claim(intent)&&active(intent.target)
            }
        }
        pending=journal.receive(intent,result)
        if(result.refused){error="ChatGPT couldn’t create this link. Refresh the reply before trying again.";return}
        checkSaved(requireNotNull(pending))
    }
    fun check(){val saved=pending?:return;if(!busy)launch{checkSaved(saved)}}
    private suspend fun checkSaved(saved:PendingReplyShare) {
        verified=null;val intent=saved.intent;val receipt=saved.receipt
        if(receipt==null){error="Link creation is unconfirmed. Review the original before deciding what to do next.";return}
        val original=workspace.turnThread(intent.scope,generation,intent.target.source.reply.conversation)
        if(!original.canShare(intent.target)){error="The original reply changed. Review the current conversation.";return}
        val snapshot=try{workspace.shareSnapshot(intent.scope,generation,receipt)}catch(failure:ProviderReadFailure){
            if(saved.phase==ReplySharePhase.CONFIRMED&&failure.code in setOf(404,410)&&!workspace.ownedShareIds(intent.scope,generation,receipt.kind).contains(receipt.id)){
                pending=journal.unavailable(intent,receipt);error="This link is unavailable. You can create a new link.";return
            }
            throw failure
        }
        val valid=if(intent.kind==ReplyShareKind.REPLY) snapshot.shareAudience==intent.audience&&snapshot.confirmsSharedReply(intent.target)
            else snapshot.sharePublic==true&&snapshot.shareVisible!=false&&sharedAudience(intent,receipt)==intent.audience&&snapshot.confirmsSharedConversation(intent.target,original,intent.audience==ShareAudience.WORKSPACE)
        if(!valid){error="The shared snapshot isn’t confirmed yet. Check it again.";return}
        if(saved.phase==ReplySharePhase.UNKNOWN)pending=journal.confirm(intent,receipt)
        verified=receipt.link(intent.audience);error=null
    }
    private suspend fun sharedAudience(intent:ReplyShareIntent,receipt:ReplyShareReceipt):ShareAudience? {
        var offset=0;val seen=mutableSetOf<Int>()
        while(seen.add(offset)){
            val page=workspace.sharedLinks(intent.scope,generation,offset)
            page.links.firstOrNull{it.id==receipt.id}?.let{return if(it.workspaceLink)ShareAudience.WORKSPACE else ShareAudience.PUBLIC}
            offset=page.nextOffset?:return null
        }
        throw ProviderReadFailure(409)
    }
    fun reopen(){if(!ready||busy)return;dialog=true;verified=null
        val saved=pending?:return;target=saved.intent.target;kind=saved.intent.kind;audience=saved.intent.audience
        launch{
            val graph=workspace.turnThread(saved.intent.scope,generation,saved.intent.target.source.reply.conversation)
            preview=graph
            if(saved.receipt!=null)checkSaved(saved)
        }
    }
    fun reviewOriginal(){val saved=pending?:return;if(busy)return
        launch{preview=workspace.turnThread(saved.intent.scope,generation,saved.intent.target.source.reply.conversation);reviewed=true}
    }
    fun leaveUnconfirmed(){val saved=pending?:return;if(!busy&&reviewed&&saved.phase==ReplySharePhase.UNKNOWN)launch{
        journal.reviewed(saved.intent);pending=null;verified=null;dialog=false
    }}
    fun cancelReady(){val saved=pending?:return;if(!busy&&saved.phase==ReplySharePhase.READY)launch{
        journal.cancel(saved.intent);pending=null;dialog=false;verified=null
    }}
    fun openOriginal(){pending?.intent?.target?.let(workspace::openShareOriginal);dialog=false}
    fun close(){dialog=false}
    fun usableLink():ReplyShareLink?=verified?.takeIf{current()&&dialog&&!busy}
    fun previewScope():String?=account?.takeIf{current()&&dialog}
    suspend fun previewImage(value:EmbeddedImageTarget):ByteArray {
        check(current()&&dialog&&value.scope==account&&value.conversation==preview?.id)
        return workspace.embeddedImage(value,generation)
    }

    private fun launch(block:suspend()->Unit){val scope=account?:return;if(busy)return
        val token=epoch;busy=true;error=null;reviewed=false
        job=jobs.launch{
            try{block()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){if(token==epoch){
                val saved=try{journal.read(scope)}catch(e:CancellationException){throw e}catch(_:Exception){pending}
                if(token==epoch){pending=saved;verified=null
                    error=if(pending?.phase==ReplySharePhase.READY)"Couldn’t prepare this share. Refresh the original reply."
                        else if(unresolved)"This share needs checking. It won’t be created again automatically."
                        else "Couldn’t load this share. Check the connection and reply."
                }
            }}
            finally{if(token==epoch)busy=false}
        }
    }
}
