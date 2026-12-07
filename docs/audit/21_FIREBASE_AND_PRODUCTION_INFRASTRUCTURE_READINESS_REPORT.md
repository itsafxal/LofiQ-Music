# FIX 29 — Firebase Configuration, Production Infrastructure, Secure Release Pipeline & OTA Readiness Report

**Date**: December 6, 2026  
**Target Identity (Preserved Unchanged)**: `applicationId = "com.sargamify.app"`, `versionName = "1.2.1"`, `versionCode = 74`, `LofiQDatabase.DATABASE_VERSION = 2` (`[SOURCE VERIFIED]`).  
**Pinned Production Signing Certificate SHA-256**: `62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11` (`[SOURCE VERIFIED]`).

---

## 1. Executive Infrastructure Readiness Verdict

- **Production Readiness Status**: **NOT YET PRODUCTION-PUBLISHABLE** pending explicit owner provisioning & remote actions (`[OWNER ACTION REQUIRED]`, `[PRODUCTION VERIFICATION PENDING]`, `[HARDWARE VERIFICATION PENDING]`).
- **Confirmed Infrastructure Blockers Discovered / Verified**:
  1. **Authentic `app/google-services.json` absent locally** (`[SOURCE VERIFIED]`): Only `app/google-services.json.example` exists in repo; `app/google-services.json` and `local.properties` do not exist on disk and zero `.jks` keystores are present locally.
  2. **CRITICAL SIGNING DISCREPANCY on Existing Canonical Artifact (`[CONFIGURATION VERIFIED]`)**: Running `apksigner verify --verbose --print-certs web/downloads/LofiQ.apk` on currently committed `v1.2.1` (Build 74, `bfaf912`, SHA-256 `f02f535752baf8dac928f3db6a33dcfb8d485d657e24a7783b2b5fe5a2f5ef03`) confirmed:
     - `Signer #1 certificate DN`: `CN=Android Debug, O=Android, C=US`
     - `Signer #1 certificate SHA-256`: `dadc5f54ef7568343c46b9b9a31e5d692c344f0ada5359a30f1362ebb31cae62`
     - `Verified using v1 scheme (JAR signing)`: **`false`** (`v2`: `true`, `v3`: `true`)
     - This **mismatches** the pinned certificate (`62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11`) in [`AppUpdateManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/update/AppUpdateManager.kt) and [`.github/workflows/android-release.yml`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/.github/workflows/android-release.yml). Both pins were kept untouched (`[SOURCE VERIFIED]`); `scripts/validate_release_artifacts.mjs` with `EXPECT_PRODUCTION_KEY=true` correctly rejects `web/downloads/LofiQ.apk` (`[INTEGRATION TEST VERIFIED]`).
  3. **Firebase CLI / Emulator Not Installed Locally** (`[CONFIGURATION VERIFIED]`): `firebase-tools` is absent from PATH (`firebase --version` exited not-found), so live Firebase Emulator rule execution remains pending; all `60/60` simulation tests in [`test/firestore_rules_test.js`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/test/firestore_rules_test.js) pass cleanly (`[INTEGRATION TEST VERIFIED]`).

---

## 2. Remediated Local Infrastructure Defects (`[SOURCE VERIFIED]`)

| Component | Confirmed Defect Before FIX 29 | Implemented Fix | Evidence |
|---|---|---|---|
| **CI Workflow Firebase Fallback & `|| true`** ([`android-release.yml`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/.github/workflows/android-release.yml)) | Workflow fell back to `cp app/google-services.json.example app/google-services.json`, suppressed `SHA256SUMS.txt`, keystore copy & git rebase failures with `\|\| true`, omitted V1 scheme & `CN=Android Debug` rejection, and uploaded `app/build/` (including generated Firebase XML) on test failure | Removed `.example` fallback; required `GOOGLE_SERVICES_JSON_BASE64` + `node scripts/validate_firebase_config.mjs`; passed secrets via `env:` instead of inline bash interpolation; enforced **V1 + V2 + V3** + `!CN=Android Debug` + `aapt` inspection; removed all `\|\| true` error suppressions; scoped failure artifacts strictly to `app/build/reports/tests/` & `app/build/test-results/`; added `if: always()` secret/file cleanup | `[SOURCE VERIFIED]` + `release_infra_test.mjs` |
| **Release Firebase Validation** ([`FirebaseConfigValidator.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/security/FirebaseConfigValidator.kt), [`validate_firebase_config.mjs`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/scripts/validate_firebase_config.mjs), [`build.gradle.kts`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/build.gradle.kts)) | Missing/placeholder `google-services.json` could be packaged into a release APK if `google-services.json.example` was copied manually | Added Kotlin + Node + Gradle `taskGraph.whenReady` fail-closed validators triggered ONLY for release packaging tasks (`assembleRelease`, `bundleRelease`, `package*Release` excluding `UnitTest`), leaving isolated synthetic unit tests intact | `[UNIT TEST VERIFIED]` + `[INTEGRATION TEST VERIFIED]` |
| **Artifact Checksum & Scheme Validation** ([`validate_release_artifacts.mjs`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/scripts/validate_release_artifacts.mjs)) | Script did not verify `web/downloads/SHA256SUMS.txt` against `LofiQ.apk`, did not validate nested `manifest.android` fields, and skipped V1 scheme + `CN=Android Debug` fail-closed enforcement | Added strict `SHA256SUMS.txt` `*LofiQ.apk` verification, nested `manifest.android` parity checks, V1 + V2 + V3 scheme enforcement, and `CN=Android Debug` rejection under `EXPECT_PRODUCTION_KEY=true` | `[INTEGRATION TEST VERIFIED]` |
| **Netlify CDN Stale APK Cache** ([`web/_headers`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/web/_headers)) | `/downloads/*` served `Cache-Control: public, max-age=3600, must-revalidate`, conflicting with `netlify.toml` and Vercel `max-age=0` | Changed `web/_headers` line 5 to `Cache-Control: public, max-age=0, must-revalidate` matching [`web/vercel.json`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/web/vercel.json) and [`netlify.toml`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/netlify.toml) | `[SOURCE VERIFIED]` + `release_infra_test.mjs` |
| **OTA Relative URL & Redirect Guard** ([`AppUpdateManager.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/update/AppUpdateManager.kt)) | Relative `apkUrl` resolution used `substringBefore("/version.json")`, and `executeApkDownload` lacked redirect-target verification | Switched to RFC 3986 `URI.resolve(...)` helper (`resolveMetadataApkUrl`) and checked `isTrustedApkUrl(response.request.url.toString(), expectedEndpoint)` in `executeApkDownload` prior to streaming | `[UNIT TEST VERIFIED]` |
| **FCM Service Coroutine Cleanup** ([`LofiQFirebaseMessagingService.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/fcm/LofiQFirebaseMessagingService.kt)) | `serviceScope` was never canceled when service terminated | Added `override fun onDestroy() { serviceScope.cancel(); super.onDestroy() }` | `[SOURCE VERIFIED]` |
| **R8 Keep Rules Audit** ([`proguard-rules.pro`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/proguard-rules.pro)) | Contained unused `-dontwarn retrofit2.**` rule and lacked explicit DSP/AudioPipeline keep declarations | Removed unused Retrofit rule and added explicit `-keep` declarations for `BaseAudioProcessor`, `LofiQDspAudioProcessor`, and `com.lofiq.core.audio.pipeline.**` while keeping existing tight wildcard scopes | `[SOURCE VERIFIED]` |

