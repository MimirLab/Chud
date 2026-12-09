package app.chud.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import android.util.Base64
import android.util.Xml
import java.io.ByteArrayOutputStream
import com.caverock.androidsvg.SVG
import com.caverock.androidsvg.SVGExternalFileResolver
import org.xmlpull.v1.XmlPullParser
import kotlin.math.roundToInt

/** Passive raster/vector previews. SVG resources cannot bypass the scoped image transport. */
internal object ReplyImageDecoder {
    private val raster = setOf("image/png", "image/jpeg", "image/webp", "image/gif", "image/avif")
    private val svgLock = Any()
    private val blockedTags = setOf("script", "foreignObject", "filter", "animate", "animateTransform", "animateMotion", "set")
    private val inheritedResources = setOf("linearGradient", "radialGradient", "pattern", "tref", "textPath")
    private val imageResources = setOf("image", "use", "feImage")
    private val paintReferences = Regex("url\\(\\s*['\"]?#([^)'\"\\s]+)", RegexOption.IGNORE_CASE)
    private val stylesheetResources = Regex("url\\s*\\(|@\\s*import", RegexOption.IGNORE_CASE)
    private val passiveResources = object : SVGExternalFileResolver() {
        override fun resolveImage(filename: String?): Bitmap? {
            if (filename?.startsWith("chud-inline:image/avif;") == true) {
                val comma = filename.indexOf(',')
                require(comma > 0 && filename.substring(0, comma).endsWith(";base64"))
                val bytes = Base64.decode(filename.substring(comma + 1), Base64.DEFAULT)
                return try { AvifPreview.decode(bytes, embedded = true) } finally { bytes.fill(0) }
            }
            // A null resolver result makes AndroidSVG log the entire failed href, including
            // embedded private image data. Abort instead of logging it or rendering a blank image.
            throw ImageUnavailable()
        }
    }

