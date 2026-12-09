package app.chud.core.provider

import app.chud.core.ConversationMessage
import app.chud.core.WritingDocument
import java.security.MessageDigest

/** Native grammar admission plus the exact provider source used to display this document. */
data class WritingSaveTarget(
    val conversation: String, val head: String, val node: String, val message: String,
    val key: String, val index: Long, val recordId: String?, val library: String?, val sourceDigest: String,
    val title: String?, val variant: String?,
    val recordPresent: Boolean = true,
) {
    fun libraryTarget() = library?.let { WritingLibraryTarget(conversation, head, node, message, key, it, sourceDigest) }
    fun sameDocument(other: WritingSaveTarget) = conversation == other.conversation && node == other.node &&
        message == other.message && key == other.key && index == other.index && (recordId ?: key) == (other.recordId ?: other.key) && library == other.library
}

fun ConversationMessage.writingSaveTarget(conversation: String, head: String, document: WritingDocument): WritingSaveTarget? {
    if (isHidden || isOptimistic || authorRole != "assistant" || status == "in_progress" || document.content == null || !document.closed || document.pageLinked) return null
    val key = document.key?.takeIf { it.isNotEmpty() && it.length <= 8192 } ?: return null
    val record = writingBlocks.records[key]
    if (record?.pageLinked == true) return null
    if (record == null && document.variant == "email" && (document.emailHeaders == null || !document.firstSaveReady)) return null
    val block = blocks.singleOrNull { document in it.documents } ?: return null
    return WritingSaveTarget(conversation, head, id, sourceMessageId, key, record?.index ?: document.index.toLong(), record?.id,
        record?.libraryFileId, block.sourceDigest ?: return null, record?.title ?: document.title, record?.variant ?: document.variant, record != null)
}

fun writingBodyDigest(body: String): String = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

fun writingEmailDigest(headers: app.chud.core.WritingEmailHeaders): String = writingBodyDigest("chud-writing-email-headers-v1\n" +
    listOf(headers.subject, headers.recipient, headers.cc, headers.bcc).joinToString("\n") { if (it == null) "-" else writingBodyDigest(it) })

data class WritingSaveBase(val digest: String, val version: WritingLibraryVersion?)
