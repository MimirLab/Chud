package app.chud.android

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.chud.core.ReplyImageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// A new graph head doesn't change an already-qualified asset's identity.
private fun EmbeddedImageTarget.cacheIdentity() = copy(head = "", librarySource = librarySource?.let {
        it.copy(target = it.target.copy(head = ""))
    })
internal class ReplyImages(context: android.content.Context, private val load: suspend (EmbeddedImageTarget) -> ByteArray) : AutoCloseable {
    // Each reader/generation owns its cache; Library versions and text fingerprints remain in the key.
    private fun identity(target: EmbeddedImageTarget) = target.cacheIdentity()
    private val lock = Mutex()
    private val retention = Any()
    private var closed = false
    private val worker = ImageWorkerClient(context)
    private val decoded = object : LruCache<EmbeddedImageTarget, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: EmbeddedImageTarget, value: Bitmap): Int = value.allocationByteCount
    }
    private val thumbnails = object : LruCache<EmbeddedImageTarget, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: EmbeddedImageTarget, value: Bitmap): Int = value.allocationByteCount
    }
    fun cached(target: EmbeddedImageTarget, thumbnail: Boolean = false): Bitmap? = synchronized(retention) {
        if (closed) null else (if (thumbnail) thumbnails else decoded).get(identity(target))
    }
    suspend fun read(target: EmbeddedImageTarget, thumbnail: Boolean = false): Bitmap = lock.withLock {
        synchronized(retention) { if (closed) throw ImageUnavailable() }
        cached(target, thumbnail)?.let { return@withLock it }
        val bytes = load(target)
        val bitmap = try { worker.decode(bytes) } finally { bytes.fill(0) }
        var small: Bitmap? = null
        try {
            val thumb = withContext(Dispatchers.Default) {
                val factor = (160f / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
                if (factor == 1f) bitmap else Bitmap.createScaledBitmap(bitmap,
                    (bitmap.width * factor).toInt().coerceAtLeast(1), (bitmap.height * factor).toInt().coerceAtLeast(1), true)
            }
            small = thumb
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            synchronized(retention) {
                if (closed) throw ImageUnavailable()
                decoded.put(identity(target), bitmap)
                thumbnails.put(identity(target), thumb)
            }
            if (thumbnail) thumb else bitmap
        } catch (failure: Throwable) {
            bitmap.recycle(); small?.takeIf { it !== bitmap }?.recycle(); throw failure
        }
    }
    override fun close() {
        synchronized(retention) { closed = true; decoded.evictAll(); thumbnails.evictAll() }
        worker.close()
    }
}

internal class ReplyGalleryState(initial: String) {
    var selected by mutableStateOf(initial)
    var expanded by mutableStateOf(false)
}

