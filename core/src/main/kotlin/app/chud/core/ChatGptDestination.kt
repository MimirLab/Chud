package app.chud.core

import java.net.URI

enum class ChatGptSettingsPage(val segment: String) {
    INDEX(""), ACCOUNT("account"), USAGE("usage"), APPEARANCE("appearance"),
    ARCHIVED_CHATS("archived-chats"), DATA_CONTROLS("data-controls"), SHARED_LINKS("shared-links"), VOICE("voice"),
    PERSONALIZATION("personalization"), SAVED_MEMORIES("personalization/memories"), APP_LINKS("app-links"),
}

sealed interface ChatGptLink {
    data object Home : ChatGptLink
    data object Connection : ChatGptLink
    data class Settings(val page: ChatGptSettingsPage) : ChatGptLink
    sealed interface AccountDestination : ChatGptLink
    data object Projects : AccountDestination
    data class Project(val id: String) : AccountDestination
    sealed interface Reader : AccountDestination {
        val id: String
        val messageId: String?
    }
    data class Conversation(override val id: String, override val messageId: String?, val projectId: String? = null) : Reader
    data class SharedConversation(
        override val id: String, override val messageId: String?, val workspaceLink: Boolean = false,
    ) : Reader
    data class SharedPost(override val id: String, override val messageId: String? = null) : Reader
    data class External(val url: String) : ChatGptLink
    data object Unavailable : ChatGptLink
    data object Invalid : ChatGptLink
}

object ChatGptDestination {
    const val HOME = "https://chatgpt.com/"
    private const val HOST = "chatgpt.com"
    private val authHosts = setOf("auth.openai.com", "auth0.openai.com", "setup.auth.openai.com")
    private val webHosts = authHosts + setOf(HOST, "chat.openai.com")
    private val conversationHosts = setOf(HOST, "www.chatgpt.com", "chat.openai.com")
    val supportedLinkHosts: Set<String> get() = conversationHosts
    private val platformDomains = setOf(HOST, "openai.com", "oaiusercontent.com", "oaistatic.com")
    private val externalIdentityHosts = setOf(
        "accounts.google.com",
        "appleid.apple.com",
        "account.apple.com",
        "login.microsoftonline.com",
        "login.live.com",
    )
    private const val UUID = "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}"
    private val projectSegment = "(g-p-[0-9a-f]{32})(?:-[a-z0-9][a-z0-9-]{0,127})?"
    private val conversationPath = Regex(
        "/(?:g/$projectSegment/)?c/($UUID)/?",
        RegexOption.IGNORE_CASE,
    )
    private val sharedPath = Regex("/share/(e/)?($UUID)/?", RegexOption.IGNORE_CASE)
    private val projectPath = Regex("/g/$projectSegment/project/?", RegexOption.IGNORE_CASE)
    private val messageFragment = Regex("(?:message-)?($UUID)", RegexOption.IGNORE_CASE)

    fun inAppHost(url: String): String? = secureHost(url)?.takeIf { it in webHosts }

    fun isProviderSignInPage(url: String): Boolean {
        val host = inAppHost(url) ?: return false
        if (host in authHosts) return true
        val uri = URI(url)
        val path = uri.rawPath
        // The callback response establishes the session. Cancelling it and checking first
        // sends a fresh installation back to sign-in before its session cookie exists.
        val authentication = path == "/auth" || path.startsWith("/auth/") ||
            path == "/api/auth/callback" || path.startsWith("/api/auth/callback/")
        return authentication &&
            uri.path.split('/').none { it == "." || it == ".." }
    }

    fun requiresExternalIdentityProvider(url: String): Boolean = secureHost(url) in externalIdentityHosts

    /** Browser deliveries may upgrade an exact declared ChatGPT host without a cleartext request. */
    fun browserAddress(input: String): String? {
        if (input.length !in 1..8192) return null
        val exact = input.trim()
        val uri = runCatching { URI(exact) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host !in conversationHosts || !uri.rawAuthority.equals(host, ignoreCase = true)) return null
        return when {
            uri.scheme.equals("https", true) -> exact
            uri.scheme.equals("http", true) -> "https" + exact.substring(exact.indexOf(':'))
            else -> null
        }
    }

