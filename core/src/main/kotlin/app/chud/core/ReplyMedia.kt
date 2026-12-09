package app.chud.core

import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Link
import org.commonmark.node.Image
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class ConversationFile(val href: String, val path: String, val name: String, val sourceDigest: String, val writingLibrary: String? = null)
data class ReplyImageSource(val node: String, val message: String, val image: ConversationImage, val galleryId: String? = null) {
    val key: String get() = if (image.file == null) image.assetPointer else "$node:$message:${image.assetPointer}"
}
data class MarkdownMedia(val files: List<ConversationFile>, val images: List<ConversationImage>)

private fun fileMarkdown(boundaries: Map<Int, Int>) = Parser.builder().customBlockParserFactory(MathBlockParserFactory)
    .customBlockParserFactory(WritingBlockParserFactory(boundaries)).includeSourceSpans(org.commonmark.parser.IncludeSourceSpans.BLOCKS_AND_INLINES)
    .customInlineContentParserFactory(MathInlineParser).build()
private val fileMarkdown = fileMarkdown(emptyMap())

/** Only actual Markdown links become generated-file actions; code and HTML are inert. */
fun generatedFiles(text: String): List<ConversationFile> = markdownMedia(text).files

fun markdownMedia(text: String, sourceDigest: String? = null, documents: List<WritingDocument> = emptyList()): MarkdownMedia {
    val files = linkedMapOf<String, ConversationFile>()
    val images = mutableListOf<ConversationImage>()
    var writingLibrary: String? = null
    val digest = sourceDigest ?: MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
    fun reference(href: String): ConversationFile? {
        if (!href.startsWith("sandbox:/") || href.startsWith("sandbox://") || href.length > 8192) return null
        val path = try {
            // '+' is a path character, not form-encoded whitespace.
            URLDecoder.decode(href.removePrefix("sandbox:").replace("+", "%2B"), StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) { return null }
        if (path.any(Char::isISOControl) || path.contains('\\') || path.split('/').any { it == ".." } || path.endsWith('/')) return null
        return ConversationFile(href, path, downloadName(path.substringAfterLast('/')), digest, writingLibrary)
    }
    val boundaries = documents.writingBoundaries()
    (if (boundaries.isEmpty()) fileMarkdown else fileMarkdown(boundaries)).parse(text).accept(object : AbstractVisitor() {
        override fun visit(block: org.commonmark.node.CustomBlock) {
            val previous = writingLibrary
            if (block is WritingDirective) writingLibrary = documents.firstOrNull { it.opening == block.opening }?.libraryFileId ?: previous
            try { visitChildren(block) } finally { writingLibrary = previous }
        }
        override fun visit(link: Link) {
            reference(link.destination)?.let { file ->
                if (files[file.href] == null || files[file.href]?.writingLibrary != null && file.writingLibrary == null) files[file.href] = file
            }
            visitChildren(link)
        }
        override fun visit(image: Image) {
            val file = reference(image.destination) ?: return
            val label = StringBuilder()
            image.accept(object : AbstractVisitor() {
                override fun visit(text: Text) { label.append(text.literal) }
                override fun visit(code: org.commonmark.node.Code) { label.append(code.literal) }
                override fun visit(line: org.commonmark.node.SoftLineBreak) { label.append(' ') }
                override fun visit(line: org.commonmark.node.HardLineBreak) { label.append(' ') }
            })
            images += ConversationImage(file.href, null, null, file, label.toString().takeIf(String::isNotBlank))
        }
    })
    return MarkdownMedia(files.values.toList(), images)
}

/** Filename offers a preview action; decoding still verifies the actual raster/SVG bytes. */
fun ConversationFile.imagePreview(): ConversationImage? = name.substringAfterLast('.', "").lowercase()
    .takeIf { it in setOf("png", "jpg", "jpeg", "webp", "gif", "avif", "svg") }
    ?.let { ConversationImage(href, null, null, this, name) }

fun downloadName(value: String): String = value.substringAfterLast('/').substringAfterLast('\\')
    .filterNot { it.isISOControl() || it in ":*?\"<>|" }.trim().trim('.').take(180).ifBlank { "ChatGPT file" }

/** Input is one already-selected branch. Tool images and final images share their prompt's gallery. */
fun List<ConversationMessage>.replyGalleries(includeLibraryPreviews: Boolean = true): Map<String, List<ReplyImageSource>> {
    val result = linkedMapOf<String, List<ReplyImageSource>>()
    var group = mutableListOf<ConversationMessage>()
    var identity = "reply:root"
    fun finish() {
        val images = group.filterNot(ConversationMessage::isHidden).flatMap { message ->
            (message.blocks.flatMap { block -> listOfNotNull(block.image) + block.markdownImages } + message.files.mapNotNull { it.imagePreview() })
                .filter { includeLibraryPreviews || it.file?.writingLibrary == null }
                .map { ReplyImageSource(message.id, message.sourceMessageId, it, identity) }
        }.distinctBy(ReplyImageSource::key)
        if (images.isNotEmpty()) result[images.first().node] = images
        group = mutableListOf()
    }
    for (message in this) {
        if (message.authorRole == "user" && !message.isHidden) {
            finish()
            identity = "attachments:${message.sourceMessageId}"
            group += message
            finish() // User attachments are independent of the generated reply.
            identity = "reply:${message.sourceMessageId}"
        } else group += message
    }
    finish()
    return result
}
