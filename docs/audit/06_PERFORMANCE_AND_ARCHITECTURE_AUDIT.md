# Performance, Architecture, Storage & Testing Audit (`06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md`)

---

## 1. Project Architecture & Code Quality (`[SOURCE VERIFIED]`)

| Dimension | LofiQ Music | BitChord | LastWave Native | SuvMusic |
|---|---|---|---|---|
| **Module Structure** | Single-module (`:app`) w/ clean subpackages | 5 modules (`:app`, `:shared`, `:sharedUi`, `:tv`, `:wearos`) | 3+ modules (`:app`, `:core`, `:wear` + `:audio`) | 13 modules (`:app`, `:composeApp`, `:core:*`, `:extractor`, `:lyric-*`, `:media-source`, `:scrobbler`, `:updater`) |
| **DI Architecture** | Pure Hilt (`@HiltAndroidApp`, `AppModule`, `DatabaseModule`, `PlaybackModule`, `ResolverModule`) | Mixed manual singletons (`AppSettings`, `SourceRegistry`, `EncryptedPrefs`) + Android Context services | Pure Hilt + native JNI `.so` | Hilt (Android) + Koin (KMP `:composeApp`) |
| **UI State & Flow Isolation** | Root screens collect ONLY `currentSongFlow` & `isPlayingFlow`; `playbackProgress` isolated in leaf composables; `@Immutable` enforced by CI tests | `StateFlow` in `MainViewModel` + `PlaybackService` + `Lifecycle.collectAsStateWithLifecycle` | Granular Compose state + dynamic `compositionLocalOf` for Liquid Glass backdrop (`LiquidGlass.kt:89` prevents subtree recomposition) | Flow collectors + `compose-stability.conf` + native SIMD scorer (`NativeRecommendationScorer`) |
| **God-Class / Technical Debt** | `PlaybackEngine.kt` (**4,049 lines**), `SettingsScreen.kt` (2,001), `HomeViewModel.kt` (1,958), `HomeScreen.kt` (1,857) + **dead code**: `CrashReportActivity`, `AuthScreen`, `ScrobbleManager`, `DiscordPresenceManager`, `ProfileScreen` | `PlaybackService.kt` (**10,997 lines**), `MainActivity.kt` (6,671), `NowPlayingScreen.kt` (4,767), `CrossfadeController.kt` (4,492) | `MusicPlayer.kt` (**9,708 lines**), `SettingsScreen.kt` (3,737), `InnerTubeMusicApi.kt` (3,169), `NativeProcessingAudioSink.kt` (2,393) | `MusicPlayer.kt` (**4,097 lines**), `SessionManager.kt` (**3,505 lines**), `HomeScreen.kt` (2,285) |
| **Maintainability Assessment** | LofiQ is **simpler overall than BitChord/LastWave** (avoiding KMP/TV/Wear/C++ complexity) yet shows local god-class bloat in `PlaybackEngine` and `HomeViewModel` | High feature power at high architectural complexity in `PlaybackService`/`MainActivity` | High C++/JNI/Audio complexity; cleaner modular `:audio`/`:wear` separation | Clean Gradle feature modules (`:lyric-*`, `:updater`, `:scrobbler`) undermined by 3,505-line `SessionManager` & only 4 test files |

---

## 2. Startup, Runtime Performance, Network & Database Efficiency

### Startup Architecture (`[SOURCE VERIFIED]`)
- **LofiQ Music**: `LofiQApp.onCreate()` (`25-134`) installs crash listener, tracks foreground state, and pushes Firebase App Check, update checks, background sync, and widgets to `Dispatchers.IO`. `MainActivity.onCreate()` (`85-98`) pre-warms icon alias, `homeFeedCacheManager.loadFromDisk()`, and Room `HomeFeedCacheManager` via **single SQLite `getByPrefix` batch query** (`Daos.kt:223-224`). No splash animation delay (`LofiQAnimatedSplashScreen` removed in FIX 12). Cold-boot restore keeps player paused.
- **BitChord / LastWave / SuvMusic**: BitChord runs Baseline Profile benchmarks + async cache restore; LastWave explicitly clears idle BotGuard WebView (`LastWaveApplication.kt:189`) to reclaim WebView memory + logs `PlaybackStartupLog` timestamps; SuvMusic includes a Baseline Profile and `CrashLoopGuard` safe mode.

