# Security and Privacy Audit (`03_SECURITY_AND_PRIVACY_AUDIT.md`)

> **Methodology**: Reviewed against **OWASP MASVS / MASTG** (`STORAGE`, `CRYPTO`, `AUTH`, `NETWORK`, `PLATFORM`, `CODE`, `RESILIENCE`). All credentials/secrets/PINs/tokens observed are **redacted**. Every finding specifies observed source locations (`[SOURCE VERIFIED]`).

---

## 1. Comparative Security Baseline (`[SOURCE VERIFIED]`)

| Control | LofiQ Music | BitChord | LastWave Native | SuvMusic |
|---|---|---|---|---|
| **Credential Storage** | Plaintext DataStore (`lofiq_auth_preferences`, `lofiq_spotify_preferences`) & `SharedPreferences` (`lofiq_fcm_prefs`) | `EncryptedSharedPreferences` (`AES256_SIV`/`AES256_GCM`, `MasterKey`) + fail-closed `openSecure()` | Plaintext DataStore `YtMusicPreferences` (`cookies` map) | `EncryptedSharedPreferences` (`AES256_SIV`/`AES256_GCM`) + plaintext migration |
| **Android `allowBackup` / Cloud Exclusions** | `allowBackup="true"`; excludes only auth & spotify DataStores (leaves `lofiq_music.db`, `search_history`, `fcm_prefs`, `user_preferences` backed up) | `allowBackup="true"`; comprehensive `backup_rules.xml` & `data_extraction_rules.xml` (excludes all auth, plain fallbacks, queues, party secrets, Drive grants) | `allowBackup="true"`; **critical gap**: `data_extraction_rules.xml` excludes ONLY `downloads_restore_prefs.xml` — exposing YTM cookies to backups | `allowBackup="true"`; excludes `suvmusic_secure_session.xml` & `_fallback.xml` (backs up playlists/history DB) |
| **Network Cleartext Policy** | `base-config` `false`, **exception**: `cleartextTrafficPermitted="true"` for `krcs.kugou.com` | `usesCleartextTraffic="false"` in main (`true` only in `dev` flavor manifest) | `base-config` `false`, **loopback only** (`127.0.0.1`, `localhost`) | `usesCleartextTraffic="false"` |
| **Release R8 / Obfuscation** | **DISABLED** (`isMinifyEnabled = false`, `app/build.gradle.kts:73`) | **ENABLED** (`isMinifyEnabled = true`, `isShrinkResources = true`) | **ENABLED** (`isMinifyEnabled = true`, `isShrinkResources = true`) | **ENABLED** (`isMinifyEnabled = true`, `android.enableR8.fullMode = true`) |
| **Release HTTP / Sensitive Logging** | Unconditional `HttpLoggingInterceptor(BASIC)` in `AppModule.kt:42-58`; `LofiQLogger` logs account names/UIDs | `DebugLog` & explicit credential policy; zero HTTP body/cookie dump | Redacted diagnostics / playback probe | `CrashReportSender` redacts secret regexes, **but auto-sends `userName` + `account.email`** |
| **WebView Guardrails** | `LoginDialog`/`SpotifyLoginDialog` allow any `https://` URL + `Intent.parseUri`; `SpotifyTokenManager` lacks `shouldOverrideUrlLoading` allowlist on offscreen JS bridge | `isAllowedDiscordWebUrl` restricts hosts; uses iframe `alert()` instead of `addJavascriptInterface` (`DiscordLoginScreen.kt:28-66`) | Dedicated `PoTokenWebView` / `YouTubeLoginScreen`; BotGuard WebView cleared when idle | `PoTokenWebView` (`@JavascriptInterface`), host-scoped login WebView |
| **OTA Update Verification** | Checks SHA-256 + `packageName` + `versionCode`; gap: `packageManager == null -> true` (`AppUpdateManager.kt:657`), skips APK cert SHA-256 check | Checks size + GitHub digest (when present); ABI split aware; allows install if asset lacks digest | **Fail-closed**: refuses in-app install if GitHub SHA-256 digest is `null`; verifies package name & size (`AppUpdateManager.kt:271`) | **Bypass**: `hashMatches` returns `true` when `expectedSha256 == null` (`UpdateDownloader.kt:200-209`), no version/signer check |

---

## 2. LofiQ Music — Detailed Vulnerability Register (`[SOURCE VERIFIED]`)

