# LofiQ Strengths to Preserve, Missing Features & Prioritized Roadmap (`07_MISSING_FEATURES_AND_IMPROVEMENT_ROADMAP.md`)

---

## 1. LofiQ Implementations That Should Be Preserved

Do **not** replace these with reference-app patterns; refine incrementally only where targeted gaps exist:

1. **Centralized `QueueAdmissionGate`, Song-Level Language Lock & `MusicContentClassifier` (`QueueAdmissionGate.kt`, `QueueRecommendationEngine.kt`, `MusicContentClassifier.kt`, `FIX 18`)**:
   - **Why Strong**: Strictly superior to BitChord, LastWave-Native, and SuvMusic for South Asian regional accuracy, preventing Hindi/Tamil drift in Malayalam queues, blocking non-vocal BGM/announcement themes/instrumentals/jukeboxes, and cross-verifying untagged YouTube `/next` tracks against JioSaavn.
   - **Preservation Rationale**: Replacing this with raw InnerTube `/next` (`BitChord`/`LastWave`) or ID-only lookahead (`SuvMusic`) would immediately reintroduce the exact cross-language and BGM regressions solved in FIX 15–18.
2. **True Dual-Player Incoming Crossfade & `sessionHandoverCallback` (`PlaybackEngine.kt`, `LofiQMediaSessionService.kt`)**:
   - **Why Strong**: Preloads incoming audio on `secondaryPlayer` at `volume = 0f` and swaps atomically before stopping the outgoing player—avoiding SuvMusic's outgoing-tail `MixTailPlayer` timing seams (`CrossfadeController.kt` in BitChord explains why). Synchronous `sessionHandoverCallback` + `onUpdateNotification` safeguard prevent foreground service loss.
3. **Mandatory Centered Liquid Glass Onboarding & Verified Dynamic Artist Portraits (`MusicOnboardingScreen.kt`, `ArtistImageProvider.kt`, `UserTasteProfiler.kt`)**:
   - **Why Strong**: Outperforms all three competitors on cold-start Indian music discovery, rejecting track/video thumbnails for artist portraits (`isLikelyTrackThumbnailUrl`) and separating `Quick Picks` from `Recently Played`.
4. **Validated Connectivity & Offline Integrity State Machine (`NetworkQualityMonitor.kt`, `OfflinePlayabilityChecker.kt`, `DownloadRecoveryPolicy.kt`)**:
   - **Why Strong**: Single shared `ConnectivityManager.NetworkCallback` with `1100ms` switching debounce, captive-portal detection, `> 10 KB` real file verification (never trusting cached streams), and `WAITING_FOR_NETWORK` `.part` resumption.
5. **Flow-Isolated Compose Root & `Kyant0/backdrop` Glass Rendering (`MainScreen.kt`, `AdaptiveNavigationController.kt`, `LiquidGlass.kt`, `PerformanceRegressionInvariantTest.kt`)**:
   - **Why Strong**: Root composables collect only `currentSongFlow`/`isPlayingFlow`, glass downscales to `0.33f`/`0.25f` and pauses backdrop recording behind Full Player/Performance Mode, and CI unit tests enforce these invariants statically.
6. **Zero-Analytics Privacy Posture & Default-Deny `firestore.rules`**:
   - **Why Strong**: Unlike SuvMusic's automatic remote email/name crash uploader, LofiQ respects local data sovereignty without third-party telemetry bloat.

---

## 2. Prioritized LofiQ Improvement Roadmap (P0 – P3)

> All items are **proposals only** (analysis-only audit; zero code modified).

### P0 — Critical (Security, Playback Correctness, Data Safety & OTA Integrity)

