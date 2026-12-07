# Open-Source License & Implementation Compatibility Analysis (`08_LICENSE_AND_COMPATIBILITY_ANALYSIS.md`)

> **Disclaimer**: Technical licensing analysis based on verified repository `LICENSE` files and source headers (`[SOURCE VERIFIED]`). Formal commercial/legal distribution decisions involving license compatibility require qualified legal counsel.

---

## 1. Verified Repository Licenses (`[SOURCE VERIFIED]`)

| Repository | Inspected Commit SHA | License File | SPDX Identifier | Copyleft / Permissive | Third-Party Embedded Licensing Notes Observed |
|---|---|---|---|---|---|
| **LofiQ Music** | Local tree (`HEAD` `10835fdd`) | `LICENSE` | **Apache-2.0** | **Permissive** (with patent grant & notice preservation) | Vendors `Kyant0/backdrop v2.0.0` (`app/src/main/java/com/lofiq/ui/backdrop/`), which is also **Apache-2.0** (`[SOURCE VERIFIED]`: compatible cleanly with LofiQ's Apache-2.0 license). **Check required**: `AudioPipelineDialog`/`LiquidGlass` concepts share visible design heritage with public documentation in `QUEUE_MANAGEMENT_ARCHITECTURE.md` ("Studied public GPL-3.0 repositories independently — no GPL code copied into LofiQ"). |
| **BitChord** | `a085ac6f` | `LICENSE` | **GPL-3.0** | **Strong Copyleft** | Vendors `Kyant0/backdrop v2.0.0` (Apache-2.0, `RuntimeShader.kt:1-9`) + integrates glue adapted from `EchoMusic` (**GPL-3.0**, `LiquidGlass.kt:4-6`) + AndroidX Media3 FFmpeg Java bindings (Apache-2.0, `FfmpegAudioDecoder.java`) alongside FFmpeg native decoder builds (LGPL/GPL depending on codec flags). |
| **LastWave Native** | `cd8b5560` | `LICENSE` | **GPL-3.0-only** | **Strong Copyleft** | Headers explicitly state `SPDX-License-Identifier: GPL-3.0-only` (`NativeProcessingAudioSink.kt:4`); bundles `org.jellyfin.media3:media3-ffmpeg-decoder` (GPL/LGPL depending on Jellyfin build config) & `com.kyant.backdrop` (Apache-2.0). |
| **SuvMusic** | `7f1bba8b` | `LICENSE` | **GPL-3.0** | **Strong Copyleft** | Uses Compose/Ktor/Room/Hilt (Apache-2.0), NewPipeExtractor (`GPL-3.0-or-later` transitive in `:extractor`/`:composeApp`), ACRA (Apache-2.0), native `suvmusic_native` C++. |

---

## 2. License Compatibility Matrix for Proposed Future LofiQ Improvements

Because **LofiQ Music is licensed under Apache-2.0**, it is **incompatible with directly copying GPL-3.0 source code** from BitChord, LastWave-Native, or SuvMusic unless LofiQ itself were relicensed (or dual-compatible terms obtained from copyright holders, and even Apache-2.0 → GPL-3.0 is one-way: GPL-3.0 code cannot be distributed under Apache-2.0!).

| Feature / Reference Concept | Source Repo & License | Direct Copy Allowed Under LofiQ Apache-2.0? | Compatible Independent Strategy for LofiQ |
|---|---|---|---|
| **Self-repairing `EncryptedSharedPreferences` + Fail-Closed Store** | BitChord `EncryptedPrefs.kt` (GPL-3.0) | **NO** (GPL-3.0) | **Clean-room independent implementation** using AndroidX `security-crypto` (`Apache-2.0`) or Android `KeyStore` `KeyGenParameterSpec` + Jetpack DataStore (`Apache-2.0`). Zero license issues. |
| **USB Bit-Perfect `AudioSink` / Output Policy** | BitChord `BitPerfectAudioSink.kt` (GPL-3.0) | **NO** (GPL-3.0) | **Clean-room independent implementation** against Media3 `AudioSink` & Android 13+ `AudioManager.getDirectPlaybackSupport()` / `AudioTrack` APIs (Android SDK / Apache-2.0). |
| **Audio Pipeline Verdicts & `BluetoothCodecStatus` UI** | BitChord `AudioOutputStatus.kt` / `AudioPipelineDialog.kt` (GPL-3.0) | **NO** (GPL-3.0) | Independently inspect Android `BluetoothA2dp` / `BluetoothCodecStatus` and `AudioDeviceInfo` APIs inside LofiQ's existing `AudioPipelineMonitor.kt`. |
| **`Kyant0/backdrop` AGSL Liquid Glass** | Upstream `Kyant0/backdrop` (**Apache-2.0**) | **YES** (from upstream Apache-2.0) | **Already integrated in LofiQ** (`ui/backdrop/`, preserving upstream Apache-2.0 copyright & attribution headers). |
| **`512 KB` Chunked `googlevideo` Range Fetching** | BitChord `ChunkedDataSource` / LastWave `InnerTubeX` (GPL-3.0) | **NO** (GPL-3.0) | Independently implement bounded HTTP `Range` request chunking inside Media3 `DataSource` / `TrackDownloadManager` (`OkHttp` Apache-2.0). Note: avoid `NewPipeExtractor` (GPL-3.0) in Apache-2.0 apps! |
| **Parametric EQ / ReplayGain / `DynamicsProcessing`** | LastWave `NativeProcessingAudioSink.kt` / `AutoEq` (GPL-3.0) | **NO** (GPL-3.0) | Use standard Android `DynamicsProcessing` API (API 28+) or independent Media3 `BaseAudioProcessor` (`Float32` biquad filters + ReplayGain tag parser) under Apache-2.0. |
| **FFmpeg Media3 Decoder (`jellyfin-media3-ffmpeg`)** | BitChord / LastWave | **CAUTION / LEGAL REVIEW** | Jellyfin's prebuilt `media3-ffmpeg-decoder` may enable GPL/non-free codecs; building Media3 FFmpeg extension with LGPL-only configuration (no `--enable-gpl` / `--enable-nonfree`) requires strict dynamic/relink compliance check. |
| **SponsorBlock Public API / Last.fm API / LrcLib API** | Protocol / API specs (SuvMusic / LastWave) | **N/A (Web APIs)** — do not copy client wrappers | Independently implement typed Retrofit/OkHttp clients against documented REST endpoints (`sponsor.ajay.app`, `ws.audioscrobbler.com`, `lrclib.net`). |
| **`compose-stability.conf` & Baseline Profile** | Android / Compose Compiler standard config | **YES** (standard configuration patterns) | Independently declare stable stdlib collections (`kotlin.collections.*`) & generate macrobenchmark Baseline Profile via AndroidX (`Apache-2.0`). |

> **Actionable Compliance Rule**: Keep LofiQ cleanly Apache-2.0 by treating BitChord, LastWave-Native, and SuvMusic strictly as **architectural behavior references**, never copying files, helper functions, regex tables, shaders (except Apache-2.0 `Kyant0/backdrop` from upstream), or GPL-3.0 libraries (`NewPipeExtractor`). Flag any prebuilt FFmpeg native `.so` addition for formal legal review prior to inclusion.
