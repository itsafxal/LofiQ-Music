# 13 — Production Infrastructure, Signing & Distribution QA (`LOFIQ FIX 30 Consolidated`)

## 1. Automated CI, Manifest & Script Validation

| Validation Script / Suite | Observed Output | Status |
|---|---|---|
| **`node test/release_infra_test.mjs`** | **`11 passed, 0 failed`** (`FirebaseConfigValidator` checks, `_headers`/`vercel.json` cache parity, fail-closed `android-release.yml`, checksum/manifest mismatch, strict `EXPECT_PRODUCTION_KEY=true`, empty/corrupt/missing APK negative checks) | **PASS** |
| **`node test/firestore_rules_test.js`** | **`60 passed, 0 failed`** | **PASS (JS Simulation)** |
| **`node scripts/validate_release_artifacts.mjs` (default diagnostic)** | Exits **`0`** on `web/downloads/LofiQ.apk` (`23,150,314` bytes, `v1.2.1`, Build `74`, `SHA-256: f02f5357...`) with explicit warning (`CN=Android Debug` `dadc5f54...`) | **PASS WITH WARNING** *(Not production-authorized)* |
| **`EXPECT_PRODUCTION_KEY=true node scripts/validate_release_artifacts.mjs`** | **Exits `1` (Fail-Closed Error)** reporting 3 exact violations: cert SHA-256 mismatch (`dadc5f54...` != `6231bd27...`), `CN=Android Debug`, and V1=`false` | **FAIL-CLOSED CONFIRMED** |
| **`node scripts/verify_dual_deployments.mjs`** | **Exits `1` (`SYNCHRONIZATION FAILURE`)**: Vercel (`v1.2.1` Build `74`, `23,150,314` bytes) vs Netlify (`v1.0.1` Build `64` manifest / Build `63` `v2.5.3` binary, `22,646,728` bytes) | **FAIL (LIVE DIVERGENCE)** |

---

## 2. Cryptographic Signing Provenance Investigation across All Accessible Artifacts

Direct inspection via `apksigner verify --verbose --print-certs`, `aapt dump badging`, and `keytool` revealed **four distinct debug-originated signing states** across historical/current artifacts:

| Artifact / Source | Package / Internal Version | Size (bytes) | Signing Certificate DN & SHA-256 Fingerprint | V1 / V2 / V3 | Notes |
|---|---|---|---|---|---|
| **Pinned Production Target (`AGENTS.md` / `AppUpdateManager` / CI)** | `com.sargamify.app` | — | SHA-256: `62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11` | Must be `true / true / true` | `validate_release_artifacts.mjs` & `android-release.yml` also forbid `CN=Android Debug` |
| **Live Netlify Backup (`mybackuplofiq.netlify.app/downloads/LofiQ.apk`)** | `com.sargamify.app` · `versionCode=63`, `versionName="2.5.3"` *(manifest claims Build `64` `1.0.1`)* | `22,646,728` | `C=US, O=Android, CN=Android Debug`<br>SHA-256: **`62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11`** | `false / true / false` | **CRITICAL FINDING**: The pinned `62:31:BD:...` fingerprint itself carries `DN: C=US, O=Android, CN=Android Debug` on an earlier CI/dev keystore! |
| **Repo Canonical `web/downloads/LofiQ.apk` & Live Vercel (`lofiq-web.vercel.app`)** | `com.sargamify.app` · `versionCode=74`, `versionName="1.2.1"` | `23,150,314` | `CN=Android Debug, O=Android, C=US`<br>SHA-256: `DADC5F54EF7568343C46B9B9A31E5D692C344F0ADA5359A30F1362EBB31CAE62` | `false / true / true` | Different machine debug key from `62:31:BD:...`; incompatible in-place Android upgrade |
| **Local Workstation `~/.android/debug.keystore` (`LofiQ-FIX30-Latest-debug.apk` & `LofiQ-FIX30-Benchmark-QA.apk`)** | `com.sargamify.app` · `versionCode=74`, `versionName="1.2.1"` | `35,026,625` (Debug)<br>`9,633,237` (Benchmark R8) | `C=US, O=Android, CN=Android Debug`<br>SHA-256: `17:E1:D3:58:60:D0:A0:1A:57:4C:91:68:E8:DA:0E:4E:7C:AA:8F:66:A0:AA:9C:25:31:1E:D3:57:07:A2:E5:61` | `false / true / false` | Used solely for local QA builds; **never** publishable via production OTA |
| **Genuine Signed Production Release APK** | — | — | **ABSENT LOCALLY (`BLOCKED`)** | — | No `.jks` or `local.properties` exists in workspace |

