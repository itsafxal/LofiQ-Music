# LofiQ Music — Complete Competitive Source-Code Audit & Technical Roadmap

**Audit Mode**: Strict Analysis-Only · Zero Application Code Modified · All Reference Repositories Audited at Exact Verified Commits Outside Workspace  
**Audit Date**: `2026-12-06`  
**Verification Legend**: `[SOURCE VERIFIED]` (observed directly in source/config) · `[TEST VERIFIED]` (verified via LofiQ unit/audit suites prior to freeze) · `[DOCUMENTATION CLAIM]` (reported in historical docs) · `[INFERRED]` (derived engineering implication) · `[UNVERIFIED]` (requires runtime/hardware measurement not performed under analysis-only scope)

---

## 1. Executive Comparison Dashboard

### Inspected Repository Baselines (`[SOURCE VERIFIED]`)

| Dimension | **LofiQ Music** | **BitChord** | **LastWave Native** | **SuvMusic** |
|---|---|---|---|---|
| **Repository URL** | `https://github.com/itsafxal/LofiQ-Music` | `https://github.com/kushagrasinghx/BitChord` | `https://github.com/Clash-Projects/LastWave-Native` | `https://github.com/suvojeet-sengupta/SuvMusic` |
| **Branch & Revision** | `main` (`HEAD` `10835fddc95bde36c4ce4a23a164f9d14d8c2071` + 108 local FIX 11–18 paths) | `main` (`a085ac6fa7690f017f10ad49a22992c68061cd5f`, `2026-11-29`) | `main` (`cd8b55602520246a3774f17e1dc0c922872d10b3`, `2026-12-06`) | `main` (`7f1bba8b1533b7404ca53c6a4e1240a9a2b80862`, `2026-12-03`) |
| **Release Version** | `v1.2.1` (`versionCode = 74`, `com.sargamify.app`) | `v1.10.1` (`versionCode = 43`, `com.music.bitchord`) | `5.3.3` / tag `5.3.0` (`versionCode = 37`, `com.lastwave.app`) | `v2.7.0.0` (`versionCode = 49`, `com.suvojeet.suvmusic`) |
| **License** | **Apache-2.0** | **GPL-3.0** | **GPL-3.0-only** | **GPL-3.0** |
| **SDK / Stack** | Min `26`, Target/Compile `35`, Kotlin `2.0.21`, Media3 `1.4.1`, Hilt `2.52`, Room `2.6.1`, Compose BOM `2024.10.01` | Min `26`, Target `36`, Compile `37`, Kotlin `2.3.20`, Media3 `1.11.0`, KMP Compose `1.10.3`, Haze `1.3.1`, Ktor `3.5.2` | Min `29`, Target `35`, Compile `37`, Kotlin `2.4.10`, Media3 `1.9.0`, Hilt `2.59.2`, Room `2.8.5`, Jellyfin FFmpeg | Min `26`, Target/Compile `37`, Kotlin `2.3.0`, Media3 `1.10.1`, Hilt `2.59.1` + Koin `4.1.0`, Room `2.8.4`, Ktor `3.4.0` |
| **Modules / Scale** | 1 module (`:app`); `243` main `.kt`, `70` test `.kt` | 5 modules (`:app`, `:shared`, `:sharedUi`, `:tv`, `:wearos`); `635` main, `189` unitTest + `5` androidTest (`227` test files across modules) | `:app`, `:core`, `:audio`, `:wear`; `733` main, `238` test files | 13 modules (`:app`, `:composeApp`, `:core:*`, `:extractor`, `:lyric-*`, `:media-source`, `:scrobbler`, `:updater`); `496` main, `4` test files |

### Dashboard Metrics Summary (`[SOURCE VERIFIED]`)

