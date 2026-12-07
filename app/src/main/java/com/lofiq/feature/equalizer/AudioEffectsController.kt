package com.lofiq.feature.equalizer

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import com.lofiq.core.audio.dsp.DspBackendMode
import com.lofiq.core.audio.dsp.DspMath
import com.lofiq.core.audio.dsp.DspRenderConfig
import com.lofiq.core.audio.dsp.DspTelemetrySnapshot
import com.lofiq.core.audio.dsp.EqProfile
import com.lofiq.core.audio.dsp.HeadroomEstimate
import com.lofiq.core.audio.dsp.LofiQDspAudioProcessor
import com.lofiq.core.audio.dsp.PersistedDspSettings
import com.lofiq.core.audio.dsp.ReplayGainEvaluation
import com.lofiq.core.audio.dsp.ReplayGainMode
import com.lofiq.core.audio.dsp.ReplayGainParser
import com.lofiq.core.audio.dsp.ReplayGainTags
import com.lofiq.core.audio.dsp.StandardEqPresets
import com.lofiq.core.audio.pipeline.EffectAttachmentStatus
import com.lofiq.core.common.DefaultDispatcherProvider
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.datastore.LofiQPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

data class EqPreset(
    val name: String,
    val bandLevels: List<Int>, // Level in millibels (e.g. -1500..+1500)
    val centerFrequenciesHz: List<Int> = StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ,
    val isCustomUserPreset: Boolean = false
)

