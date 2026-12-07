# Agent Instructions & Playback Architectural Guidelines

## Strict Scope Control & No Unrequested Modifications

From now on, strictly modify only the specific components, features, or issues explicitly requested by the user. This is a permanent project-wide development rule:

1. **No Unsolicited Changes**: Do not make unrelated changes, redesigns, refactorings, dependency upgrades, architecture changes, or feature additions, even if you believe they would improve the application.
2. **Preserve Existing Work**: Preserve all previously implemented UI designs and layouts, features and functionality, bug fixes, animations, navigation behavior, performance optimizations, playback architecture, user preferences, account integrations, and production release / OTA architecture.
3. **Report Unrelated Findings Separately**: If you discover an unrelated bug or improvement opportunity, report it separately without modifying it.
4. **Minimal Shared Component Touches**: Only modify additional shared components when strictly necessary to implement the explicitly requested fix. Explain why those modifications are required and prevent unrelated behavioral changes.
5. **Pre-Completion Diff Audit**: Before completing each task, inspect the Git diff and confirm that every modification is directly related to the authorized scope.

## Strict Operational Rules for AI Agents

1. **Root Directory Cleanliness**:
   - **Never create markdown or text report files in the project root directory**.
   - All documentation, incident analyses, and architectural invariants must reside exclusively inside `docs/`.

2. **Playback Subsystem Modifications**:
   - Before modifying any file in `app/src/main/java/com/lofiq/playback/`:
     - Read and strictly observe `docs/PLAYBACK_RELIABILITY_INVARIANTS.md`.
     - Review `docs/PLAYBACK_INCIDENT_ANALYSIS.md` for historical context on screen-off failures.
     - Execute all checks in `docs/PLAYBACK_REGRESSION_CHECKLIST.md`.
   - Never replace the dual-player gapless/crossfade architecture with a single player.
   - Never acquire unbounded WakeLocks (indefinite wake locks will cause severe battery drain and Play Store policy rejection).
   - Never remove `sessionHandoverCallback` or the idempotent player rebind guard in `LofiQMediaSessionService`.
   - Never drop foreground service status during track transitions or buffering.
   - On cold boot, always restore the playback session in a **paused** state (`isPlaying = false`). Never implement silent autoplay on application launch.

3. **Startup Performance & Offline-First Invariants**:
   - Prioritize reading local cache before performing network requests.
   - Cached data must never be blocked by remote requests (<500ms startup to cached UI).
   - Never replace an already populated Home Screen with a full-page spinner or blank skeleton.
   - Use batch SQLite queries (`getByPrefix`) for shelf deserialization; never loop sequential single-key queries.

4. **Background Synchronization & Battery Protection**:
   - Background catalog sync must run on `Dispatchers.IO` and must never block ExoPlayer audio threads.
   - Background work must be bounded, cancelable, and idempotent.
   - No ordinary background task may depend on exact five-minute timing or continuous polling loops.
   - Cleanly unregister realtime listeners and cancel foreground timers on activity stop / lifecycle teardown.
   - Never preload large artwork collections on metered mobile networks.

5. **Smart Application Update Invariants**:
   - Differentiate Google Play installations from direct APK sideloads.
   - Direct APK updates must always validate SHA-256 checksum and package identity before triggering the system installer.
   - Update notifications must be version-deduplicated (suppress repeated notifications for the same version within 24 hours).
   - Never interrupt or reset active music playback to prompt or install an update. Always warn the user if playback will pause.

6. **Audio Pipeline & Metadata Invariants**:
   - Never fabricate bitrate, codec, or bit-perfect claims. Display "Unknown" or "—" when unverified.
   - Never block audio threads with metadata resolution or reflection. Run all pipeline inspection on Main/IO coroutines.
   - Guard every listener callback against stale ExoPlayer instances during dual-player handovers (`player !== currentObservedPlayer`).
   - The Audio Pipeline dialog must never disrupt, reinitialize, or reset active playback sessions.

7. **Release Integrity & Versioning Invariants**:
   - Never publish or advertise a release before validating its APK artifact and version code progression.
   - The About screen and update comparison must always query the runtime `PackageManager` via `AppVersionProvider`, never hardcoded strings or remote metadata.
   - Never launch the system installer if the downloaded APK's `versionCode` is less than or equal to the currently installed `versionCode`.
   - Never treat opening the installer or downloading an APK as a completed installation.

8. **Playback Intent & Recomposition Invariants**:
   - `playbackIntent` must be explicitly updated on all user controls (`play()`, `pause()`, `stop()`) and respected across automatic track handovers. Handover must never pause an incoming track unless intent is `USER_PAUSED` or `USER_STOPPED`.
   - Never observe high-frequency `playerState` (200ms ticks) in root composables (`HomeScreen`, `MainScreen`). Root UI must observe isolated `currentSongFlow` and `isPlayingFlow` to maintain a 60fps render budget.
   - All auxiliary coroutine jobs (smart recommendations, artwork fetches, shelf preloading) must be cancelled and debounced before launching new requests on track changes.

9. **Strict Git Push & Production Release Authorization Invariants (MANDATORY)**:
   - **No Intermediate Git Pushes During Development**: AI agents must NEVER push incremental commits to GitHub (`git push origin main` or any remote) while actively developing, fixing bugs, or running tests. All development steps and validations must be completed locally.
   - **No Incomplete or Premature Releases**: AI agents must NEVER create or push release tags (`v*.*.*`) or trigger automated release pipelines until all development, bug fixes, and test suites are 100% completed and verified.
   - **Zero-Divergence Manifest & APK Coupling**: `web/version.json` must NEVER be updated on `main` ahead of the signed APK binary. Prematurely advertising a new version in `version.json` while the hosted APK is still an older build causes Vercel to serve stale binaries to users, triggering catastrophic infinite update loops.
   - **Mandatory User Permission Gate Before Release**: Before pushing any production release commits or release tags to GitHub, the AI agent MUST:
     1. Verify all code changes, test suites, and pre-flight validations pass cleanly.
     2. Verify cryptographic signatures (V1, V2, V3) and version code progression.
     3. Formally present the completed release readiness report to the USER and wait for explicit user approval before executing `git push` or creating release tags.
   - **Strict Development / Production Separation**: Development activities must never destabilize or trigger notifications on the production OTA update channel. Update notifications must only be served when a verified, approved, and fully tested stable build is live.

10. **Adaptive Liquid Glass Navigation & Collapsible MiniPlayer Invariants**:
    - **Shared Application-Wide Controller**: Bottom navigation modes (`AdaptiveNavMode.EXPANDED`, `COMPACT`, `HIDDEN`) must be managed through the shared `AdaptiveNavigationController` (`LocalAdaptiveNavController`) in `MainScreen.kt` rather than duplicated per-screen bars.
    - **Expanded vs. Compact Modes**: Expanded mode shows the three-tab capsule (`Home | Library | Search`) with the active MiniPlayer stacked above it; Compact mode collapses Library and Search into a single `CircleShape` Home button on the bottom-left (`64.dp`, Home icon only, no text label) with the single elongated MiniPlayer capsule positioned immediately beside it on the right when an active playback session exists (and only the circular Home button when dismissed or idle).
    - **Scroll-Driven Hysteresis**: Primary screens (`Home`, `Library`, `Search`) collapse smoothly on downward vertical scroll beyond threshold and expand on upward vertical scroll or reaching the top; horizontal carousel/row scrolls must never collapse navigation, and micro-jitter direction reversals must be debounced.
    - **Circular Home Button Behavior**: Tapping the circular Home button while already on root `HomeScreen` expands the full navigation bar in-place without recreating `HomeScreen`, reloading feeds, or resetting scroll position; tapping it from `Library`, `Search`, `Settings`, or secondary screens navigates cleanly back to `HomeScreen` and restores expanded navigation.
    - **Compact-Locked Routes**: `SettingsScreen` must remain in compact navigation permanently (upward scrolling inside Settings must never expand the three-tab bar). Secondary subpages (`CollectionDetailScreen`, `LikedSongs`, `Downloads`, `Playlists`, `LocalMusic`, `Equalizer`, `Developer`, theme subpages) must use compact navigation via route policy or `LockCompactNavigationWhileActive`, while Full Player and visible IME keyboards hide bottom navigation (`HIDDEN`).
    - **Playback & Performance Preservation**: Expanded and compact MiniPlayer layouts must render a single `MiniPlayer` instance backed by `PlaybackEngine` and isolated `MiniPlayerProgress`, never duplicate playback state, never reintroduce `SquircleShape` or `OrganicGlassShape`, and never run continuous full-screen backdrop blur workloads across scrolling lists.

