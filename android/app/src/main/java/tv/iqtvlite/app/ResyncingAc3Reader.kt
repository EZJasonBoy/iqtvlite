package tv.iqtvlite.app

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableBitArray
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Ac3Util
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.TsPayloadReader

/** Media3 1.11.1 looks up the AC-3 bitrate before validating the frame size code. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class ResyncingAc3Reader(
    private val language: String?,
    private val roleFlags: Int,
) : ElementaryStreamReader {
    private val frame = ByteArray(4096) // E-AC-3 frmsiz is at most 2048 16-bit words.
    private val frameBits = ParsableBitArray()
    private val frameBytes = ParsableByteArray(frame)
    private lateinit var output: TrackOutput
    private lateinit var formatId: String
    private var format: Format? = null
    private var count = 0
    private var frameSize = 0
    private var nextTimeUs = C.TIME_UNSET
    private var frameTimeUs = C.TIME_UNSET

    override fun createTracks(output: ExtractorOutput, idGenerator: TsPayloadReader.TrackIdGenerator) {
        idGenerator.generateNewId()
        formatId = idGenerator.formatId
        this.output = output.track(idGenerator.trackId, C.TRACK_TYPE_AUDIO)
    }

    override fun seek() {
        count = 0
        frameSize = 0
        nextTimeUs = C.TIME_UNSET
    }

    override fun packetStarted(pesTimeUs: Long, flags: Int) {
        if (pesTimeUs != C.TIME_UNSET) nextTimeUs = pesTimeUs
    }

    override fun packetFinished() = Unit

    override fun consume(data: ParsableByteArray) {
        while (data.bytesLeft() > 0) {
            if (count < 2) {
                val value = data.readUnsignedByte()
                count = when {
                    count == 1 && value == 0x77 -> 2
                    value == 0x0b -> 1
                    else -> 0
                }
                if (count == 2) {
                    frame[0] = 0x0b
                    frame[1] = 0x77
                    frameTimeUs = nextTimeUs
                    nextTimeUs = C.TIME_UNSET
                }
                continue
            }

            val target = if (frameSize == 0) PREFIX_BYTES else frameSize
            val length = minOf(target - count, data.bytesLeft())
            data.readBytes(frame, count, length)
            count += length
            if (count < target) continue

            if (frameSize == 0) {
                val size = Ac3Util.parseAc3SyncframeSize(frame)
                if (size !in PREFIX_BYTES..frame.size) {
                    recoverPrefix()
                    continue
                }
                frameSize = size
            }
            if (count == frameSize) {
                emitFrame()
                if (nextTimeUs == C.TIME_UNSET) nextTimeUs = frameTimeUs
                count = 0
                frameSize = 0
            }
        }
    }

    private fun recoverPrefix() {
        if (nextTimeUs == C.TIME_UNSET) nextTimeUs = frameTimeUs
        // The next syncword may already have arrived inside the rejected prefix.
        for (offset in 1 until PREFIX_BYTES - 1) {
            if (frame[offset] == 0x0b.toByte() && frame[offset + 1] == 0x77.toByte()) {
                frame.copyInto(frame, startIndex = offset, endIndex = PREFIX_BYTES)
                count = PREFIX_BYTES - offset
                frameTimeUs = nextTimeUs
                nextTimeUs = C.TIME_UNSET
                return
            }
        }
        count = if (frame[PREFIX_BYTES - 1] == 0x0b.toByte()) 1 else 0
    }

    private fun emitFrame() {
        frameBits.reset(frame, frameSize)
        val info = try {
            Ac3Util.parseAc3SyncframeInfo(frameBits)
        } catch (_: IndexOutOfBoundsException) {
            return
        } catch (_: IllegalStateException) {
            return
        }
        val mimeType = info.mimeType ?: return
        if (info.frameSize != frameSize || info.sampleRate <= 0) return
        val previous = format
        if (previous == null || previous.sampleMimeType != mimeType ||
            previous.sampleRate != info.sampleRate || previous.channelCount != info.channelCount
        ) {
            val updated = Format.Builder()
                .setId(formatId)
                .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                .setSampleMimeType(mimeType)
                .setChannelCount(info.channelCount)
                .setSampleRate(info.sampleRate)
                .setAverageBitrate(info.bitrate)
                .setLanguage(language)
                .setRoleFlags(roleFlags)
                .build()
            format = updated
            output.format(updated)
        }
        if (frameTimeUs == C.TIME_UNSET) return
        frameBytes.setPosition(0)
        output.sampleData(frameBytes, frameSize)
        output.sampleMetadata(frameTimeUs, C.BUFFER_FLAG_KEY_FRAME, frameSize, 0, null)
        if (nextTimeUs == C.TIME_UNSET) {
            nextTimeUs = frameTimeUs + info.sampleCount * 1_000_000L / info.sampleRate
        }
    }

    private companion object {
        const val PREFIX_BYTES = 6
    }
}