| ID | Subsystem | Current LofiQ Problem | Best Reference | Proposed Independent Strategy | Benefit / Risk / Verification |
|---|---|---|---|---|---|
| **P0-1** | **Release Security (`app/build.gradle.kts:73`)** | `isMinifyEnabled = false` in release builds exposes symbols, keys, secrets, and increases DEX size | **BitChord / LastWave / SuvMusic** (`isMinifyEnabled = true`, `isShrinkResources = true`) | Enable R8 minification & resource shrinking in `release`; audit `proguard-rules.pro` for Retrofit, Hilt, Serialization, Firebase, Room, Coil, Media3 | Smaller APK, DEX obfuscation · Medium complexity · Low-Med regression risk · Verify full Release smoke test |
| **P0-2** | **Credential Encryption (`AuthRepository.kt`, `SpotifyAuthRepository.kt`, `backup_rules.xml`)** | YTM/Spotify cookies & FCM tokens stored in plaintext DataStore/SharedPrefs; history DB & search prefs exposed in backups | **BitChord** (`EncryptedPrefs.kt`, `backup_rules.xml`, `data_extraction_rules.xml`) | Wrap stored cookies/tokens with Android Keystore AES-256-GCM AEAD (failing closed on tamper); exclude `lofiq_fcm_prefs.xml`, `lofiq_search_history`, `lofiq_user_preferences`, `lofiq_music.db` from auto-backup | Blocks cookie/token theft & backup leakage · Medium complexity · Low regression risk · Unit + migration test |
| **P0-3** | **Production Logging (`AppModule.kt:42-58`, `LofiQLogger.kt`)** | Unconditional `HttpLoggingInterceptor(BASIC)` logs URLs/API query keys in release; account display names/UIDs logged | **BitChord** (`DebugLog`) / **SuvMusic** (`CrashReportSender.redactSensitive`) | Attach `HttpLoggingInterceptor` strictly under `if (BuildConfig.DEBUG)`; add token/UID redaction in `LofiQLogger` | Eliminates production URL/PII log leaks · Low complexity · Zero regression risk |
| **P0-4** | **WebView Auth & Dev PIN (`SpotifyTokenManager.kt`, `LoginSheet.kt`, `DeveloperScreen.kt`)** | Offscreen Spotify `TokenBridge` JS interface lacks host restriction; auth WebViews lack domain allowlists; hardcoded `"260***"` PIN ships in release | **BitChord** (`isAllowedDiscordWebUrl`, iframe alert channel) | Enforce strict HTTPS host allowlists (`*.spotify.com`, `accounts.google.com`, `music.youtube.com`) in `shouldOverrideUrlLoading`; strip PIN-unlocked `ResolverDiagnosticsScreen` in release | Prevents untrusted origin JS bridge access & unauthorized log viewer · Low complexity · Low risk |
| **P0-5** | **Audio Routing Dual-Slot Bug (`AudioRoutingManager.kt:90,122`) & Mutex Safety (`PlaybackEngine.kt:3506`)** | `AudioRoutingManager` only calls `setPreferredAudioDevice` on `playerSlotA` (broken after handover to Slot B); `loadAndPlaySong` error skip mutates queue indices outside `commandMutex`; AudioTrack error calls `play()` ignoring `playbackIntent` | **BitChord** (`PlaybackService` + `AudioRouting` applied to active/standby peers) | Route `setPreferredAudioDevice` across **both** Slot A and Slot B via `PlaybackEngine`; wrap `loadAndPlaySong` state mutations under `commandMutex` and guard `playbackIntent` on AudioTrack retry | Fixes post-crossfade output routing & queue index race conditions · Low-Med complexity · Medium risk · Playback regression tests |
| **P0-6** | **OTA Integrity & Cache Sync (`web/_headers`, `AppUpdateManager.kt:657`)** | Netlify caches `/downloads/*` `max-age=3600` (1h stale APK vs Vercel `max-age=0`); `verifyApkPackage` returns `true` if `pm == null` and omits pre-install APK cert SHA-256 verification; `validate_release_artifacts.mjs` skips `SHA256SUMS.txt` | **LastWave-Native** (`AppUpdateManager.kt:271` fail-closed digest) | Set `web/_headers` `/downloads/*` to `max-age=0, must-revalidate`; pin `apkUrl` to official origins; verify signing cert `62:31:BD:...` pre-install (`GET_SIGNING_CERTIFICATES`); fail closed on `pm == null`; verify `SHA256SUMS.txt` in CI | Prevents stale OTA binaries and unverified APK prompts · Low complexity · Low risk |

### P1 — High Priority (Audio Quality, Database Safety, Android Auto & Test Integrity)

