package app.chud.android

import app.chud.core.*
import app.chud.core.provider.ProviderThread

/** Delivery and exact-input identity needed by a queued successor, without a completed prompt body. */
internal data class TurnDependencyReference(
    val operationId: String,
    val parent: String,
    val inputDigest: String,
    val state: TurnState,
    val receipt: TurnReceipt?,
    val finished: Boolean,
    val conversation: String?,
)

/** Older unfinished/legacy intents and already verified compact receipts share graph qualification. */
internal sealed interface InstructionReference {
    val scope: TurnScope
    val target: TurnSteering
    fun confirmed(thread: ProviderThread): ConversationMessage?

    data class Intent(val request: TurnRequest) : InstructionReference {
        override val scope get() = request.scope
        override val target get() = requireNotNull(request.configuration?.steering)
        override fun confirmed(thread: ProviderThread) = thread.confirmedInstruction(request)
    }

    data class Verified(override val scope: TurnScope, val proof: SavedInstructionProof) : InstructionReference {
        override val target get() = proof.target
        override fun confirmed(thread: ProviderThread) = thread.confirmedInstruction(proof)
    }
}
