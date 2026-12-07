package com.lofiq.core.audio.dsp

import com.lofiq.core.audio.pipeline.EffectAttachmentStatus
import kotlinx.serialization.Serializable

/**
 * Processing backend driving LofiQ's Equalizer & acoustic effects.
 * Never run both backends on the same EQ curve simultaneously.
 */
enum class DspBackendMode(val displayName: String) {
    PRECISION_FLOAT_10_BAND("10-Band Float32 DSP"),
    DEVICE_NATIVE_EFFECT("Device Native AudioEffect")
}

/**
 * ReplayGain loudness normalization mode per Track / Album tags.
 */
enum class ReplayGainMode(val displayName: String) {
    OFF("Off"),
    TRACK("Track Gain"),
    ALBUM("Album Gain")
}

/**
 * Conservative headroom / digital clipping risk tier computed from configured filter gains.
 */
enum class HeadroomRiskLevel(val label: String) {
    LOW("Low Risk"),
    MODERATE("Moderate Boost"),
    HIGH_PROTECTION_ACTIVE("High Boost (Limiter Guard)")
}

@Serializable
data class EqProfile(
    val name: String,
    val centerFrequenciesHz: List<Int>,
    val gainsDb: List<Float>,
    val isBuiltIn: Boolean = false
)

@Serializable
data class PersistedDspSettings(
    val isEnabled: Boolean = false,
    val backendMode: String = DspBackendMode.PRECISION_FLOAT_10_BAND.name,
    val selectedPresetName: String = "Flat",
    val bandFrequenciesHz: List<Int> = StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ,
    val bandGainsDb: List<Float> = List(StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ.size) { 0f },
    val preampDb: Float = 0f,
    val bassBoostStrength: Float = 0f,
    val virtualizerStrength: Float = 0f,
    val replayGainMode: String = ReplayGainMode.OFF.name,
    val replayGainPreampDb: Float = 0f,
    val replayGainPreventClipping: Boolean = true,
    val limiterEnabled: Boolean = true,
    val userPresets: List<EqProfile> = emptyList()
)

data class ReplayGainTags(
    val trackGainDb: Float? = null,
    val trackPeakLinear: Float? = null,
    val albumGainDb: Float? = null,
    val albumPeakLinear: Float? = null,
    val sourceLabel: String = "Unavailable",
    val isR128Source: Boolean = false
)

data class ReplayGainEvaluation(
    val appliedGainDb: Float = 0f,
    val mode: ReplayGainMode = ReplayGainMode.OFF,
    val isAvailable: Boolean = false,
    val peakLimited: Boolean = false,
    val usedAlbumFallbackToTrack: Boolean = false,
    val statusLabel: String = "Off"
)

data class HeadroomEstimate(
    val maxSingleBandDb: Float = 0f,
    val overlapAllowanceDb: Float = 0f,
    val bassShelfDb: Float = 0f,
    val preampDb: Float = 0f,
    val replayGainDb: Float = 0f,
    val estimatedPeakBoostDb: Float = 0f,
    val riskLevel: HeadroomRiskLevel = HeadroomRiskLevel.LOW,
    val limiterEnabled: Boolean = true,
    val limiterTriggeredRecently: Boolean = false
) {
    val summaryLabel: String
        get() = when {
            estimatedPeakBoostDb <= 0.5f ->
                "Unity / Cut (${String.format(java.util.Locale.US, "%+.1f", estimatedPeakBoostDb)} dB)"
            limiterTriggeredRecently ->
                "Peak Guard Triggered (Soft Limiter Active)"
            limiterEnabled ->
                "Est. ${String.format(java.util.Locale.US, "%+.1f", estimatedPeakBoostDb)} dB • ${riskLevel.label}"
            else ->
                "Est. ${String.format(java.util.Locale.US, "%+.1f", estimatedPeakBoostDb)} dB • Limiter Off"
        }
}

data class DspRenderConfig(
    val isEqEnabled: Boolean = false,
    val applySoftwareEqAndEffects: Boolean = true,
    val bandFrequenciesHz: IntArray = StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ.toIntArray(),
    val bandGainsDb: FloatArray = FloatArray(10),
    val preampDb: Float = 0f,
    val bassBoostStrength: Float = 0f,
    val virtualizerStrength: Float = 0f,
    val replayGainDb: Float = 0f,
    val limiterEnabled: Boolean = true
) {
    val isEffectivelyBypassed: Boolean
        get() {
            val hasEq = isEqEnabled && applySoftwareEqAndEffects && (
                bandGainsDb.any { kotlin.math.abs(it) > 0.05f } ||
                    kotlin.math.abs(preampDb) > 0.05f ||
                    bassBoostStrength > 0.005f ||
                    virtualizerStrength > 0.005f
                )
            val hasReplayGain = kotlin.math.abs(replayGainDb) > 0.05f
            return !hasEq && !hasReplayGain
        }
}

