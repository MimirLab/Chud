package app.chud.android

import app.chud.core.ConversationMessage
import app.chud.core.textWithSources
import app.chud.core.provider.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class WritingReplyCopyTooLarge : Exception()

/** Explicit Copy reads complete current bodies; automatic previews never supply clipboard authority. */
internal suspend fun currentWritingReplyCopy(
    message: ConversationMessage, conversation: String, head: String,
    load: suspend (WritingLibraryTarget, WritingLibraryVersion?) -> WritingLibraryObservation,
): String {
    val bodies = linkedMapOf<String, String>()
    var bytes = 0L
    for (block in message.blocks) {
        val documents = block.documents.filter { it.libraryFileId != null }
        for (document in documents) {
            if (documents.any { it.opening < document.opening && document.opening < it.bodyEnd }) continue
            val target = requireNotNull(message.writingLibraryTarget(conversation, head, document))
            if (target.key in bodies) continue
            val content = requireNotNull(load(target, null).content)
            bytes += withContext(Dispatchers.Default) { content.toByteArray(Charsets.UTF_8).size }
            if (bytes > 16 * 1024 * 1024) throw WritingReplyCopyTooLarge()
            bodies[target.key] = content
        }
    }
    // Keep ordinary reply Copy's synchronous snapshot semantics while tokens arrive.
    // Only Library documents require asynchronous current-body preparation.
    if (bodies.isEmpty()) return message.textWithSources()
    return withContext(Dispatchers.Default) {
        message.textWithSources(bodies).also {
            if (bodies.isNotEmpty() && it.toByteArray(Charsets.UTF_8).size > 16 * 1024 * 1024) throw WritingReplyCopyTooLarge()
        }
    }
}
