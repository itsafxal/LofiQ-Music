# LofiQ Music — FIX 19 Security, Privacy & Production Hardening Implementation Report

**Implementation Date**: `2026-12-06`  
**Audit Reference**: `LOFIQ-SEC-01` .. `LOFIQ-SEC-08` ([03_SECURITY_AND_PRIVACY_AUDIT.md](./03_SECURITY_AND_PRIVACY_AUDIT.md))  
**Scope Mode**: Strict Security & Privacy Hardening Only (all FIX 01–18 playback, queue, DSP, HomeScreen, Liquid Glass, offline, and performance architectures preserved untouched; zero APKs built, zero commits/pushes/live deployments executed)

---

## 1. Original Audit Findings & Defensive Re-Audit Status Matrix

| Audit ID | Risk Severity | Confirmed Root Cause (Local Source Verified) | Implemented Remediation | Modified / Created Files | Verification Evidence | Updated Status | Remaining Risk / Limitation |
|---|---|---|---|---|---|---|---|
| **LOFIQ-SEC-01** | **High** | `AuthRepository` & `SpotifyAuthRepository` stored raw YTM/Spotify cookies, emails & IDs in plaintext DataStore; `LofiQFirebaseMessagingService` stored `fcm_token` in plaintext `SharedPreferences`; `backup_rules.xml` & `data_extraction_rules.xml` exposed `lofiq_fcm_prefs`, `lofiq_search_history`, `lofiq_user_preferences`, `lofiq_crash_state`, `lofiq_music.db`, and WebView data | Built clean-room `AndroidKeyStoreAesGcmCipher` (AES-256-GCM, 12B random IV, AAD-bound) + `SecureCredentialStore`; migrated YTM, Spotify & FCM secrets with read-back verification before deleting plaintext; required all 3 secrets per repo before marking `migrationAttempted`; preserved `IS_LOGGED_IN` on transient `KEYSTORE_UNAVAILABLE` while resetting strictly on `REAUTH_REQUIRED`; excluded all sensitive stores/DBs/crash prefs in backup & data extraction XMLs | `AesGcmCryptoEngine.kt`, `SecureCredentialStore.kt`, `AuthRepository.kt`, `SpotifyAuthRepository.kt`, `LofiQFirebaseMessagingService.kt`, `MainActivity.kt`, `backup_rules.xml`, `data_extraction_rules.xml` | `[SOURCE VERIFIED]` + `SecureCredentialStoreAndMigrationTest` (**8** tests pass) + `ProfileAccountMenuTest` + `AuthWebViewPolicyAndLoggingTest` | **Remediated** *(device TEE Keystore requires physical hardware check)* | Real device `AndroidKeyStore` hardware/TEE execution remains pending physical-device QA (`[UNVERIFIED]`) |
| **LOFIQ-SEC-02** | **Medium** | `AppModule.provideOkHttpClient` attached `HttpLoggingInterceptor(BASIC)` unconditionally in release; `LofiQLogger` kept unredacted logs/emails/UIDs & `liveLogs` in release | Guarded `HttpLoggingInterceptor` behind `if (BuildConfig.DEBUG)` with `redactHeader(...)` (`Authorization`, `Cookie`, `Set-Cookie`, `Client-Token`); routed `LofiQLogger` through `SecurityRedactor.redactForLog`; suppressed `Log.d` & `liveLogs` retention in release; scrubbed UID/name logs in `AuthRepository`, `SpotifyAuthRepository`, `FirebaseAuthRepository`, `FirestoreSyncRepository`, `ListenTogetherManager`, `MainActivity` | `AppModule.kt`, `SecurityRedactor.kt`, `LofiQLogger.kt`, `AuthRepository.kt`, `SpotifyAuthRepository.kt`, `FirebaseAuthRepository.kt`, `FirestoreSyncRepository.kt`, `ListenTogetherManager.kt`, `MainActivity.kt` | `[SOURCE VERIFIED]` + `AuthWebViewPolicyAndLoggingTest` | **Remediated** | None in source; verified non-leakage on release APK logging awaits device logcat check |
| **LOFIQ-SEC-03** | **Medium** | `app/build.gradle.kts:73` had `isMinifyEnabled = false` and omitted `isShrinkResources = true`; `proguard-rules.pro` lacked targeted rules for security & Firebase components | Enabled `isMinifyEnabled = true` and `isShrinkResources = true` for `release` (and inherited `benchmark`); updated `proguard-rules.pro` with Log debug stripping + scoped Hilt/Serialization/Room/Media3/Firebase/JS-bridge/Keystore keep rules | `app/build.gradle.kts`, `app/proguard-rules.pro` | `[SOURCE VERIFIED]` (`compileReleaseKotlin` + `testReleaseUnitTest` pass cleanly) | **Partially remediated (Requires Release APK Runtime Verification)** | Signed Release APK assembly/run against R8 obfuscated DEX intentionally deferred per no-APK freeze (`[UNVERIFIED]` at runtime) |
| **LOFIQ-SEC-04** (+ Playback Auth Host) | **Medium / Low** | `SpotifyTokenManager` offscreen `@JavascriptInterface` WebView lacked `shouldOverrideUrlLoading` allowlist & origin verification; `LoginSheet` & `SpotifyLoginDialog` used permissive substring host checks, allowed non-HTTPS/external `Intent.parseUri`, and lacked explicit `MIXED_CONTENT_NEVER_ALLOW` + SSL cancellation; `PlaybackModule.kt:56` used `.contains("youtube.com")` (vulnerable to `evil-youtube.com`) | Implemented `AuthWebViewPolicy` with strict parsed HTTPS scheme/host/subdomain matching; locked `SpotifyTokenManager` exclusively to official Spotify origins & verified `currentCommittedUrl` inside `TokenBridge`; blocked non-HTTPS & external `Intent.parseUri` inside login WebViews; cancelled SSL errors cleanly; tightened `PlaybackModule` to `isYouTubePlaybackAuthHost(host)` | `AuthWebViewPolicy.kt`, `SpotifyTokenManager.kt`, `LoginSheet.kt`, `SpotifyLoginDialog.kt`, `PlaybackModule.kt` | `[SOURCE VERIFIED]` + `AuthWebViewPolicyAndLoggingTest` | **Remediated** | Live interactive Google/Spotify sign-in UI verification requires device execution (`[UNVERIFIED]`) |
| **LOFIQ-SEC-05** | **Low-Med** | `DeveloperScreen.kt` embedded a hardcoded 6-digit client passcode dialog unlocking `ResolverDiagnosticsScreen` in Release builds | Deleted the hardcoded passcode & passcode dialog completely; confined `ResolverDiagnosticsScreen` navigation and diagnostic route strictly behind `BuildConfig.DEBUG` | `DeveloperScreen.kt`, `MainScreen.kt` | `[SOURCE VERIFIED]` + `AuthWebViewPolicyAndLoggingTest` | **Remediated** | Note client public Innertube keys (`AIzaSy...`) & JioSaavn DES-ECB remain upstream API protocol realities rather than LofiQ secrets |
| **LOFIQ-SEC-06** | **Low** | `network_security_config.xml` exempted `krcs.kugou.com` for cleartext HTTP and `KugouLyricsProvider.kt` queried `http://` | Verified `https://krcs.kugou.com/search?...` returns TLS `HTTP 200`, updated `KugouLyricsProvider` endpoints to `https://`, and removed the cleartext exception from `network_security_config.xml` | `KugouLyricsProvider.kt`, `network_security_config.xml` | `[SOURCE VERIFIED]` (live HTTPS check `STATUS=200` + `AuthWebViewPolicyAndLoggingTest`) | **Remediated** | Lyrics fetch runtime inside Android APK awaits device check |
| **LOFIQ-SEC-07** | **Low-Med** | `AppUpdateManager.verifyApkPackage` returned `true` when `pm == null`, didn't validate signing certificates, accepted missing checksum in `downloadApk` or arbitrary HTTPS `apkUrl`, and didn't append `_nocache=` on client requests; Netlify `web/_headers` had `max-age=3600` & CI skipped `SHA256SUMS.txt` error check | Enforced fail-closed OTA checks in `AppUpdateManager`: null `PackageManager` returns `false`, missing/malformed SHA-256 rejected, untrusted `apkUrl` origins rejected, APK signing certificates verified against `PRODUCTION_CERT_SHA256` + installed certs, and `_nocache=<timestamp>` + `no-cache` headers added client-side. Left `web/_headers` & release scripts untouched per strict OTA freeze | `AppUpdateManager.kt`, `UpdateNotificationReceiver.kt`, `AppUpdateManagerTest.kt`, `AppVersionAndReleaseIntegrityTest.kt` | `[SOURCE VERIFIED]` + `UpdateSecurityAndStorageRoomTest` + `AppUpdateManagerTest` + `AppVersionAndReleaseIntegrityTest` | **Mitigated / Client Remediated (Infra Pending)** | Requires separate authorized update to `web/_headers` (Netlify `max-age=0`) and `.github/workflows/android-release.yml` (`SHA256SUMS.txt` strict verification) |
| **LOFIQ-SEC-08** | **Low** | `ListenTogetherManager` used 4-digit `Random.nextInt(1000,9999)` room codes, lacked TTL expiration & client rate limits; `TrackDownloadManager` deleted arbitrary `File(targetPath)` without directory containment and queried deprecated `MediaStore.DATA`; `FirestoreSyncRepository` stored raw `sourceUrl` from cloud without URI validation; legacy `allow read` permitted room `list` enumeration | Switched room generation to 8-char `SecureRandom` (`^SRG-[A-Z0-9]{8}$`), tightened code normalization, added 12h TTL expiration, 5-attempt / 30s join rate limiter, and artwork URL sanitization; added `SafeFilePathValidator` containment + `..` collapse + scoped `_ID` MediaStore queries in `TrackDownloadManager`; sanitized cloud `sourceUrl` in `FirestoreSyncRepository`; hardened `firestore.rules` (`allow get` vs host-only `allow list`, regex, TTL, 50-listener cap) | `SafeFilePathValidator.kt`, `TrackDownloadManager.kt`, `FirestoreSyncRepository.kt`, `ListenTogetherManager.kt`, `firestore.rules` | `[SOURCE VERIFIED]` + `UpdateSecurityAndStorageRoomTest` + `node test/firestore_rules_test.js` (**60/60** pass) + `ListenTogetherLifecycleTest` | **Client Remediated / Firestore Rules Staged** | Updated `firestore.rules` must be deployed via authorized `firebase deploy --only firestore:rules` (not pushed in this task) |

