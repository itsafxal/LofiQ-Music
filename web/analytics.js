import {
  addUtcDays,
  buildAllTimeDailySeries,
  buildMonotoneSplinePaths,
  buildTodaySeries,
  buildTrailingDailySeries,
  computeYAxisTicks,
  toUtcDateKey
} from './analytics-core.js';

import { initializeApp, getApps } from 'https://www.gstatic.com/firebasejs/11.1.0/firebase-app.js';
import {
  getAuth,
  GoogleAuthProvider,
  onAuthStateChanged,
  signInWithEmailAndPassword,
  signInWithPopup,
  signOut
} from 'https://www.gstatic.com/firebasejs/11.1.0/firebase-auth.js';
import {
  collection,
  doc,
  getDoc,
  getDocs,
  getFirestore,
  orderBy,
  query,
  where
} from 'https://www.gstatic.com/firebasejs/11.1.0/firebase-firestore.js';

const LOCAL_CONFIG_STORAGE_KEY = 'lofiq_analytics_firebase_cfg_v1';
const OWNER_EMAIL = (window.LOFIQ_ANALYTICS_OWNER_EMAIL || 'itsafxal07@gmail.com').toLowerCase();

const RANGE_META = {
  today: {
    label: 'Today',
    sublabel: 'Today (Hourly UTC)'
  },
  '7d': {
    label: 'Last 7 Days',
    sublabel: 'Last 7 Days'
  },
  '30d': {
    label: 'Last 30 Days',
    sublabel: 'Last 30 Days'
  },
  all: {
    label: 'All Time',
    sublabel: 'All Time'
  }
};

const state = {
  range: '7d',
  metric: 'visitors',
  visitorsTotal: 0,
  downloadsTotal: 0,
  series: [],
  chartPoints: [],
  animatedValues: { visitors: 0, downloads: 0 },
  firebaseAuth: null,
  firestore: null,
  loading: false
};

const els = {
  authGate: document.getElementById('auth-gate'),
  dashboardView: document.getElementById('dashboard-view'),
  googleBtn: document.getElementById('google-signin-btn'),
  emailForm: document.getElementById('email-signin-form'),
  emailInput: document.getElementById('auth-email'),
  passwordInput: document.getElementById('auth-password'),
  emailBtn: document.getElementById('email-signin-btn'),
  authStatus: document.getElementById('auth-status'),
  restrictedSignoutBtn: document.getElementById('restricted-signout-btn'),
  configDrawer: document.getElementById('firebase-config-drawer'),
  cfgApiKey: document.getElementById('cfg-api-key'),
  cfgAppId: document.getElementById('cfg-app-id'),
  saveCfgBtn: document.getElementById('save-cfg-btn'),
  ownerIdentity: document.getElementById('owner-identity'),
  refreshBtn: document.getElementById('refresh-btn'),
  signoutBtn: document.getElementById('signout-btn'),
  lastSyncedText: document.getElementById('last-synced-text'),
  rangeBtns: Array.from(document.querySelectorAll('[data-range]')),
  metricBtns: Array.from(document.querySelectorAll('[data-metric]')),
  cardVisitors: document.getElementById('card-visitors'),
  cardDownloads: document.getElementById('card-downloads'),
  statVisitorsVal: document.getElementById('stat-visitors-value'),
  statDownloadsVal: document.getElementById('stat-downloads-value'),
  statVisitorsCaption: document.getElementById('stat-visitors-caption'),
  statDownloadsCaption: document.getElementById('stat-downloads-caption'),
  chartHeading: document.getElementById('chart-heading'),
  chartSubheading: document.getElementById('chart-subheading'),
  chartStage: document.getElementById('chart-stage'),
  chartSvg: document.getElementById('trend-chart-svg'),
  gridLayer: document.getElementById('chart-grid-layer'),
  labelsLayer: document.getElementById('chart-labels-layer'),
  areaPath: document.getElementById('chart-area-path'),
  linePath: document.getElementById('chart-line-path'),
  hoverLayer: document.getElementById('chart-hover-layer'),
  hoverCrosshair: document.getElementById('hover-crosshair'),
  hoverDotHalo: document.getElementById('hover-dot-halo'),
  hoverDot: document.getElementById('hover-dot'),
  tooltip: document.getElementById('chart-tooltip'),
  tooltipDate: document.getElementById('tooltip-date'),
  tooltipValue: document.getElementById('tooltip-value'),
  emptyPill: document.getElementById('chart-empty-pill')
};

