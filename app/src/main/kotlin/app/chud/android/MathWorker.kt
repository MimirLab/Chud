package app.chud.android

import android.app.Service
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import app.chud.core.MathFormula
import io.ratex.DisplayList
import io.ratex.RaTeXEngine
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

private const val MATH_PROTOCOL = "app.chud.math.v1"
private const val MATH_LAYOUT = IBinder.FIRST_CALL_TRANSACTION
private const val MATH_STOP = IBinder.FIRST_CALL_TRANSACTION + 1
private const val MATH_MAGIC = 0x43484d31
internal const val MAX_MATH_WIRE = 512 * 1024
private const val MATH_DEADLINE_MS = 5_000L
private val mathTimers = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "Chud math deadlines").apply { isDaemon = true } }
private val mathLane = Mutex()

internal data class MathWorkerIdentity(val uid: Int, val pid: Int, val networkDenied: Boolean)
internal class MathUnavailable : Exception()

/** Primitive Binder input and a bounded byte pipe. No source paths, URLs, Bundle or Bitmap objects. */
class MathWorker : Service() {
    private val active = AtomicLong(0)
    private val executor = Executors.newSingleThreadExecutor()
    private val binder = object : Binder() {
        override fun onTransact(code: Int, input: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in MATH_LAYOUT..MATH_STOP) return super.onTransact(code, input, reply, flags)
            input.enforceInterface(MATH_PROTOCOL)
            val id = input.readLong()
            if (code == MATH_STOP) {
                if (id != 0L && active.get() == id) Process.killProcess(Process.myPid())
                return true
            }
            val latex = input.readString() ?: return false
            val display = input.readInt()
            val color = input.readInt()
            val output = input.readFileDescriptor() ?: return false
            input.enforceNoDataAvail()
            if (id == 0L || display !in 0..1 || !admitMath(latex) || !active.compareAndSet(0, id)) {
                output.close()
                reply?.writeInt(0)
                return true
            }
            executor.execute {
                val watchdog = mathTimers.schedule({ if (active.get() == id) Process.killProcess(Process.myPid()) },
                    MATH_DEADLINE_MS + 1_000, TimeUnit.MILLISECONDS)
                try {
                    var status = 0
                    val bytes = try {
                        Json.encodeToString(DisplayList.serializer(), RaTeXEngine.parseBlocking(latex, display == 1, color)).toByteArray(Charsets.UTF_8)
                            .also { if (it.size !in 1..MAX_MATH_WIRE) throw MathUnavailable() }
                    } catch (_: Throwable) { status = 1; byteArrayOf() }
                    // A rejected parse has finished computing before its failure becomes visible.
                    // Otherwise the parent's immediate next formula can race the stale busy flag.
                    if (status != 0) active.compareAndSet(id, 0)
                    DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(output)).use { wire ->
                        wire.writeInt(MATH_MAGIC); wire.writeLong(id)
                        wire.writeInt(Process.myUid()); wire.writeInt(Process.myPid())
                        wire.writeBoolean(checkSelfPermission(android.Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED)
                        wire.writeInt(status); wire.writeInt(bytes.size); wire.write(bytes)
                        active.compareAndSet(id, 0)
                    }
                } catch (_: Throwable) { runCatching { output.close() } }
                finally { active.compareAndSet(id, 0); watchdog.cancel(false) }
            }
            reply?.writeInt(MATH_MAGIC)
            return true
        }
    }
    override fun onBind(intent: Intent): IBinder = binder
    override fun onDestroy() { executor.shutdownNow(); super.onDestroy(); Process.killProcess(Process.myPid()) }
}

/** Scope owner closes this client on account/generation departure; each pipe belongs to one request. */
internal class MathWorkerClient(context: Context, private val component: ComponentName = ComponentName(context, MathWorker::class.java)) : AutoCloseable {
    private val context = context.applicationContext
    private var connection: ServiceConnection? = null
    private var binding: CompletableDeferred<IBinder>? = null
    @Volatile private var current: Pair<IBinder, Long>? = null
    @Volatile private var closed = false
    private val ids = AtomicLong(java.security.SecureRandom().nextLong().or(1))
    var lastIdentity: MathWorkerIdentity? = null
        private set
    val layoutAttempts = AtomicLong(0)
    private val idle = Handler(Looper.getMainLooper())
    private val release = Runnable { disconnect() }

