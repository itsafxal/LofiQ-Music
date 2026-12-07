# LofiQ Music — Consolidated Final Physical-Device QA Checklist

> **FIX 30 Consolidated Final Closure Update (`2026-12-07`)**: Executed consolidated QA on `vivo V2404` (`10BE8N26DG000U7`, Android `16` API `36`, `120Hz`) across `LofiQ-FIX30-Latest-debug.apk` (`35.03 MB`) and R8-minified `LofiQ-FIX30-Benchmark-QA.apk` (`9.63 MB`). All **14** confirmed defects (`F30-01`..`F30-14`, including `QueueSheet` 120Hz jank `40.08% -> 0.37%`, Synced `LyricsView` jank `25.12% -> 2.75%–2.95%`, and `Share Lyrics Card` `FileProvider` `file_paths.xml` fix verified live with Android `ChooserActivityLauncher`), Full Player OFF/ON & consolidated `Player & UI` polish, Voice Search, Tamil & Telugu 13-track queues, SAF `PickActivity`, and `3` AppWidget providers were verified cleanly (`[PHYSICAL DEVICE VERIFIED]`), alongside `12m 05s` screen-off endurance plus `18m 18s` post-fix ordinary playback endurance (`remaining durations halted per owner credit request`). Release verdict remains **`[BLOCKED]`** on authentic Firebase `google-services.json`, production keystore provenance (`CN=Android Debug` mismatch on pinned `62:31:BD:...`), Netlify CDN sync, signed `assembleRelease` runtime smoke, and BT/USB DAC hardware — see [`LOFIQ_FIX30_COMPLETE_FINAL_QA_REPORT.md`](./LOFIQ_FIX30_COMPLETE_FINAL_QA_REPORT.md) and [`16_FINAL_EVIDENCE_AND_RELEASE_GATE_CLOSURE.md`](./final-qa/16_FINAL_EVIDENCE_AND_RELEASE_GATE_CLOSURE.md).

---

## Phase Group A — FIX 19 Security, Privacy & Production Hardening Checks (`[UNVERIFIED]`)

### A.1 Encrypted Credentials & Hardware `AndroidKeyStore` Migration
- [ ] **Existing-user cold-boot upgrade migration**: Upgrade an existing `v1.2.1` (Build `74`) device containing plaintext YTM cookies/email/channel ID (`lofiq_auth_preferences`), Spotify cookies/email/user ID (`lofiq_spotify_preferences`), and FCM token (`lofiq_fcm_prefs`) to the new build; verify seamless auto-login and confirm legacy plaintext keys are removed after AES-256-GCM read-back verification.
- [ ] **Hardware TEE Keystore operation**: Confirm `AndroidKeyStoreAesGcmCipher` encrypts and decrypts cleanly with hardware-backed AES-256-GCM on real Android devices (Android 8+ / API 26–35) without latency regressions on app startup.
- [ ] **Interrupted migration / Keystore failure resilience**: Verify partial/interrupted cold-boot migration recovers cleanly on next launch, transient `KEYSTORE_UNAVAILABLE` never destroys legacy recovery keys, and simulated keystore invalidation (`REAUTH_REQUIRED`) downgrades cleanly to Guest without deleting Downloads, Local Music, Favorites, Playlists, or History.
- [ ] **Auth WebView & Token Isolation**: Verify interactive Google/YouTube Music (`LoginSheet`) and Spotify (`SpotifyLoginDialog` + offscreen `SpotifyTokenManager`) logins succeed cleanly under strict HTTPS origin allowlists, independent YTM vs Spotify sign-out preserves the other account and clears domain cookies cleanly, and Kugou lyrics fetch succeeds over HTTPS.
- [ ] **Release Logging & Privacy Verification**: Inspect `adb logcat` on a non-debuggable Release APK during login, search, Firestore sync, and playback; confirm zero cookies, tokens, API keys, emails, raw UIDs, or developer diagnostic UI are exposed.

### A.2 Signed Release R8 / Resource Shrinking & Firebase Checks
- [ ] **Authentic Firebase Configuration (`google-services.json`)**: Verify Release build compiled with authentic `com.sargamify.app` `google-services.json` and `RELEASE_KEYSTORE_*` successfully initializes Firebase Auth, Play Integrity App Check, FCM token registration, Firestore Cloud Sync, and Listen Together (`SRG-XXXXXXXX`).
- [ ] **Signed Release R8 Smoke Test**: Exercise all critical flows on the R8-minified & resource-shrunk Release APK (`isMinifyEnabled = true`, `isShrinkResources = true`): Hilt DI + `@EntryPoint` workers (`AppUpdateWorker`, `BackgroundSyncWorker`), Kotlinx Serialization (`HomeFeedCacheManager`, `QueueSnapshot`), Room DAOs, Media3 dual-player crossfade + `LofiQMediaSessionService`, Coil image loading, and `Kyant0/backdrop` AGSL Liquid Glass shaders.
- [ ] **OTA Signature & Update Verification**: Verify `AppUpdateManager` accepts valid production-signed APKs matching `62:31:BD:27:...` and valid SHA-256 checksums, while rejecting mismatched signer/downgrade APKs.

