package com.lofiq.core.audio.dsp

import androidx.annotation.VisibleForTesting
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Zero-allocation, sample-rate-aware Media3 [AudioProcessor] providing per-slot Float64-coefficient
 * DSP processing:
 *  - Track-specific ReplayGain + Preamp linear gain (with exponential de-zippering)
 *  - Low-shelf Bass Boost (~85 Hz)
 *  - Up to 10-band Peaking Equalizer (ISO center frequencies)
 *  - Safe M/S Stereo Width widening (strictly gated to 2-channel stereo)
 *  - Soft-knee peak clipping protection limiter
 *
 * When DSP and ReplayGain are bypassed, [queueInput] performs a direct bit-exact copy with
 * zero arithmetic distortion. Each ExoPlayer slot owns its own [LofiQDspAudioProcessor]
 * instance so dual-player crossfades process outgoing and incoming tracks independently.
 */
@UnstableApi
class LofiQDspAudioProcessor(
    val slotName: String
) : BaseAudioProcessor() {

    companion object {
        private const val MAX_CHANNELS = 8
        private const val MAX_EQ_BANDS = 12
        private const val TOTAL_FILTER_STAGES = 1 + MAX_EQ_BANDS // stage 0 = bass low-shelf
    }

    @Volatile
    private var desiredConfig: DspRenderConfig = DspRenderConfig()

    @Volatile
    private var activeConfigSnapshot: DspRenderConfig = DspRenderConfig()

    @Volatile
    private var configuredSampleRateHz: Int = -1

    @Volatile
    private var configuredChannelCount: Int = -1

    @Volatile
    private var lastLimiterTriggeredMs: Long = 0L

    // Audio-thread coefficient & biquad delay state (allocated ONLY on construction/onConfigure)
    private var b0 = DoubleArray(TOTAL_FILTER_STAGES) { 1.0 }
    private var b1 = DoubleArray(TOTAL_FILTER_STAGES)
    private var b2 = DoubleArray(TOTAL_FILTER_STAGES)
    private var a1 = DoubleArray(TOTAL_FILTER_STAGES)
    private var a2 = DoubleArray(TOTAL_FILTER_STAGES)
    private var activeFilterMask = BooleanArray(TOTAL_FILTER_STAGES)
    private var activeStageCount = 0

    // Delay state: [channel * TOTAL_FILTER_STAGES + stage] -> flat Float64 arrays to prevent per-sample allocations
    private var z1 = DoubleArray(MAX_CHANNELS * TOTAL_FILTER_STAGES)
    private var z2 = DoubleArray(MAX_CHANNELS * TOTAL_FILTER_STAGES)

    private var currentLinearGain = 1.0f
    private var targetLinearGain = 1.0f
    private var gainSlewAlpha = 0.01f

    private var currentStereoWidth = 1.0f
    private var targetStereoWidth = 1.0f

    private var frameScratch = FloatArray(MAX_CHANNELS)
    private var lastAppliedConfigRef: DspRenderConfig? = null

    fun updateConfig(config: DspRenderConfig) {
        desiredConfig = config
    }

    fun observedSampleRateHz(): Int = configuredSampleRateHz
    fun observedChannelCount(): Int = configuredChannelCount
    fun isEffectivelyTransformingAudio(): Boolean =
        configuredSampleRateHz > 0 && !desiredConfig.isEffectivelyBypassed

    fun wasLimiterTriggeredRecently(nowMs: Long = System.currentTimeMillis()): Boolean =
        lastLimiterTriggeredMs > 0L && (nowMs - lastLimiterTriggeredMs) <= 4_000L

    @VisibleForTesting
    internal fun resetStateForTest() {
        z1.fill(0.0)
        z2.fill(0.0)
        currentLinearGain = 1.0f
        currentStereoWidth = 1.0f
        lastLimiterTriggeredMs = 0L
        lastAppliedConfigRef = null
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val encoding = inputAudioFormat.encoding
        val supportedEncoding = encoding == C.ENCODING_PCM_16BIT ||
            encoding == C.ENCODING_PCM_FLOAT ||
            encoding == C.ENCODING_PCM_24BIT ||
            encoding == C.ENCODING_PCM_32BIT
        if (!supportedEncoding || inputAudioFormat.sampleRate <= 0 || inputAudioFormat.channelCount !in 1..MAX_CHANNELS) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        configuredSampleRateHz = inputAudioFormat.sampleRate
        configuredChannelCount = inputAudioFormat.channelCount
        gainSlewAlpha = computeSlewAlpha(inputAudioFormat.sampleRate)
        z1.fill(0.0)
        z2.fill(0.0)
        lastAppliedConfigRef = null
        syncCoefficientsIfNeeded(snapGain = true)
        return inputAudioFormat
    }

    override fun onFlush() {
        z1.fill(0.0)
        z2.fill(0.0)
        lastAppliedConfigRef = null
        syncCoefficientsIfNeeded(snapGain = true)
    }

    override fun onReset() {
        configuredSampleRateHz = -1
        configuredChannelCount = -1
        lastLimiterTriggeredMs = 0L
        z1.fill(0.0)
        z2.fill(0.0)
        currentLinearGain = 1.0f
        currentStereoWidth = 1.0f
        lastAppliedConfigRef = null
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        syncCoefficientsIfNeeded(snapGain = false)
        val cfg = activeConfigSnapshot

        val format = inputAudioFormat
        val encoding = format.encoding
        val channels = format.channelCount
        val bytesPerFrame = format.bytesPerFrame
        if (bytesPerFrame <= 0 || channels !in 1..MAX_CHANNELS) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val bypassFilters = cfg.isEffectivelyBypassed &&
            abs(currentLinearGain - 1f) < 1e-4f &&
            abs(currentStereoWidth - 1f) < 1e-4f

        if (bypassFilters) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val frameCount = remaining / bytesPerFrame
        if (frameCount <= 0) return
        val byteCount = frameCount * bytesPerFrame

        val out = replaceOutputBuffer(byteCount)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        out.order(ByteOrder.LITTLE_ENDIAN)

        val applyEffects = cfg.isEqEnabled && cfg.applySoftwareEqAndEffects
        val applyLimiter = cfg.limiterEnabled
        val applyWidth = applyEffects && channels == 2 && (targetStereoWidth > 1.001f || currentStereoWidth > 1.001f)
        val stages = activeStageCount
        var limiterTriggeredInBuffer = false

        var frame = 0
        while (frame < frameCount) {
            // Smooth linear input gain and M/S width to eliminate audible zipper clicks
            currentLinearGain += (targetLinearGain - currentLinearGain) * gainSlewAlpha
            currentStereoWidth += (targetStereoWidth - currentStereoWidth) * gainSlewAlpha
            val gain = currentLinearGain

            // 1. Decode interleaved PCM frame into [-1, 1] float scratch & apply gain + biquads
            var ch = 0
            while (ch < channels) {
                val rawSample = readSampleNormalized(inputBuffer, encoding)
                var sample = if (rawSample.isNaN() || rawSample.isInfinite()) 0.0 else (rawSample * gain).toDouble()

                if (applyEffects) {
                    var s = 0
                    val chOffset = ch * TOTAL_FILTER_STAGES
                    while (s < stages) {
                        if (activeFilterMask[s]) {
                            val idx = chOffset + s
                            val nextY = b0[s] * sample + z1[idx]
                            val newZ1 = b1[s] * sample - a1[s] * nextY + z2[idx]
                            val newZ2 = b2[s] * sample - a2[s] * nextY
                            // Anti-denormal flush-to-zero threshold
                            z1[idx] = if (abs(newZ1) < 1e-18) 0.0 else newZ1
                            z2[idx] = if (abs(newZ2) < 1e-18) 0.0 else newZ2
                            sample = nextY
                        }
                        s++
                    }
                }

                frameScratch[ch] = sample.toFloat()
                ch++
            }

            // 2. Apply Mid-Side (M/S) stereo widening strictly on 2-channel stereo streams
            if (applyWidth) {
                val l = frameScratch[0]
                val r = frameScratch[1]
                val mid = 0.5f * (l + r)
                val side = 0.5f * (l - r) * currentStereoWidth
                frameScratch[0] = mid + side
                frameScratch[1] = mid - side
            }

            // 3. Soft-knee clipping protection limiter & write back in original PCM encoding
            ch = 0
            while (ch < channels) {
                val s = frameScratch[ch]
                val outSample = if (applyLimiter) {
                    if (abs(s) > DspMath.LIMITER_KNEE_THRESHOLD) {
                        limiterTriggeredInBuffer = true
                    }
                    DspMath.softKneeLimitSample(s)
                } else {
                    if (s.isNaN() || s.isInfinite()) 0f else s
                }
                writeSampleNormalized(out, outSample, encoding)
                ch++
            }

            frame++
        }

        if (limiterTriggeredInBuffer) {
            lastLimiterTriggeredMs = System.currentTimeMillis()
        }
        out.flip()
    }

    private fun syncCoefficientsIfNeeded(snapGain: Boolean) {
        val cfg = desiredConfig
        if (cfg === lastAppliedConfigRef) return
        lastAppliedConfigRef = cfg
        activeConfigSnapshot = cfg

        val sr = inputAudioFormat.sampleRate.takeIf { it > 0 }?.toDouble() ?: 48_000.0
        val applyEqAndEffects = cfg.isEqEnabled && cfg.applySoftwareEqAndEffects
        val combinedGainDb = cfg.replayGainDb + (if (applyEqAndEffects) cfg.preampDb else 0f)
        targetLinearGain = DspMath.dbToLinear(combinedGainDb)
        targetStereoWidth = if (applyEqAndEffects) 1.0f + cfg.virtualizerStrength.coerceIn(0f, 1f) * 0.65f else 1.0f

        if (snapGain) {
            currentLinearGain = targetLinearGain
            currentStereoWidth = targetStereoWidth
        }

        // Stage 0: Low-shelf Bass Boost
        val bassDb = if (applyEqAndEffects) {
            (cfg.bassBoostStrength.coerceIn(0f, 1f) * DspMath.BASS_BOOST_MAX_GAIN_DB).toFloat()
        } else 0f
        setStageCoefficients(0, DspMath.computeLowShelfBiquad(DspMath.BASS_BOOST_SHELF_HZ, sr, bassDb))

        // Stages 1..N: Peaking EQ filters
        val eqCount = minOf(cfg.bandFrequenciesHz.size, cfg.bandGainsDb.size, MAX_EQ_BANDS)
        for (i in 0 until eqCount) {
            val bandGain = if (applyEqAndEffects) cfg.bandGainsDb[i] else 0f
            val coeffs = DspMath.computePeakingBiquad(cfg.bandFrequenciesHz[i].toDouble(), sr, bandGain)
            setStageCoefficients(1 + i, coeffs)
        }
        for (s in (1 + eqCount) until TOTAL_FILTER_STAGES) {
            activeFilterMask[s] = false
        }
        activeStageCount = 1 + eqCount
    }

    private fun setStageCoefficients(stage: Int, coeffs: DspMath.BiquadCoefficients) {
        if (coeffs.isIdentity) {
            activeFilterMask[stage] = false
            b0[stage] = 1.0
            b1[stage] = 0.0
            b2[stage] = 0.0
            a1[stage] = 0.0
            a2[stage] = 0.0
        } else {
            activeFilterMask[stage] = true
            b0[stage] = coeffs.b0
            b1[stage] = coeffs.b1
            b2[stage] = coeffs.b2
            a1[stage] = coeffs.a1
            a2[stage] = coeffs.a2
        }
    }

    private fun computeSlewAlpha(sampleRateHz: Int): Float {
        // Exponential smoothing with ~12ms time constant
        val samples = (sampleRateHz * 0.012f).coerceAtLeast(16f)
        return (1f / samples).coerceIn(0.0005f, 0.25f)
    }

    private fun readSampleNormalized(buf: ByteBuffer, encoding: Int): Float = when (encoding) {
        C.ENCODING_PCM_16BIT -> buf.getShort().toFloat() / 32768f
        C.ENCODING_PCM_FLOAT -> buf.getFloat()
        C.ENCODING_PCM_24BIT -> {
            val b0 = buf.get().toInt() and 0xFF
            val b1 = buf.get().toInt() and 0xFF
            val b2 = buf.get().toInt() // sign byte
            val intVal = (b2 shl 16) or (b1 shl 8) or b0
            intVal.toFloat() / 8388608f
        }
        C.ENCODING_PCM_32BIT -> {
            val intVal = buf.getInt()
            (intVal.toDouble() / 2147483648.0).toFloat()
        }
        else -> 0f
    }

    private fun writeSampleNormalized(buf: ByteBuffer, sample: Float, encoding: Int) {
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                val clamped = sample.coerceIn(-1.0f, 0.9999695f)
                val pcm16 = (clamped * 32767f).toInt().coerceIn(-32768, 32767)
                buf.putShort(pcm16.toShort())
            }
            C.ENCODING_PCM_FLOAT -> buf.putFloat(sample)
            C.ENCODING_PCM_24BIT -> {
                val clamped = sample.coerceIn(-1.0f, 0.9999998f)
                val pcm24 = (clamped * 8388607f).toInt().coerceIn(-8388608, 8388607)
                buf.put((pcm24 and 0xFF).toByte())
                buf.put(((pcm24 shr 8) and 0xFF).toByte())
                buf.put(((pcm24 shr 16) and 0xFF).toByte())
            }
            C.ENCODING_PCM_32BIT -> {
                val clamped = sample.coerceIn(-1.0f, 1.0f)
                val pcm32 = (clamped.toDouble() * 2147483647.0).toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                buf.putInt(pcm32)
            }
        }
    }
}
