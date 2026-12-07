# Unified Official Release Synchronization Architecture

LofiQ Music distributes Android builds from one authoritative pipeline across three channels using identical APK bytes and matching metadata:

```
One Approved GitHub Revision
   └─> One Verified Signed Production APK (V1 + V2 + V3, Non-Debug)
         └─> Generated Canonical Metadata (web/version.json + SHA256SUMS.txt)
               ├─> GitHub Releases (LofiQ-vX.Y.Z.apk + LofiQ.apk + .sha256)
               ├─> Primary Web CDN (Vercel: https://lofiq-web.vercel.app)
               └─> Backup Web CDN  (Netlify: https://mybackuplofiq.netlify.app)
```

---

## 1. Local Workflow & Configuration Roles

| File | Responsibility |
|---|---|
| `.github/workflows/android-release.yml` | Serialized (`cancel-in-progress: false`) build-once pipeline: validates authentic Firebase config + keystore secrets, compiles & tests `assembleRelease` once, enforces V1/V2/V3 & `!CN=Android Debug` & certificate fingerprint match, checks internal APK `package`/`versionCode`/`versionName` parity with Gradle, runs `scripts/sync_release_metadata.mjs` + `EXPECT_PRODUCTION_KEY=true node scripts/validate_release_artifacts.mjs`, publishes GitHub Release assets, updates canonical `web/downloads/LofiQ.apk` + `web/version.json` + `web/downloads/SHA256SUMS.txt`, and invokes `deploy-dual-web.yml`. |
| `.github/workflows/deploy-dual-web.yml` | Runs pre-flight validation, deploys the shared `web/` directory to both Vercel and Netlify, then runs `verify_dual_deployments.mjs` with bounded propagation retries to guarantee byte-for-byte cross-channel synchronization. |
| `scripts/sync_release_metadata.mjs` | Computes exact APK size (`bytes` + `MB`) and SHA-256 directly from the verified APK and updates top-level + nested `android` blocks in `web/version.json` and `web/downloads/SHA256SUMS.txt`. |
| `scripts/validate_release_artifacts.mjs` | Fail-closed pre-flight verifier for `web/version.json`, Gradle `versionCode`/`versionName`, `SHA256SUMS.txt`, ZIP magic header, `apksigner` V1/V2/V3 + `!CN=Android Debug` + cert pin, and `aapt dump badging` package/version parity. |
| `scripts/verify_dual_deployments.mjs` | Post-deploy verifier that streams and hashes live APKs + `/version.json` manifests from Vercel, Netlify, and (when enabled / released) the corresponding GitHub Release asset (`LofiQ.apk`), validating trusted HTTPS redirects, exact byte sizes, SHA-256 parity, ZIP structure, and optional `aapt`/`apksigner` verification. |
| `web/vercel.json`, `web/_headers`, `netlify.toml` | Shared `publish = "web"` directory, clean URLs, `Cache-Control: public, max-age=0, must-revalidate` for `/downloads/*`, and `no-cache, no-store, must-revalidate` for `/version.json`. |

---

## 2. Confirmed Local vs Remote CDN Mismatch Root Causes

Direct probing (`node scripts/verify_dual_deployments.mjs`) confirmed:
- **Primary (`lofiq-web.vercel.app`)**: Serves `v1.2.1` (`Build 74`, `23,150,314` bytes), matching committed repo `web/version.json`.
- **Secondary (`mybackuplofiq.netlify.app`)**: Serves stale `version.json` (`v1.0.1` `Build 64`) and an older APK (`v2.5.3` `Build 63`, `22,646,728` bytes, signed with `CN=Android Debug` carrying pinned SHA-256 `62:31:BD:...`).
- **Confirmed Local Workflow Defects Resolved Locally**:
  1. `android-release.yml` previously allowed concurrent release runs (`cancel-in-progress: true`), only patched checksum fields rather than syncing byte size/version/release date via `sync_release_metadata.mjs`, and did not cross-check `verify_dual_deployments.mjs` against GitHub Release asset parity.
  2. `deploy-dual-web.yml` did not verify GitHub Release asset parity alongside Vercel + Netlify or enforce `VERCEL_TOKEN` awareness when `[skip ci]` bypasses Vercel's native Git app.
- **Remaining Remote Configuration Requiring Owner Access (NOT Modifiable Locally)**:
  1. **Netlify Continuous Deployment / Secrets**: Confirm in Netlify Dashboard -> *Site configuration -> Build & deploy* that publish directory is `web`, branch is `main`, and either automatic Git deploys are disabled in favor of CI (`NETLIFY_AUTH_TOKEN` + `NETLIFY_SITE_ID` in GitHub Secrets) so competing deploys never overwrite each other.
  2. **Vercel Secrets vs Git Integration**: Either configure `VERCEL_TOKEN` (+ optional `VERCEL_ORG_ID` / `VERCEL_PROJECT_ID`) in GitHub Secrets so `deploy-dual-web.yml` deploys Vercel & Netlify deterministically from CI, OR ensure Vercel auto-deploy on `main` does not clash with `[skip ci]` commits (when `VERCEL_TOKEN` is set, CI deploys both platforms from the exact same checkout; auto-deploy on push can be disabled/ignored on `[skip ci]` cleanly).
  3. **Production Keystore & Certificate Pin Alignment**: Because historical Netlify `v2.5.3` (`Build 63`) revealed `62:31:BD:...` itself carried `CN=Android Debug`, and current `web/downloads/LofiQ.apk` (`Build 74`) uses a different debug cert (`dadc5f54...`), any future non-Debug `.jks` production keystore requires explicit owner-approved pin update across `AGENTS.md`, `AppUpdateManager`, `.github/workflows/android-release.yml`, and `scripts/validate_release_artifacts.mjs` plus one-time clean-reinstall guidance for existing debug-signed test installs.
  4. **Authentic Firebase Configuration**: Supply genuine `GOOGLE_SERVICES_JSON_BASE64` in GitHub Secrets (`com.sargamify.app`) matching the official signing SHA-1/SHA-256.

---

## 3. Rollback Procedure

1. Keep version-tagged GitHub Releases (`vX.Y.Z`) and their checksums (`LofiQ-vX.Y.Z.apk.sha256`) immutable.
2. Never decrement `versionCode` in a live release (`AppUpdateManager` and Android package installer strictly enforce monotonic `versionCode`).
3. To roll back a faulty release already visible to OTA clients: tag and dispatch a higher `versionCode` hotfix build from the last healthy commit so `android-release.yml` builds once, verifies, updates GitHub/Vercel/Netlify atomically, and passes `verify_dual_deployments.mjs`.
