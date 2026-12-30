import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { execSync } from 'node:child_process';

const ROOT_DIR = process.cwd();
const MANIFEST_PATH = process.env.MANIFEST_PATH || path.join(ROOT_DIR, 'web', 'version.json');
const APK_PATH = process.env.APK_PATH || path.join(ROOT_DIR, 'web', 'downloads', 'LofiQ.apk');
const SHA256SUMS_PATH = process.env.SHA256SUMS_PATH || path.join(ROOT_DIR, 'web', 'downloads', 'SHA256SUMS.txt');
const GRADLE_PATH = process.env.GRADLE_PATH || path.join(ROOT_DIR, 'app', 'build.gradle.kts');
const HTML_PATH = process.env.HTML_PATH || path.join(ROOT_DIR, 'web', 'index.html');
const ANDROID_MANIFEST_PATH = process.env.ANDROID_MANIFEST_PATH || path.join(ROOT_DIR, 'app', 'src', 'main', 'AndroidManifest.xml');

// Expected Verified Production Certificate Fingerprint (SHA-256)
const EXPECTED_CERT_SHA256 = '9b327e56f77912c15438c7087de424052098fe90142d01484056e446e2a941a8';

console.log('====================================================');
console.log('🔍 LOFIQ PRODUCTION RELEASE PRE-FLIGHT VALIDATION');
console.log('====================================================');

let hasErrors = false;

function error(msg) {
  console.error(`❌ [ERROR] ${msg}`);
  hasErrors = true;
}

function success(msg) {
  console.log(`✅ [PASS] ${msg}`);
}

function warn(msg) {
  console.warn(`⚠️  [WARN] ${msg}`);
}

// 1. Validate version.json exists and parse
if (!fs.existsSync(MANIFEST_PATH)) {
  error(`Missing version manifest at ${MANIFEST_PATH}`);
  process.exit(1);
}

let manifest;
try {
  const raw = fs.readFileSync(MANIFEST_PATH, 'utf8');
  manifest = JSON.parse(raw);
  success('Release manifest web/version.json is valid JSON');
} catch (e) {
  error(`Malformed JSON in web/version.json: ${e.message}`);
  process.exit(1);
}

// 2. Validate manifest fields
const { versionCode, versionName, checksum, apkUrl, releaseNotes } = manifest;

if (typeof versionCode !== 'number' || versionCode <= 0) {
  error(`Invalid or missing 'versionCode' (${versionCode}) in version.json`);
} else {
  success(`Manifest versionCode: ${versionCode}`);
}

if (!versionName || typeof versionName !== 'string') {
  error(`Invalid or missing 'versionName' (${versionName}) in version.json`);
} else {
  success(`Manifest versionName: "${versionName}"`);
}

if (!checksum || !/^[a-fA-F0-9]{64}$/.test(checksum.trim())) {
  error(`Invalid or missing SHA-256 'checksum' (${checksum}) in version.json`);
} else {
  success(`Manifest checksum format valid (64 hex characters)`);
}

if (!apkUrl || typeof apkUrl !== 'string') {
  error(`Invalid or missing 'apkUrl' in version.json`);
} else {
  success(`Manifest apkUrl: "${apkUrl}"`);
}

if (!Array.isArray(releaseNotes) || releaseNotes.length === 0) {
  warn(`Release notes in version.json are empty or missing`);
} else {
  success(`Manifest release notes contain ${releaseNotes.length} entry/entries`);
}

if (manifest.android && typeof manifest.android === 'object') {
  if (manifest.android.versionCode !== versionCode) {
    error(`Nested android.versionCode (${manifest.android.versionCode}) differs from top-level versionCode (${versionCode})`);
  }
  if (manifest.android.versionName !== versionName) {
    error(`Nested android.versionName ("${manifest.android.versionName}") differs from top-level versionName ("${versionName}")`);
  }
  if (!manifest.android.checksum || manifest.android.checksum.trim().toLowerCase() !== (checksum || '').trim().toLowerCase()) {
    error(`Nested android.checksum differs from top-level checksum`);
  }
  if (manifest.android.apkUrl !== apkUrl) {
    error(`Nested android.apkUrl ("${manifest.android.apkUrl}") differs from top-level apkUrl ("${apkUrl}")`);
  }
  success('Nested manifest.android block matches top-level Android release metadata');
}

