package com.lofiq.core.audio.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Clean-room mathematical primitives for LofiQ Equalizer, gain conversion,
 * logarithmic frequency preset adaptation, biquad filter synthesis, headroom
 * estimation, and transparent soft-knee clipping protection.
 */
object DspMath {

    const val DEFAULT_MIN_GAIN_DB = -15f
    const val DEFAULT_MAX_GAIN_DB = 15f
    const val MIN_PREAMP_DB = -12f
    const val MAX_PREAMP_DB = 12f
    const val BASS_BOOST_SHELF_HZ = 85.0
    const val BASS_BOOST_MAX_GAIN_DB = 9.0
    const val EQ_PEAKING_Q = 1.41421356237

    const val LIMITER_KNEE_THRESHOLD = 0.92f
    const val LIMITER_CEILING_HEADROOM = 0.065f // 0.92 + 0.065 * tanh(...) <= 0.985

    /** Normalized Audio EQ Cookbook second-order biquad coefficients (a0 = 1). */
    data class BiquadCoefficients(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double
    ) {
        val isIdentity: Boolean
            get() = abs(b0 - 1.0) < 1e-6 && abs(b1) < 1e-6 && abs(b2) < 1e-6 && abs(a1) < 1e-6 && abs(a2) < 1e-6

        /** Evaluates exact frequency magnitude response in decibels at [freqHz] for [sampleRateHz]. */
        fun magnitudeDbAt(freqHz: Double, sampleRateHz: Double): Double {
            if (isIdentity || freqHz <= 0.0 || sampleRateHz <= 0.0) return 0.0
            val w = 2.0 * PI * freqHz / sampleRateHz
            val cosW = cos(w)
            val sinW = sin(w)
            val cos2W = cos(2.0 * w)
            val sin2W = sin(2.0 * w)

            val numRe = b0 + b1 * cosW + b2 * cos2W
            val numIm = -(b1 * sinW + b2 * sin2W)
            val denRe = 1.0 + a1 * cosW + a2 * cos2W
            val denIm = -(a1 * sinW + a2 * sin2W)

            val numMagSq = numRe * numRe + numIm * numIm
            val denMagSq = denRe * denRe + denIm * denIm
            if (denMagSq <= 1e-18 || numMagSq <= 1e-18) return 0.0
            return 10.0 * log10(numMagSq / denMagSq)
        }

        companion object {
            val IDENTITY = BiquadCoefficients(1.0, 0.0, 0.0, 0.0, 0.0)
        }
    }

    /** Sanitizes a dB gain against NaN/Inf and enforces safe bounds. */
    fun sanitizeGainDb(
        gainDb: Float,
        minDb: Float = DEFAULT_MIN_GAIN_DB,
        maxDb: Float = DEFAULT_MAX_GAIN_DB
    ): Float {
        if (gainDb.isNaN() || gainDb.isInfinite()) return 0f
        val lo = minOf(minDb, maxDb)
        val hi = maxOf(minDb, maxDb)
        return gainDb.coerceIn(lo, hi)
    }

    fun millibelsToDb(millibels: Int): Float = millibels / 100f

    fun dbToMillibels(gainDb: Float): Int =
        (sanitizeGainDb(gainDb) * 100f).roundToInt()

    /** Converts decibels into linear amplitude multiplier: 10^(gainDb / 20). */
    fun dbToLinear(gainDb: Float): Float {
        if (gainDb.isNaN() || gainDb.isInfinite()) return 1f
        val bounded = gainDb.coerceIn(-48f, 36f)
        if (abs(bounded) < 1e-4f) return 1f
        return 10.0.pow(bounded.toDouble() / 20.0).toFloat()
    }

    fun linearToDb(linearGain: Float): Float {
        if (linearGain.isNaN() || linearGain.isInfinite() || linearGain <= 1e-6f) return -120f
        return (20.0 * log10(linearGain.toDouble())).toFloat()
    }

    /**
     * Adapts an Equalizer gain curve from [sourceFreqsHz] onto any target backend's
     * [targetFreqsHz] by piecewise-linear interpolation over log2(frequency), preventing
     * silent truncation when 10-band curves target 5-band hardware or vice versa.
     */
    fun mapGainsByLogFrequency(
        sourceFreqsHz: List<Int>,
        sourceGainsDb: List<Float>,
        targetFreqsHz: List<Int>,
        minDb: Float = DEFAULT_MIN_GAIN_DB,
        maxDb: Float = DEFAULT_MAX_GAIN_DB
    ): List<Float> {
        if (targetFreqsHz.isEmpty()) return emptyList()
        val count = minOf(sourceFreqsHz.size, sourceGainsDb.size)
        if (count == 0) return List(targetFreqsHz.size) { 0f }

        val validPoints = (0 until count)
            .mapNotNull { idx ->
                val f = sourceFreqsHz[idx]
                if (f > 0) f.toDouble() to sanitizeGainDb(sourceGainsDb[idx], minDb, maxDb) else null
            }
            .sortedBy { it.first }
        if (validPoints.isEmpty()) return List(targetFreqsHz.size) { 0f }

        return targetFreqsHz.map { targetHz ->
            if (targetHz <= 0) return@map 0f
            val logTarget = ln(targetHz.toDouble())
            val first = validPoints.first()
            val last = validPoints.last()
            val interpolated = when {
                targetHz <= first.first -> first.second
                targetHz >= last.first -> last.second
                else -> {
                    var result = last.second
                    for (i in 0 until validPoints.size - 1) {
                        val (f0, g0) = validPoints[i]
                        val (f1, g1) = validPoints[i + 1]
                        if (targetHz >= f0 && targetHz <= f1) {
                            val l0 = ln(f0)
                            val l1 = ln(f1)
                            val span = l1 - l0
                            val fraction = if (span > 1e-9) ((logTarget - l0) / span).toFloat() else 0f
                            result = g0 + (g1 - g0) * fraction
                            break
                        }
                    }
                    result
                }
            }
            sanitizeGainDb(interpolated, minDb, maxDb)
        }
    }

