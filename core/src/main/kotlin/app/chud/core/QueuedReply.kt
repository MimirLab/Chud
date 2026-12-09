package app.chud.core

/** A queued draft depends on a reply; it is not a transmitted request with an invented parent. */
data class QueuedReplyAnchor(
    val conversation: String,
    val promptNode: String,
    val promptMessage: String,
    val head: String,
    val origin: String?,
    val task: RemoteTurnIdentity? = null,
) {
    init {
        require(listOf(conversation, promptNode, promptMessage, head).all { it.queueId() })
        require(origin == null || origin.queueId())
        require(task == null || task.sameTask(task))
    }
}

enum class QueuedReplyWait { RUNNING, SAVING, STATUS_UNAVAILABLE, FAILED }
enum class QueuedReplyChange { CONVERSATION, BRANCH, PROMPT, TASK }

sealed interface QueuedReplyResolution {
    data class Ready(val conversation: String, val parent: String) : QueuedReplyResolution
    data class Waiting(val reason: QueuedReplyWait) : QueuedReplyResolution
    data class Changed(val reason: QueuedReplyChange) : QueuedReplyResolution
}

internal fun RemoteTurnIdentity.confirmsQueuedResult(received: RemoteTurnIdentity?): Boolean =
    sameTask(this) && received != null && received.chime in setOf(null, 3) && turn == received.turn &&
        listOf(working to received.working, exchange to received.exchange).all { (expected, actual) ->
            (actual == null || actual.queueId()) && (expected == null || actual == null || expected == actual)
        }

private fun String.queueId(): Boolean = isNotBlank() && length <= 256 && all { it.code in 33..126 }
