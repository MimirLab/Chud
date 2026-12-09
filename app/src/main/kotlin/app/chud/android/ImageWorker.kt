package app.chud.android

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.*
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val IMAGE_PROTOCOL = "app.chud.image.v1"
internal const val IMAGE_DECODE = IBinder.FIRST_CALL_TRANSACTION
internal const val IMAGE_STOP = IMAGE_DECODE + 1
internal const val IMAGE_MAGIC = 0x43484931
internal const val MAX_IMAGE_INPUT = 20 * 1024 * 1024
internal const val MAX_IMAGE_SIDE = 2048
private const val IMAGE_HEADER_BYTES = 37
private const val IMAGE_CHUNK_PIXELS = 32_768
private const val IMAGE_DEADLINE_MS = 8_000L
private val imageLane = Mutex()
private val imageTimers = Executors.newSingleThreadScheduledExecutor { task ->
    Thread(task, "Chud image deadline").apply { isDaemon = true }
}

internal class ImageUnavailable : Exception()
internal data class ImageWorkerIdentity(val uid: Int, val pid: Int, val networkDenied: Boolean)

/** No paths, URLs, credentials, Bundle or Bitmap parcelables cross this boundary. */
class ImageWorker : Service() {
    private val active = AtomicLong(0)
    private val executor = Executors.newSingleThreadExecutor()
    private val binder = object : Binder() {
        override fun onTransact(code: Int, input: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in IMAGE_DECODE..IMAGE_STOP) return super.onTransact(code, input, reply, flags)
            input.enforceInterface(IMAGE_PROTOCOL)
            val id = input.readLong()
            if (code == IMAGE_STOP) {
                input.enforceNoDataAvail()
                if (active.get() == id) Process.killProcess(Process.myPid())
                return true
            }
            val length = input.readInt()
            val source = input.readFileDescriptor() ?: return false
            val destination = input.readFileDescriptor() ?: run { source.close(); return false }
            try { input.enforceNoDataAvail() }
            catch (failure: Throwable) { source.close(); destination.close(); throw failure }
            if (id == 0L || length !in 1..MAX_IMAGE_INPUT || !active.compareAndSet(0, id)) {
                source.close(); destination.close(); return true
            }
            executor.execute {
                val watchdog = imageTimers.schedule({ if (active.get() == id) Process.killProcess(Process.myPid()) },
                    IMAGE_DEADLINE_MS + 1_000, TimeUnit.MILLISECONDS)
                var bytes: ByteArray? = null
                var bitmap: Bitmap? = null
                var replyStarted = false
                try {
                    val data = ByteArray(length).also { bytes = it }
                    DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(source)).use { stream ->
                        stream.readFully(data)
                        if (stream.read() != -1) throw ImageUnavailable()
                    }
                    bitmap = ReplyImageDecoder.decode(data)
                    val frame = checkNotNull(bitmap)
                    if (frame.width !in 1..MAX_IMAGE_SIDE || frame.height !in 1..MAX_IMAGE_SIDE) throw ImageUnavailable()
                    data.fill(0)
                    val rows = minOf(frame.height, IMAGE_CHUNK_PIXELS / frame.width)
                    val colors = IntArray(rows * frame.width)
                    val pixels = ByteBuffer.allocate(colors.size * 4).order(ByteOrder.BIG_ENDIAN)
                    DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(destination)).use { wire ->
                        replyStarted = true
                        header(wire, id, 0, frame.width, frame.height, frame.width * frame.height * 4)
                        try {
                            var y = 0
                            while (y < frame.height) {
                                val count = minOf(rows, frame.height - y)
                                // getPixels normalizes decoder format/color metadata to unpremultiplied
                                // sRGB ARGB ints; the parent never sees a codec-specific pixel layout.
                                frame.getPixels(colors, 0, frame.width, 0, y, frame.width, count)
                                pixels.asIntBuffer().put(colors, 0, frame.width * count)
                                wire.write(pixels.array(), 0, frame.width * count * 4)
                                y += count
                            }
                        } finally { colors.fill(0); pixels.array().fill(0) }
                        active.compareAndSet(id, 0)
                    }
                } catch (_: Throwable) {
                    // A completed local rejection is different from a dead renderer/transport.
                    // Never serialize an exception message, SVG href or input bytes.
                    if (!replyStarted) runCatching {
                        active.compareAndSet(id, 0)
                        DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(destination)).use { header(it, id, 1) }
                    }
                } finally {
                    bytes?.fill(0); bitmap?.recycle()
                    runCatching { source.close() }; runCatching { destination.close() }
                    active.compareAndSet(id, 0); watchdog.cancel(false)
                }
            }
            return true
        }
    }
    private fun header(wire: DataOutputStream, id: Long, status: Int, width: Int = 0, height: Int = 0, length: Int = 0) {
        wire.writeInt(IMAGE_MAGIC); wire.writeLong(id)
        wire.writeInt(Process.myUid()); wire.writeInt(Process.myPid())
        wire.writeBoolean(checkSelfPermission(android.Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED)
        wire.writeInt(status); wire.writeInt(width); wire.writeInt(height); wire.writeInt(length)
    }
    override fun onBind(intent: Intent): IBinder = binder
    override fun onDestroy() { executor.shutdownNow(); super.onDestroy() }
}

