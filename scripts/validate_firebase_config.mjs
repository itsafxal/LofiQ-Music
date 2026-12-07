import fs from 'node:fs';
import path from 'node:path';

const DEFAULT_PATH = path.join(process.cwd(), 'app', 'google-services.json');
const EXPECTED_PACKAGE = process.env.EXPECTED_ANDROID_PACKAGE || 'com.sargamify.app';

const args = process.argv.slice(2);
let configPath = process.env.FIREBASE_CONFIG_PATH || DEFAULT_PATH;
for (let i = 0; i < args.length; i++) {
  if (args[i] === '--path' && args[i + 1]) {
    configPath = path.resolve(process.cwd(), args[++i]);
  }
}

const PLACEHOLDERS = [
  'your-firebase-project-id',
  '123456789000',
  'abcdef0123456789abcdef',
  '0000000000000000000000000000000000000000',
  'exampleclientid',
  'dummy',
  'placeholder',
  'your_',
  'your-',
  'changeme'
];

function looksLikePlaceholder(val) {
  if (!val || typeof val !== 'string') return false;
  const lower = val.trim().toLowerCase();
  return PLACEHOLDERS.some((p) => lower.includes(p));
}

export function validateFirebaseConfigFile(targetPath = configPath, expectedPackage = EXPECTED_PACKAGE) {
  const errors = [];
  const warnings = [];

  if (!fs.existsSync(targetPath)) {
    return {
      ok: false,
      errors: [`Missing Firebase config at ${targetPath}`],
      warnings
    };
  }

  let raw;
  try {
    raw = fs.readFileSync(targetPath, 'utf8');
  } catch (e) {
    return { ok: false, errors: [`Unable to read Firebase config: ${e.message}`], warnings };
  }

  if (!raw || !raw.trim()) {
    return { ok: false, errors: ['Firebase config file is empty'], warnings };
  }

  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch (e) {
    return { ok: false, errors: [`Malformed JSON in Firebase config: ${e.message}`], warnings };
  }

  const projectInfo = parsed.project_info || {};
  const projectId = String(projectInfo.project_id || '').trim();
  const projectNumber = String(projectInfo.project_number || '').trim();

  if (!projectId || looksLikePlaceholder(projectId)) {
    errors.push('Invalid or placeholder project_info.project_id');
  }
  if (!projectNumber || !/^\d+$/.test(projectNumber) || looksLikePlaceholder(projectNumber)) {
    errors.push('Invalid or placeholder project_info.project_number');
  }

  const clients = Array.isArray(parsed.client) ? parsed.client : [];
  if (clients.length === 0) {
    errors.push('Missing client entries in google-services.json');
  }

  const matchingClient = clients.find(
    (c) => String(c?.client_info?.android_client_info?.package_name || '').trim() === expectedPackage
  );

  if (!matchingClient) {
    errors.push(`No Android client registered for package "${expectedPackage}"`);
  } else {
    const mobileSdkAppId = String(matchingClient?.client_info?.mobilesdk_app_id || '').trim();
    if (!/^\d+:\d+:android:[0-9a-fA-F]{6,}$/.test(mobileSdkAppId) || looksLikePlaceholder(mobileSdkAppId)) {
      errors.push('Invalid or placeholder client_info.mobilesdk_app_id');
    }

    const apiKeys = Array.isArray(matchingClient.api_key) ? matchingClient.api_key : [];
    const hasValidKey = apiKeys.some((entry) => {
      const k = String(entry?.current_key || '').trim();
      return /^[A-Za-z0-9_-]{20,}$/.test(k) && !looksLikePlaceholder(k);
    });
    if (!hasValidKey) {
      errors.push('Missing or placeholder api_key.current_key');
    }

    const oauthClients = Array.isArray(matchingClient.oauth_client) ? matchingClient.oauth_client : [];
    let hasAndroidOAuth = false;
    let hasWebOAuth = false;
    for (const oauth of oauthClients) {
      const cid = String(oauth?.client_id || '').trim();
      const chash = String(oauth?.android_info?.certificate_hash || '').trim();
      if (looksLikePlaceholder(cid) || looksLikePlaceholder(chash)) {
        errors.push('Placeholder oauth_client identifier or certificate_hash detected');
        break;
      }
      if (oauth?.client_type === 1) hasAndroidOAuth = true;
      if (oauth?.client_type === 3) hasWebOAuth = true;
    }
    if (!hasAndroidOAuth) {
      warnings.push('No Android OAuth client (client_type=1) present for Google Play Integrity / Sign-In fingerprint matching');
    }
    if (!hasWebOAuth) {
      warnings.push('No Web OAuth client (client_type=3) present (required if Google Sign-In ID token exchange is enabled)');
    }
  }

  return { ok: errors.length === 0, errors, warnings };
}

const isCli = process.argv[1] && path.resolve(process.argv[1]) === path.resolve(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1'));
if (isCli) {
  const res = validateFirebaseConfigFile(configPath, EXPECTED_PACKAGE);
  for (const w of res.warnings) {
    console.warn(`⚠️  [WARN] ${w}`);
  }
  if (!res.ok) {
    for (const e of res.errors) {
      console.error(`❌ [ERROR] ${e}`);
    }
    process.exit(1);
  }
  console.log(`✅ [PASS] Authentic Firebase configuration validated for package "${EXPECTED_PACKAGE}" (secrets redacted).`);
}
