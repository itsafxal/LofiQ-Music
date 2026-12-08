import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import {
  buildAllTimeDailySeries,
  buildMonotoneSplinePaths,
  buildTodaySeries,
  buildTrailingDailySeries,
  computeYAxisTicks
} from '../web/analytics-core.js';

const require = createRequire(import.meta.url);
const trackHandler = require('../web/api/track.js');
const { helpers } = trackHandler;

console.log('====================================================');
console.log('   LofiQ Website Analytics & Telemetry Test Suite   ');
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

runTest('Cross-host deduplication yields identical daily key for Vercel & Netlify from same user', () => {
  const keyVercel = helpers.computeDailyDedupKey({
    dateKey: '2026-12-08',
    clientIp: '203.0.113.42',
    userAgent: 'Mozilla/5.0 (Linux; Android 15) Chrome/131.0.0.0 Mobile Safari/537.36',
    clientToken: 'vercel_local_token_aaa'
  });
  const keyNetlify = helpers.computeDailyDedupKey({
    dateKey: '2026-12-08',
    clientIp: '203.0.113.42',
    userAgent: 'Mozilla/5.0 (Linux; Android 15) Chrome/131.0.0.0 Mobile Safari/537.36',
    clientToken: 'netlify_local_token_bbb'
  });
  assert.equal(keyVercel, keyNetlify);
  assert.match(keyVercel, /^[a-f0-9]{40}$/);
});

runTest('Distinct visitors produce distinct daily deduplication keys', () => {
  const userA = helpers.computeDailyDedupKey({
    dateKey: '2026-12-08',
    clientIp: '203.0.113.42',
    userAgent: 'Mozilla/5.0 Chrome/131.0'
  });
  const userB = helpers.computeDailyDedupKey({
    dateKey: '2026-12-08',
    clientIp: '198.51.100.19',
    userAgent: 'Mozilla/5.0 Chrome/131.0'
  });
  assert.notEqual(userA, userB);
});

runTest('Telemetry distinguishes raw download clicks from verified actual APK download requests', () => {
  const browserUa = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36';
  const rawClick = helpers.evaluateTelemetryPayload(
    { type: 'download', host: 'www.lofiq.in', clickOnly: true, verifiedRequest: false, versionCode: 77 },
    { userAgent: browserUa, origin: 'https://www.lofiq.in' }
  );
  assert.equal(rawClick.accepted, false);
  assert.equal(rawClick.reason, 'click_not_verified_download');

  const unverifiedDownload = helpers.evaluateTelemetryPayload(
    { type: 'download', host: 'www.lofiq.in', verifiedRequest: false },
    { userAgent: browserUa, origin: 'https://www.lofiq.in' }
  );
  assert.equal(unverifiedDownload.accepted, false);

  const verifiedDownload = helpers.evaluateTelemetryPayload(
    { type: 'download', host: 'mybackuplofiq.netlify.app', verifiedRequest: true, clickOnly: false, versionCode: 77 },
    { userAgent: browserUa, origin: 'https://mybackuplofiq.netlify.app' }
  );
  assert.equal(verifiedDownload.accepted, true);
  assert.equal(verifiedDownload.host, 'mybackuplofiq.netlify.app');
  assert.equal(verifiedDownload.verifiedRequest, true);
});

runTest('Telemetry rejects bots, headless probes, curl, and LofiQ-Android OTA updaters', () => {
  for (const ua of [
    'LofiQ-Android/2.0.2',
    'Googlebot/2.1 (+http://www.google.com/bot.html)',
    'Mozilla/5.0 HeadlessChrome/131.0.0.0',
    'curl/8.4.0',
    'verify_dual_deployments/1.0'
  ]) {
    const res = helpers.evaluateTelemetryPayload(
      { type: 'visitor', host: 'www.lofiq.in' },
      { userAgent: ua, origin: 'https://www.lofiq.in' }
    );
    assert.equal(res.accepted, false, `Expected bot UA rejection for ${ua}`);
  }
});