/** Parent-side parsing admits only a bounded primitive frame of raw sRGB/ARGB pixels. */
internal class ImageWorkerClient(
    context: Context,
    private val component: ComponentName = ComponentName(context, ImageWorker::class.java),
) : AutoCloseable {
    private val context = context.applicationContext
    private var connection: ServiceConnection? = null
    private var binding: CompletableDeferred<IBinder>? = null
    @Volatile private var current: Pair<IBinder, Long>? = null
    @Volatile private var closed = false
    private val ids = AtomicLong(java.security.SecureRandom().nextLong().or(1))
    private val idle = Handler(Looper.getMainLooper())
    private val release = Runnable { disconnect() }
    @Volatile var lastIdentity: ImageWorkerIdentity? = null
        private set

    private suspend fun service(): IBinder = withContext(Dispatchers.Main.immediate) {
        if (closed) throw ImageUnavailable()
        idle.removeCallbacks(release)
        var ready = binding
        if (ready == null) {
            ready = CompletableDeferred()
            val deferred = ready
            val connected = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    if (connection === this) deferred.complete(service)
                }
                override fun onServiceDisconnected(name: ComponentName) { if (connection === this) disconnect() }
                override fun onNullBinding(name: ComponentName) { if (connection === this) disconnect() }
                override fun onBindingDied(name: ComponentName) { if (connection === this) disconnect() }
            }
            connection = connected; binding = ready
            if (!context.bindService(Intent().setComponent(component), connected, Context.BIND_AUTO_CREATE)) disconnect()
        }
        try { withTimeout(5_000) { ready.await() } }
        catch (_: TimeoutCancellationException) { disconnect(); throw ImageUnavailable() }
        catch (cancelled: CancellationException) { disconnect(); throw cancelled }
    }

    suspend fun decode(bytes: ByteArray): Bitmap = imageLane.withLock {
        if (closed || bytes.size !in 1..MAX_IMAGE_INPUT) throw ImageUnavailable()
        lastIdentity = null
        val channel = service()
        val deadline = SystemClock.elapsedRealtime() + IMAGE_DEADLINE_MS
        val id = ids.incrementAndGet().let { if (it == 0L) ids.incrementAndGet() else it }
        current = channel to id
        var unpublished: Bitmap? = null
        try {
            val decoded = withContext(Dispatchers.IO) {
                val source = ParcelFileDescriptor.createPipe()
                val result = try { ParcelFileDescriptor.createPipe() }
                    catch (failure: Throwable) { source.forEach { it.close() }; throw failure }
                try {
                    val input = Parcel.obtain()
                    try {
                        input.writeInterfaceToken(IMAGE_PROTOCOL); input.writeLong(id); input.writeInt(bytes.size)
                        input.writeFileDescriptor(source[0].fileDescriptor); input.writeFileDescriptor(result[1].fileDescriptor)
                        // A stalled decoder cannot hold a synchronous Binder reply open in the parent.
                        if (!channel.transact(IMAGE_DECODE, input, null, IBinder.FLAG_ONEWAY)) throw ImageUnavailable()
                    } finally { input.recycle(); source[0].close(); result[1].close() }
                    var offset = 0
                    while (offset < bytes.size) {
                        poll(source[1].fileDescriptor, OsConstants.POLLOUT, deadline)
                        // PIPE_BUF-sized writes cannot block behind a partly filled pipe after POLLOUT.
                        val count = Os.write(source[1].fileDescriptor, bytes, offset, minOf(4096, bytes.size - offset))
                        if (count <= 0) throw ImageUnavailable()
                        offset += count
                    }
                    source[1].close()
                    val header = ByteArray(IMAGE_HEADER_BYTES)
                    read(result[0].fileDescriptor, header, deadline)
                    val wire = DataInputStream(ByteArrayInputStream(header))
                    if (wire.readInt() != IMAGE_MAGIC || wire.readLong() != id) throw ImageUnavailable()
                    val identity = ImageWorkerIdentity(wire.readInt(), wire.readInt(), wire.readBoolean())
                    if (!Process.isIsolatedUid(identity.uid) || identity.uid == context.applicationInfo.uid ||
                        !identity.networkDenied || identity.pid <= 0) throw ImageUnavailable()
                    lastIdentity = identity
                    val status = wire.readInt(); val width = wire.readInt(); val height = wire.readInt(); val length = wire.readInt()
                    if (status != 0 || width !in 1..MAX_IMAGE_SIDE || height !in 1..MAX_IMAGE_SIDE ||
                        length.toLong() != width.toLong() * height * 4) throw ImageUnavailable()
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    unpublished = bitmap
                    val rows = minOf(height, IMAGE_CHUNK_PIXELS / width)
                    val pixels = ByteArray(rows * width * 4)
                    val colors = IntArray(rows * width)
                    try {
                        var y = 0
                        while (y < height) {
                            val count = minOf(rows, height - y)
                            read(result[0].fileDescriptor, pixels, deadline, width * count * 4)
                            ByteBuffer.wrap(pixels).order(ByteOrder.BIG_ENDIAN).asIntBuffer().get(colors, 0, width * count)
                            bitmap.setPixels(colors, 0, width, 0, y, width, count)
                            y += count
                        }
                        poll(result[0].fileDescriptor, OsConstants.POLLIN, deadline)
                        if (Os.read(result[0].fileDescriptor, ByteArray(1), 0, 1) != 0) throw ImageUnavailable()
                        currentCoroutineContext().ensureActive()
                        if (closed) throw ImageUnavailable()
                        bitmap
                    } finally { pixels.fill(0); colors.fill(0) }
                } finally { (source + result).forEach { runCatching { it.close() } } }
            }
            unpublished = null
            return@withLock decoded
        } catch (failure: Throwable) {
            unpublished?.recycle()
            stopImage(channel, id)
            withContext(NonCancellable + Dispatchers.Main.immediate) { disconnect() }
            throw failure
        } finally {
            current = null
            idle.post { if (!closed) idle.postDelayed(release, 10_000) }
        }
    }

    private suspend fun poll(fd: FileDescriptor, events: Int, deadline: Long) {
        while (true) {
            currentCoroutineContext().ensureActive()
            if (closed) throw ImageUnavailable()
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) throw ImageUnavailable()
            val descriptor = StructPollfd().apply { this.fd = fd; this.events = events.toShort() }
            if (Os.poll(arrayOf(descriptor), minOf(remaining, 100).toInt()) > 0) return
        }
    }
    private suspend fun read(fd: FileDescriptor, bytes: ByteArray, deadline: Long, length: Int = bytes.size) {
        var offset = 0
        while (offset < length) {
            poll(fd, OsConstants.POLLIN, deadline)
            val count = Os.read(fd, bytes, offset, length - offset)
            if (count <= 0) throw ImageUnavailable()
            offset += count
        }
    }
    private fun disconnect() {
        idle.removeCallbacks(release)
        binding?.completeExceptionally(ImageUnavailable()); binding = null
        connection?.let { runCatching { context.unbindService(it) } }; connection = null
    }
    override fun close() {
        closed = true; current?.let { (binder, id) -> stopImage(binder, id) }
        if (Looper.myLooper() == Looper.getMainLooper()) disconnect() else idle.post { disconnect() }
    }
}

private fun stopImage(binder: IBinder, id: Long) {
    val input = Parcel.obtain()
    try {
        input.writeInterfaceToken(IMAGE_PROTOCOL); input.writeLong(id)
        binder.transact(IMAGE_STOP, input, null, IBinder.FLAG_ONEWAY)
    } catch (_: Throwable) { /* A dead worker already ended this request. */ }
    finally { input.recycle() }
}
