# FIX 28 — Complete Architecture, Accessibility, Startup, Memory & Performance Report

**Date**: December 6, 2026  
**Scope**: Project-wide architecture, startup latency, Compose recomposition & state isolation, CPU/GPU/120Hz readiness, memory/cache bounds, resource & coroutine lifecycle cleanup, DSP & Download cross-integration hardening, dead-code & dependency classification, skipped-test classification, and accessibility hardening (`[SOURCE VERIFIED]`, `[UNIT TEST VERIFIED]`, `[INTEGRATION TEST VERIFIED]`, `[HARDWARE VERIFICATION PENDING]`, `[PRODUCTION VERIFICATION PENDING]`).  
**Baseline Metadata**: `applicationId = "com.sargamify.app"`, `compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`, `versionCode = 74`, `versionName = "1.2.1"`, `LofiQDatabase.DATABASE_VERSION = 2` (`[SOURCE VERIFIED]`).

---

## 1. Executive Summary

| Audit Domain | Confirmed Defects Fixed | Verified Status | Evidence |
|---|---|---|---|
| **Startup & HTTP Pools** | Shared Hilt `OkHttpClient` wired into Coil `ImageLoader`; removed duplicate `schedulePeriodicUpdateCheck` in `MainActivity`; replaced ad-hoc `CoroutineScope` in `LofiQApp` with supervised `appScope` | Hardened | `[SOURCE VERIFIED]` |
| **Network/Stream/Bitmap Leaks** | Wrapped OkHttp `Response`s in `.use { }` (`AppUpdateManager`); moved `LyricsShareCardHelper` artwork loading off `Dispatchers.Default` onto `Dispatchers.IO` with `inSampleSize` downsampling, `try/finally` bitmap recycle & `HttpURLConnection.disconnect()` | Fixed & Verified | `[SOURCE VERIFIED]` / `[UNIT TEST VERIFIED]` |
| **Memory, Caches & Lifecycle** | Bounded `prefetchedArtworkUrls` (256), `dislikedSessionSongIds` (320), consistent `sessionRemovedCanonicalKeys` helper, canceled `artworkJob`/`prefetchArtworkJob` & metered-network guard on prefetch in `PlaybackEngine`; added idempotent `release()` + scope cancellation to `AudioRoutingManager`, `NetworkQualityMonitor`, `AudioPipelineMonitor`; enforced `MAX_CACHED_SHELVES` on `HomeFeedCacheManager.loadSingleShelfFromDisk`; periodic `ResolutionCache` disk expiry pruning; `.await()` & stale-prune debounce in `ListenTogetherManager` | Fixed & Verified | `[SOURCE VERIFIED]` / `[UNIT TEST VERIFIED]` |
| **DSP & ReplayGain Integration** | Hoisted `System.currentTimeMillis()` limiter timestamp update out of per-sample loop to once-per-buffer in `LofiQDspAudioProcessor`; prioritized RFC 7845 Opus `R128_*` tags over `REPLAYGAIN_*` on dual-tagged files in `ReplayGainParser` to prevent `OpusHead.output_gain` double-application | Fixed & Verified | `[SOURCE VERIFIED]` / `[UNIT TEST VERIFIED]` |
| **Download Engine Hardening** | Added `onCallCreated` instant HTTP `Call.cancel()` unblocking in `HttpRangeTransferEngine`; reset stale partial file & range metadata on HTTP `206`/`416` representation drift; cleaned `songExecutionMutexes`/`activeJobTokens`/`controlActions`/`activeHttpCalls` after completion/cancellation/deletion; serialized `cancelDownload`/`deleteDownload`/`deleteAllDownloads` cleanup with active job tokens and job join | Fixed & Verified | `[SOURCE VERIFIED]` / `[INTEGRATION TEST VERIFIED]` |
| **Compose State Isolation & A11y** | Isolated `DetailScreen` to `currentSongFlow` + `isPlayingFlow`; isolated `DownloadsScreen` `downloadStates` out of `LibraryScreen` root; isolated `FullPlayerSheet` download state observation per `currentSong.id`; added `Role.Tab`/`Role.Button`/`Role.Switch`/`Role.RadioButton`, `selected`, `ProgressBarRangeInfo` + `setProgress`, buffering/play-pause labels, `>=44–48dp` interactive hit bounds, and `heightIn` font-scaling compliance | Fixed | `[SOURCE VERIFIED]` |
| **Dependencies & Dead Code** | Removed unused `retrofit` & `retrofitKotlinxSerialization` declarations from `libs.versions.toml` and `app/build.gradle.kts`; classified dormant screens/services (`AuthScreen`, `CrashReportActivity`, `ScrobbleManager`, `DiscordPresenceManager`, `ProfileScreen`, `@Deprecated MusicVibeEngine`) | Cleaned / Documented | `[SOURCE VERIFIED]` |
| **Hardware & Production Gate** | Real 90Hz/120Hz frame pacing, TalkBack screen-reader traversal, real Bluetooth/crossfade thermal & battery endurance, and live Google Services (`google-services.json`) | Deferred to FIX 29 / FIX 30 | `[HARDWARE VERIFICATION PENDING]` / `[PRODUCTION VERIFICATION PENDING]` |

