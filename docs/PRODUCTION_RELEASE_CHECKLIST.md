# LofiQ Production Release Checklist

This reusable checklist governs all official production releases of LofiQ Music across mobile, TV, and web channels. Every step is mandatory and must be verified before declaring a release complete.

---

## Phase 1: Pre-Release Quality & Regression Verification

- [ ] **Working Tree Cleanliness**: All development, refactoring, and performance optimizations are committed locally. No uncommitted experiments or debug flags remain.
- [ ] **Release Unit Tests**: Run `./gradlew testReleaseUnitTest` locally and confirm 100% pass rate.
- [ ] **Firestore Rules Tests**: Run `npm test` (`test/firestore_rules_test.js`) and confirm all security assertions pass.
- [ ] **Playback Architecture Invariants**:
  - [ ] Dual-player gapless & crossfade engine preserved (`SinglePlayer` replacement strictly prohibited).
  - [ ] Bounded WakeLock lifecycle verified.
  - [ ] Foreground service status maintained across track transitions.
  - [ ] Cold-boot restored in paused state (`isPlaying = false`).
- [ ] **Physical Device Stability**: Verified on real hardware under active music playback (no audio dropouts, 0 missed vsyncs, no service recreation loops).

---

## Phase 2: Version Progression & Manifest Coupling

- [ ] **Gradle Version Progression (`app/build.gradle.kts`)**:
  - [ ] Monotonically increment `versionCode` (e.g. Build 73 -> Build 74).
  - [ ] Update `versionName` semantic string (e.g. `1.2.1`).
- [ ] **Release Manifest (`web/version.json`)**:
  - [ ] `versionCode` matches Gradle exactly.
  - [ ] `versionName` matches Gradle exactly.
  - [ ] Nested `android.versionCode` and `android.versionName` match.
  - [ ] `apkUrl` points to `/downloads/LofiQ.apk`.
  - [ ] `releaseNotes` array accurately documents user-facing changes and performance fixes.
  - [ ] Windows desktop fields (`windows.*`) remain untouched and preserved.
- [ ] **Website Download & Changelog Pages**:
  - [ ] `web/index.html` references the new version string.
  - [ ] `web/android-download.html` references the new version and file size.
  - [ ] `web/tv-download.html` references the new version.
  - [ ] `web/changelog.html` contains the structured release entry.

---

## Phase 3: Compilation, Signing & Pre-Flight Artifact Validation

- [ ] **Signed Release Compilation**:
  - [ ] Build release APK using `./gradlew assembleRelease`.
  - [ ] Verify authentic production keystore (`6231bd272c05446d273eb041a20d46cba0e908848c9bbab34f3c1542cedc0a11`).
  - [ ] Confirm APK Signature Schemes V1, V2, and V3 are enabled.
  - [ ] Confirm ephemeral/debug keystores are NOT used.
- [ ] **Canonical Artifact Replacement**:
  - [ ] Copy compiled release APK to `web/downloads/LofiQ.apk`.
  - [ ] Compute SHA-256 of `web/downloads/LofiQ.apk` and update `web/version.json` (`checksum` and `android.checksum`).
  - [ ] Update `web/downloads/SHA256SUMS.txt` with matching SHA-256.
- [ ] **Pre-Flight Validation Script**:
  - [ ] Run `node scripts/validate_release_artifacts.mjs` and confirm all assertions pass cleanly.
- [ ] **Dual-Hosting Deployment Test**:
  - [ ] Run `npx jest test/dual_deployment_verification_test.js` and confirm all 9 unit tests pass.

---

## Phase 4: Mandatory User Permission Gate (Rule 9)

> [!IMPORTANT]
> AI agents must NEVER execute `git push` or create remote tags without prior explicit approval from the USER.

- [ ] **Present Release Readiness Report**:
  - [ ] State target version name, version code, and release tag.
  - [ ] Present compiled APK file size and SHA-256 checksum.
  - [ ] Present test execution summary.
  - [ ] Present signing certificate fingerprint.
- [ ] **Receive Explicit User Approval**: Await user command before executing Git push or tagging operations.

---

## Phase 5: Tagging & CI/CD Pipeline Orchestration

- [ ] **Create Annotated Release Tag**: `git tag -a vX.Y.Z -m "Release vX.Y.Z (Build N)"`.
- [ ] **Push Tag to Remote**: `git push origin vX.Y.Z`.
- [ ] **Monitor GitHub Actions Pipeline**:
  - [ ] Workflow: `.github/workflows/android-release.yml`
  - [ ] Verify `testReleaseUnitTest` passes.
  - [ ] Verify `assembleRelease` compiles with authentic keystore.
  - [ ] Verify `apksigner` cryptographic verification succeeds.
  - [ ] Verify release commit is pushed to `main` with updated `web/downloads/LofiQ.apk`.
  - [ ] Verify GitHub Release is created with `LofiQ.apk` and `LofiQ-vX.Y.Z.apk`.
  - [ ] Verify dependent job `deploy-web` runs.

---

## Phase 6: Post-Deployment Dual Endpoint Health Audit

- [ ] **Primary Distribution (Vercel)**:
  - [ ] Fetch `https://lofiq-web.vercel.app/version.json` and verify `versionCode`, `versionName`, and `checksum`.
  - [ ] Probe `https://lofiq-web.vercel.app/downloads/LofiQ.apk` via HEAD request; verify `Content-Length`.
  - [ ] Download stream and verify SHA-256 matches manifest.
- [ ] **Secondary Operational Backup (Netlify)**:
  - [ ] Fetch `https://mybackuplofiq.netlify.app/version.json` and verify `versionCode`, `versionName`, and `checksum`.
  - [ ] Probe `https://mybackuplofiq.netlify.app/downloads/LofiQ.apk` via HEAD request; verify `Content-Length`.
  - [ ] Download stream and verify SHA-256 matches manifest.
- [ ] **Cross-Endpoint Verification**:
  - [ ] Run `node scripts/verify_dual_deployments.mjs` and confirm `PERFECT SYNCHRONIZATION CONFIRMED`.

---

## Phase 7: Rollback & Emergency Contingency Procedures

If any post-deployment check detects divergence, corruption, or fatal application errors:

1. **Purge Remote Manifest**: Immediately revert `web/version.json` to the previous stable release code and push to `main` so clients do not attempt to install the faulty update.
2. **Restore Stable Canonical Binary**: Replace `web/downloads/LofiQ.apk` with the previous verified stable APK and update `web/version.json` checksum.
3. **Notify Users**: Post notice on `web/changelog.html` documenting the incident and resolution.
4. **Draft Incident Analysis**: Create `docs/INCIDENT_vX.Y.Z.md` capturing logs, timeline, and permanent preventive actions.
