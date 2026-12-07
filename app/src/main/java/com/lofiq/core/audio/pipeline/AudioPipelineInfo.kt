package com.lofiq.core.audio.pipeline

import androidx.compose.runtime.Immutable
import java.util.Locale

internal fun formatKhzCompact(sampleRateHz: Int): String {
    if (sampleRateHz <= 0) return "—"
    return if (sampleRateHz % 1000 == 0) {
        "${sampleRateHz / 1000} kHz"
    } else {
        String.format(Locale.US, "%.1f kHz", sampleRateHz / 1000f)
    }
}

/**
 * Distinguishes direct runtime observations from metadata, device capabilities, estimates, and unavailable values.
 */
enum class TelemetrySource {
    OBSERVED,
    PROVIDER_METADATA,
    DEVICE_CAPABILITY,
    DERIVED,
    ESTIMATED,
    UNAVAILABLE,
    UNSUPPORTED
}

/**
 * Runtime attachment status of an Android audio effect instance.
 */
enum class EffectAttachmentStatus {
    DETACHED,
    ATTACHED,
    UNSUPPORTED,
    FAILED
}

/**
 * Verified stage 1: Source stream and container metadata.
 */
@Immutable
data class TrackInfoStage(
    val sourceProvider: String = "Unknown",
    val qualityBadge: String = "Unknown",
    val qualityBadgeSource: TelemetrySource = TelemetrySource.UNAVAILABLE,
    val codec: String = "—",
    val codecProfile: String = "—",
    val container: String = "—",
    val bitrateBps: Int = -1,
    val averageBitrateBps: Int = -1,
    val peakBitrateBps: Int = -1,
    val isBitrateEstimated: Boolean = false,
    val sampleRateHz: Int = -1,
    val channelCount: Int = -1,
    val bitDepth: String = "—",
    val pcmDataRateBps: Int = -1,
    val isLossless: Boolean? = null,
    val requestedStreamQuality: String = "—",
    val recordingDurationMs: Long = -1L,
    val sourceOrigin: TelemetrySource = TelemetrySource.UNAVAILABLE
) {
    val shortSourceName: String
        get() = when {
            sourceProvider.contains("YouTube", ignoreCase = true) -> "YouTube"
            sourceProvider.contains("JioSaavn", ignoreCase = true) -> "JioSaavn"
            sourceProvider.contains("Direct", ignoreCase = true) || sourceProvider.contains("Pulse", ignoreCase = true) -> "Direct HTTP"
            sourceProvider.contains("Local", ignoreCase = true) || sourceProvider.contains("Downloaded", ignoreCase = true) -> "Local"
            sourceProvider.isBlank() || sourceProvider == "Unknown" || sourceProvider == "Unknown Provider" -> "—"
            else -> sourceProvider
        }

    val formattedBitrate: String
        get() {
            val activeBps = when {
                bitrateBps > 0 -> bitrateBps
                averageBitrateBps > 0 -> averageBitrateBps
                else -> -1
            }
            return when {
                activeBps > 0 && isBitrateEstimated -> "~${activeBps / 1000} kbps (Est.)"
                activeBps > 0 -> "${activeBps / 1000} kbps"
                peakBitrateBps > 0 -> "Peak ${peakBitrateBps / 1000} kbps"
                else -> "Unknown"
            }
        }

    val formattedBitrateOrDash: String
        get() {
            val activeBps = when {
                bitrateBps > 0 -> bitrateBps
                averageBitrateBps > 0 -> averageBitrateBps
                else -> -1
            }
            return when {
                activeBps > 0 && isBitrateEstimated -> "~${activeBps / 1000} kbps (Est.)"
                activeBps > 0 -> "${activeBps / 1000} kbps"
                peakBitrateBps > 0 -> "Peak ${peakBitrateBps / 1000} kbps"
                else -> "—"
            }
        }

    val formattedSampleRate: String
        get() = when {
            sampleRateHz > 0 -> String.format(Locale.US, "%.1f kHz", sampleRateHz / 1000f)
            else -> "—"
        }

    val compactSampleRate: String
        get() = formatKhzCompact(sampleRateHz)

    val formattedPcmDataRate: String
        get() = if (pcmDataRateBps > 0) "${pcmDataRateBps / 1000} kbps" else "—"

    val formattedChannels: String
        get() = when (channelCount) {
            1 -> "Mono (1.0)"
            2 -> "Stereo (2.0)"
            6 -> "Surround (5.1)"
            8 -> "Surround (7.1)"
            else -> if (channelCount > 0) "$channelCount ch" else "—"
        }

    val compactChannels: String
        get() = when (channelCount) {
            1 -> "Mono"
            2 -> "Stereo"
            6 -> "5.1 Surround"
            8 -> "7.1 Surround"
            else -> if (channelCount > 0) "$channelCount ch" else "—"
        }

    val compressionType: String
        get() = when (isLossless) {
            true -> "Lossless"
            false -> "Lossy"
            null -> "Unknown"
        }
}