---

## 2. Secure Credential Architecture & Key Management

- **Cryptographic Engine ([AesGcmCryptoEngine.kt](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/security/AesGcmCryptoEngine.kt))**:
  - Backed by `KeyStore.getInstance("AndroidKeyStore")` under alias `lofiq_credential_master_key_v1`.
  - 256-bit AES key (`PURPOSE_ENCRYPT or PURPOSE_DECRYPT`), `BLOCK_MODE_GCM`, `ENCRYPTION_PADDING_NONE`, `setRandomizedEncryptionRequired(true)`.
  - Every `encrypt(...)` generates a fresh hardware/TEE-provided **12-byte random IV/nonce**, authenticates ciphertext with a **128-bit GCM tag**, and binds `associatedData` (`keyName.toByteArray(UTF_8)`) via `cipher.updateAAD(...)` to prevent cross-key ciphertext substitution.
  - Zero hardcoded keys; zero Base64/XOR obfuscation substitutes; zero plaintext fallbacks on Keystore errors.
- **Centralized Store & Safe Migration ([SecureCredentialStore.kt](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/app/src/main/java/com/lofiq/core/security/SecureCredentialStore.kt))**:
  - Encrypted DataStore file: `lofiq_secure_credentials.preferences_pb` guarded by `Mutex`, keeping an in-memory map for fast read-through without blocking Main Thread frame renders.
  - **Idempotent Legacy Migration**:
    1. Checks persisted `__migrated_v1_<migrationId>` flag under `Mutex`.
    2. Recovers gracefully if interrupted between encrypted write and plaintext removal (verifying existing encrypted read-back first).
    3. Reads legacy plaintext -> encrypts -> writes encrypted envelope -> reads back & decrypts -> verifies exact equality -> removes legacy plaintext key -> persists completion marker.
    4. On Keystore failure or tampered ciphertext (`AEADBadTagException` / `KeyPermanentlyInvalidatedException`), leaves unrelated Downloads, Local Music, Favorites, Playlists, and History completely untouched, quarantines only the unreadable secret entry, sets `SecureStorageStatus.REAUTH_REQUIRED` / `KEYSTORE_UNAVAILABLE`, and downgrades auth cleanly to Guest rather than crashing.