---

## Phase Group B — FIX 20 Database Migration & User Data-Loss Protection Checks (`[UNVERIFIED]`)

### B.1 Live Room Migration (`v1` -> `v2`) on Existing Installation
- [ ] **Upgrade from legitimate `v1.2.1` (Build `74`) device**: Install over an existing `v1.2.1` database populated with real/test user data and verify clean `v1 -> v2` Room upgrade without errors or data loss.
- [ ] **Liked Songs Preservation**: Verify every liked track (`favorites` + `songs`) retains exact count, song IDs, metadata, and descending `addedAt` sort order post-upgrade.
- [ ] **User Playlists & Track Order Preservation**: Verify all custom and imported playlists (`playlists` + `playlist_songs`) retain exact playlist IDs, titles, descriptions, artwork, song membership, and exact `position` track ordering; add a new track and reorder tracks to confirm monotonic `getNextSongPosition` + atomic `reorderPlaylistSongs`.
- [ ] **Listening History & Play Counts Preservation**: Verify `playback_history` entries, `playCount` totals on `songs`, and HomeScreen `Recently Played` ordering match pre-upgrade state cleanly.
- [ ] **Queue Persistence & Saved Position Preservation**: Verify `queue_snapshot` + `LofiQPreferences` (`lastPlayedPositionMs`, session metadata) restore paused session accurately on cold launch after upgrade.

### B.2 Downloads, Local Music, Recovery & Performance Checks
- [ ] **Downloads & Local Music Preservation**: Verify existing tracks in `Music/LofiQ` and app-private downloads remain offline-playable post-upgrade; confirm Firestore realtime favorite sync preserves `providerId = "local_download"` and local `sourceUrl`; confirm missing file reconciliation downgrades only unbacked files cleanly while keeping referenced songs in playlists, favorites, and history and never deleting valid audio files.
- [ ] **Pre-Migration Backup & Privacy Exclusion**: Confirm `noBackupFilesDir/db_recovery/` creates a verified pre-migration snapshot (`VACUUM INTO` / WAL checkpoint) strictly during `onUpgrade`, prunes older copies beyond `MAX_RECOVERY_COPIES = 2`, does not copy DB on normal restarts, and `adb shell bmgr backupnow com.sargamify.app` excludes `lofiq_music.db*` and `db_recovery`.
- [ ] **Safe Initialization, Downgrade & Corruption Recovery Behavior**: Verify simulated downgrade / lock / corrupted header states surface the Liquid Glass `DatabaseHealthRecoveryDialog` clearly without silent deletion, crash loops, or deleting `Music/LofiQ` audio files; verify explicit two-step confirmation is required before resetting a corrupted DB index.
- [ ] **Startup Latency & Playback Responsiveness**: Verify cached HomeScreen startup stays `<500ms` (`am start -W`) and active playback scrolling maintains 90Hz/120Hz fluidity (`dumpsys gfxinfo`) with new `v2` SQLite indexes active and zero Main Thread DB blocking.

---

## Phase Group C — FIX 21 Playback Engine Reliability, Concurrency Safety & Audio Output Routing Checks (`[UNVERIFIED]`)

### C.1 Real Hardware Output Routing & Dual-Player Handover
- [ ] **Dual-Slot Bluetooth A2DP & Wired/USB-C Route Switching**: Switch output device between Phone Speaker, Bluetooth A2DP headphones, and USB-C/wired headset while a track is actively playing AND again right before/during crossfade handover (`playerSlotA <-> playerSlotB`); confirm the incoming slot outputs on the selected target device cleanly without audio popping, volume jumps, or reverting to speaker.
- [ ] **Bluetooth / Wired Disconnect & Noisy Output Handling**: Unplug wired headphones or disconnect Bluetooth earbuds mid-song; confirm `ACTION_AUDIO_BECOMING_NOISY` pauses playback immediately via `onPermanentPausePlayback`, clears stale preferred routing on both player slots cleanly, updates MediaSession/notification state to Paused, and does NOT auto-resume later upon stray audio focus changes.
- [ ] **Telephony SCO Isolation**: Trigger an incoming/outgoing Bluetooth SCO voice call during playback; verify transient focus loss pauses media cleanly (`AUDIOFOCUS_LOSS_TRANSIENT`), preserves focus registration, and resumes media over A2DP cleanly after call termination without routing media through low-bitrate SCO.

### C.2 Concurrency, Screen-Off & MediaSession Stress Verification
- [ ] **Rapid Control & Crossfade Stress Test**: Rapidly tap Next/Previous, Play/Pause (including pausing mid-crossfade and mid-stream-resolution), and scrub seekbar on slow/unstable cellular networks; verify zero out-of-order track starts, zero auto-play after pause, and clean `MediaSession` metadata/playback-state alignment (`dumpsys media_session`).
- [ ] **Screen-Off Multi-Track Endurance**: Lock screen (`Doze` / screen off) across 5+ consecutive tracks in both Crossfade (`8s`) and Gapless (`0s`) modes on a real device; verify unbroken playback, foreground notification stability (zero notification flicker/re-post storms), and clean AudioTrack recovery behavior.