/**
 * Verified stage 2: MediaCodec audio decoder characteristics.
 */
@Immutable
data class DecoderStage(
    val decoderName: String = "—",
    val decoderType: String = "Unknown",
    val inputMime: String = "—",
    val outputPcmEncoding: String = "Unknown",
    val outputSampleRateHz: Int = -1,
    val outputChannels: Int = -1,
    val initializationDurationMs: Long = -1L,
    val rendererState: String = "Idle",
    val isHardwareAccelerated: Boolean? = null,
    val isVendorCodec: Boolean? = null,
    val sourceOrigin: TelemetrySource = TelemetrySource.UNAVAILABLE
) {
    val shortPcmFormat: String
        get() = when {
            outputPcmEncoding.contains("Float", ignoreCase = true) -> "Float32 PCM"
            outputPcmEncoding.contains("24", ignoreCase = true) -> "24-bit PCM"
            outputPcmEncoding.contains("32", ignoreCase = true) -> "32-bit PCM"
            outputPcmEncoding.contains("16", ignoreCase = true) -> "16-bit PCM"
            outputPcmEncoding.contains("8", ignoreCase = true) -> "8-bit PCM"
            outputPcmEncoding.isBlank() || outputPcmEncoding == "—" || outputPcmEncoding == "Unknown" -> "Unknown"
            else -> outputPcmEncoding
        }

    val formattedSampleRate: String
        get() = when {
            outputSampleRateHz > 0 -> String.format(Locale.US, "%.1f kHz", outputSampleRateHz / 1000f)
            else -> "—"
        }

    val compactSampleRate: String
        get() = formatKhzCompact(outputSampleRateHz)

    val formattedChannels: String
        get() = when (outputChannels) {
            1 -> "Mono (1.0)"
            2 -> "Stereo (2.0)"
            else -> if (outputChannels > 0) "$outputChannels ch" else "—"
        }

    val formattedInitDuration: String
        get() = if (initializationDurationMs >= 0L) "${initializationDurationMs} ms" else "—"
}

/**
 * Verified stage 3: Audio resampling / rate conversion status.
 */
@Immutable
data class ResamplerStage(
    val inputSampleRateHz: Int = -1,
    val outputSampleRateHz: Int = -1,
    val isResamplingRequired: Boolean = false,
    val appResamplingActive: Boolean = false,
    val statusText: String = "Unknown",
    val implementationDetails: String = "Unavailable",
    val channelConversionStatus: String = "Unknown",
    val cutoffFrequency: String = "—"
) {
    val formattedConversion: String
        get() = when {
            inputSampleRateHz > 0 && outputSampleRateHz > 0 && inputSampleRateHz != outputSampleRateHz ->
                String.format(Locale.US, "%.1f kHz → %.1f kHz", inputSampleRateHz / 1000f, outputSampleRateHz / 1000f)
            inputSampleRateHz > 0 && outputSampleRateHz > 0 ->
                String.format(Locale.US, "Rate Matched (%.1f kHz)", outputSampleRateHz / 1000f)
            inputSampleRateHz > 0 ->
                String.format(Locale.US, "%.1f kHz → Unknown", inputSampleRateHz / 1000f)
            else -> "—"
        }

    val formattedIoRate: String
        get() = when {
            inputSampleRateHz > 0 && outputSampleRateHz > 0 ->
                "${formatKhzCompact(inputSampleRateHz)} → ${formatKhzCompact(outputSampleRateHz)}"
            inputSampleRateHz > 0 -> "${formatKhzCompact(inputSampleRateHz)} → Unknown"
            else -> "—"
        }

    val resamplerType: String
        get() = when {
            appResamplingActive -> "App Time-Stretch + System Mixer"
            inputSampleRateHz <= 0 || outputSampleRateHz <= 0 -> "Unknown (System Unverified)"
            isResamplingRequired -> "Android AudioFlinger Resampler"
            else -> "None (Rate Matched; System Mixer)"
        }

    val qualityMode: String
        get() = when {
            appResamplingActive -> "Speed/Pitch Processing"
            inputSampleRateHz <= 0 || outputSampleRateHz <= 0 -> "Unknown"
            isResamplingRequired -> "System Resampling"
            else -> "System Mixer Pass"
        }
}

