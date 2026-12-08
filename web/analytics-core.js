/**
 * Pure analytics data aggregation & smooth monotone spline math.
 * Zero side effects; shared between web/analytics.js (browser ES module)
 * and Node test suites.
 */

export function toUtcDateKey(dateInput = new Date()) {
  const d = dateInput instanceof Date ? dateInput : new Date(dateInput);
  return d.toISOString().slice(0, 10);
}

export function addUtcDays(dateKey, deltaDays) {
  const [y, m, d] = dateKey.split('-').map(Number);
  const dt = new Date(Date.UTC(y, m - 1, d + deltaDays));
  return toUtcDateKey(dt);
}

export function enumerateUtcDateKeys(startDateKey, endDateKey) {
  const keys = [];
  if (!startDateKey || !endDateKey || startDateKey > endDateKey) return keys;
  let cursor = startDateKey;
  let guard = 0;
  while (cursor <= endDateKey && guard < 3660) {
    keys.push(cursor);
    cursor = addUtcDays(cursor, 1);
    guard++;
  }
  return keys;
}

export function formatShortDateLabel(dateKey) {
  const [y, m, d] = dateKey.split('-').map(Number);
  const dt = new Date(Date.UTC(y, m - 1, d));
  return dt.toLocaleDateString('en-US', {
    month: 'short',
    day: 'numeric',
    timeZone: 'UTC'
  });
}

export function formatHourLabel(hourUtc) {
  const h = ((hourUtc % 24) + 24) % 24;
  if (h === 0) return '12 AM';
  if (h < 12) return `${h} AM`;
  if (h === 12) return '12 PM';
  return `${h - 12} PM`;
}

/**
 * Aggregates genuinely recorded daily receipts for "Today" (UTC day) into hourly buckets
 * up through the current UTC hour (no future points, no fabricated history).
 */
export function buildTodaySeries(receipts = [], now = new Date()) {
  const todayKey = toUtcDateKey(now);
  const maxHour = now.getUTCHours();
  const buckets = Array.from({ length: maxHour + 1 }, (_, hour) => ({
    key: `${todayKey}T${String(hour).padStart(2, '0')}:00Z`,
    label: formatHourLabel(hour),
    fullLabel: `${formatShortDateLabel(todayKey)}, ${String(hour).padStart(2, '0')}:00 UTC`,
    visitors: 0,
    downloads: 0
  }));

  for (const item of receipts) {
    if (!item || item.dateKey !== todayKey) continue;
    const ts = Number(item.timestampMs);
    if (!Number.isFinite(ts)) continue;
    const hour = new Date(ts).getUTCHours();
    if (hour < 0 || hour > maxHour) continue;
    if (item.type === 'visitor') {
      buckets[hour].visitors += 1;
    } else if (item.type === 'download' && item.verifiedRequest === true) {
      buckets[hour].downloads += 1;
    }
  }

  return buckets;
}

/**
 * Builds daily time series over [today - (days - 1) .. today] using genuinely recorded
 * daily documents. Unrecorded days within the active window represent 0 activity.
 */
export function buildTrailingDailySeries(dailyDocs = [], days = 7, now = new Date()) {
  const endKey = toUtcDateKey(now);
  const startKey = addUtcDays(endKey, -(days - 1));
  const byDate = new Map();

  for (const doc of dailyDocs) {
    if (!doc || !doc.dateKey) continue;
    byDate.set(doc.dateKey, {
      visitors: Math.max(0, Number(doc.visitors) || 0),
      downloads: Math.max(0, Number(doc.downloads) || 0)
    });
  }

  return enumerateUtcDateKeys(startKey, endKey).map((dateKey) => {
    const entry = byDate.get(dateKey) || { visitors: 0, downloads: 0 };
    return {
      key: dateKey,
      label: formatShortDateLabel(dateKey),
      fullLabel: dateKey,
      visitors: entry.visitors,
      downloads: entry.downloads
    };
  });
}

/**
 * Builds All-Time daily time series strictly from the earliest genuinely recorded date
 * up to today (never fabricating earlier history before tracking began).
 */
export function buildAllTimeDailySeries(dailyDocs = [], now = new Date()) {
  const validDocs = (dailyDocs || [])
    .filter((d) => d && typeof d.dateKey === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(d.dateKey))
    .sort((a, b) => a.dateKey.localeCompare(b.dateKey));

  if (validDocs.length === 0) {
    return [];
  }

  const endKey = toUtcDateKey(now);
  const startKey = validDocs[0].dateKey;
  const effectiveEnd = endKey >= startKey ? endKey : validDocs[validDocs.length - 1].dateKey;
  const byDate = new Map(
    validDocs.map((d) => [
      d.dateKey,
      {
        visitors: Math.max(0, Number(d.visitors) || 0),
        downloads: Math.max(0, Number(d.downloads) || 0)
      }
    ])
  );

  return enumerateUtcDateKeys(startKey, effectiveEnd).map((dateKey) => {
    const entry = byDate.get(dateKey) || { visitors: 0, downloads: 0 };
    return {
      key: dateKey,
      label: formatShortDateLabel(dateKey),
      fullLabel: dateKey,
      visitors: entry.visitors,
      downloads: entry.downloads
    };
  });
}

