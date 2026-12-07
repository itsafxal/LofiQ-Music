# LofiQ Music — V2.0.1 Production Release & `www.lofiq.in` Migration Report

**Report Date**: `2026-12-08`  
**Official Release Identity**: `versionName = "2.0.1"` · `versionCode = 76` · Git Tag `v2.0.1` · Package `com.sargamify.app`  
**Primary Official Portal**: `https://www.lofiq.in` *(with `lofiq.in` redirect host trusted)*  
**Secondary Failover Endpoint**: `https://mybackuplofiq.netlify.app`  

---

## 1. Fixes & Domain Migration Included in `V2.0.1` (`Build 76`)

1. **Recently Played Multi-Song & Live Carousel Fix**:
   - [`HomeScreen.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/home/HomeScreen.kt#L1383-L1445): Keyed `rememberCarouselState` + `HorizontalMultiBrowseCarousel` cleanly by ordered track list (`carouselContentKey`) so live additions/reordering never freeze at 1–2 cards and reset to index `0`.
   - [`Daos.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/database/dao/Daos.kt#L185-L197): Deduplicated `observeRecentlyPlayed(limit)` in SQL via `GROUP BY songId` / `MAX(playedAt)` so repeatedly played songs cannot push older tracks out of the 50-track history window.
   - [`PlaybackEngine.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/playback/engine/PlaybackEngine.kt#L4170-L4224): Recorded playback history non-cancellably on `engineScope` immediately once playback commits so rapid skips never drop history entries.
   - [`HomeViewModel.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/feature/home/HomeViewModel.kt#L604-L611): Tightened `distinctUntilChanged` history comparison and expanded Home `Recently Played` shelf cap from `8` to `MAX_RECENTLY_PLAYED_HOME` (`16`).
2. **Official Custom Domain Migration (`https://www.lofiq.in`)**:
   - Retired `lofiq-web.vercel.app` across [`AppUpdateManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/update/AppUpdateManager.kt#L128-L157), update tests, [`scripts/verify_dual_deployments.mjs`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/scripts/verify_dual_deployments.mjs#L12-L25), `web/*`, `README.md`, `.github/workflows/lofiq-windows-release.yml`, and [`AGENTS.md`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/AGENTS.md#L141-L143).
   - Configured `AppUpdateManager.PRIMARY_BASE_URL = "https://www.lofiq.in"` (`HTTP 200`), trusted both `www.lofiq.in` and `lofiq.in`, and preserved automatic failover to `mybackuplofiq.netlify.app`.

---

## 2. Final Artifact & Cryptographic Verification (`VERIFIED`)

- **Canonical APK**: [`web/downloads/LofiQ.apk`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/web/downloads/LofiQ.apk)
- **File Size**: `9,012,697` bytes (`8.60 MB`)
- **APK SHA-256**: `8bcc50680c943272184b72dec6eac15e0672312b143386c3fe128cd72149834c`
- **APK Metadata**: `com.sargamify.app` · `versionCode = 76` · `versionName = "2.0.1"`
- **Signature Schemes**: `V1 = true`, `V2 = true`, `V3 = true` (`CN=LofiQ Music, OU=Mobile Engineering, O=Sargamify, L=Kerala, ST=KL, C=IN`, Cert SHA-256 `9b327e56f77912c15438c7087de424052098fe90142d01484056e446e2a941a8`)

---

## 3. Verification Summary (`VERIFIED`)

- **`./gradlew :app:testReleaseUnitTest :app:assembleRelease`**: **`599` total — `588` passed, `0` failed, `11` skipped** (`@Ignore` live network probes).
- **`EXPECT_PRODUCTION_KEY=true node scripts/validate_release_artifacts.mjs`**: **PASSED** (Exit `0`).
- **`node test/release_infra_test.mjs`**: **`13/13` passed**.
- **`node test/firestore_rules_test.js`**: **`60/60` passed** *(local simulation)*.
- **Physical Device (`vivo V2404` / `10BE8N26DG000U7`)**: In-place upgrade `75 -> 76` (`Success`), verified live multi-song additions to `Recently Played` (`HISTORY • 7 TRACKS • 39 MIN`), smooth carousel display & active waveform card, and `AppUpdateManager` against `https://www.lofiq.in`.
