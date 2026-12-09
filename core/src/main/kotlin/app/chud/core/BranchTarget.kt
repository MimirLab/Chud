package app.chud.core

data class BranchPrefix(val fingerprint: String, val visibleCount: Int) {
    init { require(fingerprint.matches(Regex("[0-9a-f]{64}")) && visibleCount > 0) }
}
data class BranchTarget(val reply: ReplyActionTarget, val prefix: BranchPrefix)
data class BranchReceipt(val conversation: String, val head: String?) {
    init {
        require(conversation.matches(Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)))
        require(head == null || head.isNotBlank() && head.length <= 256)
    }
}