    private suspend fun service(): IBinder = withContext(Dispatchers.Main.immediate) {
        check(!closed)
        idle.removeCallbacks(release)
        var ready = binding
        if (ready == null) {
            ready = CompletableDeferred()
            val deferred = ready
            val connected = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) { if (connection === this) deferred.complete(binder) }
                override fun onServiceDisconnected(name: ComponentName) { if (connection === this) disconnect() }
                override fun onNullBinding(name: ComponentName) { if (connection === this) disconnect() }
                override fun onBindingDied(name: ComponentName) { if (connection === this) disconnect() }
            }
            connection = connected; binding = ready
            if (!context.bindService(Intent().setComponent(component), connected, Context.BIND_AUTO_CREATE)) disconnect()
        }
        try { withTimeout(MATH_DEADLINE_MS) { ready.await() } }
        catch (_: TimeoutCancellationException) { disconnect(); throw MathUnavailable() }
        catch (cancelled: CancellationException) { disconnect(); throw cancelled }
    }

    suspend fun layout(formula: MathFormula, color: Int): DisplayList = mathLane.withLock {
        if (!admitMath(formula.latex)) throw MathUnavailable()
        val binder = service()
        val id = ids.incrementAndGet().let { if (it == 0L) ids.incrementAndGet() else it }
        current = binder to id
        val deadline = mathTimers.schedule({ stop(binder, id) }, MATH_DEADLINE_MS, TimeUnit.MILLISECONDS)
        try {
            withContext(Dispatchers.IO) {
                val pipe = ParcelFileDescriptor.createPipe()
                try {
                    val input = Parcel.obtain(); val reply = Parcel.obtain()
                    try {
                        input.writeInterfaceToken(MATH_PROTOCOL); input.writeLong(id); input.writeString(formula.latex)
                        input.writeInt(if (formula.display) 1 else 0); input.writeInt(color); input.writeFileDescriptor(pipe[1].fileDescriptor)
                        layoutAttempts.incrementAndGet()
                        if (!binder.transact(MATH_LAYOUT, input, reply, 0) || reply.readInt() != MATH_MAGIC) throw MathUnavailable()
                    } finally { input.recycle(); reply.recycle(); pipe[1].close() }
                    DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(pipe[0])).use { wire ->
                        if (wire.readInt() != MATH_MAGIC || wire.readLong() != id) throw MathUnavailable()
                        val identity = MathWorkerIdentity(wire.readInt(), wire.readInt(), wire.readBoolean())
                        if (identity.uid == context.applicationInfo.uid || !identity.networkDenied) throw MathUnavailable()
                        lastIdentity = identity
                        val status = wire.readInt(); val length = wire.readInt()
                        if (status != 0 || length !in 1..MAX_MATH_WIRE) throw MathUnavailable()
                        val bytes = ByteArray(length); wire.readFully(bytes)
                        if (wire.read() != -1) throw MathUnavailable()
                        ensureActive()
                        val json = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
                        decodeMathLayout(json)
                    }
                } finally { runCatching { pipe[0].close() }; runCatching { pipe[1].close() } }
            }
        } catch (cancelled: CancellationException) { stop(binder, id); throw cancelled }
        finally {
            current = null; deadline.cancel(false)
            idle.post { if (!closed) idle.postDelayed(release, 10_000) }
        }
    }

    private fun disconnect() {
        binding?.completeExceptionally(MathUnavailable()); binding = null
        connection?.let { runCatching { context.unbindService(it) } }; connection = null
    }
    override fun close() {
        closed = true; current?.let { (binder, id) -> stop(binder, id) }
        idle.removeCallbacks(release)
        if (Looper.myLooper() == Looper.getMainLooper()) disconnect() else idle.post { disconnect() }
    }
}

private fun stop(binder: IBinder, id: Long) {
    val input = Parcel.obtain()
    try {
        input.writeInterfaceToken(MATH_PROTOCOL); input.writeLong(id)
        binder.transact(MATH_STOP, input, null, IBinder.FLAG_ONEWAY)
    } catch (_: Throwable) { /* A dead worker already terminated this computation. */ }
    finally { input.recycle() }
}

internal fun admitMath(source: String): Boolean {
    if (source.isBlank() || source.length > 65_536 || '\u0000' in source) return false
    var index = 0
    while (index < source.length) {
        val c = source[index++]
        if (Character.isHighSurrogate(c)) {
            if (index >= source.length || !Character.isLowSurrogate(source[index++])) return false
        } else if (Character.isLowSurrogate(c)) return false
    }
    var depth = 0; var escaped = false
    for (c in source) {
        if (escaped) { escaped = false; continue }
        if (c == '\\') { escaped = true; continue }
        if (c == '{' && ++depth > 128) return false
        if (c == '}' && --depth < 0) return false
    }
    return depth == 0
}
