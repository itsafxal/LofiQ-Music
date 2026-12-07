# FIX 24: Equalizer, DSP Architecture, ReplayGain & Persistent Audio Effects Report

**Date**: 2026-12-06  
**Status**: Completed (Automated Compilation, Mathematical Signal Tests & Unit/Integration Suites Verified; Physical Hardware QA Deferred to Phase Group F)  
**Scope**: `LofiQPreferences`, `core/audio/dsp/*` (`DspModels`, `DspMath`, `ReplayGainParser`, `LofiQDspAudioProcessor`), `AudioEffectsController`, `PlaybackModule`, `PlaybackEngine`, `MainScreen`, `AudioPipelineInfo`, `AudioPipelineMonitor`, `AudioPipelineDialog`, `EqualizerScreen`, `EqualizerBottomSheet`, `EqCurveVisualizer`.

---

## 1. Original Audit Findings & Confirmed Root Causes

1. **Zero Audio Effects Persistence (`LofiQPreferences.kt`, `AudioEffectsController.kt`)**:
   - `PreferencesKeys.EQUALIZER_ENABLED` existed in `LofiQPreferences.kt` with zero readers or writers, and no keys existed for preset selection, custom bands, Preamp, Bass Boost, Virtualizer, ReplayGain, or limiter configuration.
2. **Silent Preset Truncation (`AudioEffectsController.kt`)**:
   - Built-in presets stored 10 bare millibel values without center frequencies; on 5-band Android `Equalizer` devices (`[60, 230, 910, 3600, 14000] Hz`), `applyPreset` discarded bands `5..9` and misaligned bands `0..4`.
3. **Broken Dual-Slot & Audio Session Lifecycle (`MainScreen.kt`, `PlaybackEngine.kt`, `AudioEffectsController.kt`)**:
   - `AudioEffectsController.attachSession` ran only inside `MainScreen`'s `LaunchedEffect(currentSong?.id)`, ignoring preloaded incoming crossfade players (`Slot B`), missing `onAudioSessionIdChanged`, and dropping outgoing/incoming continuity.
4. **Missing Gain Management, Headroom, ReplayGain & Clean UI Truthfulness**:
   - No Preamp (`10^(gainDb/20)`), no clipping limiter/headroom model, no `REPLAYGAIN_*` / Opus `R128_*` parser, hardcoded `+15 / -15` EQ UI labels, decorative curve without filter computation, and virtualizer naming ambiguity.

---

## 2. Competitive Architecture Findings (`Apache-2.0` Clean-Room Adaptation)

- **LastWave Native (`Clash-Projects/LastWave-Native`, `b340900b3f1c47f277be643053af2a1063ea4a5d`)**:
  - Audited `AudioEffectsEngine.kt`, `EqualizerPreferences.kt`, `LoudnessNormalizer.kt`, `NativePcmAudioProcessor.kt`, and `NativeProcessingAudioSink.kt`.
  - Key architectural strengths adapted cleanly without copying GPL C++ code or adding FFmpeg/libsoxr dependencies: separated `LoudnessNormalizer` for `REPLAYGAIN_*` + `R128_*` with explicit peak-clipping protection, frequency-aware curve persistence, and explicit fallback vs bit-perfect coordination.
- **BitChord (`kushagrasinghx/BitChord`, `a085ac6fa7690f017f10ad49a22992c68061cd5f`)**:
  - Audited `DspChain.kt`, `EqualizerProcessor.kt`, `LoudnessProcessor.kt`, `SpatialAudioProcessor.kt`, and `CrossfadeController.kt`.
  - Key architectural strengths adapted cleanly: Media3 `BaseAudioProcessor` per audio path, smooth per-sample parameter/gain slewing to prevent zipper clicks, denormal flushing in IIR filter feedback loops, and independent track-gain evaluation across crossfade peers.

---

## 3. Selected DSP Architecture & Key Subsystems