| ID | Subsystem | Current LofiQ Problem | Best Reference | Proposed Independent Strategy | Benefit / Risk |
|---|---|---|---|---|---|
| **P1-1** | **Database Safety (`DatabaseModule.kt:23`)** | `.fallbackToDestructiveMigration()` wipes favorites/playlists/history on unmigrated schema version increase | **SuvMusic** (`DatabaseModule.kt:36`) | Remove destructive fallback; write explicit tested `Migration(n, n+1)` objects with Room schema JSON export | Protects user library against data loss · Low-Med complexity · Verify migration tests |
| **P1-2** | **Equalizer Persistence, 5-Band Mapping & Handover Rebind (`AudioEffectsController.kt`, `MainScreen.kt:273`)** | EQ/Bass/Virtualizer lost on restart (`EQUALIZER_ENABLED` unused); 10-band presets truncated to 5; EQ detaches/misses secondary player during crossfade | **LastWave-Native** (`EqualizerPreferences`, `AudioEffectsEngine`) / **BitChord** (`DspChain`) | Persist EQ/preset/BassBoost/Virtualizer state in `LofiQPreferences`; interpolate 10-band presets onto N hardware bands cleanly; bind EQ inside `PlaybackEngine` synced with active `audioSessionId` (consider Media3 `AudioProcessor` DSP later) | Real persistent EQ without drops on crossfade · Medium complexity · Medium risk |
| **P1-3** | **Honest Audio Pipeline Telemetry (`AudioPipelineMonitor.kt`)** | Lazy init misses decoder name; hardcodes `"Hi-Fi"`, `"16-bit PCM"`, `"System Mixer"`, `isOffloadActive=false`; zero BT codec telemetry | **BitChord** (`AudioOutputStatus.kt`, `AudioPipelineDialog.kt`, `BluetoothAudioTracker.kt`) | Bind `AudioPipelineMonitor` at `PlaybackEngine` startup; remove hardcoded `"Hi-Fi"` fallback (`track.bitrate` <= 0 shows `"Unknown"`, never `"Hi-Fi"`); query `AudioDeviceInfo.encodings`/`sampleRates` & `BluetoothCodecStatus` (`BLUETOOTH_CONNECT` guarded) | Honest audiophile pipeline diagnostics · Medium complexity · Low risk |
| **P1-4** | **Cleartext Kugou Exception (`network_security_config.xml`, `KugouLyricsProvider.kt`)** | Permits unencrypted HTTP for `krcs.kugou.com` | **BitChord / SuvMusic** | Switch Kugou calls to HTTPS; remove cleartext domain exception | Eliminates plaintext lyrics traffic · Low complexity · Verify Kugou response |
| **P1-5** | **Android Auto / `MediaBrowserService` Mismatch (`AndroidManifest.xml:230`, `LofiQMediaSessionService.kt`)** | Advertises `MediaBrowserService` in manifest while extending `MediaSessionService` (no `MediaLibrarySession` browse tree) | **BitChord** (`PlaybackService.kt`) / **SuvMusic** (`MusicPlayerService.kt`) | Either upgrade `LofiQMediaSessionService` to `MediaLibraryService` serving Recently Played/Liked/Downloads/Playlists to Android Auto OR remove misleading `MediaBrowserService` filter until ready | Prevents silent empty Android Auto browser · Medium complexity |
| **P1-6** | **Re-enable Ignored Playback Tests & Fix `resolveYouTubeVideoId` / Snapshot Lock** | `ScreenOffPlaybackRegressionTest` (12) & `PlaybackEngineGaplessCrossfadeTest` (9) are `@Ignore`d; `resolveYouTubeVideoId:459` has unverified first-hit fallback; `PrefetchManager` ignores `prefetchEnabled` pref | **BitChord / LastWave-Native** | Update mocked `ExoPlayer` slot tests and remove `@Ignore`; require `TrackIdentityMatcher` threshold in `resolveYouTubeVideoId`; persist `lockedSessionLanguage` even when initial batch is empty; honor `prefetchEnabled` | Restores automated regression safety on crossfade & screen-off · Medium complexity |
| **P1-7** | **Chunked Range Downloading (`TrackDownloadManager.kt`) & Scoped Storage Fixes** | Single GETs hit `googlevideo` throttling; `MediaStore.DATA` delete queries deprecated; public `File` fallback breaks API 30+ | **BitChord** (`ChunkedDataSource`, `Downloader.kt` 512KB ranges) / **LastWave** (`TrackDownloadManagerStorage`) | Implement bounded `512 KB` range chunk downloads using matching `PlayerClient` UA; replace `DATA` delete queries with `ContentUris` ID deletion | Faster, more reliable downloads & Android 11+ Scoped Storage compliance · Medium complexity |

### P2 — Medium Priority (Features, Performance Polish, Modularity & Accessibility)

1. **Multi-Tab Search (`Songs / Albums / Artists / Playlists`)** (`SearchScreen.kt` — inspired by **BitChord/LastWave**) — *Genuinely useful*: users currently cannot browse albums or artists directly in Search results.
2. **Loudness Normalization / ReplayGain & Clipped Limiter** (inspired by **SuvMusic `LoudnessAnalyzer`** / **LastWave `AudioEffectsEngine`**) — prevents jarring volume jumps across YT/JioSaavn tracks.
3. **Word-Level / Translated Lyrics & Embedded Local Tag Lyrics** (`LyricsView.kt` — inspired by **BitChord/LastWave**) — reads embedded ID3/Vorbis lyrics for offline tracks cleanly.
4. **Accessibility 48dp Minimum Touch Targets** (`SongRow`, `QueueSheet`, `FullPlayerSheet`, `HomeScreen`, `MusicOnboardingScreen`) — add `.sizeIn(minWidth = 48.dp, minHeight = 48.dp)` or expand click padding without shrinking visual icon sizes.
5. **Compose Stability Conf & Baseline Profile** (inspired by **SuvMusic `compose-stability.conf`** & **BitChord/LastWave** Baseline Profile) + bound `LyricsRepository.memoryCache`, `QueueRecommendationEngine` caches, `PlaybackEngine.prefetchedArtworkUrls`, and `HomeViewModel.shelfCache`.
6. **Decompose God Classes & Delete Dead Code**: Split `PlaybackEngine` (`4,049` lines), `SettingsScreen` (`2,001`), `HomeViewModel` (`1,958`); remove unwired `CrashReportActivity`, `AuthScreen`/`FirebaseAuthViewModel`, `ScrobbleManager` (or cleanly wire Last.fm scrobbling), `DiscordPresenceManager`, and `ProfileScreen`.
7. **Fix `MusicWidgetActionReceiver`** to use `goAsync()` instead of raw fire-and-forget `CoroutineScope(Dispatchers.IO)` and guard `HomeViewModel.observeExplicitMusicPreferences` race with `applyExplicitPreferencesAndCreateFeed`.