- **Features / Subsystems Compared**: **20** technical categories across Auth/Security/Privacy, Playback/DSP/Telemetry, Queue/Discovery/Search/Lyrics, Liquid Glass/UI/Motion, Downloads/Storage, Auto/Multi-Surface, DB/OTA, and Automated Testing.
- **LofiQ Security Findings by Severity**: **1 High** (`LOFIQ-SEC-01`), **3 Medium** (`LOFIQ-SEC-02`, `LOFIQ-SEC-03`, `LOFIQ-SEC-04`), **4 Low / Low-Medium** (`LOFIQ-SEC-05..08`).
- **Recommended Improvements Count**: **6 P0 (Critical)** · **7 P1 (High Priority)** · **7 P2 (Medium)** · **3 P3 (Optional)**.
- **Valuable Missing Competitor Features Identified**: **7** core capability gaps (Persistent Multi-Band/PEQ + ReplayGain, True USB Bit-Perfect DAC + BT Codec Telemetry, Functional `MediaLibraryService` Android Auto Browse Tree, Word-Level/Embedded Lyrics + Share Cards, Chunked `512 KB` Range Downloads, Wired Scrobbling/Discord/SponsorBlock, Search Entity Tabs).
- **LofiQ Test Verification (`[TEST VERIFIED]`, prior to freeze)**: `compileDebugKotlin`, `compileReleaseKotlin`, `testDebugUnitTest` (`443` total: `413` passed, `0` failed, `30` skipped), `testReleaseUnitTest` (`413` passed), plus live 7-scenario multi-refill FIX 18 queue audit (`42/42` valid tracks per scenario, `0` cross-language/BGM leaks). Reference repositories' suites were **not executed**.
- **Runtime Boundaries (`[UNVERIFIED]`)**: Physical-device FPS, cold-start comparison, audio DSP ear-checks, USB DAC testing, and live queue fills inside BitChord/LastWave-Native/SuvMusic remain **`[UNVERIFIED]`**.

---

## 2. Master Feature Comparison Scorecard (`0–10`)

```mermaid
flowchart TB
    subgraph Winners["Best-in-Class Subsystem Map (Source Verified)"]
        Q["Queue Language Lock & Vocal Validation<br/>WINNER: LofiQ Music"]
        S["Security, Credential Encryption & Audio Pipeline<br/>WINNER: BitChord"]
        D["C++ Float32 DSP, AutoEQ PEQ & SAF Downloads<br/>WINNER: LastWave Native"]
        N["Network Recovery & Automated Compose Invariants<br/>WINNER: LofiQ Music"]
        G["Liquid Glass Optical Realism & Multi-Surface<br/>WINNER: BitChord"]
    end
```

| Subsystem | LofiQ | BitChord | LastWave | SuvMusic | Winner | Detailed Report |
|---|---:|---:|---:|---:|---|---|
| **Auth & Account Integrations** | 6 | **8** | **8** | 7 | **BitChord** | [02_FEATURE_COMPARISON_MATRIX.md](./02_FEATURE_COMPARISON_MATRIX.md) |
| **Credential Encryption & Backups** | 2 | **9** | 4 | 7 | **BitChord** | [03_SECURITY_AND_PRIVACY_AUDIT.md](./03_SECURITY_AND_PRIVACY_AUDIT.md) |
| **Release Build Hardening (R8/Logs)** | 3 | **8** | **8** | **8** | **BitChord / LastWave** | [03_SECURITY_AND_PRIVACY_AUDIT.md](./03_SECURITY_AND_PRIVACY_AUDIT.md) |
| **Privacy & Telemetry Restraint** | **8** | **8** | 7 | 5 | **LofiQ / BitChord** | [03_SECURITY_AND_PRIVACY_AUDIT.md](./03_SECURITY_AND_PRIVACY_AUDIT.md) |
| **Playback & Dual-Player Crossfade** | 8 | **9** | 7 | 6 | **BitChord** | [04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md](./04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md) |
| **Equalizer, DSP & ReplayGain** | 4 | **9** | **9** | 7 | **LastWave / BitChord** | [04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md](./04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md) |
| **Audio Quality, USB Bit-Perfect & Telemetry** | 5 | **10** | 9 | 6 | **BitChord** | [04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md](./04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md) |
| **Queue Structure & Undo UX** | 8 | **9** | 7 | 6 | **BitChord** | [04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md](./04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md) |
| **Regional Queue Language Lock & BGM Gate** | **9** | 5 | 5 | 4 | **LofiQ Music** | [04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md](./04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md) |
| **Stream Identity Verification** | 8 | **9** | 8 | 7 | **BitChord** | [04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md](./04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md) |
| **Home Personalization & Onboarding** | **9** | 6 | 8 | 8 | **LofiQ / SuvMusic** | [02_FEATURE_COMPARISON_MATRIX.md](./02_FEATURE_COMPARISON_MATRIX.md) |
| **Search Experience** | 6 | **8** | **8** | **8** | **LastWave / BitChord** | [05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md](./05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md) |
| **Multi-Source Lyrics & Sharing** | 5 | **9** | **9** | 8 | **BitChord / LastWave** | [05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md](./05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md) |
| **Liquid Glass Optical Rendering** | 8 | **9** | 7 | 4 | **BitChord** | [05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md](./05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md) |
| **Adaptive Navigation & UI Motion** | **8** | **8** | **8** | 7 | **BitChord / LofiQ** | [05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md](./05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md) |
| **Network Recovery & Offline Checks** | **8.5** | 8 | 8 | 6 | **LofiQ Music** | [06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md](./06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md) |
| **Downloads & Local Storage** | 7 | 8 | **9** | 7 | **LastWave Native** | [06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md](./06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md) |
| **Android Auto / Wear / TV / Widgets** | 4 | **10** | 9 | 8 | **BitChord** | [02_FEATURE_COMPARISON_MATRIX.md](./02_FEATURE_COMPARISON_MATRIX.md) |
| **Database Safety & OTA Integrity** | 5.5 | 8 | 7 | 6.5 | **BitChord / LastWave** | [06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md](./06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md) |
| **Automated Testing & CI Guardrails** | 7 | **9** | **9** | 2 | **LastWave / BitChord** | [06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md](./06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md) |

