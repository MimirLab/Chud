package app.chud.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import app.chud.core.ChatGptDestination
import app.chud.core.ChatGptLink
import app.chud.core.provider.ProviderConversationPage
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class IncomingChatGptLinksTest {
    private val id = "00000000-0000-4000-8000-000000000001"
    private val message = "00000000-0000-4000-8000-000000000002"
    private fun view(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    @Test fun browserDataAndTextSharesUseTheirOwnActionContracts() {
        val inbox = IncomingChatGptLinks()
        inbox.accept(view("http://www.chatgpt.com/c/$id#message-$message").putExtra(Intent.EXTRA_TEXT, "https://example.test/ignored"))
        assertEquals(ChatGptLink.Conversation(id, message), inbox.pending?.target)
        inbox.accept(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://chatgpt.com/s/synthetic_post"))
        assertEquals(ChatGptLink.SharedPost("synthetic_post"), inbox.pending?.target)
        val retained = inbox.pending
        inbox.accept(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_TEXT, "https://chatgpt.com/"))
        inbox.accept(Intent(Intent.ACTION_MAIN))
        assertEquals(retained, inbox.pending)
    }

    @Test fun onlyExactWebHostsEnterFromViewAndMalformedOrOversizedInputsStayNative() {
        val inbox = IncomingChatGptLinks()
        for (url in listOf("https://example.test/", "https://chatgpt.com.example.test/", "file:///private/file",
            "https://person@chatgpt.com/", "https://chatgpt.com:443/", "https://auth.openai.com/log-in")) {
            inbox.accept(view(url)); assertEquals(ChatGptLink.Invalid, inbox.pending?.target)
        }
        inbox.accept(view("https://chatgpt.com/scheduled-task/synthetic")); assertEquals(ChatGptLink.Unavailable, inbox.pending?.target)
        inbox.accept(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "x".repeat(8193)))
        assertEquals(ChatGptLink.Invalid, inbox.pending?.target)
        inbox.accept(Intent(Intent.ACTION_SEND).setType("text/plain")); assertEquals(ChatGptLink.Invalid, inbox.pending?.target)
    }

    @Test fun repeatedUrlsHaveNewDeliveriesAndAnOlderAcknowledgementCannotConsumeTheNewOne() {
        val inbox = IncomingChatGptLinks()
        inbox.accept(view("https://chatgpt.com/c/$id")); val first = requireNotNull(inbox.pending)
        inbox.accept(view("https://chatgpt.com/c/$id")); val second = requireNotNull(inbox.pending)
        assertNotEquals(first.id, second.id); assertEquals(first.target, second.target)
        inbox.consume(first.id); assertEquals(second, inbox.pending)
        inbox.consume(second.id); assertNull(inbox.pending)
    }

    @Test fun pendingNavigationRestoresOnlyCanonicalTypedIdentityAndOriginalWorkspace() {
        val scope = "a".repeat(64)
        val project = "g-p-" + "1".repeat(32)
        val targets = listOf(ChatGptLink.Projects, ChatGptLink.Project(project), ChatGptLink.Conversation(id, message, project),
            ChatGptLink.SharedConversation(id, message, true), ChatGptLink.SharedPost("synthetic_post", message))
        for (target in targets) {
            val saved = Bundle(); IncomingChatGptLinks().save(saved, PendingNativeLink(target, scope))
            val restored = IncomingChatGptLinks(); restored.restore(saved, view("https://chatgpt.com/c/$message"))
            assertEquals(target, restored.pending?.target); assertEquals(scope, restored.pending?.scope)
        }
        val inbox = IncomingChatGptLinks(); inbox.accept(view("https://chatgpt.com/c/$id?token=synthetic-secret#message-$message"))
        val saved = Bundle(); inbox.save(saved, null)
        assertFalse(saved.toString().contains("synthetic-secret"))
        val restored = IncomingChatGptLinks(); restored.restore(saved, null)
        assertEquals(ChatGptLink.Conversation(id, message), restored.pending?.target)
    }

    @Test fun handledLaunchesDoNotReplayAndNewDeliveriesSupersedeWaitingTargets() = runBlocking {
        val original = view("https://chatgpt.com/c/$id")
        val inbox = IncomingChatGptLinks(); inbox.restore(null, original); inbox.consume(requireNotNull(inbox.pending).id)
        val saved = Bundle(); inbox.save(saved, null)
        val restored = IncomingChatGptLinks(); restored.restore(saved, original); assertNull(restored.pending)
        IncomingChatGptLinks().apply { restore(Bundle(), original); assertNull(pending) }
        restored.accept(original); assertEquals(ChatGptLink.Conversation(id, null), restored.pending?.target)
        withContext(Dispatchers.Main) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val feed = object : ProjectFixtureFeed() { override suspend fun list(offset: Int, scope: String?): ProviderConversationPage = throw ProviderReadFailure(401) }
            try {
                val workspace = NativeWorkspaceState(feed, jobs); workspace.refresh()
                withTimeout(5_000) { while (!workspace.needsSignIn) delay(5) }
                workspace.followIncoming(requireNotNull(restored.pending)); assertNotNull(workspace.pendingNativeLink())
                workspace.followIncoming(IncomingLinkDelivery("new-invalid", ChatGptLink.Invalid))
                assertNull(workspace.pendingNativeLink()); assertNotNull(workspace.linkNotice)
            } finally { jobs.cancel() }
        }
    }

    @Test fun restoredScopedTargetsCannotOpenInAnotherVerifiedWorkspace() = runBlocking {
        withContext(Dispatchers.Main) {
            val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val next = "b".repeat(64)
            val feed = object : ProjectFixtureFeed() { override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage(next, emptyList(), null) }
            try {
                val workspace = NativeWorkspaceState(feed, jobs); workspace.refresh()
                withTimeout(5_000) { while (workspace.accountScope != next) delay(5) }
                workspace.followIncoming(IncomingLinkDelivery("restored", ChatGptLink.Conversation(id, message), "a".repeat(64)))
                assertNull(workspace.selected); assertNull(workspace.pendingNativeLink()); assertTrue(workspace.linkNotice.orEmpty().contains("different ChatGPT workspace"))
            } finally { jobs.cancel() }
        }
    }
}