11. **HomeScreen Recommendation Quality, Personalization & Artist Identity Protocol**:
    - **Quality First, Quantity Second**: HomeScreen recommendation relevance, genuine musical content, useful category organization, and user preferences always take priority over feed length. Never generate arbitrary, synthetic, unrelated regional, or non-musical content solely to maintain endless scrolling.
    - **Priority Shelf Hierarchy & Separation**: When genuine listening history exists, `Recently Played` sits at the top of `HomeScreen` in descending recency order using real history only (never search impressions or random picks). `Quick Picks` prioritizes favorites, heavy rotation, playlists, and close matches while remaining distinct from `Recently Played`.
    - **Explicit Onboarding + Behavioral Learning**: Respect first-launch and `Settings → Player & UI → Music Preferences` explicit languages/artists immediately while blending weighted real playback behavior over time, bootstrapping existing updating users automatically without forcing mandatory onboarding, and isolating preferences cleanly across account boundaries.
    - **Music-Only Candidate & Shelf Quality Gates**: Every automatic recommendation must pass multi-signal music classification (`MusicContentClassifier`: suppressing environmental rain/thunderstorm/nature noise, ASMR, podcasts, and trailers while preserving legitimate music containing ambiguous words) and `RecommendationQualityGate` (language alignment, minimum valid track threshold, and Jaccard duplicate rejection).
    - **Verified Artist Portraits Only**: Never fall back to song/album thumbnails (`i.ytimg.com`, non-`/artists/` track artwork) for circular artist cards when portrait lookup fails. Split multi-artist credits cleanly (`ArtistIdentityNormalizer`), deduplicate aliases, require structured verified artist responses or curated artist portraits (`ArtistImageProvider`), and render neutral monogram avatars (`ArtistAvatar`) otherwise.
    - **Offline Grace & Cache Hygiene**: Cache updates and preference edits invalidate only personalized discovery caches while keeping Downloads, Local Music, Playback History, Favorites, and Accounts intact, integrating cleanly with `NetworkQualityMonitor` recovery.

12. **Intelligent Queue Management, Context Recommendations & Smart Autoplay Invariants**:
    - **Context-Anchored Queue Sources**: Playback entry points must pass their truthful `QueueSourceType` (`SINGLE_SONG`, `SONG_RADIO`, `SEARCH_RESULT`, `HOME_SHELF`, `RECENTLY_PLAYED`, `PLAYLIST`, `ALBUM`, `ARTIST_RADIO`, `LIKED_SONGS`, `DOWNLOADS`, `LOCAL_MUSIC`) and optional `seedArtistName` into `PlaybackEngine`.
    - **Language, Mood & Diversity Protection**: `QueueRecommendationEngine` / `QueueRecommendationPlanner` must lock session language primarily to the playing `seedSong`, enforce mood compatibility, reject ambient noise/ASMR/karaoke/podcasts/trailers via `MusicContentClassifier`, cap same-movie/soundtrack clusters (`canonicalAlbumKey`), and deduplicate across providers including multi-credit artist variations.
    - **Queue Tiers & User Control Preservation**: Preserve manual `MANUAL_PLAY_NEXT` (LIFO at `currentIndex + 1`) and `MANUAL_ADDED` (FIFO before `AUTOPLAY_RECOMMENDATION` filler). Disabling Smart Autoplay (`LofiQPreferences.smartAutoplayEnabled`) removes unplayed `AUTOPLAY_RECOMMENDATION` tracks without removing manual queue entries, and reversible Shuffle preserves leading `MANUAL_PLAY_NEXT` items.
    - **Generation Safety & Cold-Boot Paused Restore**: Cancel stale recommendation fetches on playback session generation changes, and persist/restore `QueueSessionSnapshot` (`sourceType`, `seedArtistName`, `QueueItemTier`) on cold boot strictly in a **paused** state (`isPlaying = false`).

13. **Mandatory Centered Music Preferences Modal & Minimum 3-Language Rule**:
    - **Non-Dismissible Centered Liquid Glass Popup**: `MusicOnboardingScreen` renders as a centered `GlassPreset.MODAL` overlay over `HomeScreen` inside `MainScreen` (with soft `Modifier.blur(...)` applied ONLY while `gateState == OnboardingGateState.SHOW_ONBOARDING` and never during `COMPLETED`), consuming outside scrim taps while allowing normal Step 1 Android Back exit without marking onboarding complete (Step 2 Back returns to Step 1).
    - **Strict `>= 3` Language Gate**: Both first-launch onboarding (`Continue`) and `Settings → Player & UI → Music Preferences` (`Save Preferences`) require at least `MusicOnboardingViewModel.MIN_REQUIRED_LANGUAGES` (`3`) distinct languages. Step 1 has no Skip action; `"Skip Artists"` exists exclusively on Step 2 after valid languages are chosen.
    - **Non-Destructive Gate & Active Playback Isolation**: Re-prompting skipped or under-specified (`< 3` languages) users preselects prior choices without altering History, Favorites, Downloads, Playlists, or Accounts, and completing preferences refreshes Home discovery without interrupting or resetting active `PlaybackEngine` sessions.

14. **Strict Song Identity & Playback Accuracy**:
    - Always honor the selected `Song`'s provider identity (`providerHint`, stripping `"yt_"` via `TrackIdentityMatcher.extractYouTubeVideoId` before YouTube stream extraction, and never querying JioSaavn `getSongDetails` directly with `yt_`-prefixed IDs).
    - Stream resolution (`TrackIdentityMatcher`, `JioSaavnProviderAdapter`, `YouTubeResolver`, `DirectHttpProviderAdapter`, `ResolutionCache` `res_v6_`) must propagate `ResolveRequest.language`, strictly validate title, primary artist(s), version parity (rejecting BGM/score/instrumental/karaoke/tune-only/lofi/remix/unplugged/live substitutes unless explicitly requested), language, `cachePolicyVersion`, URL `expire=` timestamps, and duration tolerance. Never fall back to unrelated or random audio silently on explicit user track selection; surface `"This song is currently unavailable."` clearly while keeping manual Search unrestricted.

15. **Automatic Recommendation Music Content Restrictions**:
    - Exclude BGM, background scores, instrumental versions, theme/tune-only recordings, karaoke tracks, ambient noise, podcasts, and trailers from automatic HomeScreen curation, Quick Picks, Radio, Queue auto-additions, and Smart Autoplay (`MusicContentClassifier`, `RecommendationQualityGate`, `QueueRecommendationEngine`), while preserving legitimate vocal songs, Rap/Hip-Hop discovery, manual Search results, and Downloads/Local Music/Liked Songs/Playlists/History/Accounts. Clean stale invalid items out of `HomeFeedCacheManager` on load automatically.