---

## Phase Group D — FIX 22 Final Queue Intelligence, Language Lock & Strict Stream Identity Hardening Checks (`[UNVERIFIED]`)

### D.1 Extended Language-Locked Queue & Refill Accuracy
- [ ] **Extended Malayalam Queue Consistency & Multiple Refills**: Play an untagged Malayalam romantic seed, a Malayalam movie hit, and an energetic Malayalam Rap seed over 3+ automatic refill cycles (40+ tracks); verify zero Hindi, Tamil, Telugu, English, BGM, or tune-only tracks enter the automatic queue.
- [ ] **Song Radio, Artist Radio & Empty-Refill Persistence**: Launch Song Radio and Artist Radio (including pan-India artists like Sid Sriram on Malayalam tracks); force an empty initial refill or kill/relaunch after language lock settles and confirm session language stays locked without drifting.
- [ ] **Short-Session Duplicate Suppression**: Verify zero equivalent cross-provider (YouTube vs. JioSaavn vs. alternate credits) recording repeats appear across 30+ consecutive tracks while preserving explicit Repeat modes (`ONE`/`ALL`).
- [ ] **Manual Queue Priority & Explicit User Intent**: Insert `Play Next`, `Add to Queue`, mixed-language playlists, and deliberate BGM/instrumental tracks; confirm manual items play in order without altering automatic session language or deleting user-curated entries.

### D.2 Exact Stream Identity, Cache Recovery & Long-Session Stability
- [ ] **Exact Recording & Metadata Parity**: Spot-check displayed title/artist/album/artwork against actual audible audio across Malayalam, Tamil, Hindi, Telugu, and Rap tracks resolved via JioSaavn and YouTube fallback (verifying BGM/karaoke/instrumental substitutes are never played silently).
- [ ] **Crossfade Identity, Pause-During-Prepare & Offline Recovery**: Pause during secondary next-track resolution/buffering and toggle offline/online across queue boundaries; verify incoming track matches exact queued recording identity and offline recovery resumes cleanly with zero stale track hijacking.
- [ ] **Long-Session Performance**: Play 60+ minutes with Smart Autoplay active and verify smooth 90Hz/120Hz scrolling, bounded memory/cache footprint, and zero notification/DB stalls.

---

## Phase Group E — FIX 23 Audio Pipeline & Bluetooth Diagnostics Verification (`[UNVERIFIED]`)

### E.1 Source Quality, Stream Metadata & Eager Slot Telemetry
- [ ] **YouTube / Opus / AAC Format & Quality Classification**: Play a YouTube stream (e.g., `yt_`-prefixed track via Opus WebM or AAC M4A) and open `AudioPipelineDialog` from `FullPlayerSheet` (both right after track start and immediately before/after opening the popup); verify badge and `TRACK INFO` display `"Standard"`/`"HQ"`, true container/codec (`Opus`/`AAC-LC`), real sample rate/channels, and never fabricate `"Hi-Fi"` or `"16-bit PCM"` when lossy/unavailable.
- [ ] **JioSaavn 320 kbps vs 160 kbps Tier Honesty**: Set streaming quality preference to `HIGH` and play both a `320kbps`-backed JioSaavn track and a track without `320kbps` availability; verify `320kbps` vs `160kbps` requested-vs-delivered accuracy and confirm badge labels (`HQ` vs `Standard`).
- [ ] **Local Lossless vs Hi-Res Verification**: Play both a 16-bit / 44.1 kHz local FLAC/ALAC file (`Lossless`) and a 24-bit or 96 kHz local FLAC file (`Hi-Res`), verifying exact sample rate, decoded PCM format (`pcmFormat`), and source-vs-output distinction.
- [ ] **Cold-Boot / Initial Track & Dual-Slot Crossfade Continuity**: Play track 1 on cold start without opening `FullPlayerSheet` first, then trigger Slot A <-> Slot B gapless and 8-second crossfade handovers across different formats (e.g., AAC -> Opus or FLAC -> AAC); verify `DECODER`, `RESAMPLER`, active slot name, and `audioSessionId` match the newly active player immediately with zero stale previous-track values or leaked audio.

