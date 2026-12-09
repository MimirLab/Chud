package app.chud.core

/** A user-selected tool, independent of their model and effort preferences. */
data class ComposerToolChoice(val id: String, val title: String) {
    init { require(id.matches(Regex("[a-z][a-z0-9_]{0,63}")) && title.isNotBlank() && title.length <= 1024) }
}