### LOFIQ-SEC-01: Plaintext Persistence of YouTube Music & Spotify Session Cookies and FCM Token
- **Affected App**: LofiQ Music
- **Severity**: **High**
- **OWASP / CWE**: MASVS-STORAGE-1, MASVS-STORAGE-2 · CWE-312, CWE-311
- **Source Files**:
  - `app/src/main/java/com/lofiq/auth/AuthRepository.kt:36-48, 135-165`
  - `app/src/main/java/com/lofiq/auth/SpotifyAuthRepository.kt:56-72, 130-145`
  - `app/src/main/java/com/lofiq/notifications/LofiQFirebaseMessagingService.kt:50-54, 110-117`
  - `app/src/main/res/xml/backup_rules.xml:1-7`, `app/src/main/res/xml/data_extraction_rules.xml:1-14`
- **Evidence**: Zero references to `AndroidKeyStore`, `EncryptedSharedPreferences`, or Tink encryption exist across `app/src/main/java`. Raw YouTube `Cookie` headers (containing `SAPISID`, `SID`, `__Secure-3PSID`) and Spotify `sp_dc` cookies are persisted verbatim in plaintext DataStore `.preferences_pb` files. Additionally, `lofiq_fcm_prefs.xml`, `lofiq_search_history`, `lofiq_user_preferences`, and `lofiq_music.db` are **not excluded** in `backup_rules.xml` / `data_extraction_rules.xml` (both start with `<include domain="root" />`).
- **Preconditions**: Rooted device, physical/ADB extraction on debuggable device, or cloud/device backup extraction (for non-excluded files).
- **Impact**: Session hijacking of victim's Google/YouTube Music or Spotify account; exposure of personal search/play history and FCM push registration tokens via device backups.
- **Confidence**: `[SOURCE VERIFIED]`
- **Remediation**: Encrypt session cookies/tokens at rest via Tink/AndroidKeystore `EncryptedSharedPreferences` or an encrypted DataStore `Serializer`, and exclude `lofiq_fcm_prefs.xml`, `lofiq_search_history`, `lofiq_user_preferences`, and `lofiq_music.db` from backups (or disable `allowBackup`). **Complexity**: Medium.

### LOFIQ-SEC-02: Unconditional `HttpLoggingInterceptor.Level.BASIC` Active in Production Releases
- **Affected App**: LofiQ Music
- **Severity**: **Medium**
- **OWASP / CWE**: MASVS-STORAGE-2, MASVS-CODE · CWE-532
- **Source File**: `app/src/main/java/com/lofiq/di/AppModule.kt:39-59` (`provideOkHttpClient`)
- **Evidence**: `HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC }` (`:42-44`) is attached unconditionally to the singleton `OkHttpClient` (`:58`) without checking `BuildConfig.DEBUG`.
- **Preconditions**: Logcat access on device or bugreport dump while running production APK.
- **Impact**: Every HTTP request method, full URL (including query-parameter API keys and search queries), and response status leaks to system Logcat in production builds.
- **Confidence**: `[SOURCE VERIFIED]`
- **Remediation**: Guard interceptor registration with `if (BuildConfig.DEBUG)` and redact query tokens. **Complexity**: Low.

### LOFIQ-SEC-03: R8 Minification & Resource Shrinking Disabled in Release Build
- **Affected App**: LofiQ Music
- **Severity**: **Medium**
- **OWASP / CWE**: MASVS-RESILIENCE-3 · CWE-656
- **Source File**: `app/build.gradle.kts:72-79`
- **Evidence**: `release { isMinifyEnabled = false ... }` (`:73`); `isShrinkResources` omitted.
- **Preconditions**: Public APK downloaded from `lofiq-web.vercel.app`.
- **Impact**: Complete symbols, package structure, hardcoded Innertube keys, Spotify TOTP cipher secret, and hardcoded admin passcode are trivially readable via JADX without symbol stripping or obfuscation.
- **Confidence**: `[SOURCE VERIFIED]`
- **Remediation**: Enable `isMinifyEnabled = true` and `isShrinkResources = true` in `release`, auditing `proguard-rules.pro` for reflection/serialization targets. **Complexity**: Medium (requires full Release QA).

### LOFIQ-SEC-04: Unbounded `WebView` Navigation & `@JavascriptInterface` Scope in Auth Flows
- **Affected App**: LofiQ Music
- **Severity**: **Medium** (`SpotifyTokenManager`) / **Low** (`LoginDialog`, `SpotifyLoginDialog`)
- **OWASP / CWE**: MASVS-PLATFORM-2 · CWE-749, CWE-939
- **Source Files**:
  - `app/src/main/java/com/lofiq/auth/SpotifyTokenManager.kt:151-263` (`harvestViaWebView`, `TokenBridge`)
  - `app/src/main/java/com/lofiq/auth/LoginSheet.kt:269-363`
  - `app/src/main/java/com/lofiq/auth/SpotifyLoginDialog.kt:212-301`