/**
 * Single authoritative DSP state & effect-lifecycle coordinator for LofiQ.
 *
 * Architecture:
 *  - Primary engine: Dual per-slot Media3 [LofiQDspAudioProcessor] (`Slot A` + `Slot B`) offering
 *    device-independent 10-band Float64-coefficient EQ, Preamp (`10^(dB/20)`), Low-Shelf Bass Boost,
 *    stereo-gated M/S Stereo Width, independent per-slot ReplayGain / R128 normalization, and
 *    soft-knee clipping protection across both gapless and crossfade transitions.
 *  - Secondary optional mode: [DspBackendMode.DEVICE_NATIVE_EFFECT] attaching Android platform
 *    [Equalizer] / [BassBoost] / [Virtualizer] strictly when explicitly selected, using logarithmic
 *    frequency interpolation so 5-band hardware never truncates 10-band curves, and keeping
 *    software EQ disabled to guarantee zero double-EQ processing.
 *  - Persistence: All controls persist cleanly in [LofiQPreferences] with debounced writes.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Singleton
class AudioEffectsController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: LofiQPreferences? = null,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider()
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)

    var isEnabled by mutableStateOf(false)
        private set

    private val _backendModeState = mutableStateOf(DspBackendMode.PRECISION_FLOAT_10_BAND)
    val backendMode: DspBackendMode get() = _backendModeState.value

    private val _preampDbState = mutableFloatStateOf(0f)
    val preampDb: Float get() = _preampDbState.floatValue

    var bassBoostStrength by mutableFloatStateOf(0f) // 0.0 to 1.0
        private set

    var virtualizerStrength by mutableFloatStateOf(0f) // 0.0 to 1.0
        private set

    private val _replayGainModeState = mutableStateOf(ReplayGainMode.OFF)
    val replayGainMode: ReplayGainMode get() = _replayGainModeState.value

    private val _replayGainPreampDbState = mutableFloatStateOf(0f)
    val replayGainPreampDb: Float get() = _replayGainPreampDbState.floatValue

    private val _replayGainPreventClippingState = mutableStateOf(true)
    val replayGainPreventClipping: Boolean get() = _replayGainPreventClippingState.value

    private val _limiterEnabledState = mutableStateOf(true)
    val limiterEnabled: Boolean get() = _limiterEnabledState.value

    var selectedPresetIndex by mutableIntStateOf(0)
        private set

    var selectedPresetName by mutableStateOf("Flat")
        private set

    val bandFrequencies = mutableStateListOf<Int>().apply {
        addAll(StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ)
    }
    val bandLevels = mutableStateListOf<Int>().apply {
        addAll(List(StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ.size) { 0 })
    }
    var minLevel by mutableIntStateOf(DspMath.dbToMillibels(DspMath.DEFAULT_MIN_GAIN_DB))
        private set
    var maxLevel by mutableIntStateOf(DspMath.dbToMillibels(DspMath.DEFAULT_MAX_GAIN_DB))
        private set

    var eqAttachmentStatus by mutableStateOf(EffectAttachmentStatus.DETACHED)
        private set
    var bassBoostAttachmentStatus by mutableStateOf(EffectAttachmentStatus.DETACHED)
        private set
    var virtualizerAttachmentStatus by mutableStateOf(EffectAttachmentStatus.DETACHED)
        private set
    var attachedBandCount by mutableIntStateOf(StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ.size)
        private set
    var attachedSessionId by mutableIntStateOf(0)
        private set

    var nativeHardwareUnavailableReason by mutableStateOf<String?>(null)
        private set

    var headroomEstimate by mutableStateOf(HeadroomEstimate())
        private set

    var activeReplayGainEvaluation by mutableStateOf(ReplayGainEvaluation())
        private set

    val userPresets = mutableStateListOf<EqProfile>()
    private val _presets = mutableStateListOf<EqPreset>().apply {
        addAll(builtInEqPresets())
    }
    val presets: List<EqPreset> get() = _presets

    private val _dspTelemetrySnapshot = MutableStateFlow(DspTelemetrySnapshot())
    val dspTelemetrySnapshot: StateFlow<DspTelemetrySnapshot> = _dspTelemetrySnapshot.asStateFlow()

    // Dual-slot Media3 AudioProcessors (Slot 0 = Slot A, Slot 1 = Slot B)
    private val slotProcessors = arrayOf(
        LofiQDspAudioProcessor("Slot A"),
        LofiQDspAudioProcessor("Slot B")
    )
    private val slotSessionIds = intArrayOf(0, 0)
    private val slotReplayGainTags = arrayOf<ReplayGainTags?>(null, null)

    @Volatile
    private var activeSlotIndex: Int = 0

    internal interface NativeEqualizerHandle {
        val numberOfBands: Int
        val minLevelMb: Int
        val maxLevelMb: Int
        fun getCenterFreqHz(bandIndex: Int): Int
        fun setBandLevelMb(bandIndex: Int, levelMb: Int)
        fun setEnabled(enabled: Boolean)
        fun release()
    }

    internal interface NativeStrengthEffectHandle {
        val strengthSupported: Boolean
        fun setStrength(perMille: Int)
        fun setEnabled(enabled: Boolean)
        fun release()
    }

    internal data class NativeSessionHandles(
        val equalizer: NativeEqualizerHandle,
        val bassBoost: NativeStrengthEffectHandle?,
        val bassBoostStatus: EffectAttachmentStatus,
        val virtualizer: NativeStrengthEffectHandle?,
        val virtualizerStatus: EffectAttachmentStatus
    )

    // Optional mutually-exclusive Device Native platform AudioEffect handles
    private var nativeEqualizer: NativeEqualizerHandle? = null
    private var nativeBassBoost: NativeStrengthEffectHandle? = null
    private var nativeVirtualizer: NativeStrengthEffectHandle? = null
    private var nativeSessionId: Int = 0

    internal var nativeEffectsFactory: (sessionId: Int) -> NativeSessionHandles = { sessId ->
        createAndroidNativeSessionHandles(sessId)
    }

    private val restoreMutex = Mutex()
    private var persistJob: Job? = null
    @Volatile
    private var restoreCompleted = false
    @Volatile
    private var userMutatedBeforeRestore = false

    init {
        if (preferences != null) {
            scope.launch {
                ensureRestored()
            }
        } else {
            restoreCompleted = true
            pushConfigsToSlots()
            recomputeTelemetryLocked()
        }
    }

    fun getOrCreateSlotProcessor(slotIndex: Int): LofiQDspAudioProcessor {
        val idx = slotIndex.coerceIn(0, 1)
        pushConfigToSingleSlot(idx)
        return slotProcessors[idx]
    }

    suspend fun ensureRestored() {
        val prefs = preferences ?: return
        restoreMutex.withLock {
            if (restoreCompleted) return
            val loaded = runCatching {
                withContext(dispatchers.io) {
                    prefs.dspSettings.first()
                }
            }.getOrNull() ?: PersistedDspSettings()
            if (!userMutatedBeforeRestore) {
                applyRestoredSettings(loaded)
            }
            restoreCompleted = true
        }
    }

    internal suspend fun flushPendingPersistenceForTest() {
        val prefs = preferences ?: return
        persistJob?.cancel()
        persistJob = null
        prefs.saveDspSettings(capturePersistedSnapshot())
    }

    internal fun applyRestoredSettings(loaded: PersistedDspSettings) {
        isEnabled = loaded.isEnabled
        _backendModeState.value = DspBackendMode.entries.firstOrNull { it.name == loaded.backendMode }
            ?: DspBackendMode.PRECISION_FLOAT_10_BAND
        _preampDbState.floatValue = DspMath.sanitizeGainDb(loaded.preampDb, DspMath.MIN_PREAMP_DB, DspMath.MAX_PREAMP_DB)
        bassBoostStrength = loaded.bassBoostStrength.coerceIn(0f, 1f)
        virtualizerStrength = loaded.virtualizerStrength.coerceIn(0f, 1f)
        _replayGainModeState.value = ReplayGainMode.entries.firstOrNull { it.name == loaded.replayGainMode }
            ?: ReplayGainMode.OFF
        _replayGainPreampDbState.floatValue = DspMath.sanitizeGainDb(loaded.replayGainPreampDb, -6f, 6f)
        _replayGainPreventClippingState.value = loaded.replayGainPreventClipping
        _limiterEnabledState.value = loaded.limiterEnabled

        userPresets.clear()
        userPresets.addAll(
            loaded.userPresets
                .take(StandardEqPresets.MAX_USER_PRESETS)
                .map { profile ->
                    val freqs = profile.centerFrequenciesHz.takeIf { it.isNotEmpty() }
                        ?: StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ
                    profile.copy(
                        name = profile.name.trim().take(30),
                        centerFrequenciesHz = freqs,
                        gainsDb = profile.gainsDb.map { DspMath.sanitizeGainDb(it) }
                    )
                }
        )
        rebuildPresetList()

        val targetFreqs = if (backendMode == DspBackendMode.PRECISION_FLOAT_10_BAND) {
            StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ
        } else {
            bandFrequencies.toList().ifEmpty { StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ }
        }
        val sourceFreqs = loaded.bandFrequenciesHz.takeIf { it.size == loaded.bandGainsDb.size && it.isNotEmpty() }
            ?: StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ
        val mappedGains = DspMath.mapGainsByLogFrequency(
            sourceFreqsHz = sourceFreqs,
            sourceGainsDb = loaded.bandGainsDb,
            targetFreqsHz = targetFreqs,
            minDb = DspMath.millibelsToDb(minLevel),
            maxDb = DspMath.millibelsToDb(maxLevel)
        )

        bandFrequencies.clear()
        bandFrequencies.addAll(targetFreqs)
        bandLevels.clear()
        bandLevels.addAll(mappedGains.map { DspMath.dbToMillibels(it) })

        val matchedIdx = presets.indexOfFirst { it.name.equals(loaded.selectedPresetName, ignoreCase = true) }
        selectedPresetName = loaded.selectedPresetName.ifBlank { "Flat" }
        selectedPresetIndex = if (matchedIdx >= 0) matchedIdx else -1

        syncNativeOrSoftwareBackend(forceReattach = false)
        pushConfigsToSlots()
        recomputeTelemetryLocked()
    }

    /**
     * Compatibility entry point retained for callers that bind a single active session ID.
     * Routes directly into active slot synchronization.
     */
    fun attachSession(sessionId: Int) {
        onSlotAudioSessionChanged(activeSlotIndex, sessionId)
    }

    /**
     * Synchronizes DSP state when ExoPlayer assigns/changes an audio session on either Slot A (0) or Slot B (1).
     */
    fun onSlotAudioSessionChanged(slotIndex: Int, sessionId: Int) {
        val idx = slotIndex.coerceIn(0, 1)
        slotSessionIds[idx] = sessionId
        if (idx == activeSlotIndex) {
            attachedSessionId = sessionId
            if (backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT && sessionId != 0 && sessionId != nativeSessionId) {
                attachDeviceNativeEffects(sessionId)
            }
        }
        pushConfigsToSlots()
        recomputeTelemetryLocked()
    }

    /**
     * Switches authoritative telemetry & hardware effect ownership smoothly on Slot A <-> Slot B handovers
     * (crossfade completion or gapless cut) without dropping incoming DSP or resetting profiles.
     */
    fun setActiveSlot(isSlotA: Boolean, sessionId: Int) {
        val nextIdx = if (isSlotA) 0 else 1
        activeSlotIndex = nextIdx
        if (sessionId != 0) {
            slotSessionIds[nextIdx] = sessionId
        }
        attachedSessionId = slotSessionIds[nextIdx]

        if (backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT) {
            val targetSession = slotSessionIds[nextIdx]
            if (targetSession != 0 && targetSession != nativeSessionId) {
                attachDeviceNativeEffects(targetSession)
            }
        }
        pushConfigsToSlots()
        recomputeTelemetryLocked()
    }

    /**
     * Parses genuine embedded loudness metadata (`REPLAYGAIN_*` / `R128_*`) per player slot so
     * outgoing Slot A and incoming crossfade Slot B retain independent ReplayGain normalization.
     */
    fun onSlotTrackChanged(slotIndex: Int, metadata: Metadata? = null, explicitTags: ReplayGainTags? = null) {
        val idx = slotIndex.coerceIn(0, 1)
        val parsed = explicitTags ?: ReplayGainParser.extractFromMediaMetadata(metadata)
        slotReplayGainTags[idx] = parsed
        pushConfigToSingleSlot(idx)
        recomputeTelemetryLocked()
    }

    /** Appends metadata parsed asynchronously during stream demuxing without erasing already discovered tags. */
    fun onSlotMetadataReceived(slotIndex: Int, metadata: Metadata?) {
        val parsed = ReplayGainParser.extractFromMediaMetadata(metadata) ?: return
        val idx = slotIndex.coerceIn(0, 1)
        slotReplayGainTags[idx] = parsed
        pushConfigToSingleSlot(idx)
        recomputeTelemetryLocked()
    }

    fun toggleEnabled(enabled: Boolean) {
        isEnabled = enabled
        syncNativeOrSoftwareBackend(forceReattach = false)
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
    }

    fun setBackendMode(mode: DspBackendMode) {
        if (backendMode == mode) return
        val prevFreqs = bandFrequencies.toList()
        val prevGainsDb = bandLevels.map { DspMath.millibelsToDb(it) }

        _backendModeState.value = mode
        if (mode == DspBackendMode.PRECISION_FLOAT_10_BAND) {
            releaseNativeEffectsOnly()
            nativeHardwareUnavailableReason = null
            minLevel = DspMath.dbToMillibels(DspMath.DEFAULT_MIN_GAIN_DB)
            maxLevel = DspMath.dbToMillibels(DspMath.DEFAULT_MAX_GAIN_DB)
            val mapped = DspMath.mapGainsByLogFrequency(
                sourceFreqsHz = prevFreqs,
                sourceGainsDb = prevGainsDb,
                targetFreqsHz = StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ,
                minDb = DspMath.DEFAULT_MIN_GAIN_DB,
                maxDb = DspMath.DEFAULT_MAX_GAIN_DB
            )
            bandFrequencies.clear()
            bandFrequencies.addAll(StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ)
            bandLevels.clear()
            bandLevels.addAll(mapped.map { DspMath.dbToMillibels(it) })
        } else {
            val activeSess = slotSessionIds[activeSlotIndex].takeIf { it != 0 } ?: attachedSessionId
            if (activeSess != 0) {
                attachDeviceNativeEffects(activeSess, prevFreqs, prevGainsDb)
            } else {
                nativeHardwareUnavailableReason = "Waiting for active audio session to query hardware bands"
            }
        }

        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
    }

    fun setBandLevel(bandIndex: Int, level: Int) {
        if (bandIndex !in bandLevels.indices) return
        val clamped = level.coerceIn(minLevel, maxLevel)
        bandLevels[bandIndex] = clamped

        if (backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT) {
            runCatching { nativeEqualizer?.setBandLevelMb(bandIndex, clamped) }
                .onFailure { LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[DSP] Set native band error: ${it.message}") }
        }
        selectedPresetIndex = -1
        selectedPresetName = "Custom"
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = false)
    }

    fun setBandGainDb(bandIndex: Int, gainDb: Float) {
        val safeDb = DspMath.sanitizeGainDb(
            gainDb,
            DspMath.millibelsToDb(minLevel),
            DspMath.millibelsToDb(maxLevel)
        )
        setBandLevel(bandIndex, DspMath.dbToMillibels(safeDb))
    }

    fun applyPreset(index: Int) {
        if (index !in presets.indices) return
        val preset = presets[index]
        applyPresetInternal(preset, index)
    }

    fun applyPresetByName(name: String): Boolean {
        val idx = presets.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (idx < 0) return false
        applyPresetInternal(presets[idx], idx)
        return true
    }

    private fun applyPresetInternal(preset: EqPreset, index: Int) {
        selectedPresetIndex = index
        selectedPresetName = preset.name

        val sourceGainsDb = preset.bandLevels.map { DspMath.millibelsToDb(it) }
        val targetFreqs = bandFrequencies.toList()
        val mappedDb = DspMath.mapGainsByLogFrequency(
            sourceFreqsHz = preset.centerFrequenciesHz,
            sourceGainsDb = sourceGainsDb,
            targetFreqsHz = targetFreqs,
            minDb = DspMath.millibelsToDb(minLevel),
            maxDb = DspMath.millibelsToDb(maxLevel)
        )
        for (i in mappedDb.indices) {
            if (i < bandLevels.size) {
                val mb = DspMath.dbToMillibels(mappedDb[i]).coerceIn(minLevel, maxLevel)
                bandLevels[i] = mb
                if (backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT) {
                    runCatching { nativeEqualizer?.setBandLevelMb(i, mb) }
                }
            }
        }
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
    }

    fun saveCustomPreset(rawName: String): Boolean {
        val cleanName = rawName.replace(Regex("[\\t\\r\\n]+"), " ").trim().take(30)
        if (cleanName.isBlank()) return false
        if (StandardEqPresets.BUILT_IN.any { it.name.equals(cleanName, ignoreCase = true) }) {
            return false
        }

        val currentProfile = EqProfile(
            name = cleanName,
            centerFrequenciesHz = bandFrequencies.toList(),
            gainsDb = bandLevels.map { DspMath.millibelsToDb(it) },
            isBuiltIn = false
        )
        val existingIdx = userPresets.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) }
        if (existingIdx >= 0) {
            userPresets[existingIdx] = currentProfile
        } else {
            if (userPresets.size >= StandardEqPresets.MAX_USER_PRESETS) {
                userPresets.removeAt(0)
            }
            userPresets.add(currentProfile)
        }
        rebuildPresetList()
        val newIdx = presets.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) }
        selectedPresetIndex = newIdx
        selectedPresetName = cleanName
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
        return true
    }

    fun deleteCustomPreset(name: String): Boolean {
        val removed = userPresets.removeAll { it.name.equals(name, ignoreCase = true) }
        if (!removed) return false
        rebuildPresetList()
        if (selectedPresetName.equals(name, ignoreCase = true)) {
            selectedPresetIndex = -1
            selectedPresetName = "Custom"
        } else {
            selectedPresetIndex = presets.indexOfFirst { it.name.equals(selectedPresetName, ignoreCase = true) }
        }
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
        return true
    }

    fun setPreampDb(gainDb: Float) {
        _preampDbState.floatValue = DspMath.sanitizeGainDb(gainDb, DspMath.MIN_PREAMP_DB, DspMath.MAX_PREAMP_DB)
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = false)
    }

    fun setBassBoost(strength: Float) {
        bassBoostStrength = if (strength.isNaN() || strength.isInfinite()) 0f else strength.coerceIn(0f, 1f)
        if (backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT) {
            runCatching {
                nativeBassBoost?.takeIf { it.strengthSupported }
                    ?.setStrength((bassBoostStrength * 1000).toInt())
            }.onFailure { LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[DSP] Set native bass boost error: ${it.message}") }
        }
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = false)
    }

    fun setVirtualizer(strength: Float) {
        virtualizerStrength = if (strength.isNaN() || strength.isInfinite()) 0f else strength.coerceIn(0f, 1f)
        if (backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT) {
            runCatching {
                nativeVirtualizer?.takeIf { it.strengthSupported }
                    ?.setStrength((virtualizerStrength * 1000).toInt())
            }.onFailure { LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[DSP] Set native virtualizer error: ${it.message}") }
        }
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = false)
    }

    fun setReplayGainMode(mode: ReplayGainMode) {
        _replayGainModeState.value = mode
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
    }

    fun setReplayGainPreampDb(gainDb: Float) {
        _replayGainPreampDbState.floatValue = DspMath.sanitizeGainDb(gainDb, -6f, 6f)
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = false)
    }

    fun setReplayGainPreventClipping(prevent: Boolean) {
        _replayGainPreventClippingState.value = prevent
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
    }

    fun setLimiterEnabled(enabled: Boolean) {
        _limiterEnabledState.value = enabled
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
    }

    fun resetAllDspToFlat() {
        applyPreset(0)
        _preampDbState.floatValue = 0f
        bassBoostStrength = 0f
        virtualizerStrength = 0f
        if (backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT) {
            runCatching { nativeBassBoost?.takeIf { it.strengthSupported }?.setStrength(0) }
            runCatching { nativeVirtualizer?.takeIf { it.strengthSupported }?.setStrength(0) }
        }
        pushConfigsToSlots()
        recomputeTelemetryLocked()
        schedulePersist(immediate = true)
    }

    fun getCurrentBandGainsDb(): List<Float> = bandLevels.map { DspMath.millibelsToDb(it) }

    fun isEqualizerEnabled(): Boolean = isEnabled
    fun isBassBoostEnabled(): Boolean = isEnabled && bassBoostStrength > 0.005f
    fun isVirtualizerEnabled(): Boolean = isEnabled && virtualizerStrength > 0.005f
    fun getCurrentPresetName(): String =
        presets.getOrNull(selectedPresetIndex)?.name ?: selectedPresetName

    fun isEffectivelyProcessingAnyPcm(): Boolean {
        return !buildRenderConfigForSlot(activeSlotIndex).isEffectivelyBypassed
    }

    fun release() {
        persistJob?.cancel()
        releaseNativeEffectsOnly()
        slotSessionIds[0] = 0
        slotSessionIds[1] = 0
        slotReplayGainTags[0] = null
        slotReplayGainTags[1] = null
        attachedSessionId = 0
        eqAttachmentStatus = EffectAttachmentStatus.DETACHED
        bassBoostAttachmentStatus = EffectAttachmentStatus.DETACHED
        virtualizerAttachmentStatus = EffectAttachmentStatus.DETACHED
        attachedBandCount = 0
        recomputeTelemetryLocked()
    }

    private fun releaseNativeEffectsOnly() {
        runCatching { nativeEqualizer?.release() }
        runCatching { nativeBassBoost?.release() }
        runCatching { nativeVirtualizer?.release() }
        nativeEqualizer = null
        nativeBassBoost = null
        nativeVirtualizer = null
        nativeSessionId = 0
    }

    private fun syncNativeOrSoftwareBackend(forceReattach: Boolean) {
        if (backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT) {
            val activeSess = slotSessionIds[activeSlotIndex].takeIf { it != 0 } ?: attachedSessionId
            if (activeSess != 0 && (forceReattach || nativeEqualizer == null || nativeSessionId != activeSess)) {
                attachDeviceNativeEffects(activeSess)
            } else {
                runCatching {
                    nativeEqualizer?.setEnabled(isEnabled)
                    nativeBassBoost?.setEnabled(isEnabled)
                    nativeVirtualizer?.setEnabled(isEnabled)
                }
            }
        } else {
            releaseNativeEffectsOnly()
        }
    }

    @Suppress("DEPRECATION")
    private fun createAndroidNativeSessionHandles(sessionId: Int): NativeSessionHandles {
        val eq = Equalizer(0, sessionId)
        val eqHandle = object : NativeEqualizerHandle {
            override val numberOfBands: Int = eq.numberOfBands.toInt()
            override val minLevelMb: Int = eq.bandLevelRange[0].toInt()
            override val maxLevelMb: Int = eq.bandLevelRange[1].toInt()
            override fun getCenterFreqHz(bandIndex: Int): Int = eq.getCenterFreq(bandIndex.toShort()) / 1000
            override fun setBandLevelMb(bandIndex: Int, levelMb: Int) {
                eq.setBandLevel(bandIndex.toShort(), levelMb.toShort())
            }
            override fun setEnabled(enabled: Boolean) {
                eq.enabled = enabled
            }
            override fun release() {
                eq.release()
            }
        }
        val bb = runCatching { BassBoost(0, sessionId) }.getOrNull()
        val bbHandle = bb?.let { effect ->
            object : NativeStrengthEffectHandle {
                override val strengthSupported: Boolean = effect.strengthSupported
                override fun setStrength(perMille: Int) {
                    effect.setStrength(perMille.toShort())
                }
                override fun setEnabled(enabled: Boolean) {
                    effect.enabled = enabled
                }
                override fun release() {
                    effect.release()
                }
            }
        }
        val bbStatus = when {
            bb == null -> EffectAttachmentStatus.FAILED
            !bb.strengthSupported -> EffectAttachmentStatus.UNSUPPORTED
            !isEnabled -> EffectAttachmentStatus.DETACHED
            else -> EffectAttachmentStatus.ATTACHED
        }
        val virt = runCatching { Virtualizer(0, sessionId) }.getOrNull()
        val virtHandle = virt?.let { effect ->
            object : NativeStrengthEffectHandle {
                override val strengthSupported: Boolean = effect.strengthSupported
                override fun setStrength(perMille: Int) {
                    effect.setStrength(perMille.toShort())
                }
                override fun setEnabled(enabled: Boolean) {
                    effect.enabled = enabled
                }
                override fun release() {
                    effect.release()
                }
            }
        }
        val virtStatus = when {
            virt == null -> EffectAttachmentStatus.FAILED
            !virt.strengthSupported -> EffectAttachmentStatus.UNSUPPORTED
            !isEnabled -> EffectAttachmentStatus.DETACHED
            else -> EffectAttachmentStatus.ATTACHED
        }
        return NativeSessionHandles(
            equalizer = eqHandle,
            bassBoost = bbHandle,
            bassBoostStatus = bbStatus,
            virtualizer = virtHandle,
            virtualizerStatus = virtStatus
        )
    }

    private fun attachDeviceNativeEffects(
        sessionId: Int,
        fallbackFreqs: List<Int> = bandFrequencies.toList(),
        fallbackGainsDb: List<Float> = bandLevels.map { DspMath.millibelsToDb(it) }
    ) {
        if (sessionId == 0) return
        releaseNativeEffectsOnly()
        nativeSessionId = sessionId
        try {
            val handles = nativeEffectsFactory(sessionId)
            val eq = handles.equalizer
            eq.setEnabled(isEnabled)
            nativeEqualizer = eq
            nativeHardwareUnavailableReason = null
            minLevel = eq.minLevelMb
            maxLevel = eq.maxLevelMb
            val numBands = eq.numberOfBands
            val hwFreqs = (0 until numBands).map { i -> eq.getCenterFreqHz(i) }
            val mappedDb = DspMath.mapGainsByLogFrequency(
                sourceFreqsHz = fallbackFreqs,
                sourceGainsDb = fallbackGainsDb,
                targetFreqsHz = hwFreqs,
                minDb = DspMath.millibelsToDb(minLevel),
                maxDb = DspMath.millibelsToDb(maxLevel)
            )
            bandFrequencies.clear()
            bandFrequencies.addAll(hwFreqs)
            bandLevels.clear()
            for (i in 0 until numBands) {
                val targetMb = DspMath.dbToMillibels(mappedDb.getOrElse(i) { 0f }).coerceIn(minLevel, maxLevel)
                runCatching { eq.setBandLevelMb(i, targetMb) }
                bandLevels.add(targetMb)
            }
            eqAttachmentStatus = if (isEnabled) EffectAttachmentStatus.ATTACHED else EffectAttachmentStatus.DETACHED

            nativeBassBoost = handles.bassBoost?.apply {
                setEnabled(isEnabled)
                if (strengthSupported) setStrength((bassBoostStrength * 1000).toInt())
            }
            bassBoostAttachmentStatus = if (isEnabled) handles.bassBoostStatus else EffectAttachmentStatus.DETACHED

            nativeVirtualizer = handles.virtualizer?.apply {
                setEnabled(isEnabled)
                if (strengthSupported) setStrength((virtualizerStrength * 1000).toInt())
            }
            virtualizerAttachmentStatus = if (isEnabled) handles.virtualizerStatus else EffectAttachmentStatus.DETACHED
        } catch (e: Exception) {
            nativeHardwareUnavailableReason = "Device native Equalizer rejected session ($sessionId): ${e.message}"
            eqAttachmentStatus = EffectAttachmentStatus.FAILED
            bassBoostAttachmentStatus = EffectAttachmentStatus.FAILED
            virtualizerAttachmentStatus = EffectAttachmentStatus.FAILED
            LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[DSP] Native Equalizer attach failed: ${e.message}")
        }
    }

    private fun pushConfigsToSlots() {
        pushConfigToSingleSlot(0)
        pushConfigToSingleSlot(1)
    }

    private fun pushConfigToSingleSlot(slotIdx: Int) {
        slotProcessors[slotIdx].updateConfig(buildRenderConfigForSlot(slotIdx))
    }

    private fun buildRenderConfigForSlot(slotIdx: Int): DspRenderConfig {
        val rgEval = ReplayGainParser.evaluateReplayGain(
            tags = slotReplayGainTags[slotIdx],
            mode = replayGainMode,
            replayGainPreampDb = replayGainPreampDb,
            preventClipping = replayGainPreventClipping
        )
        val useSoftwareEqAndFx = backendMode == DspBackendMode.PRECISION_FLOAT_10_BAND
        return DspRenderConfig(
            isEqEnabled = isEnabled,
            applySoftwareEqAndEffects = useSoftwareEqAndFx,
            bandFrequenciesHz = bandFrequencies.toIntArray(),
            bandGainsDb = bandLevels.map { DspMath.millibelsToDb(it) }.toFloatArray(),
            preampDb = preampDb,
            bassBoostStrength = bassBoostStrength,
            virtualizerStrength = virtualizerStrength,
            replayGainDb = rgEval.appliedGainDb,
            limiterEnabled = limiterEnabled
        )
    }

    private fun recomputeTelemetryLocked() {
        val activeSlot = activeSlotIndex.coerceIn(0, 1)
        val processor = slotProcessors[activeSlot]
        val chCount = processor.observedChannelCount()
        val sr = processor.observedSampleRateHz()

        val rgEval = ReplayGainParser.evaluateReplayGain(
            tags = slotReplayGainTags[activeSlot],
            mode = replayGainMode,
            replayGainPreampDb = replayGainPreampDb,
            preventClipping = replayGainPreventClipping
        )
        activeReplayGainEvaluation = rgEval

        val gainsDb = bandLevels.map { DspMath.millibelsToDb(it) }
        val limiterTriggered = processor.wasLimiterTriggeredRecently()
        headroomEstimate = DspMath.computeConservativeHeadroom(
            isEnabled = isEnabled,
            bandGainsDb = gainsDb,
            preampDb = preampDb,
            bassBoostStrength = bassBoostStrength,
            replayGainAppliedDb = rgEval.appliedGainDb,
            virtualizerStrength = virtualizerStrength,
            limiterEnabled = limiterEnabled,
            limiterTriggeredRecently = limiterTriggered
        )

        if (backendMode == DspBackendMode.PRECISION_FLOAT_10_BAND) {
            attachedBandCount = bandFrequencies.size
            eqAttachmentStatus = if (isEnabled) EffectAttachmentStatus.ATTACHED else EffectAttachmentStatus.DETACHED
            bassBoostAttachmentStatus = when {
                !isEnabled || bassBoostStrength <= 0.005f -> EffectAttachmentStatus.DETACHED
                else -> EffectAttachmentStatus.ATTACHED
            }
            virtualizerAttachmentStatus = when {
                !isEnabled || virtualizerStrength <= 0.005f -> EffectAttachmentStatus.DETACHED
                chCount == 1 -> EffectAttachmentStatus.UNSUPPORTED
                chCount > 2 -> EffectAttachmentStatus.UNSUPPORTED
                else -> EffectAttachmentStatus.ATTACHED
            }
        } else {
            attachedBandCount = bandFrequencies.size
            val hasSession = slotSessionIds[activeSlot] != 0
            if (!hasSession) {
                eqAttachmentStatus = EffectAttachmentStatus.DETACHED
                bassBoostAttachmentStatus = EffectAttachmentStatus.DETACHED
                virtualizerAttachmentStatus = EffectAttachmentStatus.DETACHED
            } else if (nativeEqualizer == null && nativeHardwareUnavailableReason != null) {
                eqAttachmentStatus = EffectAttachmentStatus.FAILED
                bassBoostAttachmentStatus = EffectAttachmentStatus.FAILED
                virtualizerAttachmentStatus = EffectAttachmentStatus.FAILED
            } else if (!isEnabled && eqAttachmentStatus == EffectAttachmentStatus.ATTACHED) {
                eqAttachmentStatus = EffectAttachmentStatus.DETACHED
            }
        }

        val spatialLabel = when {
            backendMode == DspBackendMode.DEVICE_NATIVE_EFFECT -> "Device Virtualizer"
            chCount == 1 -> "Mono Track (Widening Bypassed)"
            chCount > 2 -> "Multichannel ($chCount ch — M/S Stereo Only)"
            else -> "Stereo Widening (M/S)"
        }

        _dspTelemetrySnapshot.value = DspTelemetrySnapshot(
            backendMode = backendMode,
            isEnabled = isEnabled,
            selectedPresetName = getCurrentPresetName(),
            activeBandCount = attachedBandCount,
            preampDb = preampDb,
            bassBoostPercent = (bassBoostStrength * 100).toInt(),
            virtualizerPercent = (virtualizerStrength * 100).toInt(),
            eqAttachmentStatus = eqAttachmentStatus,
            bassBoostAttachmentStatus = bassBoostAttachmentStatus,
            virtualizerAttachmentStatus = virtualizerAttachmentStatus,
            spatialModeLabel = spatialLabel,
            replayGainEvaluation = rgEval,
            headroomEstimate = headroomEstimate,
            activeAudioSessionId = attachedSessionId,
            activeSlotName = if (activeSlot == 0) "Slot A" else "Slot B",
            slotProcessingSampleRateHz = sr,
            slotChannelCount = chCount,
            isDspActivelyTransformingPcm = processor.isEffectivelyTransformingAudio()
        )
    }

    private fun capturePersistedSnapshot(): PersistedDspSettings = PersistedDspSettings(
        isEnabled = isEnabled,
        backendMode = backendMode.name,
        selectedPresetName = getCurrentPresetName(),
        bandFrequenciesHz = bandFrequencies.toList(),
        bandGainsDb = bandLevels.map { DspMath.millibelsToDb(it) },
        preampDb = preampDb,
        bassBoostStrength = bassBoostStrength,
        virtualizerStrength = virtualizerStrength,
        replayGainMode = replayGainMode.name,
        replayGainPreampDb = replayGainPreampDb,
        replayGainPreventClipping = replayGainPreventClipping,
        limiterEnabled = limiterEnabled,
        userPresets = userPresets.toList()
    )

    private fun schedulePersist(immediate: Boolean) {
        userMutatedBeforeRestore = true
        val prefs = preferences ?: return
        val snapshot = capturePersistedSnapshot()
        persistJob?.cancel()
        persistJob = scope.launch(dispatchers.io) {
            if (!immediate) delay(250L)
            runCatching { prefs.saveDspSettings(snapshot) }
                .onFailure { LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DSP] Failed to persist settings: ${it.message}") }
        }
    }

    private fun rebuildPresetList() {
        _presets.clear()
        _presets.addAll(builtInEqPresets())
        userPresets.forEach { profile ->
            _presets.add(
                EqPreset(
                    name = profile.name,
                    bandLevels = profile.gainsDb.map { DspMath.dbToMillibels(it) },
                    centerFrequenciesHz = profile.centerFrequenciesHz,
                    isCustomUserPreset = true
                )
            )
        }
    }

    private fun builtInEqPresets(): List<EqPreset> = StandardEqPresets.BUILT_IN.map { profile ->
        EqPreset(
            name = profile.name,
            bandLevels = profile.gainsDb.map { DspMath.dbToMillibels(it) },
            centerFrequenciesHz = profile.centerFrequenciesHz,
            isCustomUserPreset = false
        )
    }
}
