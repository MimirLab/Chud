package app.chud.core.provider

import app.chud.core.*

/** The transport projects the public post's messages into a separate read-only graph namespace. */
fun ProviderResponse.sharedPostThread(requested: String): ProviderThread {
    require(validSharePostId(requested) && payload.string("shared_post") == requested && payload.string("conversation_id") == requested)
    require(payload.string("post_audience") in setOf("public", "workspace"))
    val thread = parsedThread(requested)
    require(thread.selectedHead != null)
    return thread.copy(heads = listOf(thread.selectedHead), sharedPost = requested, shareAudience = if (payload.string("post_audience") == "workspace") ShareAudience.WORKSPACE else ShareAudience.PUBLIC,
        privacy = app.chud.core.ConversationPrivacy.Ordinary, sharedSnapshot = true)
}
fun ProviderThread.confirmsSharedReply(target: ReplyShareTarget): Boolean {
    if (sharedPost == null) return false
    val visible = visibleMessages()
    return visible.size == target.messages.size && visible.zip(target.messages).all { (actual, expected) ->
        actual.sourceMessageId == expected.message && actual.shareSnapshot?.let(expected::sameContent) == true
    }
}

fun ProviderResponse.shareAudience(): ShareAudience = when (payload.string("audience")) {
    "public" -> ShareAudience.PUBLIC
    "workspace" -> ShareAudience.WORKSPACE
    else -> throw IllegalArgumentException("Share audience unavailable")
}

fun ProviderThread.confirmsSharedConversation(target: ReplyShareTarget, liveWorkspace: Boolean = false): Boolean {
    val all = visibleMessages()
    val selected = all.take(target.conversationPrefix.visibleCount)
    return sharedPost == null && (liveWorkspace || all.size == selected.size) &&
        selected.lastOrNull()?.sourceMessageId == target.source.reply.message && sharedBodyPrefix(selected) == target.conversationPrefix
}

/** Public snapshots omit explicit null author names. Requalify the frozen original before normalizing only that representation. */
fun ProviderThread.confirmsSharedConversation(target: ReplyShareTarget, original: ProviderThread, liveWorkspace: Boolean = false): Boolean {
    if (confirmsSharedConversation(target, liveWorkspace)) return true
    if (sharedPost != null || !original.canShare(target)) return false
    val all = visibleMessages()
    val selected = all.take(target.conversationPrefix.visibleCount)
    return (liveWorkspace || all.size == selected.size) && selected.lastOrNull()?.sourceMessageId == target.source.reply.message &&
        sharedBodyPrefix(selected, true) == sharedBodyPrefix(original.visibleMessages(target.source.reply.node), true)
}

fun ProviderResponse.ownedShareIds(): Set<String> {
    val ids = requireNotNull(payload.array("ids")).map { requireNotNull(it.takeIf { value -> value.isJsonPrimitive && value.asJsonPrimitive.isString }?.asString) }
    require(ids.size <= 100_000 && ids.all(::validSharePostId) && ids.distinct() == ids)
    return ids.toSet()
}