---

## 2. Detailed Architecture, Memory & Lifecycle Findings

1. **Startup & Network Pool Sharing (`[SOURCE VERIFIED]`)**:
   - [`LofiQApp.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/LofiQApp.kt) previously allowed Coil to build a private internal `OkHttpClient` (duplicate thread pool & connection pool). Injected `dagger.Lazy<OkHttpClient>` and wired `.okHttpClient { okHttpClient.get() }` inside `newImageLoader()`, alongside a supervised `appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)`.
   - [`MainActivity.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/MainActivity.kt) previously invoked `appUpdateManager.schedulePeriodicUpdateCheck(applicationContext)` redundantly on every activity launch even though `LofiQApp.onCreate()` already schedules it asynchronously. Removed the duplicate call.
   - Startup `PlaybackEngine` instantiation during Hilt graph creation injects both singleton ExoPlayers (`PlaybackModule`), `AudioRoutingManager`, `NetworkQualityMonitor`, and Room DAOs lazily (`RoomDatabase` opens on first query). `[HARDWARE VERIFICATION PENDING]` for cold-start millisecond telemetry (`am start -W`).

2. **Resource, Socket & Bitmap Hygiene (`[SOURCE VERIFIED]`, `[UNIT TEST VERIFIED]`)**:
   - [`AppUpdateManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/update/AppUpdateManager.kt): Both `fetchMetadataFromEndpoint` and `executeApkDownload` now wrap `okHttpClient.newCall(request).execute()` in `.use { response -> ... }`, eliminating socket/stream leaks on HTTP errors or empty bodies (`Fix28ArchitectureLifecycleAndIntegrationTest`).
   - [`LyricsShareCardHelper.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/data/lyrics/share/LyricsShareCardHelper.kt): Moved bitmap rendering and artwork network loading from `Dispatchers.Default` onto `Dispatchers.IO`, guaranteed `conn?.disconnect()` in `finally`, wrapped `bitmap.recycle()` in `try/finally`, and added `inJustDecodeBounds` + `inSampleSize` decoding (`reqSizePx = 192`) for the footer thumbnail.

