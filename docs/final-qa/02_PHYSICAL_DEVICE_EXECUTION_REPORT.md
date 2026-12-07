# 02 — Physical Device Execution Report (`LOFIQ FIX 30`)

## 1. Device, OS, Display & Clean-State Telemetry (ADB Verified)

| Attribute | Observed Device Value |
|---|---|
| **ADB Serial / Transport** | `10BE8N26DG000U7` (`device`, `transport_id:1`) |
| **Manufacturer / Model / Product** | `vivo V2404` (`product:V2404i`) |
| **OS Version / SDK** | Android `16` (API `36`) |
| **Display Resolution / Density** | `1080 x 2392`, `440 dpi` |
| **Supported Refresh Modes** | `[120.00001, 90.0, 60.000004]` Hz (Active mode: `120Hz`, `modeId: 1`) |
| **RAM** | `MemTotal: 7480660 kB` (~`7.13 GiB`), `MemAvailable: 3481860 kB` (~`3.32 GiB`) |
| **Storage (`/data/user/0`)** | `105G` total, `84G` free (`20%` used) |
| **Battery / Thermal Preflight** | `100%`, `28.9°C` (`temperature: 289`), `status: 2` (charging) |
| **Pre-QA Package Presence** | None (`com.sargamify.app` not previously installed — clean slate) |

## 2. QA Builds Executed & Verified on Device

