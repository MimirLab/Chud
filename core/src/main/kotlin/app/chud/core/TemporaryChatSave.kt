package app.chud.core

/** The selected saved branch, without a second copy of its conversation text. */
data class TemporaryChatSaveTarget(val conversation: String, val head: String, val prefix: BranchPrefix) {
    init {
        require(conversation.matches(Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)))
        require(head.isNotBlank() && head.length <= 256)
    }
}
