/**
 * LofiQ Privacy-Safe Cross-Host Analytics Telemetry Endpoint (Vercel Serverless)
 * - Unifies www.lofiq.in (Primary Vercel) and mybackuplofiq.netlify.app (Secondary Netlify).
 * - Filters bots, crawlers, headless probes, and LofiQ-Android OTA updater traffic.
 * - Rejects raw UI download clicks (requires verifiedRequest === true & clickOnly !== true).
 * - Deduplicates per visitor per UTC day across both distribution hosts via one-way SHA-256.
 * - Writes atomically via Firestore REST :commit with currentDocument.exists=false precondition.
 */

const crypto = require('node:crypto');

const FIREBASE_PROJECT_ID = 'sargamify-4e87c';
const FIRESTORE_COMMIT_URL =
  `https://firestore.googleapis.com/v1/projects/${FIREBASE_PROJECT_ID}/databases/(default)/documents:commit`;

const ALLOWED_ORIGINS = new Set([
  'https://www.lofiq.in',
  'https://lofiq.in',
  'https://mybackuplofiq.netlify.app'
]);

const ALLOWED_HOSTS = new Set([
  'www.lofiq.in',
  'lofiq.in',
  'mybackuplofiq.netlify.app'
]);

const BOT_UA_PATTERN =
  /(bot|crawler|spider|slurp|bingpreview|facebookexternalhit|whatsapp|telegrambot|discordbot|headlesschrome|phantomjs|lighthouse|pagespeed|gtmetrix|pingdom|uptimerobot|curl|wget|python-requests|undici|node-fetch|postman|insomnia|lofiq-android|verify_dual_deployments)/i;

function isBotUserAgent(userAgent) {
  if (!userAgent || typeof userAgent !== 'string') return true;
  const trimmed = userAgent.trim();
  if (trimmed.length < 12) return true;
  return BOT_UA_PATTERN.test(trimmed);
}

function isAllowedOrigin(origin) {
  if (!origin || typeof origin !== 'string') return false;
  return ALLOWED_ORIGINS.has(origin.trim().toLowerCase());
}

function normalizeHost(host) {
  if (!host || typeof host !== 'string') return '';
  const cleaned = host.trim().toLowerCase();
  return ALLOWED_HOSTS.has(cleaned) ? cleaned : '';
}

function extractClientIp(headers = {}, remoteAddress = '') {
  const xff = headers['x-forwarded-for'] || headers['X-Forwarded-For'];
  if (typeof xff === 'string' && xff.trim()) {
    const first = xff.split(',')[0].trim();
    if (first) return first;
  }
  const realIp =
    headers['x-real-ip'] ||
    headers['X-Real-IP'] ||
    headers['x-vercel-forwarded-for'] ||
    headers['cf-connecting-ip'];
  if (typeof realIp === 'string' && realIp.trim()) {
    return realIp.trim();
  }
  return typeof remoteAddress === 'string' ? remoteAddress.trim() : '';
}

function getUtcDateKey(date = new Date()) {
  return date.toISOString().slice(0, 10);
}

function computeDailyDedupKey({ dateKey, clientIp = '', userAgent = '', clientToken = '' }) {
  const normalizedIp = (clientIp || '').trim();
  const normalizedUa = (userAgent || '').trim().toLowerCase().slice(0, 160);
  const safeToken =
    typeof clientToken === 'string' && /^[a-f0-9_-]{8,64}$/i.test(clientToken.trim())
      ? clientToken.trim().toLowerCase()
      : '';

  // When server sees client IP + UA, both www.lofiq.in and mybackuplofiq.netlify.app
  // yield the exact same daily SHA-256 token -> zero cross-source double-counting.
  const entropy = normalizedIp
    ? `${dateKey}|${normalizedIp}|${normalizedUa}|lofiq-analytics-v1`
    : `${dateKey}|${safeToken || 'anon'}|${normalizedUa}|lofiq-analytics-v1`;

  return crypto.createHash('sha256').update(entropy).digest('hex').slice(0, 40);
}

function evaluateTelemetryPayload(body, { userAgent, origin } = {}) {
  if (isBotUserAgent(userAgent)) {
    return { accepted: false, reason: 'bot_or_automation' };
  }
  if (!body || typeof body !== 'object') {
    return { accepted: false, reason: 'invalid_payload' };
  }

  const type = body.type;
  if (type !== 'visitor' && type !== 'download') {
    return { accepted: false, reason: 'unsupported_type' };
  }

  let host = normalizeHost(body.host);
  if (!host && origin) {
    try {
      host = normalizeHost(new URL(origin).hostname);
    } catch {
      host = '';
    }
  }
  if (!host) {
    return { accepted: false, reason: 'untrusted_host' };
  }

  if (type === 'download') {
    if (body.clickOnly === true || body.verifiedRequest !== true) {
      return { accepted: false, reason: 'click_not_verified_download' };
    }
  }

  const parsedVersion = Number.isInteger(body.versionCode)
    ? body.versionCode
    : parseInt(body.versionCode, 10);
  const versionCode =
    Number.isFinite(parsedVersion) && parsedVersion >= 0 && parsedVersion <= 1000000
      ? parsedVersion
      : 0;

  return {
    accepted: true,
    type,
    host,
    versionCode,
    verifiedRequest: type === 'download' ? true : Boolean(body.verifiedRequest),
    clientToken: typeof body.clientToken === 'string' ? body.clientToken : ''
  };
}