### E.2 Decoder, Resampler, DSP, USB DAC, Offload & Bluetooth Hardware Checks
- [ ] **API 29+ Decoder Hardware vs Software Inspection**: Verify real device `MediaCodecInfo` (`isHardwareAccelerated` / `isSoftwareOnly` / `isVendor`) displays truthful decoder classification on AAC/Opus/FLAC tracks without relying on name-prefix guesses.
- [ ] **EQ / Bass / Virtualizer Requested vs Attached States**: Toggle `AudioEffectsController` EQ presets, Bass Boost, and Virtualizer across valid sessions and simulated/unsupported devices; confirm `ATTACHED` vs `FAILED`/`UNSUPPORTED`/`DETACHED` status matches audible processing and DSP `Bit-Exact` honestly reports `"Not Bit-Perfect (DSP Effects Active)"`.
- [ ] **Resampler & System Native Rate Check**: Compare `44.1 kHz` vs `48 kHz` tracks against real device `PROPERTY_OUTPUT_SAMPLE_RATE`, confirming accurate mismatch/resampling indication vs rate-matched mixer pass.
- [ ] **USB DAC Capability Separation**: Connect a USB-C DAC capable of `96 kHz` / `Float32` / `24-bit` while playing a `44.1 kHz` or `48 kHz` stream; confirm `Device Caps` shows DAC hardware capabilities (`96 kHz` etc.) cleanly separated from active stream format and reports `"Android Shared Mixer (No Exclusive USB Driver)"` without false bit-perfect claims.
- [ ] **Bluetooth Codec Diagnostics & Denied Permission Resilience**:
  - Test with Bluetooth `BLUETOOTH_CONNECT` permission **denied**: confirm `BT Codec` shows `"Permission Required"`, playback continues unaffected, and no repeated permission prompts fire.
  - Test with Bluetooth `BLUETOOTH_CONNECT` permission **granted** on SBC / AAC / LDAC / LE Audio headsets: confirm codec diagnostics work without persistent polling loops, `Bit-Exact` truthfully reads `"Not Bit-Perfect (Bluetooth Encoding)"`, and Bluetooth MAC addresses never appear in UI or Logcat.
- [ ] **Offload & Liquid Glass Animation Polish**: Verify hardware offload capability reporting (`AudioManager.isOffloadedPlaybackSupported`), confirm 5-stage Liquid Glass dialog rendering, badge pulse animation lifecycle (pausing cleanly when stopped/backgrounded), and 90Hz/120Hz frame stability with zero background polling loops.

---

## Phase Group F — FIX 24 Equalizer, DSP, ReplayGain & Persistent Audio Effects Verification (`[UNVERIFIED]`)

### F.1 Audible DSP, Preset Mapping & Persistence
- [ ] **Audible 10-Band Float32 EQ & Bass/Width Verification**: Toggle EQ On during active playback and sweep individual faders (`31 Hz`–`16 kHz`), `Bass Boost (~85 Hz)`, and `Stereo Width (M/S)`; verify immediate smooth tonal changes without clicks/zipper noise, and confirm flat/disabled path restores neutral transparent sound.
- [ ] **Device-Native Band Capability Verification (`Device Native` Mode)**: Switch to `Device Native` backend on a physical handset (commonly 5-band Android HAL); verify exact hardware center frequencies/gain bounds render accurately, non-existent 10-band sliders do not appear as broken controls, and presets adapt cleanly via logarithmic interpolation without dropping upper-treble bands.
- [ ] **Custom Preset Save & Persistence Across Restarts**: Adjust sliders, save a custom user preset, set Preamp (`dB`), Bass Boost, Stereo Width, Soft-Knee Peak Guard, and ReplayGain mode (`Track`/`Album`), force-stop and relaunch LofiQ (and reboot handset); verify exact preset, band values, toggle state, and ReplayGain mode restore cleanly without resetting.

### F.2 Headroom, ReplayGain, Dual-Slot Transitions & Output Routes
- [ ] **Preamp, Headroom & Audible Clipping Check**: Combine strong positive EQ boosts (`Bass Boost` / `Deep Bass`) + positive Preamp on loud master tracks; verify `Soft-Knee Peak Guard` prevents harsh digital wrap-around clipping and updates `Protection` / headroom risk state cleanly, then compare with Peak Guard disabled on controlled test audio.
- [ ] **ReplayGain Track vs. Album & Missing Tag Behavior**: Play local FLAC/MP3/Opus files carrying genuine `REPLAYGAIN_TRACK_*`, `REPLAYGAIN_ALBUM_*`, and Opus `R128_*_GAIN` tags alongside untagged streaming tracks; verify consistent track/album loudness leveling, peak-cap compliance, and clear `"Unavailable (No ReplayGain tags)"` status on untagged tracks with zero sudden volume jumps.
- [ ] **Dual-Slot Sync, Gapless & Crossfade Handover (`Slot A <-> Slot B`)**: Play across 5+ consecutive tracks in both Gapless (`0s`) and Crossfade (`8s`) modes—including a crossfade between two ReplayGain-tagged tracks with different gains (`-6 dB` vs `+2 dB`) and live toggling EQ mid-crossfade; verify incoming audio matches EQ/tone before fade-in begins without abrupt loudness/tonality shifts.
- [ ] **Wired, Bluetooth A2DP & USB Audio DSP Stability**: Toggle DSP and switch between Phone Speaker, Wired Headset, Bluetooth LDAC/AAC headphones, and USB DAC (where available); confirm zero audio session leaks, accurate `AudioPipelineDialog` DSP telemetry (`DSP Engine`, `Preamp`, `ReplayGain`, `Protection`, `Session ID`), smooth HomeScreen scrolling (`dumpsys gfxinfo`), and low CPU/memory overhead over a 60+ minute session.