---

## 3. Feature-by-Feature Winner Analysis (`[SOURCE VERIFIED]`)

### Auth, Credential Security & Privacy
- **Feature**: Security architecture & credential storage
  - **Best application**: **BitChord** · **Runner-up**: **SuvMusic** (`EncryptedSharedPreferences` for session cookies) / **LastWave-Native** *(update integrity only)*
  - **Why the best implementation is better**: BitChord wraps `EncryptedSharedPreferences` (`AES256_SIV` / `AES256_GCM`, `MasterKey`) with a self-repairing factory, provides a fail-closed `openSecure()` path (`EncryptedPrefs.kt`), enforces clean host rules on WebView login without `addJavascriptInterface` (`DiscordLoginScreen.kt`), compiles with R8 (`isMinifyEnabled = true`), disables cleartext HTTP in release, and thoroughly excludes all auth, fallback, queue, and party secrets in both `backup_rules.xml` and `data_extraction_rules.xml`.
  - **What LofiQ does better or worse**: Worse — stores YTM/Spotify cookies and FCM tokens in plaintext DataStore/SharedPrefs (`AuthRepository.kt`, `SpotifyAuthRepository.kt`), leaves `isMinifyEnabled = false`, attaches `HttpLoggingInterceptor(BASIC)` unconditionally (`AppModule.kt:42-58`), omits backup exclusions for history DB/search/FCM prefs, and allows unrestricted WebView URLs + offscreen JS bridge (`SpotifyTokenManager.kt`).
  - **Adopt / Refine / License / Difficulty / Risk**: **Adopt concept + refine** cleanly using Android Keystore + DataStore or `security-crypto` (`Apache-2.0`; do not copy GPL `EncryptedPrefs.kt`) · **Medium difficulty** · **High risk if unchanged** (credential leakage on root/backup/reversing).

- **Feature**: Privacy preservation & telemetry restraint
  - **Best application**: **LofiQ Music / BitChord** *(Tie)* · **Runner-up**: **LastWave-Native**
  - **Why the best implementation is better**: LofiQ runs zero Firebase Analytics, Crashlytics, ACRA, or ad SDKs and protects Firestore Listen Together rooms with strict default-deny rules (`firestore.rules`). By contrast, SuvMusic's `CrashReportSender.kt:54-76` automatically POSTs `userName` and `account.email` from `SessionManager` on unhandled exceptions.
  - **What LofiQ does better or worse**: Better than SuvMusic; slightly weakened by `LofiQLogger` printing account names/UIDs and plaintext search/listening DB backups.
  - **Adopt / Refine / License / Difficulty / Risk**: **Preserve** · **Apache-2.0** · **Low difficulty** · **Low-Medium risk**.

