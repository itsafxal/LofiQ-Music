# LofiQ Network Connectivity, Offline Playback & Automatic Recovery Protocol

## Architecture Summary

1. **Centralized Connectivity State (`NetworkQualityMonitor` & `ConnectivityEvaluator`)**
   - A single `@Singleton` `NetworkQualityMonitor` registers one `ConnectivityManager.registerDefaultNetworkCallback` across the entire app process and exposes `connectivityState: StateFlow<ConnectivityState>`.
   - Evaluates real internet reachability using `NET_CAPABILITY_INTERNET`, `NET_CAPABILITY_VALIDATED`, `NET_CAPABILITY_NOT_RESTRICTED`, `NET_CAPABILITY_CAPTIVE_PORTAL`, active transport (`WIFI`, `MOBILE_DATA`, `NONE`), meteredness, and background Data Saver state.
   - Debounces short `OFFLINE` / `SWITCHING` transitions (`OFFLINE_TRANSITION_DEBOUNCE_MS = 1100ms`) so rapid `Wi-Fi <-> Mobile Data` handovers do not flicker error banners or tear down active ExoPlayer instances.
   - Re-evaluates state explicitly inside `MainActivity.onResume()` after the user visits Android's Internet Connectivity Panel (`Settings.Panel.ACTION_INTERNET_CONNECTIVITY` on Android Q+ with wireless/Wi-Fi fallbacks).

2. **Verified Offline Audio Boundaries (`OfflinePlayabilityChecker`)**
   - Only downloaded files validated on disk (`> 10_000` bytes) and readable `content://` or `file://` local device URIs count as playable offline.
   - Cached Room song rows, artwork URLs, Recent Search entries, and expired `http://` / `https://` stream URLs are never classified as offline-playable.

3. **Playback Interruption Continuity & Recovery (`PlaybackEngine` & `PlaybackNetworkRecoveryPolicy`)**
   - Network drops never tear down already-buffered ExoPlayer audio or interrupt playing downloaded/local audio when a user selects an online-only track.
   - Selecting an un-downloaded online track while offline emits `offlineActionPrompt` (`OfflineActionDialog` in Liquid Glass) without mutating the playing local queue.
   - Buffer exhaustion or recoverable network failures during online playback with `PlaybackIntent.PLAY` enter `isWaitingForNetworkFlow = true`, release partial playback wake locks, preserve queue, shuffle, repeat, and resume position, and automatically re-resolve expired stream URLs at the active transport quality once validated connectivity returns (strictly honoring `playbackIntent` and `playbackSessionGeneration`).

4. **Search, Feeds, Downloads & Feature Guards**
   - **Home**: Displays cached shelves immediately without skeleton spinner loops; fresh offline launches render `OfflineEmptyStateCard`; automatic background sync resumes once validated connectivity returns.
   - **Search**: Preserves typed queries and Recent Searches; executes immediate local filtering across downloaded and local tracks offline; auto-dispatches the pending online query on reconnection.
   - **Downloads**: `TrackDownloadManager` uses deterministic `.part` staging files, `DownloadState.WAITING_FOR_NETWORK`, bounded exponential retry backoff (`BoundedNetworkRetryPolicy`), and HTTP `Range` byte resumption (`206 Partial Content` append or clean `200` overwrite) without duplicate jobs or corrupted completed rows.
   - **Lyrics / Live Room / Accounts / Updates**: Classify network drops accurately; never cache offline `NOT_FOUND` lyrics results; refresh missing lyrics automatically upon reconnection.
