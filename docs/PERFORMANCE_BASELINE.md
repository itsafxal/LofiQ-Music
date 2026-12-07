# LofiQ Music — Real-Device Performance Baseline

**Baseline Date**: 2026-11-29  
**Application Identity**: `com.sargamify.app` (`versionCode = 74`, `versionName = "1.2.1"`)  
**Primary Reference Device**:
- **Device**: Vivo `V2404` (`PD2404GF_EX_A_16.2.13.1.W30`)
- **OS / SDK**: Android 16 (API 36)
- **SoC / GPU**: Qualcomm Snapdragon `SM7550`, Adreno (TM) 720 (OpenGL ES 3.2)
- **Display**: `1080x2392` @ `120.00 Hz` (`8.33 ms` frame deadline), `90 Hz` & `60 Hz` supported
- **RAM**: `7,480,660 kB` (~7.1 GB total)

---

## Measured Comparison: Pre-Fix Debug vs. Fixed Debug vs. Fixed Benchmark (`isDebuggable = false`, R8 + ART Profile)

| Benchmark Scenario | Pre-Fix Debug APK | Fixed Debug APK | Fixed Benchmark APK (Production-Equivalent Runtime) | Target Budget (`120Hz` / `60Hz`) |
|---|---|---|---|---|
| **Cold Start (Uncached, Permission Prompt)** | `TotalTime = 2168 ms` | — | — | — |
| **Cold Start (Cached Feed, `am start -W`)** | `TotalTime = 969 ms` (`Wait=976 ms`) | `TotalTime = 1954 ms` (`Wait=1958 ms`, immediate post-install first DEX opt) | **`TotalTime = 578 ms`** (`Wait = 597 ms`) | `< 750 ms` |
| **Test A — Idle Home Scroll (8 swipes @ 120Hz)** | `86 / 402` janky (**21.39%**)<br>P50 `10ms`, P90 `34ms`, P95 `53ms`, P99 `121ms`<br>Missed Vsync `28`, GPU P95 `6ms` | `66 / 331` janky (**19.94%**)<br>P50 `14ms`, P90 `32ms`, P95 `81ms`, P99 `150ms`<br>Missed Vsync `22`, GPU P95 `10ms` | **`23 / 680` janky (`3.38%`)**<br>P50 `11ms`, P90 `14ms`, P95 **`16ms`**, P99 **`25ms`**<br>Missed Vsync **`1`**, GPU P95 **`8ms`** | `< 5%` jank<br>P95 `<= 16.6ms` |
| **Test B — Active Playback Home Scroll (8 swipes @ 120Hz)** | `38 / 741` janky (**5.13%**)<br>P50 `13ms`, P90 `19ms`, P95 `40ms`, P99 `101ms`<br>Missed Vsync `26`, GPU P95 `10ms` | `69 / 547` janky (**12.61%**)<br>P50 `13ms`, P90 `23ms`, P95 `34ms`, P99 `97ms`<br>Missed Vsync `30`, GPU P95 `10ms` | **`18 / 717` janky (`2.51%`)**<br>P50 `11ms`, P90 `14ms`, P95 **`15ms`**, P99 **`18ms`**<br>Missed Vsync **`0`**, GPU P95 **`8ms`** | `< 5%` jank<br>`0` missed vsyncs |
| **Test C — Paused Playback Home Scroll (8 swipes @ 120Hz)** | `73 / 474` janky (**15.40%**)<br>P50 `13ms`, P90 `28ms`, P95 `42ms`, P99 `85ms`<br>Missed Vsync `33`, GPU P95 `10ms` | `70 / 456` janky (**15.35%**)<br>P50 `13ms`, P90 `28ms`, P95 `42ms`, P99 `85ms`<br>Missed Vsync `36`, GPU P95 `9ms` | **`23 / 681` janky (`3.38%`)**<br>P50 `10ms`, P90 `14ms`, P95 **`15ms`**, P99 **`20ms`**<br>Missed Vsync **`0`**, GPU P95 **`8ms`** | `< 5%` jank<br>`0` missed vsyncs |
| **Test D — 50 Consecutive `KEYCODE_MEDIA_NEXT` Transitions** | `359 / 2243` janky (**16.01%**)<br>P50 `14ms`, P90 `40ms`, P95 `57ms`, P99 `113ms`<br>`onStartCommand = 5`, PSS `296,292 KB` | `407 / 2726` janky (**14.93%**)<br>P50 `14ms`, P90 `32ms`, P95 `44ms`, P99 **`73ms`**<br>`onStartCommand = 0`, PSS `363,419 KB` | **`294 / 2735` janky (`10.75%`)**<br>P50 `14ms`, P90 `25ms`, P95 **`29ms`**, P99 **`42ms`**<br>`onStartCommand = 0`, GPU P95 `11ms`, PSS `242,871 KB` | Zero FGS restart loop (`<= 1`)<br>P99 `< 50ms` |
| **120s Screen-Off Continuous Playback** | 30s screen-off check passed cleanly on Fixed Debug (`3376ms -> 33299ms`) | `3376ms -> 33299ms` (`+29,923ms`, `PLAYING(3)`) | **`3129ms -> 123235ms`** (`+120,106ms`, `PLAYING(3)`)<br>PSS **`240,896 KB -> 188,851 KB`** (`-52 MB`)<br>Battery Temp **`38.3°C -> 36.1°C`** (`-2.2°C`) | Uninterrupted audio, non-growing RSS/PSS |

