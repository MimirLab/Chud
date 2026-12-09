package app.chud.core.provider

import app.chud.core.*
import com.google.gson.JsonParser
import kotlin.test.*
import org.junit.Test

class ReplyShareTest {
    private val id="00000000-0000-0000-0000-000000000001"
    private val scope="a".repeat(64)
    private fun wire(text:String="Original answer")="""{"scope":"$scope","payload":{"conversation_id":"$id","current_node":"final-node","mapping":{
      "root":{"parent":null},"question":{"parent":"root","message":{"id":"question-source","author":{"role":"user"},"content":"Original question"}},
      "thinking":{"parent":"question","message":{"id":"hidden-source","author":{"role":"assistant"},"channel":"analysis","content":"Hidden reasoning"}},
      "part":{"parent":"thinking","message":{"id":"part-source","author":{"role":"assistant"},"channel":"final","content":"First reply part","status":"finished_successfully"}},
      "final-node":{"parent":"part","message":{"id":"final-source","author":{"role":"assistant"},"content":"$text","status":"finished_successfully","end_turn":true}},
      "alternate":{"parent":"question","message":{"id":"other-source","author":{"role":"assistant"},"content":"Other answer","status":"finished_successfully","end_turn":true}}
    }}}"""
    private fun graph(text:String="Original answer")=ProviderResponse.parse(wire(text)).thread(id)
    private fun post(messages:List<String>)=ProviderResponse.parse("""{"scope":"$scope","payload":{"conversation_id":"post_fixture","shared_post":"post_fixture","post_audience":"public","current_node":"${messages.size}","mapping":{
      "root":{"parent":null},${messages.mapIndexed{i,s->"\"${i+1}\":{\"parent\":\"${if(i==0)"root"else i.toString()}\",\"message\":$s}"}.joinToString(",")}
    }}}""").sharedPostThread("post_fixture")
    @Test fun responseShareKeepsOnlyItsOwnVisiblePartsAndProviderIdsWhileFreezingTheWholePrefix(){
        val thread=graph();val target=assertNotNull(thread.shareTarget("final-node"))
        assertEquals(listOf("part-source","final-source"),target.messages.map{it.message})
        assertEquals("final-node",target.source.reply.node);assertEquals("final-source",target.source.reply.message)
        assertTrue(thread.canShare(target));assertFalse(graph("Changed answer").canShare(target))
        assertNull(thread.shareTarget("thinking"));assertNull(thread.shareTarget("alternate","final-node"))
        val changed=JsonParser.parseString(wire()).asJsonObject
        changed.getAsJsonObject("payload").getAsJsonObject("mapping").getAsJsonObject("question").getAsJsonObject("message").addProperty("content","Different context")
        assertFalse(ProviderResponse.parse(changed.toString()).thread(id).canShare(target))
        val renamed=JsonParser.parseString(wire()).asJsonObject;renamed.getAsJsonObject("payload").addProperty("title","Changed title")
        assertFalse(ProviderResponse.parse(renamed.toString()).thread(id).canShare(target))
    }
    @Test fun anActuallyResolvedPostMustMatchTheExactVisibleResponseAndCannotIncludeAnExtraPrompt(){
        val original=graph();val target=assertNotNull(original.shareTarget("final-node"))
        val raw=JsonParser.parseString(wire()).asJsonObject.getAsJsonObject("payload").getAsJsonObject("mapping")
        val parts=listOf("part","final-node").map{raw.getAsJsonObject(it).getAsJsonObject("message").toString()}
        val snapshot=post(parts);assertTrue(snapshot.confirmsSharedReply(target));assertEquals("post_fixture",snapshot.sharedPost)
        assertNull(snapshot.shareTarget("2"));assertFails{ProviderResponse.parse("""{"scope":"$scope","payload":{}}""").thread("post_fixture")}
        assertFalse(post(listOf(raw.getAsJsonObject("question").getAsJsonObject("message").toString())+parts).confirmsSharedReply(target))
        assertFalse(post(parts.reversed()).confirmsSharedReply(target))
    }
    @Test fun shareLinksAreCanonicalAndTheirNamespacesAndAudienceCannotBeSubstituted(){
        val public=ReplyShareLink("post_fixture","https://chatgpt.com/s/post_fixture",ReplyShareKind.REPLY,ShareAudience.PUBLIC)
        assertEquals(ChatGptLink.SharedPost(public.id),ChatGptDestination.classify(public.url))
        val conversation=ReplyShareLink(id,"https://chatgpt.com/share/e/$id",ReplyShareKind.CONVERSATION,ShareAudience.WORKSPACE)
        assertEquals(ChatGptLink.SharedConversation(id,null,true),ChatGptDestination.classify(conversation.url))
        for(url in listOf("https://chatgpt.com.evil/s/post_fixture","https://chatgpt.com:443/s/post_fixture","https://chatgpt.com/s/post_fixture?x=1","https://chatgpt.com/s/post_fixture#x","http://chatgpt.com/s/post_fixture"))assertFails{public.copy(url=url)}
        assertFails{conversation.copy(audience=ShareAudience.PUBLIC)}
        assertEquals(ChatGptLink.Unavailable,ChatGptDestination.classify("https://chatgpt.com/s/cx_private"))
    }
    @Test fun aSharedPostNeedsAnExactIdentityKnownAudienceAndOneCompleteReadOnlyGraph(){
        val good="""{"scope":"$scope","payload":{"conversation_id":"post_fixture","shared_post":"post_fixture","post_audience":"workspace","current_node":"reply","mapping":{"reply":{"parent":null,"message":{"id":"reply","author":{"role":"assistant"},"content":"Saved reply"}}}}}"""
        assertEquals("post_fixture",ProviderResponse.parse(good).sharedPostThread("post_fixture").id)
        assertFails{ProviderResponse.parse(good).sharedPostThread("other")}
        assertFails{ProviderResponse.parse(good.replace("workspace","unknown")).sharedPostThread("post_fixture")}
        assertFails{ProviderResponse.parse(good.replace("\"parent\":null","\"parent\":\"missing\"")).sharedPostThread("post_fixture")}
    }
    @Test fun omittedNullAuthorNamesInPublicSnapshotsDoNotRequireRewritingTheFrozenOriginalProof(){
        val raw=JsonParser.parseString(wire()).asJsonObject
        raw.getAsJsonObject("payload").getAsJsonObject("mapping").entrySet().forEach { (_,node) ->
            node.asJsonObject.getAsJsonObject("message")?.getAsJsonObject("author")?.add("name",com.google.gson.JsonNull.INSTANCE)
        }
        val original=ProviderResponse.parse(raw.toString()).thread(id);val target=assertNotNull(original.shareTarget("final-node"))
        val snapshot=graph().copy(id="00000000-0000-0000-0000-000000000002")
        assertFalse(snapshot.confirmsSharedConversation(target));assertTrue(snapshot.confirmsSharedConversation(target,original))
        assertFalse(snapshot.confirmsSharedConversation(target,graph("Different original")))
        val named=JsonParser.parseString(wire()).asJsonObject
        named.getAsJsonObject("payload").getAsJsonObject("mapping").getAsJsonObject("question").getAsJsonObject("message").getAsJsonObject("author").addProperty("name","Another author")
        assertFalse(ProviderResponse.parse(named.toString()).thread(id).confirmsSharedConversation(target,original))
        assertEquals(target.conversationPrefix,original.shareTarget("final-node")?.conversationPrefix)
    }

}
