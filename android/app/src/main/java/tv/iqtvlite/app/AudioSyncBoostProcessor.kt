package tv.iqtvlite.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

enum class AudioOutputRoute(val id: String) {
    SPEAKER("speaker"),
    BLUETOOTH("bluetooth"),
    HDMI("hdmi");

    fun localizedLabel(lang: AppLang): String = when (this) {
        SPEAKER -> if (lang == AppLang.EN) "Speaker" else "本机扬声器"
        BLUETOOTH -> if (lang == AppLang.EN) "Bluetooth Audio" else "蓝牙音频"
        HDMI -> if (lang == AppLang.EN) "HDMI / ARC" else "HDMI / 功放"
    }

    companion object {
        fun parse(raw: String?): AudioOutputRoute =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: SPEAKER

        fun detect(context: Context): AudioOutputRoute {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return SPEAKER
            val devices = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
            var hasHdmi = false
            for (d in devices) {
                when (d.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    26 /* TYPE_BLE_HEADSET */,
                    27 /* TYPE_BLE_SPEAKER */ -> return BLUETOOTH
                    AudioDeviceInfo.TYPE_HDMI,
                    AudioDeviceInfo.TYPE_HDMI_ARC,
                    29 /* TYPE_HDMI_EARC */ -> hasHdmi = true
                }
            }
            return if (hasHdmi) HDMI else SPEAKER
        }
    }
}

/**
 * 音频源码直通模式（针对 HDMI / eARC 功放或回音壁外部解码设备）。
 */
enum class AudioPassthroughMode(val id: String) {
    AUTO("auto"),
    FORCE("force"),
    OFF("off");

    fun localizedLabel(lang: AppLang): String = when (this) {
        AUTO -> if (lang == AppLang.EN) "Auto" else "自动"
        FORCE -> if (lang == AppLang.EN) "Force Passthrough (HDMI/eARC)" else "强制直通 (HDMI/eARC)"
        OFF -> if (lang == AppLang.EN) "Off (PCM)" else "关闭 (PCM 解码)"
    }

    fun description(lang: AppLang): String = when (this) {
        AUTO -> if (lang == AppLang.EN) {
            "Follow HDMI/eARC receiver capabilities to passthrough or decode to PCM"
        } else {
            "跟随功放/回音壁设备能力自动决定源码直通或解码"
        }
        FORCE -> if (lang == AppLang.EN) {
            "Pass raw AC-3/EAC-3/Atmos/DTS/TrueHD bitstreams to HDMI/eARC; volume boost and delay are bypassed"
        } else {
            "将 AC-3/EAC-3/Atmos/DTS/TrueHD 原始码流直通给 HDMI/eARC 设备；直通时音量增益与延迟不生效"
        }
        OFF -> if (lang == AppLang.EN) {
            "Decode all audio locally to PCM for max compatibility, volume boost, and delay control"
        } else {
            "强制本机解码输出 PCM，适合兼容性排查或需要音量增益与音画延迟时使用"
        }
    }

