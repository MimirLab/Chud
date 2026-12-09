package app.chud.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import app.chud.core.ChatGptDestination
import app.chud.core.ChatGptLink
import app.chud.core.ConversationImage
import app.chud.core.CitationAnchor
import app.chud.core.CitationMarker
import app.chud.core.CitationMarkerParser
import app.chud.core.anchor
import app.chud.core.MathFormula
import app.chud.core.InlineMath
import app.chud.core.DisplayMath
import app.chud.core.MathInlineParser
import app.chud.core.MathBlockParserFactory
import app.chud.core.WritingBlockParserFactory
import app.chud.core.WritingDirective
import app.chud.core.WritingDocument
import app.chud.core.writingBoundaries
import org.commonmark.ext.gfm.tables.*
import org.commonmark.node.*
import org.commonmark.node.Text as MarkdownText
import org.commonmark.parser.Parser
import org.commonmark.parser.IncludeSourceSpans

private fun markdownParser(writing: Boolean, boundaries: Map<Int, Int> = emptyMap()) = Parser.builder().extensions(listOf(TablesExtension.create()))
    .customBlockParserFactory(MathBlockParserFactory).customInlineContentParserFactory(MathInlineParser)
    .apply { if (writing) customBlockParserFactory(WritingBlockParserFactory(boundaries)) }
    .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES).customInlineContentParserFactory(CitationMarkerParser).build()
private val markdown = markdownParser(false)
private val writingMarkdown = markdownParser(true)
private data class MarkdownContent(
    val openLink: (String) -> Unit,
    val fileLinks: Set<String>,
    val images: Map<Image, MarkdownImage>,
    val imageDestinations: Set<String>,
    val renderImage: @Composable (ConversationImage) -> Unit,
    val renderInlineImage: @Composable (ConversationImage) -> Unit,
    val citations: List<CitationAnchor>,
    val openCitation: (Int) -> Unit,
    val maths: Map<MathFormula, MathPreview>,
    val openMath: (MathFormula?, String) -> Unit,
    val documents: List<WritingDocument>,
    val openDocument: ((WritingDocument) -> Unit)?,
    val libraryPreview: (@Composable (WritingDocument) -> Unit)?,
    val outline: MarkdownOutline?,
    val tableKeys: Map<TableBlock, String>,
)

internal data class MarkdownHeading(val position: Int, val level: Int, val label: String)
internal class MarkdownOutline {
    var headings by mutableStateOf<List<MarkdownHeading>>(emptyList())
    val anchors = mutableMapOf<Int, BringIntoViewRequester>()
}

