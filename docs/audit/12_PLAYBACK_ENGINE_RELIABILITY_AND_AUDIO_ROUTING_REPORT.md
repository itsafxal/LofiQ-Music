# LofiQ Music — FIX 21: Playback Engine Reliability, Concurrency Safety & Audio Output Routing Report

## 1. Executive Summary

FIX 21 hardened LofiQ Music's dual-player playback engine (`PlaybackEngine`), audio output routing (`AudioRoutingManager`), and audio focus handling (`PlaybackAudioFocusManager`) against race conditions, split-slot routing drift, stale asynchronous callback hijacking, unbounded `AudioTrack` error retry loops, and permanent audio focus regain bugs.

Following clean-room architectural patterns verified from BitChord (`AudioRouting.kt`, `StableSessionPlayer.kt`, `CrossfadeController.kt` — Apache-2.0 concepts only; zero GPL-3.0 code copied), LofiQ preserves its existing two-slot `ExoPlayer` (`@PrimaryPlayer playerSlotA` + `@FadePlayer playerSlotB`) gapless/equal-power crossfade architecture, `QueueAdmissionGate`, strict language lock, `LofiQMediaSessionService` notification loop safeguards, Liquid Glass rendering, FIX 19 security hardening, and FIX 20 database protection.

Additionally, two previously `@Ignore`d regression test suites (`ScreenOffPlaybackRegressionTest` and `PlaybackEngineGaplessCrossfadeTest`) were restored cleanly without weakening any assertions by fixing uncancelled `positionJob` teardown inside `runTest` and replacing `MockK` player polling overhead with lightweight `Proxy` `ExoPlayer` fakes, alongside new targeted FIX 21 tests in `AudioRoutingManagerTest` and `Fix21PlaybackConcurrencyAndRoutingTest`.

---

## 2. Root-Cause Findings & Implemented Corrections

### 2.1 Dual-Slot Audio Output Routing (`AudioRoutingManager.kt`)
- **Defect Identified**: `AudioRoutingManager` previously received and updated only the primary `@PrimaryPlayer` (`playerSlotA`), leaving `@FadePlayer` (`playerSlotB`) without `setPreferredAudioDevice` synchronization across `switchToDevice`, `onAudioDevicesRemoved`, and dual-player handovers. Telephony SCO devices (`TYPE_BLUETOOTH_SCO`) could also fall through `switchToDevice` clearing preferred state while claiming success, and `AudioDeviceCallback` / `BroadcastReceiver` / `MediaRouter2.RouteCallback` lacked an explicit `release()` lifecycle hook.
- **Architectural Fix**:
  - Updated `AudioRoutingManager` constructor to inject `@FadePlayer fadePlayer: ExoPlayer? = null` alongside `@PrimaryPlayer exoPlayer: ExoPlayer` (retaining a 3-argument secondary constructor for existing unit tests).
  - Tracked active player instances via `managedPlayers` with `registerPlayer(player)`, `applyPreferredDeviceToPlayer(player): Boolean`, and `syncPreferredDeviceToPlayers(): Boolean` applying preferred routes to both dual slots identically.
  - Added `preferredRouteId: StateFlow<String?>` and `lastRoutingApplySucceeded: StateFlow<Boolean>` so failed route switches never claim success or corrupt prior valid selection.
  - Explicitly rejected `AudioDeviceInfo.TYPE_BLUETOOTH_SCO` and unresolvable non-speaker switches early (`_lastRoutingApplySucceeded.value = false`) without clearing active output routing.
  - Cleared `preferredAudioDeviceInfo`, `_preferredRouteId`, and `setPreferredAudioDevice(null)` across **both** `playerSlotA` and `playerSlotB` on device removal (`handleDevicesRemoved`) and `clearPreferredRoute()`.
  - Added `release()` to unregister `AudioDeviceCallback`, `BroadcastReceiver`, and `MediaRouter2.RouteCallback`, called cleanly from `PlaybackEngine.release()`.

### 2.2 Playback Command Serialization & Stale Asynchronous Resolution Guard (`PlaybackEngine.kt`)
- **Defect Identified**:
  - `startPlaybackInternal` generated `reqId` only *after* launching `loadAndPlaySong` asynchronously; post-resolution mutations of `currentQueue`, `_playerState`, and `activePlayer.prepare()/play()` executed outside `commandMutex` without checking `_playbackSessionGeneration`.
  - `loadAndPlaySong` exception recovery (`catch (e: Exception)`) mutated `currentIndex`, `playbackIntent`, error flows, and auto-skip recursion without verifying `activePlaybackId` or `_playbackSessionGeneration`, allowing superseded/cancelled track loads to override newer tracks or paused intent.
  - `preloadNextTrack`, `next()`, `previous()`, `startDualPlayerCrossfade`, `triggerGaplessZeroOverlapCut`, `performPlayerHandover`, and `handleDynamicQualityChange` had gaps where stale session generations or pause intents could race with prepare/play/handover steps.
