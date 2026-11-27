# Android Release Versioning & Distribution Architecture

## 1. Authoritative Versioning Hierarchy
LofiQ enforces a strict, single-source-of-truth versioning architecture:

1. **Gradle Build Configuration (`app/build.gradle.kts`)**:
   - `versionCode` (Integer): Monotonically increasing release integer (e.g. Build 72 -> Build 73 -> Build 74).
   - `versionName` (String): Semantic user-facing release version (e.g. `1.1.9` -> `1.2.0` -> `1.2.1`).
2. **Runtime Installed Package Truth (`AppVersionProvider`)**:
   - The application UI (Settings About, Developer Screen, Profile, Crash Reports) MUST NEVER hardcode version strings or rely solely on compile-time constants.
   - At runtime, `AppVersionProvider` queries the Android OS `PackageManager.getPackageInfo(context.packageName, 0)` via `PackageInfoCompat.getLongVersionCode` to display the actual installed package identity.
3. **Distribution Manifest (`web/version.json`)**:
   - The remote manifest reflects the exact metadata of the APK hosted at `/downloads/LofiQ.apk`.
   - `versionCode` and `versionName` must match `build.gradle.kts`.
   - `checksum` must match the cryptographic SHA-256 of the binary APK.
   - Top-level and nested `android` fields must be 100% synchronized.

---

## 2. Invariant Rules for Release Engineers & AI Agents

- **Monotonic Progression**: Every published release must increment `versionCode` by at least 1 (e.g. V1.1.9 is Build 73 -> V1.2.1 is Build 74).
- **Never Hardcode About Version**: Settings → About must display the runtime `PackageManager` version (`LofiQ Music vX.Y.Z (Build N)`).
- **Atomic Publishing & Closed-Loop CI**: A new version must never be advertised in `version.json` until the corresponding compiled, signed APK is present at `/downloads/LofiQ.apk`. The GitHub Actions release workflow automates this atomically: compiling `assembleRelease`, running `apksigner`, updating `web/downloads/LofiQ.apk`, computing its SHA-256, and committing the synchronized artifacts together.
- **Pre-Install Archive Inspection**: Downloaded APKs must be verified using `PackageManager.getPackageArchiveInfo` before triggering the system installer. If `archiveVersionCode <= installedVersionCode`, the update MUST be aborted and deleted to prevent infinite update loops.
- **Strict Signing Validation**: Production releases must use the authentic production signing key. Ephemeral debug fallback keys are permanently prohibited in production workflows.

---

## 3. Historical Incident Analyses

### 3.1 The V1.0.7 Infinite Update Loop
- **Root Cause**: `.github/workflows/android-release.yml` aborted because `RELEASE_KEYSTORE_BASE64` secret was absent. `web/downloads/LofiQ.apk` remained Build 69 while `version.json` advertised Build 70 with the SHA-256 of the older binary. Users repeatedly downloaded Build 69, which reported 69, triggering endless update prompts.
- **Resolution**: Implemented pre-flight AAPT badging audit in `scripts/validate_release_artifacts.mjs` and pre-install verification guards in `AppUpdateManager`.

### 3.2 The V1.2.1 Release Synchronization & Secrets Audit
- **Root Causes**:
  1. *Perceived Desynchronization*: Tag `v1.2.1` was pushed at 02:38; CI finished assembling and committing the compiled APK (`bfaf912`) at 02:43:45. A user checking GitHub UI during that 5-minute build window observed the previous commit.
  2. *Secondary Hosting Divergence (Netlify)*: Commit `bfaf912` used `[skip ci]`, and pushes via GitHub's default `GITHUB_TOKEN` do not trigger downstream push workflows. Furthermore, `NETLIFY_AUTH_TOKEN` and `NETLIFY_SITE_ID` were unconfigured in GitHub Secrets, causing historical runs of `deploy-dual-web.yml` to fail.
  3. *Ephemeral CI Signing Keystore Fallback*: `android-release.yml` contained a legacy fallback generating an ephemeral `CN=Android Debug` keypair when `RELEASE_KEYSTORE_BASE64` was absent.
- **Permanent Resolution**:
  1. Ephemeral keystore fallback was completely removed. `android-release.yml` now fails closed if `RELEASE_KEYSTORE_BASE64` is missing.
  2. `deploy-dual-web.yml` was upgraded to support `workflow_call`, enabling `android-release.yml` to directly orchestrate dual-website deployment regardless of `[skip ci]`.
  3. Cache headers were hardened to `max-age=0, must-revalidate` for downloads, eliminating stale CDN caching.

---

## 4. Production Release History

### V1.1.9 (Build 73)
- **Version Code**: 73
- **Version Name**: 1.1.9
- **Scope**: npm dependency security remediation, dual hosting deployment validation, and release infrastructure hardening.

### V1.2.1 (Build 74)
- **Version Code**: 74
- **Version Name**: 1.2.1
- **Scope**: Comprehensive 120Hz/144Hz high refresh rate rendering optimization, permanent fix for the 125Hz recursive MediaSession notification loop, monotonic sliding-window rate limiter, and real-device physical verification (0 missed vsyncs, jank reduced by over 96% down to 0.46%–2.59% under active playback, 50+ consecutive track transitions, screen-off background continuity).

---

## 5. Development Isolation & Release Authorization Rules

To prevent premature release notifications and update loops during active development:

1. **No Intermediate Git Pushes During Development**:
   - Commits made while investigating, coding, or fixing tests must remain strictly local.
   - Pushing intermediate commits to GitHub triggers deployment pipelines (e.g. Vercel auto-deploy) which prematurely advertise unverified builds.

2. **Zero-Divergence Manifest & Binary Coupling**:
   - `web/version.json` must NEVER be updated on `main` ahead of the signed binary.
   - The production APK must be compiled, signed, and placed in `web/downloads/LofiQ.apk` before `version.json` advertises the new version code.

3. **Mandatory User Permission Gate Before Release**:
   - An AI agent must complete all local testing and build validation first.
   - The agent must formally request and receive explicit user authorization before executing any production Git push or release tag.

---

## 6. Permanent Canonical Release Architecture & Endpoints

### 6.1 Canonical Repository Path
`web/downloads/LofiQ.apk` is the single permanent canonical Android APK path. Every official release replaces this binary. Historical versioned APKs are archived in GitHub Releases (`LofiQ-vX.Y.Z.apk`).

### 6.2 Dual Distribution Hosting Endpoints
- **Primary Public Portal**: `https://lofiq-web.vercel.app`
  - Manifest: `https://lofiq-web.vercel.app/version.json`
  - Universal APK: `https://lofiq-web.vercel.app/downloads/LofiQ.apk`
- **Secondary Operational Backup**: `https://mybackuplofiq.netlify.app`
  - Manifest: `https://mybackuplofiq.netlify.app/version.json`
  - Universal APK: `https://mybackuplofiq.netlify.app/downloads/LofiQ.apk`

### 6.3 Edge Cache Invalidation Policy
- **Universal APK (`/downloads/LofiQ.apk`)**: `Cache-Control: public, max-age=0, must-revalidate`
- **Release Manifest (`/version.json`)**: `Cache-Control: no-cache, no-store, must-revalidate`, `Pragma: no-cache`, `Expires: 0`
- **In-App Updater Cache Busting**: Client queries append timestamp parameter `?_nocache=<timestamp>` to bypass intermediate HTTP proxies.

---

## 7. Production Release Checklist Reference
All release procedures must strictly follow `docs/PRODUCTION_RELEASE_CHECKLIST.md`.