| Build Type | Artifact Copy (`C:\Users\Afsal Hashim\Downloads\`) | Size (bytes) | SHA-256 | Signer | Runtime Flags |
|---|---|---:|---|---|---|
| **Debug QA (Initial)** | `LofiQ-FIX30-Latest-debug.apk` *(overwritten with Final)* | `33,841,430` | `8B72F6E6129A3298F7D05624B8AC6BC3469603568F8820FF509E8D6C665B96F8` | `CN=Android Debug` (`17:E1:D3:...`), V2=`true` | `isDebuggable = true`, R8 OFF |
| **Debug QA (Final Post-Fix)** | `LofiQ-FIX30-Final-QA-debug.apk` + `LofiQ-FIX30-Latest-debug.apk` | `34,592,419` | `F4D999A3E12547108FCC105B9B80CC49B524BA0DB970954450C1AB6316DDD340` | `CN=Android Debug` (`17:E1:D3:...`), V2=`true` | `isDebuggable = true`, R8 OFF, `google-services.json.example` (non-prod) |
| **Benchmark QA (R8 + Minified)** | `LofiQ-FIX30-Benchmark-QA.apk` | `9,633,204` | `EABB3C45C98147CD82A309064A6BAB2BDB5F2471DB71C5A654442A164641EEC9` | `CN=Android Debug` (`17:E1:D3:...`), V2=`true` | `isDebuggable = false`, `isMinifyEnabled = true`, `isShrinkResources = true` |

## 3. Execution Scope Summary Across Checklist Groups A–K

| Group | Status | Summary of Real-Device Verification |
|---|---|---|
| **A — First Launch & Onboarding** | **PASS (Post-Fix)** | Notification permission prompt handled; non-dismissible Step 1 modal, `>= 3` language validation (`0/3`, `2/3` disabled; `3/3` enabled), Step 2 Back preservation, `All` vs `Malayalam` filter differentiation & `"Rahman"` ranking fixed and re-verified (`LofiQ-FIX30-Final-QA-debug.apk`) |
| **B — HomeScreen Discovery & Artists** | **PASS (Post-Fix)** | `Recently Played` top 2-column slot separated from `Quick Picks`; `Your Malayalam Mix` / `Artists You Love` verified portraits (`Udit Narayan`, `Sujatha Mohan`, `A.R. Rahman`); foreign DJ upload leak (`Dj Sereno Bom-Official`) eliminated & verified `Has Dj Sereno? False`; double-tap Home scroll-to-top & expand verified |
| **C — Search & Synced Lyrics** | **PASS (Post-Fix)** | Multi-entity Search (`All`, `Songs`, `Albums`, `Artists`, `Playlists`) verified (`kun faya kun`, `rockstar`); IME auto-hide on FullPlayer expansion verified (`mInputShown=false`); Devanagari synced lyrics (`LRCLIB`) & `LyricsRepository` stub continuation verified |
| **D — Playback, Queue & Language Lock** | **PASS** | Malayalam (*Theerame* -> *Thaniye*, *Vaanam*, *Kadukittu Varuthoru*, *Jeevana*, *Oru Mezhuthiriyude*, *Himagirinirakal*, *Nilavinte Neelabhasma*) & Hindi (*Kun Faya Kun* -> *Tum Tak*, *Chaiyya Chaiyya*, *Tum Se Hi*) strict lock verified; cold-boot paused restore (`Play`, `isPlaying=false`) verified; 30-skip stress churn passed with zero leaks |
| **E — Crossfade, Audio Pipeline & Equalizer DSP** | **PASS** | Dual-slot handover (`Slot A` -> `Slot B`) observed in `AudioPipelineDialog` (`Source: JioSaavn AAC-LC 320 kbps` / `YouTube AAC-LC ~169 kbps`, `c2.android.aac.decoder`, honest `Format: Unknown` & `—` where unverified); 10-band EQ (`Bass Boost`, Peak Guard soft limiter, `Track Gain: Unavailable`) & `Enable Equalizer` switch `contentDescription` verified |
| **F — Downloads, Offline & Storage** | **PASS (Post-Fix)** | Fixed P0 `SystemForegroundService` `dataSync` crash; live `TrackDownloadWorker` download completed (`Theerame - Sushin Shyam , K. S. Chithra & Sooraj Santhosh.m4a`, `9,983,110 bytes`); visible in `Downloads` (`Saved to Music/LofiQ`, `9.5 MB`) & `Local Music`; Airplane/offline playback verified (`PLAYING(3)`, `AudioTrack state:started`) with Wi-Fi/Data restoration |
| **G — Screen-Off & MediaSession Continuity** | **PASS (Post-Fix)** | `mWakefulness=Asleep` playback continued (`PLAYING(3)`); hardware `KEYCODE_MEDIA_NEXT` advanced tracks + Auto-recovery (`attempt=3` -> JioSaavn 320kbps); `ForegroundServiceStartNotAllowedException` caught cleanly in `LofiQMediaSessionService` (0 re-test exceptions) |
| **H — Adaptive Nav, Settings & Subpages** | **PASS** | Scroll collapse (`CircleShape` Home/Search + MiniPlayer), compact lock on Settings (`Player & UI`, `Network`, `Storage`, `System, About & Updates`), `Seekbar Style`, `Sleep Timer`, `Developer` (`@itsafxal`), contextual `Library` compact button in Downloads/LocalMusic all verified |
| **I — Liquid Glass, Accessibility & Font Scale** | **PASS (With Minor Notes)** | `Kyant0/backdrop` refraction across MiniPlayer, BottomNavBar, Account Popover, Music Preferences & Song Menu verified; `1.3x` font scale layout clean (`HomeScreen`); `FullPlayerSheet` background `clearAndSetSemantics` isolation fixed (`0` leaked background texts); EQ switch `contentDescription` fixed; minor Settings search row wrapper unlabeled node noted |
| **J — 120Hz Perf, Memory & R8 Verification** | **PASS** | R8 Benchmark APK (`9.63 MB`) Cold Start mean `467.3 ms` (`540/427/435 ms` < `750 ms`), Idle `11` frames, Scroll `4.80%` jank (`1` missed vsync), Paused `0` frames / `0.00%` jank, 30-skip churn `0` crashes & Dalvik heap `-1.96 MB` |
| **Offline Notification & Recovery (F30-26)** | **PASS** | `svc wifi disable` triggered top Liquid Glass `No Internet Connection` toast + `Ready Offline` shelf while downloaded *Theerame* continued playback uninterrupted; Wi-Fi restored cleanly (`wifi_on=1`) |
| **Material 3 Recently Played Carousel (F30-30)** | **PASS (Post-Fix)** | Verified fixed-height (`182–216.dp`) `HorizontalMultiBrowseCarousel` with simultaneous Large/Medium/Narrow cards, width-adapted ellipsis overlay, no auto-play on scroll, and `.size(560, 560)` decode fix |
| **Debug / Benchmark QA Summary (Post-F30-31)** | **PASS (Dev QA)** | Post-fix Debug APK (`35,065,413 bytes`, `SHA-256: 0E327FAED29CCF0ABB95C8A9C80839402805DB0D64B8128C819BA23B1156999D`) installed in-place cleanly on `vivo V2404`; `0` FATAL / `0` ANR / `0` SQLite / `0` FGS crashes |
| **K — Infrastructure, Auth, Signed Release & Hardware** | **PARTIAL / BLOCKED** | `release_infra_test` (`13/13`) & `firestore_rules_test` (`60/60`) passed; Vercel `v1.2.1` matches local; **Blocked** on missing production `google-services.json`, missing release `.jks` (`62:31:BD:...`), stale Netlify `v1.0.1`, physical BT/USB DAC hardware (`BLUETOOTH_CONNECT=false`), and multi-hour endurance (halted cleanly without fabrication) |