    /** Minimal navigation metadata; original query strings and credentials are never saved here. */
    fun accountAddress(link: ChatGptLink.AccountDestination): String = HOME + when (link) {
        ChatGptLink.Projects -> "projects"
        is ChatGptLink.Project -> "g/${link.id}/project"
        is ChatGptLink.Conversation -> (link.projectId?.let { "g/$it/" } ?: "") + "c/${link.id}" +
            (link.messageId?.let { "#message-$it" } ?: "")
        is ChatGptLink.SharedConversation -> "share/" + (if (link.workspaceLink) "e/" else "") + link.id +
            (link.messageId?.let { "#message-$it" } ?: "")
        is ChatGptLink.SharedPost -> "s/${link.id}" + (link.messageId?.let { "#message-$it" } ?: "")
    }

    fun classify(input: String): ChatGptLink {
        val exact = input.trim()
        val url = if (exact.startsWith('/') && !exact.startsWith("//")) HOME.dropLast(1) + exact else exact
        val host = secureHost(url) ?: return ChatGptLink.Invalid
        val identity = host.trimEnd('.')
        if (platformDomains.none { identity == it || identity.endsWith(".$it") }) return ChatGptLink.External(url)
        if (isProviderSignInPage(url)) return ChatGptLink.Connection
        if (host !in conversationHosts) return ChatGptLink.Unavailable
        val uri = URI(url)
        val path = uri.rawPath.ifEmpty { "/" }
        val settingsPath = path.trimEnd('/')
        val settingsFragment = uri.rawFragment?.trimEnd('/')
        val segment = when {
            settingsPath == "/settings" -> ""
            settingsPath.startsWith("/settings/") -> settingsPath.removePrefix("/settings/")
            path == "/" && settingsFragment == "settings" -> ""
            path == "/" && settingsFragment?.startsWith("settings/") == true -> settingsFragment.removePrefix("settings/")
            else -> null
        }
        if (segment.equals("personalization", ignoreCase = true) &&
            uri.rawQuery.orEmpty().split('&').any { it == "modal=memories" }
        ) return ChatGptLink.Settings(ChatGptSettingsPage.SAVED_MEMORIES)
        if (segment != null) return ChatGptSettingsPage.entries.firstOrNull { it.segment.equals(segment, ignoreCase = true) }
            ?.let { ChatGptLink.Settings(it) } ?: when (segment.lowercase()) {
                "datacontrols" -> ChatGptLink.Settings(ChatGptSettingsPage.DATA_CONTROLS)
                "datacontrols/archivedchats" -> ChatGptLink.Settings(ChatGptSettingsPage.ARCHIVED_CHATS)
                else -> ChatGptLink.Unavailable
            }
        if (path == "/") return ChatGptLink.Home
        if (path == "/archive" || path == "/archive/") return ChatGptLink.Settings(ChatGptSettingsPage.ARCHIVED_CHATS)
        if (path == "/projects" || path == "/projects/") return ChatGptLink.Projects
        val message = uri.rawFragment?.let(messageFragment::matchEntire)?.groupValues?.get(1)?.lowercase()
        conversationPath.matchEntire(path)?.let {
            return ChatGptLink.Conversation(it.groupValues[2].lowercase(), message, it.groups[1]?.value?.lowercase())
        }
        sharedPath.matchEntire(path)?.let {
            return ChatGptLink.SharedConversation(it.groupValues[2].lowercase(), message, workspaceLink = it.groups[1] != null)
        }
        Regex("/s/([A-Za-z0-9_-]{1,128})/?").matchEntire(path)?.groupValues?.get(1)?.takeIf(::validSharePostId)?.let {
            return ChatGptLink.SharedPost(it, message)
        }
        projectPath.matchEntire(path)?.let { return ChatGptLink.Project(it.groupValues[1].lowercase()) }
        return ChatGptLink.Unavailable
    }

    private fun secureHost(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (!uri.rawAuthority.equals(host, ignoreCase = true)) return null
        return host
    }

}
