import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { validateFirebaseConfigFile } from '../scripts/validate_firebase_config.mjs';
import { syncReleaseMetadataBundle } from '../scripts/sync_release_metadata.mjs';

console.log('====================================================');
console.log('  LofiQ FIX 29 Release & Firebase Infra Test Suite  ');
console.log('====================================================');

const ROOT = process.cwd();
let passed = 0;
let failed = 0;

function runTest(name, fn) {
  try {
    fn();
    console.log(`[PASS] ${name}`);
    passed++;
  } catch (err) {
    console.error(`[FAIL] ${name}: ${err.message}`);
    failed++;
  }
}

const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'lofiq_fix29_'));

try {
  // 1. Firebase validation checks
  runTest('Rejects missing google-services.json', () => {
    const res = validateFirebaseConfigFile(path.join(tmpDir, 'does_not_exist.json'));
    assert.equal(res.ok, false);
  });

  runTest('Rejects google-services.json.example placeholder configuration', () => {
    const res = validateFirebaseConfigFile(path.join(ROOT, 'app', 'google-services.json.example'));
    assert.equal(res.ok, false);
    assert.ok(res.errors.some(e => e.includes('project_id')));
  });

  runTest('Rejects wrong Android package registration', () => {
    const f = path.join(tmpDir, 'wrong_pkg.json');
    fs.writeFileSync(f, JSON.stringify({
      project_info: { project_number: '998877665544', project_id: 'lofiq-fixture' },
      client: [{
        client_info: {
          mobilesdk_app_id: '1:998877665544:android:112233445566',
          android_client_info: { package_name: 'com.attacker.clone' }
        },
        api_key: [{ current_key: 'SyntheticValidLookingKey1234567890' }]
      }]
    }));
    const res = validateFirebaseConfigFile(f, 'com.sargamify.app');
    assert.equal(res.ok, false);
  });

  runTest('Accepts synthetic valid Firebase configuration fixture', () => {
    const f = path.join(tmpDir, 'valid_synth.json');
    fs.writeFileSync(f, JSON.stringify({
      project_info: { project_number: '998877665544', project_id: 'lofiq-fixture' },
      client: [{
        client_info: {
          mobilesdk_app_id: '1:998877665544:android:1122334455667788',
          android_client_info: { package_name: 'com.sargamify.app' }
        },
        oauth_client: [{
          client_id: '998877665544-android01.apps.googleusercontent.com',
          client_type: 1,
          android_info: {
            package_name: 'com.sargamify.app',
            certificate_hash: '6231bd272c05446d273eb041a20d46cba0e90884'
          }
        }],
        api_key: [{ current_key: 'SyntheticValidLookingKey1234567890' }]
      }]
    }));
    const res = validateFirebaseConfigFile(f, 'com.sargamify.app');
    assert.equal(res.ok, true);
  });

  // 2. CDN caching parity checks (Vercel vs Netlify)
  runTest('Netlify _headers and Vercel vercel.json enforce max-age=0 must-revalidate for downloads', () => {
    const netlifyHeaders = fs.readFileSync(path.join(ROOT, 'web', '_headers'), 'utf8');
    const netlifyToml = fs.readFileSync(path.join(ROOT, 'netlify.toml'), 'utf8');
    const vercelJson = JSON.parse(fs.readFileSync(path.join(ROOT, 'web', 'vercel.json'), 'utf8'));

    assert.ok(netlifyHeaders.includes('Cache-Control: public, max-age=0, must-revalidate'));
    assert.ok(!netlifyHeaders.includes('max-age=3600'));
    assert.ok(netlifyToml.includes('Cache-Control = "public, max-age=0, must-revalidate"'));
    assert.ok(netlifyToml.includes('Cache-Control = "no-cache, no-store, must-revalidate"'));

    const dlHeaders = vercelJson.headers.find(h => h.source === '/downloads/(.*)')?.headers || [];
    const verHeaders = vercelJson.headers.find(h => h.source === '/version.json')?.headers || [];
    assert.equal(dlHeaders.find(h => h.key === 'Cache-Control')?.value, 'public, max-age=0, must-revalidate');
    assert.equal(verHeaders.find(h => h.key === 'Cache-Control')?.value, 'no-cache, no-store, must-revalidate');
  });

  // 3. GitHub workflow fail-closed verification
  runTest('android-release.yml fails closed without google-services.json.example fallback or || true suppression', () => {
    const wf = fs.readFileSync(path.join(ROOT, '.github', 'workflows', 'android-release.yml'), 'utf8');
    assert.ok(!wf.includes('cp app/google-services.json.example'));
    assert.ok(wf.includes('GOOGLE_SERVICES_JSON_BASE64'));
    assert.ok(wf.includes('validate_firebase_config.mjs'));
    assert.ok(!wf.includes('SHA256SUMS.txt || true'));
    assert.ok(!wf.includes('git rebase origin/main || true'));
    assert.ok(wf.includes('Verified using v1 scheme (JAR signing): true'));
    assert.ok(wf.includes('CN=Android Debug'));
  });

  // 4. Release artifact validator tests against isolated fixture bundles
  const gradleSrc = fs.readFileSync(path.join(ROOT, 'app', 'build.gradle.kts'), 'utf8');
  const currentCode = parseInt(gradleSrc.match(/versionCode\s*=\s*(\d+)/)[1], 10);
  const currentName = gradleSrc.match(/versionName\s*=\s*"([^"]+)"/)[1];

  const apkFixture = path.join(tmpDir, 'LofiQ.apk');
  const apkBytes = Buffer.concat([Buffer.from([0x50, 0x4b, 0x03, 0x04]), Buffer.alloc(16 * 1024 * 1024, 0x61)]);
  fs.writeFileSync(apkFixture, apkBytes);
  const actualSha = crypto.createHash('sha256').update(apkBytes).digest('hex');

  const manifestFixture = path.join(tmpDir, 'version.json');
  const sumsFixture = path.join(tmpDir, 'SHA256SUMS.txt');

  runTest('validate_release_artifacts.mjs rejects SHA256SUMS.txt mismatch', () => {
    fs.writeFileSync(manifestFixture, JSON.stringify({
      versionCode: currentCode,
      versionName: currentName,
      apkUrl: '/downloads/LofiQ.apk',
      checksum: actualSha,
      releaseNotes: ['Test note'],
      android: { versionCode: currentCode, versionName: currentName, apkUrl: '/downloads/LofiQ.apk', checksum: actualSha }
    }));
    fs.writeFileSync(sumsFixture, `${'0'.repeat(64)} *LofiQ.apk\n`);

    assert.throws(() => {
      execFileSync('node', [path.join(ROOT, 'scripts', 'validate_release_artifacts.mjs')], {
        env: { ...process.env, MANIFEST_PATH: manifestFixture, APK_PATH: apkFixture, SHA256SUMS_PATH: sumsFixture },
        stdio: 'pipe'
      });
    });
  });

  runTest('validate_release_artifacts.mjs rejects APK SHA-256 mismatch and nested android metadata mismatch', () => {
    fs.writeFileSync(manifestFixture, JSON.stringify({
      versionCode: currentCode,
      versionName: currentName,
      apkUrl: '/downloads/LofiQ.apk',
      checksum: actualSha,
      releaseNotes: ['Test note'],
      android: { versionCode: currentCode - 1, versionName: currentName, apkUrl: '/downloads/LofiQ.apk', checksum: actualSha }
    }));
    fs.writeFileSync(sumsFixture, `${actualSha} *LofiQ.apk\n`);

    assert.throws(() => {
      execFileSync('node', [path.join(ROOT, 'scripts', 'validate_release_artifacts.mjs')], {
        env: { ...process.env, MANIFEST_PATH: manifestFixture, APK_PATH: apkFixture, SHA256SUMS_PATH: sumsFixture },
        stdio: 'pipe'
      });
    });
  });

  runTest('validate_release_artifacts.mjs rejects non-production-signed APK fixture when EXPECT_PRODUCTION_KEY=true', () => {
    fs.writeFileSync(manifestFixture, JSON.stringify({
      versionCode: currentCode,
      versionName: currentName,
      apkUrl: '/downloads/LofiQ.apk',
      checksum: actualSha,
      releaseNotes: ['Test note'],
      android: { versionCode: currentCode, versionName: currentName, apkUrl: '/downloads/LofiQ.apk', checksum: actualSha }
    }));
    fs.writeFileSync(sumsFixture, `${actualSha} *LofiQ.apk\n`);
    assert.throws(() => {
      execFileSync('node', [path.join(ROOT, 'scripts', 'validate_release_artifacts.mjs')], {
        env: { ...process.env, MANIFEST_PATH: manifestFixture, APK_PATH: apkFixture, SHA256SUMS_PATH: sumsFixture, EXPECT_PRODUCTION_KEY: 'true', ANDROID_HOME: path.join(process.env.LOCALAPPDATA || '', 'Android', 'Sdk') },
        stdio: 'pipe'
      });
    });
  });

  runTest('validate_release_artifacts.mjs passes consistent SHA-256, manifest, and SHA256SUMS fixture', () => {
    fs.writeFileSync(manifestFixture, JSON.stringify({
      versionCode: currentCode,
      versionName: currentName,
      apkUrl: '/downloads/LofiQ.apk',
      checksum: actualSha,
      releaseNotes: ['Test note'],
      android: { versionCode: currentCode, versionName: currentName, apkUrl: '/downloads/LofiQ.apk', checksum: actualSha }
    }));
    fs.writeFileSync(sumsFixture, `${actualSha} *LofiQ.apk\n`);

    execFileSync('node', [path.join(ROOT, 'scripts', 'validate_release_artifacts.mjs')], {
      env: { ...process.env, EXPECT_PRODUCTION_KEY: 'false', MANIFEST_PATH: manifestFixture, APK_PATH: apkFixture, SHA256SUMS_PATH: sumsFixture },
      stdio: 'pipe'
    });
  });

  runTest('validate_release_artifacts.mjs rejects missing, empty, or non-ZIP APK and malformed checksums', () => {
    const emptyApk = path.join(tmpDir, 'Empty.apk');
    fs.writeFileSync(emptyApk, Buffer.alloc(0));
    assert.throws(() => {
      execFileSync('node', [path.join(ROOT, 'scripts', 'validate_release_artifacts.mjs')], {
        env: { ...process.env, MANIFEST_PATH: manifestFixture, APK_PATH: emptyApk, SHA256SUMS_PATH: sumsFixture },
        stdio: 'pipe'
      });
    });

    const corruptApk = path.join(tmpDir, 'Corrupt.apk');
    fs.writeFileSync(corruptApk, Buffer.alloc(16 * 1024 * 1024, 0x00));
    const corruptSha = crypto.createHash('sha256').update(fs.readFileSync(corruptApk)).digest('hex');
    const badManifest = path.join(tmpDir, 'bad_version.json');
    const badSums = path.join(tmpDir, 'BAD_SHA256SUMS.txt');
    fs.writeFileSync(badManifest, JSON.stringify({
      versionCode: currentCode,
      versionName: currentName,
      apkUrl: '/downloads/LofiQ.apk',
      checksum: corruptSha,
      releaseNotes: ['Corrupt header test']
    }));
    fs.writeFileSync(badSums, `${corruptSha} *LofiQ.apk\n`);
    assert.throws(() => {
      execFileSync('node', [path.join(ROOT, 'scripts', 'validate_release_artifacts.mjs')], {
        env: { ...process.env, MANIFEST_PATH: badManifest, APK_PATH: corruptApk, SHA256SUMS_PATH: badSums },
        stdio: 'pipe'
      });
    });

    assert.throws(() => {
      execFileSync('node', [path.join(ROOT, 'scripts', 'validate_release_artifacts.mjs')], {
        env: { ...process.env, MANIFEST_PATH: manifestFixture, APK_PATH: path.join(tmpDir, 'Missing.apk'), SHA256SUMS_PATH: sumsFixture },
        stdio: 'pipe'
      });
    });
  });

  runTest('sync_release_metadata.mjs generates aligned version, size, checksum, and SHA256SUMS.txt from finalized APK', () => {
    const syncManifest = path.join(tmpDir, 'sync_version.json');
    const syncSums = path.join(tmpDir, 'SYNC_SHA256SUMS.txt');
    fs.writeFileSync(syncManifest, JSON.stringify({
      versionCode: 74,
      versionName: '1.2.1',
      apkUrl: '/downloads/LofiQ.apk',
      checksum: '0'.repeat(64),
      releaseNotes: ['Test note'],
      android: { versionCode: 74, versionName: '1.2.1', apkUrl: '/downloads/LofiQ.apk', checksum: '0'.repeat(64) }
    }));
    fs.writeFileSync(syncSums, `${'0'.repeat(64)} *LofiQ.apk\n`);

    const summary = syncReleaseMetadataBundle({
      apkPath: apkFixture,
      manifestPath: syncManifest,
      sumsPath: syncSums,
      versionCode: 75,
      versionName: '3.0.0',
      releaseDate: '2026-12-07'
    });
    assert.equal(summary.versionCode, 75);
    assert.equal(summary.versionName, '3.0.0');
    assert.equal(summary.checksum, actualSha);
    assert.equal(summary.sizeBytes, apkBytes.length);

    const written = JSON.parse(fs.readFileSync(syncManifest, 'utf8'));
    assert.equal(written.versionCode, 75);
    assert.equal(written.android.versionCode, 75);
    assert.equal(written.android.checksum, actualSha);
    assert.equal(written.android.apkSizeBytes, apkBytes.length);
    assert.ok(fs.readFileSync(syncSums, 'utf8').includes(`${actualSha} *LofiQ.apk`));
  });

  runTest('Unified GitHub-Vercel-Netlify synchronization workflows serialize releases and verify GitHub Release parity', () => {
    const releaseWf = fs.readFileSync(path.join(ROOT, '.github', 'workflows', 'android-release.yml'), 'utf8');
    const deployWf = fs.readFileSync(path.join(ROOT, '.github', 'workflows', 'deploy-dual-web.yml'), 'utf8');
    const verifier = fs.readFileSync(path.join(ROOT, 'scripts', 'verify_dual_deployments.mjs'), 'utf8');

    assert.ok(releaseWf.includes('cancel-in-progress: false'));
    assert.ok(releaseWf.includes('node scripts/sync_release_metadata.mjs'));
    assert.ok(deployWf.includes('CHECK_GITHUB_RELEASE'));
    assert.ok(verifier.includes('isTrustedHttpsUrl'));
    assert.ok(verifier.includes('inspectDownloadedApk'));
  });
} finally {
  fs.rmSync(tmpDir, { recursive: true, force: true });
}

console.log('----------------------------------------------------');
console.log(`Summary: ${passed} passed, ${failed} failed out of ${passed + failed} tests.`);
if (failed > 0) process.exit(1);
