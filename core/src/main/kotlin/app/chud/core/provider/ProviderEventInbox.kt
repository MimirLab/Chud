package app.chud.core.provider

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel

/** One consumer; the sender waits for acknowledgement after each complete event. */
class ProviderEventInbox {
    private val frames = Channel<String>(MAX_EVENT_CHARS / PART_CHARS + 1)
    private val failure = AtomicReference<Throwable?>()

    fun offer(frame: String): Boolean {
        if (failure.get() != null) return false
        val valid = frame == "D" || frame.length in 2..PART_CHARS + 1 && frame[0] == 'C'
        if (!valid || !frames.trySend(frame).isSuccess) {
            fail(ProviderFrameFailure())
            return false
        }
        return true
    }

    suspend fun receive(): String {
        val text = StringBuilder()
        while (true) {
            failure.get()?.let { throw it }
            val frame = try {
                frames.receive()
            } catch (cause: Exception) {
                throw failure.get() ?: cause
            }
            failure.get()?.let { throw it }
            if (frame == "D") return text.toString()
            val payload = frame.length - 1
            if (payload > MAX_EVENT_CHARS - text.length) {
                val cause = ProviderFrameFailure()
                fail(cause)
                throw cause
            }
            text.append(frame, 1, frame.length)
        }
    }

    fun fail(cause: Throwable) {
        failure.compareAndSet(null, cause)
        frames.cancel() // Discard queued payloads and wake a suspended reader immediately.
    }

    fun close() = frames.cancel()

    companion object {
        const val PART_CHARS = 65_536
        const val MAX_EVENT_CHARS = 32 * 1024 * 1024
    }
}

class ProviderFrameFailure : IllegalStateException("Invalid or excessive provider event frames.")
