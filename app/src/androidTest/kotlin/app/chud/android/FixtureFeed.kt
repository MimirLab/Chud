package app.chud.android

import app.chud.core.provider.*

internal abstract class FixtureFeed : ConversationFeed {
    override suspend fun embeddedImage(target: EmbeddedImageTarget): ByteArray = error("Unexpected image download")
    override suspend fun transcribe(address: ComposerAddress, recording: DictationRecording): String =
        error("Unexpected dictation request")
    override suspend fun voices(scope: String): ProviderVoiceCatalogue = error("Unexpected voice catalogue read")
    override suspend fun setVoice(scope: String, voice: String): ProviderVoiceUpdate = error("Unexpected voice update")
    override suspend fun dataControls(scope: String): ProviderDataControls = error("Unexpected data controls read")
    override suspend fun setTrainingPreference(scope: String, allowed: Boolean): ProviderTrainingUpdate =
        error("Unexpected training preference update")
    override suspend fun instructions(scope: String): ProviderInstructions = error("Unexpected instructions read")
    override suspend fun updateInstructions(scope: String, before: ProviderInstructions, edited: ProviderInstructions):
        ProviderInstructionsUpdate = error("Unexpected instructions update")
    override suspend fun memorySettings(scope: String): ProviderMemorySettings = error("Unexpected memory settings read")
    override suspend fun savedMemories(scope: String): ProviderSavedMemories = error("Unexpected saved memories read")
    override suspend fun sharedLinks(scope: String, offset: Int): ProviderSharedLinkPage = error("Unexpected shared links read")
    override suspend fun search(scope: String, query: String, cursor: String?): ProviderCursorPage<ProviderHistoryMatch> =
        error("Unexpected history search")
    override suspend fun archived(offset: Int, scope: String): ProviderConversationPage = error("Unexpected archive lookup")
    override suspend fun setArchived(id: String, scope: String, archived: Boolean): ProviderArchiveUpdate =
        error("Unexpected archive update")
    override suspend fun usage(scope: String): ProviderUsage = error("Unexpected usage lookup")
    override suspend fun renameThread(id: String, scope: String, previous: String?, title: String): ProviderTitleUpdate =
        error("Unexpected title update")
    override suspend fun sharedThread(id: String, scope: String): ProviderThread = error("Unexpected shared conversation")
    override suspend fun projects(scope: String, cursor: String?): ProviderCursorPage<ProviderProject> = ProviderCursorPage(emptyList(), null)
    override suspend fun projectThreads(id: String, scope: String, cursor: String?): ProviderCursorPage<ProviderConversation> =
        error("Unexpected project conversations")
    override suspend fun libraryFiles(scope: String, cursor: String?): ProviderCursorPage<ProviderLibraryFile> =
        error("Unexpected library request")
    override suspend fun libraryNode(scope: String, libraryId: String, fileId: String): ProviderLibraryFile =
        error("Unexpected library node request")
    override suspend fun uploadToLibrary(
        address: ComposerAddress, attachment: ComposerAttachment.Local, body: ByteArray,
        checkpoint: suspend (AttachmentUpload) -> Unit,
    ): ProviderLibraryUpload = error("Unexpected library upload")
}