@Composable
internal fun NativeMarkdown(
    value: String, openLink: (String) -> Unit, fileLinks: Set<String> = emptySet(),
    images: List<ConversationImage> = emptyList(), imageAnchor: ConversationImage? = images.firstOrNull(), renderImage: @Composable (ConversationImage) -> Unit = {},
    renderInlineImage: @Composable (ConversationImage) -> Unit = renderImage,
    citations: List<CitationAnchor> = emptyList(), openCitation: (Int) -> Unit = {},
    documents: List<WritingDocument> = emptyList(), openDocument: ((WritingDocument) -> Unit)? = null,
    libraryPreview: (@Composable (WritingDocument) -> Unit)? = null,
    outline: MarkdownOutline? = null,
    writing: Boolean = documents.isNotEmpty(),
    tableOwner: String? = null,
    writingTableOwner: String? = null,
) {
    val boundaries = remember(documents) { documents.writingBoundaries() }
    val libraryPreviews = remember(documents, libraryPreview != null) {
        if (libraryPreview == null) emptySet() else documents.filter { it.libraryFileId != null }.map { it.opening }.toSet()
    }
    val tree = remember(value, writing, boundaries) {
        (if (!writing) markdown else if (boundaries.isEmpty()) writingMarkdown else markdownParser(true, boundaries)).parse(value)
    }
    val tableKeys = remember(tree, tableOwner, writingTableOwner, documents) {
        buildMap<TableBlock, String> {
            if (tableOwner != null || writingTableOwner != null) {
                val occurrences = mutableMapOf<String, Int>()
                tree.accept(object : AbstractVisitor() {
                    override fun visit(node: CustomBlock) {
                        if (node is TableBlock) {
                            val container = generateSequence(node.parent) { it.parent }.filterIsInstance<WritingDirective>().firstOrNull()
                            val document = container?.let { block -> documents.singleOrNull { it.opening == block.opening } }
                            val owner = if (document != null && writingTableOwner != null) "$writingTableOwner:${document.key ?: document.index}" else tableOwner
                            if (owner != null) {
                                val line = node.sourceSpans.firstOrNull()?.let { value.substring(it.inputIndex, it.inputIndex + it.length) }.orEmpty()
                                val base = "$owner:table:${app.chud.core.provider.writingBodyDigest(line)}"
                                val occurrence = occurrences[base] ?: 0; occurrences[base] = occurrence + 1
                                put(node, "$base:$occurrence")
                            }
                        }
                        super.visit(node)
                    }
                })
            }
        }
    }
    LaunchedEffect(tree, outline) {
        if (outline != null) {
            val headings = mutableListOf<MarkdownHeading>()
            tree.accept(object : AbstractVisitor() {
                override fun visit(heading: Heading) {
                    val label = StringBuilder()
                    heading.accept(object : AbstractVisitor() {
                        override fun visit(text: MarkdownText) { label.append(text.literal) }
                        override fun visit(code: Code) { label.append(code.literal) }
                    })
                    heading.sourceSpans.firstOrNull()?.let { headings += MarkdownHeading(it.inputIndex, heading.level, label.toString()) }
                }
            })
            outline.headings = headings
            outline.anchors.keys.retainAll(headings.map { it.position }.toSet())
        }
    }
    val worker = rememberMathWorker()
    val inputs = remember(tree, libraryPreviews) {
        buildList<Pair<MathFormula?, String>> {
            tree.accept(object : AbstractVisitor() {
                override fun visit(node: CustomNode) { if (node is InlineMath) add(node.formula to node.source) else super.visit(node) }
                override fun visit(node: CustomBlock) {
                    if (node is WritingDirective && node.opening in libraryPreviews) return
                    if (node is DisplayMath) add(node.formula to node.source) else super.visit(node)
                }
            })
        }
    }
    val formulas = remember(inputs) { inputs.mapNotNull { it.first }.toSet() }
    var revision by remember(worker) { mutableIntStateOf(0) }
    val previews = rememberMathPreviews(formulas, LocalContentColor.current.toArgb(), worker, revision)
    val mathSnapshot = previews.toMap()
    var mathSelection by remember(worker) { mutableStateOf<Pair<MathFormula?, String>?>(null) }
    LaunchedEffect(inputs) { if (mathSelection != null && mathSelection !in inputs) mathSelection = null }
    val content = remember(tree, openLink, fileLinks, images, imageAnchor, renderImage, renderInlineImage, citations, openCitation, mathSnapshot, documents, openDocument, libraryPreview, libraryPreviews, outline, tableKeys) {
        val positions = linkedMapOf<Image, MarkdownImage>()
        val eligibleImages = if (libraryPreviews.isEmpty()) images else images.filter { it.file?.writingLibrary == null }
        val candidates = eligibleImages.groupBy { it.assetPointer }
        val counts = mutableMapOf<String, Int>()
        var anchored = false
        tree.accept(object : AbstractVisitor() {
            override fun visit(node: CustomBlock) {
                if (node !is WritingDirective || node.opening !in libraryPreviews) super.visit(node)
            }
            override fun visit(image: Image) {
                val matches = candidates[image.destination] ?: return
                val index = counts[image.destination] ?: 0
                val asset = matches[index.coerceAtMost(matches.lastIndex)]
                counts[image.destination] = index + 1
                val table = generateSequence(image.parent) { it.parent }.any { it is TableBlock }
                val primary = !anchored && imageAnchor?.assetPointer == image.destination && !table
                if (primary) anchored = true
                positions[image] = MarkdownImage(asset, primary)
            }
        })
        MarkdownContent(openLink, fileLinks, positions, eligibleImages.map { it.assetPointer }.toSet(), renderImage, renderInlineImage, citations, openCitation,
            mathSnapshot, { formula, source -> mathSelection = formula to source }, documents, openDocument, libraryPreview, outline, tableKeys)
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        tree.children().forEach { MarkdownBlock(it, content) }
    }
    mathSelection?.let { (formula, source) ->
        MathSourceDialog(source, formula, formula != null && previews[formula]?.layout == null && formula in previews,
            retry = { if (formula != null) previews.remove(formula); revision++; mathSelection = null }, close = { mathSelection = null })
    }
}