3. **Bounded Session Caches & Singleton Release Hygiene (`[SOURCE VERIFIED]`, `[UNIT TEST VERIFIED]`)**:
   - [`PlaybackEngine.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/playback/engine/PlaybackEngine.kt):
     - Capped `prefetchedArtworkUrls` at `MAX_PREFETCHED_ARTWORK_URLS = 256`, capped `dislikedSessionSongIds` at `MAX_SESSION_EXCLUDED_KEYS = 320`, unified `addExcludedCanonicalKeyLocked` across queue removals/dislikes/pruning, cleared both sets and canceled `artworkJob`/`prefetchArtworkJob` in `stopLocked()` and `release()`.
     - Wired `prefetchArtworkJob` cancellation/assignment in `triggerUpcomingPrefetch()` and gated Coil background image warm-up on unmetered networks (`!isMetered`, guarded via `runCatching` for test doubles).
     - Extended `release()` to cancel `lyricsTranslationJob`, `artworkJob`, `prefetchArtworkJob`, clear `sessionHandoverCallback`, and invoke `networkQualityMonitor.release()`.
   - [`AudioRoutingManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/common/AudioRoutingManager.kt), [`NetworkQualityMonitor.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/common/NetworkQualityMonitor.kt), and [`AudioPipelineMonitor.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/playback/engine/AudioPipelineMonitor.kt): Added `AtomicBoolean`-guarded idempotent `release()` methods canceling coroutine scopes and unregistering system callbacks/listeners.
   - [`HomeFeedCacheManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/data/repository/HomeFeedCacheManager.kt): `loadSingleShelfFromDisk` now invokes `evictExcessShelvesIfNeeded()` (`MAX_CACHED_SHELVES = 44`).
   - [`ResolutionCache.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/resolver/cache/ResolutionCache.kt): Added 6-hour-throttled `pruneExpiredDiskEntriesIfDue()` on `put()` writes so stale disk rows do not accumulate in SQLite.
   - [`ListenTogetherManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/sync/ListenTogetherManager.kt): Added `.await()` on `sendReaction` Firestore writes so error fallback triggers reliably, and debounced host stale-participant pruning (`>= 5s`).

---

## 3. DSP, ReplayGain & Download Engine Cross-Integration

1. **DSP & Opus R128 Accuracy (`[SOURCE VERIFIED]`, `[UNIT TEST VERIFIED]`)**:
   - [`LofiQDspAudioProcessor.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/audio/dsp/LofiQDspAudioProcessor.kt): Moved `lastLimiterTriggeredMs = System.currentTimeMillis()` outside the inner `while (frame < frameCount)` loop using a per-buffer boolean flag, removing tens of thousands of clock syscalls per second during peak limiting on ExoPlayer's audio thread.
   - [`ReplayGainParser.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/audio/dsp/ReplayGainParser.kt): Prioritized RFC 7845 Opus `R128_TRACK_GAIN` / `R128_ALBUM_GAIN` over `REPLAYGAIN_*` on dual-tagged Opus files (`r128Track ?: rgTrack`), ensuring streams where `MediaCodec` already applies `OpusHead.output_gain` never double-apply pre-header ReplayGain offsets.
   - **Architectural Note**: Dual-player crossfade runs `LofiQDspAudioProcessor` upstream of `AudioTrack.setVolume` inside `PlaybackModule`. Equal-power sum can peak around `+3 dB` at midpoint on maximum-level masters; hardware speaker/Bluetooth dynamics require FIX 30 physical-device listening checks (`[HARDWARE VERIFICATION PENDING]`).

2. **Download Engine Concurrency & Recovery (`[SOURCE VERIFIED]`, `[INTEGRATION TEST VERIFIED]`)**:
   - [`HttpRangeTransferEngine.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/data/download/HttpRangeTransferEngine.kt): Added `onCallCreated: ((okhttp3.Call) -> Unit)?` callback invoked prior to `.execute()`.
   - [`TrackDownloadManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/data/download/TrackDownloadManager.kt):
     - Tracked active OkHttp calls in `activeHttpCalls` and canceled them immediately on `pauseDownload`, `cancelDownload`, `deleteDownload`, and `deleteAllDownloads`, unblocking `input.read()` without waiting for `readTimeout`.
     - Fixed the HTTP `206`/`416` representation mismatch failure loop: when `ExpiredOrAuthRequired` reports `httpCode == 206 || httpCode == 416`, the partial file and range validators (`expectedTotalBytes`, `eTag`, `lastModified`, `acceptRangesSupported`) reset cleanly before retrying with the refreshed stream URL (`Fix25HttpRangeIntegrationTest`). Also reset `acceptRangesSupported` when `repChanged == true`.
     - Guarded `cancelDownload`, `deleteDownload`, and `deleteAllDownloads` with `activeJobTokens[songId] = -2L`, `priorJob?.join()`, `songExecutionMutexes`, legacy cache `.part` cleanup, and cancellation re-checks before Room commit in `finalizeVerifiedDownload`, plus map cleanup (`cleanupSongTrackingMaps`).

---

## 4. Compose Recomposition Isolation & Accessibility Hardening

1. **Recomposition State Isolation (`[SOURCE VERIFIED]`)**:
   - [`DetailScreen.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/detail/DetailScreen.kt): Replaced monolithic `playbackEngine.playerState.collectAsState()` with isolated `currentSongFlow` + `isPlayingFlow`.
   - [`LibraryScreen.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/library/LibraryScreen.kt): Moved `downloadStates` collection from `LibraryScreen` root into `DownloadsScreen`.
   - [`FullPlayerSheet.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/player/FullPlayerSheet.kt): Replaced root collection of the full `downloadMap` with per-track `downloadManager?.downloads?.map { it[currentSong.id] }?.distinctUntilChanged()` so 200ms progress ticks of unrelated downloads do not recompose the open player sheet.