function buildFirestoreCommitPayload({ type, dateKey, dedupKey, host, timestampMs, versionCode, verifiedRequest }) {
  const prefix = type === 'download' ? 'dl_' : 'vis_';
  const receiptId = `${dateKey}_${prefix}${dedupKey}`;
  const dbBase = `projects/${FIREBASE_PROJECT_ID}/databases/(default)/documents`;

  const visitorDelta = type === 'visitor' ? '1' : '0';
  const downloadDelta = type === 'download' ? '1' : '0';

  const receiptFields = {
    type: { stringValue: type },
    dateKey: { stringValue: dateKey },
    dedupKey: { stringValue: dedupKey },
    host: { stringValue: host },
    timestampMs: { integerValue: String(timestampMs) },
    verifiedRequest: { booleanValue: Boolean(verifiedRequest) }
  };
  if (versionCode > 0) {
    receiptFields.versionCode = { integerValue: String(versionCode) };
  }

  return {
    receiptId,
    payload: {
      writes: [
        {
          currentDocument: { exists: false },
          update: {
            name: `${dbBase}/site_analytics_receipts/${receiptId}`,
            fields: receiptFields
          }
        },
        {
          update: {
            name: `${dbBase}/site_analytics_daily/${dateKey}`,
            fields: {
              dateKey: { stringValue: dateKey },
              lastReceiptId: { stringValue: receiptId },
              updatedAtMs: { integerValue: String(timestampMs) }
            }
          },
          updateMask: {
            fieldPaths: ['dateKey', 'lastReceiptId', 'updatedAtMs']
          },
          updateTransforms: [
            { fieldPath: 'visitors', increment: { integerValue: visitorDelta } },
            { fieldPath: 'downloads', increment: { integerValue: downloadDelta } }
          ]
        },
        {
          update: {
            name: `${dbBase}/site_analytics_summary/global`,
            fields: {
              lastReceiptId: { stringValue: receiptId },
              updatedAtMs: { integerValue: String(timestampMs) }
            }
          },
          updateMask: {
            fieldPaths: ['lastReceiptId', 'updatedAtMs']
          },
          updateTransforms: [
            { fieldPath: 'totalVisitors', increment: { integerValue: visitorDelta } },
            { fieldPath: 'totalDownloads', increment: { integerValue: downloadDelta } }
          ]
        }
      ]
    }
  };
}

function parseJsonBody(req) {
  if (req.body && typeof req.body === 'object') return req.body;
  if (typeof req.body === 'string' && req.body.trim()) {
    try {
      return JSON.parse(req.body);
    } catch {
      return null;
    }
  }
  return null;
}

async function handler(req, res) {
  const origin = req.headers?.origin || '';
  if (isAllowedOrigin(origin)) {
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Vary', 'Origin');
  }
  res.setHeader('Access-Control-Allow-Methods', 'POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type');
  res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate');

  if (req.method === 'OPTIONS') {
    return res.status(204).end();
  }
  if (req.method !== 'POST') {
    return res.status(405).json({ ok: false, error: 'method_not_allowed' });
  }

  const userAgent = req.headers?.['user-agent'] || '';
  const body = parseJsonBody(req);
  const evaluation = evaluateTelemetryPayload(body, { userAgent, origin });

  if (!evaluation.accepted) {
    return res.status(200).json({ ok: true, counted: false, reason: evaluation.reason });
  }

  const now = new Date();
  const dateKey = getUtcDateKey(now);
  const timestampMs = now.getTime();
  const clientIp = extractClientIp(req.headers, req.socket?.remoteAddress);
  const dedupKey = computeDailyDedupKey({
    dateKey,
    clientIp,
    userAgent,
    clientToken: evaluation.clientToken
  });

  const { receiptId, payload } = buildFirestoreCommitPayload({
    type: evaluation.type,
    dateKey,
    dedupKey,
    host: evaluation.host,
    timestampMs,
    versionCode: evaluation.versionCode,
    verifiedRequest: evaluation.verifiedRequest
  });

  const apiKey = process.env.FIREBASE_WEB_API_KEY || '';
  const endpointUrl = apiKey
    ? `${FIRESTORE_COMMIT_URL}?key=${encodeURIComponent(apiKey)}`
    : FIRESTORE_COMMIT_URL;

  try {
    const response = await fetch(endpointUrl, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });

    if (response.ok) {
      return res.status(200).json({
        ok: true,
        counted: true,
        deduplicated: false,
        dateKey,
        receiptId
      });
    }

    const errText = await response.text();
    if (response.status === 409 || errText.includes('ALREADY_EXISTS')) {
      return res.status(200).json({
        ok: true,
        counted: false,
        deduplicated: true,
        dateKey,
        receiptId
      });
    }

    return res.status(200).json({
      ok: false,
      counted: false,
      reason: 'upstream_rejected',
      status: response.status
    });
  } catch {
    return res.status(200).json({
      ok: false,
      counted: false,
      reason: 'upstream_unreachable'
    });
  }
}

handler.helpers = {
  ALLOWED_HOSTS,
  ALLOWED_ORIGINS,
  FIREBASE_PROJECT_ID,
  isBotUserAgent,
  isAllowedOrigin,
  normalizeHost,
  extractClientIp,
  getUtcDateKey,
  computeDailyDedupKey,
  evaluateTelemetryPayload,
  buildFirestoreCommitPayload
};

module.exports = handler;
