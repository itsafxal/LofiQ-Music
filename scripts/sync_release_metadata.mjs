import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

function formatMegabytes(bytes) {
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

function computeFileStats(filePath) {
  const buf = fs.readFileSync(filePath);
  if (buf.length === 0) {
    throw new Error(`Finalized APK at ${filePath} is empty`);
  }
  return {
    sha256: crypto.createHash('sha256').update(buf).digest('hex').toLowerCase(),
    sizeBytes: buf.length,
    apkSize: formatMegabytes(buf.length)
  };
}

function upsertSumLine(lines, fileName, sha256) {
  const pattern = new RegExp(`^[a-fA-F0-9]{64}\\s+\\*?${fileName.replace('.', '\\.')}$`);
  let replaced = false;
  const updated = lines.map(line => {
    if (pattern.test(line.trim())) {
      replaced = true;
      return `${sha256} *${fileName}`;
    }
    return line;
  });
  if (!replaced) {
    updated.unshift(`${sha256} *${fileName}`);
  }
  return updated;
}

/**
 * Synchronizes web/version.json and web/downloads/SHA256SUMS.txt directly from
 * the finalized signed mobile and TV APK binaries and Gradle release flavors.
 */
export function syncReleaseMetadataBundle({
  apkPath,
  tvApkPath,
  manifestPath,
  sumsPath,
  versionCode,
  versionName,
  tvVersionCode,
  tvVersionName,
  releaseDate = new Date().toISOString().slice(0, 10)
}) {
  if (!fs.existsSync(apkPath)) {
    throw new Error(`Missing finalized APK at ${apkPath}`);
  }
  const mobileStats = computeFileStats(apkPath);

  const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf8'));
  const resolvedCode = Number.isInteger(versionCode) && versionCode > 0 ? versionCode : manifest.versionCode;
  const resolvedName = typeof versionName === 'string' && versionName.trim() ? versionName.trim() : manifest.versionName;

  manifest.versionCode = resolvedCode;
  manifest.versionName = resolvedName;
  manifest.apkSize = mobileStats.apkSize;
  manifest.apkSizeBytes = mobileStats.sizeBytes;
  manifest.checksum = mobileStats.sha256;

  if (manifest.android && typeof manifest.android === 'object') {
    manifest.android.versionCode = resolvedCode;
    manifest.android.versionName = resolvedName;
    manifest.android.apkSize = mobileStats.apkSize;
    manifest.android.apkSizeBytes = mobileStats.sizeBytes;
    manifest.android.checksum = mobileStats.sha256;
  }

  let tvSummary = null;
  if (tvApkPath && fs.existsSync(tvApkPath)) {
    const tvStats = computeFileStats(tvApkPath);
    const resolvedTvCode = Number.isInteger(tvVersionCode) && tvVersionCode > 0 ? tvVersionCode : (manifest.tv?.versionCode || 100);
    const resolvedTvName = typeof tvVersionName === 'string' && tvVersionName.trim() ? tvVersionName.trim() : (manifest.tv?.versionName || '1.0.0');
    manifest.tv = {
      ...(manifest.tv || {}),
      versionCode: resolvedTvCode,
      versionName: resolvedTvName,
      releaseDate,
      apkUrl: '/downloads/LofiQ-TV.apk',
      apkSize: tvStats.apkSize,
      apkSizeBytes: tvStats.sizeBytes,
      checksum: tvStats.sha256,
      releaseNotes: Array.isArray(manifest.tv?.releaseNotes) && manifest.tv.releaseNotes.length > 0
        ? manifest.tv.releaseNotes
        : [
            `Official LofiQ Smart TV Release (v${resolvedTvName} - Build ${resolvedTvCode})`,
            'Dedicated Smart TV workspace with left navigation sidebar, 4-way D-pad focus cursor, widescreen Full Screen Player, and virtual remote mouse for OAuth logins.'
          ]
    };
    tvSummary = {
      versionCode: resolvedTvCode,
      versionName: resolvedTvName,
      ...tvStats
    };
  }

  fs.writeFileSync(manifestPath, JSON.stringify(manifest, null, 2) + '\n', 'utf8');

  if (!fs.existsSync(sumsPath)) {
    throw new Error(`Missing checksum manifest at ${sumsPath}`);
  }
  let updatedLines = fs.readFileSync(sumsPath, 'utf8').split(/\r?\n/).filter(Boolean);
  updatedLines = upsertSumLine(updatedLines, 'LofiQ.apk', mobileStats.sha256);
  if (tvSummary) {
    updatedLines = upsertSumLine(updatedLines, 'LofiQ-TV.apk', tvSummary.sha256);
  }
  fs.writeFileSync(sumsPath, updatedLines.join('\n') + '\n', 'utf8');

  return {
    versionCode: resolvedCode,
    versionName: resolvedName,
    releaseDate,
    apkSize: mobileStats.apkSize,
    sizeBytes: mobileStats.sizeBytes,
    checksum: mobileStats.sha256,
    tv: tvSummary
  };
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

const isCliEntry = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isCliEntry) {
  const rootDir = process.cwd();
  const gradlePath = process.env.GRADLE_PATH || path.join(rootDir, 'app', 'build.gradle.kts');
  let mobileMeta = {};
  let tvMeta = {};
  if (fs.existsSync(gradlePath)) {
    const gradleContent = fs.readFileSync(gradlePath, 'utf8');
    mobileMeta = parseFlavorVersion(gradleContent, 'mobile');
    tvMeta = parseFlavorVersion(gradleContent, 'tv');
  }

  const summary = syncReleaseMetadataBundle({
    apkPath: process.env.APK_PATH || path.join(rootDir, 'web', 'downloads', 'LofiQ.apk'),
    tvApkPath: process.env.TV_APK_PATH || path.join(rootDir, 'web', 'downloads', 'LofiQ-TV.apk'),
    manifestPath: process.env.MANIFEST_PATH || path.join(rootDir, 'web', 'version.json'),
    sumsPath: process.env.SHA256SUMS_PATH || path.join(rootDir, 'web', 'downloads', 'SHA256SUMS.txt'),
    versionCode: process.env.RELEASE_VERSION_CODE ? parseInt(process.env.RELEASE_VERSION_CODE, 10) : mobileMeta.versionCode,
    versionName: process.env.RELEASE_VERSION_NAME || mobileMeta.versionName,
    tvVersionCode: process.env.TV_VERSION_CODE ? parseInt(process.env.TV_VERSION_CODE, 10) : tvMeta.versionCode,
    tvVersionName: process.env.TV_VERSION_NAME || tvMeta.versionName,
    releaseDate: process.env.RELEASE_DATE || new Date().toISOString().slice(0, 10)
  });

  console.log(`Synced Mobile -> v${summary.versionName} (${summary.versionCode}), ${summary.sizeBytes} bytes, sha256=${summary.checksum}`);
  if (summary.tv) {
    console.log(`Synced Smart TV -> v${summary.tv.versionName} (${summary.tv.versionCode}), ${summary.tv.sizeBytes} bytes, sha256=${summary.tv.sha256}`);
  }
}