> [!CAUTION]
> **Critical Owner Action Required on Keystore & Pin Alignment**:
> Both `android-release.yml` (line 157) and `scripts/validate_release_artifacts.mjs` (line 291) **reject any certificate whose DN contains `CN=Android Debug`**, even if its SHA-256 matches `62:31:BD:...`. Because the live Netlify Build `63` APK shows `62:31:BD:...` itself had `CN=Android Debug`, shipping via `.github/workflows/android-release.yml` will either fail the `CN=Android Debug` gate if reusing `62:31:BD:...`, OR require generating/supplying a proper **non-Debug production release `.jks`** (`CN=LofiQ Music` / owner org) and **owner-authorized pin update** in `AGENTS.md`, `AppUpdateManager`, `.github/workflows/android-release.yml`, and `validate_release_artifacts.mjs` along with clean upgrade instructions for users currently holding older debug-signed APKs.

---

## 3. OTA, Workflow & Dual-CDN Verification

- **OTA Security (`AppUpdateManagerTest`: `27/27`, `AppUpdateManagerGooglePlayTest`: `4/4`, `AppVersionAndReleaseIntegrityTest`: `8/8`)**: Verified Play vs sideload detection, SHA-256 checksum enforcement, equal/lower `versionCode` loop rejection, relative URL normalization, untrusted redirect host rejection, `REQUEST_INSTALL_PACKAGES` permission, and live primary metadata fetch (`Settings -> Check for Updates`). Live signed-APK installation end-to-end against a production-signed newer version remains **`BLOCKED`** pending release keystore.
- **Dual-CDN Divergence**: Live `Vercel` serves `v1.2.1` (`Build 74`, `SHA-256: f02f5357...`), while `Netlify` serves stale `version.json` `v1.0.1` (`Build 64`) / `LofiQ.apk` `v2.5.3` (`Build 63`, `SHA-256: a4b05df4...`, `22,646,728` bytes). Both `web/_headers` and `vercel.json` + `netlify.toml` have aligned `Cache-Control: public, max-age=0, must-revalidate` for APKs and `no-cache, no-store, must-revalidate` for `version.json`; synchronized live publication awaits owner CI secrets & approval.
- **Recommended Next Version Candidate**: **`versionName = "3.0.0"`**, **`versionCode = 75`** *(chosen over `2.0.0` so both `versionCode = 75 > 74` AND semver `3.0.0 > 2.5.3` stay strictly monotonic above the live Netlify binary `v2.5.3` Build `63`)*. Held strictly unapplied pending explicit owner approval.
- **Recommended Safe Signing Alignment Plan (For Combined Release Master Prompt)**:
  1. Generate/supply one permanent non-Debug `.jks` release keystore (`CN=LofiQ Music` / owner org) stored exclusively in GitHub Secrets (`RELEASE_KEYSTORE_*`) and local gitignored `local.properties`.
  2. Update `AGENTS.md`, `AppUpdateManager.PRODUCTION_CERT_SHA256`, `.github/workflows/android-release.yml`, and `scripts/validate_release_artifacts.mjs` atomically to pin that single non-Debug SHA-256 fingerprint (and remove `CN=Android Debug` ambiguity forever), ensuring V1+V2+V3=`true`.
  3. Because existing `v1.2.1` Build `74` (Vercel) and `v2.5.3` Build `63` (Netlify) carry incompatible `CN=Android Debug` certs (`dadc5f54...` and `62:31:BD:...`), ship `v3.0.0` (`Build 75`) with a clear one-time clean-reinstall migration note on web/release notes.
