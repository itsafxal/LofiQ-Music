# Agent Instructions & Playback Architectural Guidelines

## Strict Operational Rules for AI Agents

1. **Root Directory Cleanliness**:
   - **Never create markdown or text report files in the project root directory**.
   - All documentation, incident analyses, and architectural invariants must reside exclusively inside `docs/`.

2. **Playback Subsystem Modifications**:
   - Before modifying any file in `app/src/main/java/com/lofiq/playback/`:
     - Read and strictly observe `docs/PLAYBACK_RELIABILITY_INVARIANTS.md`.
     - Review `docs/PLAYBACK_INCIDENT_ANALYSIS.md` for historical context on screen-off failures.
     - Execute all checks in `docs/PLAYBACK_REGRESSION_CHECKLIST.md`.
   - Never replace the dual-player gapless/crossfade architecture with a single player.
   - Never acquire unbounded WakeLocks (indefinite wake locks will cause severe battery drain and Play Store policy rejection).
   - Never remove `sessionHandoverCallback` or the idempotent player rebind guard in `LofiQMediaSessionService`.
   - Never drop foreground service status during track transitions or buffering.
   - On cold boot, always restore the playback session in a **paused** state (`isPlaying = false`). Never implement silent autoplay on application launch.

3. **Startup Performance & Offline-First Invariants**:
   - Prioritize reading local cache before performing network requests.
   - Cached data must never be blocked by remote requests (<500ms startup to cached UI).
   - Never replace an already populated Home Screen with a full-page spinner or blank skeleton.
   - Use batch SQLite queries (`getByPrefix`) for shelf deserialization; never loop sequential single-key queries.

4. **Background Synchronization & Battery Protection**:
   - Background catalog sync must run on `Dispatchers.IO` and must never block ExoPlayer audio threads.
   - Background work must be bounded, cancelable, and idempotent.
   - No ordinary background task may depend on exact five-minute timing or continuous polling loops.
   - Cleanly unregister realtime listeners and cancel foreground timers on activity stop / lifecycle teardown.
   - Never preload large artwork collections on metered mobile networks.

5. **Smart Application Update Invariants**:
   - Differentiate Google Play installations from direct APK sideloads.
   - Direct APK updates must always validate SHA-256 checksum and package identity before triggering the system installer.
   - Update notifications must be version-deduplicated (suppress repeated notifications for the same version within 24 hours).
   - Never interrupt or reset active music playback to prompt or install an update. Always warn the user if playback will pause.

6. **Audio Pipeline & Metadata Invariants**:
   - Never fabricate bitrate, codec, or bit-perfect claims. Display "Unknown" or "—" when unverified.
   - Never block audio threads with metadata resolution or reflection. Run all pipeline inspection on Main/IO coroutines.
   - Guard every listener callback against stale ExoPlayer instances during dual-player handovers (`player !== currentObservedPlayer`).
   - The Audio Pipeline dialog must never disrupt, reinitialize, or reset active playback sessions.

7. **Release Integrity & Versioning Invariants**:
   - Never publish or advertise a release before validating its APK artifact and version code progression.
   - The About screen and update comparison must always query the runtime `PackageManager` via `AppVersionProvider`, never hardcoded strings or remote metadata.
   - Never launch the system installer if the downloaded APK's `versionCode` is less than or equal to the currently installed `versionCode`.
   - Never treat opening the installer or downloading an APK as a completed installation.

8. **Playback Intent & Recomposition Invariants**:
   - `playbackIntent` must be explicitly updated on all user controls (`play()`, `pause()`, `stop()`) and respected across automatic track handovers. Handover must never pause an incoming track unless intent is `USER_PAUSED` or `USER_STOPPED`.
   - Never observe high-frequency `playerState` (200ms ticks) in root composables (`HomeScreen`, `MainScreen`). Root UI must observe isolated `currentSongFlow` and `isPlayingFlow` to maintain a 60fps render budget.
   - All auxiliary coroutine jobs (smart recommendations, artwork fetches, shelf preloading) must be cancelled and debounced before launching new requests on track changes.

9. **Strict Git Push & Production Release Authorization Invariants (MANDATORY)**:
   - **No Intermediate Git Pushes During Development**: AI agents must NEVER push incremental commits to GitHub (`git push origin main` or any remote) while actively developing, fixing bugs, or running tests. All development steps and validations must be completed locally.
   - **No Incomplete or Premature Releases**: AI agents must NEVER create or push release tags (`v*.*.*`) or trigger automated release pipelines until all development, bug fixes, and test suites are 100% completed and verified.
   - **Zero-Divergence Manifest & APK Coupling**: `web/version.json` must NEVER be updated on `main` ahead of the signed APK binary. Prematurely advertising a new version in `version.json` while the hosted APK is still an older build causes Vercel to serve stale binaries to users, triggering catastrophic infinite update loops.
   - **Mandatory User Permission Gate Before Release**: Before pushing any production release commits or release tags to GitHub, the AI agent MUST:
     1. Verify all code changes, test suites, and pre-flight validations pass cleanly.
     2. Verify cryptographic signatures (V1, V2, V3) and version code progression.
     3. Formally present the completed release readiness report to the USER and wait for explicit user approval before executing `git push` or creating release tags.
   - **Strict Development / Production Separation**: Development activities must never destabilize or trigger notifications on the production OTA update channel. Update notifications must only be served when a verified, approved, and fully tested stable build is live.

