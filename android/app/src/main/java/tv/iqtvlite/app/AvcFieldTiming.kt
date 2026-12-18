package tv.iqtvlite.app

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.ParsableNalUnitBitArray

/** Frame pairs per second, not the field rate produced by a deinterlacing decoder. */
@androidx.annotation.OptIn(UnstableApi::class)
internal object AvcFieldTiming {
    const val DECODER = "c2.amlogic.avc.decoder"

    fun missingRate(format: Format): Float? {
        if (format.sampleMimeType != MimeTypes.VIDEO_H264 || format.frameRate > 0f) return null
        return format.initializationData.firstNotNullOfOrNull(::readSps)
    }

    // H.264 7.3.2.1.1 and Annex E. Media3's SpsData omits VUI timing. Only use
    // a fixed clock from a field-capable SPS. Leave unsupported parameter sets alone.
    fun readSps(data: ByteArray): Float? {
        val start = when {
            data.size < 8 || data[0] != 0.toByte() || data[1] != 0.toByte() -> return null
            data[2] == 1.toByte() -> 3
            data[2] == 0.toByte() && data[3] == 1.toByte() -> 4
            else -> return null
        }
        if (data[start].toInt() and 0x1f != 7) return null
        return try {
            ParsableNalUnitBitArray(data, start + 1, data.size).readTiming()
        } catch (_: IndexOutOfBoundsException) {
            null // Truncated broadcast SPS.
        } catch (_: IllegalStateException) {
            null // ParsableNalUnitBitArray rejected a bit offset.
        }
    }

    private fun ParsableNalUnitBitArray.readTiming(): Float? {
        val profile = readBits(8)
        skipBits(16) // constraints and level
        readUnsignedExpGolombCodedInt() // seq_parameter_set_id
        when (profile) {
            66, 77, 88 -> Unit
            100, 110, 122, 244 -> {
                if (readUnsignedExpGolombCodedInt() == 3) skipBit()
                readUnsignedExpGolombCodedInt() // bit depth, luma
                readUnsignedExpGolombCodedInt() // bit depth, chroma
                skipBit()
                if (readBit()) return null // custom scaling matrices
            }
            else -> return null
        }
        readUnsignedExpGolombCodedInt() // log2_max_frame_num_minus4
        when (readUnsignedExpGolombCodedInt()) {
            0 -> readUnsignedExpGolombCodedInt()
            1 -> {
                skipBit()
                readSignedExpGolombCodedInt()
                readSignedExpGolombCodedInt()
                val cycle = readUnsignedExpGolombCodedInt()
                if (cycle !in 0..255) return null
                repeat(cycle) { readSignedExpGolombCodedInt() }
            }
            2 -> Unit
            else -> return null
        }
        readUnsignedExpGolombCodedInt() // max_num_ref_frames
        skipBit()
        readUnsignedExpGolombCodedInt() // picture width
        readUnsignedExpGolombCodedInt() // picture height
        if (readBit()) return null // frame_mbs_only_flag (progressive)
        skipBits(2) // mb_adaptive_frame_field_flag, direct_8x8_inference_flag
        if (readBit()) repeat(4) { readUnsignedExpGolombCodedInt() } // crop
        if (!readBit()) return null // no VUI
        if (readBit() && readBits(8) == 255) skipBits(32) // extended SAR
        if (readBit()) skipBit() // overscan
        if (readBit()) {
            skipBits(4) // video format and range
            if (readBit()) skipBits(24) // colour description
        }
        if (readBit()) repeat(2) { readUnsignedExpGolombCodedInt() } // chroma location
        if (!readBit() || !canReadBits(65)) return null
        val tick = readBits(32).toLong() and 0xffffffffL
        val scale = readBits(32).toLong() and 0xffffffffL
        if (!readBit() || tick == 0L) return null // fixed_frame_rate_flag
        return (scale / (2.0 * tick)).toFloat().takeIf { it in 23f..30f }
    }
}
