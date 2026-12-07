# FIX 23: Audio Pipeline, Truthful Audio Telemetry & Bluetooth Output Diagnostics Report

**Date**: 2026-12-06  
**Status**: Completed (Automated Compilation, Unit Tests & Integration Checks Verified; Physical Hardware QA Deferred to Consolidated QA Checklist)  
**Scope**: `AudioPipelineInfo`, `AudioPipelineMonitor`, `PlaybackEngine`, `MainActivity`, `AudioEffectsController`, `JioSaavnProviderAdapter`, `AudioPipelineDialog`, `FullPlayerSheet`.

---

## 1. Executive Summary

FIX 23 eliminates misleading, fabricated, and lazy telemetry defaults across LofiQ's 5-stage Audio Pipeline (`TRACK INFO`, `DECODER`, `RESAMPLER`, `DSP`, `OUTPUT DEVICE`) and full-player badge while preserving the existing Liquid Glass UI, pulse animations, and dual-player gapless/crossfade engine invariants (`FIX 01–22`).

Every field now separates **observed ExoPlayer/AudioManager runtime values**, **provider stream metadata**, **OS device capabilities**, and **unavailable/unverified states** via explicit `TelemetrySource` tracking—never claiming `"Hi-Fi"`, `"16-bit PCM"`, `"320 kbps"`, `"48.0 kHz"`, hardware decoding, offload, bit-perfect playback, or Bluetooth codecs without verified evidence.

---

## 2. Root-Cause Audit Findings (Pre-FIX 23)

1. **Fabricated `"Hi-Fi"` Fallback Badge (`AudioPipelineMonitor.kt` & `FullPlayerSheet.kt`)**: Lossy YouTube/Opus/AAC tracks fell back to `"Hi-Fi"` in both `AudioPipelineMonitor` and a duplicate inline fallback in `FullPlayerSheet.kt` when bitrate metadata was unavailable or VBR (`-1`).
2. **Fabricated Defaults in `AudioPipelineInfo.kt`**: Default fields claimed `"16-bit PCM"` bit depth, `"48.0 kHz (Native)"` hardware rate, and `"Bit-Exact"` / `"Offload"` assumptions without runtime confirmation.
3. **JioSaavn `320 kbps` Over-Reporting (`JioSaavnProviderAdapter.kt`)**: When a user requested `HIGH` (`320 kbps`) on a track whose catalog payload lacked `has320kbps`, JioSaavn silently served the `160 kbps` stream while resolved telemetry still implied `320 kbps` / `HIGH`.
4. **Lazy Decoder Observation Gap (`MainActivity.kt` & `AudioPipelineMonitor.kt`)**: `AudioPipelineMonitor` was only injected when `FullPlayerSheet` rendered, missing initial `onAudioDecoderInitialized` / `onAudioInputFormatChanged` events at song start, and Slot A <-> Slot B crossfade handovers did not maintain per-slot decoder cache or immediately re-inspect `newPlayer.audioFormat` / `currentTracks`.
5. **Decoder Type Name Guessing & Missing Offload Check**: Decoders were categorized using `"c2.android"` prefix heuristics rather than API 29+ `MediaCodecInfo` (`isHardwareAccelerated`, `isSoftwareOnly`, `isVendor`), and offload never queried `AudioManager.isOffloadedPlaybackSupported`.
6. **Unverified DSP Attachment & Mixer Claims (`AudioEffectsController.kt`)**: DSP stage assumed equalizer/bass/virtualizer were active solely from `isEnabled` user toggle state without verifying `AudioEffect` session attachment (`ATTACHED`, `DETACHED`, `UNSUPPORTED`, `FAILED`).
7. **Missing Bluetooth Codec Diagnostics & USB Capability Separation**: Bluetooth routes lacked permission-safe public API inspection (`BluetoothCodecStatus` / `BluetoothCodecConfig` and API 35 `BluetoothA2dp.getSupportedCodecTypes()`), and USB DAC capabilities risked appearing indistinguishable from active signal format.

---

## 3. Architectural Changes Implemented

