package app.chud.android

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.chud.core.*

@Composable
internal fun ReplyShareAction(session:ReplyShareSession,target:BranchTarget) {
    WorkspaceIconButton(WorkspaceGlyph.SHARE,"Share reply",{session.open(target)},enabled=session.ready&&!session.busy)
}
@Composable
internal fun ReplyShareStatus(session:ReplyShareSession) {
    if(session.dialog||!session.unresolved&&session.ready)return
    if(!session.ready&&session.error==null)return
    Surface(color=MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)){
            Text(session.error?:"A reply share needs checking.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick=if(session.ready)session::reopen else session::restore,enabled=!session.busy){Text(if(session.ready)"Review share"else"Reload share recovery")}
        }
    }
}
@Composable
internal fun ReplyShareDialog(session:ReplyShareSession,shareLink:((String)->Unit)?=null,openLink:(String)->Unit) {
    if(!session.dialog)return
    val context=LocalContext.current
    var copied by remember(session.verified){mutableStateOf(false)}
    var localError by remember(session.verified){mutableStateOf<String?>(null)}
    val images=remember(session){ReplyImages(context,session::previewImage)}
    DisposableEffect(images){onDispose{images.close()}}
    var enlarged by remember(session.preview,session.target){mutableStateOf<Pair<ReplyImageSource,EmbeddedImageTarget>?>(null)}
    val record=session.pending
    val frozen=session.target
    val preview=session.preview
    val messages=remember(preview,frozen,session.kind,session.reviewed){
        if(preview==null||frozen==null)emptyList() else if(session.reviewed)preview.visibleMessages()
        else if(session.kind==ReplyShareKind.REPLY){val ids=frozen.messages.map{it.message}.toSet();preview.visibleMessages(frozen.source.reply.node).filter{it.sourceMessageId in ids}}
        else preview.visibleMessages(frozen.source.reply.node)
    }
    Dialog(onDismissRequest=session::close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxWidth(.96f).heightIn(min=240.dp,max=760.dp).testTag("reply_share_dialog"),shape=MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text("Share",style=MaterialTheme.typography.titleLarge)
                    TextButton(onClick=session::close){Text("Close")}
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FilterChip(selected=session.kind==ReplyShareKind.REPLY,onClick={session.choose(ReplyShareKind.REPLY)},enabled=!session.busy&&!session.unresolved,label={Text("This reply")})
                    FilterChip(selected=session.kind==ReplyShareKind.CONVERSATION,onClick={session.choose(ReplyShareKind.CONVERSATION)},enabled=!session.busy&&!session.unresolved,label={Text("Conversation")})
                }
                session.audience?.let{audience->
                    Text(if(audience==ShareAudience.WORKSPACE)"Only workspace members with the link can view."else"Anyone with the link can view.",style=MaterialTheme.typography.bodyMedium)
                    if(session.kind==ReplyShareKind.CONVERSATION)Text(
                        if(audience==ShareAudience.WORKSPACE)"Workspace members can also see later messages."
                        else "Includes the conversation through this reply, with supported images and files.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(session.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                Column(Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("reply_share_preview"),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Text(if(session.reviewed)"Current original conversation"else"Preview",style=MaterialTheme.typography.labelLarge)
                    if(session.kind==ReplyShareKind.CONVERSATION)frozen?.title?.let{Text(it,style=MaterialTheme.typography.titleMedium)}
                    for(message in messages){
                        if(message.authorRole=="user")Text("You",style=MaterialTheme.typography.labelMedium)
                        MessageAttachmentCards(message.attachments,null)
                        val image: @Composable (ConversationImage)->Unit = { asset ->
                            // A prepared preview also exists before an operation is staged.
                            val owner=session.previewScope()
                            val head=if(session.reviewed)preview?.selectedHead else frozen?.source?.reply?.head
                            if(owner!=null&&head!=null){
                                val destination=EmbeddedImageTarget(owner,requireNotNull(preview).id,head,message.id,message.sourceMessageId,asset.assetPointer,false,asset.file)
                                ReplyInlineImage(images,destination,asset){enlarged=ReplyImageSource(message.id,message.sourceMessageId,asset) to destination}
                            }
                        }
                        MessageContent(message,openLink,message.blocks.firstNotNullOfOrNull{it.image},image,image)
                    }
                }
                (localError?:session.error)?.let{Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    val link=session.usableLink()
                    if(link!=null){
                        Button(onClick={session.usableLink()?.let{current->
                            try{
                                if(shareLink!=null)shareLink(current.url)else context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply{
                                    type="text/plain";putExtra(Intent.EXTRA_TEXT,current.url);putExtra(Intent.EXTRA_TITLE,"ChatGPT shared link")
                                },"Share link"))
                            }catch(_:Exception){localError="Couldn’t open sharing. You can still copy the link."}
                        }}){Text("Share link")}
                        TextButton(onClick={session.usableLink()?.let{copyChatText(context,"ChatGPT shared link",it.url);copied=true}}){Text(if(copied)"Copied"else"Copy link")}
                    }else if(record?.phase==ReplySharePhase.READY){
                        Button(onClick=session::retryReady,enabled=!session.busy){Text("Create unsent link")}
                        TextButton(onClick=session::openOriginal,enabled=!session.busy){Text("Open original reply")}
                        TextButton(onClick=session::cancelReady,enabled=!session.busy){Text("Cancel link creation")}
                    }else if(session.unresolved){
                        TextButton(onClick=session::check,enabled=!session.busy){Text("Check link")}
                        TextButton(onClick=session::reviewOriginal,enabled=!session.busy){Text("Review original")}
                        if(session.reviewed)TextButton(onClick=session::leaveUnconfirmed,enabled=!session.busy){Text("Leave unconfirmed")}
                    }else if(record?.phase==ReplySharePhase.CONFIRMED){
                        TextButton(onClick=session::check,enabled=!session.busy){Text("Check link")}
                    }else Button(onClick=session::create,enabled=session.canCreate){Text(if(record?.phase==ReplySharePhase.UNAVAILABLE)"Create new link"else"Create link")}
                }
            }
        }
    }
    enlarged?.let{(source,destination)->
        val selection=remember(source.key){ReplyGalleryState(source.key)}
        ReplyGalleryViewer(images,listOf(source),{destination},"Share image preview",selection){enlarged=null}
    }

}