### P3 — Optional / Deferred Enhancements

1. **USB Bit-Perfect Direct DAC Sink & `BluetoothCodecStatus` Display** (`BitChord` architectural concept — complex, niche audiophile segment; prioritize only if pursuing audiophile positioning).
2. **Last.fm / ListenBrainz Scrobbling & SponsorBlock** (Last.fm/SponsorBlock concepts from `LastWave`/`SuvMusic` — optional toggleable features).
3. **WearOS / Android TV / Glance Lyrics Widget Enhancements** (`BitChord`/`LastWave`).

---

## 3. Recommended "Best-of-Four" Target Architecture for Future LofiQ

| Subsystem | Action | Architectural Blueprint |
|---|---|---|
| **Security & Credentials** | **Adopt Concept + Refine** | **BitChord's** self-repairing `EncryptedPrefs` (`AndroidKeyStore` + fail-closed secure store + strict `backup_rules`/`data_extraction_rules`) + R8 `minifyEnabled = true` + `DEBUG`-only `HttpLoggingInterceptor` |
| **Privacy** | **Preserve** | **LofiQ's** zero-analytics, zero-crash-telemetry local-first design + strict `firestore.rules` (add log redaction & history backup exclusion) |
| **Audio Engine & Crossfade** | **Preserve + Refine** | **LofiQ's** dual singleton ExoPlayer incoming-preload + `sessionHandoverCallback` (add `commandMutex` around `loadAndPlaySong` error recovery & dual-slot `setPreferredAudioDevice`) |
| **Audio Quality & DSP** | **Refine + Adopt Concept** | Keep LofiQ's `AudioPipelineDialog`; upgrade w/ **BitChord's** honest codec/output exactness checks (`AudioOutputStatus`) & `BluetoothCodecStatus` + **LastWave's** persistent multi-band/PEQ/ReplayGain concepts |
| **Queue & Recommendations** | **Preserve** | **LofiQ's** `QueueAdmissionGate` + `QueueRecommendationEngine` + `MusicContentClassifier` + FIX 18 immutable language/mood lock; adopt **BitChord's** queue-undo snackbar UX |
| **Stream Resolution & Downloads** | **Preserve + Adopt Concept** | **LofiQ's** `TrackIdentityMatcher` + `ResolverManager` + `DownloadRecoveryPolicy`; adopt **BitChord's** `512 KB` chunked `googlevideo` range transport to beat stream throttling |
| **HomeScreen & Personalization** | **Preserve** | **LofiQ's** mandatory 3-lang modal + dynamic artist portrait hygiene + `UserTasteProfiler` + zero-overlap `Quick Picks` |
| **Search & Lyrics** | **Refine** | Keep LofiQ's offline fallback search; add entity tabs (Songs/Albums/Artists/Playlists) + embedded-tag & word-level lyrics concepts (`BitChord`/`LastWave`) |
| **Liquid Glass & Animations** | **Preserve** | **LofiQ's** vendored `Kyant0/backdrop` (`0.33f`/`0.25f` scaling, 4-tier fallback, Performance Mode auto-gating, `AdaptiveBottomControlsOverlay`, 1-pass `AmbientAppAtmosphere`) |
| **Performance & Testing** | **Preserve + Expand** | Keep `PerformanceRegressionInvariantTest`; adopt **SuvMusic's** `compose-stability.conf` + **BitChord's** Baseline Profile & un-`@Ignore` mock-free `MockWebServer`/ExoPlayer tests |
| **Database & OTA Security** | **Refine** | Adopt **SuvMusic's** zero-destructive-migration policy + **LastWave's** fail-closed update verification + **LofiQ's** dual-CDN Vercel/Netlify cert-pinned CI pipeline |