### 3.1 Truthful Typed Telemetry Model (`AudioPipelineInfo.kt`)
- Added `TelemetrySource` (`OBSERVED`, `PROVIDER_METADATA`, `DEVICE_CAPABILITY`, `ESTIMATE`, `DERIVED`, `UNAVAILABLE`) and `EffectAttachmentStatus` (`DETACHED`, `ATTACHED`, `UNSUPPORTED`, `FAILED`).
- Replaced fabricated defaults (`"Hi-Fi"`, `"16-bit PCM"`, `"48.0 kHz"`) with honest `"Unknown"` / `"—"` / `-1` states.
- Separated `TrackStage`, `DecoderStage`, `ResamplerStage`, `DspStage`, and `OutputStage` fields across observed signal format, provider/estimated bitrate (`averageBitrateBps`, `peakBitrateBps`, `isBitrateEstimated`, `requestedStreamQuality`), decoded PCM output, hardware device capabilities (`deviceCapabilitiesSummary`), Bluetooth codec details (`bluetoothCodecName`, `bluetoothCodecDetails`), offload status (`isOffloadSupported`, `isOffloadActive`, `offloadStatus`), and active slot identity (`activeSlotName`).

### 3.2 Real DSP Attachment Status (`AudioEffectsController.kt`)
- Added live `eqAttachmentStatus`, `bassBoostAttachmentStatus`, `virtualizerAttachmentStatus`, `attachedBandCount`, and `attachedSessionId` state updated deterministically inside `attachSession()` and `release()`.
- Reflects `UNSUPPORTED` when hardware/ROM rejects effect instantiation, `FAILED` on `setEnabled`/attach exceptions, `ATTACHED` on verified attachment, and `DETACHED` when released or disabled cleanly.

### 3.3 Honest Provider Bitrate Metadata (`JioSaavnProviderAdapter.kt` & `PlaybackEngine.kt`)
- Added `JioSaavnProviderAdapter.resolveDeliveredQualityAndBitrate(streamUrl, has320kbps, requestedQuality)` so `160 kbps` tracks report `160` kbps / `AudioQuality.STANDARD` accurately even when the user requested `HIGH`.
- Added bounded `PlaybackEngine.StreamTelemetryHint` storage (populated inside `resolveMediaItemForSong`), `getStreamTelemetryHint(songId)`, `currentMasterVolumeScale()`, and `isSlotAActiveNow()`.

### 3.4 Eager Lifecycle, Dual-Slot Handover & Hardware Inspection (`MainActivity.kt` & `AudioPipelineMonitor.kt`)
- Injected `AudioPipelineMonitor` eagerly in `MainActivity` so `AnalyticsListener` and `Player.Listener` bind to `PlaybackEngine.activePlayerFlow` before initial playback begins.
- Added per-slot `decoderCache`, immediate `newPlayer.audioFormat` / `newPlayer.currentTracks` inspection on Slot A <-> Slot B handovers, strict stale-player guard (`player !== currentObservedPlayer`), and immediate track-change telemetry resets via `lastTrackId`.
- Evaluated codec classification via `MediaCodecInfo` (`isHardwareAccelerated`, `isSoftwareOnly`, `isVendor`) on API 29+ and returned `"Unknown (Unverified on OS)"` below API 29 instead of guessing from decoder strings.
- Evaluated hardware offload via `AudioManager.isOffloadedPlaybackSupported` (`AudioAttributes.CONTENT_TYPE_MUSIC`, `USAGE_MEDIA`), conservatively reporting `isOffloadActive = false` (since `DefaultRenderersFactory` uses standard `AudioTrack`) alongside verified support/unsupported/unknown status.
- Implemented permission-safe Bluetooth codec diagnostics checking `BLUETOOTH_CONNECT` (API 31+) / `BLUETOOTH` (<31): reports `"Permission Required"` without interrupting playback or prompting repeatedly when denied, parses delivered `BluetoothCodecConfig` via pure `parseBluetoothCodecConfig`, queries API 35 `BluetoothA2dp.getSupportedCodecTypes()` as labeled capability info when authorized, and strictly avoids persistent polling or logging Bluetooth MAC addresses.
- Implemented honest `classifyQualityBadge` (`Hi-Res` strictly for verified lossless >48 kHz or >=24-bit; `Lossless` for lossless codecs; `HQ`/`Standard` for lossy codecs; `Offline`/`Unknown` otherwise) and `computeBitExactStatus` (never claiming `"Verified Bit-Perfect"` across shared Android mixers, active DSP, crossfades, resampling, digital volume scaling, or Bluetooth encoding).

