package app.chud.core

/** A previously verified instruction's structural receipt, without its text or file metadata. */
data class SavedInstructionProof(
    val operationId: String,
    val requestedParent: String,
    val node: String,
    val observedParent: String,
    val fingerprint: String,
    val target: TurnSteering,
) {
    init {
        require(listOf(operationId, requestedParent, node, observedParent).all { it.isNotBlank() && it.length <= 256 })
        require(fingerprint.matches(Regex("[0-9a-f]{64}")))
        require(requestedParent == target.anchor)
    }
}

/** Exact UTF-8 input identity used only for source reconciliation after body retirement. */
fun turnInputDigest(text: String): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
