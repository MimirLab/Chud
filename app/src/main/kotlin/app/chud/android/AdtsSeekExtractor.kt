package app.chud.android

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import app.chud.core.audio.AdtsTimeline

@UnstableApi
internal class AdtsSeekExtractor(private val delegate: Extractor, private val capture: ReadAloudCapture) : Extractor by delegate {
    private lateinit var output: ExtractorOutput
    private var sentExactMap = false

    override fun init(output: ExtractorOutput) {
        this.output = output
        delegate.init(output)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val result = delegate.read(input, seekPosition)
        val timeline = capture.adtsTimeline
        if (timeline != null && !sentExactMap) {
            output.seekMap(AdtsSeekMap(timeline))
            sentExactMap = true
        }
        return result
    }
}

@UnstableApi
private class AdtsSeekMap(private val timeline: AdtsTimeline) : SeekMap {
    override fun isSeekable(): Boolean = true
    override fun getDurationUs(): Long = timeline.durationUs

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val frame = timeline.frameAtOrBefore(timeUs)
        val first = SeekPoint(timeline.timeUs(frame), timeline.bytePosition(frame))
        if (first.timeUs >= timeUs || frame == timeline.frameCount - 1) return SeekMap.SeekPoints(first)
        val second = SeekPoint(timeline.timeUs(frame + 1), timeline.bytePosition(frame + 1))
        return SeekMap.SeekPoints(first, second)
    }
}