- **Protected Credentials & Lifecycle**:
  - **YouTube Music** (`AuthRepository.kt`): encrypts cookies, email, and channel ID (`ytm_session_cookies`, `ytm_user_email`, `ytm_user_channel_id`). Uses `sessionGeneration: AtomicLong` so concurrent `signOut()`/`saveCookiesAndSyncProfile()` cannot commit stale sessions, and clears **only** Google/YouTube WebView cookies on sign-out.
  - **Spotify** (`SpotifyAuthRepository.kt`): encrypts cookies (`sp_dc`), email, and user ID independently (`spotify_session_cookies`, `spotify_user_email`, `spotify_user_id`), guarded by its own `sessionGeneration`.
  - **FCM** (`LofiQFirebaseMessagingService.kt` + `MainActivity.kt` startup IO check): encrypts refreshed and migrated FCM tokens into `fcm_registration_token`, removing `fcm_token` from `lofiq_fcm_prefs.xml` after verified read-back.

---

## 3. Backup Privacy Policy (`backup_rules.xml` & `data_extraction_rules.xml`)

| Data Store / File | Sensitivity | Legacy & Cloud / Device-Transfer Policy | Rationale |
|---|---|---|---|
| `files/datastore/lofiq_secure_credentials.preferences_pb` | Encrypted auth secrets | **Excluded** | Bound to non-exportable local `AndroidKeyStore` hardware key |
| `files/datastore/lofiq_auth_preferences.preferences_pb` & `lofiq_spotify_preferences.preferences_pb` | Account profiles / legacy keys | **Excluded** | Prevents account identity/session metadata extraction |
| `shared_prefs/lofiq_fcm_prefs.xml` | Push token & timestamp | **Excluded** | Device-specific registration state; never backed up |
| `files/datastore/lofiq_search_history.preferences_pb` | Search queries & clicked songs | **Excluded** | Personal user search privacy |
| `files/datastore/lofiq_user_preferences.preferences_pb` | Taste signals, account scope, settings | **Excluded** | Contains `preferred_music_account_scope_v1` + listening tastes |
| `shared_prefs/lofiq_crash_state.xml` & `app_webview/` | Crash traces & WebView cookies/cache | **Excluded** | Prevents stack-trace / residual browser cookie extraction |
| `databases/lofiq_music.db*` (`-wal`, `-shm`) | Favorites, playlists, history, file paths | **Excluded** | Private listening history and device download paths |
| `lofiq_update_prefs.xml`, `lofiq_sync_diagnostics.xml`, `lofiq_bg_sync_prefs.xml`, `lofiq_user_onboarding_prefs.preferences_pb` | Non-sensitive operational metadata | **Retained** | Non-sensitive deferral/onboarding/sync cadence flags |

