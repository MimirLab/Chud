package app.chud.core.audio

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AdtsTimelineTest {
    @Test
    fun variableFrameSizesGiveExactDurationAndSeekOffsets() {
        val stream = ByteArrayOutputStream()
        repeat(23_216) { stream.write(frame(if (it % 2 == 0) 41 else 76)) }
        val timeline = assertNotNull(AdtsTimeline.read(stream.toByteArray().inputStream()))
        assertEquals(990_549_333L, timeline.durationUs)
        assertEquals(23_216, timeline.frameCount)
        assertEquals(41L, timeline.bytePosition(1))
        assertEquals(117L, timeline.bytePosition(2))
        assertEquals(2, timeline.frameAtOrBefore(timeline.timeUs(2)))
        assertEquals(1, timeline.frameAtOrBefore(timeline.timeUs(2) - 1))
        assertEquals(23_215, timeline.frameAtOrBefore(timeline.durationUs))
    }

    @Test
    fun ignoresAFileWithAnIncompleteFrameOrChangingRate() {
        assertNull(AdtsTimeline.read(frame(41).dropLast(1).toByteArray().inputStream()))
        assertNull(AdtsTimeline.read((frame(41) + frame(41, frequency = 4)).inputStream()))
        assertNull(AdtsTimeline.read(byteArrayOf(1, 2, 3).inputStream()))
    }

    private fun frame(size: Int, frequency: Int = 6): ByteArray = ByteArray(size).apply {
        this[0] = 0xff.toByte()
        this[1] = 0xf1.toByte()
        this[2] = (0x40 or (frequency shl 2)).toByte()
        this[3] = (0x40 or (size shr 11)).toByte()
        this[4] = (size shr 3).toByte()
        this[5] = ((size and 7) shl 5).toByte()
    }
}
