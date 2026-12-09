package app.chud.core

/** The provider fields consumed by a reply action, rather than a rendered-text approximation. */
data class ReplyActionSource(val snapshot: String, val canSave: Boolean) {
    fun sameContent(other: ReplyActionSource): Boolean = canSave == other.canSave && runCatching {
        com.google.gson.JsonParser.parseString(snapshot) == com.google.gson.JsonParser.parseString(other.snapshot)
    }.getOrDefault(false)
}
data class ReplyActionTarget(val conversation: String, val head: String, val node: String, val message: String,
                             val project: String?, val source: ReplyActionSource) {
    init {
        require(conversation.matches(Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)))
        require(listOf(head, node, message).all { it.isNotBlank() && it.length <= 256 })
        require(project == null || project.matches(Regex("g-p-[0-9a-f]{32}", RegexOption.IGNORE_CASE)))
        require(source.snapshot.length in 1..1_000_000)
    }
}