@Composable
internal fun ReplyGallery(
    images: ReplyImages, sources: List<ReplyImageSource>, target: (ReplyImageSource) -> EmbeddedImageTarget,
    label: String, state: ReplyGalleryState? = null, openViewer: (() -> Unit)? = null,
) {
    if (sources.isEmpty()) return
    val selection = state ?: remember(images, sources.first().galleryId) { ReplyGalleryState(sources.first().key) }
    val current = sources.firstOrNull { it.key == selection.selected } ?: sources.first()
    val index = sources.indexOf(current)
    val first = sources.first().image
    val ratio = remember(first.assetPointer) {
        val width = first.width; val height = first.height
        if (width != null && height != null) (width.toFloat() / height).coerceIn(0.6f, 2f) else 1f
    }
    Row(Modifier.widthIn(max = 620.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).heightIn(max = 420.dp).aspectRatio(ratio)
            .clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
            GalleryImage(images, target(current), current.image.alt ?: label,
                Modifier.fillMaxSize().clickable { if (openViewer != null) openViewer() else selection.expanded = true }.testTag("native_reply_image"))
            if (sources.size > 1) Surface(Modifier.align(Alignment.BottomEnd).padding(8.dp),
                shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)) {
                Text("${index + 1} / ${sources.size}", Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
        if (sources.size > 1) LazyColumn(Modifier.width(60.dp).heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(sources, key = { it.key }) { source ->
                val chosen = source == current
                val shape = RoundedCornerShape(10.dp)
                GalleryImage(images, target(source),
                    "Image ${sources.indexOf(source) + 1} of ${sources.size}",
                    Modifier.size(60.dp).clip(shape).border(if (chosen) 2.dp else 1.dp,
                        if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
                        .clickable { selection.selected = source.key }.semantics { this.selected = chosen }, thumbnail = true)
            }
        }
    }
    if (selection.expanded && openViewer == null) ReplyGalleryViewer(images, sources, target, label, selection) { selection.expanded = false }
}

@Composable
internal fun ReplyInlineImage(images: ReplyImages, target: EmbeddedImageTarget, asset: app.chud.core.ConversationImage, open: () -> Unit) {
    var visible by remember(images, target.scope, target.conversation, target.node, target.message, target.pointer) { mutableStateOf(false) }
    val ratio = remember(images, target.scope, target.conversation, target.node, target.message, target.pointer, target.shared) {
        val cached = images.cached(target)
        val width = asset.width ?: cached?.width
        val height = asset.height ?: cached?.height
        if (width != null && height != null) (width.toFloat() / height).coerceIn(0.5f, 2.5f) else 1.4f
    }
    GalleryImage(images, target, asset.alt ?: "ChatGPT image", Modifier.widthIn(max = 520.dp).fillMaxWidth()
        .heightIn(max = 300.dp).aspectRatio(ratio).clip(RoundedCornerShape(12.dp)).clickable(onClick = open).testTag("native_inline_image")
        .semantics { contentDescription = asset.alt ?: "ChatGPT image" }
        .onGloballyPositioned { coordinates -> val bounds = coordinates.boundsInWindow(); visible = bounds.width > 0f && bounds.height > 0f }, load = visible)
}

@Composable
internal fun ReplyGalleryViewer(
    images: ReplyImages, sources: List<ReplyImageSource>, target: (ReplyImageSource) -> EmbeddedImageTarget,
    label: String, selection: ReplyGalleryState, save: ((ReplyImageSource) -> Unit)? = null, dismiss: () -> Unit,
) {
    if (sources.isEmpty()) return
    val index = sources.indexOfFirst { it.key == selection.selected }.coerceAtLeast(0)
    Dialog(onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initialPage = index, pageCount = { sources.size })
        val jobs = rememberCoroutineScope()
        var zoomed by remember { mutableStateOf(false) }
        LaunchedEffect(pager, sources) {
            snapshotFlow { pager.layoutInfo.visiblePagesInfo.firstOrNull { it.index == pager.settledPage }?.key }
                .collect { key -> sources.firstOrNull { it.key == key }?.let { selection.selected = it.key } }
        }
        val current by remember(pager, sources) { derivedStateOf {
            val key = pager.layoutInfo.visiblePagesInfo.firstOrNull { it.index == pager.currentPage }?.key
            sources.firstOrNull { it.key == key }
        } }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${pager.currentPage + 1} / ${sources.size}", Modifier.weight(1f).padding(12.dp))
                    if (save != null && current?.image?.file != null) TextButton(onClick = { current?.let(save) }) { Text("Save image") }
                    TextButton(onClick = dismiss) { Text("Close image") }
                }
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().testTag("native_gallery_pager"),
                    key = { sources[it].key }, userScrollEnabled = !zoomed) { page ->
                    val source = sources[page]
                    var scale by remember(source.key) { mutableFloatStateOf(1f) }
                    var offset by remember(source.key) { mutableStateOf(Offset.Zero) }
                    LaunchedEffect(pager.currentPage, scale) { if (pager.currentPage == page) zoomed = scale > 1.01f }
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp)).pointerInput(source.key) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } > 1 || scale > 1.01f) {
                                    val next = (scale * event.calculateZoom()).coerceIn(1f, 5f)
                                    val center = Offset(size.width / 2f, size.height / 2f)
                                    val focal = event.calculateCentroid(useCurrent = false) - center
                                    offset = if (next <= 1f) Offset.Zero else
                                        (offset - focal) * (next / scale) + focal + event.calculatePan()
                                    offset = Offset(offset.x.coerceIn(-size.width * (next - 1f) / 2, size.width * (next - 1f) / 2),
                                        offset.y.coerceIn(-size.height * (next - 1f) / 2, size.height * (next - 1f) / 2))
                                    scale = next
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }) {
                        GalleryImage(images, target(source), source.image.alt ?: "$label ${page + 1}",
                            Modifier.fillMaxSize().graphicsLayer {
                                scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
                            })
                        if (scale > 1.01f) TextButton(onClick = { scale = 1f; offset = Offset.Zero },
                            modifier = Modifier.align(Alignment.BottomCenter)) { Text("Reset zoom") }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = pager.currentPage > 0, onClick = {
                        jobs.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                    }) { Text("Previous image") }
                    TextButton(enabled = pager.currentPage < sources.lastIndex, onClick = {
                        jobs.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                    }) { Text("Next image") }
                }
            }
        }
    }
}

@Composable
private fun GalleryImage(
    images: ReplyImages, target: EmbeddedImageTarget, label: String,
    modifier: Modifier, thumbnail: Boolean = false, load: Boolean = true,
) {
    // Head refreshes leave the displayed bitmap and in-flight identity stable.
    val identity = target.cacheIdentity()
    var bitmap by remember(images, identity, thumbnail) { mutableStateOf(images.cached(target, thumbnail)) }
    var failed by remember(images, identity, thumbnail) { mutableStateOf(false) }
    var attempt by remember(images, identity, thumbnail) { mutableIntStateOf(0) }
    LaunchedEffect(images, identity, target.head, thumbnail, attempt, load) {
        if (!load) { bitmap = null; failed = false; return@LaunchedEffect }
        if (bitmap == null) {
            failed = false
            bitmap = try { images.read(target, thumbnail) }
            catch (_: TimeoutCancellationException) { failed = true; null }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true; null }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainer), contentAlignment = Alignment.Center) {
        val shown = bitmap ?: if (!load) images.cached(target, thumbnail = true) else null
        if (shown != null) Image(remember(shown) { shown.asImageBitmap() }, contentDescription = label,
            modifier = Modifier.fillMaxSize().testTag("decoded_reply_image"), contentScale = if (thumbnail) ContentScale.Crop else ContentScale.Fit)
        else if (failed) TextButton(onClick = { attempt++ }) { Text(if (thumbnail) "Retry" else "Image unavailable · Retry") }
        else if (!load) Text("Image", style = MaterialTheme.typography.labelSmall)
        else CircularProgressIndicator(Modifier.size(if (thumbnail) 20.dp else 28.dp), strokeWidth = 2.dp)
    }
}
