import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import crypto from 'node:crypto';
import https from 'node:https';
import { execFileSync } from 'node:child_process';

const ROOT_DIR = process.cwd();
const MANIFEST_PATH = path.join(ROOT_DIR, 'web', 'version.json');
const APK_PATH = path.join(ROOT_DIR, 'web', 'downloads', 'LofiQ.apk');

const PRIMARY_URL = 'https://lofiq-web.vercel.app';
const SECONDARY_URL = 'https://mybackuplofiq.netlify.app';
const GITHUB_RELEASE_REPO = process.env.GITHUB_REPOSITORY || 'itsafxal/LofiQ-Music';
const CHECK_GITHUB_RELEASE = process.env.CHECK_GITHUB_RELEASE === 'true';
const EXPECT_PRODUCTION_KEY = process.env.EXPECT_PRODUCTION_KEY === 'true';
const EXPECTED_CERT_SHA256 = '9b327e56f77912c15438c7087de424052098fe90142d01484056e446e2a941a8';
const TRUSTED_REDIRECT_HOSTS = new Set([
  'lofiq-web.vercel.app',
  'mybackuplofiq.netlify.app',
  'github.com',
  'objects.githubusercontent.com',
  'release-assets.githubusercontent.com',
  'github-releases.githubusercontent.com'
]);

console.log('======================================================================');
console.log('🌐 LOFIQ DUAL HOSTING RELEASE SYNCHRONIZATION AUDIT');
console.log('   Primary (Public):    ' + PRIMARY_URL);
console.log('   Secondary (Backup):  ' + SECONDARY_URL);
console.log('======================================================================');

// Read local authoritative release
if (!fs.existsSync(MANIFEST_PATH)) {
  console.error(`❌ Local manifest not found at ${MANIFEST_PATH}`);
  process.exit(1);
}

const localManifest = JSON.parse(fs.readFileSync(MANIFEST_PATH, 'utf8'));
const localApkStats = fs.existsSync(APK_PATH) ? fs.statSync(APK_PATH) : null;
const expectedChecksum = localManifest.checksum.toLowerCase();
const expectedCode = localManifest.versionCode;
const expectedName = localManifest.versionName;
const expectedSize = localApkStats ? localApkStats.size : null;

console.log(`📋 Authoritative Local Baseline (from Git commit):`);
console.log(`   versionCode:    ${expectedCode}`);
console.log(`   versionName:    ${expectedName}`);
console.log(`   APK Size:       ${expectedSize ? expectedSize + ' bytes' : 'N/A'}`);
console.log(`   SHA-256:        ${expectedChecksum}`);
console.log('----------------------------------------------------------------------\n');

function httpRequest(url, options = {}) {
  return new Promise((resolve, reject) => {
    const req = https.request(url, options, (res) => {
      let data = [];
      res.on('data', chunk => data.push(chunk));
      res.on('end', () => {
        const buffer = Buffer.concat(data);
        resolve({
          statusCode: res.statusCode,
          headers: res.headers,
          body: buffer.toString('utf8'),
          rawBuffer: buffer
        });
      });
    });
    req.on('error', reject);
    req.on('timeout', () => {
      req.destroy();
      reject(new Error(`Timeout after ${options.timeout || 15000}ms requesting ${url}`));
    });
    req.end();
  });
}

function isTrustedHttpsUrl(rawUrl) {
  try {
    const parsed = new URL(rawUrl);
    if (parsed.protocol !== 'https:') return false;
    const host = parsed.hostname.toLowerCase();
    return TRUSTED_REDIRECT_HOSTS.has(host) || host.endsWith('.githubusercontent.com');
  } catch {
    return false;
  }
}

