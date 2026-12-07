package com.lofiq.feature.equalizer

import android.content.Context
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import com.lofiq.core.audio.dsp.DspBackendMode
import com.lofiq.core.audio.dsp.DspMath
import com.lofiq.core.audio.dsp.PersistedDspSettings
import com.lofiq.core.audio.dsp.ReplayGainMode
import com.lofiq.core.audio.pipeline.EffectAttachmentStatus
import com.lofiq.core.common.AudioOutputDevice
import com.lofiq.core.common.AudioOutputRouteType
import com.lofiq.core.common.AudioRoutingManager
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.PlaybackState
import com.lofiq.core.model.Song
import com.lofiq.feature.player.pipeline.buildPipelineStageSpecs
import com.lofiq.playback.engine.AudioPipelineMonitor
import com.lofiq.playback.engine.PlaybackEngine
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class Fix24EffectsControllerAndPersistenceTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = testDispatcher
        override val io: CoroutineDispatcher = testDispatcher
        override val default: CoroutineDispatcher = testDispatcher
        override val unconfined: CoroutineDispatcher = testDispatcher
    }

    private lateinit var tempDir: File
    private lateinit var context: Context
    private lateinit var audioManager: AudioManager
    private lateinit var prefs: LofiQPreferences

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("lofiq_fix24_prefs_").toFile()
        context = mockk(relaxed = true)
        audioManager = mockk(relaxed = true)
        every { context.filesDir } returns tempDir
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager
        every { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) } returns "48000"
        every { audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER) } returns "960"
        prefs = LofiQPreferences(context)
    }

    @After
    fun tearDown() = runTest(testDispatcher) {
        prefs.closeStoreForTest()
        tempDir.deleteRecursively()
    }

    @Test
    fun `equalizer enabled state custom preset preamp bass boost width and ReplayGain persist cleanly across restarts`() = runTest(testDispatcher) {
        val controller1 = AudioEffectsController(context, prefs, testDispatchers)
        controller1.ensureRestored()
        runCurrent()

        controller1.toggleEnabled(true)
        controller1.applyPreset(1) // Bass Boost
        controller1.setBandGainDb(5, 4.5f) // Tweaks into Custom
        assertTrue(controller1.saveCustomPreset("Night Studio"))
        controller1.setPreampDb(-2.5f)
        controller1.setBassBoost(0.65f)
        controller1.setVirtualizer(0.40f)
        controller1.setReplayGainMode(ReplayGainMode.ALBUM)
        controller1.setReplayGainPreventClipping(false)
        controller1.setLimiterEnabled(true)

        controller1.flushPendingPersistenceForTest()

        // Create second instance simulating cold app restart reading same DataStore
        val controller2 = AudioEffectsController(context, prefs, testDispatchers)
        controller2.ensureRestored()
        runCurrent()

        assertTrue("Enabled state must persist across restarts", controller2.isEnabled)
        assertEquals("Night Studio", controller2.getCurrentPresetName())
        assertEquals(4.5f, controller2.getCurrentBandGainsDb()[5], 0.05f)
        assertEquals(-2.5f, controller2.preampDb, 0.05f)
        assertEquals(0.65f, controller2.bassBoostStrength, 0.01f)
        assertEquals(0.40f, controller2.virtualizerStrength, 0.01f)
        assertEquals(ReplayGainMode.ALBUM, controller2.replayGainMode)
        assertFalse(controller2.replayGainPreventClipping)
        assertTrue(controller2.userPresets.any { it.name == "Night Studio" })
    }

    @Test
    fun `legacy EQUALIZER_ENABLED preference migrates safely and disabled state stays disabled`() = runTest(testDispatcher) {
        prefs.setEqualizerEnabled(true)
        val controller = AudioEffectsController(context, prefs, testDispatchers)
        controller.ensureRestored()
        runCurrent()
        assertTrue(controller.isEnabled)

        controller.toggleEnabled(false)
        controller.flushPendingPersistenceForTest()

        val restarted = AudioEffectsController(context, prefs, testDispatchers)
        restarted.ensureRestored()
        runCurrent()
        assertFalse("Disabled EQ must stay disabled after restart", restarted.isEnabled)
    }

    @Test
    fun `dual player slots maintain independent ReplayGain metadata and synchronize cleanly on handover`() = runTest(testDispatcher) {
        val controller = AudioEffectsController(context, null, testDispatchers)
        controller.toggleEnabled(true)
        controller.applyPresetByName("Vocal")
        controller.setReplayGainMode(ReplayGainMode.TRACK)

        // Configure Slot A (session 101) with Track A (-6.0 dB) and preloaded Slot B (session 202) with Track B (+2.5 dB)
        val slotA = controller.getOrCreateSlotProcessor(0)
        val slotB = controller.getOrCreateSlotProcessor(1)
        slotA.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        slotB.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))

        controller.onSlotAudioSessionChanged(0, 101)
        controller.onSlotAudioSessionChanged(1, 202)
        controller.onSlotTrackChanged(
            slotIndex = 0,
            metadata = Metadata(TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", listOf("-6.0 dB")))
        )
        controller.onSlotTrackChanged(
            slotIndex = 1,
            metadata = Metadata(TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", listOf("+2.5 dB")))
        )

        assertEquals(101, controller.attachedSessionId)
        assertEquals("Slot A", controller.dspTelemetrySnapshot.value.activeSlotName)
        assertEquals(-6.0f, controller.activeReplayGainEvaluation.appliedGainDb, 0.05f)
        assertTrue(slotA.isEffectivelyTransformingAudio())
        assertTrue(slotB.isEffectivelyTransformingAudio())

        // Promote Slot B on handover -> preserves EQ preset & session #202 switches ReplayGain immediately to +2.5 dB
        controller.setActiveSlot(isSlotA = false, sessionId = 202)
        assertEquals(202, controller.attachedSessionId)
        assertEquals("Slot B", controller.dspTelemetrySnapshot.value.activeSlotName)
        assertEquals(2.5f, controller.activeReplayGainEvaluation.appliedGainDb, 0.05f)
        assertEquals("Vocal", controller.getCurrentPresetName())

        // Clearing Slot B metadata for next untagged track removes stale ReplayGain cleanly
        controller.onSlotTrackChanged(1, null)
        assertFalse(controller.activeReplayGainEvaluation.isAvailable)
        assertEquals(0f, controller.activeReplayGainEvaluation.appliedGainDb, 0.01f)
    }

    @Test
    fun `switching to 5-band Device Native backend adapts 10-band curve by log frequency without truncation`() = runTest(testDispatcher) {
        val hwFreqsHz = listOf(60, 230, 910, 3600, 14000)
        val writtenBandLevelsMb = IntArray(5)

        val controller = AudioEffectsController(context, null, testDispatchers)
        controller.nativeEffectsFactory = { _ ->
            AudioEffectsController.NativeSessionHandles(
                equalizer = object : AudioEffectsController.NativeEqualizerHandle {
                    override val numberOfBands: Int = 5
                    override val minLevelMb: Int = -1500
                    override val maxLevelMb: Int = 1500
                    override fun getCenterFreqHz(bandIndex: Int): Int = hwFreqsHz[bandIndex]
                    override fun setBandLevelMb(bandIndex: Int, levelMb: Int) {
                        writtenBandLevelsMb[bandIndex] = levelMb
                    }
                    override fun setEnabled(enabled: Boolean) = Unit
                    override fun release() = Unit
                },
                bassBoost = null,
                bassBoostStatus = EffectAttachmentStatus.UNSUPPORTED,
                virtualizer = null,
                virtualizerStatus = EffectAttachmentStatus.UNSUPPORTED
            )
        }
        controller.toggleEnabled(true)
        controller.applyPresetByName("Rock")
        controller.onSlotAudioSessionChanged(0, 777)

        controller.setBackendMode(DspBackendMode.DEVICE_NATIVE_EFFECT)
        assertEquals(5, controller.bandFrequencies.size)
        assertEquals(hwFreqsHz, controller.bandFrequencies.toList())
        // 14 kHz band must receive adapted positive treble boost from 8k/16k bands rather than zero/truncated!
        assertTrue("Native 14 kHz band must preserve Rock treble boost", DspMath.millibelsToDb(writtenBandLevelsMb[4]) > 3.0f)
        assertEquals(EffectAttachmentStatus.UNSUPPORTED, controller.bassBoostAttachmentStatus)
        assertEquals(EffectAttachmentStatus.UNSUPPORTED, controller.virtualizerAttachmentStatus)

        // Switching back to Precision Float restores 10 bands smoothly without resetting state
        controller.setBackendMode(DspBackendMode.PRECISION_FLOAT_10_BAND)
        assertEquals(10, controller.bandFrequencies.size)
        assertEquals(EffectAttachmentStatus.ATTACHED, controller.eqAttachmentStatus)
    }

    @Test
    fun `mono audio safely marks M-S stereo widening unsupported while pipeline reflects truthful DSP telemetry`() = runTest(testDispatcher) {
        val controller = AudioEffectsController(context, null, testDispatchers)
        controller.toggleEnabled(true)
        controller.setPreampDb(1.5f)
        controller.setBassBoost(0.5f)
        controller.setVirtualizer(0.8f)

        val slotA = controller.getOrCreateSlotProcessor(0)
        slotA.configure(AudioProcessor.AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT))
        controller.setReplayGainMode(ReplayGainMode.TRACK)
        controller.onSlotAudioSessionChanged(0, 808)
        controller.onSlotTrackChanged(
            0,
            Metadata(TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", listOf("-3.5 dB")))
        )

        assertEquals(EffectAttachmentStatus.UNSUPPORTED, controller.virtualizerAttachmentStatus)
        assertTrue(controller.dspTelemetrySnapshot.value.spatialModeLabel.contains("Mono", ignoreCase = true))

        val mockPlayer = mockk<androidx.media3.exoplayer.ExoPlayer>(relaxed = true)
        every { mockPlayer.playbackParameters } returns androidx.media3.common.PlaybackParameters.DEFAULT
        val playbackEngine = mockk<PlaybackEngine>(relaxed = true)
        every { playbackEngine.activePlayerFlow } returns MutableStateFlow(mockPlayer)
        every { playbackEngine.playerState } returns MutableStateFlow(
            PlaybackState(currentSong = Song("s1", "Track", "Artist"), activeAudioSessionId = 808, isPlaying = true)
        )
        every { playbackEngine.isSlotAActiveNow() } returns true
        every { playbackEngine.currentMasterVolumeScale() } returns 1.0f

        val routingManager = mockk<AudioRoutingManager>(relaxed = true)
        every { routingManager.currentRoute } returns MutableStateFlow(
            AudioOutputDevice("sp", "Speaker", "Built-in", AudioOutputRouteType.PHONE_SPEAKER)
        )

        val monitor = AudioPipelineMonitor(context, playbackEngine, routingManager, controller, testDispatchers)
        runCurrent()

        val info = monitor.pipelineInfo.value
        assertEquals("10-Band Float32 DSP", info.dsp.backendLabel)
        assertEquals("+1.5 dB", info.dsp.preampDisplay)
        assertTrue(info.dsp.replayGainDisplay.contains("-3.50 dB"))
        assertTrue(info.dsp.stereoExpandDisplay.contains("Mono", ignoreCase = true))
        val dspRows = buildPipelineStageSpecs(info)[3].rows.toMap()
        assertNotNull(dspRows["Preamp"])
        assertNotNull(dspRows["ReplayGain"])
        assertNotNull(dspRows["Protection"])
    }

    @Test
    fun `failed native attachment marks FAILED safely without duplicate software EQ, and release cleans session handles`() = runTest(testDispatcher) {
        val controller = AudioEffectsController(context, null, testDispatchers)
        controller.nativeEffectsFactory = { _ -> throw UnsupportedOperationException("HAL init failed") }

        controller.toggleEnabled(true)
        controller.applyPresetByName("Pop")
        controller.onSlotAudioSessionChanged(0, 505)
        controller.setBackendMode(DspBackendMode.DEVICE_NATIVE_EFFECT)

        assertEquals(EffectAttachmentStatus.FAILED, controller.eqAttachmentStatus)
        assertNotNull(controller.nativeHardwareUnavailableReason)
        // Software Media3 EQ must remain mutually exclusive (not run duplicate software EQ) in Device Native mode
        val slot0 = controller.getOrCreateSlotProcessor(0)
        slot0.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        assertFalse("Device Native mode must never apply software EQ simultaneously", slot0.isEffectivelyTransformingAudio())

        controller.release()
        assertEquals(0, controller.attachedSessionId)
        assertEquals(EffectAttachmentStatus.DETACHED, controller.eqAttachmentStatus)
        assertEquals(EffectAttachmentStatus.DETACHED, controller.bassBoostAttachmentStatus)
        assertEquals(EffectAttachmentStatus.DETACHED, controller.virtualizerAttachmentStatus)
    }
}
