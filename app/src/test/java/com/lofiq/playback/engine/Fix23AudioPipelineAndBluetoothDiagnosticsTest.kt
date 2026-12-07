package com.lofiq.playback.engine

import android.bluetooth.BluetoothCodecConfig
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.lofiq.core.audio.pipeline.EffectAttachmentStatus
import com.lofiq.core.audio.pipeline.TelemetrySource
import com.lofiq.core.common.AudioOutputDevice
import com.lofiq.core.common.AudioOutputRouteType
import com.lofiq.core.common.AudioRoutingManager
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackState
import com.lofiq.core.model.Song
import com.lofiq.data.jiosaavn.JioSaavnClient
import com.lofiq.data.jiosaavn.JioSaavnSong
import com.lofiq.feature.equalizer.AudioEffectsController
import com.lofiq.feature.player.pipeline.buildPipelineStageSpecs
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.providers.JioSaavnProviderAdapter
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * FIX 23 comprehensive regression suite verifying truthful Audio Pipeline telemetry,
 * honest quality badges, eager dual-slot decoder monitoring, DSP attachment verification,
 * preferred-vs-active route reporting, USB capabilities vs active stream separation,
 * Bluetooth codec parsing/permission fallback, and track-change telemetry reset.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Fix23AudioPipelineAndBluetoothDiagnosticsTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private lateinit var context: Context
    private lateinit var audioManager: AudioManager
    private lateinit var playbackEngine: PlaybackEngine
    private lateinit var routingManager: AudioRoutingManager
    private lateinit var effectsController: AudioEffectsController
    private lateinit var playerA: ExoPlayer
    private lateinit var playerB: ExoPlayer
    private lateinit var activePlayerFlow: MutableStateFlow<ExoPlayer>
    private lateinit var playerStateFlow: MutableStateFlow<PlaybackState>
    private lateinit var routeFlow: MutableStateFlow<AudioOutputDevice>
    private lateinit var preferredRouteFlow: MutableStateFlow<String?>
    private lateinit var routeApplyOkFlow: MutableStateFlow<Boolean>
    private var capturedAnalyticsListener: AnalyticsListener? = null

    @Before
    fun setup() {
        context = mockk(relaxed = true)
        audioManager = mockk(relaxed = true)
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        every { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) } returns "48000"
        every { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) } returns "960"
        every { context.checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_DENIED

        playerA = mockk(relaxed = true)
        playerB = mockk(relaxed = true)
        every { playerA.audioFormat } returns null
        every { playerB.audioFormat } returns null
        every { playerA.playbackParameters } returns PlaybackParameters.DEFAULT
        every { playerB.playbackParameters } returns PlaybackParameters.DEFAULT
        every { playerA.addAnalyticsListener(any()) } answers {
            capturedAnalyticsListener = firstArg()
        }
        every { playerB.addAnalyticsListener(any()) } answers {
            capturedAnalyticsListener = firstArg()
        }

        activePlayerFlow = MutableStateFlow(playerA)
        playerStateFlow = MutableStateFlow(PlaybackState())
        routeFlow = MutableStateFlow(
            AudioOutputDevice(
                id = "speaker",
                name = "Phone Speaker",
                subtitle = "Built-in",
                routeType = AudioOutputRouteType.PHONE_SPEAKER
            )
        )
        preferredRouteFlow = MutableStateFlow(null)
        routeApplyOkFlow = MutableStateFlow(true)

        playbackEngine = mockk(relaxed = true)
        every { playbackEngine.activePlayerFlow } returns activePlayerFlow
        every { playbackEngine.playerState } returns playerStateFlow
        every { playbackEngine.isSlotAActiveNow() } answers { activePlayerFlow.value === playerA }
        every { playbackEngine.currentMasterVolumeScale() } returns 1.0f
        every { playbackEngine.getStreamTelemetryHint(any()) } returns null

        routingManager = mockk(relaxed = true)
        every { routingManager.currentRoute } returns routeFlow
        every { routingManager.preferredRouteId } returns preferredRouteFlow
        every { routingManager.lastRoutingApplySucceeded } returns routeApplyOkFlow

        effectsController = mockk(relaxed = true)
        every { effectsController.isEnabled } returns false
        every { effectsController.eqAttachmentStatus } returns EffectAttachmentStatus.DETACHED
        every { effectsController.bassBoostAttachmentStatus } returns EffectAttachmentStatus.DETACHED
        every { effectsController.virtualizerAttachmentStatus } returns EffectAttachmentStatus.DETACHED
    }

    @After
    fun tearDown() {
        clearAllMocks()
    }

    private fun createMonitor() = AudioPipelineMonitor(
        context = context,
        playbackEngine = playbackEngine,
        audioRoutingManager = routingManager,
        audioEffectsController = effectsController,
        dispatchers = testDispatchers
    )

    private fun dispatchFormat(monitor: AudioPipelineMonitor, player: ExoPlayer, format: Format) {
        monitor.javaClass.getDeclaredMethod("handleAudioFormatChanged", ExoPlayer::class.java, Format::class.java)
            .apply {
                isAccessible = true
                invoke(monitor, player, format)
            }
    }

    private fun dispatchDecoderInit(monitor: AudioPipelineMonitor, player: ExoPlayer, name: String, durationMs: Long = 12L) {
        monitor.javaClass.getDeclaredMethod(
            "handleDecoderInitialized",
            ExoPlayer::class.java,
            String::class.java,
            java.lang.Long.TYPE,
            String::class.java
        ).apply {
            isAccessible = true
            invoke(monitor, player, name, durationMs, null)
        }
    }

    @Test
    fun `never classifies YouTube Opus or AAC as Hi-Fi or Lossless, while FLAC lossless and 96kHz Hi-Res classify truthfully`() = runTest(testDispatcher) {
        val monitor = createMonitor()
        runCurrent()

        // 1. YouTube Opus 134kbps -> must be "Standard", Lossy, bitDepth "Lossy (N/A)" (NEVER Hi-Fi or Lossless)
        playerStateFlow.value = PlaybackState(
            currentSong = Song(id = "yt_abc12345678", title = "YT Track", artist = "Artist", providerId = "youtube"),
            isPlaying = true,
            activeProviderId = "youtube"
        )
        runCurrent()
        dispatchFormat(
            monitor,
            playerA,
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_OPUS)
                .setContainerMimeType(MimeTypes.AUDIO_WEBM)
                .setAverageBitrate(134_000)
                .setSampleRate(48_000)
                .setChannelCount(2)
                .build()
        )

        var info = monitor.pipelineInfo.value
        assertEquals("Standard", info.trackInfo.qualityBadge)
        assertNotEquals("Hi-Fi", info.trackInfo.qualityBadge)
        assertEquals(false, info.trackInfo.isLossless)
        assertEquals("Lossy", info.trackInfo.compressionType)
        assertEquals("Lossy (N/A)", info.trackInfo.bitDepth)
        assertEquals("Opus", info.trackInfo.codec)
        assertEquals("WebM / Matroska", info.trackInfo.container)

        // 2. Upsampled 96kHz AAC lossy stream must NOT become Hi-Res or Lossless
        dispatchFormat(
            monitor,
            playerA,
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setAverageBitrate(320_000)
                .setSampleRate(96_000)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_24BIT)
                .build()
        )
        info = monitor.pipelineInfo.value
        assertEquals("HQ", info.trackInfo.qualityBadge)
        assertEquals(false, info.trackInfo.isLossless)

        // 3. Verified FLAC 44.1kHz 16-bit -> Lossless
        dispatchFormat(
            monitor,
            playerA,
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_FLAC)
                .setSampleRate(44_100)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .build()
        )
        info = monitor.pipelineInfo.value
        assertEquals("Lossless", info.trackInfo.qualityBadge)
        assertEquals(true, info.trackInfo.isLossless)
        assertEquals("16-bit Int", info.trackInfo.bitDepth)

        // 4. Verified FLAC 96kHz 24-bit -> Hi-Res
        dispatchFormat(
            monitor,
            playerA,
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_FLAC)
                .setSampleRate(96_000)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_24BIT)
                .build()
        )
        info = monitor.pipelineInfo.value
        assertEquals("Hi-Res", info.trackInfo.qualityBadge)
        assertEquals(true, info.trackInfo.isLossless)
        assertEquals("24-bit Int", info.trackInfo.bitDepth)
    }

    @Test
    fun `JioSaavnProviderAdapter reports accurate 160kbps when track lacks 320kbps stream`() = runTest(testDispatcher) {
        val mockClient = mockk<JioSaavnClient>(relaxed = true)
        val song160Only = JioSaavnSong(
            id = "js_160",
            title = "Melody",
            artist = "Singer",
            album = "Film",
            durationSeconds = 200,
            has320kbps = false,
            language = "Malayalam"
        )
        coEvery { mockClient.getSongDetails("js_160") } returns song160Only
        coEvery { mockClient.resolveStreamUrl(song160Only, AudioQuality.HIGH) } returns "https://aac.saavncdn.com/123/track_160.mp4"

        val adapter = JioSaavnProviderAdapter(mockClient, testDispatchers)
        val result = adapter.resolve(
            ResolveRequest(
                songId = "js_160",
                songTitle = "Melody",
                artistName = "Singer",
                preferredQuality = AudioQuality.HIGH,
                providerHint = "jiosaavn"
            )
        )

        assertEquals(160, result.bitrateKbps)
        assertEquals(AudioQuality.STANDARD, result.quality)
    }

    @Test
    fun `telemetry captures decoder events before popup opens, resets stale track data, and tracks Slot A to Slot B handover`() = runTest(testDispatcher) {
        val monitor = createMonitor()
        runCurrent()

        // Track 1 plays on Slot A with AAC decoder initialized early
        playerStateFlow.value = PlaybackState(
            currentSong = Song(id = "t1", title = "Track 1", artist = "A1", providerId = "jiosaavn"),
            isPlaying = true,
            activeProviderId = "jiosaavn",
            activeAudioSessionId = 101
        )
        runCurrent()
        dispatchDecoderInit(monitor, playerA, "c2.android.aac.decoder", 14L)
        dispatchFormat(
            monitor,
            playerA,
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setAverageBitrate(320_000)
                .setSampleRate(44_100)
                .setChannelCount(2)
                .build()
        )
        assertEquals("Slot A", monitor.pipelineInfo.value.activeSlotName)
        assertEquals("c2.android.aac.decoder", monitor.pipelineInfo.value.decoder.decoderName)
        assertEquals(14L, monitor.pipelineInfo.value.decoder.initializationDurationMs)

        // Track 2 starts on Slot B -> stale Track 1 320kbps AAC telemetry clears before Track 2 format arrives
        every { playerB.audioFormat } returns Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setAverageBitrate(128_000)
            .setSampleRate(48_000)
            .setChannelCount(2)
            .build()

        activePlayerFlow.value = playerB
        playerStateFlow.value = PlaybackState(
            currentSong = Song(id = "t2", title = "Track 2", artist = "A2", providerId = "youtube"),
            isPlaying = true,
            activeProviderId = "youtube",
            activeAudioSessionId = 202
        )
        runCurrent()

        // Late event from stale playerA must be rejected completely
        dispatchFormat(
            monitor,
            playerA,
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setAverageBitrate(320_000)
                .setSampleRate(44_100)
                .setChannelCount(2)
                .build()
        )

        val info = monitor.pipelineInfo.value
        assertEquals("Slot B", info.activeSlotName)
        assertEquals("t2", info.trackId)
        assertEquals("Opus", info.trackInfo.codec)
        assertEquals(128_000, info.trackInfo.averageBitrateBps)
        assertEquals(202, info.dsp.audioSessionId)
    }

    @Test
    fun `DSP distinguishes requested vs attached or failed effects, and reports honest bit-exact status`() = runTest(testDispatcher) {
        every { effectsController.isEnabled } returns true
        every { effectsController.selectedPresetIndex } returns 1
        every { effectsController.presets } returns listOf(
            com.lofiq.feature.equalizer.EqPreset("Flat", listOf(0)),
            com.lofiq.feature.equalizer.EqPreset("Rock", listOf(500))
        )
        every { effectsController.bassBoostStrength } returns 0.5f
        every { effectsController.eqAttachmentStatus } returns EffectAttachmentStatus.FAILED
        every { effectsController.bassBoostAttachmentStatus } returns EffectAttachmentStatus.UNSUPPORTED

        val monitor = createMonitor()
        runCurrent()

        val info = monitor.pipelineInfo.value
        assertTrue(info.dsp.eqPresetDisplay.contains("Attach Failed"))
        assertEquals("Unsupported", info.dsp.bassBoostDisplay)
        assertFalse("Requested-only failed effect must NOT report active FX processing", info.dsp.hasActiveEffects)
        assertFalse(info.dsp.bitExactStatus.contains("Verified Bit-Perfect", ignoreCase = true))

        // When EQ actually attaches -> active FX & Not Bit-Perfect
        every { effectsController.eqAttachmentStatus } returns EffectAttachmentStatus.ATTACHED
        playerStateFlow.value = PlaybackState(
            currentSong = Song(id = "s_dsp", title = "Track", artist = "Artist"),
            isPlaying = true,
            activeAudioSessionId = 555
        )
        runCurrent()
        assertTrue(monitor.pipelineInfo.value.dsp.hasActiveEffects)
        assertEquals("Not Bit-Perfect (DSP Effects Active)", monitor.pipelineInfo.value.dsp.bitExactStatus)
        assertEquals(555, monitor.pipelineInfo.value.dsp.audioSessionId)
    }

    @Test
    fun `USB device capabilities stay distinct from active signal and missing system rate or BT permission reports honestly`() = runTest(testDispatcher) {
        // Return no native sample rate -> must show -1 / Unknown rather than fabricating 48000 Hz
        every { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) } returns null

        val mockUsbDevice = mockk<AudioDeviceInfo>(relaxed = true) {
            every { type } returns AudioDeviceInfo.TYPE_USB_DEVICE
            every { sampleRates } returns intArrayOf(48_000, 96_000)
            every { encodings } returns intArrayOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_FLOAT)
            every { channelCounts } returns intArrayOf(2)
        }
        routeFlow.value = AudioOutputDevice(
            id = "usb_9",
            name = "FiiO KA3 USB DAC",
            subtitle = "USB-C",
            routeType = AudioOutputRouteType.USB_AUDIO,
            rawDeviceInfo = mockUsbDevice
        )
        preferredRouteFlow.value = "usb_9"
        routeApplyOkFlow.value = false

        val monitor = createMonitor()
        runCurrent()

        var info = monitor.pipelineInfo.value
        assertEquals("FiiO KA3 USB DAC", info.output.deviceName)
        assertEquals("Preferred Apply Failed (System Fallback)", info.output.preferredRouteStatus)
        assertTrue(info.output.deviceCapabilitiesSummary.contains("96 kHz"))
        assertEquals("Unknown", info.output.hardwareEncoding)
        assertTrue(info.output.directSupportLabel.contains("No Exclusive USB Driver"))
        assertTrue(info.resampler.resamplerType.contains("Unknown"))
        assertFalse(info.output.isOffloadActive)

        // Switching to Bluetooth without permission -> "Permission Required", playback unaffected, parsed codecs work
        val mockBtDevice = mockk<AudioDeviceInfo>(relaxed = true) {
            every { type } returns AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            every { channelCounts } returns intArrayOf(2)
        }
        preferredRouteFlow.value = "bt_1"
        routeApplyOkFlow.value = true
        routeFlow.value = AudioOutputDevice(
            id = "bt_1",
            name = "Sony XM5",
            subtitle = "Bluetooth",
            routeType = AudioOutputRouteType.BLUETOOTH,
            rawDeviceInfo = mockBtDevice
        )
        runCurrent()

        info = monitor.pipelineInfo.value
        assertTrue(info.output.isBluetooth)
        assertEquals("Preferred Active (Sony XM5)", info.output.preferredRouteStatus)
        assertEquals("Permission Required", info.output.bluetoothCodecName)
        assertEquals("Not Bit-Perfect (Bluetooth Encoding)", info.dsp.bitExactStatus)

        // Verify pure BluetoothCodecConfig parser maps LDAC / AAC / SBC / aptX / LC3 / Opus / Unknown accurately
        @Suppress("DEPRECATION")
        run {
            val (ldacName, ldacDetails) = AudioPipelineMonitor.parseBluetoothCodecConfig(
                codecType = BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC,
                sampleRateMask = BluetoothCodecConfig.SAMPLE_RATE_96000,
                bitsPerSampleMask = BluetoothCodecConfig.BITS_PER_SAMPLE_24,
                channelModeMask = BluetoothCodecConfig.CHANNEL_MODE_STEREO
            )
            assertEquals("LDAC", ldacName)
            assertEquals("96 kHz • 24-bit • Stereo", ldacDetails)

            assertEquals("SBC", AudioPipelineMonitor.parseBluetoothCodecConfig(BluetoothCodecConfig.SOURCE_CODEC_TYPE_SBC, 0, 0, 0).first)
            assertEquals("AAC", AudioPipelineMonitor.parseBluetoothCodecConfig(BluetoothCodecConfig.SOURCE_CODEC_TYPE_AAC, 0, 0, 0).first)
            assertEquals("aptX", AudioPipelineMonitor.parseBluetoothCodecConfig(BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX, 0, 0, 0).first)
            assertEquals("aptX HD", AudioPipelineMonitor.parseBluetoothCodecConfig(BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX_HD, 0, 0, 0).first)
            assertEquals("LC3", AudioPipelineMonitor.parseBluetoothCodecConfig(BluetoothCodecConfig.SOURCE_CODEC_TYPE_LC3, 0, 0, 0).first)
            assertEquals("Opus", AudioPipelineMonitor.parseBluetoothCodecConfig(BluetoothCodecConfig.SOURCE_CODEC_TYPE_OPUS, 0, 0, 0).first)

            val (unkName, _) = AudioPipelineMonitor.parseBluetoothCodecConfig(
                codecType = BluetoothCodecConfig.SOURCE_CODEC_TYPE_INVALID,
                sampleRateMask = BluetoothCodecConfig.SAMPLE_RATE_NONE,
                bitsPerSampleMask = BluetoothCodecConfig.BITS_PER_SAMPLE_NONE,
                channelModeMask = BluetoothCodecConfig.CHANNEL_MODE_NONE
            )
            assertEquals("Unknown Codec", unkName)
        }

        // Verify UI stage builder preserves all 5 stages without omitting BT / DSP / Offload rows
        val stages = buildPipelineStageSpecs(info)
        assertEquals(listOf("TRACK INFO", "DECODER", "RESAMPLER", "DSP", "OUTPUT DEVICE"), stages.map { it.title })
        assertTrue(stages[4].rows.toMap().containsKey("BT Codec"))
        assertEquals(TelemetrySource.UNAVAILABLE, AudioPipelineMonitor.classifyQualityBadge("—", null, -1, -1, "—", false).second)
    }

    @Test
    fun `decoder lifecycle callbacks and codec classification matrix report exact states without fabricating`() = runTest(testDispatcher) {
        val monitor = createMonitor()
        runCurrent()

        val song = Song(id = "f_alac", title = "Acoustic", artist = "Artist")
        playerStateFlow.value = PlaybackState(currentSong = song, isPlaying = true)
        runCurrent()

        val listener = capturedAnalyticsListener!!
        val alacFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_ALAC)
            .setSampleRate(44_100)
            .setChannelCount(2)
            .setAverageBitrate(920_000)
            .build()
        listener.onAudioInputFormatChanged(mockk(relaxed = true), alacFormat, null)
        listener.onAudioDecoderInitialized(mockk(relaxed = true), "c2.android.alac.decoder", 1L, 8L)
        assertEquals("ALAC", monitor.pipelineInfo.value.trackInfo.codec)
        assertEquals("Lossless", monitor.pipelineInfo.value.trackInfo.qualityBadge)
        // Below API 29 (plain JVM test has SDK_INT = 0), never infer Hardware vs Software from name prefix
        assertEquals("Unknown (Unverified on OS)", monitor.pipelineInfo.value.decoder.decoderType)
        assertEquals("Active", monitor.pipelineInfo.value.decoder.rendererState)

        // Decoder released -> Released; Sink error -> Audio Sink Error; Disabled -> Disabled
        listener.onAudioDecoderReleased(mockk(relaxed = true), "c2.android.alac.decoder")
        assertEquals("Released", monitor.pipelineInfo.value.decoder.rendererState)

        listener.onAudioSinkError(mockk(relaxed = true), IllegalStateException("AudioTrack failed"))
        assertEquals("Audio Sink Error", monitor.pipelineInfo.value.decoder.rendererState)

        listener.onAudioDisabled(mockk(relaxed = true), mockk(relaxed = true))
        assertEquals("Disabled", monitor.pipelineInfo.value.decoder.rendererState)

        // Format badge checks across Vorbis / MP3 / Raw PCM Hi-Res (true argument order: codec, isLossless, sampleRateHz, bitrateBps, bitDepth, isOffline)
        assertEquals("Standard", AudioPipelineMonitor.classifyQualityBadge("Vorbis", false, 44_100, 128_000, "—", false).first)
        assertEquals("HQ", AudioPipelineMonitor.classifyQualityBadge("MP3", false, 44_100, 320_000, "—", false).first)
        assertEquals("Hi-Res", AudioPipelineMonitor.classifyQualityBadge("Linear PCM", true, 192_000, -1, "24-bit", false).first)
    }

    @Test
    fun `offload evaluator reports Unknown before format arrives and remains non-offloaded when AudioTrack offload is inactive`() = runTest(testDispatcher) {
        val monitor = createMonitor()
        runCurrent()

        assertEquals("Unknown", monitor.pipelineInfo.value.output.offloadStatus)
        assertNull(monitor.pipelineInfo.value.output.isOffloadSupported)
        assertFalse(monitor.pipelineInfo.value.output.isOffloadActive)
    }
}