/**
 * Verified stage 4: DSP and audio effects processing.
 */
@Immutable
data class DspStage(
    val isEqEnabled: Boolean = false,
    val activePresetName: String? = null,
    val bassBoostPercent: Int = 0,
    val virtualizerPercent: Int = 0,
    val playbackSpeed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val crossfadeActive: Boolean = false,
    val volumeScale: Float = 1.0f,
    val audioSessionId: Int = 0,
    val eqAttachmentStatus: EffectAttachmentStatus = EffectAttachmentStatus.DETACHED,
    val bassBoostAttachmentStatus: EffectAttachmentStatus = EffectAttachmentStatus.DETACHED,
    val virtualizerAttachmentStatus: EffectAttachmentStatus = EffectAttachmentStatus.DETACHED,
    val eqBandCount: Int = 0,
    val activeEffectsSummary: String = "Bypassed / Flat",
    val pcmFormat: String = "Unknown",
    val sampleRateHz: Int = -1,
    val gainDisplay: String = "—",
    val measuredGainDisplay: String = "—",
    val audioBufferInfo: String = "—",
    val outputApi: String = "Android AudioTrack",
    val bitExactStatus: String = "Unable to Verify",
    val backendLabel: String = "10-Band Float32 DSP",
    val preampDisplay: String = "0.0 dB (Unity)",
    val replayGainDisplay: String = "Off",
    val headroomProtectionDisplay: String = "Low Risk • Limiter Ready",
    val spatialModeLabel: String = "Stereo Widening (M/S)",
    val isReplayGainActive: Boolean = false
) {
    val hasActiveEffects: Boolean
        get() = (isEqEnabled && eqAttachmentStatus == EffectAttachmentStatus.ATTACHED) ||
            (isEqEnabled && bassBoostPercent > 0 && bassBoostAttachmentStatus == EffectAttachmentStatus.ATTACHED) ||
            (isEqEnabled && virtualizerPercent > 0 && virtualizerAttachmentStatus == EffectAttachmentStatus.ATTACHED) ||
            isReplayGainActive ||
            playbackSpeed != 1.0f ||
            pitch != 1.0f ||
            crossfadeActive

    val compactSampleRate: String
        get() = formatKhzCompact(sampleRateHz)

    val eqPresetDisplay: String
        get() {
            val presetLabel = activePresetName?.takeIf { it.isNotBlank() } ?: "Custom"
            val bandsTag = if (eqBandCount > 0) " • ${eqBandCount}B" else ""
            return when {
                !isEqEnabled -> "Disabled (Flat)"
                eqAttachmentStatus == EffectAttachmentStatus.ATTACHED -> "$presetLabel$bandsTag (Attached)"
                eqAttachmentStatus == EffectAttachmentStatus.FAILED -> "$presetLabel (Attach Failed)"
                eqAttachmentStatus == EffectAttachmentStatus.UNSUPPORTED -> "$presetLabel (Unsupported)"
                else -> "$presetLabel (Pending Session)"
            }
        }

    val bassBoostDisplay: String
        get() = when {
            !isEqEnabled || bassBoostPercent <= 0 -> "Off"
            bassBoostAttachmentStatus == EffectAttachmentStatus.ATTACHED -> "${bassBoostPercent}% (Attached)"
            bassBoostAttachmentStatus == EffectAttachmentStatus.UNSUPPORTED -> "Unsupported"
            bassBoostAttachmentStatus == EffectAttachmentStatus.FAILED -> "Attach Failed"
            else -> "${bassBoostPercent}% (Pending)"
        }

    val stereoExpandDisplay: String
        get() = when {
            !isEqEnabled || virtualizerPercent <= 0 -> "Off"
            virtualizerAttachmentStatus == EffectAttachmentStatus.ATTACHED -> "${virtualizerPercent}% ($spatialModeLabel)"
            virtualizerAttachmentStatus == EffectAttachmentStatus.UNSUPPORTED ->
                if (spatialModeLabel.contains("Mono", ignoreCase = true) || spatialModeLabel.contains("Multichannel", ignoreCase = true)) {
                    spatialModeLabel
                } else {
                    "Unsupported"
                }
            virtualizerAttachmentStatus == EffectAttachmentStatus.FAILED -> "Attach Failed"
            else -> "${virtualizerPercent}% (Pending)"
        }
}

