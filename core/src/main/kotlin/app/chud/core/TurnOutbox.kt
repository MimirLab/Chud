package app.chud.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class TurnScope(val conversation: ConversationKey, val accountGeneration: Long)

data class TurnFile(
    val fileId: String, val libraryId: String, val name: String, val mime: String,
    val attachmentId: String? = null,
)

data class TurnConfiguration(
    val model: String,
    val effort: String?,
    val workMode: Boolean,
    val conversationId: String?,
    val projectId: String? = null,
    val files: List<TurnFile> = emptyList(),
    val questionReply: QuestionReply? = null,
    val promptEdit: PromptEdit? = null,
    val steering: TurnSteering? = null,
    val composerParent: String? = null,
    val queuedDraftId: String? = null,
    val disabledPluginIds: List<String>? = null,
    val branchTarget: BranchTarget? = null,
    val regeneration: RegenerationTarget? = null,
    val tool: ComposerToolChoice? = null,
    val temporaryChat: TemporaryChatCreation? = null,
)

data class TurnRequest(
    val operationId: String,
    val scope: TurnScope,
    val parentMessageId: String,
    val text: String,
    val configuration: TurnConfiguration? = null,
) {
    init {
        require(operationId.isNotBlank() && parentMessageId.isNotBlank())
        configuration?.temporaryChat?.let {
            require(configuration.conversationId == null && configuration.branchTarget == null && configuration.regeneration == null &&
                configuration.promptEdit == null && configuration.steering == null && configuration.questionReply == null && configuration.queuedDraftId == null)
        }
        require(if (configuration?.regeneration == null) text.isNotBlank() else text.isEmpty())
        configuration?.regeneration?.let { target ->
            require(configuration.conversationId == target.source.reply.conversation && scope.conversation.conversation == configuration.conversationId)
            require(parentMessageId == target.promptMessage && configuration.projectId == target.source.reply.project)
            require(configuration.promptEdit == null && configuration.steering == null && configuration.questionReply == null &&
                configuration.queuedDraftId == null && configuration.disabledPluginIds == null && configuration.branchTarget == null && configuration.files.isEmpty())
            require(operationId !in target.existingMessages)
        }
        configuration?.branchTarget?.let { branch ->
            require(configuration.conversationId == null && configuration.promptEdit == null && configuration.steering == null &&
                configuration.questionReply == null && configuration.queuedDraftId == null && configuration.disabledPluginIds == null)
            require(configuration.projectId == branch.reply.project && parentMessageId == branch.reply.node)
            require(scope.conversation.conversation != branch.reply.conversation && operationId != branch.reply.message)
        }
        configuration?.disabledPluginIds?.let { ids ->
            require(configuration.workMode && configuration.conversationId == null && configuration.steering == null &&
                configuration.promptEdit == null && configuration.questionReply == null && configuration.queuedDraftId == null)
            require(ids.size <= 4096 && ids.distinct() == ids && ids.all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,255}")) })
        }
        configuration?.tool?.let {
            require(configuration.steering == null && configuration.promptEdit == null && configuration.questionReply == null && configuration.regeneration == null)
        }
        configuration?.queuedDraftId?.let { queued ->
            require(queued.isNotBlank() && queued.length <= 256 && queued.all { it.code in 33..126 })
            require(configuration.steering == null && configuration.promptEdit == null && configuration.questionReply == null)
            require(configuration.conversationId == scope.conversation.conversation)
        }
        configuration?.steering?.let { target ->
            require(configuration.workMode && configuration.promptEdit == null)
            require(configuration.conversationId == target.conversation && scope.conversation.conversation == target.conversation)
            require(parentMessageId == target.anchor && operationId != target.sourceMessage && operationId != target.promptMessage)
        }
        configuration?.promptEdit?.let { edit ->
            require(configuration.workMode == (edit.mode == PromptEditMode.WORK_FOLLOWUP))
            require(configuration.questionReply == null && configuration.files.isEmpty())
            require(configuration.conversationId == edit.conversation && scope.conversation.conversation == edit.conversation)
            require(parentMessageId == edit.submissionParent && operationId != edit.message)
        }
    }
}

enum class TurnState { READY, ACCEPTANCE_UNKNOWN, ACKNOWLEDGED, REJECTED }

sealed interface TurnReceipt {
    val operationId: String
    val scope: TurnScope
    val parentMessageId: String

    data class Accepted(
        override val operationId: String,
        override val scope: TurnScope,
        override val parentMessageId: String,
        val remoteTurnId: String,
        val observedParentMessageId: String? = null,
    ) : TurnReceipt {
        init {
            require(remoteTurnId.isNotBlank())
            require(observedParentMessageId == null || observedParentMessageId.isNotBlank() && observedParentMessageId.length <= 256)
        }
    }

    data class Rejected(
        override val operationId: String,
        override val scope: TurnScope,
        override val parentMessageId: String,
        val code: String,
    ) : TurnReceipt {
        init { require(code.isNotBlank()) }
    }
}

data class PendingTurn(val request: TurnRequest, val state: TurnState, val receipt: TurnReceipt?)

interface TurnJournal {
    fun stage(request: TurnRequest): PendingTurn
    fun read(scope: TurnScope, operationId: String): PendingTurn

    /** Commits ACCEPTANCE_UNKNOWN before returning the only permit to transmit. */
    fun claim(scope: TurnScope, operationId: String): TurnRequest?

    fun settle(receipt: TurnReceipt): PendingTurn
}

/** Only the operation adapter can supply authoritative acceptance or rejection. */
interface TurnProvider {
    suspend fun prepare(request: TurnRequest) {}
    suspend fun transmit(request: TurnRequest): TurnReceipt?
    suspend fun reconcile(request: TurnRequest): TurnReceipt?
}

class ScopedTurnOutbox(
    private val scope: TurnScope,
    private val journal: TurnJournal,
    private val provider: TurnProvider,
    private val storageDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun stage(request: TurnRequest): PendingTurn {
        require(request.scope == scope) { "Turn is outside the configured scope." }
        return withContext(storageDispatcher) { journal.stage(request) }
    }

    suspend fun send(operationId: String): PendingTurn {
        val staged = inspect(operationId)
        if (staged.state != TurnState.READY) return staged
        provider.prepare(staged.request)
        val request = withContext(storageDispatcher) { journal.claim(scope, operationId) }
            ?: return inspect(operationId)
        val receipt = provider.transmit(request) ?: return inspect(operationId)
        return acceptReceipt(request, receipt)
    }

    suspend fun reconcile(operationId: String): PendingTurn {
        val pending = inspect(operationId)
        if (pending.state != TurnState.ACCEPTANCE_UNKNOWN) return pending
        val receipt = provider.reconcile(pending.request) ?: return inspect(operationId)
        return acceptReceipt(pending.request, receipt)
    }

    private suspend fun inspect(operationId: String): PendingTurn =
        withContext(storageDispatcher) { journal.read(scope, operationId) }

    private suspend fun acceptReceipt(request: TurnRequest, receipt: TurnReceipt): PendingTurn {
        require(receipt.operationId == request.operationId &&
            receipt.scope == request.scope && receipt.parentMessageId == request.parentMessageId
        ) { "Receipt does not match the staged turn." }
        return withContext(storageDispatcher) { journal.settle(receipt) }
    }
}