---

## Phase Group G — FIX 25 Download Engine, Offline Playback & Modern Storage Management Verification (`[UNVERIFIED]`)

### G.1 Reliable HTTP Range Transfer, Pause/Resume & Background Recovery
- [ ] **Authorized Track Downloads & Container Preservation**: Download multiple tracks across JioSaavn (`320 kbps` / `160 kbps` M4A/MP3) and YouTube (Opus WebM / AAC M4A) streams; verify actual downloaded throughput, accurate byte progress/speed/ETA (or indeterminate indicator when server omits `Content-Length`), and true container extensions without renaming Opus/AAC as `.mp3`.
- [ ] **Genuine Pause & Resume Across Restarts**: Start multi-MB track downloads, tap Pause mid-transfer, inspect app-private `filesDir/partial_downloads/`, force-stop or reboot device, relaunch LofiQ, and tap Resume; verify interrupted downloads resume cleanly via HTTP `Range` (`If-Range` / `Content-Range`) without duplicating bytes or leaving tasks stuck in `Downloading`.
- [ ] **Large File, Multi-Track Concurrency & Signed URL Expiry**: Enqueue 10+ tracks in a playlist/album download batch; verify bounded `Semaphore(2)` concurrency prevents bandwidth starvation, active audio playback + crossfade + DSP do not stutter, and expired URLs refresh seamlessly without losing compatible partial progress.

### G.2 Network Policy, Scoped Storage & Folder Selection (SAF)
- [ ] **Wi-Fi Disconnection, Cellular Handover & Wi-Fi-Only Gate**: Enable `Settings → Storage → Wi-Fi Only Downloads`, queue downloads on Wi-Fi, disconnect Wi-Fi to switch onto Cellular (`WAITING_FOR_WIFI` pauses automatically), reconnect Wi-Fi (`QUEUED` -> `COMPLETED` auto-resumes cleanly); also verify user-paused items remain `PAUSED` across network transitions.
- [ ] **App Backgrounding & Screen-Off Downloads**: Background LofiQ and lock the screen under battery optimization / Android 14+ foreground `dataSync` notification; verify active queued downloads complete reliably without disrupting LofiQ's `MediaSession` playback service.
- [ ] **SAF Custom Folder Selection, Permission Revocation & Scoped Storage**: Select a custom SD/external folder via `Settings → Storage → Download Folder` (`OpenDocumentTree`), verify new downloads save cleanly inside the SAF folder without moving/deleting existing downloads, revoke folder permission in Android Settings or simulate disconnected storage (`PERMISSION_REVOKED` / `UNAVAILABLE_OR_DISCONNECTED` badge + clear failure without silent fallback), and verify Android Scoped Storage compliance (`IS_PENDING`, zero `MediaStore.DATA`).
- [ ] **Insufficient Storage Capacity Behavior**: Fill device storage near threshold and trigger a large download; verify safe capacity rejection without corrupting existing offline songs or infinite retry loops.

### G.3 Metadata, ReplayGain, Offline Airplane Mode & UI/Perf Safety
- [ ] **Embedded Artwork, Metadata & ReplayGain Tag Preservation**: Inspect completed `.m4a` and `.mp3` files in LofiQ and external system music players; verify accurate title/artist/album/cover art alongside preserved ID3 `TXXX` `REPLAYGAIN_*` tags and untouched WebM/Ogg/FLAC ReplayGain/Opus `R128_*` tags.
- [ ] **Airplane Mode Offline Playback & Position Recovery**: Enable Airplane Mode, cold-start LofiQ, play downloaded tracks from `Library → Downloads`, toggle DSP/EQ and ReplayGain, restart mid-track to confirm position recovery, and verify zero unnecessary network resolver calls.
- [ ] **Safe Cache Clearing, Deletion & Local Music Isolation**: Trigger `Settings → Storage → Clear Cache` while paused `.part` and completed offline tracks exist (confirming neither is deleted); delete individual and all downloads (`Delete Downloaded Songs`), confirming Liked Songs, playlists, listening history, and user-owned Local Music files remain 100% intact.
- [ ] **HomeScreen Fluidity, CPU, RAM & Battery Overhead**: Verify 90Hz/120Hz HomeScreen scrolling (`dumpsys gfxinfo`), low CPU/RAM/battery footprint during concurrent downloads and active DSP playback, with zero main-thread I/O or Performance Mode auto-activation.

---

## Phase Group H — FIX 26 Premium Liquid Glass, Motion & High-Refresh-Rate Rendering Verification [UNVERIFIED]