2. **Accessibility Semantics, Touch Targets & Font Scaling (`[SOURCE VERIFIED]`, `[HARDWARE VERIFICATION PENDING]` for live TalkBack sweep)**:
   - Added `Role.Tab` + `selected` semantics across [`BottomNavBar.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/ui/navigation/BottomNavBar.kt), [`GlassComponents.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/ui/components/glass/GlassComponents.kt) (`GlassSegmentedControl`), [`LibraryScreen.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/library/LibraryScreen.kt) (`ProviderFilterRow`), [`SearchScreen.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/search/SearchScreen.kt) (`SearchFilterCategory`), [`EqualizerScreen.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/equalizer/EqualizerScreen.kt), and [`MusicOnboardingScreen.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/onboarding/MusicOnboardingScreen.kt).
   - Added `ProgressBarRangeInfo`, formatted `stateDescription`, and `setProgress` actions to custom Canvas sliders/faders/knobs: [`VerticalEqFader.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/equalizer/components/VerticalEqFader.kt), [`RotaryKnob.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/equalizer/components/RotaryKnob.kt), [`AnimatedWaveformSeekbar.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/ui/components/AnimatedWaveformSeekbar.kt), [`CustomPlayerSeekbar.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/ui/components/seekbar/CustomPlayerSeekbar.kt), and [`ThinSlider.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/ui/components/ThinSlider.kt).
   - Added TalkBack buffering/play-pause/collapse/queue labels & clickable fallbacks in [`LiquidAnimation.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/ui/animation/LiquidAnimation.kt), [`FullPlayerSheet.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/player/FullPlayerSheet.kt), [`MiniPlayer.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/miniplayer/MiniPlayer.kt), dynamic favorite descriptions in [`SongRow.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/ui/components/SongRow.kt), single merged switch/radio focus targets in [`SettingsScreen.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/settings/SettingsScreen.kt), enlarged cramped icon hit boxes (`SongRow`, `AlbumCard`, `SettingsSearchBar`, `FullPlayerSheet` top pill), and replaced clipping `height(...)` modifiers with `heightIn(min = ...)` in `HomeRecentlyPlayedGridShelf`, `CompactSongRowCard`, `SettingsSearchBar`, `GlassSegmentedControl`, `VerticalEqFader`, `ThinSlider`, and `MusicOnboardingScreen` buttons.

---

## 5. Dead-Code, Dependencies & Skipped-Test Classification (`[SOURCE VERIFIED]`)

- **Dependencies Cleaned**: Removed unused `retrofit` (`2.11.0`) and `retrofitKotlinxSerialization` (`1.0.0`) from `gradle/libs.versions.toml` and `app/build.gradle.kts` (zero call sites across `app/src`).
- **Dormant / Unreachable Code Audit**:
  - `ProfileScreen` (`MainScreen.kt` registers route `"profile"`, unreachable because `BottomNavBar` renders `Home`, `Library`, `Search` and top-bar profile button opens `showProfileMenu`).
  - `CrashReportActivity` (declared in `AndroidManifest.xml:225` with zero `Intent` callers).
  - `AuthScreen` + `FirebaseAuthViewModel` (superseded by `LoginDialog`).
  - `ScrobbleManager` (`LastFmScrobbler`, `ListenBrainzScrobbler`) and `DiscordPresenceManager` (zero production callers; preserved non-destructively in repo).
  - `@Deprecated MusicVibeEngine` (unreachable from production queue paths; explicitly retained for `Fix17ComprehensiveRegressionTest` backward compatibility).
- **Skipped Unit Tests (`11` total in Debug & Release)**: Every skipped test is an intentional live-network probe / `-DrunLiveDiscoveryAudit=true` gated test (`5` `@Ignore` probe classes: `LiveResolverDiagnosticsExecutionTest`, `LiveResolverVerificationTest`, `YouTubeClientTest`, `YouTubeStreamExtractorRegressionTest`, `InnerTubeClientProbeTest`; `5` `assumeTrue`-gated methods across `LiveRecommendationQualityAuditTest`, `LiveSearchAndLyricsAuditTest`, `LiveQueueRecommendationAuditTest`). Zero core offline unit or integration tests are skipped.

---

## 6. Automated Verification Results

| Check | Result | Notes | Evidence |
|---|---|---|---|
| `:app:testDebugUnitTest` | `86` suites, `562` total, `551` passed, `0` failed, `11` skipped | Sequential `--max-workers=2`; temporary `google-services.json` removed cleanly in `finally` | `[UNIT TEST VERIFIED]` / `[INTEGRATION TEST VERIFIED]` |
| `:app:compileReleaseKotlin` + `:app:testReleaseUnitTest` | `86` suites, `562` total, `551` passed, `0` failed, `11` skipped | Full Release parity verified (`R8`/`ProGuard` compilation + tests) | `[UNIT TEST VERIFIED]` / `[INTEGRATION TEST VERIFIED]` |
| `node test/firestore_rules_test.js` | `60` passed, `0` failed (`60` total) | Host/guest authorization & abuse rules | `[INTEGRATION TEST VERIFIED]` |
| Google Services / Firebase Live Config | `app/google-services.json` absent (intentional pre-FIX 29 guard) | Blocker preserved for FIX 29 Infrastructure Readiness | `[PRODUCTION VERIFICATION PENDING]` |