- **Architectural Fix**:
  - Generated `reqId`, assigned `activePlaybackId`, reset `audioTrackRetryCount = 0`, cleared `pausedBySystemAudioFocus`, and captured `expectedSessionGen = _playbackSessionGeneration.value` synchronously in `startPlaybackInternal` before coroutine launch.
  - Kept blocking stream resolution I/O outside `commandMutex`, then re-acquired `commandMutex` to atomically validate `isActive && activePlaybackId == reqId && _playbackSessionGeneration.value == expectedSessionGen && playbackIntent == PlaybackIntent.PLAY` before committing provider metadata, syncing output routing (`applyPreferredDeviceToPlayer`), preparing, and starting playback.
  - Protected `loadAndPlaySong` failure handling under `commandMutex` so stale errors (`activePlaybackId != reqId || _playbackSessionGeneration.value != expectedSessionGen`) exit cleanly without disturbing current playback, and auto-skip requires `playbackIntent == PlaybackIntent.PLAY`.
  - Guarded `preloadNextTrack` completion/failure, `handleDynamicQualityChange`, `startDualPlayerCrossfade`, `triggerGaplessZeroOverlapCut`, and `performPlayerHandover` with `expectedSessionGen`, `commandMutex`, `playbackIntent`, and `audioRoutingManager.applyPreferredDeviceToPlayer(...)` synchronization.
  - Bumped `_playbackSessionGeneration` in `next()` and `previous()` and synchronized `audioFocusManager.requestAudioFocus()`.

### 2.3 Bounded `AudioTrack` Retry Loop & Pause Intent Protection (`PlaybackEngine.kt`)
- **Defect Identified**:
  - `onPlayerError` for `ERROR_CODE_AUDIO_TRACK_INIT_FAILED` / `ERROR_CODE_AUDIO_TRACK_WRITE_FAILED` had no retry limit and unconditionally called `slotPlayer.play()`, overriding `USER_PAUSED` if the user paused during recovery.
  - Furthermore, `Player.STATE_READY` previously reset `audioTrackRetryCount = 0`—which meant any `prepare() -> STATE_READY -> WRITE_FAILED` failure cycle bypassed the `MAX_AUDIO_TRACK_RETRIES = 2` cap cleanly caught by `Fix21PlaybackConcurrencyAndRoutingTest`.
- **Architectural Fix**:
  - Enforced `MAX_AUDIO_TRACK_RETRIES = 2` per track playback/handover lifecycle, removed the premature `audioTrackRetryCount = 0` reset from `Player.STATE_READY` (resetting only in `startPlaybackInternal` and `performPlayerHandover`), synced `applyPreferredDeviceToPlayer(slotPlayer)`, and gated `slotPlayer.play()` strictly on `playbackIntent == PlaybackIntent.PLAY`.

### 2.4 Permanent vs. Transient Audio Focus & Noisy Output Semantics (`PlaybackAudioFocusManager.kt`, `PlaybackEngine.kt`)
- **Defect Identified**:
  - Permanent focus loss (`AUDIOFOCUS_LOSS`) and `ACTION_AUDIO_BECOMING_NOISY` invoked the same `onPausePlayback` callback as transient loss (`AUDIOFOCUS_LOSS_TRANSIENT`), while `pauseLocked` unconditionally called `abandonAudioFocus()` even on transient focus loss (unregistering the OS listener needed to receive `AUDIOFOCUS_GAIN` after calls/nav prompts) and `onResumePlayback` unconditionally resumed playback even when the user had manually paused.
- **Architectural Fix**:
  - Added `onPermanentPausePlayback` in `PlaybackAudioFocusManager` invoked for `AUDIOFOCUS_LOSS` and `ACTION_AUDIO_BECOMING_NOISY`.
  - Updated `PlaybackEngine` so transient loss sets `pausedBySystemAudioFocus = true` with `PlaybackIntent.AUDIO_FOCUS_LOSS_TRANSIENT` (while skipping `abandonAudioFocus()` only for `AUDIO_FOCUS_LOSS_TRANSIENT` so the focus listener stays active), permanent loss/noisy output pauses with `PlaybackIntent.USER_PAUSED` and `pausedBySystemAudioFocus = false`, and `onResumePlayback` resumes strictly when `pausedBySystemAudioFocus && playbackIntent == PlaybackIntent.AUDIO_FOCUS_LOSS_TRANSIENT`.

