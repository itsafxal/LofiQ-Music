# LofiQ Music — Full Application QA & Real-Device Audit Report

**Audit Date**: 2026-11-29  
**Application Identity**: `com.sargamify.app` (`versionCode = 74`, `versionName = "1.2.1"`)  
**Physical Test Device**: Vivo `V2404` (`Android 16 / SDK 36`, `Snapdragon SM7550`, `Adreno 720`, `1080x2392`, `120Hz`, Serial `10BE8N26DG000U7`)  
**Builds Verified on Device**: Fixed Debug (`32,660,896` bytes) & Fixed Benchmark (`23,232,165` bytes, `isDebuggable = false`)

---

## 1. Automated Verification Summary

| Suite / Tool | Command Executed | Observed Result | Notes |
|---|---|---|---|
| **Debug Unit Tests** | `.\gradlew.bat testDebugUnitTest` | **`330` total: `303` passed, `27` skipped (`@Ignore`), `0` failed, `0` errors** | Skipped cases are 5 `@Ignore("Live network probe...")` suites (`LiveResolverDiagnosticsExecutionTest`, `LiveResolverVerificationTest`, `YouTubeClientTest`, `YouTubeStreamExtractorRegressionTest`, `InnerTubeClientProbeTest`) + 2 superseded suites (`PlaybackEngineGaplessCrossfadeTest`, `ScreenOffPlaybackRegressionTest`). |
| **Release Unit Tests** | `.\gradlew.bat testReleaseUnitTest` | **`330` total: `303` passed, `27` skipped (`@Ignore`), `0` failed, `0` errors** | Matches Debug unit test outcome identically after final edits. |
| **Performance Invariant Suite** | Part of `testDebugUnitTest` / `testReleaseUnitTest` | **PASS** | `PerformanceRegressionInvariantTest`: checks `@Immutable` models, zero root `playerState`/`playbackProgress` subscriptions, no `SquircleShape`/`OrganicGlassShape`, single-canvas atmosphere, draw-phase `AudioPipelineBadge`, and `AdaptiveScrollTracker` hysteresis. |
| **Firestore Security Rules** | `node test/firestore_rules_test.js` | **`58 passed, 0 failed`** | Verified all room/profile/favorites access boundaries. |
| **Release Artifacts Validator** | `EXPECT_PRODUCTION_KEY=false SKIP_BINARY_VERSION_CHECK=true node scripts/validate_release_artifacts.mjs` | **PASS** | Validated `versionCode = 74`, `versionName = "1.2.1"`, `web/version.json`, and `web/downloads/LofiQ.apk` integrity. |

---

## 2. Feature-by-Feature Real-Device QA Matrix

