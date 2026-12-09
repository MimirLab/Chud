package app.chud.android

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.net.toUri
import app.chud.core.ConversationMessage
import app.chud.core.TurnRequest
import app.chud.core.provider.ProviderResponse
import app.chud.core.provider.streamMessage
import app.chud.core.provider.WritingBlockPatch
import app.chud.core.provider.writingBlockPatch
import app.chud.core.provider.withWritingPatches
import app.chud.core.provider.ProviderActivity
import app.chud.core.provider.messageActivities
import app.chud.core.provider.ActivityTiming
import app.chud.core.provider.messageActivityTiming
import app.chud.core.provider.messageHidesActivity
import app.chud.core.provider.streamActivities
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import app.chud.core.provider.ProviderEventInbox
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.resume

internal sealed interface TurnStreamEvent {
    data object Ready : TurnStreamEvent
    data object Dispatched : TurnStreamEvent
    data object Connected : TurnStreamEvent
    data class FeedState(val connected: Boolean) : TurnStreamEvent
    data class Handoff(val conversation: String, val topic: String, val exchange: String) : TurnStreamEvent
    data class Changed(val conversation: String) : TurnStreamEvent
    data class Input(val conversation: String) : TurnStreamEvent
    data class Message(val conversation: String, val message: ConversationMessage) : TurnStreamEvent
    data class Writing(val conversation: String, val patches: List<WritingBlockPatch>) : TurnStreamEvent
    data class Activity(val conversation: String, val updates: List<ProviderActivity>, val sourceMessageId: String? = null,
                        val timing: ActivityTiming? = null, val hidesActivity: Boolean? = null) : TurnStreamEvent
    data object StopFailed : TurnStreamEvent
}

internal data class TurnStreamEnd(val dispatched: Boolean, val reason: String, val status: Int = 0, val issue: String? = null)

/** Hosts the first-party session client. All visible interaction belongs to Compose. */
internal class LiveTurnTransport(private val context: Context) {
    private var view: WebView? = null
    private var port: WebMessagePort? = null
    private var incoming: ProviderEventInbox? = null
    private val ui = Handler(Looper.getMainLooper())