### H.1 Optical Material Quality, Light/Dark Adaptation & Exported Pill Refraction
- [ ] **Expanded/Compact Bottom Navigation & Active Pill Glass**: Inspect the Bottom Navigation Bar and active tab pill across Light, Dark, and custom accent themes over scrolling Home artwork (`0.33f` FBO downscaling Level A outer capsule + Level B lightweight specular active pill); confirm crisp frosted edge specular highlights, readable contrasting text/icons, zero clipping or recursive capture artifacts, and clean fallback when `PerformanceMode` disables blur/lens.
- [ ] **MiniPlayer, Audio Pipeline Popup & Dialogs/Sheets**: Inspect `MiniPlayer`, `AudioPipelineBadge`, `AudioPipelineDialog`, `GlassDialog`, and `GlassSurface` surfaces across Android API levels; confirm smooth directional bevel/specular rim without harsh bands, dark clipping, or stale backdrop frames during screen rotation and theme changes.

### H.2 Gesture Fluidity, High-Refresh-Rate Frame Pacing & Animation Phase Isolation
- [ ] **60Hz / 90Hz / 120Hz Scroll & Swipe-Dismiss Pacing (`dumpsys gfxinfo`)**: Perform fast Home/Library/Search vertical flings, adaptive Compact ↔ Expanded nav capsule transitions, tab-pill spring drags, and Full Player vertical swipe-dismiss gestures on a 90Hz/120Hz physical device; verify `DisplayRefreshRates` (`FrameTimeline` / `Surface.setFrameRate`) frame alignment, janky frames `< 1%`, and zero composition/layout stalls in `Layout Inspector` recomposition counts.
- [ ] **Shimmer, Wave & Interactive Press Responsiveness**: Observe `LiquidShimmerBox` loading placeholders, `LiquidBufferingWave`, `LiquidPlayPauseButton`, and `GlassButton`/`GlassIconButton` press spring feedback; confirm fluid continuous Draw-phase animation with zero stutter when scrolling simultaneously.

### H.3 Reduced Motion, Thermal/Battery Efficiency & App-Background Suspension
- [ ] **System Reduced Motion Compliance (`Animator duration scale = 0`)**: Toggle Developer Options → `Animator duration scale = Animation off`, relaunch or foreground LofiQ; verify `LocalReducedMotionEnabled` switches nav capsules, tab pills, play/pause springs, shimmer/wave motion, `AmbientAppAtmosphere`, and `AudioPipelineBadge`/`AudioPipelineDialog` pulses to calm immediate snaps without broken layouts.
- [ ] **Background & Full-Player Lifecycle Power Profile**: Open Full Player and background the app (`Home` button / screen off) while measuring GPU/CPU activity; confirm `AmbientAppAtmosphere` and root `MainScreen` backdrop recording suspend immediately on `FullPlayer` open and `ON_STOP`, resuming seamlessly on `ON_START` with zero frozen visual artifacts.

---

## Phase Group I — FIX 27 Advanced Search, Multi-Entity Discovery & Synchronized Lyrics Verification [UNVERIFIED]

### I.1 Search Input, Multilingual Discovery, Suggestions, Pagination & Offline Search
- [ ] **Search Input Responsiveness & Debounce**: Type rapidly in `SearchScreen`, edit mid-flight, and verify smooth keyboard/UI responsiveness with zero stutter and no stale responses overwriting newer queries (**Search input responsiveness** / **Search cancellation**).
- [ ] **Malayalam Native-Script & Romanized Queries**: Search native-script Malayalam songs (`മലരേ`), Romanized Malayalam titles with transliteration variants (`Karmukilin` / `Kaarmukilin`), plus **Tamil / Hindi / Telugu** vocal queries (**Malayalam native-script queries**, **Romanized Malayalam queries**, **Tamil/Hindi/Telugu queries**).
- [ ] **Songs / Albums / Artists / Playlists Navigation & Multi-Entity Cards**: Switch across `All`, `Songs`, `Albums`, `Artists`, and `Playlists`, verify genuine Top Result cards & circular artist portraits (`ArtistAvatar` fallback without track thumbnails), and open genuine album, artist, and playlist detail screens (**Songs/Albums/Artists/Playlists navigation**).
- [ ] **Search Suggestions, Recent Searches & Conservative Corrections**: Verify live suggestion chips, rich **Recent Searches** (artwork/title/artist rows, individual delete & `Clear all`, persistent across relaunch), pagination (`Load more songs`), and exact-recording playback identity when tapping results (**Search suggestions**, **Recent searches**, **Exact recording playback from Search**).
- [ ] **Offline Search & Optional Voice Search**: Disable Wi-Fi/Cellular and verify `Offline mode` shows matching Downloads/Local Music with `"Available offline"` vs `"Cached metadata • Requires internet"` badges without blocking errors (**Offline search**). Tap the mic button (if system Speech Recognizer exists) and confirm prompt-gated recognition populates editable query cleanly (**Optional Voice Search**).