| # | Feature / Component | Status | Observed Physical-Device Verification Evidence |
|---|---|---|---|
| 1 | **Bug Fix 01 — Play/Pause Synchronization** | **PASS** | Tapping Play/Pause inside Full Player on `"Raga of Revenge (From \"DC\")"` transitioned `dumpsys media_session` cleanly from `PLAYING(3)` -> `PAUSED(2)` -> `PLAYING(3)` with synchronized UI icon state (`ui_fp2.xml`). |
| 2 | **Bug Fix 02 — MiniPlayer Restore After Swipe-Dismiss** | **PASS** | Swiping MiniPlayer downward dismissed active MiniPlayer (`Next Track` node absent in `ui_dismiss2.xml`); tapping `"Raga of Revenge (From \"DC\")"` immediately restored MiniPlayer (`ui_resel2.xml`: `"Raga of Revenge (From \"DC\")"`, `Pause`, `Next Track`) with active `PLAYING(3)` audio without restarting the app. |
| 3 | **Improvement 03 — Rich Recent Searches** | **PASS** | Search screen (`v2_search_recent.png`) displays `Recent Searches` header, `Clear all`, actual `Kambam` album artwork, title, artist `"Keysmith, Arkeez"`, and `X` removal icon (`Remove Kambam from recent searches`). Tapping `X` immediately removed `Kambam` (`ui_search_removed.xml`: visible=`False`). |
| 4 | **Improvement 04 & 07 — Floating Liquid Glass Profile Menu & Live Room** | **PASS** | Tapping top-right `Profile` opens the translucent floating Liquid Glass panel anchored to top-right (`v2_profile_menu.png`) with exact item ordering: `Your account` -> `Connect YouTube` -> `Live Room` -> `Settings`. |
| 5 | **Improvement 05 — Player Three-Dot Overflow Menu** | **PASS** | Opening overflow menu inside Full Player renders frosted Liquid Glass floating menu (`v2_player_overflow.png`) with top `Like / Dislike / Share` trio and grouped actions (`Add to playlist`, `Play next`, `Add to queue`, `Download`, `Open album`, `Lyrics`, `Equalizer`, `Song Info`, `Sleep timer`, `Listen together`). |
| 6 | **Improvement 06 — Redesigned Settings & Subpages** | **FIXED AND RETESTED** | Fixed critical contrast bug in `GlassSwitch` where checked white switches were unreadable against solid white tracks. Verified cleanly across `v2_settings_top.png`, `v2_settings_mid.png`, `v2_bench_appearance.png`, `v2_bench_eq.png`, `v2_bench_local.png`, and `v2_bench_dev.png`. Settings compact-locked navigation preserved on upward scroll (`Library` tab visible = `False`). |
| 7 | **Improvement 09 — Adaptive Liquid Glass Navigation & Collapsible MiniPlayer** | **FIXED AND RETESTED** | Downward scroll collapses bottom bar into `64.dp` circular Home button beside single elongated compact MiniPlayer (`v2_debug_compact.png`, `v2_bench_compact.png`). Fixed text bleed-through using `0.88f -> 0.94f` smoked glass, eliminated morph shadow jank, isolated `AdaptiveBottomControlsOverlay` from `MainScreen`, and inset `MiniPlayerProgress` (`CircleShape`) away from rounded pill corners. IME opening on Search hides bottom nav cleanly (`v2_search_recent.png`). |
| 8 | **Audio Pipeline Inspector & Live Decoder Telemetry** | **PASS** | `Audio Pipeline • HQ` badge (`v2_full_player.png`) opens inspector (`v2_audio_pipeline.png`) reporting verified JioSaavn `AAC-LC`, `322 kbps`, `44.1 kHz`, `Stereo (2.0)`, `c2.android.aac.decoder`, and `44.1 kHz -> 48.0 kHz` mixer output without interrupting playback. Badge glow moved to Draw phase (`drawBehind`/`Canvas`). |
| 9 | **50-Track Rapid Transition Stability (`KEYCODE_MEDIA_NEXT`)** | **FIXED AND RETESTED** | On Fixed Benchmark APK: `294 / 2735` jank (`10.75%`), `P95 = 29ms`, `P99 = 42ms` (down from `113ms`), **`LofiQMediaSessionService.onStartCommand` = `0`**, active `"Siragugal"` `PLAYING(3)`. |
| 10 | **Screen-Off & Continuous Playback + Lockscreen Controls** | **PASS** | 30s (Fixed Debug: `3376ms -> 33299ms`) and 120s (Fixed Benchmark: `3129ms -> 123235ms`) screen-off playback remained uninterrupted with live lockscreen artwork/transport controls (`ui_s_home.xml`), `-52 MB` settled `TOTAL PSS` reclaim, `-2.2°C` battery temperature drop, and active `ExoPlayer:WakeLockManager` + `AudioMix` wake locks. |
| 11 | **Live Room Cloud Room Join/Create & OAuth Sync** | **BLOCKED (Environment)** | Live Room sheet UI (`v2_live_room.png`) opens cleanly from Profile Menu (minor visual note: disabled `"Join Live Room"` button label sits at lower contrast until a code is typed), while live Firebase Auth / Firestore room creation and YouTube/Spotify OAuth sync are `BLOCKED` in local unsigned/example builds built with `app/google-services.json.example` (`API key not valid`). |