- **Evidence**: `SpotifyTokenManager` registers `@JavascriptInterface` `LofiQSpotifyTokenBridge` on an offscreen `WebView` with `javaScriptEnabled = true` without enforcing `shouldOverrideUrlLoading` domain restrictions (`*.spotify.com`). `LoginDialog` and `SpotifyLoginDialog` permit arbitrary `https://` navigation and execute `Intent.parseUri(url, Intent.URI_INTENT_SCHEME)` for `intent://` URLs.
- **Preconditions**: Redirect from auth page or malicious third-party link inside WebView.
- **Impact**: Untrusted origin inside WebView could invoke `TokenBridge` or trigger external intent schemes.
- **Confidence**: `[SOURCE VERIFIED]`
- **Remediation**: Enforce strict HTTPS host allowlists (`accounts.google.com`, `music.youtube.com`, `accounts.spotify.com`, `open.spotify.com`), check origin URL before handling `TokenBridge` callbacks, and strip unnecessary `Intent.parseUri` handling. **Complexity**: Low-Medium.

### LOFIQ-SEC-05: Hardcoded Developer Passcode, Embedded Client API Keys & Legacy DES-ECB
- **Affected App**: LofiQ Music
- **Severity**: **Low-Medium** (passcode) / **Informational** (public YouTube keys & JioSaavn DES-ECB)
- **OWASP / CWE**: MASVS-RESILIENCE, MASVS-CRYPTO-1 · CWE-798, CWE-321, CWE-327
- **Source Files**:
  - `app/src/main/java/com/lofiq/feature/developer/DeveloperScreen.kt:509, 541` (6-digit hardcoded PIN `"260***"`)
  - `app/src/main/java/com/lofiq/feature/spotify/SpotifyTotpUtils.kt:18-20, 50-54`
  - `app/src/main/java/com/lofiq/data/jiosaavn/JioSaavnCrypto.kt:11, 24`, `DirectHttpProviderAdapter.kt:38, 216` (`DES/ECB/PKCS5Padding`)
  - `YouTubeMetadataProvider.kt`, `YouTubeStreamExtractor.kt`, `AuthRepository.kt`, `ArtistImageProvider.kt` (`AIzaSy...` client keys)
- **Evidence**: Any user or reverse engineer can unlock `ResolverDiagnosticsScreen` (`liveLogs`) using `"260***"` extracted from client DEX. Note `LASTFM_API_KEY` and `LASTFM_API_SECRET` are properly read from build secrets (`app/build.gradle.kts:19-20`).
- **Remediation**: Remove diagnostics UI & passcode gate from release builds (`BuildConfig.DEBUG` only). Note: JioSaavn `DES/ECB/PKCS5Padding` is dictated by JioSaavn's public API response format (identical across BitChord and SuvMusic) and carries low risk only when applied strictly to public CDN URLs. **Complexity**: Low.

### LOFIQ-SEC-06: Cleartext HTTP Permitted for `krcs.kugou.com`
- **Affected App**: LofiQ Music
- **Severity**: **Low**
- **OWASP / CWE**: MASVS-NETWORK-1 · CWE-319
- **Source Files**: `app/src/main/res/xml/network_security_config.xml:10-13`, `KugouLyricsProvider.kt:36, 66`
- **Evidence**: Explicit `<domain-config cleartextTrafficPermitted="true">` allows plaintext HTTP requests to `krcs.kugou.com`.
- **Impact**: On-path network observers can inspect/tamper with requested track metadata and returned LRC payloads.
- **Remediation**: Switch `KugouLyricsProvider` endpoints to `https://` and delete the cleartext domain exception. **Complexity**: Low.

### LOFIQ-SEC-07: OTA Update Verification Edge Cases & Netlify 1-Hour Cache Divergence
- **Affected App**: LofiQ Music
- **Severity**: **Low-Medium**
- **OWASP / CWE**: MASVS-CODE · CWE-494, CWE-347
- **Source Files**: `AppUpdateManager.kt:575-581, 657, 1099-1124`, `web/_headers:5`, `scripts/validate_release_artifacts.mjs`
- **Evidence**: (1) `verifyApkPackage:657` returns `true` when `context.packageManager == null` and does not assert APK signing certificate SHA-256 (`62:31:BD:...`) before triggering installer; (2) `parseAndValidateMetadata:575-581` accepts arbitrary `https://` `apkUrl`s rather than enforcing primary/secondary official hosts; (3) `web/_headers:5` sets `max-age=3600` for `/downloads/*` on Netlify while Vercel uses `max-age=0`, and `android-release.yml:167` ignores `SHA256SUMS.txt` update errors (`|| true`).
- **Remediation**: Fail closed on null `packageManager`, validate `GET_SIGNING_CERTIFICATES` SHA-256 against `62:31:BD:...` in `verifyApkPackage`, pin `apkUrl` origin hosts, and align `web/_headers` to `max-age=0, must-revalidate`. **Complexity**: Low.