runTest('Atomic Firestore commit payload binds fresh receipt creation and +1 transforms', () => {
  const { receiptId, payload } = helpers.buildFirestoreCommitPayload({
    type: 'download',
    dateKey: '2026-12-08',
    dedupKey: 'a'.repeat(40),
    host: 'www.lofiq.in',
    timestampMs: 1796740000000,
    versionCode: 77,
    verifiedRequest: true
  });
  assert.equal(receiptId, `2026-12-08_dl_${'a'.repeat(40)}`);
  assert.equal(payload.writes.length, 3);
  assert.deepEqual(payload.writes[0].currentDocument, { exists: false });
  assert.equal(payload.writes[1].updateTransforms[0].increment.integerValue, '0');
  assert.equal(payload.writes[1].updateTransforms[1].increment.integerValue, '1');
  assert.equal(payload.writes[2].updateTransforms[1].increment.integerValue, '1');
});

runTest('Today hourly series stops at current UTC hour and ignores unverified download receipts', () => {
  const now = new Date('2026-12-08T10:30:00Z');
  const series = buildTodaySeries(
    [
      { type: 'visitor', dateKey: '2026-12-08', timestampMs: Date.parse('2026-12-08T03:15:00Z'), verifiedRequest: true },
      { type: 'download', dateKey: '2026-12-08', timestampMs: Date.parse('2026-12-08T09:10:00Z'), verifiedRequest: true },
      { type: 'download', dateKey: '2026-12-08', timestampMs: Date.parse('2026-12-08T09:20:00Z'), verifiedRequest: false },
      { type: 'visitor', dateKey: '2026-12-08', timestampMs: Date.parse('2026-12-08T21:00:00Z'), verifiedRequest: true }
    ],
    now
  );
  assert.equal(series.length, 11); // hours 0..10 only
  assert.equal(series[3].visitors, 1);
  assert.equal(series[9].downloads, 1);
});

runTest('Trailing daily & All-Time series never fabricate history when empty', () => {
  const now = new Date('2026-12-08T12:00:00Z');
  assert.deepEqual(buildAllTimeDailySeries([], now), []);

  const seven = buildTrailingDailySeries(
    [{ dateKey: '2026-12-06', visitors: 5, downloads: 2 }],
    7,
    now
  );
  assert.equal(seven.length, 7);
  assert.equal(seven[4].visitors, 5);
  assert.equal(seven[4].downloads, 2);
  assert.equal(seven[0].visitors, 0);
  assert.equal(seven[6].visitors, 0);
});

runTest('Monotone cubic spline generates valid smooth SVG curve without negative overshoot', () => {
  const baselineY = 250;
  const pts = [
    { x: 40, y: 250 },
    { x: 140, y: 250 },
    { x: 240, y: 60 },
    { x: 340, y: 250 },
    { x: 440, y: 250 }
  ];
  const { linePath, areaPath } = buildMonotoneSplinePaths(pts, baselineY);
  assert.ok(linePath.startsWith('M 40.00 250.00'));
  assert.ok(linePath.includes(' C '));
  assert.ok(areaPath.endsWith('Z'));
  const yPairs = [...linePath.matchAll(/[-+]?\d+\.\d+\s+([-+]?\d+\.\d+)/g)].map((m) => Number(m[1]));
  assert.ok(yPairs.every((y) => y <= baselineY + 0.01), 'Spline must never dip below zero baseline');
  const axis = computeYAxisTicks(0);
  assert.equal(axis.ticks[0], 0);
});

runTest('Dashboard HTML strictly displays only Total Visitors & Total Downloads and privacy headers', () => {
  const html = fs.readFileSync(path.join(ROOT, 'web', 'analytics.html'), 'utf8');
  const vercelJson = JSON.parse(fs.readFileSync(path.join(ROOT, 'web', 'vercel.json'), 'utf8'));
  const robots = fs.readFileSync(path.join(ROOT, 'web', 'robots.txt'), 'utf8');

  assert.ok(html.includes('noindex, nofollow'));
  assert.ok(html.includes('assets/logo.png'));
  assert.ok(html.includes('Total Visitors'));
  assert.ok(html.includes('Total Downloads'));
  assert.ok(!/Active Visitors|Page Views|Countries|Devices/i.test(html));
  assert.ok(vercelJson.rewrites.some((r) => r.source === '/analytics' && r.destination === '/analytics.html'));
  assert.ok(robots.includes('Disallow: /analytics'));
});

console.log('----------------------------------------------------');
console.log(`Summary: ${passed} passed, ${failed} failed out of ${passed + failed} tests.`);
console.log('----------------------------------------------------');
if (failed > 0) process.exit(1);