    suspend fun submit(request: TurnRequest, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd {
        val configuration = requireNotNull(request.configuration)
        val packet = JSONObject().put("scope", request.scope.conversation.workspace)
            .put("operationId", request.operationId).put("parentMessageId", request.parentMessageId).put("text", request.text)
            .put("configuration", JSONObject().put("model", configuration.model).put("effort", configuration.effort)
                .put("workMode", configuration.workMode).put("conversationId", configuration.conversationId)
                .put("projectId", configuration.projectId).put("questionReply", configuration.questionReply?.let { JSONObject(it.toJson()) })
                .put("disabledPluginIds", configuration.disabledPluginIds?.let(::JSONArray))
                .put("tool", configuration.tool?.id)
                .put("branchTarget", configuration.branchTarget?.json())
                .put("regeneration", configuration.regeneration?.json())
                .put("promptEdit", configuration.promptEdit?.let { JSONObject(it.toJson()) })
                .put("steering", configuration.steering?.let { JSONObject(it.toJson()) })
                .put("queued", configuration.queuedDraftId != null)
                .put("temporaryChat", configuration.temporaryChat?.let { JSONObject().put("personalized", it.personalized) })
                .put("files", JSONArray(configuration.files.map { file ->
                    JSONObject().put("fileId", file.fileId).put("libraryId", file.libraryId).put("name", file.name).put("mime", file.mime)
                })))
        if (configuration.regeneration != null) packet.put("mode", "regenerate")
        return execute(packet, request.scope.conversation.workspace, request.operationId, observe)
    }

    suspend fun follow(target: ConversationFollowTarget, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd = execute(
        JSONObject().put("mode", "follow").put("scope", target.scope).put("conversation", target.conversation)
            .put("head", target.head).put("prompt", target.prompt).put("topic", target.topic).put("exchange", target.exchange), target.scope, null, observe,
    )

    suspend fun changes(account: String, conversation: String, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd = execute(
        JSONObject().put("mode", "watch").put("scope", account).put("conversation", conversation), account, null, observe,
    )

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun execute(packet: JSONObject, account: String, input: String?, observe: suspend (TurnStreamEvent) -> Unit): TurnStreamEnd =
        withContext(Dispatchers.Main.immediate) {
            check(view == null)
            val loaded = CompletableDeferred<Unit>()
            val browser = createProviderWebView(context).apply {
                visibility = View.INVISIBLE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.isForMainFrame && request.url.toString() != DOCUMENT

                    override fun onPageFinished(view: WebView, url: String) {
                        if (view === this@LiveTurnTransport.view && url == DOCUMENT && view.url == DOCUMENT) loaded.complete(Unit)
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        loaded.completeExceptionally(ProviderReadFailure(0))
                        incoming?.fail(ProviderReadFailure(0))
                        return true
                    }
                }
            }
            view = browser
            try {
                browser.loadUrl(DOCUMENT)
                withTimeout(45_000) { loaded.await() }
                val nonce = UUID.randomUUID().toString()
                packet.put("nonce", nonce)
                val script = context.providerScript("turn-source.js")
                val initialized = suspendCancellableCoroutine { continuation ->
                    browser.evaluateJavascript("($script)($packet)") { if (continuation.isActive) continuation.resume(it == "true") }
                }
                if (!initialized) throw ProviderReadFailure(-2)
                val frames = ProviderEventInbox()
                incoming = frames
                val ports = browser.createWebMessageChannel()
                port = ports[0]
                ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(port: WebMessagePort, message: WebMessage) {
                        frames.offer(message.data.orEmpty())
                    }
                })
                browser.postWebMessage(WebMessage(nonce, arrayOf(ports[1])), "https://chatgpt.com".toUri())
                var authorized = false
                while (true) {
                    val text = withTimeout(if (authorized) 180_000 else 45_000) { frames.receive() }
                    val event = withContext(Dispatchers.Default) { JSONObject(text) }
                    if (event.optString("scope") != account) throw ProviderReadFailure(409)
                    val type = event.getString("type")
                    when (type) {
                        "heartbeat" -> Unit
                        "ready" -> {
                            observe(TurnStreamEvent.Ready)
                            ports[0].postMessage(WebMessage("P"))
                            authorized = true
                        }
                        "dispatch" -> observe(TurnStreamEvent.Dispatched)
                        "following" -> observe(TurnStreamEvent.Connected)
                        "feed_state" -> observe(TurnStreamEvent.FeedState(event.getBoolean("connected")))
                        "changed" -> observe(TurnStreamEvent.Changed(event.getString("conversation").also { require(CONVERSATION.matches(it)) }))
                        "handoff" -> {
                            val id = event.getString("conversation").also { require(CONVERSATION.matches(it)) }
                            val topic = event.getString("topic").also { require(it.length <= 512 && it.startsWith("conversation-") || it.length <= 512 && it.startsWith("conv-turn-low-ttl-")); require(it.none(Char::isISOControl)) }
                            val exchange = event.getString("exchange").also { require(it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl)) }
                            observe(TurnStreamEvent.Handoff(id, topic, exchange))
                        }
                        "input" -> {
                            require(input != null && event.getString("input") == input)
                            val id = event.getString("conversation").also { require(CONVERSATION.matches(it)) }
                            observe(TurnStreamEvent.Input(id))
                        }
                        "message" -> {
                            val id = event.getString("conversation").also { require(CONVERSATION.matches(it)) }
                            val (message, activity) = withContext(Dispatchers.Default) {
                                val response = ProviderResponse.parse(JSONObject().put("scope", account)
                                    .put("payload", JSONObject().put("message", event.getJSONObject("message"))).toString())
                                val message = listOf(response.streamMessage()).withWritingPatches(writingPatches(event, account)).single()
                                message to TurnStreamEvent.Activity(id, response.messageActivities(), message.sourceMessageId,
                                    response.messageActivityTiming(), response.messageHidesActivity())
                            }
                            observe(activity)
                            observe(TurnStreamEvent.Message(id, message))
                        }
                        "writing" -> {
                            val id = event.getString("conversation").also { require(CONVERSATION.matches(it)) }
                            val patches = withContext(Dispatchers.Default) { writingPatches(event, account) }
                            if (patches.isNotEmpty()) observe(TurnStreamEvent.Writing(id, patches))
                        }
                        "activity" -> {
                            val id = event.getString("conversation").also { require(CONVERSATION.matches(it)) }
                            val activity = withContext(Dispatchers.Default) {
                                ProviderResponse.parse(JSONObject().put("scope", account)
                                    .put("payload", JSONObject().put("update", event.getJSONObject("update"))).toString()).streamActivities()
                            }
                            if (activity.isNotEmpty()) observe(TurnStreamEvent.Activity(id, activity))
                        }
                        "stop_error" -> observe(TurnStreamEvent.StopFailed)
                        "end" -> {
                            ports[0].postMessage(WebMessage("A"))
                            val issue = event.optString("issue").takeIf { it in setOf("regeneration_changed", "branch_changed", "edit_scope", "edit_head", "edit_source", "edit_revision",
                                "edit_kind", "edit_hints", "edit_constructor", "edit_attachments", "edit_active", "steer_target", "steer_inactive", "steer_scope",
                                "queue_scope", "queue_head", "queue_active", "temporary_changed") }
                            return@withContext TurnStreamEnd(event.getBoolean("dispatched"), event.getString("reason"), event.optInt("status"), issue)
                        }
                        else -> throw ProviderReadFailure(-2)
                    }
                    ports[0].postMessage(WebMessage("A"))
                }
                @Suppress("UNREACHABLE_CODE")
                error("Unreachable")
            } finally {
                close()
            }
        }

    fun stop() { ui.post { port?.postMessage(WebMessage("S")) } }

    private fun writingPatches(event: JSONObject, account: String): List<WritingBlockPatch> {
        val patches = event.optJSONArray("writingPatches") ?: return emptyList()
        return (0 until patches.length()).mapNotNull { index ->
            patches.optJSONObject(index)?.let { patch ->
                ProviderResponse.parse(JSONObject().put("scope", account).put("payload", JSONObject().put("patch", patch)).toString()).writingBlockPatch()
            }
        }
    }

    fun close() {
        port?.let { runCatching { it.postMessage(WebMessage("X")) }; it.close() }
        port = null
        incoming?.close()
        incoming = null
        view?.destroy()
        view = null
    }

    private companion object {
        const val DOCUMENT = "https://chatgpt.com/"
        val CONVERSATION = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)
    }
}
