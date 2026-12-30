/**
 * LOFIQ — Multi-Platform Commercial Experience & Metadata Hydration Engine
 * Supports Android, Windows Desktop, and Smart TV pages.
 */

document.addEventListener('DOMContentLoaded', async () => {
  /* =========================================================================
     1. Unified Dynamic Version & Metadata Loading (from /version.json)
     ========================================================================= */
  let versionManifest = null;
  let activeAndroidVersionCode = 0;

  try {
    const res = await fetch('/version.json');
    if (res.ok) {
      versionManifest = await res.json();
      const data = versionManifest;

      // Extract Android Metadata
      const androidVersion = data.android?.versionName || data.versionName || '1.1.9';
      const androidCode = data.android?.versionCode || data.versionCode || 73;
      activeAndroidVersionCode = parseInt(androidCode, 10) || 0;
      const androidSize = data.android?.apkSize || data.apkSize || '21.9 MB';
      const androidDate = data.android?.releaseDate || data.releaseDate || '2026-11-25';
      const androidApkUrl = data.android?.apkUrl || data.apkUrl || '/downloads/LofiQ.apk';
      const androidChecksum = data.android?.checksum || data.checksum || 'a98aa646e17eddd45685acf7ebe4b46f463cc833a73a703d2c0414f96dcb4a1b';

      // Update Android DOM Elements
      document.querySelectorAll('.dynamic-version').forEach(el => el.textContent = `v${androidVersion}`);
      document.querySelectorAll('.dynamic-version-raw').forEach(el => el.textContent = androidVersion);
      document.querySelectorAll('.dynamic-build-code').forEach(el => el.textContent = `Build ${androidCode}`);
      document.querySelectorAll('.dynamic-date').forEach(el => el.textContent = androidDate);
      document.querySelectorAll('.dynamic-size').forEach(el => el.textContent = androidSize);

      // Update Android Download Buttons
      document.querySelectorAll('.dynamic-download-btn').forEach(btn => {
        btn.setAttribute('href', androidApkUrl);
        btn.setAttribute('download', `LofiQ-v${androidVersion}.apk`);
      });

      // Update Android Checksum Elements
      const csEl = document.getElementById('dynamic-checksum');
      if (csEl) csEl.textContent = androidChecksum;
      document.querySelectorAll('.dynamic-checksum-text').forEach(el => el.textContent = androidChecksum);

      // Extract & Update Dedicated Smart TV Metadata
      if (data.tv) {
        const tv = data.tv;
        const tvVer = tv.versionName || '1.0.0';
        const tvCode = tv.versionCode || 100;
        const tvSize = tv.apkSize || androidSize;
        const tvDate = tv.releaseDate || androidDate;
        const tvApkUrl = tv.apkUrl || '/downloads/LofiQ-TV.apk';
        const tvChecksum = tv.checksum || '';

        document.querySelectorAll('.dynamic-tv-version').forEach(el => el.textContent = `v${tvVer}`);
        document.querySelectorAll('.dynamic-tv-build').forEach(el => el.textContent = `Build ${tvCode}`);
        document.querySelectorAll('.dynamic-tv-size').forEach(el => el.textContent = tvSize);
        document.querySelectorAll('.dynamic-tv-date').forEach(el => el.textContent = tvDate);
        document.querySelectorAll('.dynamic-tv-download-btn').forEach(btn => {
          btn.setAttribute('href', tvApkUrl);
          btn.setAttribute('download', `LofiQ-TV-v${tvVer}.apk`);
        });
        document.querySelectorAll('.dynamic-tv-checksum').forEach(el => el.textContent = tvChecksum);
      }

      // Extract & Update Windows Metadata
      if (data.windows) {
        const win = data.windows;
        const winVer = win.versionName || '1.0.5';
        const winCode = win.versionCode || 68;
        const winInstallerSize = win.installerSize || '16.8 MB';
        const winPortableSize = win.portableSize || '19.8 MB';
        const winInstallerUrl = win.installerUrl || '/downloads/LofiQ-Windows-Setup.exe';
        const winPortableUrl = win.portableUrl || '/downloads/LofiQ-Windows-Portable.zip';
        const winChecksumUrl = win.checksumUrl || '/downloads/SHA256SUMS.txt';
        const winInstallerCs = win.installerChecksum || '77c20ddb0765d04e56bb0009ac3fbbc355b52356314b75ee60ab7f9f61e60ae9';
        const winPortableCs = win.portableChecksum || '85203b20e50d6e255480cef0f4b8f31a5eec2956db7c08ea03ba25f6e7198c34';

        document.querySelectorAll('.dynamic-windows-version').forEach(el => el.textContent = `v${winVer}`);
        document.querySelectorAll('.dynamic-windows-build').forEach(el => el.textContent = `Build ${winCode}`);
        document.querySelectorAll('.dynamic-win-installer-size').forEach(el => el.textContent = winInstallerSize);
        document.querySelectorAll('.dynamic-win-portable-size').forEach(el => el.textContent = winPortableSize);

        const winInstallerBtn = document.getElementById('win-installer-btn');
        if (winInstallerBtn && winInstallerUrl) {
          winInstallerBtn.setAttribute('href', winInstallerUrl);
          winInstallerBtn.setAttribute('download', `LofiQ-v${winVer}-Windows-Setup.exe`);
        }

        const winPortableBtn = document.getElementById('win-portable-btn');
        if (winPortableBtn && winPortableUrl) {
          winPortableBtn.setAttribute('href', winPortableUrl);
          winPortableBtn.setAttribute('download', `LofiQ-v${winVer}-Windows-Portable.zip`);
        }

        const winChecksumLink = document.getElementById('win-checksum-link');
        if (winChecksumLink && winChecksumUrl) {
          winChecksumLink.setAttribute('href', winChecksumUrl);
        }

        const winInstallerCsEl = document.getElementById('win-installer-checksum');
        if (winInstallerCsEl) winInstallerCsEl.textContent = winInstallerCs;

        const winPortableCsEl = document.getElementById('win-portable-checksum');
        if (winPortableCsEl) winPortableCsEl.textContent = winPortableCs;
      }

      // Initial Changelog Rendering
      renderChangelog('android');
    }
  } catch (err) {
    console.warn('Could not load dynamic version.json metadata:', err);
  }

  function renderChangelog(platform) {
    if (!versionManifest) return;
    const list = document.getElementById('changelog-items');
    if (!list) return;

    let notes = [];
    if (platform === 'windows' && versionManifest.windows?.releaseNotes) {
      notes = versionManifest.windows.releaseNotes;
    } else if (platform === 'tv' && versionManifest.tv?.releaseNotes) {
      notes = versionManifest.tv.releaseNotes;
    } else {
      notes = versionManifest.android?.releaseNotes || versionManifest.releaseNotes || [];
    }

    list.innerHTML = '';
    notes.forEach(note => {
      const li = document.createElement('li');
      li.innerHTML = `<span class="bullet">&#10022;</span> ${note}`;
      list.appendChild(li);
    });
  }

  /* =========================================================================
     2. Multi-Platform 3-Way Selector (Android / Windows / Smart TV)
     ========================================================================= */
  const tabAndroid = document.getElementById('tab-btn-android');
  const tabWindows = document.getElementById('tab-btn-windows');
  const tabTv = document.getElementById('tab-btn-tv');

  const deckAndroid = document.getElementById('platform-deck-android');
  const deckWindows = document.getElementById('platform-deck-windows');
  const deckTv = document.getElementById('platform-deck-tv');

  const clTabAndroid = document.getElementById('cl-tab-android');
  const clTabWindows = document.getElementById('cl-tab-windows');
  const clTabTv = document.getElementById('cl-tab-tv');

  function setChangelogTab(platform) {
    clTabAndroid?.classList.toggle('active', platform === 'android');
    clTabWindows?.classList.toggle('active', platform === 'windows');
    clTabTv?.classList.toggle('active', platform === 'tv');
    renderChangelog(platform);
  }

  function switchPlatform(platform) {
    // Reset all tabs
    [tabAndroid, tabWindows, tabTv].forEach(tab => {
      if (!tab) return;
      tab.classList.remove('active');
      tab.setAttribute('aria-selected', 'false');
    });

    // Reset all decks
    [deckAndroid, deckWindows, deckTv].forEach(deck => {
      if (!deck) return;
      deck.classList.remove('is-active');
    });

    if (platform === 'windows') {
      tabWindows?.classList.add('active');
      tabWindows?.setAttribute('aria-selected', 'true');
      deckWindows?.classList.add('is-active');
      setChangelogTab('windows');
    } else if (platform === 'tv') {
      tabTv?.classList.add('active');
      tabTv?.setAttribute('aria-selected', 'true');
      deckTv?.classList.add('is-active');
      setChangelogTab('tv');
    } else {
      // Default to android
      tabAndroid?.classList.add('active');
      tabAndroid?.setAttribute('aria-selected', 'true');
      deckAndroid?.classList.add('is-active');
      setChangelogTab('android');
    }
  }

  tabAndroid?.addEventListener('click', () => switchPlatform('android'));
  tabWindows?.addEventListener('click', () => switchPlatform('windows'));
  tabTv?.addEventListener('click', () => switchPlatform('tv'));

  clTabAndroid?.addEventListener('click', () => setChangelogTab('android'));
  clTabWindows?.addEventListener('click', () => setChangelogTab('windows'));
  clTabTv?.addEventListener('click', () => setChangelogTab('tv'));

  // Hero Jump buttons
  document.getElementById('hero-jump-android')?.addEventListener('click', (e) => {
    e.preventDefault();
    switchPlatform('android');
    document.getElementById('platforms')?.scrollIntoView({ behavior: 'smooth' });
  });

  document.getElementById('hero-jump-windows')?.addEventListener('click', (e) => {
    e.preventDefault();
    switchPlatform('windows');
    document.getElementById('platforms')?.scrollIntoView({ behavior: 'smooth' });
  });

  document.getElementById('hero-jump-tv')?.addEventListener('click', (e) => {
    e.preventDefault();
    switchPlatform('tv');
    document.getElementById('platforms')?.scrollIntoView({ behavior: 'smooth' });
  });

  // Footer link hooks
  document.getElementById('footer-android-link')?.addEventListener('click', () => switchPlatform('android'));
  document.getElementById('footer-win-link')?.addEventListener('click', () => switchPlatform('windows'));
  document.getElementById('footer-tv-link')?.addEventListener('click', () => switchPlatform('tv'));

  // Hash-based automatic tab activation on page load
  const currentHash = window.location.hash.toLowerCase();
  if (currentHash === '#windows' || currentHash === '#desktop') {
    switchPlatform('windows');
  } else if (currentHash === '#tv' || currentHash === '#television') {
    switchPlatform('tv');
  } else if (currentHash === '#android') {
    switchPlatform('android');
  } else {
    // Intelligent platform check
    const isWindowsClient = navigator.userAgent.includes('Windows') || (navigator.platform && navigator.platform.includes('Win'));
    const isSmartTvClient = /Android TV|SmartTV|GoogleTV|HbbTV|NetCast|POV_TV/i.test(navigator.userAgent);
    
    if (isSmartTvClient) {
      switchPlatform('tv');
    } else if (isWindowsClient && deckWindows) {
      switchPlatform('windows');
    } else {
      switchPlatform('android');
    }
  }

  /* =========================================================================
     3. Mobile Navigation Drawer Toggle
     ========================================================================= */
  const mobileMenuBtn = document.getElementById('mobile-menu-btn');
  const mobileNavDrawer = document.getElementById('mobile-nav-drawer');
  const drawerBackdrop = document.getElementById('drawer-backdrop');
  const drawerCloseBtn = document.getElementById('drawer-close-btn');

  function openDrawer() {
    mobileNavDrawer?.classList.add('is-open');
    drawerBackdrop?.classList.add('is-open');
    document.body.style.overflow = 'hidden';
  }

  function closeDrawer() {
    mobileNavDrawer?.classList.remove('is-open');
    drawerBackdrop?.classList.remove('is-open');
    document.body.style.overflow = '';
  }

  mobileMenuBtn?.addEventListener('click', openDrawer);
  drawerCloseBtn?.addEventListener('click', closeDrawer);
  drawerBackdrop?.addEventListener('click', closeDrawer);

  document.querySelectorAll('.drawer-nav-link').forEach(link => {
    link.addEventListener('click', closeDrawer);
  });

  /* =========================================================================
     4. Interactive Liquid Glass Audio Player Mockup
     ========================================================================= */
  const playBtn = document.getElementById('ctrl-play');
  const playIcon = document.getElementById('play-icon');
  const visualizer = document.getElementById('visualizer');
  const progressBar = document.getElementById('progress-bar');
  const progressHandle = document.getElementById('progress-handle');
  const seekbar = document.getElementById('seekbar');
  const timeCurrent = document.getElementById('time-current');
  const timeTotal = document.getElementById('time-total');
  const outputPill = document.getElementById('audio-output-pill');
  const outputText = document.getElementById('output-text');

  let isPlaying = true;
  let currentSeconds = 102; // 01:42
  const totalSeconds = 268;   // 04:28
  let playbackInterval = null;

  function formatTime(sec) {
    const m = Math.floor(sec / 60);
    const s = Math.floor(sec % 60);
    return `${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}`;
  }

  function updateProgress() {
    const pct = (currentSeconds / totalSeconds) * 100;
    if (progressBar) progressBar.style.width = `${pct}%`;
    if (progressHandle) progressHandle.style.left = `${pct}%`;
    if (timeCurrent) timeCurrent.textContent = formatTime(currentSeconds);
  }

  function startPlaybackTimer() {
    if (playbackInterval) clearInterval(playbackInterval);
    playbackInterval = setInterval(() => {
      if (isPlaying) {
        currentSeconds++;
        if (currentSeconds >= totalSeconds) currentSeconds = 0;
        updateProgress();
      }
    }, 1000);
  }

  if (playBtn) {
    playBtn.addEventListener('click', () => {
      isPlaying = !isPlaying;
      if (isPlaying) {
        if (playIcon) playIcon.innerHTML = '<path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/>';
        visualizer?.classList.remove('visualizer-paused');
        startPlaybackTimer();
      } else {
        if (playIcon) playIcon.innerHTML = '<path d="M8 5v14l11-7z"/>';
        visualizer?.classList.add('visualizer-paused');
        clearInterval(playbackInterval);
      }
    });

    if (playIcon) playIcon.innerHTML = '<path d="M6 19h4V5H6v14zm8-14v14h4V5h-4z"/>';
    startPlaybackTimer();
  }

  if (seekbar) {
    seekbar.addEventListener('click', (e) => {
      const rect = seekbar.getBoundingClientRect();
      const clickX = e.clientX - rect.left;
      const pct = Math.max(0, Math.min(1, clickX / rect.width));
      currentSeconds = Math.floor(pct * totalSeconds);
      updateProgress();
    });
  }

  const tracks = [
    { title: 'Kesariya (From "Brahmastra")', artist: 'Arijit Singh, Pritam', duration: 268 },
    { title: 'Chaleya (From "Jawan")', artist: 'Anirudh Ravichander, Shilpa Rao', duration: 200 },
    { title: 'Illuminati (From "Aavesham")', artist: 'Sushin Shyam, Dabzee', duration: 193 },
    { title: 'Starboy (Lossless Studio Master)', artist: 'The Weeknd, Daft Punk', duration: 230 }
  ];
  let currentTrackIdx = 0;

  function switchTrack(idx) {
    currentTrackIdx = (idx + tracks.length) % tracks.length;
    const track = tracks[currentTrackIdx];
    const trackTitleEl = document.getElementById('track-title');
    const trackArtistEl = document.querySelector('.track-artist');
    if (trackTitleEl) trackTitleEl.textContent = track.title;
    if (trackArtistEl) trackArtistEl.textContent = track.artist;
    currentSeconds = 0;
    if (timeTotal) timeTotal.textContent = formatTime(track.duration);
    updateProgress();
  }

  document.getElementById('ctrl-next')?.addEventListener('click', () => switchTrack(currentTrackIdx + 1));
  document.getElementById('ctrl-prev')?.addEventListener('click', () => switchTrack(currentTrackIdx - 1));

  // Cycle Audio Output Route
  const outputRoutes = [
    'Output: Studio Device (320kbps)',
    'Output: Bluetooth LDAC (990kbps)',
    'Output: Wired Hi-Res DAC (Lossless)',
    'Output: Car Audio (Android Auto)'
  ];
  let currentRouteIdx = 0;

  if (outputPill) {
    outputPill.addEventListener('click', () => {
      currentRouteIdx = (currentRouteIdx + 1) % outputRoutes.length;
      if (outputText) {
        outputText.textContent = outputRoutes[currentRouteIdx];
        outputPill.style.transform = 'scale(0.96)';
        setTimeout(() => outputPill.style.transform = 'scale(1)', 150);
      }
    });
  }

  /* =========================================================================
     5. Interactive TV Remote Control Simulation
     ========================================================================= */
  const tvCards = document.querySelectorAll('.tv-card-preview');
  let currentTvCardIdx = 0;

  function updateTvFocus(index) {
    if (!tvCards || tvCards.length === 0) return;
    currentTvCardIdx = (index + tvCards.length) % tvCards.length;
    tvCards.forEach((card, idx) => {
      if (idx === currentTvCardIdx) {
        card.classList.add('is-focused');
      } else {
        card.classList.remove('is-focused');
      }
    });
  }

  document.getElementById('remote-left')?.addEventListener('click', () => updateTvFocus(currentTvCardIdx - 1));
  document.getElementById('remote-right')?.addEventListener('click', () => updateTvFocus(currentTvCardIdx + 1));
  document.getElementById('remote-up')?.addEventListener('click', () => updateTvFocus(currentTvCardIdx - 1));
  document.getElementById('remote-down')?.addEventListener('click', () => updateTvFocus(currentTvCardIdx + 1));
  
  document.getElementById('remote-ok')?.addEventListener('click', () => {
    const activeCard = tvCards[currentTvCardIdx];
    if (activeCard) {
      activeCard.style.boxShadow = '0 0 35px #ffffff, inset 0 0 20px rgba(255,255,255,0.8)';
      setTimeout(() => {
        activeCard.style.boxShadow = '';
      }, 300);
    }
  });

  /* =========================================================================
     6. TV Priority Notification Form Handler
     ========================================================================= */
  const tvNotifyForms = document.querySelectorAll('.notify-form');
  tvNotifyForms.forEach(form => {
    form.addEventListener('submit', (e) => {
      e.preventDefault();
      const input = form.querySelector('.notify-input');
      const msg = form.parentElement.querySelector('.notify-success-msg');
      if (input && input.value) {
        try {
          localStorage.setItem('lofiq_tv_notify_email', input.value.trim());
        } catch (_) {}
        input.value = '';
        if (msg) {
          msg.style.display = 'block';
          msg.textContent = '✓ You are on the priority waitlist! We will notify you the moment the Smart TV build goes live.';
        }
      }
    });
  });

  /* =========================================================================
     7. 1-Click Checksum Copy Helper
     ========================================================================= */
  document.querySelectorAll('.copy-btn').forEach(btn => {
    btn.addEventListener('click', async () => {
      const targetId = btn.getAttribute('data-copy-target');
      const targetEl = document.getElementById(targetId);
      const textToCopy = targetEl ? targetEl.textContent.trim() : btn.getAttribute('data-copy-text');

      if (textToCopy) {
        try {
          await navigator.clipboard.writeText(textToCopy);
          const origText = btn.innerHTML;
          btn.classList.add('copied');
          btn.innerHTML = '<span>✓ Copied!</span>';
          setTimeout(() => {
            btn.classList.remove('copied');
            btn.innerHTML = origText;
          }, 2000);
        } catch (e) {
          console.warn('Clipboard write error:', e);
        }
      }
    });
  });

  /* =========================================================================
     8. Mobile Sticky Floating Bottom Bar Scroll Detection
     ========================================================================= */
  const mobileDock = document.getElementById('mobile-dock');
  const heroSection = document.getElementById('hero');

  if (mobileDock && heroSection) {
    window.addEventListener('scroll', () => {
      const heroBottom = heroSection.getBoundingClientRect().bottom;
      if (heroBottom < 100) {
        mobileDock.classList.add('is-visible');
      } else {
        mobileDock.classList.remove('is-visible');
      }
    }, { passive: true });
  }

  /* =========================================================================
     9. Desktop 3D Tilt / Liquid Specular Light Reflection
     ========================================================================= */
  const cards = document.querySelectorAll('.feature-card, .phone-mockup, .desktop-monitor-mockup, .tv-frame, .download-container');
  
  if (window.matchMedia('(min-width: 1024px)').matches) {
    cards.forEach(card => {
      card.addEventListener('mousemove', (e) => {
        const rect = card.getBoundingClientRect();
        const x = e.clientX - rect.left;
        const y = e.clientY - rect.top;
        
        const centerX = rect.width / 2;
        const centerY = rect.height / 2;
        
        const rotateX = ((y - centerY) / centerY) * -2.5;
        const rotateY = ((x - centerX) / centerX) * 2.5;
        
        card.style.transform = `perspective(1000px) rotateX(${rotateX}deg) rotateY(${rotateY}deg) translateY(-3px)`;
      });

      card.addEventListener('mouseleave', () => {
        card.style.transform = '';
      });
    });
  }

  /* =========================================================================
     10. Privacy-Safe Visitor & Verified APK Download Telemetry
     ========================================================================= */
  const OFFICIAL_HOSTS = new Set(['www.lofiq.in', 'lofiq.in', 'mybackuplofiq.netlify.app']);
  const TELEMETRY_ENDPOINT = 'https://www.lofiq.in/api/track';
  const FIRESTORE_COMMIT_ENDPOINT =
    'https://firestore.googleapis.com/v1/projects/sargamify-4e87c/databases/(default)/documents:commit';

  const currentHost = (window.location.hostname || '').toLowerCase();
  const currentPath = (window.location.pathname || '').toLowerCase();
  const isTelemetryEligible =
    OFFICIAL_HOSTS.has(currentHost) &&
    !currentPath.startsWith('/analytics') &&
    document.visibilityState !== 'prerender' &&
    navigator.webdriver !== true &&
    !/(bot|crawler|spider|slurp|headlesschrome|lighthouse|pagespeed|curl|wget|node-fetch|undici)/i.test(
      navigator.userAgent || ''
    );

  function getTodayUtcKey() {
    return new Date().toISOString().slice(0, 10);
  }

  function getOrCreateAnonToken() {
    const storageKey = 'lofiq_anon_visitor_token_v1';
    try {
      const existing = localStorage.getItem(storageKey);
      if (existing && /^[a-f0-9-]{16,64}$/i.test(existing)) return existing;
      const bytes = new Uint8Array(16);
      crypto.getRandomValues(bytes);
      const token = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
      localStorage.setItem(storageKey, token);
      return token;
    } catch {
      return '';
    }
  }

  async function sha256Hex(input) {
    if (window.crypto?.subtle?.digest) {
      const encoded = new TextEncoder().encode(input);
      const digest = await crypto.subtle.digest('SHA-256', encoded);
      return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0'))
        .join('')
        .slice(0, 40);
    }
    let h = 2166136261;
    for (let i = 0; i < input.length; i++) {
      h ^= input.charCodeAt(i);
      h = Math.imul(h, 16777619);
    }
    return ('00000000' + (h >>> 0).toString(16)).repeat(4).slice(0, 32);
  }

  async function commitDirectFirestoreBackup({ type, host, dateKey, clientToken, versionCode, verifiedRequest }) {
    const dedupKey = await sha256Hex(`${dateKey}|${clientToken || host}|${navigator.userAgent || ''}`);
    const receiptId = `${dateKey}_${type === 'download' ? 'dl_' : 'vis_'}${dedupKey}`;
    const dbBase = 'projects/sargamify-4e87c/databases/(default)/documents';
    const timestampMs = Date.now();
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

    await fetch(FIRESTORE_COMMIT_ENDPOINT, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      keepalive: true,
      body: JSON.stringify({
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
            updateMask: { fieldPaths: ['dateKey', 'lastReceiptId', 'updatedAtMs'] },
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
            updateMask: { fieldPaths: ['lastReceiptId', 'updatedAtMs'] },
            updateTransforms: [
              { fieldPath: 'totalVisitors', increment: { integerValue: visitorDelta } },
              { fieldPath: 'totalDownloads', increment: { integerValue: downloadDelta } }
            ]
          }
        ]
      })
    });
  }

  async function sendAnalyticsEvent(payload) {
    if (!isTelemetryEligible) return;
    const dateKey = getTodayUtcKey();
    const clientToken = getOrCreateAnonToken();
    const eventBody = {
      type: payload.type,
      host: currentHost,
      clientToken,
      versionCode: payload.versionCode || activeAndroidVersionCode || 0,
      verifiedRequest: Boolean(payload.verifiedRequest),
      clickOnly: false
    };

    const endpoint = currentHost === 'www.lofiq.in' ? '/api/track' : TELEMETRY_ENDPOINT;
    try {
      const res = await fetch(endpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        keepalive: true,
        body: JSON.stringify(eventBody)
      });
      if (res.ok) return;
    } catch {
      // Primary collector unreachable; fall back cleanly to direct idempotent Firestore write
    }

    try {
      await commitDirectFirestoreBackup({
        ...eventBody,
        dateKey
      });
    } catch {
      // Telemetry failures must never disrupt user browsing or downloads
    }
  }

  async function verifyActualApkHttpRequest(resolvedUrl) {
    const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
    const timeoutId = controller ? setTimeout(() => controller.abort(), 8000) : null;
    try {
      const res = await fetch(resolvedUrl.toString(), {
        method: 'GET',
        headers: { Range: 'bytes=0-3' },
        cache: 'no-store',
        signal: controller ? controller.signal : undefined
      });
      if (!(res.status === 200 || res.status === 206) || !res.body) {
        return false;
      }
      const reader = res.body.getReader();
      const { value } = await reader.read();
      if (controller) {
        try {
          controller.abort();
        } catch {
          // Ignore expected abort error after inspecting magic bytes
        }
      }
      return Boolean(
        value &&
        value.length >= 4 &&
        value[0] === 0x50 &&
        value[1] === 0x4b &&
        value[2] === 0x03 &&
        value[3] === 0x04
      );
    } catch {
      return false;
    } finally {
      if (timeoutId) clearTimeout(timeoutId);
    }
  }

  if (isTelemetryEligible) {
    const dateKey = getTodayUtcKey();
    const visitMarkerKey = `lofiq_vis_${dateKey}`;
    try {
      if (!localStorage.getItem(visitMarkerKey)) {
        localStorage.setItem(visitMarkerKey, '1');
        sendAnalyticsEvent({ type: 'visitor', verifiedRequest: true });
      }
    } catch {
      sendAnalyticsEvent({ type: 'visitor', verifiedRequest: true });
    }

    let downloadVerificationInFlight = false;
    document.addEventListener('click', async (event) => {
      const anchor = event.target?.closest?.('a[href]');
      if (!anchor) return;

      let resolvedUrl;
      try {
        resolvedUrl = new URL(anchor.getAttribute('href'), window.location.origin);
      } catch {
        return;
      }

      const targetHost = resolvedUrl.hostname.toLowerCase();
      const isOfficialApkTarget =
        (targetHost === currentHost || OFFICIAL_HOSTS.has(targetHost)) &&
        resolvedUrl.pathname.toLowerCase().endsWith('/lofiq.apk');
      if (!isOfficialApkTarget) return;

      const todayKey = getTodayUtcKey();
      const dlMarkerKey = `lofiq_dl_${todayKey}`;
      try {
        if (localStorage.getItem(dlMarkerKey)) return;
      } catch {
        // Proceed cleanly to server-side deduplication
      }
      if (downloadVerificationInFlight) return;

      downloadVerificationInFlight = true;
      try {
        // Confirm an actual HTTP 200/206 APK response before counting a download
        const verified = await verifyActualApkHttpRequest(resolvedUrl);
        if (!verified) return;
        try {
          localStorage.setItem(dlMarkerKey, '1');
        } catch {
          // Ignore storage quota errors
        }
        await sendAnalyticsEvent({
          type: 'download',
          verifiedRequest: true,
          versionCode: activeAndroidVersionCode
        });
      } finally {
        downloadVerificationInFlight = false;
      }
    });
  }
});
