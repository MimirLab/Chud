package app.chud.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatGptDestinationTest {
    @Test
    fun browserNavigationUpgradesOnlyExactDeclaredHostsAndRetainsAddressIdentity() {
        val id = "00000000-0000-4000-8000-000000000900"
        for (host in ChatGptDestination.supportedLinkHosts) {
            val incoming = "http://$host/c/$id?q=unchanged%2Fvalue#message-$id"
            val canonical = "https://$host/c/$id?q=unchanged%2Fvalue#message-$id"
            assertEquals(canonical, ChatGptDestination.browserAddress(incoming))
            assertEquals(ChatGptLink.Conversation(id, id), ChatGptDestination.classify(canonical))
        }
        listOf("http://example.test/", "https://chatgpt.com.example.test/", "https://person@chatgpt.com/",
            "https://chatgpt.com:443/", "https://chatgpt.com./", "javascript:alert(1)", "//chatgpt.com/",
            "/c/$id", "https://auth.openai.com/log-in", "https://chatgpt.com/" + "x".repeat(8192))
            .forEach { assertNull(ChatGptDestination.browserAddress(it), it) }
        assertEquals(ChatGptLink.Invalid, ChatGptDestination.classify("http://chatgpt.com/c/$id"))
    }

    @Test
    fun savedAccountAddressesKeepTypedNamespacesAndDiscardOriginalQueries() {
        val id = "00000000-0000-4000-8000-000000000900"
        val project = "g-p-0123456789abcdef0123456789abcdef"
        val destinations = listOf(ChatGptLink.Projects, ChatGptLink.Project(project), ChatGptLink.Conversation(id, id, project),
            ChatGptLink.SharedConversation(id, id, true), ChatGptLink.SharedPost("post_fixture", id))
        for (target in destinations) assertEquals(target, ChatGptDestination.classify(ChatGptDestination.accountAddress(target)))
        val target = ChatGptDestination.classify("https://chatgpt.com/c/$id?token=synthetic-secret#message-$id") as ChatGptLink.Conversation
        assertEquals("https://chatgpt.com/c/$id#message-$id", ChatGptDestination.accountAddress(target))
    }
    @Test
    fun onlyOfficialAuthenticationPagesCanBeShownInsideSignIn() {
        assertTrue(ChatGptDestination.isProviderSignInPage("https://chatgpt.com/auth/login"))
        assertTrue(ChatGptDestination.isProviderSignInPage("https://chatgpt.com/auth/callback"))
        assertTrue(ChatGptDestination.isProviderSignInPage("https://auth.openai.com/log-in"))
        assertFalse(ChatGptDestination.isProviderSignInPage(ChatGptDestination.HOME))
        assertFalse(ChatGptDestination.isProviderSignInPage("https://chatgpt.com/c/00000000-0000-4000-8000-000000000900"))
        assertFalse(ChatGptDestination.isProviderSignInPage("https://accounts.google.com/o/oauth2/auth"))
        assertFalse(ChatGptDestination.isProviderSignInPage("https://chatgpt.com.example.test/auth/login"))
        assertFalse(ChatGptDestination.isProviderSignInPage("https://chatgpt.com/auth/%2e%2e/"))
    }

    @Test
    fun authenticationCallbackMustFinishBeforeTheWorkspaceSessionIsChecked() {
        for (host in listOf("chatgpt.com", "chat.openai.com")) {
            val callback = "https://$host/api/auth/callback/openai?code=synthetic-code&state=synthetic-state"
            assertTrue(ChatGptDestination.isProviderSignInPage(callback), callback)
            assertEquals(ChatGptLink.Connection, ChatGptDestination.classify(callback))
        }
        assertTrue(ChatGptDestination.isProviderSignInPage("https://chatgpt.com/api/auth/callback"))
        for (url in listOf(
            "https://chatgpt.com/api/auth/session", "https://chatgpt.com/backend-api/me",
            "https://chatgpt.com/api/auth/callback-other", "https://chatgpt.com/api/auth/callback/%2e%2e/session",
            "https://chatgpt.com/api/auth/%63allback/openai", "https://chatgpt.com.example.test/api/auth/callback/openai",
            "https://person@chatgpt.com/api/auth/callback/openai", "http://chatgpt.com/api/auth/callback/openai",
        )) assertFalse(ChatGptDestination.isProviderSignInPage(url), url)
    }

    @Test
    fun conversationRoutesKeepTheirThreadAndMessageIdentity() {
        val id = "00000000-0000-4000-8000-000000000900"
        val message = "00000000-0000-4000-8000-000000000901"
        val targeted = "https://chatgpt.com/c/$id?model=auto&x=%2Fa&x=2#message-$message"
        val project = "g-p-0123456789abcdef0123456789abcdef"
        val projectConversation = "https://chatgpt.com/g/$project-writing/c/$id"
        assertEquals(ChatGptLink.Conversation(id, message), ChatGptDestination.classify(" $targeted\n"))
        assertEquals(ChatGptLink.Conversation(id, null, project), ChatGptDestination.classify(projectConversation))
        assertEquals(ChatGptLink.Project(project), ChatGptDestination.classify("https://chatgpt.com/g/$project-writing/project"))
        assertEquals(ChatGptLink.SharedConversation(id, null), ChatGptDestination.classify("https://chatgpt.com/share/$id"))
        assertEquals(ChatGptLink.Conversation(id, message), ChatGptDestination.classify("/c/$id#$message"))
        assertEquals(ChatGptLink.Conversation(id, null), ChatGptDestination.classify("https://chat.openai.com/c/$id"))
    }

    @Test
    fun supportedSettingsRoutesStayInTheNativeSettingsScreen() {
        assertEquals(ChatGptLink.Settings(ChatGptSettingsPage.INDEX), ChatGptDestination.classify("/settings"))
        assertEquals(ChatGptLink.Settings(ChatGptSettingsPage.USAGE), ChatGptDestination.classify("https://chatgpt.com/#settings/Usage"))
        assertEquals(ChatGptLink.Settings(ChatGptSettingsPage.APPEARANCE), ChatGptDestination.classify("/settings/appearance/"))
        assertEquals(ChatGptLink.Unavailable, ChatGptDestination.classify("https://chatgpt.com/#settings/pets"))
    }

    @Test
    fun unsupportedPlatformRoutesStayInsideChudAndInvalidUrlsAreRejected() {
        val path = "/c/00000000-0000-4000-8000-000000000900"
        val invalid = listOf(
            "http://chatgpt.com$path",
            "https://chatgpt.com@example.test$path",
            "https://person@chatgpt.com$path",
            "https://chatgpt.com:443$path",
            "intent://chatgpt.com$path",
            "//chatgpt.com$path",
        )
        invalid.forEach { assertEquals(ChatGptLink.Invalid, ChatGptDestination.classify(it), it) }
        val unavailable = listOf(
            "https://chatgpt.com./$path",
            "https://chatgpt.com/../$path",
            "https://chatgpt.com/%63$path",
            "https://chatgpt.com/share/incomplete",
            "https://chatgpt.com/gpts",
            "https://files.oaiusercontent.com/attachment",
            "https://help.openai.com/en/articles/1",
        )
        unavailable.forEach { assertEquals(ChatGptLink.Unavailable, ChatGptDestination.classify(it), it) }
    }

    @Test
    fun distinguishesOfficialPagesBrowserIdentityAndExternalLinks() {
        assertEquals("chatgpt.com", ChatGptDestination.inAppHost(ChatGptDestination.HOME))
        assertEquals("auth.openai.com", ChatGptDestination.inAppHost("https://auth.openai.com/log-in"))
        assertNull(ChatGptDestination.inAppHost("https://accounts.google.com/o/oauth2/auth"))
        assertTrue(ChatGptDestination.requiresExternalIdentityProvider("https://accounts.google.com/o/oauth2/auth"))
        assertFalse(ChatGptDestination.requiresExternalIdentityProvider("https://accounts.google.com.example.test/"))
        assertEquals(ChatGptLink.Home, ChatGptDestination.classify(ChatGptDestination.HOME))
        assertEquals(ChatGptLink.Connection, ChatGptDestination.classify("https://chatgpt.com/auth/login?next=https://example.test"))
        val url = "https://example.test/source?q=exact%2Fvalue#result"
        assertEquals(ChatGptLink.External(url), ChatGptDestination.classify(url))
        val lookalike = "https://chatgpt.com.example.test/"
        assertEquals(ChatGptLink.External(lookalike), ChatGptDestination.classify(lookalike))
        for (url in listOf("http://example.test/", "javascript:alert(1)", "file:///tmp/chatgpt.com", "https://user@chatgpt.com/")) {
            assertEquals(ChatGptLink.Invalid, ChatGptDestination.classify(url), url)
            assertNull(ChatGptDestination.inAppHost(url), url)
        }
    }
}
