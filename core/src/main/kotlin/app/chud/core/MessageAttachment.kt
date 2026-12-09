package app.chud.core

import java.security.MessageDigest

private val attachmentId = Regex("[A-Za-z0-9_-]{1,192}")

data class AttachmentReference(val fileId: String, val libraryId: String? = null) {
    init {
        require(attachmentId.matches(fileId))
        require(libraryId == null || attachmentId.matches(libraryId))
    }
}

/** Original metadata stays recoverable; only a qualified reference enables a file action. */
data class MessageAttachment(
    val name: String?, val mime: String?, val byteCount: Long?,
    val reference: AttachmentReference?, val originalPayload: String,
) {
    val displayName: String get() = downloadName(name ?: "ChatGPT attachment")
    val key: String = MessageDigest.getInstance("SHA-256").digest(
        (if (reference == null) originalPayload else listOf(reference.fileId, reference.libraryId, name, mime, byteCount?.toString())
            .joinToString("") { value -> "${value?.length ?: -1}:${value.orEmpty()}" }).toByteArray(Charsets.UTF_8),
    ).joinToString("") { "%02x".format(it.toInt() and 255) }
}
