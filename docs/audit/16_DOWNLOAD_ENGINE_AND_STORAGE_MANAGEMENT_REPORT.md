# LofiQ Music — FIX 25: Professional Download Engine, Offline Playback & Modern Storage Management

- **Phase**: FIX 25
- **Date**: 2026-12-06
- **Project**: LofiQ Music (`com.sargamify.app`, Apache-2.0)
- **Status**: Automated Build, Unit, Integration & Regression Suites Verified; Physical-Device Checks Deferred to `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md` Phase Group G

---

## 1. Original Audit Findings & Confirmed Root Causes

Cross-referencing `docs/audit/LOFIQ_COMPLETE_COMPETITIVE_AUDIT.md`, `06_PERFORMANCE_AND_ARCHITECTURE_AUDIT.md`, `07_MISSING_FEATURES_AND_IMPROVEMENT_ROADMAP.md`, `10_SECURITY_HARDENING_IMPLEMENTATION_REPORT.md`, and `11_DATABASE_MIGRATION_AND_DATA_PROTECTION_REPORT.md` against the pre-FIX-25 source files (`TrackDownloadManager.kt`, `PlaybackEngine.kt`, `AudioTagEmbedder.kt`, `OfflinePlayabilityChecker.kt`, `DownloadNotificationHelper.kt`, `LibraryScreen.kt`, `SettingsScreen.kt`):

1. **In-Memory Queue Loss & Cache-Directory Partial Fragility**:
   - `TrackDownloadManager` stored `pendingDownloads` solely in a heap `ConcurrentHashMap`; process death dropped queued/waiting items completely or left `.part` files orphaned inside `context.cacheDir` (exposed to system cache eviction and `Clear Cache`).
2. **Single-GET Transfer Without Chunked `Range` / Validator Safety**:
   - Downloads previously issued unchunked single `GET` transfers, lacked `512 KB` chunked Range requests with `If-Range` (`ETag` / `Last-Modified`), lacked strict `Content-Range` start/end/total verification, lacked `416` full-length verification vs reset, lacked `Retry-After` handling on `429`/`503`, and did not expose genuine Pause/Resume controls cleanly serialized per track ID.
3. **Hardcoded `.m4a` / `AUDIO_MP4` Assumptions**:
   - `TrackDownloadManager.buildDisplayFileName`, `OfflinePlayabilityChecker`, and `PlaybackEngine.resolveMediaItemForSong` previously assumed every downloaded file ended with `.m4a` and set `MimeTypes.AUDIO_MP4`, breaking or mislabeling WebM/Opus, MP3, Ogg, and FLAC streams.
4. **Weak Integrity Gate (`> 10_000L` Byte Heuristic Only)**:
   - Files over 10 KB could pass even when containing HTML/JSON error pages, truncated transfers, or invalid binary headers.
5. **Deprecated `MediaStore.DATA` & Incomplete Scoped Storage / SAF Customization**:
   - `TrackDownloadManager.getFilePathFromContentUri` still queried deprecated `MediaStore.Audio.Media.DATA`, and users had no Settings UI or SAF (`OpenDocumentTree`) persistable custom folder selection, Wi-Fi-only download gate, or independent Download Quality control.
6. **ID3 Tag Frame Stripping Risk**:
   - `AudioTagEmbedder.embedMp3Metadata` jumped cleanly over `oldId3Size` when rebuilding ID3v2.3 headers, discarding pre-existing ID3 frames such as `TXXX` ReplayGain tags (`REPLAYGAIN_TRACK_GAIN`, `REPLAYGAIN_ALBUM_GAIN`).

---

## 2. Competitive Reference Research Summary

- **BitChord** (`https://github.com/kushagrasinghx/BitChord`, inspected revision `a085ac6fa7690f017f10ad49a22992c68061cd5f`):
  - `Downloader.kt`, `ChunkedDataSource.kt`, `DownloadService.kt`, `DownloadStore.kt`: bounded `512 KB` byte-range chunking for CDN transfer reliability without parallel request storms, persistent queue tracking, explicit foreground transfer lifecycle, and HTTP response validation.
- **LastWave Native** (`https://github.com/Clash-Projects/LastWave-Native`, inspected revision `b340900b3f1c47f277be643053af2a1063ea4a5d`):
  - `SafTreeFiles.kt`, `AudioTagWriter.kt`, `TrackDownloadManagerStorage.kt`, `TrackDownloadManager.kt`: native `DocumentsContract` SAF tree folder management (`OpenDocumentTree` persistable permissions, availability/permission diagnostics), safe non-mutating format handling for WebM/Ogg/FLAC containers, and atomic temp-to-destination finalization.