---

## Permanent Production Release, Canonical APK Distribution & OTA Update Protocol

This protocol is a permanent operational standard for LofiQ Music across all future releases and AI agent sessions. Every authorized release must strictly adhere to this end-to-end architecture.

### 1. Canonical Release Artifact Locations
- **Permanent Canonical APK Path**: `web/downloads/LofiQ.apk`
  - GitHub is the authoritative source repository and release artifact origin.
  - Every authorized release replaces the binary at this exact path with the newly compiled, verified production APK.
  - Version-specific historical artifacts are maintained in GitHub Releases (`LofiQ-vX.Y.Z.apk`), never accumulated as loose files in `web/downloads/`.
- **Authoritative Release Manifest**: `web/version.json`
- **Release Checksums**: `web/downloads/SHA256SUMS.txt`

### 2. Dual-Distribution Hosting Architecture
- **Primary Public Distribution**: `https://lofiq-web.vercel.app`
  - Manifest: `https://lofiq-web.vercel.app/version.json`
  - Canonical APK: `https://lofiq-web.vercel.app/downloads/LofiQ.apk`
- **Secondary Operational Backup**: `https://mybackuplofiq.netlify.app`
  - Manifest: `https://mybackuplofiq.netlify.app/version.json`
  - Canonical APK: `https://mybackuplofiq.netlify.app/downloads/LofiQ.apk`
- Both distribution endpoints and in-app OTA updaters must serve 100% byte-identical, cryptographically verified APK binaries.

### 3. Strict Production Signing & Identity Invariants
- **Application ID**: `com.sargamify.app` (Immutable).
- **Production Keystore Secrets**:
  - `RELEASE_KEYSTORE_BASE64`
  - `RELEASE_KEYSTORE_PASSWORD`
  - `RELEASE_KEY_ALIAS`
  - `RELEASE_KEY_PASSWORD`
- **Expected Production Certificate SHA-256**:
  `62:31:BD:27:2C:05:44:6D:27:3E:B0:41:A2:0D:46:CB:A0:E9:08:84:8C:9B:BA:B3:4F:3C:15:42:CE:DC:0A:11`
- **Signature Schemes**: APK Signature Schemes V1 (JAR), V2 (APK v2), and V3 (APK v3) must all evaluate to `true`.
- **Zero-Tolerance Ephemeral Fallback**:
  - Temporary, dynamically generated, debug, or benchmark keystores (`CN=Android Debug`) are strictly prohibited in production release pipelines.
  - If authentic production signing credentials are missing or invalid, the pipeline must fail closed immediately.
  - Development and benchmark builds (`LofiQ-*-benchmark.apk`) must never be distributed via production OTA channels.

### 4. Single Source of Truth & Zero-Divergence Coupling
- The following release metadata must agree 100% across all files and manifests:
  - Gradle `versionCode` (`app/build.gradle.kts`)
  - Gradle `versionName` (`app/build.gradle.kts`)
  - Internal APK `versionCode` (verified via `aapt dump badging`)
  - Internal APK `versionName` (verified via `aapt dump badging`)
  - `version.json` top-level `versionCode` and `versionName`
  - `version.json` nested `android.versionCode` and `android.versionName`
  - `version.json` cryptographic `checksum` (SHA-256 of `web/downloads/LofiQ.apk`)
  - `SHA256SUMS.txt` entry for `*LofiQ.apk`
  - Release tag (e.g. `v1.2.1`)
- **Monotonic Progression**: `versionCode` must increase monotonically for every public release.
- **Atomic Manifest Coupling**: `version.json` must never be updated on `main` ahead of the compiled APK binary.

### 5. Automated Closed-Loop CI/CD Pipeline
- Production releases are orchestrated through `.github/workflows/android-release.yml` with dependent dual-website deployment via `.github/workflows/deploy-dual-web.yml`:
  1. Trigger: Tag push (`v*.*.*`) or manual `workflow_dispatch`.
  2. Compile: Execute `./gradlew testReleaseUnitTest` and `./gradlew assembleRelease`.
  3. Verify: Check V1/V2/V3 signatures and certificate fingerprint with `apksigner`.
  4. Replace: Copy compiled APK to `web/downloads/LofiQ.apk`, update `web/version.json` and `SHA256SUMS.txt`.
  5. Validate: Run `scripts/validate_release_artifacts.mjs`.
  6. Publish: Create GitHub Release with versioned artifacts and push release commit to `main`.
  7. Deploy: Orchestrate dual deployment to Vercel and Netlify (`deploy-dual-web.yml`).
  8. Health Check: Execute `scripts/verify_dual_deployments.mjs` to confirm both live endpoints serve the new binary.

### 6. Cache Invalidation & Revalidation Rules
- Canonical APKs at `/downloads/LofiQ.apk` must use `Cache-Control: public, max-age=0, must-revalidate`.
- Release manifests at `/version.json` must use `Cache-Control: no-cache, no-store, must-revalidate` and `Pragma: no-cache`.
- OTA updates use cache-busting timestamps (`_nocache=...`) to ensure clients fetch fresh metadata.

### 7. Release Execution Checklist
Before every release, AI agents and release engineers must execute and check off all items in `docs/PRODUCTION_RELEASE_CHECKLIST.md`.