---

## 4. Network, WebView, OTA, File, Live Room, Component & Build Hardening Summary

- **WebView & Outbound Auth Headers**:
  - `AuthWebViewPolicy` uses strict URI/authority validation (rejecting `@` userinfo, IP literals, non-HTTPS, `file://`, `content://`, `intent://`, `market://`, `javascript:`, `spotify:`).
  - `LoginSheet` and `SpotifyLoginDialog` disable file/content access, force `MIXED_CONTENT_NEVER_ALLOW`, toggle WebView debugging strictly with `BuildConfig.DEBUG`, cancel SSL errors, and drop `Intent.parseUri` launches.
  - `SpotifyTokenManager` validates `AuthWebViewPolicy.isAllowedSpotifyTokenWebViewUrl` on navigation, JS injection, and inside `TokenBridge.onTokenPayload`.
  - `PlaybackModule.kt` guards cookie/authorization attachment with `isYouTubePlaybackAuthHost(host)` rather than `.contains("youtube.com")`.
- **Logging & Privacy Preservation**:
  - Zero analytics, Crashlytics, or ad SDKs added (privacy posture preserved 100%).
  - `HttpLoggingInterceptor` runs ONLY in `BuildConfig.DEBUG` with auth/cookie headers redacted; `LofiQLogger` scrubs headers/tokens/queries/emails/UIDs via `SecurityRedactor` and disables `liveLogs`/`Log.d` retention in Release.