All FIX 25 implementations in LofiQ were written independently in Apache-2.0 Kotlin with zero GPL source code copied.

---

## 3. Architecture & Implemented Subsystems

| Subsystem | Implementation Files | Key Invariants Enforced |
| --- | --- | --- |
| **HTTP Range Transfer Engine** | `app/src/main/java/com/lofiq/data/download/HttpRangeTransferEngine.kt` | Bounded `512 KB` chunked `Range` requests, `If-Range` (`ETag` / `Last-Modified`), strict `Content-Range` validation, HTTP `200` reset-from-zero (never append), HTTP `416` honest completion vs restart, `401/403/410` expiry signal, `404` permanent error, `429/503` `Retry-After` classification, EMA transfer speed & ETA / indeterminate length support, cooperative Pause/Cancel/Supersession checks |
| **Recovery Policy** | `app/src/main/java/com/lofiq/data/download/DownloadRecoveryPolicy.kt` | `parseContentRangeHeader`, `parseRetryAfterMs`, `isRepresentationCompatible` (codec, container, bitrate, total size checks prior to partial resume), deterministic partial naming, bounded network wait decisions |
| **Persistent Queue Store** | `app/src/main/java/com/lofiq/data/download/DownloadPersistenceStore.kt` | Atomic JSON persistence in `filesDir/downloads_meta/queue_state_v1.json`; partial bytes strictly isolated in `filesDir/partial_downloads/` (never `cacheDir`); cold-boot state recovery resetting interrupted active states (`DOWNLOADING`/`RESOLVING`/`VERIFYING` -> `QUEUED`/`PAUSED`/`WAITING_FOR_WIFI`) reconciled against filesystem `.part` length; auth `streamHeaders` stripped before disk flush |
| **Integrity Verification** | `app/src/main/java/com/lofiq/data/download/AudioContainerIntegrityValidator.kt` | Magic-byte container detection (`M4A`, `MP3`, `WEBM`, `OGG`, `FLAC`), HTML/XML/JSON/text error payload rejection even above 10 KB, exact expected size vs truncation rejection, minimum size guard, optional `MediaExtractor` audio-track check (`SUPPORTED_EXTENSIONS`: `m4a`, `mp3`, `webm`, `ogg`, `flac`, `opus`, `aac`) |
| **Modern Storage & SAF** | `app/src/main/java/com/lofiq/data/download/SafDownloadStorage.kt` | Zero deprecated `MediaStore.Audio.Media.DATA` queries; native `DocumentsContract` SAF folder inspection (`SafFolderStatus`), persistable URI grant/revoke handling, staged SAF document commit without clobbering existing tracks, `MediaStore` `IS_PENDING` atomic commit on API 29+, `StatFs` capacity check with 10 MB safety headroom + JVM stub safety |
| **Orchestration & Concurrency** | `app/src/main/java/com/lofiq/data/download/TrackDownloadManager.kt`, `TrackDownloadWorker.kt`, `DownloadNotificationHelper.kt` | `Semaphore(2)` bounded concurrency, per-song serialization `Mutex` + monotonic `activeJobTokens` preventing rapid Pause->Resume dual-writer races, bounded `MAX_URL_REFRESH_ATTEMPTS = 2` on expired URLs, duplicate request coalescing, WorkManager `ExistingWorkPolicy.KEEP` `foregroundServiceType="dataSync"` support, throttled/indeterminate progress notifications |
| **Metadata & ReplayGain Safety** | `app/src/main/java/com/lofiq/data/download/AudioTagEmbedder.kt` | Preserves existing ID3v2.3/v2.4 frames (including `TXXX` `REPLAYGAIN_*` tags) when updating `TIT2`/`TPE1`/`TALB`/`APIC`; avoids mutating WebM/Ogg/FLAC containers so Vorbis/Opus `R128_*` & ReplayGain headers remain untouched |
| **Offline Playback & Checkers** | `PlaybackEngine.kt` (`resolveMediaItemForSong`), `OfflinePlayabilityChecker.kt` | Multi-container probe across `SUPPORTED_EXTENSIONS` and dynamic `mimeTypeForPathOrUri` resolution (`audio/mp4`, `audio/mpeg`, `audio/webm`, `audio/ogg`, `audio/flac`, or `null` for `content://` Media3 extractor probing) |
| **Preferences, Settings & Downloads UI** | `LofiQPreferences.kt`, `Repositories.kt`, `SettingsCatalog.kt`, `SettingsViewModel.kt`, `SettingsScreen.kt`, `LibraryViewModel.kt`, `LibraryScreen.kt`, `SongContextMenuSheet.kt`, `FullPlayerSheet.kt` | Independent `downloadQuality`, `downloadWifiOnly`, `downloadSafTreeUri` (`OpenDocumentTree` + Reset), `downloadAutoResume` preferences; `Clear Cache` strictly isolated from partial/completed downloads; `DownloadsScreen` queue panel with progress/speed/ETA and accessible 48dp Pause/Resume/Retry/Cancel controls |