function streamDownloadToTempAndVerify(url, redirectsRemaining = 5) {
  return new Promise((resolve, reject) => {
    if (!isTrustedHttpsUrl(url)) {
      return reject(new Error(`Untrusted or non-HTTPS download origin blocked: ${url}`));
    }
    const req = https.get(url, { headers: { 'Cache-Control': 'no-cache' } }, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume();
        if (redirectsRemaining <= 0) {
          return reject(new Error(`Exceeded redirect limit for ${url}`));
        }
        const nextUrl = new URL(res.headers.location, url).toString();
        return streamDownloadToTempAndVerify(nextUrl, redirectsRemaining - 1).then(resolve, reject);
      }
      if (res.statusCode !== 200) {
        res.resume();
        return reject(new Error(`HTTP ${res.statusCode} from ${url}`));
      }

      const hash = crypto.createHash('sha256');
      let totalBytes = 0;
      const headBytes = [];
      const tmpFile = path.join(os.tmpdir(), `lofiq_verify_${Date.now()}_${Math.random().toString(16).slice(2)}.apk`);
      const outStream = fs.createWriteStream(tmpFile);

      res.on('data', (chunk) => {
        hash.update(chunk);
        totalBytes += chunk.length;
        if (headBytes.length < 4) {
          for (let i = 0; i < chunk.length && headBytes.length < 4; i++) {
            headBytes.push(chunk[i]);
          }
        }
      });
      res.pipe(outStream);

      outStream.on('finish', () => {
        outStream.close(() => {
          const validZipHeader = headBytes.length >= 4 &&
            headBytes[0] === 0x50 && headBytes[1] === 0x4b &&
            headBytes[2] === 0x03 && headBytes[3] === 0x04;
          resolve({
            sha256: hash.digest('hex').toLowerCase(),
            bytesReceived: totalBytes,
            validZipHeader,
            tmpFile,
            headers: res.headers
          });
        });
      });
      outStream.on('error', (err) => {
        fs.rmSync(tmpFile, { force: true });
        reject(err);
      });
    });

    req.on('error', reject);
    req.setTimeout(60000, () => {
      req.destroy();
      reject(new Error(`Timeout downloading ${url}`));
    });
  });
}

function findSdkBinary(name) {
  const sdkRoots = [
    process.env.ANDROID_HOME,
    process.env.ANDROID_SDK_ROOT,
    path.join(process.env.LOCALAPPDATA || '', 'Android', 'Sdk'),
    path.join(process.env.HOME || '', 'Android', 'Sdk')
  ].filter(Boolean);
  for (const root of sdkRoots) {
    const btDir = path.join(root, 'build-tools');
    if (fs.existsSync(btDir)) {
      for (const v of fs.readdirSync(btDir).sort().reverse()) {
        const candidate = path.join(btDir, v, process.platform === 'win32' ? (name === 'apksigner' ? 'apksigner.bat' : `${name}.exe`) : name);
        if (fs.existsSync(candidate)) return candidate;
      }
    }
  }
  return null;
}

function inspectDownloadedApk(tmpFile, expectedCode, expectedName) {
  const errors = [];
  const aaptBin = findSdkBinary('aapt');
  if (aaptBin) {
    try {
      const badging = execFileSync(aaptBin, ['dump', 'badging', tmpFile], { encoding: 'utf8' });
      const pkgMatch = badging.match(/package:\s*name='([^']+)'\s*versionCode='([^']+)'\s*versionName='([^']+)'/);
      if (!pkgMatch) {
        errors.push('Could not parse package badging from downloaded APK');
      } else {
        const [, pkg, codeStr, name] = pkgMatch;
        if (pkg !== 'com.sargamify.app') errors.push(`Downloaded APK package mismatch: ${pkg}`);
        if (parseInt(codeStr, 10) !== expectedCode) errors.push(`Downloaded APK versionCode ${codeStr} != ${expectedCode}`);
        if (name !== expectedName) errors.push(`Downloaded APK versionName "${name}" != "${expectedName}"`);
      }
    } catch (e) {
      errors.push(`aapt inspection failed: ${e.message}`);
    }
  }
  if (EXPECT_PRODUCTION_KEY) {
    const apksignerBin = findSdkBinary('apksigner');
    if (!apksignerBin) {
      errors.push('apksigner unavailable to verify live production certificate');
    } else {
      try {
        const out = execFileSync(apksignerBin, ['verify', '--min-sdk-version', '21', '--verbose', '--print-certs', tmpFile], { encoding: 'utf8' });
        if (out.includes('CN=Android Debug')) errors.push('Downloaded APK carries CN=Android Debug');
        if (!out.toLowerCase().includes(EXPECTED_CERT_SHA256)) errors.push('Downloaded APK certificate fingerprint mismatch');
        if (!out.includes('Verified using v1 scheme (JAR signing): true') ||
            !out.includes('Verified using v2 scheme (APK Signature Scheme v2): true') ||
            !out.includes('Verified using v3 scheme (APK Signature Scheme v3): true')) {
          errors.push('Downloaded APK missing V1/V2/V3 signature verification');
        }
      } catch (e) {
        errors.push(`apksigner inspection failed: ${e.message}`);
      }
    }
  }
  return errors;
}

