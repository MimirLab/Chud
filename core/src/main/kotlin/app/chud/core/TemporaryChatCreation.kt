package app.chud.core

/** Frozen new-chat intent. Null means the account did not offer a personalization choice. */
data class TemporaryChatCreation(val personalized: Boolean? = null)
