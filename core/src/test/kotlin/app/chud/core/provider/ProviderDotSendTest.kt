package app.chud.core.provider

import com.google.gson.*
import java.util.UUID
import kotlin.test.*
import org.junit.Test

class ProviderDotSendTest {
    private val intent = DotSendIntent("a".repeat(64),UUID.randomUUID().toString(),
        DotMessageTarget("fixture-account~fixture-dot","fixture-room","fixture-owner"),"Synthetic message 🛠\nKeep exact spacing. ")
    private fun response(edit:(JsonObject)->Unit={}):ProviderResponse {
        val message=JsonObject().apply {
            addProperty("id","sent-message");addProperty("request_id",intent.operation);addProperty("account_user_id",intent.target.owner)
            add("content",JsonObject().apply{addProperty("text",intent.text)})
        }
        val payload=JsonObject().apply {
            add("target",JsonObject().apply{addProperty("dot",intent.target.dot);addProperty("room",intent.target.room);addProperty("owner",intent.target.owner)})
            add("message",message)
        }
        edit(payload)
        return ProviderResponse.parse(JsonObject().apply{addProperty("scope",intent.scope);add("payload",payload)}.toString())
    }

    @Test fun confirmsOnlyAnIndependentExactRequestAuthorAndBody() {
        assertEquals("sent-message",response().dotDelivery(intent))
        assertEquals("sent-message",response{it["message"].asJsonObject.apply{addProperty("role","user");addProperty("room_id",intent.target.room)}}.dotDelivery(intent,"sent-message"))
        assertNull(response{it.add("message",JsonNull.INSTANCE)}.dotDelivery(intent))
        assertFails{response{it.remove("message")}.dotDelivery(intent)}
    }
    @Test fun rejectsWrongScopeTargetRequestAuthorReceiptAndDeletedRows() {
        assertFails{response().dotDelivery(intent.copy(scope="b".repeat(64)))}
        for(key in listOf("dot","room","owner"))assertFails{response{it["target"].asJsonObject.addProperty(key,"other")}.dotDelivery(intent)}
        for((key,value)in listOf("request_id" to UUID.randomUUID().toString(),"account_user_id" to "other","id" to "bad\nidentity","role" to "assistant","room_id" to "other-room","deleted_at" to "2026-12-07T12:00:00Z")) {
            assertFails{response{it["message"].asJsonObject.addProperty(key,value)}.dotDelivery(intent)}
        }
        assertFails{response().dotDelivery(intent,"another-receipt")}
    }
    @Test fun bodyDifferencesAndAdditionalAttachmentsCannotConfirmAPlainTextSend() {
        assertFails{response{it["message"].asJsonObject["content"].asJsonObject.addProperty("text",intent.text.trim())}.dotDelivery(intent)}
        for(value in listOf("{}","[{}]","\"malformed\""))assertFails{response{
            it["message"].asJsonObject["content"].asJsonObject.add("attachments",JsonParser.parseString(value))
        }.dotDelivery(intent)}
        assertEquals("sent-message",response{it["message"].asJsonObject["content"].asJsonObject.add("attachments",JsonArray())}.dotDelivery(intent))
    }
    @Test fun targetRemainsTheSameWhenTheDotsActiveTaskRootAdvances() {
        val first=ProviderDotIdentity(intent.target.dot,"00000000-0000-4000-8000-000000000001",intent.target.room,intent.target.owner)
        assertEquals(first.messageTarget(),first.copy(thread="00000000-0000-4000-8000-000000000002").messageTarget())
        assertNotEquals(first.messageTarget(),first.copy(room="another-room").messageTarget())
    }
    @Test fun invalidTargetsAndUnboundedOrEmptyMessagesCannotBeStaged() {
        for(value in listOf(""," ","x".repeat(512*1024+1)))assertFails{intent.copy(text=value)}
        assertFails{intent.copy(operation="operation")};assertFails{intent.copy(scope="account")}
        assertFails{intent.copy(target=intent.target.copy(dot="../dot"))}
        assertFails{intent.copy(target=intent.target.copy(room="other/room"))}
        assertFails{intent.copy(target=intent.target.copy(owner="owner\n"))}
    }
}