### I.2 Synchronized Lyrics, Word Sync, Offsets, Translation, Embedded & Share Cards
- [ ] **Line-Synchronized & Genuine Word-Synchronized Lyrics**: Play tracks with BetterLyrics TTML word sync and LRCLIB/Kugou line sync; verify highlight precision across active line & word sweeps, pause/resume sync fidelity, and clean state reset on rapid track changes (**Line-synchronized lyrics**, **Genuine word-synchronized lyrics**, **Lyrics pause/resume**, **Rapid track changes**).
- [ ] **Lyrics Seeking, Timing Adjustment & Crossfade Handover**: Tap synced lyric lines while playing or paused to confirm exact seek & preserved intent; adjust sync offset (`-0.25s` / `+0.25s` / `Reset`) and verify persistence on track revisit; test lyrics handover across active crossfade (**Lyrics seeking**, **Lyrics timing adjustment**, **Crossfade lyrics handover**).
- [ ] **Manual Lyrics Scrolling, Reduced Motion & Translation**: Drag the lyrics list mid-playback to confirm auto-scroll pauses without fighting the gesture and `"Resume Sync"` restores focus; enable Developer Options `Animator duration scale = 0` to confirm immediate motion compliance; trigger `Translate`, verify original + translated alignment, then restore `Original` (**Manual lyrics scrolling**, **Reduced-motion behaviour**, **Translation where supported**).
- [ ] **Embedded Offline Lyrics & Lyrics Sharing**: Play local MP3/M4A/FLAC/Ogg files containing ID3 `USLT`/`SYLT`, `©lyr`, or Vorbis `LYRICS`/`SYNCEDLYRICS` tags in Airplane Mode and confirm read-only offline sync (**Embedded offline lyrics**); enter Share Card selection (1–6 lines) and verify rendered PNG shares via Android system sheet (**Lyrics sharing**).

### I.3 Concurrent Workload & 120Hz UI Telemetry
- [ ] **Lyrics During Active DSP Playback & Background Downloads**: Keep synced/word-synced lyrics open while adjusting 10-band Float32 EQ/ReplayGain and downloading queued tracks simultaneously; confirm zero audio glitches and uninterrupted lyric updates (**Lyrics during DSP playback**, **Lyrics during background downloads**).
- [ ] **HomeScreen / Search Responsiveness, 120Hz Rendering & Resource Stability**: Profile Search/Lyrics transitions (`dumpsys gfxinfo`, 90Hz/120Hz `FrameTimeline`, `dumpsys meminfo`, CPU profiler); confirm janky frames `< 1%`, zero unbounded memory growth, and zero root recomposition spikes (**HomeScreen and Search responsiveness**, **120Hz rendering behaviour where supported**, **CPU and memory stability**).

---

## Phase Group J — FIX 28 Consolidated Architecture, Accessibility, Memory & Performance Benchmarks (FIX 30 Sign-Off)

### J.1 Cold Startup & Memory Stability Protocol
- [ ] **Cold Start Latency (`am start -W com.sargamify.app/.MainActivity`)**: Record `TotalTime` and time-to-populated HomeScreen cached UI (`target < 500ms` cached render, zero full-screen spinner over cached shelves, playback session restored **paused**).
- [ ] **Extended 30-Minute Playback + Crossfade + Prefetch Memory Benchmark (`dumpsys meminfo com.sargamify.app`)**: Stream/skip 25+ tracks with artwork loading, lyrics, queue refills, and 3 concurrent download cancel/resume actions; verify Java Heap / Native Heap stabilizes with zero monotonic growth (`prefetchedArtworkUrls`, OkHttp connections, and download mutex maps bounded).
- [ ] **StrictMode / Disk-on-Main Verification**: Enable Android Developer StrictMode (`detectNetwork`, `detectDiskReads`, `detectDiskWrites`) on Debug smoke pass; confirm zero `NetworkOnMainThread` (including Lyric Share Card generation on `Dispatchers.IO`) and zero `StrictMode` audio-thread violations.

### J.2 Accessibility, TalkBack & Large Font-Scale Audit
- [ ] **TalkBack Complete Navigation & Media Controls**: Enable TalkBack on physical device and navigate **BottomNavBar** tabs (`Home | Library | Search` announced as Tab + Selected), **MiniPlayer** (Play/Pause/Next + buffering label), **FullPlayerSheet** (Collapse Pill button, Prev/Play-Pause/Buffering/Next, Bottom Queue button fallback), **SongRow** favorites (`Add to favorites` / `Remove from favorites`), **Settings** Switch/Radio rows (single focus per row), **Equalizer** faders/knobs/Preamp (`ProgressBarRangeInfo` & `%` / `dB` announcements + volume-key/swipe increments), and **Seekbars**.
- [ ] **Large Display & Text Scaling (`Font Size = Largest` / `1.3x–1.5x` + `Display Size = Large`)**: Inspect Home `Recently Played` tiles, `AlbumCard` / `CompactSongRowCard`, `SearchSettings`, `Onboarding` modal (`Continue`, `Get Started`, `Skip Artists`, language filter chips), and `Equalizer` dB badges; verify zero truncated buttons, zero overlapping labels, and comfortable touch targets (`>= 44–48dp`).