---

## 4. Verification Summary

### Compilation (`compileDebugKotlin` & `compileReleaseKotlin`)
- Command: `.\gradlew.bat :app:compileDebugKotlin :app:compileReleaseKotlin --no-daemon` (with transient `app/google-services.json.example` copy removed cleanly in `finally`).
- Result: **BUILD SUCCESSFUL** across both Debug and Release Kotlin targets (`app/google-services.json` verified absent afterwards).

### Unit, Integration & Security Regression Results (`testDebugUnitTest` & `testReleaseUnitTest`)
- **Debug (`testDebugUnitTest`)**: `532` total — **`523` passed**, **`0` failed**, **`9` skipped** (the 9 pre-existing live external provider/network probe tests in `LiveRecommendationQualityAuditTest`, `LiveQueueRecommendationAuditTest`, `LiveResolverDiagnosticsExecutionTest`, `LiveResolverVerificationTest`, `YouTubeClientTest`, `YouTubeStreamExtractorRegressionTest`, and `InnerTubeClientProbeTest`).
- **Release (`testReleaseUnitTest`)**: `532` total — **`523` passed**, **`0` failed**, **`9` skipped**.
- **Focused FIX 25 & Related Suites Observed**:
  - `Fix25DownloadArchitectureAndIntegrityTest`: **7 / 7 passed**
  - `Fix25HttpRangeIntegrationTest` (isolated `127.0.0.1` `ServerSocket` HTTP/1.1 integration suite verifying SHA-256 fixture equality): **12 / 12 passed**
  - `DownloadNotificationTest`: **10 / 10 passed**
  - `AudioTagEmbedderTest`: **4 / 4 passed**
  - `SettingsScreenTest`: **9 / 9 passed**
  - `DatabaseMigrationAndSafetyTest`: **10 / 10 passed**
  - `Fix24DspMathAndReplayGainTest`: **10 / 10 passed**
  - `Fix24EffectsControllerAndPersistenceTest`: **6 / 6 passed**
  - `Fix23AudioPipelineAndBluetoothDiagnosticsTest`: **7 / 7 passed**
  - `Fix22QueueAndStreamIdentityHardeningTest`: **8 / 8 passed**
  - `Fix21PlaybackConcurrencyAndRoutingTest`: **7 / 7 passed**
  - `PerformanceRegressionInvariantTest`: **6 / 6 passed**
  - `node test/firestore_rules_test.js`: **60 / 60 passed**

---

## 5. Known Limitations & Deferred Physical-Device Checks

1. **Firebase Configuration**: Authentic `app/google-services.json` remains intentionally untracked/absent in this workspace (`app/google-services.json.example` used strictly transiently inside Gradle `try ... finally`).
2. **Android Framework Scoped Storage / MediaExtractor / Real Provider Throughput**: Plain JVM unit tests exercise `MediaExtractor` stubs and loopback `127.0.0.1` TCP sockets (`allowLoopbackHttpForTest` restricted strictly to localhost tests). Real Android 8–15 `MediaStore`, `DocumentsContract` SAF UI grants across OEM providers, Android 14+ foreground `dataSync` Doze transitions, hardware decoder `MediaExtractor` checks, and live CDN throttling/throughput verification are deferred to **Phase Group G** in `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md`.
3. **Remuxing Scope**: No FFmpeg or native remuxing libraries were added; container preservation relies on clean original container retention (`AudioContainerIntegrityValidator`). Any future muxer expansion should be proposed separately.