    fun decode(bytes: ByteArray): Bitmap {
        check(android.os.Process.isIsolated()) { "Image decoding requires an isolated process" }
        require(bytes.size in 1..MAX_IMAGE_INPUT)
        if (AvifPreview.container(bytes)) return AvifPreview.decode(bytes)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outMimeType in raster) {
            require(options.outWidth in 1..16_384 && options.outHeight in 1..16_384)
            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) / sample > MAX_IMAGE_SIDE) sample *= 2
            options.inJustDecodeBounds = false; options.inSampleSize = sample
            return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        }
        val passive = validateSvg(bytes)
        return synchronized(svgLock) {
            SVG.setInternalEntitiesEnabled(false)
            SVG.registerExternalFileResolver(passiveResources)
            val svg = try { passive.inputStream().use { SVG.getFromInputStream(it) } } finally { passive.fill(0) }
            val box = svg.documentViewBox
            fun positive(value: Float?) = value?.takeIf { it.isFinite() && it > 0f }
            val width = positive(svg.documentWidth) ?: positive(box?.width()) ?: 300f
            val height = positive(svg.documentHeight) ?: positive(box?.height()) ?: 150f
            val scale = 2048f / maxOf(width, height)
            val pixelsWide = (width * scale).roundToInt().coerceIn(1, 2048)
            val pixelsHigh = (height * scale).roundToInt().coerceIn(1, 2048)
            if (box == null) svg.setDocumentViewBox(0f, 0f, width, height)
            svg.setDocumentWidth("100%"); svg.setDocumentHeight("100%")
            val bitmap = Bitmap.createBitmap(pixelsWide, pixelsHigh, Bitmap.Config.ARGB_8888)
            try {
                svg.renderToCanvas(Canvas(bitmap), RectF(0f, 0f, pixelsWide.toFloat(), pixelsHigh.toFloat()))
                bitmap
            } catch (failure: StackOverflowError) {
                bitmap.recycle(); throw IllegalArgumentException("SVG references are recursive", failure)
            } catch (failure: Exception) { bitmap.recycle(); throw failure }
        }
    }

    private fun validateSvg(bytes: ByteArray): ByteArray {
        require(bytes.size <= 20 * 1024 * 1024)
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(bytes.inputStream(), null)
        }
        // Canonicalize only after the same parser validates each token. Inline AVIF must
        // bypass AndroidSVG's built-in BitmapFactory path, which hangs without media services.
        val output = object : ByteArrayOutputStream() {
            override fun write(value: Int) { require(count < MAX_IMAGE_INPUT); super.write(value) }
            override fun write(data: ByteArray, offset: Int, length: Int) {
                require(length <= MAX_IMAGE_INPUT - count); super.write(data, offset, length)
            }
        }
        val xml = Xml.newSerializer().apply { setOutput(output, "UTF-8") }
        var nodes = 0
        var attributes = 0L
        var embeddedPixels = 0L
        var root = false
        val owners = mutableListOf<String>()
        val graph = linkedMapOf<String, MutableMap<String, Int>>()
        val costs = mutableMapOf<String, Long>()
        var styleText: StringBuilder? = null
        val ids = hashSetOf<String>()
        var edges = 0
        fun edge(from: String, to: String) {
            val links = graph.getOrPut(from) { linkedMapOf() }
            if (to !in links) require(++edges <= 100_000)
            links[to] = (links[to] ?: 0) + 1
        }
        while (true) {
            when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> {
                    require(root); validateReferences(graph, costs); xml.flush(); return output.toByteArray()
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "style") {
                        require(!stylesheetResources.containsMatchIn(styleText?.toString().orEmpty()))
                        styleText = null
                    }
                    owners.removeAt(owners.lastIndex)
                    xml.endTag(parser.namespace, parser.name)
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.IGNORABLE_WHITESPACE, XmlPullParser.ENTITY_REF -> {
                    val text = requireNotNull(parser.text)
                    xml.text(text)
                    styleText?.let { style ->
                        attributes += text.length
                        require(attributes <= 4 * 1024 * 1024)
                        style.append(text)
                        owners.lastOrNull()?.let { owner -> costs[owner] = (costs[owner] ?: 0) + text.length / 32 }
                    }
                }
                XmlPullParser.DOCDECL -> require(!parser.text.orEmpty().contains('[') && !parser.text.orEmpty().contains("<!ENTITY", ignoreCase = true))
                XmlPullParser.PROCESSING_INSTRUCTION -> error("SVG processing instructions are unsupported")
                XmlPullParser.START_TAG -> {
                    require(++nodes <= 20_000 && parser.depth <= 128)
                    if (!root) {
                        require(parser.name == "svg" && parser.namespace in setOf("", "http://www.w3.org/2000/svg"))
                        root = true
                    }
                    require(parser.name !in blockedTags)
                    if (parser.name == "style") { require(styleText == null); styleText = StringBuilder() }
                    val parent = owners.lastOrNull() ?: "\u0000root"
                    val id = parser.getAttributeValue(null, "id")
                    if (id != null) { require(ids.add(id)); edge(parent, id) }
                    val owner = id ?: parent
                    owners += owner
                    costs[owner] = (costs[owner] ?: 0) + 1
                    for (index in 0 until parser.attributeCount) {
                        val value = parser.getAttributeValue(index)
                        attributes += value.length
                        costs[owner] = (costs[owner] ?: 0) + value.length / 32
                        require(attributes <= 4 * 1024 * 1024)
                        if (parser.getAttributeName(index) == "href" && parser.name in inheritedResources) {
                            require(value.startsWith('#')); edge(owner, value.substring(1))
                        }
                        for (reference in paintReferences.findAll(value)) edge(owner, reference.groupValues[1])
                        if (parser.getAttributeName(index) == "href" && parser.name in imageResources) {
                            if (value.startsWith('#')) { edge(owner, value.substring(1)); continue }
                            require(parser.name == "image" && value.startsWith("data:image/"))
                            val comma = value.indexOf(',')
                            require(comma > 0 && value.substring(0, comma).endsWith(";base64"))
                            val mime = value.substring(5, value.indexOf(';'))
                            require(mime in raster)
                            val data = Base64.decode(value.substring(comma + 1), Base64.DEFAULT)
                            try {
                                val dimensions = if (mime == "image/avif") {
                                    val preview = AvifPreview.decode(data, embedded = true)
                                    try { preview.width to preview.height } finally { preview.recycle() }
                                } else {
                                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                                    require(bounds.outMimeType in raster && bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048)
                                    bounds.outWidth to bounds.outHeight
                                }
                                embeddedPixels += dimensions.first.toLong() * dimensions.second
                                require(embeddedPixels <= 8L * 1024 * 1024)
                            } finally { data.fill(0) }
                        }
                    }
                    for (index in parser.getNamespaceCount(parser.depth - 1) until parser.getNamespaceCount(parser.depth)) {
                        xml.setPrefix(parser.getNamespacePrefix(index).orEmpty(), parser.getNamespaceUri(index))
                    }
                    xml.startTag(parser.namespace, parser.name)
                    for (index in 0 until parser.attributeCount) {
                        val value = parser.getAttributeValue(index)
                        val rewritten = if (parser.name == "image" && parser.getAttributeName(index) == "href" &&
                            value.startsWith("data:image/avif;")) "chud-inline:" + value.substring(5) else value
                        xml.attribute(parser.getAttributeNamespace(index), parser.getAttributeName(index), rewritten)
                    }
                }
            }
        }
    }
    private fun validateReferences(graph: Map<String, Map<String, Int>>, costs: Map<String, Long>) {
        val done = hashSetOf<String>()
        val expanded = mutableMapOf<String, Long>()
        for (start in graph.keys) {
            if (start in done) continue
            val active = hashSetOf(start)
            val stack = ArrayDeque<Pair<String, Iterator<String>>>()
            stack.addLast(start to graph[start].orEmpty().keys.iterator())
            while (stack.isNotEmpty()) {
                val (node, iterator) = stack.last()
                if (!iterator.hasNext()) {
                    var cost = costs[node] ?: 1L
                    for ((child, count) in graph[node].orEmpty()) {
                        cost += count * (expanded[child] ?: 1L)
                        require(cost <= 1_000_000L)
                    }
                    expanded[node] = cost
                    stack.removeLast(); active.remove(node); done.add(node); continue
                }
                val next = iterator.next()
                if (next in done) continue
                require(active.add(next))
                stack.addLast(next to graph[next].orEmpty().keys.iterator())
            }
        }
    }

}