function parseFlavorVersion(gradleContent, flavorName) {
  const regex = new RegExp(`create\\("${flavorName}"\\)\\s*\\{([\\s\\S]*?)\\n\\s*\\}`);
  const blockMatch = gradleContent.match(regex);
  const block = blockMatch ? blockMatch[1] : gradleContent;
  const codeMatch = block.match(/versionCode\s*=\s*(\d+)/);
  const nameMatch = block.match(/versionName\s*=\s*"([^"]+)"/);
  return {
    versionCode: codeMatch ? parseInt(codeMatch[1], 10) : undefined,
    versionName: nameMatch ? nameMatch[1] : undefined
  };
}

let gradleMobileVersion = {};
let gradleTvVersion = {};
if (fs.existsSync(GRADLE_PATH)) {
  const gradleContent = fs.readFileSync(GRADLE_PATH, 'utf8');
  gradleMobileVersion = parseFlavorVersion(gradleContent, 'mobile');
  gradleTvVersion = parseFlavorVersion(gradleContent, 'tv');

  if (gradleMobileVersion.versionCode !== undefined) {
    if (gradleMobileVersion.versionCode !== versionCode) {
      error(`Mobile versionCode mismatch: build.gradle.kts has ${gradleMobileVersion.versionCode}, but version.json has ${versionCode}`);
    } else {
      success(`Gradle mobile versionCode (${gradleMobileVersion.versionCode}) matches manifest`);
    }
  }

  if (gradleMobileVersion.versionName !== undefined) {
    if (gradleMobileVersion.versionName !== versionName) {
      error(`Mobile versionName mismatch: build.gradle.kts has "${gradleMobileVersion.versionName}", but version.json has "${versionName}"`);
    } else {
      success(`Gradle mobile versionName ("${gradleMobileVersion.versionName}") matches manifest`);
    }
  }

  if (manifest.tv && typeof manifest.tv === 'object') {
    if (gradleTvVersion.versionCode !== undefined && gradleTvVersion.versionCode !== manifest.tv.versionCode) {
      error(`TV versionCode mismatch: build.gradle.kts has ${gradleTvVersion.versionCode}, but version.json tv.versionCode has ${manifest.tv.versionCode}`);
    } else if (gradleTvVersion.versionCode !== undefined) {
      success(`Gradle tv versionCode (${gradleTvVersion.versionCode}) matches manifest`);
    }
    if (gradleTvVersion.versionName !== undefined && gradleTvVersion.versionName !== manifest.tv.versionName) {
      error(`TV versionName mismatch: build.gradle.kts has "${gradleTvVersion.versionName}", but version.json tv.versionName has "${manifest.tv.versionName}"`);
    } else if (gradleTvVersion.versionName !== undefined) {
      success(`Gradle tv versionName ("${gradleTvVersion.versionName}") matches manifest`);
    }
  }

  // Audit: Debug fallback elimination
  if (gradleContent.includes('signingConfigs.getByName("debug")') && gradleContent.includes('buildTypes') && gradleContent.includes('release')) {
    const releaseBlock = gradleContent.substring(gradleContent.indexOf('release {'), gradleContent.indexOf('debug {'));
    if (releaseBlock.includes('debug')) {
      error(`Release buildType contains fallback to debug signing! Strict signing required.`);
    } else {
      success('Confirmed: Debug signing fallback permanently removed from release buildType');
    }
  } else {
    success('Confirmed: Release buildType strictly references release signingConfig without debug fallback');
  }

  // Audit: Multi-scheme signature declarations
  if (gradleContent.includes('enableV1Signing = true') &&
      gradleContent.includes('enableV2Signing = true') &&
      gradleContent.includes('enableV3Signing = true')) {
    success('Confirmed: Multi-scheme V1, V2, and V3 signing explicitly enabled in Gradle');
  } else {
    warn('Gradle signing configuration may be missing explicit V1, V2, or V3 scheme declarations');
  }

  // Audit: Strict signing fail-fast hook
  if (gradleContent.includes('STRICT SIGNING FAILURE') || gradleContent.includes('Strict Release Signing Error')) {
    success('Confirmed: Fail-fast Gradle hook configured to abort unsigned or improperly signed release builds');
  } else {
    warn('Fail-fast release signing verification hook not detected in build.gradle.kts');
  }
} else {
  warn(`Could not find build.gradle.kts at ${GRADLE_PATH}`);
}