16. **Dynamic Language-Aware Artist Discovery & Home Double-Tap Refresh**:
    - Artist discovery during onboarding & `Music Preferences` (`ArtistImageProvider.discoverDynamicArtistsForLanguage` / `searchArtistsDynamic`) must dynamically query providers across the user's selected languages (including playback singers, rappers/hip-hop MCs, composers, bands, producers, and indie artists), support language filter chips, search, pagination, verified portraits/monograms, and offline fallback without resetting selected artists.
    - Double-tapping either the bottom navigation Home tab or the compact circular Home button while on root `HomeScreen` (`AdaptiveNavigationController.onHomeButtonActivated`) scrolls cleanly to top (`index = 0`), cancels scroll momentum, expands navigation, and triggers one debounced, offline-safe Home refresh (`HomeViewModel.refreshFromHomeDoubleTap`), while preserving single-tap navigation and contextual Library button behavior.

17. **Critical Queue Recommendation Accuracy, Strict Language Lock & Vocal Song Validation Invariants**:
    - Never relax or override active queue session language (`lockedSessionLanguage`) due to multi-language onboarding preferences or small candidate pools; reject candidates with missing or unconfirmed language confidence unless verified via structured catalog lookup (`TrackIdentityMatcher.evaluate`).
    - Never infer track language solely from artist/composer names or search queries; use song-level language evidence (`QueueAdmissionGate.extractSongLanguageEvidence`) cleanly decoupled from pan-India artist attribution.
    - Keep `sessionSeedSong`, `lockedSessionLanguage`, and `lockedSessionMood` immutable across automatic track transitions and refills in `PlaybackEngine`; manual `playNextInQueue` / `addToQueue` must never alter automatic session context.
    - Route all automatic queue insertions, continuations, JioSaavn fallbacks, `MusicRepository.getRelatedSongs`, snapshot restoration of `AUTOPLAY_RECOMMENDATION` items, and pre-playback verification (`preloadNextTrack`, `handleTrackEnded`, `next()`) through `QueueAdmissionGate.evaluateCandidate(...)`, with no unmatched fallback in `QueueRecommendationEngine.resolveYouTubeVideoId`.
    - Persist newly resolved `lockedSessionLanguage` / `lockedSessionMood` into `QueueSessionSnapshot` immediately even when a refill returns zero eligible candidates, while keeping `@Deprecated MusicVibeEngine` unreachable from production queue paths.
    - Exclude BGM, background scores, instrumental-only/tune-only tracks, announcement/teaser/trailer themes, karaoke, ringtones, dialogues, and jukeboxes from ordinary automatic music queues; stop automatic queue expansion safely instead of injecting unverified filler.

18. **Android 14+ Foreground Service Type & Background Notification Invariants**:
    - Any WorkManager worker calling `setForeground(ForegroundInfo(..., ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))` (such as `TrackDownloadWorker`) requires declaring `<service android:name="androidx.work.impl.foreground.SystemForegroundService" android:foregroundServiceType="dataSync" tools:node="merge" />` in `app/src/main/AndroidManifest.xml` to prevent fatal `IllegalArgumentException` crashes on Android 14–16.
    - `LofiQMediaSessionService.onUpdateNotification` must catch `android.app.ForegroundServiceStartNotAllowedException` (`Build.VERSION_CODES.S+`) cleanly during background stream-error recovery transitions and fall back safely rather than throwing on main thread.

---

## Permanent Production Release, Canonical APK Distribution & OTA Update Protocol

This protocol is a permanent operational standard for LofiQ Music across all future releases and AI agent sessions. Every authorized release must strictly adhere to this end-to-end architecture.

### 1. Canonical Release Artifact Locations
- **Permanent Canonical APK Path**: `web/downloads/LofiQ.apk`
  - GitHub is the authoritative source repository and release artifact origin.
  - Every authorized release replaces the binary at this exact path with the newly compiled, verified production APK.
  - Version-specific historical artifacts are maintained in GitHub Releases (`LofiQ-vX.Y.Z.apk`), never accumulated as loose files in `web/downloads/`.
- **Authoritative Release Manifest**: `web/version.json`
- **Release Checksums**: `web/downloads/SHA256SUMS.txt`

### 2. Dual-Distribution Hosting Architecture
- **Primary Public Distribution**: `https://lofiq-web.vercel.app`
  - Manifest: `https://lofiq-web.vercel.app/version.json`
  - Canonical APK: `https://lofiq-web.vercel.app/downloads/LofiQ.apk`
- **Secondary Operational Backup**: `https://mybackuplofiq.netlify.app`
  - Manifest: `https://mybackuplofiq.netlify.app/version.json`
  - Canonical APK: `https://mybackuplofiq.netlify.app/downloads/LofiQ.apk`
- Both distribution endpoints and in-app OTA updaters must serve 100% byte-identical, cryptographically verified APK binaries.

### 3. Strict Production Signing & Identity Invariants
- **Application ID**: `com.sargamify.app` (Immutable).
- **Production Keystore Secrets**:
  - `RELEASE_KEYSTORE_BASE64`
  - `RELEASE_KEYSTORE_PASSWORD`
  - `RELEASE_KEY_ALIAS`
  - `RELEASE_KEY_PASSWORD`
- **Expected Production Certificate SHA-256**:
  `9B:32:7E:56:F7:79:12:C1:54:38:C7:08:7D:E4:24:05:20:98:FE:90:14:2D:01:48:40:56:E4:46:E2:A9:41:A8`
- **Signature Schemes**: APK Signature Schemes V1 (JAR), V2 (APK v2), and V3 (APK v3) must all evaluate to `true`.
- **Zero-Tolerance Ephemeral Fallback**:
  - Temporary, dynamically generated, debug, or benchmark keystores (`CN=Android Debug`) are strictly prohibited in production release pipelines.
  - If authentic production signing credentials are missing or invalid, the pipeline must fail closed immediately.
  - Development and benchmark builds (`LofiQ-*-benchmark.apk`) must never be distributed via production OTA channels.

### 4. Single Source of Truth & Zero-Divergence Coupling
- The following release metadata must agree 100% across all files and manifests:
  - Gradle `versionCode` (`app/build.gradle.kts`)
  - Gradle `versionName` (`app/build.gradle.kts`)
  - Internal APK `versionCode` (verified via `aapt dump badging`)
  - Internal APK `versionName` (verified via `aapt dump badging`)
  - `version.json` top-level `versionCode` and `versionName`
  - `version.json` nested `android.versionCode` and `android.versionName`
  - `version.json` cryptographic `checksum` (SHA-256 of `web/downloads/LofiQ.apk`)
  - `SHA256SUMS.txt` entry for `*LofiQ.apk`
  - Release tag (e.g. `v1.2.1`)
- **Monotonic Progression**: `versionCode` must increase monotonically for every public release.
- **Atomic Manifest Coupling**: `version.json` must never be updated on `main` ahead of the compiled APK binary.