function readEffectiveFirebaseConfig() {
  const base = { ...(window.LOFIQ_FIREBASE_CONFIG || {}) };
  try {
    const savedRaw = localStorage.getItem(LOCAL_CONFIG_STORAGE_KEY);
    if (savedRaw) {
      const saved = JSON.parse(savedRaw);
      if (saved && typeof saved === 'object') {
        if (saved.apiKey) base.apiKey = String(saved.apiKey).trim();
        if (saved.appId) base.appId = String(saved.appId).trim();
      }
    }
  } catch {
    // Ignore storage read errors
  }
  return base;
}

function showAuthStatus(message, isError = false) {
  if (!els.authStatus) return;
  if (!message) {
    els.authStatus.classList.add('is-hidden');
    els.authStatus.textContent = '';
    return;
  }
  els.authStatus.textContent = message;
  els.authStatus.classList.toggle('is-error', Boolean(isError));
  els.authStatus.classList.remove('is-hidden');
}

function formatNumber(val) {
  return new Intl.NumberFormat('en-US').format(Math.max(0, Math.round(val || 0)));
}

function animateCounter(el, key, targetValue) {
  const startValue = state.animatedValues[key] || 0;
  const target = Math.max(0, Math.round(targetValue || 0));
  if (startValue === target) {
    el.textContent = formatNumber(target);
    return;
  }

  const durationMs = 460;
  const startTime = performance.now();

  function frame(now) {
    const progress = Math.min(1, (now - startTime) / durationMs);
    const eased = 1 - Math.pow(1 - progress, 3);
    const current = startValue + (target - startValue) * eased;
    el.textContent = formatNumber(current);
    if (progress < 1) {
      requestAnimationFrame(frame);
    } else {
      state.animatedValues[key] = target;
      el.textContent = formatNumber(target);
    }
  }

  requestAnimationFrame(frame);
}

function renderStatCards() {
  const meta = RANGE_META[state.range] || RANGE_META['7d'];
  animateCounter(els.statVisitorsVal, 'visitors', state.visitorsTotal);
  animateCounter(els.statDownloadsVal, 'downloads', state.downloadsTotal);
  els.statVisitorsCaption.textContent = meta.label;
  els.statDownloadsCaption.textContent = `Verified APK Requests • ${meta.label}`;
  els.cardVisitors.classList.toggle('is-selected', state.metric === 'visitors');
  els.cardDownloads.classList.toggle('is-selected', state.metric === 'downloads');
}