/**
 * Verified stage 5: Hardware audio routing and output sinks.
 */
@Immutable
data class OutputStage(
    val routeType: String = "Unknown",
    val deviceName: String = "Unknown Output",
    val isBluetooth: Boolean = false,
    val isBluetoothLeAudio: Boolean = false,
    val isHeadphones: Boolean = false,
    val isUsbAudio: Boolean = false,
    val sampleRateHz: Int = -1,
    val channelConfig: String = "Unknown",
    val isOffloadActive: Boolean = false,
    val isOffloadSupported: Boolean? = null,
    val offloadStatus: String = "Unknown",
    val hardwareEncoding: String = "Unknown",
    val transportLabel: String = "Unknown",
    val directSupportLabel: String = "Unknown",
    val preferredRouteStatus: String = "System Default",
    val bluetoothCodecName: String = "Not Applicable",
    val bluetoothCodecDetails: String = "—",
    val deviceCapabilitiesSummary: String = "—"
) {
    val formattedSampleRate: String
        get() = when {
            sampleRateHz > 0 -> String.format(Locale.US, "%.1f kHz", sampleRateHz / 1000f)
            else -> "Unknown"
        }

    val compactSampleRate: String
        get() = if (sampleRateHz > 0) formatKhzCompact(sampleRateHz) else "Unknown"

    val audioTrackSummary: String
        get() {
            val enc = hardwareEncoding.takeIf { it.isNotBlank() && it != "—" && it != "Unknown" }
            val rate = compactSampleRate.takeIf { it != "Unknown" && it != "—" }
            return when {
                enc != null && rate != null -> "$enc • $rate"
                enc != null -> enc
                rate != null -> "$rate • AudioTrack"
                else -> "Unknown"
            }
        }
}

/**
 * Complete real-time snapshot of LofiQ's live audio signal pipeline.
 */
@Immutable
data class AudioPipelineInfo(
    val activeSlotName: String = "Slot A",
    val trackId: String = "",
    val trackTitle: String = "No Track Loaded",
    val trackArtist: String = "",
    val isLiveActive: Boolean = false,
    val trackInfo: TrackInfoStage = TrackInfoStage(),
    val decoder: DecoderStage = DecoderStage(),
    val resampler: ResamplerStage = ResamplerStage(),
    val dsp: DspStage = DspStage(),
    val output: OutputStage = OutputStage(),
    val lastUpdatedTimestamp: Long = System.currentTimeMillis()
) {
    val outputEntrySummary: String
        get() {
            val codecOrPcm = trackInfo.codec.takeIf { it != "—" && it != "Unknown Codec" }
                ?: decoder.shortPcmFormat.takeIf { it != "—" && it != "Unknown" }
            val rate = resampler.outputSampleRateHz.takeIf { it > 0 }?.let { formatKhzCompact(it) }
                ?: trackInfo.compactSampleRate.takeIf { it != "—" }
                ?: output.compactSampleRate.takeIf { it != "Unknown" && it != "—" }
            return when {
                output.isBluetooth && output.bluetoothCodecName !in setOf("Not Applicable", "Unknown", "Unavailable") && rate != null ->
                    "${output.bluetoothCodecName} • $rate"
                codecOrPcm != null && rate != null -> "$codecOrPcm • $rate"
                codecOrPcm != null -> codecOrPcm
                rate != null -> rate
                else -> "Audio Pipeline"
            }
        }
}