### 5. Automated Closed-Loop CI/CD Pipeline
- Production releases are orchestrated through `.github/workflows/android-release.yml` with dependent dual-website deployment via `.github/workflows/deploy-dual-web.yml`:
  1. Trigger: Tag push (`v*.*.*`) or manual `workflow_dispatch`.
  2. Compile: Execute `./gradlew testReleaseUnitTest` and `./gradlew assembleRelease`.
  3. Verify: Check V1/V2/V3 signatures and certificate fingerprint with `apksigner`.
  4. Replace: Copy compiled APK to `web/downloads/LofiQ.apk`, update `web/version.json` and `SHA256SUMS.txt`.
  5. Validate: Run `scripts/validate_release_artifacts.mjs`.
  6. Publish: Create GitHub Release with versioned artifacts and push release commit to `main`.
  7. Deploy: Orchestrate dual deployment to Vercel and Netlify (`deploy-dual-web.yml`).
  8. Health Check: Execute `scripts/verify_dual_deployments.mjs` to confirm both live endpoints serve the new binary.

### 6. Cache Invalidation & Revalidation Rules
- Canonical APKs at `/downloads/LofiQ.apk` must use `Cache-Control: public, max-age=0, must-revalidate`.
- Release manifests at `/version.json` must use `Cache-Control: no-cache, no-store, must-revalidate` and `Pragma: no-cache`.
- OTA updates use cache-busting timestamps (`_nocache=...`) to ensure clients fetch fresh metadata.

### 7. Release Execution Checklist
Before every release, AI agents and release engineers must execute and check off all items in `docs/PRODUCTION_RELEASE_CHECKLIST.md`.

---

## Mandatory Performance Preservation & Regression Prevention Protocol

All AI agents and contributors modifying UI, navigation, theming, media playback, caching, or dependency initialization MUST preserve the verified real-device performance baseline documented in `docs/PERFORMANCE_BASELINE.md` and `docs/PERFORMANCE_REGRESSION_PROTOCOL.md`:

1. **Automated Pre-Merge Performance Guardrails**:
   - Never delete, bypass, or relax `app/src/test/java/com/lofiq/performance/PerformanceRegressionInvariantTest.kt`, `Fix26LiquidGlassAndMotionTest`, `MediaSessionServiceLoopSafeguardTest`, or `AdaptiveNavigationControllerTest`.
   - Every code change touching UI or playback must pass `./gradlew testDebugUnitTest` and `./gradlew testReleaseUnitTest` cleanly with zero test failures.
2. **Compose Rendering & Root Recomposition Budget**:
   - Never collect `PlaybackEngine.playerState` or `PlaybackEngine.playbackProgress` in `MainScreen`, `HomeScreen`, `LibraryScreen`, `SearchScreen`, or `SettingsScreen`.
   - Keep `AdaptiveBottomControlsOverlay` isolated from `MainScreen` `NavHost` composition with fixed outer height during `compactFraction` transitions so scroll collapse/expand does not trigger ancestor layout thrashing.
   - Never reintroduce `SquircleShape` or `OrganicGlassShape`.
   - Preserve recursive backdrop capture guards (`LayerBackdrop.isRecording`, `canSampleBackdropSource`, and `exportedBackdrop !== backdrop` in `DrawBackdropModifier`, plus zero parent-child `barExportBackdrop` cycle in `BottomNavBar`), single-failure AGSL circuit breaking (`ShaderCapabilityCircuitBreaker.lensShaderFailed`), and Draw-phase (`Modifier.graphicsLayer`, `drawBehind`, `Canvas`) animations in `LiquidAnimation`, `GlassComponents`, `BottomNavBar`, and `AudioPipelineBadge`.
   - Gate `MainScreen` shared backdrop recording (`shouldRecordAppBackdrop`) and `AmbientAppAtmosphere(isActive = ...)` on foreground `ON_START`/`ON_STOP` lifecycle state and Full Player visibility, and honor `LocalReducedMotionEnabled` across interactive glass/motion transitions.
   - Avoid multi-pass full-screen `Canvas` overlays (`AmbientAppAtmosphere` must remain at most 1 consolidated `Canvas` pass) and move per-frame animated glow reads (e.g. `AudioPipelineBadge`) into `DrawScope` (`drawBehind` / `Canvas`).
   - Do not apply continuous high-elevation `Modifier.shadow(...)` on animating `RoundedCornerShape` boundaries during collapse/expand transitions.
3. **Model Stability & Contrast Compliance**:
   - Never observe high-frequency `playerState` / `playbackProgress`, storage/network settings state, or `onGloballyPositioned` scroll-frame `mutableStateOf` bounds inside `HomeScreen`, `MainScreen`, or `FullPlayerSheet` swipe-dismiss root composables. Store menu anchor bounds in non-snapshot holders (`PlayerOverlayBoundsTracker`) and snapshot only on click.
   - Core list/shelf data models (`Song`, `Artist`, `Album`, `Playlist`, `QueueItem`, `HomeShelf`, `HomeUiState`) must retain `@Immutable`, and Home shelves must receive `currentSongId: String?`.
   - Interactive controls (including `GlassSwitch`) must maintain readable luminance contrast across light/bright accent colors (`activeColor.luminance() > 0.65f` uses `#6B7080` track) and smoked-glass navigation surfaces.
4. **Physical-Device Release Verification Gate**:
   - Before major releases, measure `am start -W`, `dumpsys gfxinfo` (Idle, Active Playback, Paused, 50-Transition churn), `dumpsys meminfo`, and screen-off continuous playback on an actual non-debuggable `benchmark` or `release` APK (`isDebuggable = false` + R8/ART baseline profile) per `docs/PERFORMANCE_REGRESSION_PROTOCOL.md`.

---

## Network Connectivity, Offline Playback & Automatic Recovery Protocol

All AI agents and contributors modifying playback, downloads, search, feeds, accounts, or connectivity handling MUST enforce the architecture documented in `docs/OFFLINE_NETWORK_PROTOCOL.md`:

1. **Single Event-Driven Connectivity Controller**:
   - Use `@Singleton NetworkQualityMonitor` (`NetworkConnectivityStatus`: `ONLINE`, `OFFLINE`, `LIMITED_UNVALIDATED`, `SWITCHING`, `RECONNECTED`) backed by a single shared `ConnectivityManager.registerDefaultNetworkCallback` stream. Never register duplicate per-screen `NetworkCallback`s or run continuous connectivity polling loops.
   - Always validate real internet reachability via `NET_CAPABILITY_INTERNET`, `NET_CAPABILITY_VALIDATED`, `NET_CAPABILITY_NOT_RESTRICTED`, and captive portal checks (`NET_CAPABILITY_CAPTIVE_PORTAL`). Refresh connectivity on `MainActivity.onResume()` when returning from system settings.
2. **Strict Offline Playable Verification**:
   - A track is playable offline ONLY when `OfflinePlayabilityChecker` verifies a real, readable local file (`length > 10_000L` bytes) or accessible `content://` / `file://` URI. Never treat cached Room metadata, album artwork, or expired `http://`/`https://` stream URLs as offline-playable.
3. **Interruption Continuity & Intent-Safe Recovery**:
   - Never prematurely stop already-buffered ExoPlayer playback on network loss, and never interrupt active downloaded/local audio when an online-only track is tapped offline.
   - Recoverable online playback stalls with `playbackIntent == PlaybackIntent.PLAY` transition cleanly into waiting-for-network (`PendingPlaybackRecovery`) preserving track, saved position, queue, shuffle/repeat, and MiniPlayer/FullPlayer UI without tight retry loops or partial WakeLocks. On validated internet restoration, re-resolve expired streams at active network quality ONLY if `playbackIntent == PlaybackIntent.PLAY` and the active session generation still matches; never auto-resume after `USER_PAUSED` or `USER_STOPPED`.