async function probeHost(hostName, baseUrl) {
  const result = {
    hostName,
    baseUrl,
    homeStatus: null,
    manifestStatus: null,
    manifest: null,
    apkHeadStatus: null,
    apkContentLength: null,
    apkSha256: null,
    apkSha256Match: false,
    errors: []
  };

  try {
    // 1. Probe Home
    const home = await httpRequest(`${baseUrl}/`, { method: 'GET', timeout: 15000 });
    result.homeStatus = home.statusCode;
    if (home.statusCode !== 200) {
      result.errors.push(`Home page returned HTTP ${home.statusCode}`);
    }
  } catch (e) {
    result.errors.push(`Home page probe failed: ${e.message}`);
  }

  try {
    // 2. Probe Manifest
    const manifestRes = await httpRequest(`${baseUrl}/version.json?_nocache=${Date.now()}`, {
      method: 'GET',
      timeout: 15000,
      headers: {
        'Cache-Control': 'no-cache, no-store, must-revalidate',
        'Pragma': 'no-cache'
      }
    });
    result.manifestStatus = manifestRes.statusCode;
    if (manifestRes.statusCode === 200) {
      try {
        result.manifest = JSON.parse(manifestRes.body);
        if (result.manifest?.android) {
          if (result.manifest.android.versionCode !== result.manifest.versionCode) {
            result.errors.push(`Nested android.versionCode mismatch on ${hostName}`);
          }
          if (result.manifest.android.versionName !== result.manifest.versionName) {
            result.errors.push(`Nested android.versionName mismatch on ${hostName}`);
          }
          if (result.manifest.android.checksum?.toLowerCase() !== result.manifest.checksum?.toLowerCase()) {
            result.errors.push(`Nested android.checksum mismatch on ${hostName}`);
          }
        }
      } catch (e) {
        result.errors.push(`version.json returned invalid JSON: ${e.message}`);
      }
    } else {
      result.errors.push(`version.json returned HTTP ${manifestRes.statusCode}`);
    }
  } catch (e) {
    result.errors.push(`version.json probe failed: ${e.message}`);
  }

  try {
    // 3. Probe APK HEAD
    const apkHead = await httpRequest(`${baseUrl}/downloads/LofiQ.apk`, { method: 'HEAD', timeout: 15000 });
    result.apkHeadStatus = apkHead.statusCode;
    if (apkHead.statusCode === 200) {
      const len = parseInt(apkHead.headers['content-length'] || '0', 10);
      result.apkContentLength = len;
    } else {
      result.errors.push(`APK HEAD returned HTTP ${apkHead.statusCode}`);
    }
  } catch (e) {
    result.errors.push(`APK HEAD probe failed: ${e.message}`);
  }

  try {
    // 4. Download APK Stream, check ZIP header, compute SHA-256, and inspect package/cert parity
    console.log(`⏳ Downloading & verifying ${hostName} APK...`);
    const apkStream = await streamDownloadToTempAndVerify(`${baseUrl}/downloads/LofiQ.apk?_nocache=${Date.now()}`);
    try {
      result.apkSha256 = apkStream.sha256;
      result.apkContentLength = result.apkContentLength || apkStream.bytesReceived;
      result.apkSha256Match = (result.apkSha256 === expectedChecksum);
      if (!apkStream.validZipHeader) {
        result.errors.push(`Invalid ZIP/APK magic header downloaded from ${hostName}`);
      }
      if (expectedSize && apkStream.bytesReceived !== expectedSize) {
        result.errors.push(`APK byte size mismatch: got ${apkStream.bytesReceived}, expected ${expectedSize}`);
      }
      if (!result.apkSha256Match) {
        result.errors.push(`APK SHA-256 mismatch: got ${result.apkSha256}, expected ${expectedChecksum}`);
      }
      const inspectErrors = inspectDownloadedApk(apkStream.tmpFile, expectedCode, expectedName);
      result.errors.push(...inspectErrors);
    } finally {
      fs.rmSync(apkStream.tmpFile, { force: true });
    }
  } catch (e) {
    result.errors.push(`APK stream verification failed: ${e.message}`);
  }

  return result;
}

const sleep = ms => new Promise(res => setTimeout(res, ms));

