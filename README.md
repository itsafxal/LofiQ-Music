<div align="center">

<img src=".github/assets/banner_animated.svg" alt="LofiQ Banner" width="100%" />

<br/><br/>

[![Version](https://img.shields.io/badge/Release-LofiQ%20V2.0.0%20%28Code%2075%29-38bdf8?style=for-the-badge&logo=android&logoColor=white)](https://github.com/itsafxal/LofiQ-Music/releases)
[![Build Status](https://img.shields.io/badge/Unit%20Tests-184%2F184%20Passing-22c55e?style=for-the-badge&logo=checkmarx&logoColor=white)](https://github.com/itsafxal/LofiQ-Music/actions)
[![Firestore Rules](https://img.shields.io/badge/Firestore%20Rules-60%2F60%20Verified-a855f7?style=for-the-badge&logo=firebase&logoColor=white)](firestore.rules)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.0-7f52ff?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Target SDK](https://img.shields.io/badge/Target%20SDK-35%20%28Android%2015%29-3ddc84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue?style=for-the-badge)](LICENSE)

<br/>

**Studio-grade 320kbps lossless streaming • Real-time synchronized Listen Together rooms • Intelligent multi-provider stream resolver • Pure liquid glass aesthetic**

<br/>

[**🌐 Official Website**](https://lofiq-web.vercel.app/) &nbsp;•&nbsp; [**📦 Download APK (v2.0.0)**](https://lofiq-web.vercel.app/downloads/LofiQ.apk) &nbsp;•&nbsp; [**🚀 Releases**](https://github.com/itsafxal/LofiQ-Music/releases)

</div>

---

## 📑 Table of Contents

- [1. Project Overview](#1-project-overview)
- [2. Feature Highlights](#2-feature-highlights)
- [3. Application Preview & Home Screen Widgets](#3-application-preview--home-screen-widgets)
- [4. Technology Stack](#4-technology-stack)
- [5. Application Architecture](#5-application-architecture)
- [6. Audio Playback & Multi-Provider Resolver Architecture](#6-audio-playback--multi-provider-resolver-architecture)
- [7. Firebase & Cloud Features](#7-firebase--cloud-features)
- [8. Privacy & Security Architecture](#8-privacy--security-architecture)
- [9. Repository Directory Structure](#9-repository-directory-structure)
- [10. Prerequisites & Environment Setup](#10-prerequisites--environment-setup)
- [11. Debug Build Instructions](#11-debug-build-instructions)
- [12. Production Release Instructions](#12-production-release-instructions)
- [13. Firebase Setup](#13-firebase-setup)
- [14. Release Signing Configuration](#14-release-signing-configuration)
- [15. Website & APK Distribution](#15-website--apk-distribution)
- [16. Automated In-App Failover Architecture](#16-automated-in-app-failover-architecture)
- [17. Version Information — V2.0.0](#17-version-information--v200)
- [18. Contribution Guidelines](#18-contribution-guidelines)
- [19. License Information](#19-license-information)
- [20. Credits & Acknowledgements](#20-credits--acknowledgements)

---

## 1. Project Overview

**LofiQ** is an open-source, high-performance native Android music streaming client engineered with **Jetpack Compose**, **AndroidX Media3 (ExoPlayer 1.5.0)**, and an **intelligent multi-tier stream resolution engine**.

Designed with a high-contrast liquid glass monochrome UI, LofiQ delivers uncompromised 320kbps audio quality, synchronized multi-device music lounges, line-by-line synced lyrics, hardware-bound 10-band DSP equalization, in-app audio output routing, and an automated zero-friction update mechanism supported by dual web CDN deployments.

---

## 2. Feature Highlights

### 👥 Listen Together (Real-Time Live Sync)
- **Multi-Device Music Synchronization:** Host and share live music listening rooms in real-time powered by **Cloud Firestore**.
- **Instant Room Codes:** Simple 6-character room codes (`SRG-XXXX`) for frictionless guest entry.
- **Drift & Latency Compensation:** Millisecond-accurate playback position sync with dynamic latency adjustments across network conditions.
- **Interactive Floating Reactions:** Real-time reaction stream (`🔥`, `❤️`, `🎵`, `👏`, `🎉`) rendered across connected devices.
- **Role Isolation & Access Control:** Strict host-only controls for queue and track management; guests safely participate without hijacking playback.

### 🎧 High-Fidelity Audio Engine & Routing
- **Multi-Tier Resolution Pipeline:**
  - **Priority 1: JioSaavn** — 320kbps direct lossless AAC/MP4 streams.
  - **Priority 2: YouTube InnerTube** — Sub-second stream extraction with signature cipher deciphering and authenticated fallback.
  - **Priority 3: Piped & Direct HTTP Mirror** — Resilient distributed streaming fallback.
- **In-App Audio Output Switcher:** Seamlessly route and switch audio playback directly between **Internal Speaker**, **Bluetooth LDAC / Headphones**, and **Wired Headset / USB DAC** from the bottom player bar without opening Android system settings.
- **DSP Equalizer & Spatializer:** 10-Band hardware equalizer, Bass Boost, Virtualizer / 3D Spatializer with session-bound audio effects.
- **Real-Time Synced Lyrics:** Word-by-word and line-by-line synchronized LRC karaoke lyrics with **LRCLIB** and **Kugou** multi-provider fallback.
- **Offline Download Manager:** Multi-threaded track caching with automated ID3/Vorbis tag embedding and embedded cover artwork.

### 🌐 Cloud Library & Multi-Source Import
- **Firestore Cloud Sync:** Continuous bidirectional synchronization of favorites and user playlists across devices.
- **Spotify & YouTube Import:** Import public Spotify playlists and YouTube library tracks directly into native LofiQ playlists.
- **Local Device Audio:** Seamlessly index, query, and play local audio stored on device storage.

---

## 3. Application Preview & Home Screen Widgets

LofiQ includes three premium, fully interactive **App Widgets** with full-bleed artwork, responsive layouts, and immediate background playback controls.

<div align="center">
  <table>
    <tr>
      <th align="center">Wide Player Widget (4×2)</th>
      <th align="center">Compact Square Widget (2×2)</th>
      <th align="center">Minimal Pill Widget (4×1)</th>
    </tr>
    <tr>
      <td align="center">
        <img src=".github/assets/widget_preview_wide_4x2.png" alt="Wide 4x2 Widget" width="300" />
      </td>
      <td align="center">
        <img src=".github/assets/widget_preview_compact_square_2x2.png" alt="Compact 2x2 Widget" width="220" />
      </td>
      <td align="center">
        <img src=".github/assets/widget_preview_minimal_pill_4x1.png" alt="Minimal 4x1 Pill Widget" width="260" />
      </td>
    </tr>
    <tr>
      <td align="center">Full-bleed artwork, track progress seekbar, and complete playback controls.</td>
      <td align="center">Centered track information with play/pause and navigation toggles.</td>
      <td align="center">Ultra-compact status pill with rapid play/skip controls.</td>
    </tr>
  </table>
</div>

---

## 4. Technology Stack

| Domain | Technology / Library | Version / Detail |
|:---|:---|:---|
| **Language** | Kotlin | 2.1.0 |
| **Build Tool** | Gradle | 9.1.0 with Kotlin DSL (`build.gradle.kts`) |
| **Minimum SDK** | Android 8.0 (API 26) | Compatible with 95%+ of active Android devices |
| **Compile / Target SDK** | Android 15 (API 35) | Fully compliant with modern Android platform standards |
| **UI Framework** | Jetpack Compose | BOM 2024.12.01, Material 3, Vector Icons Extended |
| **Media Playback** | AndroidX Media3 ExoPlayer | 1.5.0 (`MediaSessionService`, OkHttp DataSource) |
| **Dependency Injection** | Dagger Hilt | 2.54 with KSP |
| **Asynchronous** | Kotlin Coroutines & Flow | High-throughput reactive state handling |
| **Local Database** | Room Database | 2.6.1 with SQLite persistence & caching |
| **Preferences** | AndroidX DataStore | Type-safe Proto & Preferences DataStore |
| **Networking** | OkHttp 4.12.0 & Retrofit 2.11.0 | Connection pooling, HTTP/2, streaming responses |
| **Serialization** | Kotlinx Serialization JSON | 1.7.3 reflection-free JSON parsing |
| **Cloud Backend** | Google Cloud Firestore | Real-time synchronized session documents |
| **Cloud Identity** | Firebase Authentication | Google Sign-In, Email/Password, Anonymous |
| **App Security** | Firebase App Check | Play Integrity API attestation |
| **Background Work** | AndroidX WorkManager | 2.10.0 periodic background update checks |
| **Web Infrastructure** | Vercel Edge Network | Global edge CDN release distribution with automated CORS |

---

## 5. Application Architecture

LofiQ adheres to **Clean Architecture** and **Modern Android Architecture (MVI / MVVM)** guidelines:

```mermaid
flowchart TD
    subgraph UI_Layer["UI Layer (Jetpack Compose & Material 3)"]
        A[Screens: Home, Player, Sync, Library, Settings]
        B[Design System: Theme, Liquid Monochrome Tokens]
        C[App Widgets: Wide 4x2, Compact 2x2, Pill 4x1]
    end

    subgraph State_Layer["State & ViewModel Layer"]
        D[PlayerViewModel]
        E[ListenTogetherViewModel]
        F[AuthViewModel / SettingsViewModel]
    end

    subgraph Domain_Playback["Playback & Resolver Domain"]
        G[LofiQMediaSessionService]
        H[Media3 ExoPlayer Engine]
        I[ResolverManager]
        J[AudioRoutingManager]
    end

    subgraph Data_Layer["Data & Repository Layer"]
        K[FirestoreSyncRepository]
        L[TrackDownloadManager]
        M[Room Database / DataStore]
        N[LyricsRepository]
    end

    subgraph Remote_Services["Remote Services & Cloud Providers"]
        O[JioSaavn API]
        P[YouTube InnerTube]
        Q[Cloud Firestore]
        R[Vercel Edge Distribution Portal]
    end

    UI_Layer --> State_Layer
    State_Layer --> Domain_Playback
    State_Layer --> Data_Layer
    Domain_Playback --> Data_Layer
    Data_Layer --> Remote_Services
    Domain_Playback --> Remote_Services
```

---

## 6. Audio Playback & Multi-Provider Resolver Architecture

When a song is queued for playback, the **`ResolverManager`** executes an intelligent cascade across multiple streaming sources:

```mermaid
sequenceDiagram
    autonumber
    participant App as LofiQ App
    participant RM as ResolverManager
    participant Cache as ResolutionCache
    participant P1 as JioSaavn Provider (Priority 1)
    participant P2 as InnerTube Provider (Priority 2)
    participant P3 as Piped / HTTP Mirror (Priority 3)
    participant Val as StreamValidator
    participant Exo as Media3 ExoPlayer

    App->>RM: resolve(songId, title, artist)
    RM->>Cache: checkCachedStream(songId)
    alt Cache Hit & Valid
        Cache-->>RM: StreamResult(url, bitrate=320k)
    else Cache Miss or Expired
        RM->>P1: resolveTrack(title, artist)
        alt JioSaavn Success
            P1-->>RM: StreamResult(directMp4Url, 320kbps)
        else JioSaavn Failed
            RM->>P2: resolveTrack(title, artist)
            alt InnerTube Extraction Success
                P2-->>RM: StreamResult(decipheredStreamUrl, 160-256kbps)
            else InnerTube Failed
                RM->>P3: resolveTrack(title, artist)
                P3-->>RM: StreamResult(mirrorUrl)
            end
        end
        RM->>Val: validateHeaders(streamUrl)
        Val-->>RM: Stream Reachable (HTTP 200/206)
        RM->>Cache: store(songId, result)
    end
    RM-->>App: Validated Stream
    App->>Exo: setMediaItem(streamUrl) & play()
```

---

## 7. Firebase & Cloud Features

- **Firestore Real-Time Rooms:** Active rooms maintain listener counts, heartbeat timestamps (`lastSeenMs`), and active participant maps.
- **Granular Security Rules:** Formally verified Firestore security rules prevent privilege escalation, room hijacking, listener count tampering, and cross-user data leakage.
- **Firebase App Check:** Integrated with Google Play Integrity API to protect backend endpoints from automated bots and modified clients.
- **Firebase Authentication:** Seamless integration with Google Sign-In, Email/Password, and anonymous authentication flows.

---

## 8. Privacy & Security Architecture

1. **Decoupled Release Credentials:** Release keystores and private API keys are completely isolated from version control via `local.properties` and environment variables.
2. **Encrypted Data Protection:** Local tokens and session credentials are excluded from Android OS backups through strict rules configured in:
   - [`app/src/main/res/xml/backup_rules.xml`](app/src/main/res/xml/backup_rules.xml)
   - [`app/src/main/res/xml/data_extraction_rules.xml`](app/src/main/res/xml/data_extraction_rules.xml)
3. **Hardened FileProvider:** APK updates are scoped exclusively to the internal app cache via:
   - [`app/src/main/res/xml/file_paths.xml`](app/src/main/res/xml/file_paths.xml)
4. **Network Security:** Cleartext traffic is strictly governed by:
   - [`app/src/main/res/xml/network_security_config.xml`](app/src/main/res/xml/network_security_config.xml)
5. **Continuous Verification:** The repository enforces 152 automated unit tests and 58 Firestore security rule assertions on every commit.

---

## 9. Repository Directory Structure

```
LofiQ-Music/
├── .github/
│   ├── assets/                 # High-resolution README visuals & animated SVG banner
│   └── workflows/
│       └── android-ci.yml      # CI pipeline: Firestore test, Unit tests, Secret scan, Build
├── app/
│   ├── build.gradle.kts        # Android build configuration (Version 1.0.1, Code 64)
│   ├── google-services.json.example # Firebase configuration template
│   ├── proguard-rules.pro      # R8 / ProGuard optimization rules
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml # Permissions, activities, FileProvider, MediaSession
│       │   ├── java/com/lofiq/
│       │   │   ├── auth/       # Authentication sheets and session models
│       │   │   ├── core/       # Database, common helpers, update manager
│       │   │   ├── data/       # Cloud Firestore, JioSaavn, Lyrics, Scrobblers
│       │   │   ├── di/         # Dagger Hilt dependency injection modules
│       │   │   ├── feature/    # Compose UI features (Player, Sync, Widgets, Library)
│       │   │   ├── playback/   # ExoPlayer Media3 playback engine & session service
│       │   │   ├── resolver/   # Multi-provider resolution & cipher deciphering
│       │   │   └── ui/         # Design tokens, liquid animations, typography
│       │   └── res/            # Vector drawables, widget previews, mipmaps, XML configs
│       └── test/               # 152 Unit test suites (Audio routing, Resolvers, Sync)
├── test/
│   └── firestore_rules_test.js # 58 automated unit tests for Cloud Firestore access control
├── web/
│   ├── assets/                 # Website logo, icons, and favicon
│   ├── downloads/
│   │   └── LofiQ.apk           # Production release APK asset (V1.0.1)
│   ├── index.html              # Liquid glass responsive download station & release portal
│   ├── styles.css              # Cyberpunk monochrome glassmorphism CSS
│   ├── app.js                  # Dynamic update-checker & dual-mirror fallback logic
│   ├── vercel.json             # Vercel Edge caching and CORS configuration
│   └── version.json            # Public version manifest with primary & backup endpoints
├── build.gradle.kts            # Root Gradle configuration
├── settings.gradle.kts         # Module and repository resolution settings
├── firestore.rules             # Production Cloud Firestore Security Rules
├── local.properties.example    # Local SDK & credentials template
├── CONTRIBUTING.md             # Developer contribution guidelines
├── SECURITY.md                 # Vulnerability disclosure policy
└── LICENSE                     # Apache 2.0 Open Source License
```

---

## 10. Prerequisites & Environment Setup

- **Operating System:** Windows 10/11, macOS, or Linux.
- **JDK:** Java 17 or higher (Java 21 / Android Studio JBR recommended).
- **Android Studio:** Android Studio Ladybug (2024.2.1) or newer.
- **Android SDK:**
  - Build Tools: `35.0.0`
  - Compile SDK: `35`
  - Minimum SDK: `26`

### Setup Instructions

1. **Clone the repository:**
   ```bash
   git clone https://github.com/itsafxal/LofiQ-Music.git
   cd LofiQ-Music
   ```

2. **Configure `local.properties`:**
   ```bash
   cp local.properties.example local.properties
   ```
   Edit `local.properties` to specify your Android SDK directory:
   ```properties
   sdk.dir=C:/Users/YourUsername/AppData/Local/Android/Sdk
   ```

3. **Configure Firebase (Optional for compilation, required for sync):**
   Copy the example Firebase configuration:
   ```bash
   cp app/google-services.json.example app/google-services.json
   ```

---

## 11. Debug Build Instructions

To compile and launch the debug variant:

```bash
# Run release unit tests (152 test cases)
./gradlew testReleaseUnitTest

# Build debug APK
./gradlew assembleDebug
```

The resulting debug APK is generated at:
`app/build/outputs/apk/debug/app-debug.apk`

---

## 12. Production Release Instructions

To compile the production release:

```bash
# Run security test suite
node test/firestore_rules_test.js

# Compile and package release APK
./gradlew assembleRelease
```

The release APK will be assembled at:
`app/build/outputs/apk/release/`

---

## 13. Firebase Setup

1. Create a project in the [Firebase Console](https://console.firebase.google.com/).
2. Add an Android application with package name:
   `com.sargamify.app`
3. Download `google-services.json` and place it in the `app/` folder.
4. Deploy the included Firestore rules:
   ```bash
   firebase deploy --only firestore:rules
   ```
5. Run the rules test suite to ensure strict policy conformance:
   ```bash
   node test/firestore_rules_test.js
   ```

---

## 14. Release Signing Configuration

LofiQ supports secure signing via environment variables or `local.properties` without exposing credentials:

```properties
RELEASE_KEYSTORE_PATH=/path/to/your/release-keystore.jks
RELEASE_KEYSTORE_PASSWORD=your_store_password
RELEASE_KEY_ALIAS=your_key_alias
RELEASE_KEY_PASSWORD=your_key_password
```

> [!IMPORTANT]
> Official production releases must always be signed with a production keystore. Never use the Android Debug keystore for production distribution.

---

## 15. Website & APK Distribution

LofiQ distributes releases and automated in-app updates via its public distribution portal on Vercel:

```mermaid
flowchart LR
    A[LofiQ Release V1.0.1] -->|Static Edge CDN| B[Vercel Public Portal]
    B -->|version.json| C[LofiQ In-App Update Engine]
    C -->|Download APK| D[Android FileProvider]
    D -->|1-Tap Install| E[PackageInstaller]
```

- **Official Website:** [`https://lofiq-web.vercel.app`](https://lofiq-web.vercel.app)
- **Direct APK Download:** [`https://lofiq-web.vercel.app/downloads/LofiQ.apk`](https://lofiq-web.vercel.app/downloads/LofiQ.apk)

---

## 16. Automated In-App Failover Architecture

To protect against edge CDN outages or regional network restrictions, LofiQ features an intelligent client-side automatic failover engine:

1. **Primary Distribution (Vercel):** Serves `version.json` and `LofiQ.apk` with global edge caching and automated CORS headers via `vercel.json`.
2. **Transparent Operational Fallback:** When qualifying network disruptions occur (e.g., DNS failures, connection timeouts, or HTTP 5xx server errors), the client's internal update manager automatically routes requests to an emergency operational backup endpoint without disrupting the user experience or exposing internal infrastructure.
3. **Strict Integrity Verification:** Every update payload—regardless of the source endpoint—is verified against a trusted SHA-256 digest before invoking Android's package installer.

---

## 17. Version Information — V2.0.0

| Specification | Value |
|:---|:---|
| **Release Name** | **LofiQ V2.0.0** |
| **Android `versionName`** | `2.0.0` |
| **Android `versionCode`** | `75` |
| **Package ID (`applicationId`)** | `com.sargamify.app` |
| **SHA-256 Checksum** | `0dee1caf592abcdd07ac74deec8e4363d1dc3fb1fdde54061b445ae77a906654` |
| **APK File Size** | `8.6 MB` (`9,012,675 bytes`) |
| **Release Date** | December 2026 |

### 🚀 What's New in V2.0.0
- **Intelligent Adaptive Rhythm Pulse & Animated Blur:** Centered Liquid Glass buffering pulse with smooth animated backdrop blur, immediate scroll-driven dismissal, and 2-second inactivity restoration.
- **Material 3 Variable-Width Recently Played Carousel:** Fixed-height, keyline-interpolated horizontal artwork carousel with smooth 120Hz motion.
- **Strict Song Identity & Language-Locked Autoplay:** Provider-verified stream resolution, vocal-song classification, and strict session language protection across queues and Home recommendations.
- **Adaptive Liquid Glass Navigation & 120Hz Rendering Polish:** Reduced cold-cache frame jank across Home shelves, MiniPlayer, and bottom Liquid Glass navigation (`FIX 01–30` & `F30-01–33`).
- **Authentic Production Signing (V1/V2/V3) & Synchronized Dual-CDN OTA Verification.**

---

## 18. Contribution Guidelines

We welcome community contributions! Please review [`CONTRIBUTING.md`](CONTRIBUTING.md) before submitting pull requests.

1. Fork the repository.
2. Create your feature branch (`git checkout -b feature/amazing-feature`).
3. Verify that all unit tests pass:
   ```bash
   ./gradlew testReleaseUnitTest
   node test/firestore_rules_test.js
   ```
4. Commit your changes (`git commit -m 'feat: add amazing feature'`).
5. Push to the branch (`git push origin feature/amazing-feature`).
6. Open a Pull Request against `main`.

---

## 19. License Information

This project is open-source software licensed under the **Apache License 2.0**. See the [LICENSE](LICENSE) file for complete terms.

---

## 20. Credits & Acknowledgements

- **Jetpack Compose Team:** For the modern declarative Android UI toolkit.
- **AndroidX Media3 ExoPlayer Team:** For the powerful streaming media engine.
- **Google Cloud & Firebase:** For Cloud Firestore real-time data sync and App Check.
- **LRCLIB & Kugou:** For providing synchronized LRC lyrics data.
- **Lead Developer:** **Afsal** ([@itsafxal](https://github.com/itsafxal))

<br/>

<div align="center">
  <sub>LofiQ — Designed and crafted with precision for high-fidelity music streaming.</sub>
</div>