function renderChart({ animateLine = true } = {}) {
  const stageWidth = Math.max(300, Math.round(els.chartStage.clientWidth || 860));
  const stageHeight = Math.max(220, Math.round(els.chartStage.clientHeight || 300));
  els.chartSvg.setAttribute('viewBox', `0 0 ${stageWidth} ${stageHeight}`);

  const pad = { top: 20, right: 20, bottom: 34, left: 46 };
  const plotWidth = Math.max(120, stageWidth - pad.left - pad.right);
  const plotHeight = Math.max(100, stageHeight - pad.top - pad.bottom);
  const baselineY = pad.top + plotHeight;

  const series = state.series || [];
  const metricKey = state.metric === 'downloads' ? 'downloads' : 'visitors';
  const metricTitle = metricKey === 'downloads' ? 'Downloads Over Time' : 'Visitors Over Time';
  const rangeMeta = RANGE_META[state.range] || RANGE_META['7d'];

  els.chartHeading.textContent = metricTitle;
  els.chartSubheading.textContent =
    metricKey === 'downloads'
      ? `Verified APK download requests • ${rangeMeta.sublabel}`
      : `Deduplicated website visitors • ${rangeMeta.sublabel}`;

  const values = series.map((item) => Math.max(0, Number(item[metricKey]) || 0));
  const rawMax = values.length > 0 ? Math.max(...values) : 0;
  const hasAnyActivity = values.some((v) => v > 0);
  els.emptyPill.classList.toggle('is-hidden', hasAnyActivity);

  const { ticks, maxY } = computeYAxisTicks(rawMax, 4);

  // Render crisp Y-axis gridlines & labels
  const gridParts = [];
  for (const tickVal of ticks) {
    const ratio = maxY > 0 ? tickVal / maxY : 0;
    const y = baselineY - ratio * plotHeight;
    gridParts.push(
      `<line class="chart-grid-line" x1="${pad.left}" y1="${y.toFixed(1)}" x2="${(
        pad.left + plotWidth
      ).toFixed(1)}" y2="${y.toFixed(1)}"></line>`
    );
    gridParts.push(
      `<text class="chart-axis-text" x="${pad.left - 10}" y="${(y + 4).toFixed(
        1
      )}" text-anchor="end">${formatNumber(tickVal)}</text>`
    );
  }
  els.gridLayer.innerHTML = gridParts.join('');

  // Effective plot points (when no recorded series exists at all, show calm zero baseline)
  const plotSeries =
    series.length > 0
      ? series
      : [
          { label: rangeMeta.label, fullLabel: 'No recorded data', visitors: 0, downloads: 0 },
          { label: 'Now', fullLabel: 'No recorded data', visitors: 0, downloads: 0 }
        ];

  const coords = plotSeries.map((entry, idx) => {
    const val = Math.max(0, Number(entry[metricKey]) || 0);
    const xRatio = plotSeries.length === 1 ? 0.5 : idx / (plotSeries.length - 1);
    const x = pad.left + xRatio * plotWidth;
    const yRatio = maxY > 0 ? val / maxY : 0;
    const y = baselineY - yRatio * plotHeight;
    return {
      x,
      y,
      value: val,
      label: entry.label,
      fullLabel: entry.fullLabel || entry.label
    };
  });

  state.chartPoints = coords;

  const { linePath, areaPath } = buildMonotoneSplinePaths(coords, baselineY);
  els.areaPath.setAttribute('d', areaPath);
  els.linePath.setAttribute('d', linePath);

  if (animateLine && typeof els.linePath.getTotalLength === 'function') {
    els.linePath.classList.remove('is-animated');
    const totalLen = Math.ceil(els.linePath.getTotalLength() || 1200);
    els.linePath.style.setProperty('--path-length', String(totalLen));
    void els.linePath.getBoundingClientRect();
    els.linePath.classList.add('is-animated');
  }

  // Sparse crisp X-axis labels
  const labelCount = Math.min(plotSeries.length, stageWidth < 520 ? 4 : 7);
  const labelParts = [];
  if (plotSeries.length === 1) {
    labelParts.push(
      `<text class="chart-axis-text" x="${coords[0].x.toFixed(1)}" y="${(
        stageHeight - 8
      ).toFixed(1)}" text-anchor="middle">${coords[0].label}</text>`
    );
  } else {
    const usedIndices = new Set();
    for (let i = 0; i < labelCount; i++) {
      const idx = Math.round((i / Math.max(1, labelCount - 1)) * (plotSeries.length - 1));
      if (usedIndices.has(idx)) continue;
      usedIndices.add(idx);
      const pt = coords[idx];
      const anchor = idx === 0 ? 'start' : idx === plotSeries.length - 1 ? 'end' : 'middle';
      labelParts.push(
        `<text class="chart-axis-text" x="${pt.x.toFixed(1)}" y="${(
          stageHeight - 8
        ).toFixed(1)}" text-anchor="${anchor}">${pt.label}</text>`
      );
    }
  }
  els.labelsLayer.innerHTML = labelParts.join('');

  hideChartHover();
}

