package com.lofiq.playback.engine

import android.Manifest
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.lofiq.core.audio.pipeline.*
import com.lofiq.core.common.AudioOutputDevice
import com.lofiq.core.common.AudioOutputRouteType
import com.lofiq.core.common.AudioRoutingManager
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.feature.equalizer.AudioEffectsController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Authoritative, event-driven coordinator for LofiQ's live Audio Pipeline telemetry.
 *
 * Design guarantees:
 * 1. Eager lifecycle binding to active ExoPlayer slots before initial playback preparation.
 * 2. Strict active-player isolation across dual-player crossfade and gapless handovers.
 * 3. Truthful reporting: distinguishes observed runtime values, provider metadata, device capabilities,
 *    and unknown/unavailable platform states without fabricating bitrates, bit depths, decoders, offload,
 *    or lossless claims.
 * 4. Event-driven only: zero polling loops and zero audio-thread interference.
 */
@OptIn(UnstableApi::class)
@Singleton
class AudioPipelineMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playbackEngine: PlaybackEngine,
    private val audioRoutingManager: AudioRoutingManager,
    private val audioEffectsController: AudioEffectsController,
    private val dispatchers: DispatcherProvider
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _pipelineInfo = MutableStateFlow(AudioPipelineInfo())
    val pipelineInfo: StateFlow<AudioPipelineInfo> = _pipelineInfo.asStateFlow()

    @Volatile
    private var currentObservedPlayer: ExoPlayer? = null

    @Volatile
    private var lastObservedSongId: String = ""

    // Last known AudioFormat from active observed player for offload/capability evaluation
    @Volatile
    private var lastObservedFormat: Format? = null

    // Per-player decoder cache so Media3 decoder reuse across track transitions retains decoder identity cleanly
    private val decoderCache = mutableMapOf<ExoPlayer, DecoderStage>()

    // Optional OS-reported Bluetooth codec capabilities / negotiated status snapshot
    @Volatile
    private var lastBluetoothSupportedCodecsSummary: String? = null

    @Volatile
    private var lastDeliveredBluetoothCodecStatus: BluetoothCodecStatus? = null

    @Volatile
    private var a2dpQueryInFlight = false

    private val playerListener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            val player = currentObservedPlayer ?: return
            handleTracksChanged(player, tracks)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            updateDspStage()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _pipelineInfo.update { it.copy(isLiveActive = isPlaying) }
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            val player = currentObservedPlayer ?: return
            handleDecoderInitialized(
                player = player,
                decoderName = decoderName,
                initDurationMs = initializationDurationMs
            )
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?
        ) {
            val player = currentObservedPlayer ?: return
            handleAudioFormatChanged(player, format)
        }

        override fun onAudioDecoderReleased(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String
        ) {
            val player = currentObservedPlayer ?: return
            handleDecoderReleased(player, decoderName)
        }

        override fun onAudioDisabled(
            eventTime: AnalyticsListener.EventTime,
            decoderCounters: DecoderCounters
        ) {
            val player = currentObservedPlayer ?: return
            handleAudioDisabled(player)
        }

        override fun onAudioSessionIdChanged(
            eventTime: AnalyticsListener.EventTime,
            audioSessionId: Int
        ) {
            val player = currentObservedPlayer ?: return
            if (player === currentObservedPlayer) {
                updateDspStage()
            }
        }

        override fun onAudioSinkError(
            eventTime: AnalyticsListener.EventTime,
            audioSinkError: Exception
        ) {
            val player = currentObservedPlayer ?: return
            if (player === currentObservedPlayer) {
                _pipelineInfo.update { current ->
                    current.copy(
                        decoder = current.decoder.copy(rendererState = "Audio Sink Error"),
                        lastUpdatedTimestamp = System.currentTimeMillis()
                    )
                }
            }
        }
    }

    init {
        observeActivePlayerFlow()
        observePlaybackState()
        observeAudioRouting()
        observeDspTelemetry()
    }

    private fun observeDspTelemetry() {
        scope.launch {
            runCatching {
                audioEffectsController.dspTelemetrySnapshot.collect {
                    updateDspStage()
                }
            }
        }
    }

    private fun observeActivePlayerFlow() {
        scope.launch {
            playbackEngine.activePlayerFlow.collect { newActivePlayer ->
                rebindToPlayer(newActivePlayer)
            }
        }
    }

    private fun observePlaybackState() {
        scope.launch {
            playbackEngine.playerState
                .distinctUntilChanged { old, new ->
                    old.currentSong?.id == new.currentSong?.id &&
                        old.activeProviderId == new.activeProviderId &&
                        old.isPlaying == new.isPlaying &&
                        old.isCrossfading == new.isCrossfading &&
                        old.activeAudioSessionId == new.activeAudioSessionId
                }
                .collect { state ->
                    val song = state.currentSong
                    if (song != null) {
                        val isNewTrack = song.id != lastObservedSongId
                        if (isNewTrack) {
                            lastObservedSongId = song.id
                            lastObservedFormat = null
                        }

                        val activeProvider = (state.activeProviderId ?: song.providerId).lowercase()
                        val isOffline = activeProvider.contains("local") ||
                            activeProvider.contains("download") ||
                            activeProvider.contains("offline") ||
                            song.id.startsWith("local_") ||
                            song.id.startsWith("content://") ||
                            song.id.startsWith("file://")

                        val providerName = when {
                            isOffline -> "Local On-Device Audio"
                            activeProvider.contains("saavn") || song.id.startsWith("saavn_") || song.id.startsWith("jio_") -> "JioSaavn Official Stream"
                            activeProvider.contains("direct_http") || activeProvider.contains("piped") -> "Direct HTTP Stream"
                            activeProvider.contains("youtube") || song.id.startsWith("yt_") -> "YouTube Music Stream"
                            else -> "Unknown Stream Source"
                        }

                        val telemetryHint = runCatching {
                            playbackEngine.getStreamTelemetryHint(song.id)
                        }.getOrNull()

                        val currentPlayerFormat = runCatching { currentObservedPlayer?.audioFormat }.getOrNull()

                        _pipelineInfo.update { current ->
                            val preservedTrack = if (isNewTrack) {
                                val fallbackBitrateBps = telemetryHint?.deliveredBitrateKbps?.takeIf { it > 0 }?.times(1000) ?: -1
                                val fallbackSampleRate = telemetryHint?.sampleRateHz?.takeIf { it > 0 } ?: -1
                                TrackInfoStage(
                                    sourceProvider = providerName,
                                    requestedStreamQuality = telemetryHint?.requestedQuality ?: "—",
                                    bitrateBps = if (fallbackBitrateBps > 0 && !(telemetryHint?.isBitrateEstimated ?: false)) fallbackBitrateBps else -1,
                                    averageBitrateBps = if (fallbackBitrateBps > 0 && (telemetryHint?.isBitrateEstimated ?: false)) fallbackBitrateBps else -1,
                                    isBitrateEstimated = fallbackBitrateBps > 0 && (telemetryHint?.isBitrateEstimated ?: false),
                                    sampleRateHz = fallbackSampleRate,
                                    recordingDurationMs = song.durationMs.takeIf { it > 0L } ?: -1L,
                                    sourceOrigin = if (fallbackBitrateBps > 0) TelemetrySource.PROVIDER_METADATA else TelemetrySource.UNAVAILABLE
                                )
                            } else {
                                current.trackInfo.copy(
                                    sourceProvider = providerName,
                                    requestedStreamQuality = telemetryHint?.requestedQuality ?: current.trackInfo.requestedStreamQuality,
                                    recordingDurationMs = song.durationMs.takeIf { it > 0L } ?: current.trackInfo.recordingDurationMs
                                )
                            }

                            val classified = classifyQualityBadge(
                                codec = preservedTrack.codec,
                                isLossless = preservedTrack.isLossless,
                                sampleRateHz = preservedTrack.sampleRateHz,
                                bitrateBps = maxOf(preservedTrack.bitrateBps, preservedTrack.averageBitrateBps),
                                bitDepth = preservedTrack.bitDepth,
                                isOffline = isOffline
                            )

                            val resetResampler = if (isNewTrack) {
                                ResamplerStage(outputSampleRateHz = resolveNativeSampleRateHz())
                            } else {
                                current.resampler
                            }

                            val cachedDecoder = currentObservedPlayer?.let { decoderCache[it] }
                            val updatedDecoder = if (isNewTrack) {
                                cachedDecoder?.copy(
                                    inputMime = "—",
                                    outputPcmEncoding = "Unknown",
                                    outputSampleRateHz = -1,
                                    outputChannels = -1
                                ) ?: DecoderStage()
                            } else {
                                current.decoder
                            }

                            current.copy(
                                activeSlotName = if (runCatching { playbackEngine.isSlotAActiveNow() }.getOrDefault(true)) "Slot A" else "Slot B",
                                trackId = song.id,
                                trackTitle = song.title,
                                trackArtist = song.artist,
                                isLiveActive = state.isPlaying,
                                trackInfo = preservedTrack.copy(
                                    qualityBadge = classified.first,
                                    qualityBadgeSource = classified.second
                                ),
                                decoder = updatedDecoder,
                                resampler = resetResampler,
                                lastUpdatedTimestamp = System.currentTimeMillis()
                            )
                        }

                        if (currentPlayerFormat != null) {
                            applyAudioFormat(currentPlayerFormat)
                        }
                    } else {
                        lastObservedSongId = ""
                        lastObservedFormat = null
                        _pipelineInfo.update {
                            AudioPipelineInfo(
                                activeSlotName = if (runCatching { playbackEngine.isSlotAActiveNow() }.getOrDefault(true)) "Slot A" else "Slot B",
                                output = it.output
                            )
                        }
                    }
                    updateDspStage()
                }
        }
    }

    private fun observeAudioRouting() {
        scope.launch {
            audioRoutingManager.currentRoute.collect { device ->
                updateOutputStage(device)
            }
        }
    }

    @Synchronized
    private fun rebindToPlayer(newPlayer: ExoPlayer) {
        val oldPlayer = currentObservedPlayer
        if (oldPlayer === newPlayer) return

        if (oldPlayer != null) {
            oldPlayer.removeAnalyticsListener(analyticsListener)
            oldPlayer.removeListener(playerListener)
            LofiQLogger.d(LofiQLogger.Category.PLAYBACK, "AudioPipelineMonitor: Unbound from previous player")
        }

        currentObservedPlayer = newPlayer
        newPlayer.addAnalyticsListener(analyticsListener)
        newPlayer.addListener(playerListener)
        LofiQLogger.d(LofiQLogger.Category.PLAYBACK, "AudioPipelineMonitor: Bound to new active player")

        // Restore cached decoder metadata for the newly active slot before reading current tracks/format
        val slotCachedDecoder = decoderCache[newPlayer]
        _pipelineInfo.update { current ->
            current.copy(
                activeSlotName = if (runCatching { playbackEngine.isSlotAActiveNow() }.getOrDefault(true)) "Slot A" else "Slot B",
                decoder = slotCachedDecoder ?: DecoderStage(),
                lastUpdatedTimestamp = System.currentTimeMillis()
            )
        }

        val currentFmt = runCatching { newPlayer.audioFormat }.getOrNull()
        if (currentFmt != null) {
            applyAudioFormat(currentFmt)
        } else {
            handleTracksChanged(newPlayer, newPlayer.currentTracks)
        }
        updateDspStage()
        updateOutputStage(audioRoutingManager.currentRoute.value)
    }

    private fun handleTracksChanged(player: ExoPlayer, tracks: Tracks) {
        if (player !== currentObservedPlayer) return

        var audioFormat: Format? = null
        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_AUDIO && group.isSelected) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) {
                        audioFormat = group.getTrackFormat(i)
                        break
                    }
                }
            }
            if (audioFormat != null) break
        }

        if (audioFormat != null) {
            applyAudioFormat(audioFormat)
        }
    }

    private fun handleAudioFormatChanged(player: ExoPlayer, format: Format) {
        if (player !== currentObservedPlayer) return
        applyAudioFormat(format)
    }

    private fun applyAudioFormat(format: Format) {
        lastObservedFormat = format
        val mime = format.sampleMimeType.orEmpty()
        val containerMime = format.containerMimeType.orEmpty()

        val friendlyCodec = mapMimeToFriendlyCodec(mime, format.codecs)
        val friendlyContainer = mapMimeToFriendlyContainer(containerMime, mime)
        val codecProfile = format.codecs?.takeIf { it.isNotBlank() } ?: "—"
        val isLossless = isMimeLossless(mime, format.pcmEncoding)

        val observedPcmLabel = formatPcmEncodingOrNull(format.pcmEncoding)
        val sourceBitDepth = when {
            isLossless == true && observedPcmLabel != null -> observedPcmLabel
            isLossless == false -> "Lossy (N/A)"
            else -> "—"
        }

        val telemetryHint = lastObservedSongId.takeIf { it.isNotBlank() }?.let { songId ->
            runCatching { playbackEngine.getStreamTelemetryHint(songId) }.getOrNull()
        }

        val observedAverageBitrate = if (format.averageBitrate > 0) format.averageBitrate else -1
        val observedImmediateBitrate = if (format.bitrate > 0) format.bitrate else -1
        val observedPeakBitrate = if (format.peakBitrate > 0) format.peakBitrate else -1
        val hintBitrateBps = telemetryHint?.deliveredBitrateKbps?.takeIf { it > 0 }?.times(1000) ?: -1

        val finalBitrateBps = when {
            observedImmediateBitrate > 0 -> observedImmediateBitrate
            observedAverageBitrate > 0 -> observedAverageBitrate
            hintBitrateBps > 0 -> hintBitrateBps
            else -> -1
        }
        val isBitrateEst = observedImmediateBitrate <= 0 && observedAverageBitrate <= 0 && hintBitrateBps > 0

        val sampleRate = if (format.sampleRate > 0) format.sampleRate else -1
        val channels = if (format.channelCount > 0) format.channelCount else -1
        val bitDepthBits = pcmBitCount(format.pcmEncoding)
        val pcmDataRateBps = if (isLossless == true && sampleRate > 0 && channels > 0 && bitDepthBits > 0) {
            sampleRate * channels * bitDepthBits
        } else {
            -1
        }

        val nativeHwRate = resolveNativeSampleRateHz()
        val speed = runCatching { currentObservedPlayer?.playbackParameters?.speed }.getOrNull() ?: 1.0f
        val pitch = runCatching { currentObservedPlayer?.playbackParameters?.pitch }.getOrNull() ?: 1.0f
        val appResamplingActive = speed != 1.0f || pitch != 1.0f
        val rateConversionNeeded = sampleRate > 0 && nativeHwRate > 0 && sampleRate != nativeHwRate

        val resamplerStatus = when {
            appResamplingActive -> "App Sonic Processor (${speed}x)"
            sampleRate <= 0 || nativeHwRate <= 0 -> "Unknown (Sample rate unavailable)"
            rateConversionNeeded -> "System Rate Conversion Active"
            else -> "Rate Matched (${nativeHwRate / 1000f} kHz; System Mixer)"
        }
        val resamplerImpl = when {
            appResamplingActive -> "ExoPlayer Sonic AudioProcessor"
            sampleRate <= 0 || nativeHwRate <= 0 -> "Android AudioTrack (Rate Unknown)"
            rateConversionNeeded -> "Android AudioFlinger Mixer (${sampleRate} Hz → ${nativeHwRate} Hz)"
            else -> "Android AudioFlinger Mixer ($nativeHwRate Hz)"
        }

        val activeRoute = runCatching { audioRoutingManager.currentRoute.value }.getOrNull()
        val deviceChannels = activeRoute?.rawDeviceInfo?.let { runCatching { it.channelCounts.toList() }.getOrNull() }.orEmpty()
        val channelConvStatus = when {
            channels <= 0 -> "Unknown"
            deviceChannels.isEmpty() -> "Unknown (Device channels unavailable)"
            channels in deviceChannels -> "Matched ($channels ch)"
            else -> "System Downmix/Remap ($channels ch → ${deviceChannels.joinToString("/")})"
        }

        _pipelineInfo.update { current ->
            val isOffline = current.trackInfo.sourceProvider.contains("Local", ignoreCase = true)
            val badgePair = classifyQualityBadge(
                codec = friendlyCodec,
                isLossless = isLossless,
                sampleRateHz = sampleRate,
                bitrateBps = finalBitrateBps,
                bitDepth = sourceBitDepth,
                isOffline = isOffline
            )

            val updatedTrackInfo = current.trackInfo.copy(
                codec = friendlyCodec,
                codecProfile = codecProfile,
                container = friendlyContainer,
                qualityBadge = badgePair.first,
                qualityBadgeSource = badgePair.second,
                bitrateBps = if (!isBitrateEst && observedImmediateBitrate > 0) observedImmediateBitrate else -1,
                averageBitrateBps = when {
                    observedAverageBitrate > 0 -> observedAverageBitrate
                    isBitrateEst -> hintBitrateBps
                    else -> -1
                },
                peakBitrateBps = observedPeakBitrate,
                isBitrateEstimated = isBitrateEst,
                sampleRateHz = sampleRate,
                channelCount = channels,
                bitDepth = sourceBitDepth,
                pcmDataRateBps = pcmDataRateBps,
                isLossless = isLossless,
                sourceOrigin = if (observedImmediateBitrate > 0 || sampleRate > 0) TelemetrySource.OBSERVED else current.trackInfo.sourceOrigin
            )

            val updatedResampler = ResamplerStage(
                inputSampleRateHz = sampleRate,
                outputSampleRateHz = nativeHwRate,
                isResamplingRequired = rateConversionNeeded || appResamplingActive,
                appResamplingActive = appResamplingActive,
                statusText = resamplerStatus,
                implementationDetails = resamplerImpl,
                channelConversionStatus = channelConvStatus,
                cutoffFrequency = "—"
            )

            val existingDecoder = current.decoder
            val updatedDecoder = existingDecoder.copy(
                inputMime = mime.ifBlank { existingDecoder.inputMime },
                outputPcmEncoding = observedPcmLabel ?: existingDecoder.outputPcmEncoding,
                outputSampleRateHz = if (sampleRate > 0) sampleRate else existingDecoder.outputSampleRateHz,
                outputChannels = if (channels > 0) channels else existingDecoder.outputChannels
            )
            currentObservedPlayer?.let { p ->
                decoderCache[p] = updatedDecoder
            }

            current.copy(
                trackInfo = updatedTrackInfo,
                decoder = updatedDecoder,
                resampler = updatedResampler,
                dsp = current.dsp.copy(
                    pcmFormat = observedPcmLabel?.toFriendlyPcmFormat() ?: current.dsp.pcmFormat,
                    sampleRateHz = nativeHwRate
                ),
                lastUpdatedTimestamp = System.currentTimeMillis()
            )
        }

        // Update offload support evaluation without fabricating active offload
        updateOutputStage(activeRoute)
        updateDspStage()
    }

    private fun handleDecoderInitialized(
        player: ExoPlayer,
        decoderName: String,
        initDurationMs: Long = -1L,
        fallbackMime: String? = null
    ) {
        if (player !== currentObservedPlayer) return

        val (decoderType, isHardware, isVendor) = evaluateDecoderCapabilities(decoderName)
        val mime = fallbackMime ?: lastObservedFormat?.sampleMimeType ?: _pipelineInfo.value.decoder.inputMime
        val currentTrackInfo = _pipelineInfo.value.trackInfo
        val currentPcm = lastObservedFormat?.let { formatPcmEncodingOrNull(it.pcmEncoding) }
            ?: _pipelineInfo.value.decoder.outputPcmEncoding.takeIf { it != "—" && it != "Unknown" }
            ?: "Unknown"

        val decoderStage = DecoderStage(
            decoderName = decoderName.ifBlank { "Unknown" },
            decoderType = decoderType,
            inputMime = mime.takeIf { it.isNotBlank() && it != "—" } ?: "—",
            outputPcmEncoding = currentPcm,
            outputSampleRateHz = currentTrackInfo.sampleRateHz,
            outputChannels = currentTrackInfo.channelCount,
            initializationDurationMs = initDurationMs,
            rendererState = "Active",
            isHardwareAccelerated = isHardware,
            isVendorCodec = isVendor,
            sourceOrigin = TelemetrySource.OBSERVED
        )

        decoderCache[player] = decoderStage

        _pipelineInfo.update { current ->
            current.copy(
                decoder = decoderStage,
                lastUpdatedTimestamp = System.currentTimeMillis()
            )
        }
    }

    private fun handleDecoderReleased(player: ExoPlayer, decoderName: String) {
        if (player !== currentObservedPlayer) return
        val cached = decoderCache[player]
        if (cached != null && cached.decoderName == decoderName) {
            val released = cached.copy(rendererState = "Released")
            decoderCache[player] = released
            _pipelineInfo.update { current ->
                current.copy(decoder = released, lastUpdatedTimestamp = System.currentTimeMillis())
            }
        }
    }

    private fun handleAudioDisabled(player: ExoPlayer) {
        if (player !== currentObservedPlayer) return
        val updated = _pipelineInfo.value.decoder.copy(rendererState = "Disabled")
        decoderCache[player] = updated
        _pipelineInfo.update { current ->
            current.copy(decoder = updated, lastUpdatedTimestamp = System.currentTimeMillis())
        }
    }

    private fun updateDspStage() {
        val player = currentObservedPlayer
        val speed = runCatching { player?.playbackParameters?.speed }.getOrNull()?.takeIf { it > 0f } ?: 1.0f
        val pitch = runCatching { player?.playbackParameters?.pitch }.getOrNull()?.takeIf { it > 0f } ?: 1.0f
        val sessionId = runCatching { playbackEngine.playerState.value.activeAudioSessionId }
            .getOrElse { runCatching { player?.audioSessionId }.getOrNull() ?: 0 }
        val isCrossfading = runCatching { playbackEngine.playerState.value.isCrossfading }.getOrDefault(false)
        val volumeScale = runCatching { playbackEngine.currentMasterVolumeScale() }.getOrDefault(1.0f)

        val isEqRequested = audioEffectsController.isEnabled
        val preset = runCatching {
            audioEffectsController.getCurrentPresetName()
        }.getOrElse {
            runCatching {
                audioEffectsController.presets.getOrNull(audioEffectsController.selectedPresetIndex)?.name
            }.getOrNull()
        }

        val bassPct = (audioEffectsController.bassBoostStrength * 100).toInt()
        val virtPct = (audioEffectsController.virtualizerStrength * 100).toInt()
        val eqAttach = runCatching { audioEffectsController.eqAttachmentStatus }.getOrDefault(EffectAttachmentStatus.DETACHED)
        val bassAttach = runCatching { audioEffectsController.bassBoostAttachmentStatus }.getOrDefault(EffectAttachmentStatus.DETACHED)
        val virtAttach = runCatching { audioEffectsController.virtualizerAttachmentStatus }.getOrDefault(EffectAttachmentStatus.DETACHED)
        val bandCount = runCatching { audioEffectsController.attachedBandCount }.getOrDefault(0)
        val dspSnap = runCatching { audioEffectsController.dspTelemetrySnapshot.value }.getOrNull()
        val preampDb = dspSnap?.preampDb ?: runCatching { audioEffectsController.preampDb }.getOrDefault(0f)
        val rgEval = dspSnap?.replayGainEvaluation ?: runCatching { audioEffectsController.activeReplayGainEvaluation }.getOrNull()
        val rgActive = rgEval?.isAvailable == true && rgEval.mode != com.lofiq.core.audio.dsp.ReplayGainMode.OFF
        val headroom = dspSnap?.headroomEstimate ?: runCatching { audioEffectsController.headroomEstimate }.getOrNull()
        val backendLabel = dspSnap?.backendMode?.displayName
            ?: runCatching { audioEffectsController.backendMode.displayName }.getOrDefault("10-Band Float32 DSP")
        val spatialLabel = dspSnap?.spatialModeLabel?.takeIf { it.isNotBlank() } ?: "Stereo Widening (M/S)"

        val eqActuallyActive = isEqRequested && eqAttach == EffectAttachmentStatus.ATTACHED
        val bassActuallyActive = isEqRequested && bassPct > 0 && bassAttach == EffectAttachmentStatus.ATTACHED
        val virtActuallyActive = isEqRequested && virtPct > 0 && virtAttach == EffectAttachmentStatus.ATTACHED

        val summary = buildString {
            if (eqActuallyActive) {
                append("EQ: ${preset ?: "Custom"}")
                if (kotlin.math.abs(preampDb) > 0.05f) {
                    append(String.format(Locale.US, " (%+.1fdB)", preampDb))
                }
                if (bassActuallyActive) append(" • Bass +$bassPct%")
                if (virtActuallyActive) append(" • Width $virtPct%")
            } else if (isEqRequested) {
                append("EQ Requested (${eqAttach.name.lowercase(Locale.ROOT)})")
            }
            if (rgActive && rgEval != null) {
                if (isNotEmpty()) append(" • ")
                append(String.format(Locale.US, "RG %+.1fdB", rgEval.appliedGainDb))
            }
            if (isCrossfading) {
                if (isNotEmpty()) append(" • ")
                append("Dual-Player Crossfade")
            }
            if (speed != 1.0f) {
                if (isNotEmpty()) append(" • ")
                append("${speed}x Speed")
            }
            if (volumeScale < 0.99f) {
                if (isNotEmpty()) append(" • ")
                append("Scaled Gain ${(volumeScale * 100).toInt()}%")
            }
            if (isEmpty()) {
                append("Bypassed / Flat (AudioTrack)")
            }
        }

        val framesPerBuffer = runCatching {
            audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()
        }.getOrNull()
        val nativeHwRate = resolveNativeSampleRateHz()
        val bufferInfo = if (framesPerBuffer != null && framesPerBuffer > 0) {
            "$framesPerBuffer frames"
        } else {
            "Unknown"
        }

        _pipelineInfo.update { current ->
            val currentPcm = lastObservedFormat?.let { formatPcmEncodingOrNull(it.pcmEncoding)?.toFriendlyPcmFormat() }
                ?: current.dsp.pcmFormat.takeIf { it != "—" && it != "Unknown" }
                ?: "Unknown"

            val bitExactVerdict = computeBitExactStatus(
                eqActive = eqActuallyActive || bassActuallyActive || virtActuallyActive || rgActive,
                speedOrPitchModified = speed != 1.0f || pitch != 1.0f,
                isCrossfading = isCrossfading,
                isVolumeScaled = volumeScale < 0.99f,
                isResampling = current.resampler.isResamplingRequired,
                isBluetoothRoute = current.output.isBluetooth,
                isOffloadActive = current.output.isOffloadActive
            )

            val preampText = when {
                !isEqRequested -> "Bypassed (EQ Off)"
                kotlin.math.abs(preampDb) < 0.05f -> "0.0 dB (Unity)"
                else -> String.format(Locale.US, "%+.1f dB", preampDb)
            }
            val replayGainText = rgEval?.statusLabel ?: "Off"
            val headroomText = headroom?.summaryLabel ?: "Low Risk • Limiter Ready"

            current.copy(
                dsp = DspStage(
                    isEqEnabled = isEqRequested,
                    activePresetName = preset,
                    bassBoostPercent = bassPct,
                    virtualizerPercent = virtPct,
                    playbackSpeed = speed,
                    pitch = pitch,
                    crossfadeActive = isCrossfading,
                    volumeScale = volumeScale,
                    audioSessionId = sessionId,
                    eqAttachmentStatus = eqAttach,
                    bassBoostAttachmentStatus = bassAttach,
                    virtualizerAttachmentStatus = virtAttach,
                    eqBandCount = bandCount,
                    activeEffectsSummary = summary,
                    pcmFormat = currentPcm,
                    sampleRateHz = nativeHwRate,
                    gainDisplay = if (volumeScale < 0.99f) String.format(Locale.US, "%.0f%%", volumeScale * 100f) else "100% (Unity)",
                    measuredGainDisplay = "Not measured",
                    audioBufferInfo = bufferInfo,
                    outputApi = "Android AudioTrack (Shared Mixer)",
                    bitExactStatus = bitExactVerdict,
                    backendLabel = backendLabel,
                    preampDisplay = preampText,
                    replayGainDisplay = replayGainText,
                    headroomProtectionDisplay = headroomText,
                    spatialModeLabel = spatialLabel,
                    isReplayGainActive = rgActive
                ),
                lastUpdatedTimestamp = System.currentTimeMillis()
            )
        }
    }

    private fun updateOutputStage(device: AudioOutputDevice?) {
        val resolvedDevice = device ?: runCatching { audioRoutingManager.currentRoute.value }.getOrNull()
        val hwSampleRate = resolveNativeSampleRateHz()
        val rawInfo = resolvedDevice?.rawDeviceInfo

        val isLeAudio = rawInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (
            rawInfo.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                rawInfo.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && rawInfo.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
            )
        val isBluetooth = resolvedDevice?.isBluetooth == true || isLeAudio
        val isUsb = resolvedDevice?.routeType == AudioOutputRouteType.USB_AUDIO

        val deviceChannels = rawInfo?.let { runCatching { it.channelCounts.sorted().distinct() }.getOrNull() }.orEmpty()
        val channelConfig = when {
            deviceChannels.isNotEmpty() -> {
                val maxCh = deviceChannels.maxOrNull() ?: 2
                when (maxCh) {
                    1 -> "Mono (1.0)"
                    2 -> "Stereo (2.0 Device Cap)"
                    else -> "Up to $maxCh ch (${deviceChannels.joinToString("/")})"
                }
            }
            resolvedDevice == null -> "Unknown"
            else -> "Unknown (Capabilities unavailable)"
        }

        val routeLabel = when {
            rawInfo?.type == AudioDeviceInfo.TYPE_HDMI ||
                rawInfo?.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && rawInfo?.type == AudioDeviceInfo.TYPE_HDMI_EARC) -> "HDMI Audio Output"
            isLeAudio -> "Bluetooth LE Audio"
            resolvedDevice?.routeType == AudioOutputRouteType.PHONE_SPEAKER -> "Built-in Speaker"
            resolvedDevice?.routeType == AudioOutputRouteType.BLUETOOTH -> "Bluetooth A2DP"
            resolvedDevice?.routeType == AudioOutputRouteType.WIRED_HEADPHONES -> "Wired Headphones / Headset"
            resolvedDevice?.routeType == AudioOutputRouteType.USB_AUDIO -> "USB Audio Device"
            resolvedDevice != null -> "External Audio Output"
            else -> "Unknown"
        }

        val transportLabel = when {
            isLeAudio -> "Bluetooth LE Audio"
            resolvedDevice?.routeType == AudioOutputRouteType.PHONE_SPEAKER -> "Internal DAC (System Mixer)"
            resolvedDevice?.routeType == AudioOutputRouteType.BLUETOOTH -> "Bluetooth A2DP Wireless"
            resolvedDevice?.routeType == AudioOutputRouteType.WIRED_HEADPHONES -> "Wired 3.5mm Analog"
            resolvedDevice?.routeType == AudioOutputRouteType.USB_AUDIO -> "USB Audio Class (System Mixer)"
            rawInfo?.type == AudioDeviceInfo.TYPE_HDMI || rawInfo?.type == AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI Digital"
            else -> "Unknown"
        }

        val preferredId = runCatching { audioRoutingManager.preferredRouteId.value }.getOrNull()
        val applyOk = runCatching { audioRoutingManager.lastRoutingApplySucceeded.value }.getOrDefault(true)
        val preferredRouteStatus = when {
            preferredId == null -> "System Default (Active Route Verified)"
            !applyOk -> "Preferred Apply Failed (System Fallback)"
            resolvedDevice?.id == preferredId -> "Preferred Active (${resolvedDevice.name})"
            else -> "Preferred Differs from Active Route"
        }

        // Device capabilities summary strictly labeled as capabilities (NOT active stream format)
        val capParts = mutableListOf<String>()
        val devRates = rawInfo?.let { info -> runCatching { info.sampleRates.filter { r -> r > 0 }.sorted().distinct() }.getOrNull() }.orEmpty()
        if (devRates.isNotEmpty()) {
            capParts.add(devRates.takeLast(4).joinToString("/") { formatKhzCompact(it) })
        }
        val devEncodings = rawInfo?.let { info -> runCatching { info.encodings.toList().mapNotNull { enc -> formatAndroidAudioEncoding(enc) }.distinct() }.getOrNull() }.orEmpty()
        if (devEncodings.isNotEmpty()) {
            capParts.add(devEncodings.take(4).joinToString(", "))
        }
        if (deviceChannels.isNotEmpty()) {
            capParts.add("${deviceChannels.joinToString("/")} ch")
        }
        val deviceCapsSummary = if (capParts.isNotEmpty()) capParts.joinToString(" • ") else "Unavailable"

        // Bluetooth Codec inspection (permission-safe, public SDK APIs only; never fabricates vendor codecs)
        val (btCodecName, btCodecDetails) = resolveBluetoothCodecDiagnostics(isBluetooth, isLeAudio)
        if (isBluetooth && !isLeAudio && hasBluetoothPermission() && lastBluetoothSupportedCodecsSummary == null && !a2dpQueryInFlight) {
            queryA2dpSupportedCodecsOnce()
        }

        // Offload evaluation
        val offloadSupported = evaluateOffloadSupported(lastObservedFormat)
        val dspActiveBlockingOffload = runCatching { audioEffectsController.isEffectivelyProcessingAnyPcm() }.getOrDefault(false)
        // LofiQ builds DefaultRenderersFactory with AudioTrack offload disabled (no AudioOffloadPreferences enabled)
        val isOffloadActive = false
        val offloadStatus = when (offloadSupported) {
            true -> if (dspActiveBlockingOffload) {
                "Blocked by Active PCM DSP"
            } else {
                "Supported by Hardware (Inactive — Standard AudioTrack)"
            }
            false -> "Not Supported for Format / Standard AudioTrack"
            null -> "Unknown"
        }

        val observedSinkPcm = lastObservedFormat?.let { formatPcmEncodingOrNull(it.pcmEncoding)?.toFriendlyPcmFormat() } ?: "Unknown"

        _pipelineInfo.update { current ->
            val directSupportLabel = when {
                isUsb -> "Android Shared Mixer (No Exclusive USB Driver)"
                resolvedDevice != null -> "Standard System Mixer"
                else -> "Unknown"
            }

            current.copy(
                output = OutputStage(
                    routeType = routeLabel,
                    deviceName = resolvedDevice?.name?.takeIf { it.isNotBlank() } ?: "Unknown Output",
                    isBluetooth = isBluetooth,
                    isBluetoothLeAudio = isLeAudio,
                    isHeadphones = resolvedDevice?.isHeadphones == true,
                    isUsbAudio = isUsb,
                    sampleRateHz = hwSampleRate,
                    channelConfig = channelConfig,
                    isOffloadActive = isOffloadActive,
                    isOffloadSupported = offloadSupported,
                    offloadStatus = offloadStatus,
                    hardwareEncoding = observedSinkPcm,
                    transportLabel = transportLabel,
                    directSupportLabel = directSupportLabel,
                    preferredRouteStatus = preferredRouteStatus,
                    bluetoothCodecName = btCodecName,
                    bluetoothCodecDetails = btCodecDetails,
                    deviceCapabilitiesSummary = deviceCapsSummary
                ),
                lastUpdatedTimestamp = System.currentTimeMillis()
            )
        }
        updateDspStageBitExactOnly()
    }

    private fun updateDspStageBitExactOnly() {
        _pipelineInfo.update { current ->
            val speed = current.dsp.playbackSpeed
            val pitch = current.dsp.pitch
            val eqActive = current.dsp.hasActiveEffects
            val verdict = computeBitExactStatus(
                eqActive = eqActive,
                speedOrPitchModified = speed != 1.0f || pitch != 1.0f,
                isCrossfading = current.dsp.crossfadeActive,
                isVolumeScaled = current.dsp.volumeScale < 0.99f,
                isResampling = current.resampler.isResamplingRequired,
                isBluetoothRoute = current.output.isBluetooth,
                isOffloadActive = current.output.isOffloadActive
            )
            current.copy(dsp = current.dsp.copy(bitExactStatus = verdict))
        }
    }

    private fun resolveBluetoothCodecDiagnostics(isBluetooth: Boolean, isLeAudio: Boolean): Pair<String, String> {
        if (!isBluetooth) return "Not Applicable" to "—"
        if (!hasBluetoothPermission()) {
            return "Permission Required" to "Bluetooth permission denied; playback unaffected"
        }
        val delivered = lastDeliveredBluetoothCodecStatus
        if (delivered != null) {
            val cfg = runCatching { delivered.codecConfig }.getOrNull()
            if (cfg != null) {
                return parseBluetoothCodecConfig(
                    codecType = cfg.codecType,
                    sampleRateMask = cfg.sampleRate,
                    bitsPerSampleMask = cfg.bitsPerSample,
                    channelModeMask = cfg.channelMode
                )
            }
        }
        if (isLeAudio) {
            return "LE Audio (LC3 / BLE)" to "Active codec bitrate not exposed by public Android API"
        }
        val osCaps = lastBluetoothSupportedCodecsSummary
        return if (!osCaps.isNullOrBlank()) {
            "Unavailable (Public API)" to "OS A2DP caps: $osCaps (active codec hidden)"
        } else {
            "Unavailable (Public API)" to "Android public API does not expose active A2DP codec"
        }
    }

    private fun hasBluetoothPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_CONNECT
        } else {
            Manifest.permission.BLUETOOTH
        }
        return runCatching {
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    private fun queryA2dpSupportedCodecsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val btManager = runCatching { context.getSystemService(BluetoothManager::class.java) }.getOrNull() ?: return
        val adapter: BluetoothAdapter = runCatching { btManager.adapter }.getOrNull() ?: return
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) return

        a2dpQueryInFlight = true
        runCatching {
            adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    try {
                        val a2dp = proxy as? BluetoothA2dp ?: return
                        val names = a2dp.supportedCodecTypes
                            .mapNotNull { runCatching { it.codecName?.toString()?.trim() }.getOrNull() }
                            .filter { it.isNotBlank() }
                            .distinct()
                        if (names.isNotEmpty()) {
                            lastBluetoothSupportedCodecsSummary = names.joinToString(", ")
                            scope.launch {
                                val route = audioRoutingManager.currentRoute.value
                                if (route.isBluetooth) updateOutputStage(route)
                            }
                        }
                    } finally {
                        a2dpQueryInFlight = false
                        runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
                    }
                }

                override fun onServiceDisconnected(profile: Int) {
                    a2dpQueryInFlight = false
                }
            }, BluetoothProfile.A2DP)
        }.onFailure {
            a2dpQueryInFlight = false
        }
    }

    private fun evaluateOffloadSupported(format: Format?): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || format == null) return null
        val mime = format.sampleMimeType?.takeIf { it.isNotBlank() } ?: return null
        val sampleRate = format.sampleRate.takeIf { it > 0 } ?: return null
        val channelMask = when (format.channelCount) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> return null
        }
        val audioEncoding = when {
            mime.contains("mp4a", ignoreCase = true) || mime.contains("aac", ignoreCase = true) -> AudioFormat.ENCODING_AAC_LC
            mime.contains("mpeg", ignoreCase = true) || mime.contains("mp3", ignoreCase = true) -> AudioFormat.ENCODING_MP3
            mime.contains("opus", ignoreCase = true) -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) AudioFormat.ENCODING_OPUS else return null
            mime.contains("flac", ignoreCase = true) -> AudioFormat.ENCODING_PCM_16BIT
            else -> return null
        }
        return runCatching {
            val af = AudioFormat.Builder()
                .setEncoding(audioEncoding)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build()
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            AudioManager.isOffloadedPlaybackSupported(af, attrs)
        }.getOrNull()
    }

    private fun resolveNativeSampleRateHz(): Int {
        val propRate = runCatching {
            audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        }.getOrNull()
        if (propRate != null && propRate > 0) return propRate
        val trackRate = runCatching {
            AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
        }.getOrNull()
        return if (trackRate != null && trackRate > 0) trackRate else -1
    }

    private fun pcmBitCount(pcmEncoding: Int): Int = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT -> 16
        C.ENCODING_PCM_24BIT -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
        else -> -1
    }

    private fun formatPcmEncodingOrNull(pcmEncoding: Int): String? = when (pcmEncoding) {
        C.ENCODING_PCM_16BIT -> "16-bit Int"
        C.ENCODING_PCM_FLOAT -> "32-bit Float"
        C.ENCODING_PCM_24BIT -> "24-bit Int"
        C.ENCODING_PCM_32BIT -> "32-bit Int"
        C.ENCODING_PCM_8BIT -> "8-bit Int"
        else -> null
    }

    private fun String.toFriendlyPcmFormat(): String = when {
        contains("Float", ignoreCase = true) -> "Float32 PCM"
        contains("24", ignoreCase = true) -> "24-bit PCM"
        contains("32", ignoreCase = true) -> "32-bit PCM"
        contains("16", ignoreCase = true) -> "16-bit PCM"
        contains("8", ignoreCase = true) -> "8-bit PCM"
        else -> this
    }

    private fun evaluateDecoderCapabilities(decoderName: String): Triple<String, Boolean?, Boolean?> {
        if (decoderName.isBlank() || decoderName == "—") {
            return Triple("Unknown", null, null)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val matchedInfo: MediaCodecInfo? = runCatching {
                val list = MediaCodecList(MediaCodecList.ALL_CODECS)
                list.codecInfos.firstOrNull { info ->
                    !info.isEncoder && (info.name.equals(decoderName, ignoreCase = true) ||
                        info.canonicalName.equals(decoderName, ignoreCase = true))
                }
            }.getOrNull()

            if (matchedInfo != null) {
                val hw = matchedInfo.isHardwareAccelerated
                val sw = matchedInfo.isSoftwareOnly
                val vendor = matchedInfo.isVendor
                val label = buildString {
                    when {
                        hw -> append("Hardware-Accelerated")
                        sw -> append("Software")
                        else -> append("MediaCodec")
                    }
                    if (vendor) append(" (Vendor)") else append(" (Platform)")
                }
                return Triple(label, hw, vendor)
            }
        }
        return Triple("Unknown (Unverified on OS)", null, null)
    }

    companion object {
        internal fun classifyQualityBadge(
            codec: String,
            isLossless: Boolean?,
            sampleRateHz: Int,
            bitrateBps: Int,
            bitDepth: String,
            isOffline: Boolean
        ): Pair<String, TelemetrySource> {
            val is24BitPlus = bitDepth.contains("24") || bitDepth.contains("32")
            return when {
                isLossless == true && (sampleRateHz > 48_000 || is24BitPlus) ->
                    "Hi-Res" to TelemetrySource.OBSERVED
                isLossless == true ->
                    "Lossless" to TelemetrySource.OBSERVED
                isLossless == false && bitrateBps >= 256_000 ->
                    "HQ" to TelemetrySource.OBSERVED
                isLossless == false && bitrateBps in 1..255_999 ->
                    "Standard" to TelemetrySource.OBSERVED
                bitrateBps >= 256_000 ->
                    "HQ" to TelemetrySource.PROVIDER_METADATA
                bitrateBps in 1..255_999 ->
                    "Standard" to TelemetrySource.PROVIDER_METADATA
                isOffline ->
                    "Offline" to TelemetrySource.DERIVED
                codec != "—" && codec != "Unknown Codec" ->
                    "Standard" to TelemetrySource.DERIVED
                else ->
                    "Unknown" to TelemetrySource.UNAVAILABLE
            }
        }

        internal fun computeBitExactStatus(
            eqActive: Boolean,
            speedOrPitchModified: Boolean,
            isCrossfading: Boolean,
            isVolumeScaled: Boolean,
            isResampling: Boolean,
            isBluetoothRoute: Boolean,
            isOffloadActive: Boolean
        ): String {
            return when {
                isBluetoothRoute -> "Not Bit-Perfect (Bluetooth Encoding)"
                eqActive -> "Not Bit-Perfect (DSP Effects Active)"
                speedOrPitchModified -> "Not Bit-Perfect (Speed/Pitch Modified)"
                isCrossfading -> "Not Bit-Perfect (Crossfade Mixing)"
                isVolumeScaled -> "Not Bit-Perfect (Digital Volume Scaling)"
                isResampling -> "Not Bit-Perfect (Sample Rate Converted)"
                !isOffloadActive -> "Unable to Verify (Shared Android Mixer)"
                else -> "Unable to Verify"
            }
        }

        internal fun mapMimeToFriendlyCodec(mime: String, codecs: String?): String = when {
            mime.contains("mp4a-latm", ignoreCase = true) || mime.contains("aac", ignoreCase = true) -> "AAC-LC"
            mime.contains("opus", ignoreCase = true) -> "Opus"
            mime.contains("flac", ignoreCase = true) -> "FLAC"
            mime.contains("mpeg", ignoreCase = true) || mime.contains("mp3", ignoreCase = true) -> "MP3"
            mime.contains("vorbis", ignoreCase = true) -> "Vorbis"
            mime.contains("alac", ignoreCase = true) -> "ALAC"
            mime.contains("raw", ignoreCase = true) || mime.contains("pcm", ignoreCase = true) -> "Linear PCM"
            !codecs.isNullOrBlank() -> codecs.uppercase(Locale.ROOT)
            else -> "Unknown Codec"
        }

        internal fun mapMimeToFriendlyContainer(containerMime: String, sampleMime: String): String = when {
            containerMime.contains("mp4", ignoreCase = true) || sampleMime.contains("mp4", ignoreCase = true) -> "MPEG-4 Audio (m4a)"
            containerMime.contains("webm", ignoreCase = true) || sampleMime.contains("webm", ignoreCase = true) -> "WebM / Matroska"
            containerMime.contains("ogg", ignoreCase = true) -> "Ogg Container"
            sampleMime.contains("flac", ignoreCase = true) -> "FLAC Stream"
            sampleMime.contains("mpeg", ignoreCase = true) -> "MPEG Audio Frame"
            containerMime.isBlank() && sampleMime.isBlank() -> "Unknown"
            else -> "Stream Transport"
        }

        internal fun isMimeLossless(mime: String, pcmEncoding: Int = Format.NO_VALUE): Boolean? = when {
            mime.contains("flac", ignoreCase = true) ||
                mime.contains("alac", ignoreCase = true) ||
                mime.contains("raw", ignoreCase = true) ||
                mime.contains("wav", ignoreCase = true) ||
                mime.contains("aiff", ignoreCase = true) ||
                mime.contains("pcm", ignoreCase = true) -> true
            mime.isNotBlank() -> false
            pcmEncoding != Format.NO_VALUE -> null
            else -> null
        }

        internal fun formatAndroidAudioEncoding(encoding: Int): String? = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
            AudioFormat.ENCODING_PCM_FLOAT -> "Float32"
            AudioFormat.ENCODING_PCM_8BIT -> "8-bit"
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (encoding) {
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit"
                    AudioFormat.ENCODING_PCM_32BIT -> "32-bit"
                    else -> null
                }
            } else null
        }

        internal fun parseBluetoothCodecConfig(
            codecType: Int,
            sampleRateMask: Int,
            bitsPerSampleMask: Int,
            channelModeMask: Int
        ): Pair<String, String> {
            val codecName = when (codecType) {
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_SBC -> "SBC"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_AAC -> "AAC"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX -> "aptX"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX_HD -> "aptX HD"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC -> "LDAC"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_LC3 -> "LC3"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_OPUS -> "Opus"
                else -> "Unknown Codec"
            }
            val rate = when {
                (sampleRateMask and BluetoothCodecConfig.SAMPLE_RATE_192000) != 0 -> "192 kHz"
                (sampleRateMask and BluetoothCodecConfig.SAMPLE_RATE_176400) != 0 -> "176.4 kHz"
                (sampleRateMask and BluetoothCodecConfig.SAMPLE_RATE_96000) != 0 -> "96 kHz"
                (sampleRateMask and BluetoothCodecConfig.SAMPLE_RATE_88200) != 0 -> "88.2 kHz"
                (sampleRateMask and BluetoothCodecConfig.SAMPLE_RATE_48000) != 0 -> "48 kHz"
                (sampleRateMask and BluetoothCodecConfig.SAMPLE_RATE_44100) != 0 -> "44.1 kHz"
                else -> null
            }
            val bits = when {
                (bitsPerSampleMask and BluetoothCodecConfig.BITS_PER_SAMPLE_32) != 0 -> "32-bit"
                (bitsPerSampleMask and BluetoothCodecConfig.BITS_PER_SAMPLE_24) != 0 -> "24-bit"
                (bitsPerSampleMask and BluetoothCodecConfig.BITS_PER_SAMPLE_16) != 0 -> "16-bit"
                else -> null
            }
            val ch = when {
                (channelModeMask and BluetoothCodecConfig.CHANNEL_MODE_STEREO) != 0 -> "Stereo"
                (channelModeMask and BluetoothCodecConfig.CHANNEL_MODE_MONO) != 0 -> "Mono"
                else -> null
            }
            val details = listOfNotNull(rate, bits, ch).joinToString(" • ").ifBlank { "Negotiated details unavailable" }
            return codecName to details
        }
    }

    @Synchronized
    fun release() {
        val oldPlayer = currentObservedPlayer
        currentObservedPlayer = null
        if (oldPlayer != null) {
            runCatching { oldPlayer.removeAnalyticsListener(analyticsListener) }
            runCatching { oldPlayer.removeListener(playerListener) }
        }
        decoderCache.clear()
        runCatching { scope.cancel() }
    }
}