- **OTA Verification**:
  - `AppUpdateManager` requires valid 64-hex SHA-256 digests, trusted HTTPS update origins, non-null `PackageManager`, valid archive structure, package ID & newer `versionCode` check, signing certificate verification against `PRODUCTION_CERT_SHA256` (`6231bd27...`) & installed certs, and appends `_nocache` + `no-cache` headers cleanly.
- **File Containment & Scoped Storage**:
  - `TrackDownloadManager` rejects `..` filename segments, validates every `File` deletion path against canonical managed LofiQ roots via `SafeFilePathValidator`, restricts `content://` deletes to `MediaStore.AUTHORITY`, and replaces deprecated `MediaStore.DATA` delete filters with scoped `Music/LofiQ` `_ID` lookups. `FirestoreSyncRepository` strips non-HTTP(S) `sourceUrl` strings from cloud documents.
- **Live Rooms (`ListenTogetherManager` + `firestore.rules`)**:
  - `SecureRandom` 8-character codes (`SRG-XXXXXXXX`), strict traversal-safe regex (`^SRG-[A-Z0-9]{4,12}$`), 12-hour `expiresAtMs` TTL, 5-attempt / 30s join rate limit, emoji allowlist validation, and remote song `artworkUrl` sanitization. Local `firestore.rules` updated with code regex, active expiry guard, and 50-listener cap (verified by `test/firestore_rules_test.js`).
- **Android Components & IPC**:
  - Audited `AndroidManifest.xml`, `file_paths.xml`, services, receivers, and all `PendingIntent`s (100% `FLAG_IMMUTABLE`). Hardened `UpdateNotificationReceiver` intent extra sanitization. Kept `LofiQMediaSessionService` media controls functioning cleanly.
- **Release R8 Hardening**:
  - Enabled `isMinifyEnabled = true` and `isShrinkResources = true` in `app/build.gradle.kts` (`release` and derived `benchmark`) with scoped ProGuard rules in `app/proguard-rules.pro`. Zero dependency upgrades introduced.

---

## 5. Verification Results (`[TEST VERIFIED]` & `[SOURCE VERIFIED]`)

- **Kotlin Compilation (Zero Errors)**:
  - `./gradlew compileDebugKotlin` -> **PASSED**
  - `./gradlew compileReleaseKotlin` -> **PASSED** (with R8 config & release buildConfig)
- **Debug Unit Tests (`testDebugUnitTest`)**:
  - **462 total · 432 passed · 0 failed · 30 pre-existing skipped** (`LiveResolver*`, `YouTubeClient*`, `InnerTubeClientProbe*`, `@Ignore`d `ScreenOffPlaybackRegressionTest` & `PlaybackEngineGaplessCrossfadeTest`)
  - Includes **19 / 19 new security tests passing** (`SecureCredentialStoreAndMigrationTest`: 8, `AuthWebViewPolicyAndLoggingTest`: 5, `UpdateSecurityAndStorageRoomTest`: 6), plus `PerformanceRegressionInvariantTest`, `ProfileAccountMenuTest`, `AppUpdateManagerTest`, `AppVersionAndReleaseIntegrityTest`, `ListenTogetherLifecycleTest`, and `Fix18QueueAccuracyAndLanguageLockTest`.
- **Release Unit Tests (`testReleaseUnitTest`)**:
  - **462 total · 432 passed · 0 failed · 30 skipped** (**19 / 19 new security tests passing** under Release BuildConfig!).