---

## 3. Authentication, FCM, Cloud Sync, App Check & Listen Together Review

1. **Authentication & Google Sign-In (`[SOURCE VERIFIED]`)**:
   - Interactive user login uses `LoginDialog` ([`LoginSheet.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/auth/LoginSheet.kt)) with strict HTTPS domain allowlists (`AuthWebViewPolicy`) + AES-256-GCM encrypted cookie storage (`SecureCredentialStore`), and Spotify OAuth via `SpotifyLoginDialog` / `SpotifyTokenManager`.
   - [`FirebaseAuthRepository.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/data/firebase/FirebaseAuthRepository.kt) exposes `getOrSignInAnonymous()` (actively used by `ListenTogetherManager.ensureFirebaseAuth()` at startup) and `signInWithGoogleToken(idToken)` / email methods. Note: No live UI screen currently triggers `signInWithGoogleToken` (dead `AuthScreen` was flagged in FIX 28); both Web OAuth (`client_type: 3`) and Android SHA-1/SHA-256 OAuth registrations in Firebase Console remain required if native Google Sign-In or Firebase Auth Play Integrity linking is used (`[OWNER ACTION REQUIRED]`).
2. **Firebase Cloud Messaging (`[SOURCE VERIFIED]`)**:
   - Manifest-registered service (`exported="false"`), encrypted token storage in `SecureCredentialStore` (`fcm_registration_token`), legacy plaintext migration on launch (`MainActivity`), zero token logging, zero plaintext fallback, and `onDestroy` scope cleanup.
3. **Cloud Sync (`[SOURCE VERIFIED]`)**:
   - [`FirestoreSyncRepository.kt`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/data/firebase/FirestoreSyncRepository.kt) wraps multi-table writes in `DatabaseTransactionRunner`, preserves local `local_download` file rows via download-preserving `songDao.insertOrUpdateAll(...)`, sanitizes cloud `sourceUrl` via `AuthWebViewPolicy.sanitizeRemoteSourceUrl`, and unregisters realtime snapshot listeners on stop.
4. **Firestore Rules & Listen Together (`[SOURCE VERIFIED]` / `[INTEGRATION TEST VERIFIED]`)**:
   - [`firestore.rules`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/firestore.rules) enforces default-deny, owner-only `/users/{userId}` + `/favorites/{favoriteId}`, exact-code `get` vs host-only `list` (anti-room-enumeration), `^SRG-[A-Z0-9]{4,12}$`, 12h TTL (`expiresAtMs`), `listenerCount <= 50`, append-only 7-emoji allowlisted reactions (`<= 50`), and immutable host identity (`60/60` simulation tests pass).
   - **Limitation Explicitly Noted**: Client-side join throttling in `ListenTogetherManager` (5 attempts / 30s) is **not** server-enforced rate limiting (`firestore.rules` has no per-caller request rate counter).
   - **Rollout Note**: Legacy 4-digit room codes (`SRG-1001`) remain readable via `allow get`, while new room creation enforces `^SRG-[A-Z0-9]{4,12}$` cleanly matching `ListenTogetherManager.generateSecureRoomCode()` (`SRG-XXXXXXXX`).
5. **Firebase App Check & Sideloaded APK Warning (`[SOURCE VERIFIED]` / `[OWNER ACTION REQUIRED]`)**:
   - `LofiQApp` installs `PlayIntegrityAppCheckProviderFactory` in Release and `DebugAppCheckProviderFactory` (reflectively, never hardcoded in Release) in Debug.
   - Because LofiQ distributes sideloaded APKs outside Google Play (`lofiq-web.vercel.app`, `mybackuplofiq.netlify.app`, GitHub Releases), enabling **mandatory Firestore / Auth App Check enforcement** in Firebase Console without Google Play licensing/distribution linkage can lock out sideloaded production users! Stage monitoring-only metrics first during FIX 30 physical-device verification (`[OWNER ACTION REQUIRED]`).

---

## 4. Automated Verification Results (`[UNIT TEST VERIFIED]`, `[INTEGRATION TEST VERIFIED]`)

- **Gradle Debug Build & Tests (`:app:compileDebugKotlin :app:testDebugUnitTest`)**: `87` suites, `567` total, **`556` passed, `0` failed, `11` skipped** (all 11 skipped are live-network probes / `-DrunLiveDiscoveryAudit=true`).
- **Gradle Release Build & Tests (`:app:compileReleaseKotlin :app:testReleaseUnitTest`)**: `87` suites, `567` total, **`556` passed, `0` failed, `11` skipped** (verified with `app/google-services.json` absent afterward).
- **FIX 29 Node Infrastructure Suite (`node test/release_infra_test.mjs`)**: **`10/10` passed, `0` failed** (missing/placeholder/wrong-package Firebase config rejection, CDN header parity, workflow fail-closed rules, `SHA256SUMS.txt` & nested manifest checks, and `EXPECT_PRODUCTION_KEY=true` rejecting current debug-signed canonical APK).
- **Firestore Security Rules Simulation (`node test/firestore_rules_test.js`)**: **`60/60` passed, `0` failed**.

*(All runtime Release R8 DEX execution, TEE `AndroidKeyStore` encryption, live Firebase Auth/FCM/Sync/AppCheck tokens, and physical-device OTA upgrade flows remain `[HARDWARE VERIFICATION PENDING]` / `[PRODUCTION VERIFICATION PENDING]` until FIX 29 owner actions & FIX 30 physical QA complete.)*