function showChartHoverAtClientX(clientX) {
  const pts = state.chartPoints;
  if (!pts || pts.length === 0) return;
  const rect = els.chartSvg.getBoundingClientRect();
  if (!rect.width) return;

  const relX = clientX - rect.left;
  let nearest = pts[0];
  let bestDist = Infinity;
  for (const pt of pts) {
    const dist = Math.abs(pt.x - relX);
    if (dist < bestDist) {
      bestDist = dist;
      nearest = pt;
    }
  }

  const stageHeight = els.chartStage.clientHeight || 300;
  const baselineY = stageHeight - 34;

  els.hoverCrosshair.setAttribute('x1', nearest.x.toFixed(1));
  els.hoverCrosshair.setAttribute('x2', nearest.x.toFixed(1));
  els.hoverCrosshair.setAttribute('y1', '18');
  els.hoverCrosshair.setAttribute('y2', baselineY.toFixed(1));

  els.hoverDotHalo.setAttribute('cx', nearest.x.toFixed(1));
  els.hoverDotHalo.setAttribute('cy', nearest.y.toFixed(1));
  els.hoverDot.setAttribute('cx', nearest.x.toFixed(1));
  els.hoverDot.setAttribute('cy', nearest.y.toFixed(1));
  els.hoverLayer.classList.remove('is-hidden');

  const metricWord = state.metric === 'downloads' ? 'Downloads' : 'Visitors';
  els.tooltipDate.textContent = nearest.fullLabel;
  els.tooltipValue.textContent = `${formatNumber(nearest.value)} ${metricWord}`;

  const clampedLeft = Math.max(76, Math.min(rect.width - 76, nearest.x));
  els.tooltip.style.left = `${clampedLeft.toFixed(1)}px`;
  els.tooltip.style.top = `${Math.max(46, nearest.y).toFixed(1)}px`;
  els.tooltip.classList.add('is-visible');
}

function hideChartHover() {
  els.hoverLayer.classList.add('is-hidden');
  els.tooltip.classList.remove('is-visible');
}

async function fetchDashboardData() {
  if (!state.firestore || state.loading) return;
  state.loading = true;
  els.refreshBtn.classList.add('is-loading');

  try {
    const now = new Date();
    const todayKey = toUtcDateKey(now);

    if (state.range === 'today') {
      const dailySnap = await getDoc(doc(state.firestore, 'site_analytics_daily', todayKey));
      const receiptsQuery = query(
        collection(state.firestore, 'site_analytics_receipts'),
        where('dateKey', '==', todayKey)
      );
      const receiptsSnap = await getDocs(receiptsQuery);
      const receipts = [];
      receiptsSnap.forEach((docSnap) => receipts.push(docSnap.data()));

      const dailyData = dailySnap.exists() ? dailySnap.data() : {};
      const series = buildTodaySeries(receipts, now);
      const receiptVisitors = receipts.filter((r) => r.type === 'visitor').length;
      const receiptDownloads = receipts.filter(
        (r) => r.type === 'download' && r.verifiedRequest === true
      ).length;

      state.visitorsTotal = dailySnap.exists()
        ? Math.max(0, Number(dailyData.visitors) || 0)
        : receiptVisitors;
      state.downloadsTotal = dailySnap.exists()
        ? Math.max(0, Number(dailyData.downloads) || 0)
        : receiptDownloads;
      state.series = series;
    } else if (state.range === '7d' || state.range === '30d') {
      const days = state.range === '7d' ? 7 : 30;
      const startKey = addUtcDays(todayKey, -(days - 1));
      const dailyQuery = query(
        collection(state.firestore, 'site_analytics_daily'),
        where('dateKey', '>=', startKey),
        orderBy('dateKey', 'asc')
      );
      const snap = await getDocs(dailyQuery);
      const dailyDocs = [];
      snap.forEach((docSnap) => dailyDocs.push(docSnap.data()));

      const series = buildTrailingDailySeries(dailyDocs, days, now);
      state.visitorsTotal = series.reduce((sum, item) => sum + item.visitors, 0);
      state.downloadsTotal = series.reduce((sum, item) => sum + item.downloads, 0);
      state.series = series;
    } else {
      const [summarySnap, dailySnap] = await Promise.all([
        getDoc(doc(state.firestore, 'site_analytics_summary', 'global')),
        getDocs(query(collection(state.firestore, 'site_analytics_daily'), orderBy('dateKey', 'asc')))
      ]);

      const dailyDocs = [];
      dailySnap.forEach((docSnap) => dailyDocs.push(docSnap.data()));
      const series = buildAllTimeDailySeries(dailyDocs, now);

      if (summarySnap.exists()) {
        const s = summarySnap.data();
        state.visitorsTotal = Math.max(0, Number(s.totalVisitors) || 0);
        state.downloadsTotal = Math.max(0, Number(s.totalDownloads) || 0);
      } else {
        state.visitorsTotal = series.reduce((sum, item) => sum + item.visitors, 0);
        state.downloadsTotal = series.reduce((sum, item) => sum + item.downloads, 0);
      }
      state.series = series;
    }

    const syncedTime = new Date().toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    els.lastSyncedText.textContent = `Updated ${syncedTime}`;
    renderStatCards();
    renderChart({ animateLine: true });
  } catch (err) {
    els.lastSyncedText.textContent = 'Sync unavailable';
    console.warn('Analytics load warning:', err?.message || err);
  } finally {
    state.loading = false;
    els.refreshBtn.classList.remove('is-loading');
  }
}