    companion object {
        fun parse(raw: String?): AudioPassthroughMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * 音频解码器偏好（非直通状态下 PCM 解码优先级）。
 */
enum class AudioDecoderMode(val id: String) {
    AUTO("auto"),
    SOFTWARE("software"),
    HARDWARE("hardware");

    fun localizedLabel(lang: AppLang): String = when (this) {
        AUTO -> if (lang == AppLang.EN) "Auto" else "自动"
        SOFTWARE -> if (lang == AppLang.EN) "Software (FFmpeg)" else "软件解码 (FFmpeg)"
        HARDWARE -> if (lang == AppLang.EN) "System" else "系统解码"
    }

    fun description(lang: AppLang): String = when (this) {
        AUTO -> if (lang == AppLang.EN) {
            "Prefer system decoder and fall back to FFmpeg when unsupported"
        } else {
            "系统解码优先，不支持的格式自动回退 FFmpeg 软解"
        }
        SOFTWARE -> if (lang == AppLang.EN) {
            "Prefer bundled FFmpeg audio decoder for multi-channel or legacy formats"
        } else {
            "优先使用内置 FFmpeg 软解多声道或冷门音频格式"
        }
        HARDWARE -> if (lang == AppLang.EN) {
            "Use system MediaCodec audio decoders only"
        } else {
            "仅使用系统 MediaCodec 音频解码"
        }
    }

    companion object {
        fun parse(raw: String?): AudioDecoderMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * 音频直通与解码路由策略（纯函数，可直接跑 JVM 单元测试）。
 */
object AudioOutputPolicy {
    @androidx.annotation.OptIn(UnstableApi::class)
    fun resolveEffectiveAudioExtensionMode(
        decoderMode: AudioDecoderMode,
        passthroughMode: AudioPassthroughMode,
    ): Int {
        if (passthroughMode == AudioPassthroughMode.FORCE) {
            // 直通模式下绝不使用 EXTENSION_RENDERER_MODE_PREFER，避免 FFmpeg 抢先解成 PCM 阻断源码直通。
            return if (decoderMode == AudioDecoderMode.HARDWARE) {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
            } else {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            }
        }
        return when (decoderMode) {
            AudioDecoderMode.AUTO -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            AudioDecoderMode.SOFTWARE -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            AudioDecoderMode.HARDWARE -> DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
        }
    }

    fun forcedPassthroughEncodings(sdkInt: Int): IntArray = buildList {
        add(C.ENCODING_PCM_16BIT)
        add(C.ENCODING_AC3)
        add(C.ENCODING_E_AC3)
        if (sdkInt >= 21) add(C.ENCODING_DOLBY_TRUEHD)
        if (sdkInt >= 23) {
            add(C.ENCODING_DTS)
            add(C.ENCODING_DTS_HD)
        }
        if (sdkInt >= 28) add(C.ENCODING_E_AC3_JOC)
        if (sdkInt >= 29) add(C.ENCODING_AC4)
    }.toIntArray()
}

/**
 * Pure Kotlin PCM gain + delay arithmetic helpers, directly testable on the JVM.
 */
object AudioPcmMath {
    const val MIN_DELAY_MS = -500
    const val MAX_DELAY_MS = 500
    const val STEP_DELAY_MS = 25
    const val DEFAULT_BOOST_PCT = 100
    const val MAX_BOOST_PCT = 150

    fun clampDelayMs(ms: Int): Int = ms.coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)

    fun clampBoostPct(pct: Int): Int = pct.coerceIn(DEFAULT_BOOST_PCT, MAX_BOOST_PCT)

    fun delayFramesFor(delayMs: Int, sampleRateHz: Int): Int {
        if (delayMs == 0 || sampleRateHz <= 0) return 0
        return (abs(delayMs).toLong() * sampleRateHz.toLong() / 1000L).toInt()
    }

    /**
     * Copies 16-bit signed little-endian PCM from [src] to [dst] while applying integer Q12 gain
     * with saturating clamp so boost up to 150% never wraps/clicks.
     */
    fun applyGainPcm16Le(src: ByteBuffer, dst: ByteBuffer, boostPct: Int) {
        val clamped = clampBoostPct(boostPct)
        if (clamped == 100) {
            dst.put(src)
            return
        }
        val gainQ12 = (clamped * 4096L + 50L) / 100L
        while (src.remaining() >= 2) {
            val lo = src.get().toInt() and 0xFF
            val hi = src.get().toInt()
            val sample = (hi shl 8) or lo
            val prod = sample.toLong() * gainQ12
            val rounded = if (prod >= 0L) (prod + 2048L) shr 12 else -((-prod + 2048L) shr 12)
            val scaled = rounded
                .coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong())
                .toInt()
            dst.put((scaled and 0xFF).toByte())
            dst.put(((scaled ushr 8) and 0xFF).toByte())
        }
        while (src.hasRemaining()) {
            dst.put(src.get())
        }
    }

    fun applyGainPcmFloat(src: ByteBuffer, dst: ByteBuffer, boostPct: Int) {
        val clamped = clampBoostPct(boostPct)
        if (clamped == 100) {
            dst.put(src)
            return
        }
        val factor = clamped / 100f
        while (src.remaining() >= 4) {
            val sample = src.getFloat()
            val scaled = (sample * factor).coerceIn(-1.0f, 1.0f)
            dst.putFloat(scaled)
        }
        while (src.hasRemaining()) {
            dst.put(src.get())
        }
    }
}

/**
 * Lightweight Media3 AudioProcessor providing:
 * 1. Exact bypass (`isActive() == false`) when delay == 0 ms and boost == 100% (0 CPU, 0 allocation);
 * 2. Linear gain boost up to 150% with saturating clamp;
 * 3. Per-route A/V lip-sync offset in [-500ms, +500ms] by padding leading silence (+delay) or dropping initial PCM frames (-delay).
 */
@UnstableApi
class AudioSyncBoostProcessor : BaseAudioProcessor() {
    @Volatile
    private var delayMs: Int = 0

    @Volatile
    private var appliedDelayMs: Int = 0

    @Volatile
    private var boostPct: Int = AudioPcmMath.DEFAULT_BOOST_PCT

    @Volatile
    private var configuredFormat: AudioFormat = AudioFormat.NOT_SET

    /**
     * Signed pending lip-sync adjustment in whole audio frames (always aligned to `bytesPerFrame`):
     * > 0 = frames of silence to pad; < 0 = frames of PCM to drop.
     */
    private val pendingDeltaFrames = AtomicInteger(0)

    @Synchronized
    fun updateConfig(delayMs: Int, boostPct: Int, streamWillFlush: Boolean = false) {
        val nextDelay = AudioPcmMath.clampDelayMs(delayMs)
        val nextBoost = AudioPcmMath.clampBoostPct(boostPct)
        this.delayMs = nextDelay
        this.boostPct = nextBoost
        if (streamWillFlush) {
            appliedDelayMs = 0
            pendingDeltaFrames.set(0)
            return
        }
        val fmt = configuredFormat
        if (fmt != AudioFormat.NOT_SET && fmt.bytesPerFrame > 0) {
            val deltaMs = nextDelay - appliedDelayMs
            if (deltaMs != 0) {
                val maxFrames = maxFramesFor(fmt)
                val deltaFrames = signedFramesFor(deltaMs, fmt)
                pendingDeltaFrames.updateAndGet { cur -> (cur + deltaFrames).coerceIn(-maxFrames, maxFrames) }
                appliedDelayMs = nextDelay
            }
        }
    }

    fun currentDelayMs(): Int = delayMs
    fun currentBoostPct(): Int = boostPct

    override fun isActive(): Boolean {
        return super.isActive() && (delayMs != 0 || appliedDelayMs != 0 || boostPct != AudioPcmMath.DEFAULT_BOOST_PCT)
    }

    @Throws(UnhandledAudioFormatException::class)
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        configuredFormat = inputAudioFormat
        return inputAudioFormat
    }

    @Suppress("OVERRIDE_DEPRECATION")
    @Synchronized
    override fun onFlush() {
        val target = delayMs
        pendingDeltaFrames.set(signedFramesFor(target, configuredFormat))
        appliedDelayMs = target
    }

    @Synchronized
    override fun onReset() {
        configuredFormat = AudioFormat.NOT_SET
        appliedDelayMs = 0
        pendingDeltaFrames.set(0)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val frameBytes = inputAudioFormat.bytesPerFrame.coerceAtLeast(1)
        val curDelta = pendingDeltaFrames.get()
        var pad = 0
        if (curDelta < 0) {
            // Negative delay: advance audio by trimming whole PCM frames (never overshoots past 0).
            val availFrames = remaining / frameBytes
            if (availFrames > 0) {
                var droppedFrames = 0
                while (true) {
                    val prev = pendingDeltaFrames.get()
                    if (prev >= 0) break
                    val dropFrames = minOf(availFrames, -prev)
                    if (pendingDeltaFrames.compareAndSet(prev, prev + dropFrames)) {
                        droppedFrames = dropFrames
                        break
                    }
                }
                if (droppedFrames > 0) {
                    inputBuffer.position(inputBuffer.position() + droppedFrames * frameBytes)
                }
            }
        } else if (curDelta > 0) {
            var claimedFrames = 0
            while (true) {
                val prev = pendingDeltaFrames.get()
                if (prev <= 0) break
                if (pendingDeltaFrames.compareAndSet(prev, 0)) {
                    claimedFrames = prev
                    break
                }
            }
            pad = claimedFrames * frameBytes
        }

        val leftAfterDrop = inputBuffer.remaining()
        if (leftAfterDrop == 0 && pad == 0) return

        val out = replaceOutputBuffer(pad + leftAfterDrop)
        if (pad > 0) {
            // ByteBuffer zero-fill from shared immutable silence chunk (0 heap allocations).
            var remPad = pad
            while (remPad > 0) {
                val chunk = minOf(remPad, SILENCE_CHUNK.size)
                out.put(SILENCE_CHUNK, 0, chunk)
                remPad -= chunk
            }
        }

        if (leftAfterDrop > 0) {
            when (inputAudioFormat.encoding) {
                C.ENCODING_PCM_FLOAT -> AudioPcmMath.applyGainPcmFloat(inputBuffer, out, boostPct)
                else -> AudioPcmMath.applyGainPcm16Le(inputBuffer, out, boostPct)
            }
        }
        out.flip()
    }

    private fun maxFramesFor(fmt: AudioFormat): Int {
        if (fmt == AudioFormat.NOT_SET || fmt.bytesPerFrame <= 0) return 0
        return (MAX_BUFFER_BYTES / fmt.bytesPerFrame).coerceAtLeast(0)
    }

    private fun signedFramesFor(ms: Int, fmt: AudioFormat): Int {
        if (ms == 0 || fmt == AudioFormat.NOT_SET || fmt.bytesPerFrame <= 0) return 0
        val frames = AudioPcmMath.delayFramesFor(ms, fmt.sampleRate).coerceAtMost(maxFramesFor(fmt))
        return if (ms > 0) frames else -frames
    }

    private companion object {
        const val MAX_BUFFER_BYTES = 2 * 1024 * 1024
        val SILENCE_CHUNK = ByteArray(4096)
    }
}
