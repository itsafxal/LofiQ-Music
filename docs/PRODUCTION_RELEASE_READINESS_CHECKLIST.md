# LofiQ Music — Production Release Readiness Checklist (FIX 29 -> FIX 30)

**Target Release Identity**: `com.sargamify.app` · `v1.2.1` (`versionCode = 74`) · Room Schema `v2`  
**Pinned Production Certificate SHA-256**: `62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11`

---

## 1. Local & Automated Verification Completed (`[SOURCE VERIFIED]` / `[UNIT TEST VERIFIED]` / `[INTEGRATION TEST VERIFIED]`)

- [x] **Release Identity Preserved**: `applicationId = "com.sargamify.app"`, `versionName = "1.2.1"`, `versionCode = 74`, `DATABASE_VERSION = 2`.
- [x] **Production Firebase Fail-Closed Guard**: Added [`FirebaseConfigValidator.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/security/FirebaseConfigValidator.kt), [`validate_firebase_config.mjs`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/scripts/validate_firebase_config.mjs), and Gradle `taskGraph.whenReady` validation on release packaging tasks (`assembleRelease`, `bundleRelease`).
- [x] **CI Release Pipeline Fail-Closed Hardening**: Removed `.example` fallback and `|| true` suppressions from [`.github/workflows/android-release.yml`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/.github/workflows/android-release.yml); added `GOOGLE_SERVICES_JSON_BASE64` secret decoding/validation, V1/V2/V3 `apksigner` verification, `CN=Android Debug` rejection, narrowed test artifact paths, and `if: always()` secret cleanup.
- [x] **Release Artifact Script Hardening**: Updated [`validate_release_artifacts.mjs`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/scripts/validate_release_artifacts.mjs) to enforce `SHA256SUMS.txt` parity, nested `manifest.android` parity, V1+V2+V3 schemes, and `CN=Android Debug` rejection when `EXPECT_PRODUCTION_KEY=true`.
- [x] **Dual CDN Cache Parity**: Fixed [`web/_headers`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/web/_headers) `/downloads/*` `Cache-Control` from `max-age=3600` to `public, max-age=0, must-revalidate` matching Vercel (`web/vercel.json`) and Netlify (`netlify.toml`).
- [x] **OTA Redirect & Relative URL Safety**: Hardened [`AppUpdateManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/update/AppUpdateManager.kt) relative path resolution & redirect origin enforcement without altering `PRODUCTION_CERT_SHA256`.
- [x] **FCM Lifecycle & ProGuard R8 Rules**: Added `serviceScope.cancel()` in `LofiQFirebaseMessagingService.onDestroy()` and explicit DSP/AudioPipeline keep rules in [`proguard-rules.pro`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/proguard-rules.pro).
- [x] **All Verification Suites Passing (Updated Post-FIX 30 Consolidated)**:
  - `:app:testDebugUnitTest`: `568/579` passed, `0` failed, `11` live-network gated skipped
  - `:app:compileReleaseKotlin` + `:app:testReleaseUnitTest`: `568/579` passed, `0` failed, `11` live-network gated skipped
  - `node test/release_infra_test.mjs`: `13/13` passed
  - `node test/firestore_rules_test.js`: `60/60` passed
- [x] **Unified Build-Once Release Sync Architecture Prepared (`docs/UNIFIED_RELEASE_SYNCHRONIZATION_ARCHITECTURE.md`)**:
  - Serialized `android-release.yml`, created `scripts/sync_release_metadata.mjs`, and upgraded `scripts/verify_dual_deployments.mjs` (`GitHub Release` + `Vercel` + `Netlify` + `aapt`/`apksigner` checks).
- [x] **Physical-Device QA, UI Polish & R8 Benchmark Executed on `vivo V2404` (`Android 16`, `120Hz`)**:
  - 14 confirmed defects fixed & re-verified (`F30-01`..`F30-14`, including `QueueSheet` `40.08% -> 0.37%`, Synced `Lyrics` `25.12% -> 2.75%`, and `Share Lyrics Card` `FileProvider` fix) plus approved FullPlayer/Settings polish; R8 Benchmark APK mean cold TTID `488.0 ms`, Float32 DSP Home scroll `3.10%–3.72%`, `12m 05s` screen-off + `18m 18s` ordinary playback endurance passed (`0` crashes/FGS errors; longer endurance halted per owner credit cap); recommended next owner-approved release candidate: `v3.0.0` (`versionCode = 75`, unapplied). (`[BLOCKED]` items remain: authentic `google-services.json`, non-Debug release `.jks` key alignment beyond `CN=Android Debug` `62:31:BD:...`, Netlify CDN sync, external BT/USB DAC hardware.)

---

## 2. Owner Configuration Required (`[OWNER ACTION REQUIRED]`)

Do **not** commit or share passwords, keystores, or credentials in chat or Git:

1. **Verify Production Keystore Provenance & Signing Alignment (CRITICAL)**:
   - Confirm local access to the authentic production `.jks` keystore matching pinned SHA-256 `62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11`.
   - Note that the previously committed `web/downloads/LofiQ.apk` (`bfaf912`) was signed with `CN=Android Debug` (`dadc5f54ef7568343c46b9b9a31e5d692c344f0ada5359a30f1362ebb31cae62`) and V1=`false`. Any test/user device holding that older debug-signed APK cannot perform an in-place signature-incompatible upgrade over a `62:31:BD:...` signed build without clean uninstall/data migration warning.
2. **Obtain Authentic Firebase Configuration (`app/google-services.json`)**:
   - In **Firebase Console** -> Project Settings -> Your Apps -> Android (`com.sargamify.app`):
     - Register both the **Release signing SHA-1 & SHA-256** (`62:31:BD:...`) and local **Debug keystore SHA-1 & SHA-256** fingerprints.
     - Verify OAuth 2.0 Web & Android client IDs match if Google Sign-In / Identity tokens are enabled.
     - Download `google-services.json` and save locally at `app/google-services.json` (Git-ignored) AND configure base64 value in GitHub Secret **`GOOGLE_SERVICES_JSON_BASE64`**.
   - Run `node scripts/validate_firebase_config.mjs` locally to verify before FIX 30 build.
3. **Verify GitHub Repository Secrets (`github.com/itsafxal/LofiQ-Music/settings/secrets/actions`)**:
   - `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`
   - `GOOGLE_SERVICES_JSON_BASE64`
   - `NETLIFY_AUTH_TOKEN`, `NETLIFY_SITE_ID` (and optionally `VERCEL_TOKEN`, `VERCEL_ORG_ID`, `VERCEL_PROJECT_ID`)
4. **Configure Local Signing (`local.properties`, Git-ignored)**:
   - Copy `local.properties.example` to `local.properties` and supply `RELEASE_KEYSTORE_PATH`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` locally for FIX 30 signed APK assembly.
5. **Firebase App Check Staged Rollout**:
   - Confirm Play Integrity SHA-256 registration in Firebase Console **without** enabling Firestore/Auth enforcement until sideloaded APK metrics (`App Check -> Metrics`) are verified on physical hardware.

---

## 3. Safe Production Deployment & Publication Sequence (Execute Only After Explicit FIX 30 Sign-Off)

1. **Pre-Publish Validation**: Place authentic `app/google-services.json` locally (`node scripts/validate_firebase_config.mjs`) and run Phase Groups A–K physical-device QA (FIX 30).
2. **Deploy Staged `firestore.rules`**: Execute `firebase deploy --only firestore:rules` (after emulator + owner review).
3. **Increment & Authorize Release Version (When Ready to Ship New Binary)**: Bump `versionCode` > `74` & target `versionName` monotonically only upon user release authorization.
4. **Build & Verify Signed Production APK**: Run `.github/workflows/android-release.yml` (tag push `vX.Y.Z` or authorized dispatch), verifying:
   - `apksigner verify`: V1=true, V2=true, V3=true, `!CN=Android Debug`, cert SHA-256 = `62:31:BD:...`
   - `aapt dump badging`: exact `com.sargamify.app`, `versionCode`, `versionName`
   - `EXPECT_PRODUCTION_KEY=true node scripts/validate_release_artifacts.mjs` passes cleanly (`web/downloads/LofiQ.apk`, `web/version.json`, `web/downloads/SHA256SUMS.txt` byte-synchronized)
5. **Dual CDN Deployment**: Workflow updates `main` cleanly (`[skip ci]` on `android-release.yml`), triggers `.github/workflows/deploy-dual-web.yml` to push Vercel & Netlify simultaneously, and runs `node scripts/verify_dual_deployments.mjs` confirming identical manifest versions and APK SHA-256 across both live URLs.
6. **Rollback Procedure**:
   - Keep versioned GitHub Release assets (`LofiQ-vX.Y.Z.apk`) immutable.
   - If post-publish regression occurs, republish a higher `versionCode` hotfix APK (never downgrade `versionCode` because `AppUpdateManager` and Android OS block downgrades cleanly) or revert `web/downloads/LofiQ.apk` + `web/version.json` + `SHA256SUMS.txt` atomically if the previous version hasn't already superseded `versionCode` on devices.