@Composable
internal fun CodePanel(code: String, label: String? = null) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp)).padding(12.dp)) {
        if (!label.isNullOrBlank()) Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(code.trimEnd(), modifier = Modifier.horizontalScroll(rememberScrollState()),
            style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun MarkdownBlock(node: Node, content: MarkdownContent) {
    when (node) {
        is WritingDirective -> {
            val document = content.documents.firstOrNull { it.opening == node.opening }
            if (node.name == "writing") NativeWritingPanel(document, content.openDocument, content.libraryPreview) {
                node.children().forEach { MarkdownBlock(it, content) }
            } else node.children().forEach { MarkdownBlock(it, content) }
        }
        is DisplayMath -> MathPanel(node.source, node.formula, content.maths[node.formula]) { content.openMath(node.formula, node.source) }
        is Heading -> {
            val position = node.sourceSpans.firstOrNull()?.inputIndex
            val outline = content.outline
            val anchor = if (position != null && outline != null) remember(outline, position) { BringIntoViewRequester() } else null
            if (anchor != null && outline != null && position != null) DisposableEffect(outline, position, anchor) {
                outline.anchors[position] = anchor
                onDispose { if (outline.anchors[position] === anchor) outline.anchors.remove(position) }
            }
            Box(if (anchor == null) Modifier else Modifier.bringIntoViewRequester(anchor)) {
                MarkdownInline(node, content, if (node.level <= 2) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
            }
        }
        is Paragraph -> MarkdownInline(node, content)
        is FencedCodeBlock -> CodePanel(node.literal, node.info.takeIf(String::isNotBlank))
        is IndentedCodeBlock -> CodePanel(node.literal)
        is ThematicBreak -> HorizontalDivider()
        is BlockQuote -> Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { node.children().forEach { MarkdownBlock(it, content) } }
        is BulletList, is OrderedList -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            node.children().filterIsInstance<ListItem>().forEachIndexed { index, item ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (node is OrderedList) "${node.markerStartNumber + index}." else "•")
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        item.children().forEach { MarkdownBlock(it, content) }
                    }
                }
            }
        }
        is TableBlock -> MarkdownTable(node, content)
        else -> node.children().forEach { MarkdownBlock(it, content) }
    }
}

@Composable
private fun NativeWritingPanel(document: WritingDocument?, open: ((WritingDocument) -> Unit)?,
    libraryPreview: (@Composable (WritingDocument) -> Unit)?, body: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().mekPlate(role = MekPlateRole.INSET, cut = 10.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (document?.variant == "email") "Email draft" else "Document", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                document?.title?.takeIf { it.isNotBlank() && it != document.emailHeaders?.subject }
                    ?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            }
            if (document?.content != null && open != null) TextButton(onClick = { open(document) }) { Text("Open") }
        }
        document?.emailHeaders?.let { WritingEmailHeaderRows(it, Modifier.fillMaxWidth(), compact = true) }
        if (document != null && document.content == null) Text("Saved document unavailable. Refresh this conversation to try again.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (document?.libraryFileId != null && libraryPreview != null) libraryPreview(document) else body()
        }
    }
}

