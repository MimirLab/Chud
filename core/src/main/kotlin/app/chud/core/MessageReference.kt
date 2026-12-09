package app.chud.core

/** Display data from one message's reference, never a capability to read account resources. */
data class CitationSource(
    val title: String?, val attribution: String?, val url: String?, val snippet: String?,
    val supporting: Boolean = false,
) {
    val destination: String? get() = url?.takeIf { ChatGptDestination.classify(it) != ChatGptLink.Invalid }
}

data class MessageReference(
    val kind: String?, val start: Int?, val end: Int?, val matchedText: String?,
    val sources: List<CitationSource>, val originalPayload: String,
) {
    val isWebCitation: Boolean get() = kind in setOf(
        "webpage", "webpage_extended", "grouped_webpages", "grouped_webpages_v2",
        "grouped_webpages_model_predicted_fallback", "sources_footnote", "url",
    )
}

/** UTF-16 indices into the unchanged block text, after checking provider code-point indices. */
data class CitationAnchor(val start: Int, val end: Int, val reference: Int, val marker: String)
