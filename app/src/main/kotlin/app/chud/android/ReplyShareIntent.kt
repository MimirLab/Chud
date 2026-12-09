package app.chud.android

import app.chud.core.*
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class ReplyShareIntent(val scope:String,val generation:Long,val operation:String,
    val target:ReplyShareTarget,val kind:ReplyShareKind,val audience:ShareAudience) {
    init { require(scope.matches(Regex("[0-9a-f]{64}")) && generation>=0);require(UUID.fromString(operation).toString()==operation) }
    fun json()=JSONObject().put("version",1).put("scope",scope).put("generation",generation).put("operation",operation)
        .put("target",target.json()).put("kind",kind.name).put("audience",audience.name)
    companion object {
        fun parse(value:JSONObject):ReplyShareIntent {
            require(value.getInt("version")==1)
            return ReplyShareIntent(value.getString("scope"),value.getLong("generation"),value.getString("operation"),
                value.getJSONObject("target").replyShareTarget(),ReplyShareKind.valueOf(value.getString("kind")),ShareAudience.valueOf(value.getString("audience")))
        }
    }
}
internal fun ReplyShareTarget.json()=JSONObject().put("source",source.json()).put("messages",JSONArray().apply{
    messages.forEach{put(JSONObject().put("node",it.node).put("message",it.message).put("snapshot",it.snapshot))}
}).put("title",title).put("conversationPrefix",conversationPrefix.fingerprint).put("conversationCount",conversationPrefix.visibleCount)
internal fun JSONObject.replyShareTarget()=ReplyShareTarget(getJSONObject("source").branchTarget(),getJSONArray("messages").let{list->
    List(list.length()){i->list.getJSONObject(i).let{SharedReplyMessage(it.getString("node"),it.getString("message"),it.getString("snapshot"))}}
},BranchPrefix(getString("conversationPrefix"),getInt("conversationCount")),if(isNull("title"))null else getString("title"))
internal fun ReplyShareLink.json()=JSONObject().put("id",id).put("url",url).put("kind",kind.name).put("audience",audience.name)
internal fun JSONObject.replyShareLink()=ReplyShareLink(getString("id"),getString("url"),ReplyShareKind.valueOf(getString("kind")),ShareAudience.valueOf(getString("audience")))
internal data class ReplyShareResult(val receipt:ReplyShareReceipt?,val refused:Boolean,val dispatched:Boolean,val code:Int=0)

internal fun ReplyShareReceipt.json()=JSONObject().put("id",id).put("kind",kind.name)
internal fun JSONObject.replyShareReceipt()=ReplyShareReceipt(getString("id"),ReplyShareKind.valueOf(getString("kind")))

internal data class ReplyShareDeleteIntent(val scope:String,val generation:Long,val operation:String,val creation:String,
    val target:ReplyShareTarget,val receipt:ReplyShareReceipt) {
    init {require(scope.matches(Regex("[0-9a-f]{64}"))&&generation>=0);require(listOf(operation,creation).all{UUID.fromString(it).toString()==it});require(operation!=creation)}
    fun json()=JSONObject().put("scope",scope).put("generation",generation).put("operation",operation).put("creation",creation)
        .put("target",target.json()).put("receipt",receipt.json())
}
internal data class ReplyShareDeleteResult(val refused:Boolean,val dispatched:Boolean,val code:Int=0)
