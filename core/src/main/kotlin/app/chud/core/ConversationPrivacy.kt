package app.chud.core

/** Retention is separate from permission to read or act through the provider session. */
data class ConversationPrivacy(val temporary: Boolean? = null, val restricted: Boolean? = null) {
    val permitsAutomaticPersistence: Boolean get() = temporary == false && restricted == false

    companion object {
        val Unknown = ConversationPrivacy()
        val Ordinary = ConversationPrivacy(temporary = false, restricted = false)
    }
}
