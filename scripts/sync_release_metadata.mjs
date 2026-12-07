import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

function formatMegabytes(bytes) {
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

/**
 * Synchronizes web/version.json and web/downloads/SHA256SUMS.txt directly from
 * the finalized signed APK binary and Gradle release identity.
 */
export function syncReleaseMetadataBundle({
  apkPath,
  manifestPath,
  sumsPath,
  versionCode,
  versionName,
  releaseDate = new Date().toISOString().slice(0, 10)
}) {
  if (!fs.existsSync(apkPath)) {
    throw new Error(`Missing finalized APK at ${apkPath}`);
  }
  const apkBuffer = fs.readFileSync(apkPath);
  if (apkBuffer.length === 0) {
    throw new Error(`Finalized APK at ${apkPath} is empty`);
  }
  const sha256 = crypto.createHash('sha256').update(apkBuffer).digest('hex').toLowerCase();
  const sizeBytes = apkBuffer.length;
  const apkSize = formatMegabytes(sizeBytes);

  const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
  const resolvedCode = Number.isInteger(versionCode) && versionCode > 0 ? versionCode : manifest.versionCode;
  const resolvedName = typeof versionName === 'string' && versionName.trim() ? versionName.trim() : manifest.versionName;

  manifest.versionCode = resolvedCode;
  manifest.versionName = resolvedName;
  manifest.releaseDate = releaseDate;
  manifest.apkSize = apkSize;
  manifest.apkSizeBytes = sizeBytes;
  manifest.checksum = sha256;

  if (manifest.android && typeof manifest.android === 'object') {
    manifest.android.versionCode = resolvedCode;
    manifest.android.versionName = resolvedName;
    manifest.android.releaseDate = releaseDate;
    manifest.android.apkSize = apkSize;
    manifest.android.apkSizeBytes = sizeBytes;
    manifest.android.checksum = sha256;
  }

  fs.writeFileSync(manifestPath, JSON.stringify(manifest, null, 2) + '\n', 'utf8');

  if (!fs.existsSync(sumsPath)) {
    throw new Error(`Missing checksum manifest at ${sumsPath}`);
  }
  const lines = fs.readFileSync(sumsPath, 'utf8').split(/\r?\n/).filter(Boolean);
  let replaced = false;
  const updatedLines = lines.map(line => {
    if (/^[a-fA-F0-9]{64}\s+\*?LofiQ\.apk$/.test(line.trim())) {
      replaced = true;
      return `${sha256} *LofiQ.apk`;
    }
    return line;
  });
  if (!replaced) {
    updatedLines.unshift(`${sha256} *LofiQ.apk`);
  }
  fs.writeFileSync(sumsPath, updatedLines.join('\n') + '\n', 'utf8');

  return {
    versionCode: resolvedCode,
    versionName: resolvedName,
    releaseDate,
    apkSize,
    sizeBytes,
    checksum: sha256
  };
}

const isCliEntry = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isCliEntry) {
  const rootDir = process.cwd();
  const gradlePath = process.env.GRADLE_PATH || path.join(rootDir, 'app', 'build.gradle.kts');
  let gradleCode;
  let gradleName;
  if (fs.existsSync(gradlePath)) {
    const gradleContent = fs.readFileSync(gradlePath, 'utf8');
    const codeMatch = gradleContent.match(/versionCode\s*=\s*(\d+)/);
    const nameMatch = gradleContent.match(/versionName\s*=\s*"([^"]+)"/);
    if (codeMatch) gradleCode = parseInt(codeMatch[1], 10);
    if (nameMatch) gradleName = nameMatch[1];
  }

  const summary = syncReleaseMetadataBundle({
    apkPath: process.env.APK_PATH || path.join(rootDir, 'web', 'downloads', 'LofiQ.apk'),
    manifestPath: process.env.MANIFEST_PATH || path.join(rootDir, 'web', 'version.json'),
    sumsPath: process.env.SHA256SUMS_PATH || path.join(rootDir, 'web', 'downloads', 'SHA256SUMS.txt'),
    versionCode: process.env.RELEASE_VERSION_CODE ? parseInt(process.env.RELEASE_VERSION_CODE, 10) : gradleCode,
    versionName: process.env.RELEASE_VERSION_NAME || gradleName,
    releaseDate: process.env.RELEASE_DATE || new Date().toISOString().slice(0, 10)
  });

  console.log(`Synced web/version.json & SHA256SUMS.txt -> v${summary.versionName} (${summary.versionCode}), ${summary.sizeBytes} bytes, sha256=${summary.checksum}`);
}