4. **Offline-Safe Search, Feeds, Downloads & Feature Guards**:
   - Online features (Live Room, Updates, YouTube/Spotify login & sync, streaming track selection, un-cached lyrics) must present clear context-specific offline messages or the Liquid Glass `OfflineActionDialog` instead of generic auth/server failures.
   - Downloads must stage in `.part` files, validate size & tags before Room/COMPLETED insertion, transition cleanly to `DownloadState.WAITING_FOR_NETWORK` on network loss, and support bounded backoff + HTTP `Range` resumption without duplicate jobs.

---

## Permanent Security & Privacy Protection Protocol

All AI agents and contributors MUST enforce LofiQ's security, privacy, and update-integrity architecture (`docs/audit/10_SECURITY_HARDENING_IMPLEMENTATION_REPORT.md`):

1. **Encrypted Credential Storage & Zero Plaintext Fallback**:
   - All persistent sensitive authentication credentials (YouTube Music cookies/email/channel ID, Spotify session cookies/email/user ID, FCM tokens) MUST be persisted strictly through `@Singleton SecureCredentialStore` backed by `AndroidKeyStoreAesGcmCipher` (AES-256-GCM, 12-byte random IV per write, AAD-bound key names).
   - Never hardcode encryption keys, never encode secrets with reversible Base64/XOR as a substitute for authenticated encryption, and never fall back silently to plaintext storage when AndroidKeyStore fails or ciphertext corrupts.
   - Credential migrations must verify encrypted read-back equality before deleting legacy plaintext keys and leave unrelated local media, favorites, playlists, and history intact.
2. **Backup Privacy & Zero Analytics Posture**:
   - Exclude encrypted Keystore-bound stores (`lofiq_secure_credentials.preferences_pb`), legacy/profile auth stores, FCM tokens (`lofiq_fcm_prefs.xml`), search history (`lofiq_search_history`), personalized preferences (`lofiq_user_preferences`), crash state (`lofiq_crash_state.xml`), WebView cookies (`app_webview`), and private Room DB (`lofiq_music.db*`) in both `backup_rules.xml` and `data_extraction_rules.xml`.
   - Preserve LofiQ's zero-analytics, zero-crash-telemetry privacy architecture; never add ad/tracking SDKs or auto-upload user PII.
3. **Authentication WebViews, TLS & Redacted Logging**:
   - Authentication WebViews (`LoginSheet`, `SpotifyLoginDialog`, `SpotifyTokenManager`) and outbound playback auth headers (`PlaybackModule`) MUST enforce strict parsed HTTPS origin/host allowlists (`AuthWebViewPolicy`, never `.contains()` substring checks), disable `allowFileAccess`/`allowContentAccess`/mixed content, cancel SSL errors (`handler?.cancel()`), restrict `@JavascriptInterface` execution to verified provider origins, and block `intent://`/`market://`/`file://`/`javascript:` redirects without arbitrary `Intent.parseUri` launches.
   - `network_security_config.xml` must keep `cleartextTrafficPermitted="false"` with no unencrypted third-party lyrics exceptions.
   - `HttpLoggingInterceptor` MUST remain gated to `BuildConfig.DEBUG` with header redaction, and all diagnostic/Logcat messages MUST pass through `SecurityRedactor` without logging tokens, cookies, API keys, emails, raw UIDs, or developer PINs. Never reintroduce hardcoded client-side admin passcodes in `DeveloperScreen`.
4. **Fail-Closed OTA Updates, File Paths, Live Rooms & Components**:
   - `AppUpdateManager` must reject missing/malformed SHA-256 digests, untrusted origins, `null PackageManager`, invalid package IDs/version downgrades, and mismatched or absent APK signing certificates (`PRODUCTION_CERT_SHA256` & installed signer compatibility).
   - File deletion operations (`TrackDownloadManager`) must verify canonical path containment inside app-managed download directories via `SafeFilePathValidator` and sanitize remote cloud `sourceUrl` values (`FirestoreSyncRepository`) to reject local filesystem URIs.
   - Listen Together rooms must use high-entropy `SecureRandom` room codes, traversal-safe normalization, bounded TTL expiration, brute-force rate limiting, and host/guest Firestore rules enforcement.
   - Non-launcher services, receivers, and `FileProvider` must remain `exported="false"` (except media session service required by Android system controls) with `PendingIntent.FLAG_IMMUTABLE` enforced. Future changes must pass `com.lofiq.security.*` tests without weakening security checks.


---

## Permanent Testing Workflow (Deferred Physical-Device QA)

Until the final consolidated physical-device QA phase is explicitly authorized by the project owner:

1. **Automated Pre-Phase Verification Requirements**:
   - Always perform full source-code inspection, Debug and Release Kotlin compilation (`compileDebugKotlin`, `compileReleaseKotlin`), automated unit tests (`testDebugUnitTest`, `testReleaseUnitTest`), applicable non-device integration tests (e.g., SQLite JDBC migrations, Firestore rules suite), regression tests, and performance architecture checks (`PerformanceRegressionInvariantTest`).
   - Deferred physical-device QA must **never** be interpreted as permission to skip or weaken automated verification.
2. **Physical Device & APK Freeze Between Phases**:
   - Do **not** connect to, install on, uninstall from, clear app data on, or modify a physical Android device during individual implementation phases.
   - Do **not** generate individual final testing APKs unless explicitly requested for a release or authorized QA milestone.
   - Document all phase-specific deferred hardware/runtime checks in `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md`.
3. **Consolidated Final QA Authorization**:
   - Complete physical-device QA and consolidated APK generation will proceed only after all planned implementation phases conclude and explicit authorization is given.

---

## Permanent Database Migration & User Data Protection Protocol

All AI agents and contributors modifying `LofiQDatabase`, entities, DAOs, repositories, sync, downloads, or persistence layers MUST enforce LofiQ's database safety architecture (`docs/audit/11_DATABASE_MIGRATION_AND_DATA_PROTECTION_REPORT.md`):

1. **Zero Destructive Fallback & Strict Schema Export**:
   - Never add `.fallbackToDestructiveMigration()`, `.fallbackToDestructiveMigrationOnDowngrade()`, `.fallbackToDestructiveMigrationFrom(...)`, unconditional database recreation, or catch blocks that wipe user tables on open errors.
   - Keep `exportSchema = true` on `LofiQDatabase` with `room.schemaLocation` configured (`app/schemas/`) and zero user data inside exported JSON schemas.
   - Every future `LofiQDatabase.DATABASE_VERSION` increment MUST register an explicit, tested `Migration(oldVersion, newVersion)` inside `LofiQDatabaseMigrations.ALL` (or verified non-destructive `AutoMigration` where applicable), never removing historical migration paths needed by existing installations.
2. **Safe Initialization, Downgrade Blocking & Non-Destructive Recovery**:
   - Preserve `SafeSQLiteOpenHelperFactory`, which overrides `onCorruption` to prevent Android's default silent database deletion, refuses unsupported schema downgrades cleanly, and feeds exact failure classification into `DatabaseHealthTracker`.
   - Maintain accurate failure separation (`UNSUPPORTED_DOWNGRADE`, `UNSUPPORTED_MIGRATION`, `INSUFFICIENT_STORAGE`, `DATABASE_LOCKED`, `TRANSIENT_IO_ERROR`, `CONFIRMED_CORRUPTION`) without crashing startup in a loop or reporting an empty library as normal when opening fails.
   - Destructive reset of a confirmed corrupted SQLite file (`DatabaseRecoveryManager.executeUserAuthorizedDatabaseReset`) requires explicit user authorization and must NEVER delete `Music/LofiQ` downloads or user Local Music files.