---

## Memory & Resource Footprint (Fixed Benchmark APK)

| State | `TOTAL PSS` | `Java Heap` | `Native Heap` | `Graphics` |
|---|---|---|---|---|
| **Idle Home (`Test A`)** | `183,408 KB` | `18,660 KB` | `30,388 KB` | `75,912 KB` |
| **Active Playback (`Test B`)** | `195,667 KB` | `17,304 KB` | `32,532 KB` | `78,496 KB` |
| **After 50 Track Churn (`Test D`)** | `242,871 KB` | `23,292 KB` | `55,608 KB` | `93,464 KB` |
| **Post-120s Screen-Off Settled** | **`188,851 KB`** | — | — | — |

---

## Fix 04 — Recurring HomeScreen Scroll Recomposition & Layout Regression Audit (2026-11-29)

- **Physical Device Status**: No USB-connected ADB device attached during Fix 04 (`adb devices -l` empty); physical-device re-measurement (`gfxinfo` / `meminfo` / Perfetto) remains pending manual hardware verification.
- **Confirmed Source-Level Root Causes Fixed**:
  1. `HomeScreen.kt`: `onGloballyPositioned { profileIconBoundsInRoot = it.boundsInRoot() }` on the scrolling header item wrote Compose `mutableStateOf<Rect?>` read at `HomeScreen` root, invalidating the full `HomeScreen` composition on every vertical scroll frame near top. Replaced with non-snapshot `ProfileMenuAnchorTracker` + snapshot-on-click coordinates and isolated `HomeMenuBlurContainer`.
  2. `HomeViewModel.kt` & `HomeScreen.kt`: `HomeShelf` and `HomeUiState` lacked `@Immutable` (blocking `LazyRow` shelf skipping whenever `HomeScreen` recomposed), and shelves received full `currentSong: Song?` objects rather than `currentSongId: String?`.
  3. `MainScreen.kt`, `BottomNavBar.kt`, `MiniPlayer.kt`, `ArtworkImage.kt`: Projected `SettingsViewModel.uiState` to visual-only `MainVisualSettings` with `.distinctUntilChanged()`, remembered bottom-control callbacks, cached static navigation/miniplayer glass `Brush` & settled shapes outside animation frames, and remembered `ArtistAvatar` Coil `ImageRequest`s.
