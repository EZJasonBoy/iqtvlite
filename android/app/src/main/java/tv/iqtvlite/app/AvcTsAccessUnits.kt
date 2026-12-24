package tv.iqtvlite.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import java.io.EOFException

/** Some TS encoders emit consecutive AVC AUDs with the same PTS. Media3 treats each as a sample boundary. */
@OptIn(UnstableApi::class)
internal class AvcTsAccessUnits(private val output: ExtractorOutput) : ExtractorOutput by output {
    private val videoTracks = mutableMapOf<Int, AvcTsTrackOutput>()

    override fun track(id: Int, type: Int): TrackOutput =
        if (type == C.TRACK_TYPE_VIDEO) {
            videoTracks.getOrPut(id) { AvcTsTrackOutput(output.track(id, type)) }
        } else {
            output.track(id, type)
        }

    fun reset() = videoTracks.values.forEach { it.reset() }
}

@OptIn(UnstableApi::class)
internal class AvcTsTrackOutput(private val output: TrackOutput) : TrackOutput by output {
    private companion object {
        const val MAX_PENDING_BYTES = 8 * 1024 * 1024
        const val SHRINK_THRESHOLD_BYTES = 256 * 1024
        val EMPTY_BYTES = ByteArray(0)
    }

    private var bytes = EMPTY_BYTES
    private val sample = ParsableByteArray()
    private var start = 0
    private var end = 0
    private var prefixSize = 0
    private var flushedPrefixSize = 0
    private var avc: Boolean? = null
    private var passthrough = false

    override fun format(format: Format) {
        avc = format.sampleMimeType == MimeTypes.VIDEO_H264
        if (avc == false) flushPending()
        output.format(format)
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean): Int =
        sampleData(input, length, allowEndOfInput, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(data: ParsableByteArray, length: Int) =
        sampleData(data, length, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (!bufferMainData(length, sampleDataPart)) {
            return output.sampleData(input, length, allowEndOfInput, sampleDataPart)
        }
        val read = input.read(bytes, end, length)
        if (read > 0) end += read
        if (read == C.RESULT_END_OF_INPUT && !allowEndOfInput) throw EOFException()
        return read
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (!bufferMainData(length, sampleDataPart)) {
            output.sampleData(data, length, sampleDataPart)
        } else {
            data.readBytes(bytes, end, length)
            end += length
        }
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (avc != true || passthrough || cryptoData != null) {
            flushPending()
            output.sampleMetadata(timeUs, flags, size + if (cryptoData == null) flushedPrefixSize else 0, offset, cryptoData)
            flushedPrefixSize = 0
            return
        }
        val sampleEnd = end - offset
        val sampleStart = sampleEnd - size
        if (sampleStart < start || sampleEnd > end) {
            flushPending()
            output.sampleMetadata(timeUs, flags, size + flushedPrefixSize, offset, cryptoData)
            flushedPrefixSize = 0
            return
        }
        if (sampleStart != start + prefixSize) {
            start = sampleStart
            prefixSize = 0
        }
        if (containsOnlyNonPictureNals(sampleStart, sampleEnd)) {
            // Keep parameter sets and SEI contiguous with the following picture.
            prefixSize = sampleEnd - start
            return
        }
        writeBytes(start, sampleEnd)
        output.sampleMetadata(timeUs, flags, sampleEnd - start, 0, null)
        start = sampleEnd
        prefixSize = 0
        if (start == end) reset()
    }

    fun reset() {
        start = 0
        end = 0
        prefixSize = 0
        flushedPrefixSize = 0
        passthrough = false
        if (bytes.size > SHRINK_THRESHOLD_BYTES) {
            bytes = EMPTY_BYTES
            sample.reset(EMPTY_BYTES, 0)
        }
    }

    internal fun bufferCapacityForTest(): Int = bytes.size

    private fun bufferMainData(length: Int, part: Int): Boolean {
        if (avc == false || passthrough) return false
        if (part != TrackOutput.SAMPLE_DATA_PART_MAIN || length > MAX_PENDING_BYTES - (end - start)) {
            flushPending()
            return false
        }
        if (length > bytes.size - end) {
            val pending = end - start
            if (pending + length > bytes.size) {
                val larger = ByteArray(maxOf(pending + length, minOf(bytes.size * 2, MAX_PENDING_BYTES), 16 * 1024))
                bytes.copyInto(larger, 0, start, end)
                bytes = larger
            } else {
                bytes.copyInto(bytes, 0, start, end)
            }
            start = 0
            end = pending
        }
        return true
    }

    private fun flushPending() {
        if (passthrough) return
        writeBytes(start, end)
        flushedPrefixSize = prefixSize
        start = 0
        end = 0
        prefixSize = 0
        passthrough = true
        if (bytes.isNotEmpty()) {
            bytes = EMPTY_BYTES
            sample.reset(EMPTY_BYTES, 0)
        }
    }

    private fun writeBytes(from: Int, to: Int) {
        if (to <= from) return
        sample.reset(bytes, to)
        sample.position = from
        output.sampleData(sample, to - from)
    }

    private fun containsOnlyNonPictureNals(from: Int, to: Int): Boolean {
        var headerFound = false
        var i = from + 2
        while (i + 1 < to) {
            if (bytes[i - 2] == 0.toByte() && bytes[i - 1] == 0.toByte() && bytes[i] == 1.toByte()) {
                val type = bytes[i + 1].toInt() and 0x1f
                if (type in 1..5 || type in 19..21) return false
                headerFound = true
                i += 3
            } else {
                i++
            }
        }
        return headerFound
    }
}
