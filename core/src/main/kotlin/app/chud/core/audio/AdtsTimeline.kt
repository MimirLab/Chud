package app.chud.core.audio

import java.io.InputStream

/** Byte positions and presentation timestamps for a complete AAC-LC ADTS stream. */
class AdtsTimeline private constructor(private val sampleRate: Int, private val offsets: IntArray) {
    val frameCount: Int get() = offsets.size
    val durationUs: Long get() = timeUs(frameCount)

    fun timeUs(frame: Int): Long = frame * MICROSECONDS_PER_FRAME_AT_ONE_HZ / sampleRate

    fun bytePosition(frame: Int): Long = offsets[frame].toLong()

    fun frameAtOrBefore(timeUs: Long): Int {
        val bounded = timeUs.coerceIn(0L, durationUs)
        val frame = (bounded * sampleRate / MICROSECONDS_PER_FRAME_AT_ONE_HZ).toInt()
        // A reported timestamp is rounded down to a microsecond. Include an exact match.
        return if (frame + 1 < frameCount && timeUs(frame + 1) <= bounded) frame + 1 else frame.coerceAtMost(frameCount - 1)
    }

    companion object {
        private const val MICROSECONDS_PER_FRAME_AT_ONE_HZ = 1_024_000_000L
        private const val MAX_INDEXED_FRAMES = 2_000_000
        private val sampleRates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        fun read(source: InputStream): AdtsTimeline? {
            val input = source.buffered()
            val header = ByteArray(7)
            val payload = ByteArray(8191 - header.size)
            var offsets = IntArray(256)
            var count = 0
            var offset = 0
            var frequencyIndex = -1
            var channels = -1
            while (true) {
                val size = input.readNBytes(header, 0, header.size)
                if (size == 0) break
                if (size != header.size || count == MAX_INDEXED_FRAMES) return null
                val sync = header[1].toInt() and 255
                val config = header[2].toInt() and 255
                val next = header[3].toInt() and 255
                if (header[0].toInt() and 255 != 255 || sync and 0xf6 != 0xf0 || config shr 6 != 1) return null
                if (header[6].toInt() and 3 != 0) return null

                val frequency = (config shr 2) and 15
                val channelConfig = ((config and 1) shl 2) or (next shr 6)
                if (frequency !in sampleRates.indices || channelConfig !in 1..7) return null
                if (count != 0 && (frequency != frequencyIndex || channelConfig != channels)) return null
                frequencyIndex = frequency
                channels = channelConfig

                val frameBytes = ((next and 3) shl 11) or ((header[4].toInt() and 255) shl 3) or
                    ((header[5].toInt() and 255) shr 5)
                val headerBytes = if (sync and 1 == 0) 9 else 7
                if (frameBytes <= headerBytes || offset > Int.MAX_VALUE - frameBytes) return null
                val payloadBytes = frameBytes - header.size
                if (input.readNBytes(payload, 0, payloadBytes) != payloadBytes) return null

                if (count == offsets.size) offsets = offsets.copyOf(offsets.size * 2)
                offsets[count++] = offset
                offset += frameBytes
            }
            return if (count == 0) null else AdtsTimeline(sampleRates[frequencyIndex], offsets.copyOf(count))
        }
    }
}