function setActiveRange(nextRange) {
  if (!RANGE_META[nextRange] || state.range === nextRange) return;
  state.range = nextRange;
  els.rangeBtns.forEach((btn) => {
    const active = btn.dataset.range === nextRange;
    btn.classList.toggle('is-active', active);
    btn.setAttribute('aria-selected', String(active));
  });
  fetchDashboardData();
}

function setActiveMetric(nextMetric) {
  const normalized = nextMetric === 'downloads' ? 'downloads' : 'visitors';
  if (state.metric === normalized) return;
  state.metric = normalized;
  els.metricBtns.forEach((btn) => {
    const active = btn.dataset.metric === normalized;
    btn.classList.toggle('is-active', active);
    btn.setAttribute('aria-selected', String(active));
  });
  renderStatCards();
  renderChart({ animateLine: true });
}

function mapFirebaseAuthError(error) {
  const code = error?.code || '';
  if (code === 'auth/unauthorized-domain') {
    return 'Add this domain under Firebase Console -> Authentication -> Settings -> Authorized domains, or sign in with email & password.';
  }
  if (code === 'auth/popup-closed-by-user') {
    return 'Sign-in window closed before completing authentication.';
  }
  if (code === 'auth/invalid-credential' || code === 'auth/wrong-password' || code === 'auth/user-not-found') {
    return 'Invalid owner email or password.';
  }
  if (code === 'auth/too-many-requests') {
    return 'Too many attempts. Please wait briefly and try again.';
  }
  return error?.message || 'Unable to authenticate with Firebase.';
}

function bindDashboardUi() {
  els.rangeBtns.forEach((btn) => {
    btn.addEventListener('click', () => setActiveRange(btn.dataset.range));
  });
  els.metricBtns.forEach((btn) => {
    btn.addEventListener('click', () => setActiveMetric(btn.dataset.metric));
  });

  els.cardVisitors.addEventListener('click', () => setActiveMetric('visitors'));
  els.cardDownloads.addEventListener('click', () => setActiveMetric('downloads'));
  els.cardVisitors.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      setActiveMetric('visitors');
    }
  });
  els.cardDownloads.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      setActiveMetric('downloads');
    }
  });

  els.refreshBtn.addEventListener('click', () => fetchDashboardData());

  els.chartStage.addEventListener('pointermove', (e) => showChartHoverAtClientX(e.clientX));
  els.chartStage.addEventListener('pointerdown', (e) => showChartHoverAtClientX(e.clientX));
  els.chartStage.addEventListener('pointerleave', () => hideChartHover());

  if (typeof ResizeObserver !== 'undefined') {
    let resizeRaf = 0;
    const ro = new ResizeObserver(() => {
      cancelAnimationFrame(resizeRaf);
      resizeRaf = requestAnimationFrame(() => renderChart({ animateLine: false }));
    });
    ro.observe(els.chartStage);
  }
}