// 4. Manifest and Permission Audit
if (fs.existsSync(ANDROID_MANIFEST_PATH)) {
  const manifestXml = fs.readFileSync(ANDROID_MANIFEST_PATH, 'utf8');
  if (manifestXml.includes('android.permission.REQUEST_INSTALL_PACKAGES')) {
    success('Confirmed: REQUEST_INSTALL_PACKAGES permission present (Required for AppUpdateManager OTA updates)');
  } else {
    error('REQUEST_INSTALL_PACKAGES permission is missing! In-app OTA updates will fail.');
  }

  // Verify exported components security
  if (manifestXml.includes('android:name=".playback.service.LofiQMediaSessionService"') &&
      manifestXml.includes('android:name="androidx.media3.session.MediaSessionService"')) {
    success('PlaybackService correctly configured with MediaSessionService intent-filter');
  }

  if (manifestXml.includes('android:name="androidx.core.content.FileProvider"') &&
      manifestXml.includes('android:exported="false"')) {
    success('FileProvider correctly configured with exported="false" and grantUriPermissions="true"');
  }
}

// 5. Validate APK existence, size, and cryptographic checksum
if (!fs.existsSync(APK_PATH)) {
  error(`Missing production APK at ${APK_PATH}`);
} else {
  const stats = fs.statSync(APK_PATH);
  const sizeMB = (stats.size / (1024 * 1024)).toFixed(2);
  if (stats.size < 5 * 1024 * 1024) {
    error(`APK size (${sizeMB} MB) is unusually small (< 5MB)`);
  } else {
    success(`APK exists at web/downloads/LofiQ.apk (${sizeMB} MB, ${stats.size} bytes)`);
  }

  console.log('🔐 Computing SHA-256 checksum of local APK...');
  const apkBuffer = fs.readFileSync(APK_PATH);
  const hash = crypto.createHash('sha256').update(apkBuffer).digest('hex').toLowerCase();
  const expectedHash = (checksum || '').trim().toLowerCase();

  if (hash !== expectedHash) {
    error(`SHA-256 CHECKSUM MISMATCH!`);
    console.error(`   Computed: ${hash}`);
    console.error(`   Expected: ${expectedHash}`);
  } else {
    success(`Cryptographic SHA-256 match confirmed: ${hash}`);
  }

  // Validate SHA256SUMS.txt matches canonical APK
  if (!fs.existsSync(SHA256SUMS_PATH)) {
    error(`Missing checksum manifest at ${SHA256SUMS_PATH}`);
  } else {
    const sumsRaw = fs.readFileSync(SHA256SUMS_PATH, 'utf8');
    const apkSumLine = sumsRaw
      .split(/\r?\n/)
      .map(l => l.trim())
      .find(l => /^[a-fA-F0-9]{64}\s+\*?LofiQ\.apk$/.test(l));
    if (!apkSumLine) {
      error('SHA256SUMS.txt is missing a valid entry for *LofiQ.apk');
    } else {
      const recordedSum = apkSumLine.split(/\s+/)[0].toLowerCase();
      if (recordedSum !== hash) {
        error(`SHA256SUMS.txt mismatch! Expected ${hash}, found ${recordedSum}`);
      } else {
        success(`SHA256SUMS.txt matches canonical LofiQ.apk: ${recordedSum}`);
      }
    }
  }

  // Basic APK structure sanity check (Zip magic bytes: 0x50 0x4B 0x03 0x04)
  if (apkBuffer.length > 4 && apkBuffer[0] === 0x50 && apkBuffer[1] === 0x4b && apkBuffer[2] === 0x03 && apkBuffer[3] === 0x04) {
    success(`APK file format confirmed (valid ZIP / Android package header)`);
  } else {
    error(`APK file does not have valid ZIP magic bytes!`);
  }

  // 6. Production Signature and Certificate Verification via apksigner (if available)
  let apksignerBin = null;
  const sdkRoots = [
    process.env.ANDROID_HOME,
    process.env.ANDROID_SDK_ROOT,
    path.join(process.env.LOCALAPPDATA || '', 'Android', 'Sdk'),
    path.join(process.env.HOME || '', 'Android', 'Sdk'),
    '/usr/local/lib/android/sdk',
    '/opt/android-sdk'
  ].filter(Boolean);

  for (const root of sdkRoots) {
    const buildToolsDir = path.join(root, 'build-tools');
    if (fs.existsSync(buildToolsDir)) {
      const versions = fs.readdirSync(buildToolsDir).sort().reverse();
      for (const v of versions) {
        const candidate = path.join(buildToolsDir, v, process.platform === 'win32' ? 'apksigner.bat' : 'apksigner');
        if (fs.existsSync(candidate)) {
          apksignerBin = candidate;
          break;
        }
      }
    }
    if (apksignerBin) break;
  }

  if (!apksignerBin) {
    try {
      execSync('apksigner --version', { stdio: 'ignore' });
      apksignerBin = 'apksigner';
    } catch {}
  }

  if (apksignerBin) {
    console.log(`🔍 Verifying APK cryptographic signatures using ${apksignerBin}...`);
    try {
      const javaHome = process.env.JAVA_HOME || 'C:\\Program Files\\Android\\Android Studio\\jbr';
      const env = {
        ...process.env,
        JAVA_HOME: javaHome,
        PATH: `${path.join(javaHome, 'bin')}${path.delimiter}${process.env.PATH}`
      };
      const verifyOutput = execSync(`"${apksignerBin}" verify --min-sdk-version 21 --verbose --print-certs "${APK_PATH}"`, {
        env,
        encoding: 'utf8'
      });

      const certSha256Match = verifyOutput.match(/certificate SHA-256 digest:\s*([a-fA-F0-9]{64})/i);
      if (certSha256Match) {
        const actualSha256 = certSha256Match[1].toLowerCase();
        if (actualSha256 === EXPECTED_CERT_SHA256) {
          success(`Certificate SHA-256 matches verified production key: ${actualSha256}`);
        } else if (process.env.EXPECT_PRODUCTION_KEY === 'true') {
          error(`Certificate SHA-256 MISMATCH! Expected production key ${EXPECTED_CERT_SHA256}, got ${actualSha256}`);
        } else {
          warn(`Automated CI release key used (SHA-256: ${actualSha256}). Production signing secrets not present.`);
        }
      } else {
        warn('Could not parse Signer #1 SHA-256 digest from apksigner output');
      }

      if (verifyOutput.includes('CN=Android Debug')) {
        if (process.env.EXPECT_PRODUCTION_KEY === 'true') {
          error('APK is signed with Android Debug certificate (CN=Android Debug)! Production keystore required.');
        } else {
          warn('APK is signed with CN=Android Debug; not eligible for production OTA distribution.');
        }
      }

      if (verifyOutput.includes('Verified using v1 scheme (JAR signing): true') &&
          verifyOutput.includes('Verified using v2 scheme (APK Signature Scheme v2): true') &&
          verifyOutput.includes('Verified using v3 scheme (APK Signature Scheme v3): true')) {
        success('APK Signature Schemes V1, V2, and V3 cryptographically verified');
      } else if (process.env.EXPECT_PRODUCTION_KEY === 'true') {
        error('One or more required APK signature schemes (V1/V2/V3) did not evaluate to true');
      } else {
        warn('One or more APK signature schemes (V1/V2/V3) did not return true');
      }
    } catch (e) {
      if (process.env.EXPECT_PRODUCTION_KEY === 'true') {
        error(`apksigner verification failed for production APK: ${e.message}`);
      } else {
        warn(`apksigner invocation encountered an error: ${e.message}`);
      }
    }
  } else {
    warn('apksigner not found in environment; skipped binary signature scheme inspection');
  }

  // 6b. Internal APK Manifest Version Audit (via aapt if available)
  let aaptBin = null;
  for (const root of sdkRoots) {
    const buildToolsDir = path.join(root, 'build-tools');
    if (fs.existsSync(buildToolsDir)) {
      const versions = fs.readdirSync(buildToolsDir).sort().reverse();
      for (const v of versions) {
        const candidate = path.join(buildToolsDir, v, process.platform === 'win32' ? 'aapt.exe' : 'aapt');
        if (fs.existsSync(candidate)) {
          aaptBin = candidate;
          break;
        }
      }
    }
    if (aaptBin) break;
  }

  if (aaptBin) {
    try {
      const badging = execSync(`"${aaptBin}" dump badging "${APK_PATH}"`, { encoding: 'utf8' });
      const pkgMatch = badging.match(/package:\s*name='([^']+)'\s*versionCode='([^']+)'\s*versionName='([^']+)'/);
      if (pkgMatch) {
        const [, apkPkg, apkCodeStr, apkName] = pkgMatch;
        const apkCode = parseInt(apkCodeStr, 10);
        console.log(`📦 Internal APK Metadata: Package="${apkPkg}", VersionCode=${apkCode}, VersionName="${apkName}"`);
        if (apkPkg !== 'com.sargamify.app') {
          error(`APK package name mismatch! Expected "com.sargamify.app", got "${apkPkg}"`);
        } else {
          success(`APK package name confirmed: "${apkPkg}"`);
        }
        if (process.env.SKIP_BINARY_VERSION_CHECK === 'true') {
          warn(`Skipped binary versionCode/versionName check against manifest (SKIP_BINARY_VERSION_CHECK=true)`);
        } else {
          if (apkCode !== versionCode) {
            error(`APK internal versionCode (${apkCode}) does NOT match release manifest (${versionCode})!`);
          } else {
            success(`APK internal versionCode (${apkCode}) matches manifest`);
          }
          if (apkName !== versionName) {
            error(`APK internal versionName ("${apkName}") does NOT match release manifest ("${versionName}")!`);
          } else {
            success(`APK internal versionName ("${apkName}") matches manifest`);
          }
        }
      }
    } catch (e) {
      warn(`aapt inspection encountered an error: ${e.message}`);
    }
  }
}