async function run() {
  const maxAttempts = process.env.MAX_VERIFY_ATTEMPTS ? parseInt(process.env.MAX_VERIFY_ATTEMPTS, 10) : (process.env.CI ? 6 : 1);
  let attempt = 0;
  let finalPrimary = null;
  let finalSecondary = null;
  let finalConsistent = false;
  let finalPrimaryMatchesGit = false;
  let finalSecondaryMatchesGit = false;
  let finalDiscrepancies = [];

  while (attempt < maxAttempts) {
    attempt++;
    if (attempt > 1) {
      console.log(`\n🔄 Retrying verification (Attempt ${attempt}/${maxAttempts}) in 10s to allow edge cache propagation...`);
      await sleep(10000);
    }

    console.log(`📡 Probing endpoints in parallel (Attempt ${attempt}/${maxAttempts})...\n`);
    const githubReleaseUrl = `https://github.com/${GITHUB_RELEASE_REPO}/releases/download/v${expectedName}/LofiQ.apk`;
    const [primary, secondary, githubRelease] = await Promise.all([
      probeHost('Primary (Vercel)', PRIMARY_URL),
      probeHost('Secondary (Netlify)', SECONDARY_URL),
      CHECK_GITHUB_RELEASE
        ? (async () => {
            try {
              const dl = await streamDownloadToTempAndVerify(githubReleaseUrl);
              try {
                const errList = inspectDownloadedApk(dl.tmpFile, expectedCode, expectedName);
                if (!dl.validZipHeader) errList.push('GitHub Release APK invalid ZIP header');
                if (expectedSize && dl.bytesReceived !== expectedSize) {
                  errList.push(`GitHub Release size ${dl.bytesReceived} != ${expectedSize}`);
                }
                if (dl.sha256 !== expectedChecksum) {
                  errList.push(`GitHub Release SHA-256 ${dl.sha256} != ${expectedChecksum}`);
                }
                return { sha256: dl.sha256, bytesReceived: dl.bytesReceived, errors: errList };
              } finally {
                fs.rmSync(dl.tmpFile, { force: true });
              }
            } catch (e) {
              return { sha256: null, bytesReceived: null, errors: [e.message] };
            }
          })()
        : Promise.resolve(null)
    ]);

    finalPrimary = primary;
    finalSecondary = secondary;

    let isConsistent = true;
    const discrepancies = [];

    if (primary.manifest?.versionCode !== secondary.manifest?.versionCode) {
      isConsistent = false;
      discrepancies.push(`versionCode divergence: Primary=${primary.manifest?.versionCode} vs Secondary=${secondary.manifest?.versionCode}`);
    }

    if (primary.manifest?.versionName !== secondary.manifest?.versionName) {
      isConsistent = false;
      discrepancies.push(`versionName divergence: Primary="${primary.manifest?.versionName}" vs Secondary="${secondary.manifest?.versionName}"`);
    }

    if (primary.manifest?.checksum?.toLowerCase() !== secondary.manifest?.checksum?.toLowerCase()) {
      isConsistent = false;
      discrepancies.push(`Manifest checksum divergence: Primary=${primary.manifest?.checksum} vs Secondary=${secondary.manifest?.checksum}`);
    }

    if (primary.apkSha256 !== secondary.apkSha256) {
      isConsistent = false;
      discrepancies.push(`APK binary SHA-256 divergence: Primary=${primary.apkSha256} vs Secondary=${secondary.apkSha256}`);
    }

    if (primary.apkContentLength !== secondary.apkContentLength) {
      isConsistent = false;
      discrepancies.push(`APK file size divergence: Primary=${primary.apkContentLength} vs Secondary=${secondary.apkContentLength}`);
    }

    if (githubRelease && (githubRelease.errors.length > 0 || githubRelease.sha256 !== expectedChecksum)) {
      isConsistent = false;
      githubRelease.errors.forEach(e => discrepancies.push(`GitHub Release discrepancy: ${e}`));
    }

    const primaryMatchesGit = (primary.manifest?.versionCode === expectedCode && primary.apkSha256Match && primary.errors.length === 0);
    const secondaryMatchesGit = (secondary.manifest?.versionCode === expectedCode && secondary.apkSha256Match && secondary.errors.length === 0);

    finalConsistent = isConsistent;
    finalPrimaryMatchesGit = primaryMatchesGit;
    finalSecondaryMatchesGit = secondaryMatchesGit;
    finalDiscrepancies = discrepancies;

    if (isConsistent && primaryMatchesGit && secondaryMatchesGit) {
      break;
    }
  }

  console.log('\n======================================================================');
  console.log('📊 AUDIT RESULTS SUMMARY');
  console.log('======================================================================\n');

  console.log(`[PRIMARY: Vercel - ${PRIMARY_URL}]`);
  console.log(`  • Home Page HTTP:        ${finalPrimary.homeStatus === 200 ? '✅ 200 OK' : '❌ ' + finalPrimary.homeStatus}`);
  console.log(`  • version.json HTTP:     ${finalPrimary.manifestStatus === 200 ? '✅ 200 OK' : '❌ ' + finalPrimary.manifestStatus}`);
  console.log(`  • versionCode:           ${finalPrimary.manifest?.versionCode ?? 'N/A'} (Expected: ${expectedCode})`);
  console.log(`  • versionName:           ${finalPrimary.manifest?.versionName ?? 'N/A'} (Expected: ${expectedName})`);
  console.log(`  • manifest checksum:     ${finalPrimary.manifest?.checksum ?? 'N/A'}`);
  console.log(`  • APK Content-Length:    ${finalPrimary.apkContentLength ?? 'N/A'} bytes (Expected: ${expectedSize})`);
  console.log(`  • APK SHA-256 Computed:  ${finalPrimary.apkSha256 ?? 'N/A'}`);
  console.log(`  • APK Integrity Match:   ${finalPrimary.apkSha256Match ? '✅ MATCH' : '❌ MISMATCH'}`);
  if (finalPrimary.errors.length > 0) {
    console.log(`  ⚠️ Issues Detected:`);
    finalPrimary.errors.forEach(e => console.log(`     - ${e}`));
  }
  console.log('');

  console.log(`[SECONDARY: Netlify - ${SECONDARY_URL}]`);
  console.log(`  • Home Page HTTP:        ${finalSecondary.homeStatus === 200 ? '✅ 200 OK' : '❌ ' + finalSecondary.homeStatus}`);
  console.log(`  • version.json HTTP:     ${finalSecondary.manifestStatus === 200 ? '✅ 200 OK' : '❌ ' + finalSecondary.manifestStatus}`);
  console.log(`  • versionCode:           ${finalSecondary.manifest?.versionCode ?? 'N/A'} (Expected: ${expectedCode})`);
  console.log(`  • versionName:           ${finalSecondary.manifest?.versionName ?? 'N/A'} (Expected: ${expectedName})`);
  console.log(`  • manifest checksum:     ${finalSecondary.manifest?.checksum ?? 'N/A'}`);
  console.log(`  • APK Content-Length:    ${finalSecondary.apkContentLength ?? 'N/A'} bytes (Expected: ${expectedSize})`);
  console.log(`  • APK SHA-256 Computed:  ${finalSecondary.apkSha256 ?? 'N/A'}`);
  console.log(`  • APK Integrity Match:   ${finalSecondary.apkSha256Match ? '✅ MATCH' : '❌ MISMATCH'}`);
  if (finalSecondary.errors.length > 0) {
    console.log(`  ⚠️ Issues Detected:`);
    finalSecondary.errors.forEach(e => console.log(`     - ${e}`));
  }
  console.log('');

  console.log('======================================================================');
  console.log('⚖️  CROSS-ENDPOINT SYNCHRONIZATION VERDICT');
  console.log('======================================================================');

  if (finalConsistent && finalPrimaryMatchesGit && finalSecondaryMatchesGit) {
    console.log('🎉 PERFECT SYNCHRONIZATION CONFIRMED!');
    console.log('   Both Vercel (Primary) and Netlify (Secondary) serve 100% IDENTICAL');
    console.log(`   release assets matching Git commit (V${expectedName} - Build ${expectedCode}).`);
    process.exit(0);
  } else {
    console.error('❌ SYNCHRONIZATION FAILURE / DIVERGENCE DETECTED!');
    console.error(`   Primary matches Git:   ${finalPrimaryMatchesGit ? 'YES' : 'NO'}`);
    console.error(`   Secondary matches Git: ${finalSecondaryMatchesGit ? 'YES' : 'NO'}`);
    if (finalDiscrepancies.length > 0) {
      console.error('   Discrepancies:');
      finalDiscrepancies.forEach(d => console.error(`     • ${d}`));
    }
    process.exit(1);
  }
}

run().catch(err => {
  console.error(`Fatal verification execution error: ${err.message}`);
  process.exit(1);
});