### Playback, Crossfade, DSP & Audio Pipeline
- **Feature**: Playback reliability, gapless transitions & dual-player crossfade
  - **Best application**: **BitChord** · **Runner-up**: **LofiQ Music**
  - **Why the best implementation is better**: Both BitChord (`CrossfadeController.kt`, `PlaybackService.kt`) and LofiQ (`PlaybackEngine.kt`) avoid single-player/outgoing-tail timing seams (such as SuvMusic's `MixTailPlayer`) by preloading the *incoming* track on a second `ExoPlayer` peer at zero volume. BitChord wins on maturity via beat/BPM/RMS-aware `planTransition()`, `MixWaveform` filters, Cast handover, and real `MediaLibraryService` Android Auto session ownership.
  - **What LofiQ does better or worse**: LofiQ's `sessionHandoverCallback` handover ordering, equal-power `cos`/`sin` fade curve, and bounded `PARTIAL_WAKE_LOCK`s are solid, **but** `loadAndPlaySong()` mutates `currentIndex++` outside `commandMutex`, AudioTrack errors ignore `playbackIntent`, `AudioRoutingManager` skips `playerSlotB`, and both screen-off/crossfade regression suites (21 tests) are `@Ignore`d.
  - **Adopt / Refine / License / Difficulty / Risk**: **Preserve architecture & fix concurrency/routing bugs** · **Apache-2.0** · **Low-Medium difficulty** · **High risk if unchanged** (broken output routing after crossfade; rare queue index race).

- **Feature**: Equalizer, DSP chain & ReplayGain
  - **Best application**: **LastWave-Native** · **Runner-up**: **BitChord**
  - **Why the best implementation is better**: LastWave's `NativeProcessingAudioSink.kt` (C++ Float32 pipeline, `libsoxr` resampler, AutoEQ headphone profiles via `PeqFitter`, `ReplayGain`, and `DynamicsProcessing`) provides genuine persistent audiophile DSP without 5-band quantization loss.
  - **What LofiQ does better or worse**: LofiQ exposes a crisp UI (`EqualizerScreen`), yet `EQUALIZER_ENABLED` has no persistence accessors, 10-band presets silently truncate on 5-band hardware (`AudioEffectsController.kt:140-150`), effects attach only to `activePlayer.audioSessionId` on `song.id` change (missing Slot B crossfades), and there is zero ReplayGain/loudness normalization.
  - **Adopt / Refine / License / Difficulty / Risk**: **Refine cleanly** using persisted prefs + Slot A/B rebinding + Android `DynamicsProcessing` / independent Media3 `BaseAudioProcessor` (`Apache-2.0`, never copy GPL `NativeProcessingAudioSink.kt`) · **Medium difficulty** · **Medium risk**.

- **Feature**: Bit-perfect audio path & Audio Pipeline telemetry truth
  - **Best application**: **BitChord** · **Runner-up**: **LastWave-Native**
  - **Why the best implementation is better**: BitChord pairs custom USB/AAudio direct output (`BitPerfectAudioSink.kt`), hardware-bug mitigations (`AudioOutputPolicy.kt` guarding Samsung's `c2.sec.flac.decoder`), real `BluetoothCodecStatus` (`LDAC`/`LHDC`/`AAC`/`LE Audio`), and honest verdict verification (`AudioPipelineVerdictTest`) without fabricated claims.
  - **What LofiQ does better or worse**: LofiQ's `AudioPipelineMonitor.kt` uses lazy init (missing `onAudioDecoderInitialized`), drops Bluetooth codec data, and injects hardcoded `"Hi-Fi"`, `"16-bit PCM"`, and `"System Mixer"` literals (`:139-151, 398-452`), directly violating `AGENTS.md` Rule #6 (`Never fabricate bitrate, codec, or bit-perfect claims`).
  - **Adopt / Refine / License / Difficulty / Risk**: **Refine telemetry urgently (P1); keep USB bit-perfect optional (P3)** · **Clean-room Apache-2.0** · **Medium difficulty** · **Medium risk** (misleading audio claims).

### Queue, Recommendations, Discovery & Search
- **Feature**: Queue language lock, mood consistency & non-vocal BGM/theme exclusion
  - **Best application**: **LofiQ Music** · **Runner-up**: **BitChord** *(Structural `BoundedQueuePlanner` + `QueueScreenUndo`)*
  - **Why the best implementation is better**: Only LofiQ enforces `QueueAdmissionGate.evaluateCandidate()` cleanly across queue refills, infinite mode, JioSaavn fallbacks, `MusicRepository.getRelatedSongs`, snapshot restoration, and pre-playback verification (`PlaybackEngine.kt`), holding `lockedSessionLanguage` immutable, banning non-vocal BGM / announcement themes / instrumentals / jukeboxes via `MusicContentClassifier`, cross-checking untagged YouTube `/next` candidates against JioSaavn, capping soundtrack clusters, and deduplicating composer/multi-credit/duration variants (`[TEST VERIFIED]`: 294/294 tracks clean across 7 live refill scenarios).
  - **What LofiQ does better or worse**: Clearly best in class for South Asian multi-language listening; only needs small fixes for `resolveYouTubeVideoId:459` fallback, persisting empty-batch resolved `lockedSessionLanguage`, removing legacy `MusicVibeEngine.kt`, and adding BitChord-style undo snackbar UX.
  - **Adopt / Refine / License / Difficulty / Risk**: **Preserve** · **Apache-2.0** · **Low difficulty** for remaining fixes.

- **Feature**: Stream identity resolution (`TrackMatcher` / `TrackIdentityMatcher`)
  - **Best application**: **BitChord / LofiQ Music** *(Tie)* · **Runner-up**: **LastWave-Native**
  - **Why the best implementation is better**: BitChord (`TrackMatcher.kt`, `shared`) adds Kana/Kanji-Romaji cross-script querying and official-audio-for-video substitution; LofiQ (`TrackIdentityMatcher.kt`) enforces symmetric version-group parity (blocking unwanted BGM/karaoke/lofi/remix swaps), strict `"yt_"` prefix normalization, and `StreamValidator` range/body verification.
  - **What LofiQ does better or worse**: Equal quality at matching; inferior in transport speed because LofiQ downloads/streams single full GETs instead of chunked `512 KB` range fetches used by BitChord/LastWave to bypass `googlevideo` throttling.
  - **Adopt / Refine / License / Difficulty / Risk**: **Preserve `TrackIdentityMatcher`; cleanly implement `512 KB` chunked range transport** · **Clean-room Apache-2.0** · **Medium difficulty**.

- **Feature**: HomeScreen personalization & onboarding
  - **Best application**: **LofiQ Music** *(Regional discovery & cold-start)* · **Runner-up**: **LastWave-Native** *(Last.fm taste graph)* / **SuvMusic** *(Daily mixes & SIMD scorer)*
  - **Why the best implementation is better**: LofiQ's mandatory centered `GlassPreset.MODAL` (`>= 3` languages), language-aware dynamic multi-provider artist catalogue (`ArtistImageProvider`), verified portrait filtering (blocking track/video thumbnails), `Quick Picks` vs `Recently Played` differentiation, and `DynamicShelfPlanner` deliver superior day-one personalization without requiring external Last.fm accounts.
  - **Adopt / Refine / License / Difficulty / Risk**: **Preserve** · **Apache-2.0**.

- **Feature**: Search & multi-source synced/word-level lyrics
  - **Best application**: **BitChord / LastWave-Native** *(Tie)* · **Runner-up**: **SuvMusic**
  - **Why the best implementation is better**: BitChord and LastWave provide multi-entity Search tabs (Songs, Albums, Artists, Playlists, Videos), BetterLyrics/SimpMusic/Kugou/embedded ID3/FLAC lyrics, word/syllable karaoke timing, romanization/translation, and formatted image/video share cards.
  - **What LofiQ does better or worse**: LofiQ excels at offline-first Search fallback and auto-retry, **but** Search lacks entity filter tabs (`SearchScreen.kt`), `KugouLyricsProvider` uses a cleartext HTTP exception (`LOFIQ-SEC-06`), and `LyricsView` lacks word-level sync, local embedded tags, and share cards.
  - **Adopt / Refine / License / Difficulty / Risk**: **Refine cleanly** (`https://` Kugou fix is P1; multi-tab Search & embedded/word lyrics are P2) · **Apache-2.0**.

### Liquid Glass, Performance, Downloads, Multi-Surface & Testing
- **Feature**: Liquid Glass optical rendering & adaptive motion
  - **Best application**: **BitChord** · **Runner-up**: **LofiQ Music**
  - **Why the best implementation is better**: BitChord pairs `Kyant0/backdrop` AGSL refraction (`0.33f`/`0.25f` scaling) with `LocalGlassExport` nested pill refraction, `Haze 1.3.1` popups, and dynamic animated mesh gradients.
  - **What LofiQ does better or worse**: LofiQ implements clean `Kyant0/backdrop` shaders, 4-tier API 26–35 fallback, Performance Mode scaling, scroll-collapsed pill nav (`AdaptiveNavigationController`), and Full-Player capture suspension—clearly superior to SuvMusic's flat non-capturing tint blur—but has sub-`48.dp` icon touch targets (`28.dp`–`38.dp`) across several rows/buttons and large UI god-classes (`SettingsScreen` 2,001 lines, `HomeScreen` 1,857).
  - **Adopt / Refine / License / Difficulty / Risk**: **Preserve glass & motion; fix `< 48.dp` touch targets (P2)** · **Apache-2.0** (`Kyant0/backdrop` already Apache-2.0).

- **Feature**: Network recovery, offline verification & downloads
  - **Best application**: **LofiQ Music** *(Network state & offline checks)* / **LastWave-Native** *(SAF & remuxing)* / **BitChord** *(512KB chunked YT fetch)*
  - **Why each wins**: LofiQ owns the cleanest single-callback connectivity state machine (`NetworkQualityMonitor`, `1100ms` debounce) + `OfflinePlayabilityChecker` (`> 10 KB` local verification) + `.part` resumption. LastWave adds SAF custom folder selection + FFmpeg FLAC/Opus remuxing, and BitChord bypasses `googlevideo` throttling with `512 KB` range chunks.
  - **What LofiQ does worse**: Retains deprecated `MediaStore.DATA` delete queries (`TrackDownloadManager.kt:809,889`) and an API 30+ broken public `File` fallback (`:681-686`), plus an uncontained `File(entity.sourceUrl)` delete check (`LOFIQ-SEC-08`).
  - **Adopt / Refine / License / Difficulty / Risk**: **Preserve network recovery; adopt clean-room chunked range download & Scoped Storage fix (P1)** · **Medium difficulty**.

- **Feature**: Multi-surface parity (Android Auto, WearOS, TV, Desktop, Widgets)
  - **Best application**: **BitChord** · **Runner-up**: **LastWave-Native / SuvMusic**
  - **Why the best implementation is better**: BitChord implements a working `MediaLibraryService` Android Auto browse tree + native `:wearos`, `:tv`, and desktop JVM targets. LofiQ declares `MediaBrowserService` in `AndroidManifest.xml:230-239` while running `MediaSessionService` with no browse tree (`LofiQMediaSessionService.kt`), leaving Android Auto without a browsable library.
  - **Adopt / Refine / License / Difficulty / Risk**: **Implement `MediaLibraryService` or strip advertised filter (P1)** · **Medium difficulty**.

- **Feature**: Database safety, OTA security & automated testing
  - **Best application**: **SuvMusic** *(Room zero-destructive policy)* / **LastWave-Native** *(fail-closed SHA-256 OTA & 238 tests)* / **BitChord** *(227 tests & split-ABI OTA)* / **LofiQ Music** *(AST Compose invariants & dual-CDN OTA CI)*
  - **Key LofiQ gaps**: `DatabaseModule.kt:23` uses `fallbackToDestructiveMigration()`; `AppUpdateManager.kt:657` returns `true` when `packageManager == null` and omits APK signing cert check; `web/_headers` caches `/downloads/*` `max-age=3600` (1h mismatch vs Vercel); and `ScreenOffPlaybackRegressionTest` + `PlaybackEngineGaplessCrossfadeTest` (21 tests) are `@Ignore`d.

---

## 4. Security & Privacy Register Summary (`[SOURCE VERIFIED]`)

| Finding ID | Severity | Location | Core Vulnerability / Gap | Priority |
|---|---|---|---|---|
| **LOFIQ-SEC-01** | **High** | `AuthRepository.kt`, `SpotifyAuthRepository.kt`, `LofiQFirebaseMessagingService.kt`, `backup_rules.xml`, `data_extraction_rules.xml` | Plaintext YTM/Spotify cookies & FCM token; `lofiq_music.db`, `lofiq_search_history`, `lofiq_user_preferences`, `lofiq_fcm_prefs` not excluded from backups | **P0** |
| **LOFIQ-SEC-02** | **Medium** | `AppModule.kt:39-59` | Unconditional `HttpLoggingInterceptor(BASIC)` active in release builds (logs full request URLs/API query params) | **P0** |
| **LOFIQ-SEC-03** | **Medium** | `app/build.gradle.kts:72-79` | `isMinifyEnabled = false` & missing `isShrinkResources = true` in release build (un-obfuscated DEX) | **P0** |
| **LOFIQ-SEC-04** | **Medium / Low** | `SpotifyTokenManager.kt:151-263`, `LoginSheet.kt`, `SpotifyLoginDialog.kt` | Offscreen JS-bridge `WebView` lacks `shouldOverrideUrlLoading` domain allowlist; login dialogs permit arbitrary HTTPS + `Intent.parseUri` | **P0** |
| **LOFIQ-SEC-05** | **Low-Med** | `DeveloperScreen.kt:509, 541` | Hardcoded 6-digit dev PIN `"260***"` shipped in release unlocks `ResolverDiagnosticsScreen` (`liveLogs`) | **P0** |
| **LOFIQ-SEC-06** | **Low** | `network_security_config.xml:10-13`, `KugouLyricsProvider.kt:36,66` | Explicit cleartext HTTP permitted for `krcs.kugou.com` | **P1** |
| **LOFIQ-SEC-07** | **Low-Med** | `AppUpdateManager.kt:575-581, 657`, `web/_headers:5`, `validate_release_artifacts.mjs` | `pm == null` passes APK check; skips cert SHA-256 pre-install check; `apkUrl` not origin-pinned; Netlify 1h APK cache; `SHA256SUMS.txt` update ignores errors | **P0** |
| **LOFIQ-SEC-08** | **Low** | `LofiQLogger.kt`, `ListenTogetherManager.kt`, `TrackDownloadManager.kt`, `FirestoreSyncRepository.kt` | Account display names/UIDs in Logcat; 4-digit Listen Together codes; uncontained `File(entity.sourceUrl).delete()` check | **P2** |

*(Notable competitor bugs verified for contrast: LastWave leaks plaintext YTM cookies to Android backups (`High`); SuvMusic bypasses null SHA-256 OTA verification (`High`) and auto-sends user `email` + `name` in `CrashReportSender` (`Medium`).)*

---

## 5. LofiQ Strengths to Preserve & Prioritized Roadmap

### Strengths That MUST Be Preserved (`[SOURCE VERIFIED]`)
1. `QueueAdmissionGate` + `QueueRecommendationEngine` + `MusicContentClassifier` + FIX 18 song-level language lock (`[TEST VERIFIED]`: 42/42 tracks valid across 7 multi-refill scenarios).
2. True incoming dual-ExoPlayer crossfade (`playerSlotA` / `playerSlotB` + `sessionHandoverCallback` before stopping outgoing player + bounded WakeLocks).
3. Mandatory centered Liquid Glass onboarding (`>= 3` languages), verified artist portrait filtering, and separated `Quick Picks` / `Recently Played`.
4. `NetworkQualityMonitor` (`1100ms` debounce) + `OfflinePlayabilityChecker` (`> 10 KB` rule) + `.part` download resumption.
5. Flow-isolated Compose roots, downscaled `Kyant0/backdrop` rendering, Performance Mode gating, and `PerformanceRegressionInvariantTest`.
6. Zero third-party telemetry/ad SDKs and default-deny `firestore.rules`.

### Action Plan Summary (`0` Source Changes Applied — Proposals Only)
- **P0 (Critical)**:
  1. Enable release R8 (`isMinifyEnabled = true`, `isShrinkResources = true`).
  2. Encrypt YTM/Spotify/FCM secrets at rest (`AndroidKeyStore`) and tighten `backup_rules.xml` & `data_extraction_rules.xml`.
  3. Restrict `HttpLoggingInterceptor` to `BuildConfig.DEBUG` and redact sensitive tokens/UIDs in `LofiQLogger`.
  4. Enforce strict `shouldOverrideUrlLoading` domain allowlists on auth WebViews / `SpotifyTokenManager` & strip release dev PIN.
  5. Propagate `AudioRoutingManager.setPreferredAudioDevice` to **both** `playerSlotA` and `playerSlotB`; guard `loadAndPlaySong` queue/network mutations inside `commandMutex` and check `playbackIntent` on AudioTrack retry.
  6. Fix `web/_headers` Netlify cache (`max-age=0, must-revalidate`), fail closed on null `packageManager`, validate APK signing cert pre-install, and verify `SHA256SUMS.txt` in CI.
- **P1 (High Priority)**:
  1. Remove Room `fallbackToDestructiveMigration()` (`DatabaseModule.kt:23`) and add tested explicit migrations.
  2. Persist Equalizer/Bass/Virtualizer preferences, interpolate 10-band presets onto 5-band hardware, and rebind across Slot A/B handovers.
  3. Initialize `AudioPipelineMonitor` eagerly, remove fabricated `"Hi-Fi"` / `"16-bit PCM"` fallbacks, and inspect real `AudioDeviceInfo` / `BluetoothCodecStatus`.
  4. Switch Kugou lyrics to HTTPS and delete cleartext exception.
  5. Implement `MediaLibraryService` browse tree for Android Auto OR remove misleading `MediaBrowserService` manifest filter.
  6. Un-`@Ignore` `ScreenOffPlaybackRegressionTest` & `PlaybackEngineGaplessCrossfadeTest` (21 tests), require `TrackIdentityMatcher` threshold in `resolveYouTubeVideoId:459`, persist empty-batch resolved `lockedSessionLanguage`, and honor `prefetchEnabled`.
  7. Adopt clean-room `512 KB` chunked range fetching and fix deprecated `MediaStore.DATA` / Scoped Storage download deletions.
- **P2 (Medium Priority)**: Multi-tab Search (`Songs/Albums/Artists/Playlists`), ReplayGain/loudness normalization, embedded/word-level lyrics, `>= 48.dp` touch targets, `compose-stability.conf` + Baseline Profile + bounded memory caches, `MusicWidgetActionReceiver` `goAsync()`, decompose `PlaybackEngine`/`SettingsScreen`/`HomeViewModel`, and remove unwired dead files (`CrashReportActivity`, `AuthScreen`, `ScrobbleManager`, `DiscordPresenceManager`, `ProfileScreen`).
- **P3 (Optional)**: USB bit-perfect DAC direct sink, Last.fm/ListenBrainz/SponsorBlock integrations, WearOS / Android TV expansion.

---

## 6. License Boundary & Audit Deliverables

- **Strict License Rule (`Apache-2.0` vs `GPL-3.0`)**: LofiQ (`Apache-2.0`) **cannot** copy source files, helpers, regex tables, or GPL libraries (`NewPipeExtractor`, GPL FFmpeg builds) from BitChord (`GPL-3.0`), LastWave-Native (`GPL-3.0-only`), or SuvMusic (`GPL-3.0`). All improvements listed above must be written as **clean-room independent implementations** against Android SDK / AndroidX Media3 / documented REST APIs (upstream `Kyant0/backdrop` is already Apache-2.0 and integrated with attribution).

### Complete Supporting Reports Index (`docs/audit/`)

1. **[01_EXECUTIVE_SUMMARY.md](./01_EXECUTIVE_SUMMARY.md)** — Baselines, core conclusions, subsystem winners, P0/P1 priorities, confidence limits.
2. **[02_FEATURE_COMPARISON_MATRIX.md](./02_FEATURE_COMPARISON_MATRIX.md)** — Complete 20-category comparison matrix, unique LofiQ strengths, and competitor gaps.
3. **[03_SECURITY_AND_PRIVACY_AUDIT.md](./03_SECURITY_AND_PRIVACY_AUDIT.md)** — Full MASVS/MASTG register (`LOFIQ-SEC-01`..`08`), competitor security bugs, privacy verdict.
4. **[04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md](./04_AUDIO_PLAYER_AND_QUEUE_ANALYSIS.md)** — Dual-player vs `MixTailPlayer` crossfade forensics, `AudioPipelineMonitor` accuracy gaps, dual-slot routing bug, and FIX 18 `QueueAdmissionGate` / queue tracing.
5. **[05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md](./05_UI_UX_GLASS_AND_ANIMATION_ANALYSIS.md)** — `Kyant0/backdrop` + AGSL lens vs Haze vs SuvMusic flat-tint blur, screen-by-screen review, animation efficiency, and 48dp accessibility audit.
6. **[06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md](./06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md)** — Module breakdown, god-class LOC rankings, flow isolation, unbounded caches, startup, Room migrations, test suite comparison, and proposed benchmark protocol.
7. **[07_MISSING_FEATURES_AND_IMPROVEMENT_ROADMAP.md](./07_MISSING_FEATURES_AND_IMPROVEMENT_ROADMAP.md)** — Features to preserve untouched, prioritized **P0 / P1 / P2 / P3** fixes, and Best-of-Four target blueprint.
8. **[08_LICENSE_AND_COMPATIBILITY_ANALYSIS.md](./08_LICENSE_AND_COMPATIBILITY_ANALYSIS.md)** — **Apache-2.0** (LofiQ) vs **GPL-3.0** (BitChord/LastWave/SuvMusic) compliance boundaries and clean-room rules.
9. **[09_SOURCE_EVIDENCE_AND_AUDIT_COVERAGE.md](./09_SOURCE_EVIDENCE_AND_AUDIT_COVERAGE.md)** — Exact SHAs, local git tree manifest, reviewed file coverage, and unverified runtime boundaries.