- **Firestore Security Rules Simulation (`node test/firestore_rules_test.js`)**:
  - **60 / 60 passed, 0 failed**.

---

## 6. Final Security Verification & Remaining Risk Review

### 6.1 Firebase Configuration (`google-services.json`) Impact & Legitimate Requirements
- **Why `app/google-services.json.example` Was Used During Verification Builds**:
  - [`.gitignore`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/.gitignore#L30-L31) intentionally excludes `app/google-services.json` from source control while tracking `app/google-services.json.example`.
  - [`.github/workflows/android-release.yml`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/.github/workflows/android-release.yml#L76-L79) falls back to copying `app/google-services.json.example` if `app/google-services.json` is absent. During verification runs here, `.example` was copied transiently and deleted in a `finally` block (`Test-Path app/google-services.json == False`).
- **Runtime Impact When `app/google-services.json` Contains Placeholder Values**:
  - **Firebase Auth**: Google Sign-In (`GoogleSignInOptions`) & Firebase Auth initialization fail against placeholder `123456789000` / `your-firebase-project-id` / `AIzaSy_YOUR_DUMMY_FIREBASE_API_KEY_HERE`.
  - **App Check (`PlayIntegrityAppCheckProviderFactory` / Debug)**: Attestation fails because project number, package name (`com.sargamify.app`), and Play Integrity / SHA-256 bindings do not correspond to the real Firebase project.
  - **FCM Push Notifications**: Firebase Messaging token registration (`FirebaseMessaging`) cannot bind to a valid sender ID (`project_number`) and receives invalid/failed registrations.
  - **Cloud Sync (`FirestoreSyncRepository`) & Listen Together (`ListenTogetherManager`)**: Both fail auth (`signInAnonymously()` / user sign-in) and read/write against non-existent placeholder project IDs.
  - **Unit Tests vs Production Builds**: JVM unit tests compile and pass because Firebase calls in unit tests are mocked or not executed, **NOT** because `.example` is runtime-functional.
- **Exact Legitimate Requirements**:
  1. Owner must obtain the real `google-services.json` from the authoritative Firebase Console project for package `com.sargamify.app`, with both Debug and Production Release signing SHA-256 (`62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11`) registered as Android app fingerprints and OAuth Web Client ID configured.
  2. Place `app/google-services.json` locally only (remaining gitignored), and for CI/release pipelines add a Base64 GitHub Secret (e.g. `GOOGLE_SERVICES_JSON_BASE64`) in `.github/workflows/android-release.yml` that **fails closed** rather than silently substituting `google-services.json.example` into a production APK.

### 6.2 Secure Credential Migration & Keystore Edge-Case Audit
- **Verified Code Paths (`AuthRepository.kt`, `SpotifyAuthRepository.kt`, `LofiQFirebaseMessagingService.kt`, `SecureCredentialStore.kt`)**:
  - **Partial / Interrupted Migration**: Each credential (`cookies`, `email`, `channelId` / `id`) is migrated independently via `SecureCredentialStore.migrateLegacySecret(...)` under `migrationMutex`, reading back and verifying decrypted plaintext equality before removing the legacy key. `migrationAttempted` is now set to `true` only if **all three** migrations return `true`.
  - **Transient `KEYSTORE_UNAVAILABLE`**: Preserves legacy DataStore plaintext AND `IS_LOGGED_IN`, while returning `null` from `getCookies()` (fail closed, zero plaintext cookie fallback) so later startups retry migration cleanly.
  - **Permanent `REAUTH_REQUIRED` / Tampered Ciphertext**: Resets `IS_LOGGED_IN = false` cleanly without deleting Downloads, Local Music, Favorites, Playlists, or History. Note: non-secret display metadata (`email` / `channelId` / `id`) in `userAccount` / `spotifyAccount` still falls back to legacy prefs if unremoved, whereas session cookies never fall back to plaintext.
  - **Independent Sign-Out**: Confirmed YTM `signOut()` and Spotify `signOut()` clear only their own `SecureCredentialStore` entries, legacy prefs, and domain-scoped WebView cookies.
- **Physical-Device Verification Checklist Required (`[UNVERIFIED]` on Hardware TEE)**:
  1. Pre-upgrade legacy DataStore & `lofiq_fcm_prefs` -> upgrade launch -> confirm seamless auto-login + deletion of legacy cookie/token plaintext keys.
  2. Cold boot / forced process kill during migration -> restart -> confirm idempotent recovery.
  3. Simulated keystore invalidation (e.g., backup restore to another device / cleared hardware keystore) -> confirm Guest downgrade with clean re-auth prompt and preserved local library.

### 6.3 Production Update (`AppUpdateManager`) Compatibility & Required Infra Fixes
- **Confirmed Compatible**:
  - `web/version.json` top-level and `android` fields (`versionCode: 74`, `versionName: "1.2.1"`, `apkUrl: "/downloads/LofiQ.apk"`, 64-hex `checksum`), canonical path `web/downloads/LofiQ.apk`, and pinned cert `6231bd272c05446d273eb041a20d46cba0e908848c9bbab34f3c1542cedc0a11` align 100% with `AppUpdateManager`.
  - `AppUpdateManager.verifyApkPackage(...)` validates incoming APKs against active `apkContentsSigners` (`includeSigningHistory = false`) while checking upgrade continuity against `installedCerts` (`includeSigningHistory = true`), preventing historical rotated certs from validating active incoming APKs.
- **Required Infrastructure Changes Outside Client Freeze (Do Not Deploy Unapproved)**:
  1. [`web/_headers`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/web/_headers#L3-L5): Change Netlify `/downloads/*` `Cache-Control` from `public, max-age=3600, must-revalidate` to `public, max-age=0, must-revalidate` to match [`web/vercel.json`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/web/vercel.json#L13-L23).
  2. [`.github/workflows/android-release.yml`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/.github/workflows/android-release.yml#L167): Remove `|| true` on the `SHA256SUMS.txt` update step, and extend [`scripts/validate_release_artifacts.mjs`](file:///c:/Users/Afsal%20Hashim/Desktop/LofiQ-Music/scripts/validate_release_artifacts.mjs) to enforce `web/downloads/SHA256SUMS.txt` parity for `*LofiQ.apk`.

### 6.4 Firestore Rules Compatibility & Staged Deployment Plan
- **Confirmed Fixes & Legacy Client Compatibility (`firestore.rules:272-301`)**:
  - Split `allow read` on `/listen_together_rooms/{roomCode}` into:
    - `allow get`: active rooms OR host OR existing participant (`resource.data.participants`), supporting exact lookups by legacy 4-char (`SRG-XXXX`) and FIX 19 8-char (`SRG-XXXXXXXX`) clients cleanly.
    - `allow list`: restricted strictly to `isAuthenticated() && isRoomHost(resource.data)`, supporting `cleanupHostInactiveRooms(hostId)` while blocking room enumeration database-wide.
  - `create` permits existing 4–12 char codes (`^SRG-[A-Z0-9]{4,12}$`) and treats `expiresAtMs` optionally so legacy clients keep working during rollout before future tightening to `{8,12}` and required `expiresAtMs`.
  - **Rate Limiting Boundary**: Client throttling (`MAX_FAILED_JOIN_ATTEMPTS = 5` in `30_000L` ms in `ListenTogetherManager`) reduces casual UI brute force only; real server protection relies on 8-char `SecureRandom` entropy (~`32^8`), blocking `list` queries, and **Firebase App Check enforcement** (configured in Firebase Console after deploying real `google-services.json`).
- **Staged Deployment Plan (Requires Approval)**:
  1. Deploy staged `firestore.rules` (`firebase deploy --only firestore:rules`) after verifying real Firebase project targets.
  2. Ship FIX 19 clients with 8-char codes & `expiresAtMs`; once legacy `versionCode < 75` clients age out, optionally narrow rule regex to `^SRG-[A-Z0-9]{8,12}$` and require `expiresAtMs`.
  3. Monitor App Check metrics before toggling Firestore App Check enforcement ON.

### 6.5 Release R8 / Shrinker Analysis & Signed Release Runtime Checklist
- **Risk Assessment (`app/proguard-rules.pro` with `isMinifyEnabled = true`, `isShrinkResources = true`)**:
  - `compileReleaseKotlin` + `testReleaseUnitTest` verify compilation and JVM behavior **only** — they do **NOT** exercise R8 shrinking/obfuscation (`minifyReleaseWithR8`).
  - Added explicit keep rules for Hilt `@EntryPoint` interfaces (`BackgroundSyncWorker`, `AppUpdateWorker`, `LofiQFirebaseMessagingService`, `MusicWidgetManager`), `ListenableWorker` constructors, `@Serializable class com.lofiq.**` + `KSerializer`, Room DAOs/DB, Media3 ExoPlayer/Session/DataSource, Firebase Auth/Firestore/Messaging/AppCheck, `androidx.credentials.**`, `com.google.android.libraries.identity.googleid.**`, `com.google.android.gms.auth.api.signin.**`, `SpotifyTokenManager$TokenBridge`, and `AndroidKeyStoreAesGcmCipher`.
  - Audited reflection & JSON paths: `FirestoreSyncRepository` / `ListenTogetherManager` read fields explicitly rather than POJO `toObject()`, Retrofit service interfaces aren't used for REST reflection, `LofiQApp.kt:98` `Class.forName` for `DebugAppCheckProviderFactory` is `BuildConfig.DEBUG`-only with fallback to `PlayIntegrityAppCheckProviderFactory`, and `Kyant0/backdrop` (`com.lofiq.ui.backdrop`) uses Compose/Android SDK 33 `RuntimeShader` directly without reflection.
- **Signed Release APK Runtime Checklist Required Before Distribution**:
  1. Auth & Credentials: Google Sign-In (`GoogleSignInClient`), YTM WebView login, Spotify `TokenBridge` harvest, App Check token exchange in Release.
  2. Media & Playback: ExoPlayer dual-player handover/crossfade, `LofiQMediaSessionService` notification controls, OkHttp Media3 DataSource streaming, Room persistence + Coil artwork loading.
  3. Serialization & Resolvers: Cold-boot `HomeFeedCacheManager` deserialization, `QueueSnapshot` pause restore, YouTube/JioSaavn stream extraction, `TrackIdentityMatcher`.
  4. UI & Shaders: Liquid Glass (`Kyant0/backdrop`) blur/lens rendering, Settings, Search, Downloads, `AppUpdateManager` OTA dialog, `AppUpdateWorker` & `BackgroundSyncWorker` background execution.

### 6.6 Pending Verification & Infrastructure Actions (Outside Analysis/Local Code Freeze)

1. **Physical-Device Release APK QA (`[UNVERIFIED]`)**: Once authorized to build a signed Release APK (with real `app/google-services.json` and production keystore), execute the R8 + Hardware TEE checklist in Sections 6.2 and 6.5.
2. **Production Infrastructure Changes (Requires Separate Approval)**:
   - Supply authentic `app/google-services.json` locally (gitignored) and `GOOGLE_SERVICES_JSON_BASE64` fail-closed CI secret in `.github/workflows/android-release.yml`.
   - Update Netlify `web/_headers` `/downloads/*` `Cache-Control` from `max-age=3600` to `public, max-age=0, must-revalidate`.
   - Remove `|| true` on `SHA256SUMS.txt` in `.github/workflows/android-release.yml` and validate `SHA256SUMS.txt` inside `scripts/validate_release_artifacts.mjs`.
   - Deploy updated `firestore.rules` via `firebase deploy --only firestore:rules` and enable App Check enforcement cleanly in Firebase Console.
3. **Unrelated Findings Previously Documented (Unmodified Per Strict Scope Control)**:
   - Audio routing Slot B (`AudioRoutingManager`), persistent multi-band/PEQ EQ, `AudioPipelineMonitor` fallback strings, Room `fallbackToDestructiveMigration()`, un-`@Ignore`d screen-off/crossfade suites, chunked `512 KB` YT range transport, multi-tab Search, and `48.dp` UI touch targets remain documented in `docs/audit/07_MISSING_FEATURES_AND_IMPROVEMENT_ROADMAP.md` cleanly outside FIX 19.
