package app.chud.core

/** A new answer variant reuses a saved prompt; it does not submit another user message. */
data class RegenerationTarget(
    val source: BranchTarget,
    val promptNode: String,
    val promptMessage: String,
    val promptSource: String,
    val promptPrefix: BranchPrefix,
    val existingMessages: List<String>,
    val variantCount: Int,
    val generation: ReplyGeneration? = null,
) {
    init {
        require(promptNode == promptMessage && promptNode.matches(Regex("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")))
        require(promptSource.length in 1..1_000_000 && variantCount >= 1)
        require(existingMessages.isNotEmpty() && existingMessages.size <= 100_000 && existingMessages.distinct() == existingMessages)
        require(existingMessages.all { it.isNotBlank() && it.length <= 256 })
    }
    val variantPurpose: String get() = if (variantCount == 1) "comparison_implicit" else "none"
}