    /**
     * Robert Bristow-Johnson Audio EQ Cookbook Peaking EQ Biquad filter.
     * Enforces Nyquist stability limit (fc < 0.45 * fs).
     */
    fun computePeakingBiquad(
        centerFreqHz: Double,
        sampleRateHz: Double,
        gainDb: Float,
        q: Double = EQ_PEAKING_Q
    ): BiquadCoefficients {
        val safeDb = sanitizeGainDb(gainDb, -24f, 24f)
        if (abs(safeDb) < 0.05f || sampleRateHz <= 0.0 || centerFreqHz <= 0.0) {
            return BiquadCoefficients.IDENTITY
        }
        val safeFreq = centerFreqHz.coerceIn(10.0, sampleRateHz * 0.45)
        if (centerFreqHz >= sampleRateHz * 0.47) {
            // Skip near-Nyquist band safely rather than folding phase near fs/2
            return BiquadCoefficients.IDENTITY
        }
        val a = 10.0.pow(safeDb.toDouble() / 40.0)
        val omega = 2.0 * PI * safeFreq / sampleRateHz
        val sinW = sin(omega)
        val cosW = cos(omega)
        val alpha = sinW / (2.0 * q.coerceIn(0.25, 10.0))

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW
        val a2 = 1.0 - alpha / a

        if (abs(a0) < 1e-12) return BiquadCoefficients.IDENTITY
        return BiquadCoefficients(
            b0 = b0 / a0,
            b1 = b1 / a0,
            b2 = b2 / a0,
            a1 = a1 / a0,
            a2 = a2 / a0
        )
    }

    /**
     * Low-shelf filter implementing controlled Bass Boost (~85 Hz) inside the DSP chain.
     */
    fun computeLowShelfBiquad(
        cutoffFreqHz: Double,
        sampleRateHz: Double,
        gainDb: Float,
        slope: Double = 0.70710678118
    ): BiquadCoefficients {
        val safeDb = sanitizeGainDb(gainDb, -15f, 15f)
        if (abs(safeDb) < 0.05f || sampleRateHz <= 0.0 || cutoffFreqHz <= 0.0 || cutoffFreqHz >= sampleRateHz * 0.45) {
            return BiquadCoefficients.IDENTITY
        }
        val a = 10.0.pow(safeDb.toDouble() / 40.0)
        val omega = 2.0 * PI * cutoffFreqHz / sampleRateHz
        val sinW = sin(omega)
        val cosW = cos(omega)
        val beta = sqrt(max(0.0, a)) * sqrt(max(0.0, (a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0))

        val b0 = a * ((a + 1.0) - (a - 1.0) * cosW + beta * sinW)
        val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW)
        val b2 = a * ((a + 1.0) - (a - 1.0) * cosW - beta * sinW)
        val a0 = (a + 1.0) + (a - 1.0) * cosW + beta * sinW
        val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW)
        val a2 = (a + 1.0) + (a - 1.0) * cosW - beta * sinW

