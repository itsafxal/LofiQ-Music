#!/usr/bin/env node
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

function parseServiceAccount(raw) {
  const trimmed = (raw || '').trim();
  if (!trimmed) return null;
  if (trimmed.startsWith('{')) {
    return JSON.parse(trimmed);
  }
  const decoded = Buffer.from(trimmed, 'base64').toString('utf8').trim();
  return JSON.parse(decoded);
}

function base64UrlEncode(input) {
  return Buffer.from(input)
    .toString('base64')
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/g, '');
}

async function fetchOAuthAccessToken(sa) {
  const nowSec = Math.floor(Date.now() / 1000);
  const header = base64UrlEncode(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const claimSet = base64UrlEncode(
    JSON.stringify({
      iss: sa.client_email,
      scope: 'https://www.googleapis.com/auth/firebase.messaging',
      aud: sa.token_uri || 'https://oauth2.googleapis.com/token',
      iat: nowSec,
      exp: nowSec + 3600,
    })
  );

  const unsignedJwt = `${header}.${claimSet}`;
  const signer = crypto.createSign('RSA-SHA256');
  signer.update(unsignedJwt);
  signer.end();
  const signature = base64UrlEncode(signer.sign(sa.private_key));
  const assertion = `${unsignedJwt}.${signature}`;

  const tokenResp = await fetch(sa.token_uri || 'https://oauth2.googleapis.com/token', {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({
      grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
      assertion,
    }),
  });

  if (!tokenResp.ok) {
    const errBody = await tokenResp.text();
    throw new Error(`OAuth token exchange failed (${tokenResp.status}): ${errBody}`);
  }
  const tokenJson = await tokenResp.json();
  return tokenJson.access_token;
}

async function main() {
  const rawSecret = process.env.FIREBASE_SERVICE_ACCOUNT_JSON;
  if (!rawSecret || !rawSecret.trim()) {
    console.log(
      '::warning::FIREBASE_SERVICE_ACCOUNT_JSON secret not configured. Skipping instant FCM release push (devices will still detect the update on launch/resume & 15m WorkManager).'
    );
    return;
  }

  const versionPath = path.resolve(process.cwd(), 'web/version.json');
  const versionMeta = JSON.parse(fs.readFileSync(versionPath, 'utf8'));
  const versionCode = String(versionMeta.versionCode || '');
  const versionName = String(versionMeta.versionName || '');
  const apkSize = String(versionMeta.apkSize || '');

  if (!versionCode || !versionName) {
    throw new Error('Missing versionCode or versionName in web/version.json');
  }

  const sa = parseServiceAccount(rawSecret);
  if (!sa?.project_id || !sa?.client_email || !sa?.private_key) {
    throw new Error('FIREBASE_SERVICE_ACCOUNT_JSON is missing project_id, client_email, or private_key');
  }

  const accessToken = await fetchOAuthAccessToken(sa);
  const fcmUrl = `https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`;

  const payload = {
    message: {
      topic: 'lofiq_updates',
      data: {
        action: 'app_update',
        version_code: versionCode,
        version_name: versionName,
        apk_size: apkSize,
      },
      android: {
        priority: 'high',
        ttl: '86400s',
      },
    },
  };

  const fcmResp = await fetch(fcmUrl, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${accessToken}`,
      'Content-Type': 'application/json',
    },
    body: JSON.stringify(payload),
  });

  if (!fcmResp.ok) {
    const errText = await fcmResp.text();
    throw new Error(`FCM HTTP v1 broadcast failed (${fcmResp.status}): ${errText}`);
  }

  const result = await fcmResp.json();
  console.log(`✅ Instant FCM update notification pushed to topic 'lofiq_updates' for v${versionName} (Build ${versionCode}): ${result.name}`);
}

main().catch((err) => {
  console.error(`::warning::FCM update broadcast skipped/failed cleanly: ${err.message}`);
});