function initFirebaseSession() {
  const cfg = readEffectiveFirebaseConfig();
  if (!cfg.apiKey) {
    els.googleBtn.disabled = true;
    els.emailBtn.disabled = true;
    els.configDrawer.classList.remove('is-hidden');
    els.configDrawer.open = true;
    showAuthStatus(
      'Enter the Firebase Web API key from Project Settings -> Your apps (Web) once to connect.',
      false
    );
    return;
  }

  els.googleBtn.disabled = false;
  els.emailBtn.disabled = false;
  els.configDrawer.classList.remove('is-hidden');
  els.cfgApiKey.value = cfg.apiKey || '';
  els.cfgAppId.value = cfg.appId || '';

  const app = getApps().length > 0 ? getApps()[0] : initializeApp(cfg);
  state.firebaseAuth = getAuth(app);
  state.firestore = getFirestore(app);

  onAuthStateChanged(state.firebaseAuth, (user) => {
    if (!user) {
      els.dashboardView.classList.add('is-hidden');
      els.authGate.classList.remove('is-hidden');
      els.restrictedSignoutBtn.classList.add('is-hidden');
      return;
    }

    const email = (user.email || '').toLowerCase();
    const isAuthorized = email === OWNER_EMAIL && user.emailVerified === true;
    if (!isAuthorized) {
      els.dashboardView.classList.add('is-hidden');
      els.authGate.classList.remove('is-hidden');
      els.restrictedSignoutBtn.classList.remove('is-hidden');
      const reason =
        email !== OWNER_EMAIL
          ? 'Access restricted: this dashboard is private to the LofiQ Music owner account.'
          : 'Please verify your owner email address before viewing analytics.';
      showAuthStatus(reason, true);
      return;
    }

    showAuthStatus('', false);
    els.restrictedSignoutBtn.classList.add('is-hidden');
    els.ownerIdentity.textContent = user.email;
    els.authGate.classList.add('is-hidden');
    els.dashboardView.classList.remove('is-hidden');
    fetchDashboardData();
  });
}

function bindAuthControls() {
  els.googleBtn.addEventListener('click', async () => {
    if (!state.firebaseAuth) return;
    showAuthStatus('', false);
    try {
      const provider = new GoogleAuthProvider();
      provider.setCustomParameters({ prompt: 'select_account' });
      await signInWithPopup(state.firebaseAuth, provider);
    } catch (err) {
      showAuthStatus(mapFirebaseAuthError(err), true);
    }
  });

  els.emailForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (!state.firebaseAuth) return;
    showAuthStatus('', false);
    const email = (els.emailInput.value || '').trim();
    const password = els.passwordInput.value || '';
    try {
      await signInWithEmailAndPassword(state.firebaseAuth, email, password);
    } catch (err) {
      showAuthStatus(mapFirebaseAuthError(err), true);
    }
  });

  const handleSignOut = async () => {
    if (!state.firebaseAuth) return;
    await signOut(state.firebaseAuth);
  };
  els.signoutBtn.addEventListener('click', handleSignOut);
  els.restrictedSignoutBtn.addEventListener('click', handleSignOut);

  els.saveCfgBtn.addEventListener('click', () => {
    const apiKey = (els.cfgApiKey.value || '').trim();
    const appId = (els.cfgAppId.value || '').trim();
    if (!apiKey) {
      showAuthStatus('Please enter a valid Firebase Web API key.', true);
      return;
    }
    try {
      localStorage.setItem(LOCAL_CONFIG_STORAGE_KEY, JSON.stringify({ apiKey, appId }));
      window.location.reload();
    } catch {
      showAuthStatus('Could not save config in browser storage.', true);
    }
  });
}

// Expose read-only layout verification hook cleanly on window for local test harnesses
window.__LOFIQ_ANALYTICS_RENDER__ = (payload) => {
  if (!payload || typeof payload !== 'object') return;
  state.range = RANGE_META[payload.range] ? payload.range : state.range;
  state.metric = payload.metric === 'downloads' ? 'downloads' : state.metric;
  state.visitorsTotal = Math.max(0, Number(payload.visitorsTotal) || 0);
  state.downloadsTotal = Math.max(0, Number(payload.downloadsTotal) || 0);
  state.series = Array.isArray(payload.series) ? payload.series : [];
  els.authGate.classList.add('is-hidden');
  els.dashboardView.classList.remove('is-hidden');
  els.ownerIdentity.textContent = payload.ownerEmail || OWNER_EMAIL;
  els.lastSyncedText.textContent = payload.syncedLabel || 'Verified local render';
  renderStatCards();
  renderChart({ animateLine: true });
};

bindDashboardUi();
bindAuthControls();
initFirebaseSession();