        if (abs(a0) < 1e-12) return BiquadCoefficients.IDENTITY
        return BiquadCoefficients(
            b0 = b0 / a0,
            b1 = b1 / a0,
            b2 = b2 / a0,
            a1 = a1 / a0,
            a2 = a2 / a0
        )
    }

    /**
     * Evaluates the true combined magnitude response curve in dB of active EQ bands + Bass Boost
     * at a target visualization frequency (e.g. 20 Hz..20 kHz) at a canonical reference rate.
     */
    fun evaluateResponseMagnitudeDb(
        freqHz: Double,
        sampleRateHz: Double = 48_000.0,
        bandFreqsHz: List<Int>,
        bandGainsDb: List<Float>,
        bassBoostStrength: Float = 0f,
        preampDb: Float = 0f
    ): Float {
        var totalDb = sanitizeGainDb(preampDb, MIN_PREAMP_DB, MAX_PREAMP_DB).toDouble()
        val bassDb = (bassBoostStrength.coerceIn(0f, 1f) * BASS_BOOST_MAX_GAIN_DB).toFloat()
        if (bassDb > 0.05f) {
            totalDb += computeLowShelfBiquad(BASS_BOOST_SHELF_HZ, sampleRateHz, bassDb).magnitudeDbAt(freqHz, sampleRateHz)
        }
        val count = minOf(bandFreqsHz.size, bandGainsDb.size)
        for (i in 0 until count) {
            val g = sanitizeGainDb(bandGainsDb[i])
            if (abs(g) >= 0.05f) {
                totalDb += computePeakingBiquad(bandFreqsHz[i].toDouble(), sampleRateHz, g).magnitudeDbAt(freqHz, sampleRateHz)
            }
        }
        return totalDb.toFloat()
    }

    /**
     * Conservative headroom estimate accounting for single max band boost, adjacent filter
     * overlap summation (~35% of neighboring positive bands), low-shelf bass boost, preamp,
     * and positive ReplayGain. Never claims guaranteed zero clipping across arbitrary waveforms.
     */
    fun computeConservativeHeadroom(
        isEnabled: Boolean,
        bandGainsDb: List<Float>,
        preampDb: Float,
        bassBoostStrength: Float,
        replayGainAppliedDb: Float,
        virtualizerStrength: Float,
        limiterEnabled: Boolean,
        limiterTriggeredRecently: Boolean
    ): HeadroomEstimate {
        val safeRg = sanitizeGainDb(replayGainAppliedDb, -24f, 18f)
        if (!isEnabled) {
            val rgBoost = max(0f, safeRg)
            return HeadroomEstimate(
                replayGainDb = safeRg,
                estimatedPeakBoostDb = rgBoost,
                riskLevel = when {
                    limiterTriggeredRecently || rgBoost >= 6f -> HeadroomRiskLevel.HIGH_PROTECTION_ACTIVE
                    rgBoost >= 2f -> HeadroomRiskLevel.MODERATE
                    else -> HeadroomRiskLevel.LOW
                },
                limiterEnabled = limiterEnabled,
                limiterTriggeredRecently = limiterTriggeredRecently
            )
        }

        val cleanGains = bandGainsDb.map { sanitizeGainDb(it) }
        val maxIdx = cleanGains.indices.maxByOrNull { cleanGains[it] } ?: -1
        val maxBand = if (maxIdx >= 0) max(0f, cleanGains[maxIdx]) else 0f
        var neighborOverlap = 0f
        if (maxIdx >= 0 && maxBand > 0f) {
            val left = if (maxIdx - 1 >= 0) max(0f, cleanGains[maxIdx - 1]) else 0f
            val right = if (maxIdx + 1 < cleanGains.size) max(0f, cleanGains[maxIdx + 1]) else 0f
            neighborOverlap = (left + right) * 0.35f
        }
        val bassDb = bassBoostStrength.coerceIn(0f, 1f) * BASS_BOOST_MAX_GAIN_DB.toFloat()
        val safePreamp = sanitizeGainDb(preampDb, MIN_PREAMP_DB, MAX_PREAMP_DB)
        val virtAllowanceDb = if (virtualizerStrength > 0.05f) virtualizerStrength.coerceIn(0f, 1f) * 1.5f else 0f
        val totalBoost = max(0f, maxBand + neighborOverlap + bassDb + safePreamp + max(0f, safeRg) + virtAllowanceDb)

        val risk = when {
            limiterTriggeredRecently || totalBoost >= 6.0f -> HeadroomRiskLevel.HIGH_PROTECTION_ACTIVE
            totalBoost >= 2.5f -> HeadroomRiskLevel.MODERATE
            else -> HeadroomRiskLevel.LOW
        }
        return HeadroomEstimate(
            maxSingleBandDb = maxBand,
            overlapAllowanceDb = neighborOverlap,
            bassShelfDb = bassDb,
            preampDb = safePreamp,
            replayGainDb = safeRg,
            estimatedPeakBoostDb = totalBoost,
            riskLevel = risk,
            limiterEnabled = limiterEnabled,
            limiterTriggeredRecently = limiterTriggeredRecently
        )
    }

    /**
     * Look-ahead-free soft-knee limiter. Passes signals within [-0.92, +0.92] untouched
     * for 0% distortion under normal headroom, compressing peaks smoothly below 0.986.
     */
    fun softKneeLimitSample(sample: Float): Float {
        if (sample.isNaN() || sample.isInfinite()) return 0f
        val absVal = abs(sample)
        if (absVal <= LIMITER_KNEE_THRESHOLD) return sample
        val excess = (absVal - LIMITER_KNEE_THRESHOLD).toDouble() / LIMITER_CEILING_HEADROOM.toDouble()
        val compressed = LIMITER_KNEE_THRESHOLD + LIMITER_CEILING_HEADROOM * tanh(excess).toFloat()
        val clamped = compressed.coerceAtMost(0.9999f)
        return if (sample >= 0f) clamped else -clamped
    }
}