private data class MarkdownImage(val asset: ConversationImage, val primary: Boolean)
private data class MathSpan(val node: InlineMath, val key: String, val interactive: Boolean)
private data class MarkdownInlineContent(val text: AnnotatedString, val images: Map<Int, MarkdownImage>, val maths: Map<Int, MathSpan>)

private fun formatInline(node: Node, content: MarkdownContent, color: Color): MarkdownInlineContent {
    val positions = linkedMapOf<Int, MarkdownImage>()
    val maths = linkedMapOf<Int, MathSpan>()
    val text = buildAnnotatedString { node.children().forEach { appendInline(it, color, content, positions, maths) } }
    return MarkdownInlineContent(text, positions, maths)
}

@Composable
private fun MarkdownTable(node: TableBlock, content: MarkdownContent) {
    val rows = remember(node) { node.children().flatMap(Node::children).map { it.children().filterIsInstance<TableCell>().toList() }.toList() }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val color = MaterialTheme.colorScheme.primary
    val body = MaterialTheme.typography.bodyLarge
    val header = body.copy(fontWeight = FontWeight.Bold)
    val measured = remember(rows, content, color, body, header, density, measurer) {
        rows.map { row -> row.map { cell ->
            val formatted = formatInline(cell, content, color)
            // Bound intrinsic measurement; never lay out an arbitrarily long unwrapped paragraph.
            val limit = with(density) { 320.dp.roundToPx() }
            val textWidth = measurer.measure(formatted.text, if (cell.isHeader) header else body,
                softWrap = false, maxLines = 1, constraints = Constraints(maxWidth = limit)).size.width
            val mediaWidth = if (formatted.images.isNotEmpty()) with(density) { 180.dp.roundToPx() } else 0
            val mathWidth = formatted.maths.values.maxOfOrNull { span ->
                mathRenderer(content.maths[span.node.formula]?.layout, with(density) { body.fontSize.toPx() })?.widthPx?.toInt() ?: 0
            } ?: 0
            maxOf(textWidth, mediaWidth, mathWidth)
        } }
    }
    NativeTable(measured, rows.firstOrNull()?.all { it.isHeader } == true, preferenceKey = content.tableKeys[node],
        header = { column -> rows.firstOrNull()?.getOrNull(column)?.let { MarkdownInline(it, content, header) } },
        cell = { row, column -> rows.getOrNull(row)?.getOrNull(column)?.let { cell ->
            MarkdownInline(cell, content, (if (cell.isHeader) header else body).copy(textAlign = when (cell.alignment) {
                TableCell.Alignment.CENTER -> TextAlign.Center
                TableCell.Alignment.RIGHT -> TextAlign.Right
                else -> TextAlign.Left
            }))
        } })
}