### Compose & Memory Risks in LofiQ (`[SOURCE VERIFIED]`)
1. **`LazyColumn`/`LazyRow` `contentType` gaps**: `HomeScreen`'s outer `LazyColumn` specifies `key` and `contentType`, whereas `SearchScreen` results (`480`), `LibraryScreen` playlists (`1081`), `CollectionDetailScreen` (`543`), and `QueueSheet` (`502`) omit `contentType` (low impact when row types are homogeneous). `AlbumSongsSheet:170` and `AddToPlaylistDialog:175` omit `key`.
2. **Unbounded in-memory caches**: `LyricsRepository.memoryCache` (`ConcurrentHashMap`, `LyricsRepository.kt:23`), `QueueRecommendationEngine` (`radioContinuationBySeed`, `resolvedVideoIdCache`, `catalogEnrichmentCache` at `:97-99`), `PlaybackEngine.prefetchedArtworkUrls` (`:215`), and `HomeViewModel.shelfCache` (`:191`) lack strict max-entry eviction (`LruCache`/bounded `LinkedHashMap`), unlike `ResolutionCache` (`100`) and `ArtistImageProvider` (`250`).
3. **Oversized `AsyncImage` omissions**: `CollectionDetailScreen:573`, `AlbumSongsSheet:94`, and `SpotifyScreen:207,303` call `AsyncImage` directly without `ArtworkImage`'s exact `.size(px)` constraint (relying solely on Coil global memory/disk limits).
4. **Unmanaged `CoroutineScope` in `MusicWidgetActionReceiver`** (`:31, 73`): Launches `CoroutineScope(Dispatchers.IO)` inside `BroadcastReceiver.onReceive` without `goAsync()`, risking premature process kill before widget toggle completes.
5. **Dual-Player RAM trade-off (`[INFERRED]`)**: Keeping two singleton `ExoPlayer` instances (`15s-45s` + `12s-35s` buffers) improves crossfade reliability over `MixTailPlayer` allocation churn, at a modest persistent memory overhead.
6. **Runtime Benchmark Notice (`[UNVERIFIED]`)**: Existing LofiQ docs (`docs/PERFORMANCE_BASELINE.md`: Vivo `V2404`, `578ms` cached cold start, `2.51%` active scroll jank, `0` missed vsyncs; `docs/REAL_DEVICE_PERFORMANCE_REPORT.md`: OPPO `CPH2761`, `0.46%` extended jank) represent **`[DOCUMENTATION CLAIM]`** prior to FIX 15–18. Cross-app CPU, GPU, FPS, battery, and 90/120/144Hz runtime numbers are **`[UNVERIFIED]`** because building/installing APKs was prohibited in this audit.

### Proposed Controlled Benchmark Plan (`[INFERRED]`)
- Build non-debuggable `benchmark` / `release` variants of all 4 apps on a single 120Hz reference device (`adb shell cmd package compile -m speed-profile`) under identical Wi-Fi, 50% volume, and seeded Malayalam/English test playlists.
- Collect `am start -W` (10 cold starts), `dumpsys gfxinfo <pkg> framestats` (30s idle Home scroll, active scroll, 20-skip storm, 500ms-settled Full Player sheet), `dumpsys meminfo` before/after 30 minutes continuous playback with screen off (`adb shell dumpsys battery` + `batterystats`).

---

## 3. Database, Storage, Downloads & Network Reliability (`[SOURCE VERIFIED]`)