### LOFIQ-SEC-08: Logcat Account Display Names/UIDs, Listen Together 4-Digit Room Enumeration & Unbounded File Deletion Check
- **Affected App**: LofiQ Music
- **Severity**: **Low**
- **Source Files**: `LofiQLogger.kt:49-71`, `AuthRepository.kt:167,213`, `ListenTogetherManager.kt:200-201`, `firestore.rules:270-295`, `TrackDownloadManager.kt:804,884`, `FirestoreSyncRepository.kt:69,147`
- **Evidence**: `ListenTogether` uses 4-digit codes (`SRG-1000..9999`, 9k search space) readable/joinable by anonymous Firebase users (`firestore.rules:272-276`); `TrackDownloadManager` constructs `File(entity.sourceUrl)` without canonical directory containment verification before `length()`/`delete()`.
- **Remediation**: Use 6–8 alphanumeric room IDs, gate non-HTTP `sourceUrl` deserialization in `FirestoreSyncRepository`, check `canonicalPath` containment before `File.delete()`, and strip PII/UIDs from `LofiQLogger` in release. **Complexity**: Low.

---

## 3. Notable Security & Privacy Findings in Reference Applications (`[SOURCE VERIFIED]`)

| App | Finding | Severity | File & Line | Evidence |
|---|---|---|---|---|
| **LastWave-Native** | **YTM Session Cookies Exposed to Cloud/Device Backups** | **High** | `AndroidManifest.xml:65`, `YtMusicPreferences.kt:78-97`, `data_extraction_rules.xml:1-9` | `allowBackup="true"` with plaintext DataStore YTM cookies (`SAPISID`/`SID`); `data_extraction_rules.xml` excludes ONLY `downloads_restore_prefs.xml`. |
| **LastWave-Native** | **Room DB Destructive Migration Fallback** | **Medium** | `di/DatabaseModule.kt:324` | `.fallbackToDestructiveMigration()` wipes user Room tables if an unhandled schema migration gap occurs. *(LofiQ has the same risk at `DatabaseModule.kt:23`.)* |
| **SuvMusic** | **Automatic Crash Reports Exfiltrate Account Name & Email PII** | **Medium** | `crash/CrashReportSender.kt:32, 54-76` | Despite regex token redaction in log text (`:121`), sends `userName` & `userEmail` (`account.email` from `SessionManager`) to `https://feedback.suvojeetsengupta.in/api/feedback` automatically on crash. |
| **SuvMusic** | **Optional OTA Checksum Bypassed When Missing; No Signer/Downgrade Check** | **High** | `updater/UpdateDownloader.kt:60, 200-209` | `hashMatches()` returns `true` if `expectedSha256 == null`, and `isValidApk()` checks `packageName` only—no cert fingerprint or `versionCode` check. |
| **BitChord** | **Fallback Plaintext Storage on Keystore Failure / Optional OTA SHA-256** | **Low-Medium** | `auth/EncryptedPrefs.kt:55`, `data/AppUpdateChecker.kt:215-220` | `EncryptedPrefs.open()` degrades to plain prefs on unsupported OEM Keystore (`openSecure()` fails closed properly); `AppUpdateChecker` skips SHA-256 verification if GitHub asset lacks `digest`. |

---

## 4. Privacy Assessment Summary

1. **Best Overall Privacy-Preserving Architecture**: **LofiQ Music** & **BitChord** (tie). LofiQ collects **zero** third-party telemetry, analytics SDKs, Crashlytics, or automated remote crash/usage uploads; listening history, searches, taste signals, and playlists stay strictly local unless the user intentionally signs into Firebase/YTM/Spotify (with default-deny `firestore.rules`). BitChord matches this restraint with superior credential/backup hygiene (`EncryptedPrefs` + exhaustive `backup_rules.xml`).
2. **Weakest Privacy Hygiene**: **SuvMusic** due to `CrashReportSender` pulling `account.email` & `account.name` into remote automated crash POSTs, followed by **LastWave-Native** backing up plaintext YTM cookies.
3. **Android Permissions Footprint**: LofiQ requests 15 permissions (`INTERNET`, media/storage scoped properly with `maxSdkVersion`, `BLUETOOTH`/`BLUETOOTH_CONNECT`, `FOREGROUND_SERVICE*`, `POST_NOTIFICATIONS`, `REQUEST_INSTALL_PACKAGES`, `RECEIVE_BOOT_COMPLETED`). BitChord (`16` incl. `READ_PHONE_STATE`), LastWave (`18` incl. `RECORD_AUDIO`, `MEDIA_PROJECTION`, `ACCESS_WIFI_STATE` for audio capture & LAN/Cast), and SuvMusic (`14` incl. `RECORD_AUDIO`, `WRITE_SETTINGS`) are comparable relative to their extra features.