### J.3 Cross-Feature Stress & Release Readiness Gate
- [ ] **Simultaneous Crossfade + 10-Band Float32 DSP/Opus R128 + HTTP 206 Range Downloads + Synced Lyrics**: Play Opus/AAC tracks through 10-band EQ + ReplayGain Track/Album mode while crossfading into the next track, actively downloading/pausing/canceling queued tracks on cellular/Wi-Fi handoff, and viewing word-synced lyrics; verify zero audio dropouts, instant cancel stop (`Call.cancel()`), zero ghost resurrected downloads, and smooth UI pacing (`< 1%` janky frames via `dumpsys gfxinfo com.sargamify.app framestats`).
- [ ] **FIX 29 & FIX 30 Production Release Sign-Off**: After live `app/google-services.json`, release keystore verification, V1/V2/V3 `apksigner` checks, `scripts/validate_release_artifacts.mjs`, and `scripts/verify_dual_deployments.mjs`, execute OTA update download + SHA-256 verification cleanly without disrupting active playback.

---

## Phase Group K — FIX 29 Infrastructure, Firebase, Release Signing & OTA Verification (FIX 30 Sign-Off)

> [!IMPORTANT]
> Strictly distinguish **Debug APK** vs **Signed Release APK** vs **Existing-User In-Place Upgrade**:
> - A Debug-signed APK **cannot** upgrade in-place over an existing release-signed app using `com.sargamify.app` (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).
> - Do **NOT** uninstall or clear existing user data merely to mask a signing mismatch during QA; use an isolated secondary device or document key transition (`CN=Android Debug` `dadc5f54...` -> production `62:31:BD:...`) explicitly before installing.

### K.1 Authentic Firebase, Auth, FCM & Cloud Sync Verification
- [ ] **Authentic Firebase Initialization**: Verify signed APK built with authentic `app/google-services.json` initializes Firebase (`FirebaseApp`, `FirebaseAppCheck`) without `Default FirebaseApp failed` or invalid API key errors.
- [ ] **YouTube Music / Spotify Auth & Encrypted Credentials**: Verify WebView sign-in (`LoginDialog`, `SpotifyLoginDialog`), session persistence across cold reboots (`AndroidKeyStoreAesGcmCipher`), and zero plaintext tokens on backup inspection; test anonymous/Firebase Auth startup for Listen Together.
- [ ] **FCM Lifecycle & Notifications**: Verify FCM registration token creation & encrypted persistence in `SecureCredentialStore` (zero tokens printed in Logcat), authorized test push payload (`catalog_updated` / `app_update`) receipt in background/foreground, and safe `POST_NOTIFICATIONS` denial behavior.
- [ ] **Cloud Sync & Existing-User Database Preservation**: Verify favorites/playlists sync cleanly without overwriting valid `Music/LofiQ` local download paths (`local_download` rows preserved) and verify schema `v2` Room migration/startup on existing user data.
- [ ] **Listen Together & Staged Firestore Rules**: Verify live host room creation (`SRG-XXXXXXXX`), guest join by exact code, live playback sync/reactions, leave decrement, and confirm Firebase App Check telemetry (monitoring mode first so sideloaded APK behavior is verified before any enforcement!).

### K.2 Signed Release R8 & Production Signing Compatibility
- [ ] **Cryptographic Signing Verification**: Run `apksigner verify --verbose --print-certs` against the consolidated Release APK; confirm **V1 = true, V2 = true, V3 = true**, `!CN=Android Debug`, and exact certificate SHA-256 `62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11`.
- [ ] **R8 Full Runtime Verification**: Launch signed Release APK (`isMinifyEnabled = true`, `isShrinkResources = true`); exercise Cold Startup, Home/Library/Search/Lyrics tabs, Hilt WorkManager background workers (`BackgroundSyncWorker`, `TrackDownloadWorker`, `AppUpdateWorker`), Float32 DSP `LofiQDspAudioProcessor`, `AudioPipelineDialog`, Room serialization/deserialization, and `@JavascriptInterface` Spotify bridge without `NoSuchMethodError` or missing-class runtime crashes.

### K.3 OTA Validation, CDN Revalidation & Loop Prevention
- [ ] **Artifact & Dual-CDN Parity**: Run `EXPECT_PRODUCTION_KEY=true node scripts/validate_release_artifacts.mjs` and `node scripts/verify_dual_deployments.mjs`; verify identical `versionCode`, `versionName`, `SHA-256`, `Cache-Control: public, max-age=0, must-revalidate` (`/downloads/LofiQ.apk`), and `Cache-Control: no-cache, no-store, must-revalidate` (`/version.json`) across Vercel and Netlify.
- [ ] **OTA Signature, Downgrade & Redirect Protection**: Test `AppUpdateManager` update check & download against controlled HTTPS staging endpoint; verify untrusted redirect rejection, corrupted SHA-256 rejection, equal/older `versionCode` rejection (no infinite update loop!), and valid newer signed APK handoff cleanly to Android PackageInstaller without resetting active music playback.




