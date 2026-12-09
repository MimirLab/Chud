package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.ConversationFile
import app.chud.core.ConversationImage
import app.chud.core.ReplyImageSource
import app.chud.core.imagePreview
import app.chud.core.markdownMedia

internal data class WritingDocumentMedia(
    val scope: String, val images: ReplyImages, val download: (ReplyFileTarget) -> Unit,
)

/** Only the displayed saved body supplies links. Drafts and historical bodies never enter here. */
@Composable
internal fun NativeWritingLibraryBody(
    body: String, source: WritingLibraryMediaSource, media: WritingDocumentMedia,
    openLink: (String) -> Unit, outline: MarkdownOutline,
) {
    val references = remember(body) { markdownMedia(body) }
    val sources = remember(references, source.target.node, source.target.message) {
        (references.images + references.files.mapNotNull(ConversationFile::imagePreview))
            .distinctBy(ConversationImage::assetPointer).map {
                ReplyImageSource(source.target.node, source.target.message, it, "writing:${source.target.key}")
            }
    }
    val gallery = remember(source.target.copy(head = ""), source.version) { ReplyGalleryState(sources.firstOrNull()?.key ?: "") }
    fun target(asset: ConversationImage) = with(source.target) {
        EmbeddedImageTarget(media.scope, conversation, head, node, message, asset.assetPointer, false,
            file = asset.file, librarySource = source)
    }
    fun download(file: ConversationFile) = with(source.target) {
        media.download(GeneratedFileTarget(media.scope, conversation, head, node, message, file, false, librarySource = source))
    }
    val render: @Composable (ConversationImage) -> Unit = { asset ->
        ReplyInlineImage(media.images, target(asset), asset) {
            sources.firstOrNull { it.image.assetPointer == asset.assetPointer }?.let { gallery.selected = it.key; gallery.expanded = true }
        }
    }
    NativeMarkdown(body, openLink = { href -> references.files.firstOrNull { it.href == href }?.let(::download) ?: openLink(href) },
        fileLinks = references.files.map { it.href }.toSet(), images = references.images, imageAnchor = null,
        renderImage = render, renderInlineImage = render, outline = outline, writing = true,
        tableOwner = "writing:${source.target.message}:${source.target.key}")
    if (gallery.expanded && sources.isNotEmpty()) ReplyGalleryViewer(media.images, sources, { target(it.image) },
        "Document image", gallery, save = { it.image.file?.let(::download) }, dismiss = { gallery.expanded = false })
}
