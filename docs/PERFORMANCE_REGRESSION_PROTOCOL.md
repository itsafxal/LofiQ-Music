# LofiQ Music — Permanent Performance Regression Prevention Protocol

This document defines mandatory architectural rules, automated guardrails, and physical-device benchmark verification procedures designed to prevent UI jank, battery drain, or foreground service regressions across all future LofiQ Music releases.

---

## 1. Architectural Invariants Enforced in Code

1. **Zero High-Frequency Root Subscriptions**:
   - Root composables (`MainScreen`, `HomeScreen`, `LibraryScreen`, `SearchScreen`, `SettingsScreen`) MUST NEVER subscribe directly to `PlaybackEngine.playerState` or `PlaybackEngine.playbackProgress` (`200 ms` progress ticks).
   - Root screens observe only coarse state (`currentSongFlow`, `isPlayingFlow`, `userAccount`), while `MiniPlayerProgress` and Full Player seekbars isolate 200ms progress updates inside leaf composables.
2. **Isolated Adaptive Navigation State & Non-Thrashing Bounds**:
   - `compactFraction` (`EXPANDED <-> COMPACT`) MUST be read exclusively inside `AdaptiveBottomControlsOverlay` (`MainScreen.kt`), never inside `MainScreen`'s outer `NavHost` composition scope.
   - Outer overlay height remains constant during `compactFraction` springs to avoid ancestor measure/layout thrashing on every frame.
   - Do not render high-elevation `Modifier.shadow(...)` (`10–20.dp`) while `clampedCompact in 0.02f..0.98f` (morph frames).
3. **Draw-Phase Animations Only for Continuous Effects**:
   - Ambient/live breathing glows (such as `AudioPipelineBadge`) must read `State<Float>` inside `Modifier.drawBehind` or `Canvas`, never regenerating `Brush.horizontalGradient` during Composition.
   - `AmbientAppAtmosphere` must remain consolidated to a single full-screen `Canvas` pass (never stacked multi-layer full-screen `Canvas` draws).
4. **Banned Heavy Shapes & Unbounded Visual Workloads**:
   - `SquircleShape` and `OrganicGlassShape` remain permanently banned across the codebase.
   - `HomeScreen` (or any screen with scrollable `LazyColumn`/`LazyRow` items) MUST NOT mutate Compose `mutableStateOf` variables inside `Modifier.onGloballyPositioned` for scroll-moving elements (store bounds in non-snapshot holder objects and snapshot only when opening menus/dialogs).
   - `Modifier.blur(...)` for menu overlays must remain isolated in a wrapper composable active only while the menu transition is open/animating (`HomeMenuBlurContainer`), never active when closed.
   - `MainScreen` MUST project `SettingsViewModel.uiState` into a visual-only `@Immutable` state slice (`MainVisualSettings`) with `.distinctUntilChanged()` so storage/network state emissions never recompose the `NavHost` root.
   - Every core UI collection item (`Song`, `Artist`, `Album`, `Playlist`, `QueueItem`, `HomeShelf`, `HomeUiState`) must retain `@Immutable` for Compose skippability, and Home shelf composables must pass primitive `currentSongId: String?` rather than full `Song?` objects.
5. **Contrast & Visual Surface Legibility**:
   - `GlassSwitch` must use a muted high-contrast track (`#6B7080`) when `activeColor.luminance() > 0.65f` (such as `AccentWhite`).
   - Floating bottom navigation and MiniPlayer smoked-glass substrates use `0.88f -> 0.94f` alpha (`0.95f` for `QueueSheet`) so underlying list typography cannot bleed through headlines.
6. **Foreground Service & MediaSession Stability**:
   - Track transitions and gapless/crossfade handovers must never trigger repeated `LofiQMediaSessionService.onStartCommand` storms (`0` extra calls expected across 50 `KEYCODE_MEDIA_NEXT` skips).

---

## 2. Automated CI & Local Unit Guardrails

Every commit and pull request runs `PerformanceRegressionInvariantTest` (`app/src/test/java/com/lofiq/performance/PerformanceRegressionInvariantTest.kt`) alongside the full unit test suite in:
- `./gradlew testDebugUnitTest`
- `./gradlew testReleaseUnitTest`

`PerformanceRegressionInvariantTest` automatically fails the build if:
- Any of `Song`, `Artist`, `Album`, `Playlist`, or `QueueItem` loses `@Immutable`.
- `HomeScreen.kt` or `MainScreen.kt` adds `.playerState.collectAsState` or `.playbackProgress.collectAsState`, or removes `AdaptiveBottomControlsOverlay`.
- Any file under `app/src/main/java/com/lofiq/` reintroduces `SquircleShape` or `OrganicGlassShape`.
- `AmbientAppAtmosphere.kt` exceeds 1 `Canvas(` draw pass, or `AudioPipelineBadge.kt` moves border brush allocation back into composition.
- `AdaptiveScrollTracker` fails horizontal-carousel exclusion or vertical micro-jitter debounce checks.

---

## 3. Mandatory Physical-Device Verification Procedure (`benchmark` Build)

Debug builds disable R8/ProGuard optimizations, include Compose tooling metadata, and lack ART baseline profile compilation, typically inflating frame times by ~4x–6x compared to production builds. **Always run final frame-timing benchmarks against `assembleBenchmark` (`isDebuggable = false`)**:

```powershell
# 1. Build non-debuggable release-optimized benchmark APK
.\gradlew.bat assembleBenchmark --no-daemon --max-workers=2

# 2. Install in-place on connected device & wake screen
adb install -r app\build\outputs\apk\benchmark\app-benchmark.apk
adb shell input keyevent 224

# 3. Cold start timing (3-run median)
adb shell am force-stop com.sargamify.app
adb shell am start -W -n com.sargamify.app/com.lofiq.MainActivity

# 4. 8-swipe scroll benchmark (repeat for Idle, Active Playback, Paused)
adb shell dumpsys gfxinfo com.sargamify.app reset
# ... execute 4 downward + 4 upward swipes ...
adb shell dumpsys gfxinfo com.sargamify.app
adb shell dumpsys meminfo com.sargamify.app
```

---

## 4. Acceptance Criteria Before Release Sign-Off

- **Cached Cold Start (`benchmark`)**: `< 750 ms` (`TotalTime`)
- **Scroll Jank (`benchmark` @ 120Hz, Idle / Playing / Paused)**: `< 5.0%` Janky Frames, `0–1` Missed Vsyncs, `0` Slow Bitmap Uploads
- **50-Track Transition Storm**: `0` redundant `onStartCommand` restarts, non-stalling `PLAYING(3)` final state
- **Screen-Off Continuous Playback**: Uninterrupted `PlaybackState` position advancement, stable/reclaimed `TOTAL PSS`, active `ExoPlayer:WakeLockManager` + `AudioMix` without leaks
- **Unit & Security Suites**: `0` failures in `testDebugUnitTest`, `testReleaseUnitTest`, `node test/firestore_rules_test.js`, and `node scripts/validate_release_artifacts.mjs`
