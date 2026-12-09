package app.chud.android

import android.graphics.Bitmap
import java.nio.ByteBuffer
import org.aomedia.avif.android.AvifDecoder

/** AVIF's platform decoder requires services denied to isolated UIDs. Never relax that boundary. */
internal object AvifPreview {
    fun container(bytes: ByteArray): Boolean = bytes.size >= 16 &&
        bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
        bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()

    fun decode(bytes: ByteArray, embedded: Boolean = false): Bitmap {
        check(android.os.Process.isIsolated()) { "Image decoding requires an isolated process" }
        require(bytes.size in 1..MAX_IMAGE_INPUT)
        val encoded = ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); rewind() }
        try {
            require(AvifDecoder.isAvifImage(encoded))
            val info = AvifDecoder.Info()
            require(AvifDecoder.getInfo(encoded, bytes.size, info))
            // Limit reported display dimensions. Cropped/tiled native allocations can exceed
            // that size, so these checks do not replace process isolation or the deadline.
            require(info.width in 1..16_384 && info.height in 1..16_384 &&
                info.width.toLong() * info.height <= 16L * 1024 * 1024)
            if (embedded) require(info.width <= MAX_IMAGE_SIDE && info.height <= MAX_IMAGE_SIDE)
            var sample = 1
            while (maxOf(info.width, info.height) / sample > MAX_IMAGE_SIDE) sample *= 2
            val bitmap = Bitmap.createBitmap((info.width / sample).coerceAtLeast(1),
                (info.height / sample).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            return try {
                require(AvifDecoder.decode(encoded, bytes.size, bitmap, 1))
                bitmap
            } catch (failure: Throwable) { bitmap.recycle(); throw failure }
        } finally {
            encoded.rewind()
            val zeros = ByteArray(4096)
            while (encoded.hasRemaining()) encoded.put(zeros, 0, minOf(zeros.size, encoded.remaining()))
        }
    }
}