data class DspTelemetrySnapshot(
    val backendMode: DspBackendMode = DspBackendMode.PRECISION_FLOAT_10_BAND,
    val isEnabled: Boolean = false,
    val selectedPresetName: String = "Flat",
    val activeBandCount: Int = 10,
    val preampDb: Float = 0f,
    val bassBoostPercent: Int = 0,
    val virtualizerPercent: Int = 0,
    val eqAttachmentStatus: EffectAttachmentStatus = EffectAttachmentStatus.DETACHED,
    val bassBoostAttachmentStatus: EffectAttachmentStatus = EffectAttachmentStatus.DETACHED,
    val virtualizerAttachmentStatus: EffectAttachmentStatus = EffectAttachmentStatus.DETACHED,
    val spatialModeLabel: String = "Stereo Widening (M/S)",
    val replayGainEvaluation: ReplayGainEvaluation = ReplayGainEvaluation(),
    val headroomEstimate: HeadroomEstimate = HeadroomEstimate(),
    val activeAudioSessionId: Int = 0,
    val activeSlotName: String = "Slot A",
    val slotProcessingSampleRateHz: Int = -1,
    val slotChannelCount: Int = -1,
    val isDspActivelyTransformingPcm: Boolean = false
)

object StandardEqPresets {
    val CANONICAL_10_BAND_FREQS_HZ: List<Int> = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)

    const val MAX_USER_PRESETS = 20

    val BUILT_IN: List<EqProfile> = listOf(
        EqProfile("Flat", CANONICAL_10_BAND_FREQS_HZ, listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), isBuiltIn = true),
        EqProfile("Bass Boost", CANONICAL_10_BAND_FREQS_HZ, listOf(5.5f, 4.5f, 3.0f, 1.5f, 0f, 0f, 0f, 0f, 0.5f, 1.0f), isBuiltIn = true),
        EqProfile("Deep Bass", CANONICAL_10_BAND_FREQS_HZ, listOf(7.0f, 6.0f, 4.0f, 1.5f, -0.5f, 0f, 0f, 0.5f, 1.0f, 1.0f), isBuiltIn = true),
        EqProfile("Vocal", CANONICAL_10_BAND_FREQS_HZ, listOf(-2.0f, -1.5f, -0.5f, 1.5f, 3.5f, 4.5f, 4.0f, 2.5f, 1.0f, 0f), isBuiltIn = true),
        EqProfile("Rock", CANONICAL_10_BAND_FREQS_HZ, listOf(4.0f, 3.0f, 1.5f, -0.5f, -1.0f, 0.5f, 2.5f, 4.0f, 4.5f, 3.5f), isBuiltIn = true),
        EqProfile("Pop", CANONICAL_10_BAND_FREQS_HZ, listOf(-1.0f, 1.0f, 2.5f, 3.5f, 4.0f, 3.0f, 1.5f, 0.5f, 1.5f, 2.0f), isBuiltIn = true),
        EqProfile("Hip-Hop", CANONICAL_10_BAND_FREQS_HZ, listOf(5.5f, 4.5f, 3.0f, 1.0f, -0.5f, 0f, 1.0f, 2.0f, 3.0f, 2.5f), isBuiltIn = true),
        EqProfile("Classical", CANONICAL_10_BAND_FREQS_HZ, listOf(3.0f, 2.5f, 1.5f, 0.5f, -0.5f, -0.5f, 0f, 1.5f, 3.0f, 3.5f), isBuiltIn = true),
        EqProfile("Jazz", CANONICAL_10_BAND_FREQS_HZ, listOf(2.5f, 2.0f, 1.0f, 1.5f, 2.5f, 3.0f, 2.0f, 1.5f, 2.0f, 2.5f), isBuiltIn = true),
        EqProfile("Acoustic", CANONICAL_10_BAND_FREQS_HZ, listOf(3.0f, 2.0f, 1.0f, 1.0f, 1.5f, 2.0f, 3.0f, 2.5f, 2.0f, 1.5f), isBuiltIn = true),
        EqProfile("Electronic", CANONICAL_10_BAND_FREQS_HZ, listOf(4.5f, 4.0f, 1.5f, 0f, -1.5f, 1.0f, 2.5f, 4.0f, 4.5f, 4.0f), isBuiltIn = true),
        EqProfile("Studio Master", CANONICAL_10_BAND_FREQS_HZ, listOf(0.5f, 0.5f, 0f, 0f, 0f, 0f, 0.5f, 1.0f, 1.0f, 0.5f), isBuiltIn = true),
        EqProfile("Lofi Warmth", CANONICAL_10_BAND_FREQS_HZ, listOf(3.5f, 3.0f, 2.0f, 1.0f, 0f, -1.0f, -2.0f, -3.0f, -4.0f, -5.0f), isBuiltIn = true)
    )
}