3. **Recovery Snapshots, Transaction Safety & Backup Privacy**:
   - Capture transactionally consistent SQLite recovery copies (`VACUUM INTO` or WAL-checkpointed copy) strictly during schema upgrades (`onUpgrade`) inside app-private `noBackupFilesDir/db_recovery/` with free-space verification and bounded retention (`MAX_RECOVERY_COPIES = 2`), excluded from backups in both `backup_rules.xml` and `data_extraction_rules.xml`. Never duplicate the entire database on routine healthy startups or upload user DB backups automatically.
   - Wrap multi-table library, playlist, favorite, and cloud-sync writes inside `DatabaseTransactionRunner` / Room `@Transaction`, preserve `local_download` rows across Firestore/remote syncs and `TrackDownloadManager` reconciliation (including songs referenced by favorites, playlists, or listening history), never enable `allowMainThreadQueries()`, and pass `com.lofiq.database.DatabaseMigrationAndSafetyTest`.

---

## Permanent Playback Engine Reliability & Concurrency Protection Protocol

All AI agents and contributors modifying `PlaybackEngine`, `AudioRoutingManager`, `PlaybackAudioFocusManager`, or `LofiQMediaSessionService` MUST enforce LofiQ's playback concurrency and routing invariants (`docs/audit/12_PLAYBACK_ENGINE_RELIABILITY_AND_AUDIO_ROUTING_REPORT.md`):

1. **Serialized Command Mutation & Stale Async Resolution Rejection**:
   - Keep transport/queue mutations (`play`, `pause`, `stop`, `next`, `previous`, queue edits, crossfade handover) serialized under `PlaybackEngine.commandMutex`.
   - Assign `activePlaybackId` and capture `_playbackSessionGeneration` synchronously on every playback start/transition (`startPlaybackInternal`, `next`, `previous`, `preloadNextTrack`, `startDualPlayerCrossfade`). Never hold `commandMutex` across blocking stream resolution I/O, and always re-validate `activePlaybackId`, `_playbackSessionGeneration`, and `playbackIntent == PlaybackIntent.PLAY` under `commandMutex` before committing resolved media items or errors.
2. **Respect Explicit User Intent Across Focus, Errors & Transitions**:
   - Never start/resume playback inside `AudioTrack` error retries (`ERROR_CODE_AUDIO_TRACK_*`, strictly capped at `MAX_AUDIO_TRACK_RETRIES = 2` and reset only on genuinely new track playback/handover—never on `Player.STATE_READY`), dynamic quality switches, crossfade completions, or `AudioFocus` gain unless `playbackIntent == PlaybackIntent.PLAY` (or `pausedBySystemAudioFocus && playbackIntent == PlaybackIntent.AUDIO_FOCUS_LOSS_TRANSIENT` for focus regain).
   - Separate permanent focus loss / noisy output (`PlaybackAudioFocusManager.onPermanentPausePlayback` -> `PlaybackIntent.USER_PAUSED` + `abandonAudioFocus()`) from transient interruptions (`PlaybackIntent.AUDIO_FOCUS_LOSS_TRANSIENT`, preserving focus registration so `AUDIOFOCUS_GAIN` resumes reliably), and cancel active fades cleanly on user pause/stop.
3. **Dual-Slot Audio Output Routing & Lifecycle Hygiene**:
   - Keep both `@PrimaryPlayer` (`playerSlotA`) and `@FadePlayer` (`playerSlotB`) registered with `AudioRoutingManager`, apply preferred output device (`applyPreferredDeviceToPlayer`) during `preloadNextTrack`, `loadAndPlaySong`, `startDualPlayerCrossfade`, `triggerGaplessZeroOverlapCut`, `performPlayerHandover`, and AudioTrack recovery, reject `AudioDeviceInfo.TYPE_BLUETOOTH_SCO` telephony sinks honestly (`lastRoutingApplySucceeded`), clear preferred routing across both slots on device disconnect (`handleDevicesRemoved` / `clearPreferredRoute`), and unregister routing callbacks cleanly in `PlaybackEngine.release()`.
4. **Restored Playback Regression Suites Required**:
   - Keep `ScreenOffPlaybackRegressionTest`, `PlaybackEngineGaplessCrossfadeTest`, `AudioRoutingManagerTest`, `PlayPauseCommandTest`, and `Fix21PlaybackConcurrencyAndRoutingTest` active (never `@Ignore`d) and passing on both `testDebugUnitTest` and `testReleaseUnitTest`.

---

## Permanent Audio Telemetry Accuracy & Honest Quality Classification Protocol

All AI agents and contributors modifying `AudioPipelineMonitor`, `AudioPipelineInfo`, `AudioEffectsController`, `AudioPipelineDialog`, `AudioPipelineBadge`, or stream telemetry hints MUST enforce LofiQ's truthful diagnostics invariants (`docs/audit/14_AUDIO_PIPELINE_AND_BLUETOOTH_DIAGNOSTICS_REPORT.md`):

1. **Zero Fabricated Quality, Bit-Depth, Bitrate, Offload, or Decoder Claims**:
   - Never fall back to `"Hi-Fi"`, `"16-bit PCM"`, `"48.0 kHz"`, `"320 kbps"`, `"Verified Bit-Perfect"`, or fabricated Bluetooth codec names when data is unverified or missing. Surface `"Unknown"`, `"—"`, or exact source attribution (`TelemetrySource`).
   - Do not promote lossy codecs (AAC, Opus, MP3, Vorbis) to `"Hi-Res"` or `"Lossless"` even when played at high sample rates, and keep `JioSaavnProviderAdapter` aligned with the delivered tier (`160 kbps` / `STANDARD` when `!has320kbps`).
   - Classify decoders via `MediaCodecInfo` capabilities on API 29+ (`isHardwareAccelerated`, `isSoftwareOnly`, `isVendor`) rather than name prefixes, and report `"Unknown (Unverified on OS)"` when unavailable.
2. **Eager Monitoring, Slot Handover Integrity & Clear Signal Separation**:
   - Inject `AudioPipelineMonitor` eagerly at app entry (`MainActivity`) with per-slot decoder caching and immediate format/track inspection on Slot A <-> Slot B handovers, guarding all `AnalyticsListener` and `Player.Listener` callbacks against stale players (`player !== currentObservedPlayer`).
    - Separate source container/stream bit depth from decoded PCM format (`pcmFormat`) and hardware sink capabilities (`deviceCapabilitiesSummary`), report DSP effects using actual `AudioEffectsController` attachment states (`ATTACHED`, `DETACHED`, `UNSUPPORTED`, `FAILED`), evaluate hardware offload honestly via `AudioManager.isOffloadedPlaybackSupported`, and inspect Bluetooth codecs strictly through permission-checked public Android APIs (`BluetoothCodecStatus`/`BluetoothCodecConfig`, API 35 `getSupportedCodecTypes()`) without persistent polling or MAC logging.
    - Preserve the 5-stage Liquid Glass `AudioPipelineDialog`, compact `AudioPipelineBadge`, draw-phase signal animation, and active playback isolation; never query blocking system services on ExoPlayer audio threads or main-thread composition.

---

## Permanent Audio Processing, DSP Integrity & Gain Management Protocol

All AI agents and contributors modifying `AudioEffectsController`, `LofiQDspAudioProcessor`, `PlaybackModule`, `ReplayGainParser`, `DspMath`, `EqualizerScreen`, `EqualizerBottomSheet`, or `LofiQPreferences` DSP persistence MUST enforce LofiQ's FIX 24 DSP invariants (`docs/audit/15_EQUALIZER_DSP_AND_REPLAYGAIN_IMPLEMENTATION_REPORT.md`):