### 3.5 Preserved 5-Stage Liquid Glass UI (`AudioPipelineDialog.kt` & `FullPlayerSheet.kt`)
- Preserved the 5-stage Liquid Glass modal structure (`TRACK INFO`, `DECODER`, `RESAMPLER`, `DSP`, `OUTPUT DEVICE`), compact `AudioPipelineBadge`, and draw-phase canvas bar animation.
- Removed the duplicate `else -> "Hi-Fi"` fallback in `FullPlayerSheet.kt`; badge text now reflects `pipelineInfo.trackInfo.qualityBadge` consistently.

---

## 4. Before-and-After Telemetry Field Accuracy Table

| Stage / Field | Pre-FIX 23 Behavior (Misleading) | Post-FIX 23 Behavior (Truthful) |
| :--- | :--- | :--- |
| **Badge / Quality Tier** | Fell back to `"Hi-Fi"` for YouTube / VBR / missing bitrates (`AudioPipelineMonitor` + `FullPlayerSheet`) | `Hi-Res` (>48kHz / 24-bit lossless only), `Lossless`, `HQ` (>=256kbps), `Standard`, `Offline`, or `Unknown` (`TelemetrySource`) |
| **JioSaavn 160-only Track on HIGH Pref** | Reported requested `320 kbps` quality metadata | `resolveDeliveredQualityAndBitrate` returns `160 kbps` / `AudioQuality.STANDARD` |
| **Track Bit Depth** | Defaulted to `"16-bit PCM"` even for compressed AAC/Opus/MP3 | `"Lossy (N/A)"` for compressed codecs; exact bit depth only when PCM/lossless observed |
| **System Native Rate** | Hardcoded `48000` Hz fallback if OS property missing | Preserves `-1` / `"Unknown"` when `PROPERTY_OUTPUT_SAMPLE_RATE` is missing/invalid |
| **Decoder Type (HW/SW)** | Prefix-guessed from `"c2.android"` / `"OMX."` | API 29+ `MediaCodecInfo` (`isHardwareAccelerated`/`isSoftwareOnly`/`isVendor`); `"Unknown (Unverified on OS)"` on API <29 |
| **Initial Track & Slot A <-> B** | Lazy init in `FullPlayerSheet`; missed start events & lagged handovers | Eager `MainActivity` injection + per-slot `decoderCache` + immediate `audioFormat`/`currentTracks` inspection + stale-player guard |
| **DSP Active Status** | Trusted user toggle (`isEnabled`) as active audio processing | Verifies `AudioEffectsController` `EffectAttachmentStatus` (`ATTACHED`, `DETACHED`, `UNSUPPORTED`, `FAILED`) |
| **Bit-Exact / Bit-Perfect** | Ambiguous / mixer assumptions | Explicitly states `"Not Bit-Perfect (...)"` or `"Unable to Verify (Shared Android Mixer)"`; never falsely claims `"Verified Bit-Perfect"` |
| **Hardware Offload** | Static `false` without querying device/format capability | Queries `AudioManager.isOffloadedPlaybackSupported`; distinguishes hardware support vs active `AudioTrack` mixer path |
| **USB DAC & Capabilities** | Risked blurring DAC caps with active stream format | `deviceCapabilitiesSummary` strictly lists sink caps separated from decoded stream; notes `"No Exclusive USB Driver"` on shared mixer |
| **Bluetooth Codec Status** | Omitted / unguarded | Permission-checked; `"Permission Required"` on denial; `parseBluetoothCodecConfig` + API 35 `getSupportedCodecTypes()` capabilities; zero MAC persistence |

---

## 5. Verification Summary

- **Kotlin Debug & Release Compilation**: `:app:compileDebugKotlin` & `:app:compileReleaseKotlin` compiled cleanly.
- **Unit & Integration Suites**: `AudioPipelineMonitorTest` and `Fix23AudioPipelineAndBluetoothDiagnosticsTest` verified badge classification, upsampled lossy non-HiRes enforcement, JioSaavn `160 kbps` honesty, Slot A -> Slot B handover + stale playerA rejection, decoder lifecycle states (`Released`, `Audio Sink Error`, `Disabled`), requested-vs-attached DSP states, USB capabilities vs active signal, missing system rate `-1` handling, offload `"Unknown"` safety, permission-denied BT state, `parseBluetoothCodecConfig`, and 5-stage `buildPipelineStageSpecs` output. Full `testDebugUnitTest`, `testReleaseUnitTest`, and `node test/firestore_rules_test.js` runs recorded in the FIX 23 completion summary.
- **Physical Hardware Verification**: Deferred per project owner workflow to **Phase Group E** of `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md`.