/**
 * Computes nice integer Y-axis ticks starting cleanly at 0.
 */
export function computeYAxisTicks(maxValue, tickCount = 4) {
  const safeMax = Math.max(4, Math.ceil(maxValue || 0));
  const rawStep = safeMax / tickCount;
  const magnitude = Math.pow(10, Math.floor(Math.log10(rawStep)));
  const normalized = rawStep / magnitude;
  let niceStep = 1;
  if (normalized <= 1) niceStep = 1;
  else if (normalized <= 2) niceStep = 2;
  else if (normalized <= 5) niceStep = 5;
  else niceStep = 10;

  const step = Math.max(1, niceStep * magnitude);
  const top = Math.max(step * tickCount, Math.ceil(safeMax / step) * step);
  const finalStep = Math.max(1, Math.ceil(top / tickCount));
  const ticks = [];
  for (let i = 0; i <= tickCount; i++) {
    ticks.push(i * finalStep);
  }
  return {
    ticks,
    maxY: ticks[ticks.length - 1]
  };
}

/**
 * Converts { x, y } data coordinates into a smooth Monotone Cubic Hermite spline SVG path
 * (Fritsch-Carlson algorithm), preventing overshoot past yBaseline (zero floor) while
 * keeping smooth organic curvature across all points.
 */
export function buildMonotoneSplinePaths(points, baselineY) {
  if (!Array.isArray(points) || points.length === 0) {
    return { linePath: '', areaPath: '' };
  }
  if (points.length === 1) {
    const p = points[0];
    const halfSpan = 28;
    const x0 = Math.max(0, p.x - halfSpan);
    const x1 = p.x + halfSpan;
    const linePath = `M ${x0.toFixed(2)} ${p.y.toFixed(2)} L ${x1.toFixed(2)} ${p.y.toFixed(2)}`;
    const areaPath = `${linePath} L ${x1.toFixed(2)} ${baselineY.toFixed(2)} L ${x0.toFixed(2)} ${baselineY.toFixed(2)} Z`;
    return { linePath, areaPath };
  }

  const n = points.length;
  const dx = new Array(n - 1);
  const dy = new Array(n - 1);
  const slopes = new Array(n - 1);

  for (let i = 0; i < n - 1; i++) {
    dx[i] = points[i + 1].x - points[i].x;
    dy[i] = points[i + 1].y - points[i].y;
    slopes[i] = dx[i] !== 0 ? dy[i] / dx[i] : 0;
  }

  const tangents = new Array(n).fill(0);
  tangents[0] = slopes[0];
  tangents[n - 1] = slopes[n - 2];

  for (let i = 1; i < n - 1; i++) {
    if (slopes[i - 1] * slopes[i] <= 0) {
      tangents[i] = 0;
    } else {
      tangents[i] = (slopes[i - 1] + slopes[i]) / 2;
    }
  }

  // Fritsch-Carlson monotonicity limiter
  for (let i = 0; i < n - 1; i++) {
    if (Math.abs(slopes[i]) < 1e-9) {
      tangents[i] = 0;
      tangents[i + 1] = 0;
    } else {
      const a = tangents[i] / slopes[i];
      const b = tangents[i + 1] / slopes[i];
      const sq = a * a + b * b;
      if (sq > 9) {
        const tau = 3 / Math.sqrt(sq);
        tangents[i] = tau * a * slopes[i];
        tangents[i + 1] = tau * b * slopes[i];
      }
    }
  }

  let linePath = `M ${points[0].x.toFixed(2)} ${points[0].y.toFixed(2)}`;
  for (let i = 0; i < n - 1; i++) {
    const p0 = points[i];
    const p1 = points[i + 1];
    const seg = dx[i] / 3;
    const cp1x = p0.x + seg;
    const cp1y = Math.min(baselineY, p0.y + tangents[i] * seg);
    const cp2x = p1.x - seg;
    const cp2y = Math.min(baselineY, p1.y - tangents[i + 1] * seg);
    linePath += ` C ${cp1x.toFixed(2)} ${cp1y.toFixed(2)}, ${cp2x.toFixed(2)} ${cp2y.toFixed(2)}, ${p1.x.toFixed(2)} ${p1.y.toFixed(2)}`;
  }

  const first = points[0];
  const last = points[n - 1];
  const areaPath =
    `${linePath} L ${last.x.toFixed(2)} ${baselineY.toFixed(2)} ` +
    `L ${first.x.toFixed(2)} ${baselineY.toFixed(2)} Z`;

  return { linePath, areaPath };
}