1. **Dual-Slot Media3 Float32 DSP Engine (`LofiQDspAudioProcessor`) + Mutually-Exclusive Native Backend**:
   - Both `playerSlotA` (Slot 0) and `playerSlotB` (Slot 1) in [PlaybackModule.kt](file:///C:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/di/PlaybackModule.kt) construct `DefaultRenderersFactory` + `DefaultAudioSink` with slot-dedicated [LofiQDspAudioProcessor.kt](file:///C:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/audio/dsp/LofiQDspAudioProcessor.kt) instances.
   - **Zero Double-EQ Processing**: Default `DspBackendMode.PRECISION_FLOAT_10_BAND` processes 10 ISO octave peaking bands (`31..16k Hz`, RBJ Audio EQ Cookbook `Float64` coefficients with Nyquist safety `fc < 0.45 * fs`), `85 Hz` low-shelf Bass Boost, Preamp (`10^(gainDb/20)`), stereo-only M/S Stereo Width, ReplayGain normalization, and soft-knee limiting inside Media3 without instantiating Android's platform `Equalizer`. Switching to `DspBackendMode.DEVICE_NATIVE_EFFECT` disables software EQ/effects and attaches platform effects cleanly (`NativeSessionHandles`), adapting curves via `DspMath.mapGainsByLogFrequency` so 5-band hardware preserves high-frequency tonal curves instead of truncating.
   - **Transparent Bypass & Sample Compatibility**: Supports `PCM_16BIT`, `PCM_24BIT`, `PCM_32BIT`, and `PCM_FLOAT` across 1–8 channels and genuine sample rates (`8–384 kHz`); performs a direct bit-exact `ByteBuffer.put` copy when bypassed.
2. **Persistence & Custom Profiles (`LofiQPreferences.kt`, `AudioEffectsController.kt`)**:
   - Persists enabled state, backend mode, preset name, center frequencies, band gains, Preamp, Bass Boost, Stereo Width, ReplayGain mode/preamp/clip-guard, soft-knee limiter flag, and up to `20` custom user profiles atomically via `DSP_SETTINGS_JSON` + legacy `EQUALIZER_ENABLED` migration, using `250ms` debounced IO writes and `restoreMutex` + `userMutatedBeforeRestore` cold-start protection.
3. **Preamp, Conservative Headroom & Soft-Knee Peak Guard (`DspMath.kt`)**:
   - Applies linear gain smoothing (`~12ms` RC slew) to prevent clicks.
   - Computes conservative headroom estimation combining max band gain, adjacent overlapping filter margin (`0.35x`), low-shelf bass boost, preamp, width allowance, and positive ReplayGain, pairing it with a look-ahead-free soft-knee limiter (linear pass `<= 0.92`, smooth `tanh` ceiling `<= 0.985`, NaN/Inf scrubbing) and real-time trigger reporting.
4. **ReplayGain & Honest Loudness Limitations (`ReplayGainParser.kt`)**:
   - Parses ID3 `TXXX:REPLAYGAIN_*`, iTunes freeform `InternalFrame`, FLAC/Ogg `VorbisComment`, `MdtaMetadataEntry`, and RFC 7845 Opus `R128_TRACK_GAIN` / `R128_ALBUM_GAIN` Q7.8 tags (`raw / 256f + 5.0f dB` for `-23 LUFS -> -18 LUFS` target alignment), honoring peak limits (`0.99 / peakLinear`).
   - Strictly non-destructive (never alters downloaded files or invents LUFS); missing tags cleanly report `"Unavailable (No ReplayGain tags)"`. Full offline/background R128 waveform loudness analysis remains intentionally out of scope (deferred if needed later) to avoid heavy background downloading/CPU decoding.
5. **Dual-Player Session Sync & Telemetry Integration (`PlaybackEngine.kt`, `AudioPipelineMonitor.kt`)**:
   - `PlaybackEngine` forwards `onAudioSessionIdChanged`, `onMetadata`, and `onTracksChanged` per slot (`0` and `1`), clears slot ReplayGain on track switches/invalidations, promotes active slot cleanly on `performPlayerHandoverLocked`, and releases safely on `PlaybackEngine.release()`.
   - [AudioPipelineDialog.kt](file:///C:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/player/pipeline/AudioPipelineDialog.kt) integrates `DSP Engine`, `Preamp`, `ReplayGain`, and `Protection` while preserving all FIX 23 telemetry honesty and 5-stage Liquid Glass layout.
6. **Upgraded Liquid Glass Equalizer UI (`EqualizerScreen.kt`, `EqualizerBottomSheet.kt`, `EqCurveVisualizer.kt`)**:
   - Preserved theme/knobs/faders while adding 10-band scrollable studio fader rack, dynamic min/max dB ticks, backend switcher, custom preset save/delete, Preamp slider + Soft-Knee Peak Guard switch, ReplayGain selector + live status, honest `Bass Boost (~85Hz)` + stereo-gated `Stereo Width (M/S)` naming, `>= 48.dp` touch targets, and analytical combined biquad magnitude curve visualization (`DspMath.evaluateResponseMagnitudeDb`).

---

## 4. Dependency & License Compliance

- Zero new Gradle dependencies, native C++ binaries, FFmpeg/libsoxr blobs, or GPL code added. Implemented cleanly in Apache-2.0 Kotlin using existing Media3 `1.4.1`, Kotlinx Serialization, DataStore, and Android SDK (`minSdk = 26`, `compileSdk = 35`) APIs.

---

## 5. Verification Summary & Deferred Hardware Checks

- **Compilation & Suites**: Verified via Debug & Release Kotlin compilation (`compileDebugKotlin`, `compileReleaseKotlin`), deterministic mathematical filter/signal tests (`Fix24DspMathAndReplayGainTest`), DataStore persistence & dual-slot/native-5-band integration tests (`Fix24EffectsControllerAndPersistenceTest`), full Debug & Release unit test runs (`testDebugUnitTest`, `testReleaseUnitTest`), and Firestore rules (`60/60`).
- **Remaining Physical-Device QA**: Recorded as **Phase Group F (`[UNVERIFIED]`)** inside `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md`.