### 2.5 Restoration of Disabled Playback Regression Suites (`ScreenOffPlaybackRegressionTest.kt`, `PlaybackEngineGaplessCrossfadeTest.kt`)
- **Defect Identified**: Both suites had been marked `@Ignore` after virtual-time `positionJob` ticker loops (`while (isActive) delay(200L)`) ran unchecked at `runTest` exit (`advanceUntilIdle()`), while `MockK` player mocks retained unbounded polling invocation history. Missing `prefs.smartAutoplayEnabled` and default Android framework `PlaybackAudioFocusManager` construction in `PlaybackEngineGaplessCrossfadeTest` also blocked JVM execution.
- **Architectural Fix**:
  - Removed `@Ignore` from both suites without relaxing or deleting behavioral assertions.
  - Replaced `MockK` `ExoPlayer` mocks in both suites with zero-history `Proxy.newProxyInstance` fake `ExoPlayer` implementations tracking exact slot state (`volume`, `playbackState`, `isPlaying`, `items`, callbacks).
  - Wrapped test bodies in `runEngineTest` (`try { ... } finally { engine.release(); runCurrent() }`) and mocked default collaborators cleanly so `positionJob` terminates immediately on test completion.

---

## 3. Modified & Added Files

### Production Code (`app/src/main/java/`)
- `app/src/main/java/com/lofiq/core/common/AudioRoutingManager.kt` — Dual-slot routing registry (`@FadePlayer`), `preferredRouteId` / `lastRoutingApplySucceeded` state flows, `TYPE_BLUETOOTH_SCO` rejection, dual-slot disconnect clearing, and `release()`.
- `app/src/main/java/com/lofiq/playback/engine/PlaybackAudioFocusManager.kt` — Separate `onPermanentPausePlayback` callback for permanent focus loss and `ACTION_AUDIO_BECOMING_NOISY`.
- `app/src/main/java/com/lofiq/playback/engine/PlaybackEngine.kt` — Command/generation validation across `preloadNextTrack`, `startPlaybackInternal`, `loadAndPlaySong`, `next`/`previous`, crossfade/gapless handover, bounded `MAX_AUDIO_TRACK_RETRIES = 2`, dual-slot routing sync, transient vs. permanent audio focus semantics, and `audioRoutingManager.release()` cleanup.

### Automated Tests (`app/src/test/java/`)
- `app/src/test/java/com/lofiq/playback/engine/ScreenOffPlaybackRegressionTest.kt` — Restored (`12` tests active, `0` skipped).
- `app/src/test/java/com/lofiq/playback/engine/PlaybackEngineGaplessCrossfadeTest.kt` — Restored (`9` tests active, `0` skipped).
- `app/src/test/java/com/lofiq/core/AudioRoutingManagerTest.kt` — Added dual-slot switching, Bluetooth SCO rejection, device removal clearing, and late-player registration tests.
- `app/src/test/java/com/lofiq/playback/engine/Fix21PlaybackConcurrencyAndRoutingTest.kt` — Added FIX 21 regression tests covering stale stream resolution rejection, pause during stream resolution, rapid Next/Previous serialization, bounded `AudioTrack` error retries (`MAX_AUDIO_TRACK_RETRIES = 2`), permanent vs. transient focus behavior, dual-slot routing sync on handover + `sessionHandoverCallback`, and DB failure isolation during active playback.

### Documentation & Protocol Governance
- `AGENTS.md` — Appended Permanent Playback Engine Reliability & Concurrency Protection Protocol.
- `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md` — Appended Phase Group C (FIX 21 deferred hardware QA checks).
- `docs/audit/12_PLAYBACK_ENGINE_RELIABILITY_AND_AUDIO_ROUTING_REPORT.md` — This report.

---

## 4. Verification Environment Note

Local compilation and JVM unit tests transiently copied `app/google-services.json.example` to `app/google-services.json` strictly during Gradle execution and removed the temporary copy in a `finally` block. Authentic production `app/google-services.json` remains absent from the repository; Firebase runtime integration, real Bluetooth/DAC audio routing, and live Media3 hardware `AudioTrack` recovery remain queued in `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md` (`[UNVERIFIED]`) for the final consolidated device QA milestone.