/** Split at image positions after formatting: subSequence preserves styles and links across each split. */
@Composable
private fun MarkdownInline(node: Node, content: MarkdownContent, style: TextStyle = MaterialTheme.typography.bodyLarge) {
    val color = MaterialTheme.colorScheme.primary
    val formatted = remember(node, content, color) {
        formatInline(node, content, color)
    }
    val density = LocalDensity.current
    val pixels = with(density) { style.fontSize.toPx() }
    var width by remember { mutableIntStateOf(Int.MAX_VALUE) }
    val renderers = remember(formatted, content.maths, pixels) {
        formatted.maths.mapValues { (_, span) -> mathRenderer(content.maths[span.node.formula]?.layout, pixels) }
    }
    val blocks = formatted.maths.filter { (offset, span) -> span.interactive && (span.node.formula.display ||
        (renderers[offset]?.widthPx ?: 0f) > width || content.maths[span.node.formula]?.let { it.layout == null } == true) }
    val inline = formatted.maths.filterKeys { it !in blocks }.mapNotNull { (offset, span) ->
        val renderer = renderers[offset] ?: return@mapNotNull null
        val placeholder = with(density) { Placeholder((renderer.widthPx + 2).toSp(), renderer.totalHeightPx.coerceAtLeast(1f).toSp(), PlaceholderVerticalAlign.TextCenter) }
        span.key to InlineTextContent(placeholder) { MathCanvas(renderer, span.node.formula,
            if (span.interactive) ({ content.openMath(span.node.formula, span.node.source) }) else null) }
    }.toMap()
    Column(Modifier.fillMaxWidth().onSizeChanged { width = it.width }) {
        var start = 0
        for (offset in (formatted.images.keys + blocks.keys).sorted()) {
            if (offset > start) formatted.text.subSequence(start, offset).takeUnless { it.text.isBlank() }?.let { Text(it, Modifier.fillMaxWidth(), style = style, inlineContent = inline) }
            val image = formatted.images[offset]
            if (image != null) {
                if (image.primary) content.renderImage(image.asset) else content.renderInlineImage(image.asset)
                start = offset + 1
            } else {
                val span = blocks.getValue(offset)
                MathPanel(span.node.source, span.node.formula, content.maths[span.node.formula]) { content.openMath(span.node.formula, span.node.source) }
                start = offset + span.node.source.length
            }
        }
        if (start < formatted.text.length) formatted.text.subSequence(start, formatted.text.length)
            .takeUnless { it.text.isBlank() }?.let { Text(it, Modifier.fillMaxWidth(), style = style, inlineContent = inline) }
    }
}

private fun AnnotatedString.Builder.appendInline(
    node: Node, linkColor: Color, content: MarkdownContent, positions: MutableMap<Int, MarkdownImage>, maths: MutableMap<Int, MathSpan>,
) {
    when (node) {
        is MarkdownText -> append(node.literal)
        is InlineMath -> {
            val key = "math_$length"
            maths[length] = MathSpan(node, key, generateSequence(node.parent) { it.parent }.none { it is Link || it is Image })
            appendInlineContent(key, node.source)
        }
        is CitationMarker -> {
            val anchor = node.anchor(content.citations)
            if (anchor == null) append(node.literal) else {
                pushLink(LinkAnnotation.Clickable(tag = "Source ${anchor.reference + 1}",
                    styles = TextLinkStyles(SpanStyle(color = linkColor, fontWeight = FontWeight.Medium)),
                    linkInteractionListener = { content.openCitation(anchor.reference) }))
                append("〔${anchor.reference + 1}〕")
                pop()
            }
        }
        is HtmlInline -> append(node.literal)
        is HardLineBreak -> append('\n')
        is SoftLineBreak -> append(' ')
        is Code -> { pushStyle(SpanStyle(fontFamily = FontFamily.Monospace)); append(node.literal); pop() }
        is StrongEmphasis, is Emphasis -> {
            pushStyle(if (node is StrongEmphasis) SpanStyle(fontWeight = FontWeight.Bold) else SpanStyle(fontStyle = FontStyle.Italic))
            node.children().forEach { appendInline(it, linkColor, content, positions, maths) }
            pop()
        }
        is Image -> {
            val image = content.images[node]
            if (image != null) { positions[length] = image; append('\uFFFC') }
            else if (node.destination !in content.imageDestinations) appendLinkedChildren(node, node.destination, linkColor, content, positions, maths)
        }
        is Link -> appendLinkedChildren(node, node.destination, linkColor, content, positions, maths)
        else -> node.children().forEach { appendInline(it, linkColor, content, positions, maths) }
    }
}

private fun AnnotatedString.Builder.appendLinkedChildren(
    node: Node, url: String, color: Color, content: MarkdownContent, positions: MutableMap<Int, MarkdownImage>, maths: MutableMap<Int, MathSpan>,
) {
    val valid = url in content.fileLinks || ChatGptDestination.classify(url) != ChatGptLink.Invalid
    if (valid) pushLink(LinkAnnotation.Clickable(tag = url,
        styles = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline)),
        linkInteractionListener = { content.openLink(url) }))
    node.children().forEach { appendInline(it, color, content, positions, maths) }
    if (valid) pop()
}

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.next }