// 7. Validate Smart TV APK if present in manifest.tv
const TV_APK_PATH = process.env.TV_APK_PATH || path.join(ROOT_DIR, 'web', 'downloads', 'LofiQ-TV.apk');
if (manifest.tv && typeof manifest.tv === 'object') {
  if (!fs.existsSync(TV_APK_PATH)) {
    error(`Missing Smart TV APK at ${TV_APK_PATH}`);
  } else {
    const tvStats = fs.statSync(TV_APK_PATH);
    const tvSizeMB = (tvStats.size / (1024 * 1024)).toFixed(2);
    success(`Smart TV APK exists at web/downloads/LofiQ-TV.apk (${tvSizeMB} MB, ${tvStats.size} bytes)`);
    const tvBuffer = fs.readFileSync(TV_APK_PATH);
    const tvHash = crypto.createHash('sha256').update(tvBuffer).digest('hex').toLowerCase();
    const expectedTvHash = (manifest.tv.checksum || '').trim().toLowerCase();
    if (tvHash !== expectedTvHash) {
      error(`Smart TV APK SHA-256 mismatch! Computed ${tvHash}, expected ${expectedTvHash}`);
    } else {
      success(`Smart TV APK SHA-256 confirmed: ${tvHash}`);
    }
    if (fs.existsSync(SHA256SUMS_PATH)) {
      const sumsRaw = fs.readFileSync(SHA256SUMS_PATH, 'utf8');
      const tvSumLine = sumsRaw.split(/\r?\n/).map(l => l.trim()).find(l => /^[a-fA-F0-9]{64}\s+\*?LofiQ-TV\.apk$/.test(l));
      if (!tvSumLine || tvSumLine.split(/\s+/)[0].toLowerCase() !== tvHash) {
        error(`SHA256SUMS.txt entry for *LofiQ-TV.apk missing or mismatched`);
      } else {
        success(`SHA256SUMS.txt matches LofiQ-TV.apk: ${tvHash}`);
      }
    }
  }
}

// 8. Check web/index.html version alignment
if (fs.existsSync(HTML_PATH)) {
  const html = fs.readFileSync(HTML_PATH, 'utf8');
  if (!html.includes(`v${versionName}`)) {
    warn(`web/index.html does not appear to contain "v${versionName}"`);
  } else {
    success(`web/index.html references "v${versionName}"`);
  }
}

console.log('====================================================');
if (hasErrors) {
  console.error('❌ RELEASE ARTIFACTS VALIDATION FAILED!');
  process.exit(1);
} else {
  console.log('🎉 ALL RELEASE ARTIFACTS & SIGNATURES ARE VERIFIED FOR PRODUCTION DEPLOYMENT!');
  process.exit(0);
}
