package app.chud.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

data class ConversationKey(
    val account: String,
    val workspace: String,
    val conversation: String,
)

data class ConversationBlock(
    val kind: String,
    val originalPayload: String,
    val displayText: String? = null,
    val image: ConversationImage? = null,
    val markdownImages: List<ConversationImage> = emptyList(),
    val citations: List<CitationAnchor> = emptyList(),
    val documents: List<WritingDocument> = emptyList(),
    val sourceDigest: String? = null,
)

data class ConversationImage(
    val assetPointer: String, val width: Int?, val height: Int?,
    val file: ConversationFile? = null, val alt: String? = null,
)

data class ReplyGeneration(
    val reportedModel: String?,
    val resolvedModel: String?,
    val requestedModel: String?,
    val conversationDefaultModel: String?,
    val thinkingEffort: String?,
)

enum class CompletionDisposition { UNKNOWN, SUCCESS, INTERRUPTED, FAILED }

data class ConversationMessage(
    val id: String,
    val revision: String,
    val parent: String?,
    val blocks: List<ConversationBlock>,
    val sourceMessageId: String = id,
    val authorRole: String = "unknown",
    val isHidden: Boolean = false,
    val generation: ReplyGeneration? = null,
    val terminal: Boolean = false,
    val questionRequest: AsyncQuestionRequest? = null,
    val questionReplies: List<QuestionAnswer> = emptyList(),
    val remoteTurn: RemoteTurnIdentity? = null,
    val channel: String? = null,
    val status: String? = null,
    val files: List<ConversationFile> = emptyList(),
    val attachments: List<MessageAttachment> = emptyList(),
    val references: List<MessageReference> = emptyList(),
    val editablePrompt: EditablePrompt? = null,
    val isOptimistic: Boolean = false,
    val completion: CompletionDisposition = CompletionDisposition.UNKNOWN,
    val replyActionSource: ReplyActionSource? = null,
    val branchFingerprint: String? = null,
    val regenerationPromptSource: String? = null,
    val canRegenerate: Boolean = false,
    val providerChildCount: Int? = null,
    val blocksRegeneration: Boolean = false,
    val shareSnapshot: String? = null,
    val speechEligible: Boolean = true,
    val writingBlocks: app.chud.core.provider.WritingBlockCatalogue = app.chud.core.provider.WritingBlockCatalogue.Empty,
    /** Shared immutable rendering basis for writing patches; visit-only, never a second account archive. */
    val writingSourceBlocks: List<ConversationBlock>? = null,
    /** Disclosed artifact control identity; never a hidden call-body projection. */
    val canvasEvent: app.chud.core.provider.CanvasEvent? = null,
)

/** A normalized page. The web adapter, rather than the UI, translates the provider's format. */
data class HistoryPage(
    val conversation: ConversationKey,
    val selectedHead: String?,
    val requestCursor: String?,
    val nextCursor: String?,
    val messages: List<ConversationMessage>,
)

data class ConversationHistory(
    val conversation: ConversationKey,
    val messages: List<ConversationMessage>,
    val selectedAncestry: List<ConversationMessage>,
    val isSelectedAncestryComplete: Boolean,
    val nextCursor: String?,
) {
    val arePagesComplete: Boolean get() = nextCursor == null
}

fun interface ConversationPageSource {
    fun pages(conversation: ConversationKey): Flow<HistoryPage>
}

class ScopedHistoryProbe(
    private val syntheticConversation: ConversationKey,
    private val source: ConversationPageSource,
) {
    fun history(conversation: ConversationKey): Flow<ConversationHistory> {
        require(conversation == syntheticConversation) { "Conversation is outside the configured probe scope." }
        return source.history(conversation)
    }
}

/** Delivers progressive native snapshots from one scoped, consistent history observation. */
fun ConversationPageSource.history(conversation: ConversationKey): Flow<ConversationHistory> = flow {
    val messages = linkedMapOf<String, ConversationMessage>()
    val issuedCursors = mutableSetOf<String>()
    var firstPage = true
    var selectedHead: String? = null
    var expectedCursor: String? = null

    pages(conversation).collect { page ->
        check(firstPage || expectedCursor != null) { "History continued after the final page." }
        require(page.conversation == conversation) { "History crossed its requested scope." }
        require(page.requestCursor == expectedCursor) { "History pages arrived out of order." }
        if (firstPage) selectedHead = page.selectedHead
        require(page.selectedHead == selectedHead) { "Selected branch changed during history pagination." }
        page.nextCursor?.let { cursor ->
            require(cursor.isNotBlank() && issuedCursors.add(cursor)) { "History pagination cursor repeated." }
        }

        for (message in page.messages) {
            require(message.id.isNotBlank() && message.revision.isNotBlank()) { "Missing message identity." }
            val stableMessage = message.copy(blocks = message.blocks.toList())
            val existing = messages.putIfAbsent(message.id, stableMessage)
            require(existing == null || existing == stableMessage) { "Message changed during history pagination." }
        }

        val (ancestry, ancestryComplete) = traceAncestry(messages, selectedHead)
        require(page.nextCursor != null || ancestryComplete) { "Complete history omitted a selected ancestor." }

        firstPage = false
        expectedCursor = page.nextCursor
        emit(
            ConversationHistory(
                conversation = conversation,
                messages = messages.values.toList(),
                selectedAncestry = ancestry,
                isSelectedAncestryComplete = ancestryComplete,
                nextCursor = expectedCursor,
            ),
        )
    }
    check(!firstPage) { "The history source did not report a page." }
}

internal fun traceAncestry(
    messages: Map<String, ConversationMessage>,
    head: String?,
): Pair<List<ConversationMessage>, Boolean> {
    val visited = mutableSetOf<String>()
    val ancestry = mutableListOf<ConversationMessage>()
    var current = head
    while (current != null) {
        require(visited.add(current)) { "Selected ancestry contains a cycle." }
        val message = messages[current] ?: break
        ancestry.add(message)
        current = message.parent
    }
    return ancestry.asReversed().toList() to (current == null)
}