- **Database Safety**:
  - **SuvMusic**: Version `14` (`AppDatabase.kt`) with 3 explicit migrations and `DatabaseModule.kt:36` explicitly banning `fallbackToDestructiveMigration()` (`"a schema mismatch must fail loudly"`).
  - **LofiQ Music**: Room v10 (`LofiQDatabase`) with **`fallbackToDestructiveMigration()`** (`DatabaseModule.kt:23`) — risks wiping user playlists/favorites/history on an unmigrated schema bump.
  - **LastWave-Native**: Room v16 (`AppDatabase`) with 12 migrations (`DatabaseModule.kt`) — also leaves `.fallbackToDestructiveMigration()` (`:324`) enabled as safety net.
- **Network Recovery**: **LofiQ Music** leads with single-callback validated `NetworkQualityMonitor` (`SWITCHING` debounce, captive portal detection, Data Saver) + `BoundedNetworkRetryPolicy` + `PlaybackNetworkRecoveryPolicy` (`PendingPlaybackRecovery` auto-restoring on reconnect ONLY when `playbackIntent == PLAY`).
- **Downloads & Local Music**: **LastWave-Native** leads on storage richness (`SafTreeFiles`, `Mp4FlacRemuxer`, `WebmOpusRemuxer`, `AudioTagWriter`), while **BitChord** (`Downloader.kt` 512KB chunked range GETs at ~`5.7 MB/s`) avoids YouTube's single-stream throttling (`~15 KB/s`). LofiQ handles `.part` staging, `Range` resume, `WAITING_FOR_NETWORK`, and ID3/MP4 tagging cleanly, but retains deprecated `MediaStore.DATA` deletion queries (`TrackDownloadManager.kt:809,889`) and an API 30+ broken public `File` write fallback (`:681-686`).

---

## 4. Automated Testing & Regression Protection (`[SOURCE VERIFIED]` / `[TEST VERIFIED]`)

| Metric | LofiQ Music | BitChord | LastWave Native | SuvMusic |
|---|---|---|---|---|
| **Test File Count** | **70** (`app/src/test`: 69 + `com/sargamify`: 1 + `androidTest`: 1) | **227** (`app`: 183, `shared`: 9, `tv`: 2 + 5 androidTest) | **238** (`app`: 230, `core`: 1, `wear`: 3 + 4 androidTest) | **4** (`3` unit + `1` androidTest) |
| **Execution Verification** | `[TEST VERIFIED]` `testDebugUnitTest` & `testReleaseUnitTest`: **443 total (413 passed, 0 failed, 30 skipped)** + live 7-scenario multi-refill queue audit | Untrusted repo tests **not executed** (`[SOURCE VERIFIED]`) | Untrusted repo tests **not executed** (`[SOURCE VERIFIED]`) | Untrusted repo tests **not executed** (`[SOURCE VERIFIED]`) |
| **Test Quality Assessment** | Strong static invariants (`PerformanceRegressionInvariantTest`), pure queue/identity/nav suites (`Fix18QueueAccuracyAndLanguageLockTest`, `TrackIdentityMatcherTest`), rate-limit mirror; **Weaknesses**: 40 files rely on relaxed `MockK`, and `ScreenOffPlaybackRegressionTest` (12 tests) & `PlaybackEngineGaplessCrossfadeTest` (9 tests) are **`@Ignore`d** at class level! | Strong real behavior coverage (`MockWebServer`, `TrackMatcherAccentsTest`, `BitPerfect*Test`, `CredentialBackupPolicyTest`, `DiscordWebViewGuardTest`, `AndroidAutoMediaLibraryTest`) | Broad unit & Robolectric/loopback HTTP tests (`AddonHttpTest`, `HybridCencTest`, `AutoEqTest`, `RecommendationRepositoryTest`, `AndroidAutoServiceTest`) | Minimal coverage (`HqSongMatcherTest`, `TTMLParserTest`, boilerplate) — severe regression blind spot |
| **Performance Guardrails** | `PerformanceRegressionInvariantTest` (CI AST check) + documented `PERFORMANCE_BASELINE.md` | Baseline Profile + `StandbyQueueTransferBenchmark` | Baseline Profile + `PlaybackStartupLog` | `compose-stability.conf` + Baseline Profile + `CrashLoopGuard` |
