# 08 — Downloads Engine, Offline Playback & Storage QA (`LOFIQ FIX 30 Consolidated`)

## 1. Critical P0 Download Crash & P1 URL Security Hygiene Fixed

- **F30-01 (P0 WorkManager Android 14+ Crash)**: Fixed missing `<service android:name="androidx.work.impl.foreground.SystemForegroundService" android:foregroundServiceType="dataSync" tools:node="merge" />` in [`AndroidManifest.xml`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/AndroidManifest.xml). Re-verified cleanly on both Debug and R8 Benchmark (`LofiQ-FIX30-Benchmark-QA.apk`):
  - `TrackDownloadWorker` completed `Malare - Vijay Yesudas.m4a` (`6,070,485` bytes, `Worker result SUCCESS`, `WM-SystemFgDispatcher: Started foreground service ... SystemForegroundService`) alongside earlier `Theerame` (`9,983,110` bytes) with zero crashes.
- **F30-09 (P1 Download Queue Security Hygiene)**: Audited `DownloadPersistenceStore.saveAll` and found raw signed CDN `streamUrl`s (`sig=`/`token=`/`ip=`) were persisted to `files/downloads_meta/queue_state_v1.json` for queued/paused/failed items. Fixed [`DownloadPersistenceStore.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/data/download/DownloadPersistenceStore.kt) to scrub `streamUrl = null` on disk writes and reloads (resume re-resolves via `ResolverManager` + checks `isRepresentationCompatible`) and updated [`Fix25DownloadArchitectureAndIntegrityTest.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/test/java/com/lofiq/data/download/Fix25DownloadArchitectureAndIntegrityTest.kt).

## 2. Scoped Storage Integrity, Library & Local Music Integration

- **Verified On-Device Output Files (`/sdcard/Music/LofiQ/`)**:
  - `Theerame - Sushin Shyam , K. S. Chithra & Sooraj Santhosh.m4a` (`9,983,110` bytes)
  - `Malare - Vijay Yesudas.m4a` (`6,070,485` bytes)
- **`Library -> Downloads` (`LofiQ-FIX30-Benchmark-QA.apk`)**: `OFFLINE • 3 TRACKS • 14 MIN`, displaying downloaded *Malare* and *Theerame* tracks, offline header actions, and contextual `Library` compact button.
- **`Settings -> Storage`**: `Download Quality`, `Wi-Fi Only Downloads`, `Download Folder`, `Clear Cache`, and `Delete Downloaded Songs` verified cleanly (`512 KB` chunked Range, partial `.part` recovery, and ID3/Vorbis loudness tag preservation covered by `20` unit/integration tests).

## 3. Airplane Mode Offline Playback Verification (`LofiQ-FIX30-Benchmark-QA.apk`)

- Enabled system Airplane Mode (`cmd connectivity airplane-mode enable`), force-stopped and cold-launched LofiQ:
  - Cold Home immediately rendered cached offline state + `You're offline` / `Listen Offline` CTA (`[505,358][710,402]`).
  - Played downloaded *Malare* in Airplane Mode -> `PlaybackState {state=PLAYING(3), position=0, buffered position=45441, metadata=Malare, Vijay Yesudas, Premam}` cleanly without online network dependency, then restored connectivity via `cmd connectivity airplane-mode disable`.
- **Remaining Edge Cases (`NOT TESTED` on hardware)**: Physical SD card unmount/disconnect during active SAF download and full near-zero disk capacity fill test (`NOT TESTED`; core guard logic verified in `SafDownloadStorage` / unit tests).