1. **Single Authoritative State & Zero Double-Processing**:
   - Keep `AudioEffectsController` as the single source of truth for EQ bands, presets, preamp, bass boost, stereo width (`M/S`), ReplayGain mode, limiter protection, and effect attachment state. Never allow platform `Equalizer` (`DEVICE_NATIVE_EFFECT`) and software peaking filters (`PRECISION_FLOAT_10_BAND`) to apply the same EQ curve simultaneously.
   - Adapt presets and band curves across differing band counts using logarithmic-frequency interpolation (`DspMath.mapGainsByLogFrequency`), never raw index truncation.
   - Persist all DSP settings in `LofiQPreferences` (`DSP_SETTINGS_JSON` + `EQUALIZER_ENABLED`) via debounced DataStore writes (`schedulePersist`), never writing DataStore or Room per UI animation frame or per audio sample.
2. **Dual-Slot Audio Synchronization, ReplayGain Integrity & Safe Headroom**:
   - Keep independent per-slot `LofiQDspAudioProcessor` instances bound to both `playerSlotA` (Slot 0) and `playerSlotB` (Slot 1) in `PlaybackModule`, and synchronize `onSlotAudioSessionChanged`, `onSlotTrackChanged`, `onSlotMetadataReceived`, and `setActiveSlot` across `PlaybackEngine` handovers, gapless cuts, and crossfades without resetting user profiles or dropping incoming DSP.
   - Parse genuine `REPLAYGAIN_*` and RFC 7845 Opus `R128_*` tags cleanly (`ReplayGainParser`), handling Q7.8 units (`+5.0 dB` to `-18 LUFS` target) and `REPLAYGAIN_*_PEAK` ceilings without fabricating LUFS values or modifying downloaded audio files.
   - Keep `LofiQDspAudioProcessor` allocation-free and network/DB-free on ExoPlayer audio threads, with byte-exact neutral pass-through when bypassed, Nyquist-safe biquad synthesis (`fc < 0.45 * fs`), linear gain/width de-zippering, stereo-gated M/S width (bypassed on Mono/Multichannel), conservative multi-band headroom reporting, soft-knee peak protection, and passing `Fix24DspMathAndReplayGainTest` + `Fix24EffectsControllerAndPersistenceTest` across both Debug and Release variants.


---

## Permanent Download Reliability, File Integrity & Storage Safety Protocol

All AI agents and contributors modifying `TrackDownloadManager`, `HttpRangeTransferEngine`, `DownloadPersistenceStore`, `DownloadRecoveryPolicy`, `AudioContainerIntegrityValidator`, `SafDownloadStorage`, `TrackDownloadWorker`, `AudioTagEmbedder`, `OfflinePlayabilityChecker`, or offline playback/storage UI MUST enforce LofiQ's FIX 25 download invariants (`docs/audit/16_DOWNLOAD_ENGINE_AND_STORAGE_MANAGEMENT_REPORT.md`):

1. **HTTP Range Safety, Persistent Queue & Bounded Concurrency**:
   - Transfer audio using bounded chunked HTTP `Range` requests (`HttpRangeTransferEngine.DEFAULT_CHUNK_SIZE_BYTES = 512 KB`) with strict `Content-Range` offset/total validation and `If-Range` (`ETag` / `Last-Modified`) representation checks when supported, falling back cleanly to sequential HTTP `200` reset-from-zero when servers ignore `Range` (never appending `200` full bodies onto partial files, and handling `416`, `401/403/410` bounded refresh, `429 Retry-After`, and `404` permanent failures safely).
   - Persist queue states (`QUEUED`, `RESOLVING`, `DOWNLOADING`, `PAUSED`, `WAITING_FOR_NETWORK`, `WAITING_FOR_WIFI`, `VERIFYING`, `FAILED`, `CANCELLED`) atomically inside `filesDir/downloads_meta/queue_state_v1.json` and partial bytes inside `filesDir/partial_downloads/` (never `cacheDir`), recovering interrupted active tasks cleanly on cold boot without leaving stuck `DOWNLOADING` entries, stripping auth `streamHeaders` from persisted JSON, never logging complete signed URLs, and keeping concurrent transfers bounded (`MAX_CONCURRENT_DOWNLOADS = 2`).
   - Protect pause/resume/cancel correctness with per-song serialization mutexes + monotonic job tokens (`activeJobTokens`) so rapid pause->resume sequences never run dual writers over `.part` files, and validate representation compatibility (`DownloadRecoveryPolicy.isRepresentationCompatible`) before resuming across refreshed URLs.
2. **Integrity Verification, Container Truthfulness & Metadata Preservation**:
   - Never rely solely on `> 10_000L` byte checks; inspect container magic signatures (`M4A`, `MP3`, `WEBM`, `OGG`, `FLAC`), expected length completeness, text/HTML/JSON error responses (`AudioContainerIntegrityValidator`), and available audio tracks prior to finalization (`IS_PENDING` MediaStore commit or SAF atomic staged copy).
   - Preserve original codecs/containers (`PlaybackEngine.resolveMediaItemForSong` and `OfflinePlayabilityChecker` resolving all `SUPPORTED_EXTENSIONS` + dynamic MIME types), preserve existing ID3 `TXXX` (`REPLAYGAIN_*`) frames during MP3 tagging and avoid mutating WebM/Ogg/FLAC ReplayGain/Opus `R128` headers (`AudioTagEmbedder`).
3. **Scoped Storage, SAF Folder Safety & Clean Cache Separation**:
   - Never restore deprecated `MediaStore.Audio.Media.DATA` queries, keep `Clear Cache` (`SettingsRepository.clearCache()`) strictly isolated from `partial_downloads` and offline songs, surface revoked/unavailable SAF permissions cleanly (`SafDownloadStorage.SafFolderStatus`) without silent fallback, enforce `SafeFilePathValidator` managed-root boundaries plus `favoriteDao.isFavorite` / `songDao.isReferencedByUserCollections` DB preservation on deletion/reconciliation, and keep `Fix25DownloadArchitectureAndIntegrityTest` + `Fix25HttpRangeIntegrationTest` passing cleanly across Debug and Release.

---

## Search & Synchronized Lyrics Accuracy Protocol

All AI agents and contributors modifying `SearchScreen`, `SearchViewModel`, `SearchRankingEngine`, `SearchHistoryRepository`, `MusicRepository` search/detail paths, `LyricsRepository`, `LrcParser`, `LyricsIdentityMatcher`, `LocalEmbeddedLyricsReader`, `LyricsTranslationProvider`, `LyricsShareCardHelper`, `LyricsView`, or `PlaybackEngine` lyrics handling MUST enforce FIX 27 invariants (`docs/audit/18_ADVANCED_SEARCH_AND_LYRICS_IMPLEMENTATION_REPORT.md`):

1. **Multi-Entity Classification, Multilingual Independence & Safe Pagination**:
   - Classify structured provider entities (`Song`, `Album`, `Artist`, `Playlist`) faithfully using genuine provider identifiers (`MPREb_`/`OLAK`, `UC`/`MPLA`, `VL`/`PL`/`RDCLAK`, JioSaavn entity IDs) and verified artist portraits (never track thumbnails); never synthesize fake collections from song rows.
   - Keep explicit Search unrestricted by automatic recommendation/queue language locks and preserve intentional explicit version searches (`BGM`, `Instrumental`, `Karaoke`, `Cover`) while deprioritizing unsolicited clones on standard searches.
   - Guard rapid typing, tab switches, and pagination with request generation checks, debouncing, job cancellation, continuation deduplication, conservative non-overwriting `"Did you mean"` hints, and genuine offline playability distinction (`OfflinePlayabilityChecker` vs cached metadata).
