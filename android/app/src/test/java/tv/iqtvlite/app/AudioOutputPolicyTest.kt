package tv.iqtvlite.app

import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputPolicyTest {

    @Test
    fun passthroughModeParseHandlesCaseAndDefaultsToAuto() {
        assertEquals(AudioPassthroughMode.AUTO, AudioPassthroughMode.parse(null))
        assertEquals(AudioPassthroughMode.AUTO, AudioPassthroughMode.parse("unknown"))
        assertEquals(AudioPassthroughMode.FORCE, AudioPassthroughMode.parse("FORCE"))
        assertEquals(AudioPassthroughMode.OFF, AudioPassthroughMode.parse(" off "))
    }

    @Test
    fun decoderModeParseHandlesCaseAndDefaultsToAuto() {
        assertEquals(AudioDecoderMode.AUTO, AudioDecoderMode.parse(null))
        assertEquals(AudioDecoderMode.AUTO, AudioDecoderMode.parse("invalid"))
        assertEquals(AudioDecoderMode.SOFTWARE, AudioDecoderMode.parse("SOFTWARE"))
        assertEquals(AudioDecoderMode.HARDWARE, AudioDecoderMode.parse("hardware"))
    }

    @Test
    fun forcePassthroughNeverPrefersFfmpegExtensionRenderer() {
        assertEquals(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
            AudioOutputPolicy.resolveEffectiveAudioExtensionMode(
                decoderMode = AudioDecoderMode.SOFTWARE,
                passthroughMode = AudioPassthroughMode.FORCE,
            ),
        )
        assertEquals(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF,
            AudioOutputPolicy.resolveEffectiveAudioExtensionMode(
                decoderMode = AudioDecoderMode.HARDWARE,
                passthroughMode = AudioPassthroughMode.FORCE,
            ),
        )
    }

    @Test
    fun nonForcePassthroughRespectsDecoderPreference() {
        assertEquals(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
            AudioOutputPolicy.resolveEffectiveAudioExtensionMode(AudioDecoderMode.AUTO, AudioPassthroughMode.AUTO),
        )
        assertEquals(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER,
            AudioOutputPolicy.resolveEffectiveAudioExtensionMode(AudioDecoderMode.SOFTWARE, AudioPassthroughMode.AUTO),
        )
        assertEquals(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER,
            AudioOutputPolicy.resolveEffectiveAudioExtensionMode(AudioDecoderMode.SOFTWARE, AudioPassthroughMode.OFF),
        )
        assertEquals(
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF,
            AudioOutputPolicy.resolveEffectiveAudioExtensionMode(AudioDecoderMode.HARDWARE, AudioPassthroughMode.OFF),
        )
    }

    @Test
    fun forcedPassthroughEncodingsExpandAcrossSdkLevels() {
        val api19 = AudioOutputPolicy.forcedPassthroughEncodings(19).toSet()
        assertTrue(C.ENCODING_PCM_16BIT in api19)
        assertTrue(C.ENCODING_AC3 in api19)
        assertTrue(C.ENCODING_E_AC3 in api19)
        assertFalse(C.ENCODING_DTS in api19)

        val api23 = AudioOutputPolicy.forcedPassthroughEncodings(23).toSet()
        assertTrue(C.ENCODING_DOLBY_TRUEHD in api23)
        assertTrue(C.ENCODING_DTS in api23)
        assertTrue(C.ENCODING_DTS_HD in api23)
        assertFalse(C.ENCODING_E_AC3_JOC in api23)

        val api29 = AudioOutputPolicy.forcedPassthroughEncodings(29).toSet()
        assertTrue(C.ENCODING_E_AC3_JOC in api29)
        assertTrue(C.ENCODING_AC4 in api29)
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun audioSyncBoostAppliesDeltaWithoutCumulativeDriftOnLiveStream() {
        val proc = AudioSyncBoostProcessor()
        val fmt = androidx.media3.common.audio.AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        proc.configure(fmt)
        proc.updateConfig(delayMs = 200, boostPct = 100, streamWillFlush = true)
        proc.flush()
        // Feed 100ms of PCM (4800 frames * 4 bytes = 19200 bytes)
        val input1 = java.nio.ByteBuffer.allocate(19_200).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        proc.queueInput(input1)
        val out1 = proc.output
        // Expected: 200ms silence (38400B) + 100ms PCM (19200B) = 57600B
        assertEquals(38_400 + 19_200, out1.remaining())

        // Adjust +200ms -> +250ms WITHOUT flush: should pad ONLY +50ms delta (9600B), not +250ms!
        proc.updateConfig(delayMs = 250, boostPct = 100, streamWillFlush = false)
        val input2 = java.nio.ByteBuffer.allocate(19_200).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        proc.queueInput(input2)
        val out2 = proc.output
        assertEquals(9_600 + 19_200, out2.remaining())

        // Reset +250ms -> 0ms WITHOUT flush: should drop 250ms (48000B) so 100ms chunk is fully dropped
        proc.updateConfig(delayMs = 0, boostPct = 100, streamWillFlush = false)
        val input3 = java.nio.ByteBuffer.allocate(19_200).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        proc.queueInput(input3)
        assertEquals(0, proc.output.remaining())
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun audioSyncBoostAccumulatesRapidDelayStepsAndPreservesSixChannelFrameAlignment() {
        val proc = AudioSyncBoostProcessor()
        // 6-channel PCM_16BIT: bytesPerFrame = 12 (does not evenly divide 2 MiB = 2,097,152)
        val fmt = androidx.media3.common.audio.AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT)
        proc.configure(fmt)
        proc.flush()

        // Rapid remote presses +25 -> +50 -> +75ms before any queueInput must accumulate all +75ms (3600 frames * 12B = 43200B)
        proc.updateConfig(delayMs = 25, boostPct = 100, streamWillFlush = false)
        proc.updateConfig(delayMs = 50, boostPct = 100, streamWillFlush = false)
        proc.updateConfig(delayMs = 75, boostPct = 100, streamWillFlush = false)

        val input = java.nio.ByteBuffer.allocate(120).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        proc.queueInput(input)
        val out = proc.output
        assertEquals(3_600 * 12 + 120, out.remaining())
        assertEquals("output must remain aligned to 6-channel frame size", 0, out.remaining() % 12)
    }
}
