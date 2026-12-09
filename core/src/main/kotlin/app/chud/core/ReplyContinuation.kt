package app.chud.core

/** A task ID is stronger evidence than a shared exchange or working group. */
fun RemoteTurnIdentity.sameTask(other: RemoteTurnIdentity?): Boolean =
    chime == 3 && other?.chime == 3 && turn.taskId() != null && turn == other.turn &&
        compatible(exchange, other.exchange) && compatible(working, other.working)

private fun RemoteTurnIdentity.confirmsTaskResult(other: RemoteTurnIdentity?): Boolean =
    chime == 3 && turn.taskId() != null && other != null && other.chime in setOf(null, 3) && turn == other.turn &&
        compatible(exchange, other.exchange) && compatible(working, other.working)

private fun String?.taskId(): String? = this?.takeIf { value ->
    value.isNotBlank() && value.length <= 256 && value.all { it.code in 33..126 }
}

private fun compatible(first: String?, second: String?): Boolean =
    (first == null || first.taskId() != null) && (second == null || second.taskId() != null) &&
        (first == null || second == null || first == second)

/** Advances only along one supplied ancestry; it never searches another branch for evidence. */
internal class ReplyContinuation(private val workMode: Boolean, input: ConversationMessage,
                                 private val verifiedInstructions: Set<String> = emptySet()) {
    private var identity = input.remoteTurn?.takeIf { it.sameTask(it) }
    private var conflict = false
    private var receiptContinuation = false
    var crossedFollowUp = false
        private set

    fun receive(message: ConversationMessage): Boolean {
        if (message.authorRole == "user") {
            val verified = message.sourceMessageId in verifiedInstructions
            if (!workMode || conflict || message.isHidden || message.isOptimistic ||
                !verified && message.remoteTurn?.sameTask(identity) != true) return false
            crossedFollowUp = true
            receiptContinuation = receiptContinuation || verified
            message.remoteTurn?.takeIf { it.sameTask(it) }?.let(::merge)
        } else if (message.authorRole == "assistant" && !message.isOptimistic) {
            message.remoteTurn?.takeIf { it.sameTask(it) }?.let(::merge)
        }
        return true
    }

    fun canComplete(message: ConversationMessage): Boolean = !message.isHidden && !message.isOptimistic &&
        message.authorRole == "assistant" && message.terminal &&
        (!crossedFollowUp || !conflict && (identity?.confirmsTaskResult(message.remoteTurn) == true || identity == null && receiptContinuation))

    private fun merge(next: RemoteTurnIdentity) {
        val previous = identity
        if (previous == null) identity = next
        else if (!previous.sameTask(next)) conflict = true
        else identity = previous.copy(working = previous.working ?: next.working,
            exchange = previous.exchange ?: next.exchange)
    }
}