2. **Strict Lyrics-to-Recording Identity, Honest Timings & Bounded Safe Sources**:
   - Validate all fetched lyrics candidates through `LyricsIdentityMatcher` (title, artist/album, duration tolerance, and version parity), extract embedded ID3v2 (`SYLT`/`USLT`), MP4 `©lyr`, and FLAC/Ogg Vorbis lyrics read-only via `LocalEmbeddedLyricsReader`, and clear stale lyrics cleanly on every track change and stop (`PlaybackEngine`).
   - Support genuine Enhanced A2 LRC (`<mm:ss.xx>`) and TTML word/syllable timing (`LyricsSyncType.WORD_SYNCED`) strictly when present in source metadata; **never** fabricate word timings, translations, or synthetic lyrics when missing, and **never** cache transient `OFFLINE` or `ERROR` misses as negative proof.
   - Keep `PlaybackEngine` as the sole playback position authority, store per-recording timing offsets safely inside `LofiQPreferences` (`-5000..+5000 ms`), avoid fighting manual lyric scroll, share only bounded excerpts cleanly via `FileProvider`, and keep `Fix27AdvancedSearchTest` + `Fix27LyricsEngineTest` + `SearchViewModelTest` + `SearchOfflineRecoveryTest` passing across Debug and Release.

---

## Architecture, Lifecycle, Memory & Accessibility Protocol (FIX 28 Consolidated)

All future changes across UI, playback, DSP, downloads, and app startup MUST preserve FIX 28 project-wide invariants (`docs/audit/19_COMPLETE_ARCHITECTURE_ACCESSIBILITY_AND_PERFORMANCE_REPORT.md` and `docs/audit/20_COMPETITIVE_IMPROVEMENT_CLOSURE_MATRIX.md`):

1. **Shared Networking, Bounded Caches & Clean Shutdown**:
   - Reuse the singleton Hilt `OkHttpClient` inside `LofiQApp.newImageLoader()`, wrap every synchronous `OkHttpClient.newCall().execute()` `Response` in `.use { }`, perform remote artwork / share-card I/O strictly on `Dispatchers.IO` with sampled decoding (`inSampleSize`), and disconnect `HttpURLConnection` instances in `finally`.
   - Keep session caches (`prefetchedArtworkUrls`, `dislikedSessionSongIds`, `sessionRemovedCanonicalKeys`, `HomeFeedCacheManager` shelves, `ResolutionCache` LRU & expiry pruning) strictly bounded, gate background artwork preloading on unmetered networks, and preserve idempotent `release()` cleanup across `PlaybackEngine`, `AudioRoutingManager`, `NetworkQualityMonitor`, and `AudioPipelineMonitor`.
2. **Audio Thread Purity, Opus R128 Safety & Download Cancellation Sync**:
   - Never invoke `System.currentTimeMillis()` or blocking operations per PCM sample inside `LofiQDspAudioProcessor`; update buffer-level timestamps once per `queueInput` pass, and prioritize RFC 7845 Opus `R128_*` tags over `REPLAYGAIN_*` on dual-tagged streams (`ReplayGainParser`).
   - Propagate HTTP `Call` cancellation hooks cleanly into `HttpRangeTransferEngine` / `TrackDownloadManager`, reset partial files and validators on HTTP `206`/`416` representation drift, and serialize cancel/delete partial & DB cleanup under job tokens and `songExecutionMutexes`.
3. **State Isolation & Accessibility Compliance**:
   - Keep high-frequency flows (`playbackProgress`, full `downloads` map, full `playerState` where only song/play state is needed) isolated to leaf composables (`DetailScreen`, `FullPlayerSheet`, `DownloadsScreen`).
   - Preserve explicit TalkBack semantics (`Role.Tab`, `Role.Button`, `Role.Switch`, `Role.RadioButton`, `selected`, `ProgressBarRangeInfo` + `setProgress`, buffering/playback labels), single merged focus targets on toggle/radio rows, `>= 44–48dp` interactive hit bounds, and `heightIn(min = ...)` font-scaling flexibility across all interactive controls, keeping `Fix28ArchitectureLifecycleAndIntegrationTest` passing across Debug and Release.

---

## Release Pipeline, Authentic Firebase Configuration & CDN Parity Protocol (FIX 29)

All changes touching Firebase integration, Gradle release packaging, CI/CD pipelines, artifact validation scripts, OTA updates, or web distribution headers MUST enforce FIX 29 readiness invariants (`docs/audit/21_FIREBASE_AND_PRODUCTION_INFRASTRUCTURE_READINESS_REPORT.md` and `docs/PRODUCTION_RELEASE_READINESS_CHECKLIST.md`):

1. **Zero Placeholder Configs in Production Releases**:
   - Never fall back to `app/google-services.json.example` inside `.github/workflows/android-release.yml` or local `assembleRelease` / `bundleRelease` packaging.
   - Keep `FirebaseConfigValidator`, `scripts/validate_firebase_config.mjs`, and `app/build.gradle.kts` `whenReady` release Firebase validation intact (blocking missing, malformed, placeholder, or wrong-package configs while permitting isolated unit-test execution cleanly).
2. **Fail-Closed CI, Keystore Signing & Artifact Integrity**:
   - Require `RELEASE_KEYSTORE_*` and `GOOGLE_SERVICES_JSON_BASE64` secrets via environment injection without printing contents or persisting decoded secrets in artifacts or workspace post-run.
   - Verify **V1 + V2 + V3** APK signature schemes, reject `CN=Android Debug`, pin certificate `9B:32:7E:56:F7:79:12:C1:54:38:C7:08:7D:E4:24:05:20:98:FE:90:14:2D:01:48:40:56:E4:46:E2:A9:41:A8`, enforce `SHA256SUMS.txt` and nested `manifest.android` parity in `scripts/validate_release_artifacts.mjs`, and never reintroduce `|| true` suppressions on release checks or manifest updates.
3. **CDN Cache Parity & App Check Staged Rollout**:
   - Keep `Cache-Control: public, max-age=0, must-revalidate` on `/downloads/*` and `no-cache, no-store, must-revalidate` on `/version.json` identically across `web/vercel.json`, `web/_headers`, and `netlify.toml`.
   - Validate all OTA relative `apkUrl` resolution (`URI.resolve`) and redirect destinations against official trusted HTTPS origins (`AppUpdateManager`).
   - Do not enable mandatory Firestore/Auth App Check enforcement until sideloaded APK metrics validate Play Integrity behavior without locking out non-Play users. Keep `Fix29InfrastructureAndSecurityTest`, `test/release_infra_test.mjs`, and `test/firestore_rules_test.js` passing cleanly.
4. **Unified Official Release Synchronization Rule**:
   - Future explicitly authorized official releases must follow a strict build-once pipeline (`docs/UNIFIED_RELEASE_SYNCHRONIZATION_ARCHITECTURE.md`): one approved GitHub revision -> one verified production-signed APK -> generated metadata (`scripts/sync_release_metadata.mjs`) -> identical byte-for-byte distribution across GitHub Releases, Vercel (`https://lofiq-web.vercel.app`), and Netlify (`https://mybackuplofiq.netlify.app`), verified end-to-end by `scripts/validate_release_artifacts.mjs` and `scripts/verify_dual_deployments.mjs`. Never independently compile or publish divergent APK binaries per CDN.
