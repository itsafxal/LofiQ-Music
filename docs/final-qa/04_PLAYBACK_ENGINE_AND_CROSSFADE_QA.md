# 04 — Playback Engine, Crossfade & MediaSession Continuity QA (`LOFIQ FIX 30`)

## 1. Dual-Player Crossfade, Handover & Audio Output Architecture

- **Dual `ExoPlayer` Slot Switching (`playerSlotA` <-> `playerSlotB`)**:
  - Verified live via `AudioPipelineDialog` + `dumpsys audio` (`AudioPlaybackConfiguration` + `LofiQBackgroundPlayback` logcat):
    - *Theerame* played on **Slot A** (`sessionId: 2265`/`2297`, `c2.android.aac.decoder`, `44.1 kHz`).
    - Next track *ARZIYAN* preloaded asynchronously at zero volume on **Slot B** (`vol=0%`, `playWhenReady=false`, `buffered=39195ms`).
    - Skipping via hardware `KEYCODE_MEDIA_NEXT` cleanly promoted **Slot B** / swapped active player **before** silencing outgoing peer (`SESSION_PLAYER_BOUND reason=SYNCHRONOUS_HANDOVER`), confirmed by `AudioPipelineDialog` reporting **`Active Slot: Slot B`** on *Tum Tak*.
- **Audio Focus & Playback Intent**:
  - `dumpsys audio` confirmed `AudioFocus` `GAIN` held cleanly by `com.sargamify.app` (`USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`).
  - `PlaybackEngine` updated `playbackIntent=PLAY` explicitly on Play/Next transitions and enforced strict **paused cold-boot restoration** (`Play` button, `isPlaying=false`, silent startup verified across multiple cold launches).
- **Stream Error Auto-Recovery**:
  - Observed live recovery on *Tum Se Hi* (`id=I94fhjQ-U30`): YouTube returned unplayable status + `ExoPlaybackException: Source error (code=2000)` on `attempt=1`/`attempt=2`, prompting immediate verified cross-provider recovery on **`attempt=3`** via JioSaavn (`320kbps`, `score=1.00`) without user intervention.

## 2. Screen-Off Endurance, WakeLocks & `LofiQMediaSessionService` Continuity

- **Display-Off Playback (`KEYCODE_POWER`, `mWakefulness=Asleep`)**:
  - Maintained active audio output (`state=PLAYING(3)`, `AudioTrack state:started`, position advancing smoothly beyond `191,675 ms`) with screen completely off for `25s`+ cycles.
  - Preload WakeLocks (`PreloadWakeLock`, `PlaybackWakeLock`) used bounded `25,000ms` timeouts and released immediately upon `STATE_READY` (`event=RELEASED`).
- **Media Key Controls While Screen Off**:
  - Dispatched `KEYCODE_MEDIA_NEXT` (`87`), `KEYCODE_MEDIA_PAUSE` (`127`), `KEYCODE_MEDIA_PLAY` (`126`) while `mWakefulness=Asleep`; MediaSession handled commands cleanly and updated lockscreen/notification metadata.
- **`LofiQMediaSessionService` Notification FGS Defect Fixed & Re-Verified**:
  - Initial screen-off error-recovery cycle logged 4 instances of `android.app.ForegroundServiceStartNotAllowedException` at `LofiQMediaSessionService.onUpdateNotification:285` because `mustStayInForeground=true` was passed while `mAllowStartForeground=false` during `STATE_IDLE` retry.
  - **Fix Applied**: Added Android 12+ (`SDK_INT >= 31`) `ForegroundServiceStartNotAllowedException` catch with `NOTIFICATION_FGS_DENIED` diagnostic logging and safe fallback to `super.onUpdateNotification(session, false)`.
  - **Re-Test Verification**: Subsequent screen-off + `KEYCODE_MEDIA_NEXT` cycle produced **0** `ForegroundServiceStartNotAllowedException` occurrences.
- **No Re-Entrant Loop (`onStartCommand`)**:
  - Handover produced 4 bounded `ON_START_COMMAND` events within a ~300ms transition window (well below `MAX_START_COMMANDS_PER_WINDOW = 15`), zero runaway loops, zero notification flicker freezes.
