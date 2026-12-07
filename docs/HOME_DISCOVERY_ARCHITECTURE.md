# HomeScreen Intelligent Discovery, Curation & Onboarding Architecture

This document defines the architecture, quality controls, and performance safeguards for LofiQ Music's HomeScreen discovery engine (`FIX 13` + `FIX 14` + `FIX 16` + `FIX 17`).

## 1. Architectural Goals & Reference Research

1. **Quality First, Quantity Second**: HomeScreen prioritizes genuinely relevant, verified musical recordings over raw shelf volume. Unrelated regional categories, synthetic algorithmically concatenated titles, repetitive mood variants, BGM/background scores/instrumental/karaoke/tune-only recordings, and non-musical audio streams are suppressed automatically.
2. **Priority Hierarchy & UI Differentiation (`FIX 17`)**:
   - **Recently Played (Top Slot — Compact 2-Column Grid)**: Appears immediately below the Home header & category chips whenever genuine listening history exists (`libraryRepository.observeHistory()`), ordered descending by playback recency and deduplicated cleanly without injecting random suggestions. Rendered in `HomeRecentlyPlayedGridShelf` as a compact two-column tile grid (`6–8` tracks with rounded square artwork and concise titles).
   - **Quick Picks (Visually Distinct Paginated 5-Song Vertical Layout)**: Combines heavy rotation, favorites, playlist favorites, explicit artist hits, and closely related language tracks while **always excluding** tracks currently shown in `Recently Played`. Rendered as horizontally snap-paginated 5-song vertical pages with square artwork, track title, actual artist metadata, and per-row `MoreVert` overflow menu + header `Play all`.
   - **Tailored Discovery & Rap/Hip-Hop Integration**: Artist Spotlights, Radio mixes (`Because you listened to...`), Preferred Language Mixes & New Releases, **Language-Relevant Rap & Hip-Hop** discovery (`Rap & Hip-Hop` chip and Malayalam/Tamil/Hindi/Punjabi/English Rap & Hip-Hop shelves), `On Repeat`, `Forgotten Favourites`, and validated Mood Mixes.
3. **Mandatory Centered Liquid Glass Preferences Modal (`FIX 16`) & Dynamic Artist Catalogue (`FIX 17`)**: New installs, previously skipped users, and users with `< 3` saved languages present a non-dismissible centered Liquid Glass modal popup (`GlassPreset.MODAL` over blurred/dimmed `HomeScreen` background with lightweight entrance/exit animation stopped on dismissal) requiring **at least 3 languages** (`MusicOnboardingViewModel.MIN_REQUIRED_LANGUAGES = 3`) on Step 1 (with no Step 1 skip action; Android Back exits normally on Step 1 without marking onboarding complete, and returns to Step 1 on Step 2) before advancing to Step 2 (`"Skip Artists"` preserved). Step 2 dynamically discovers playback singers, rappers/hip-hop artists, composers, bands, producers, and independent musicians for the user's selected languages via `ArtistImageProvider.discoverDynamicArtistsForLanguage` and `searchArtistsDynamic` (JioSaavn + YouTube Music InnerTube), supports selected-language filter pills, debounced search, `"Load More Artists"` pagination, and offline fallback while preserving selections across filters/searches. Preferences persist scoped per account (`guest`, `yt_*`, `sp_*`) and can be updated anytime under `Settings → Player & UI → Music Preferences` (likewise enforcing `>= 3` languages).
4. **Home Button Double-Tap to Top & Controlled Refresh**: Double-tapping either the expanded Home tab or the compact circular Home button while on root `HomeScreen` (`AdaptiveNavigationController.onHomeButtonActivated`, `350ms` window) closes inline detail overlays, cancels scroll momentum, scrolls smoothly to `index = 0`, expands navigation, and invokes one debounced `HomeViewModel.refreshFromHomeDoubleTap()` (offline-safe without retry loops), while single-tap retains normal navigation and contextual Library button behaviour.
4. **Canonical Artist Identity & Portrait Integrity**: `ArtistIdentityNormalizer` and `ArtistImageProvider` split multi-artist credits cleanly, deduplicate aliases, query verified artist endpoints (`Deezer`, structured InnerTube `musicResponsiveListItemRenderer` requiring `UC`/`MPLA` `browseId`, and `JioSaavn` `artists.data`), and explicitly reject song thumbnails (`i.ytimg.com/vi/`, non-`/artists/` `saavncdn.com/`). Unverified artists render clean neutral monogram avatars (`ArtistAvatar`).
5. **Reference Application Research (Architectural Concepts Only)**:
   - Studied open-source GPLv3 Android music clients **BitChord** (`kushagrasinghx/BitChord`), **LastWave Native** (`Clash-Projects/LastWave-Native`), and **SuvMusic** (`suvojeet-sengupta/SuvMusic`), alongside Spotify & YouTube Music UX patterns.
   - Key concepts adapted independently (no copyleft code copied): top-level Quick Picks / history separation, music-only catalogue validation (`MusicContentClassifier`), country/language-aware logged-out cold start, and quality-gated dynamic shelf curation integrated natively with LofiQ's Liquid Glass visual identity.

---

## 2. Core Components & Ranking Pipeline

| Component | Package | Responsibility |
| --- | --- | --- |
| `MusicContentClassifier` | `com.lofiq.feature.home.discovery` | Multi-signal music validator rejecting rain/thunder/nature ambience, white/brown noise, ASMR, podcasts, interviews, and trailers while protecting real songs with ambiguous words (`"Rain Over Me"`, `"Mazha"`, `"Silence"`) |
| `RecommendationQualityGate` | `com.lofiq.feature.home.discovery` | Enforces music classification, mood validation, user language alignment, title sanity, minimum track thresholds (`6` discovery / `4` personal), and `<= 0.48` cross-shelf Jaccard similarity |
| `UserTasteProfiler` | `com.lofiq.feature.home.discovery` | Blends explicit onboarding languages/artists (`+18.0` / `+12.0` cold-start boost) with recency-weighted listening history ($14\text{-day}$ half-life), playback completions/repeats, early skips, search queries, and JioSaavn `Song.language` / Romanized cues |
| `ArtistIdentityNormalizer` | `com.lofiq.feature.home.discovery` | Collaboration splitting (`feat.`, `&`, `,`, `/`), alias normalization, canonical track fingerprinting, and track-thumbnail URL rejection |
| `DynamicShelfPlanner` | `com.lofiq.feature.home.discovery` | Quality-first shelf planning strictly anchored in relevant user languages, explicit/learned artists, radio track seeds, and curated musical mood queries; stops cleanly when valid unique angles exhaust |
| `ContinuousDiscoveryPager` | `com.lofiq.feature.home.discovery` | Windowed UI memory management (`32` hydrated shelves max around viewport + top 4 hero slots) preventing scroll jumps and RAM bloat |
| `MusicOnboardingViewModel` & `MusicOnboardingScreen` | `com.lofiq.feature.onboarding` | Two-step Liquid Glass onboarding (`What languages do you listen to?` → `Choose artists you love`) plus `Settings → Music Preferences` editor |
| `HomeFeedCacheManager` | `com.lofiq.data.repository` | Batch Room hydration, per-shelf TTL freshness, LRU eviction (`44` shelves), legacy low-quality/ambience cache purging on load, and preference-scoped cache invalidation keeping Downloads/History/Accounts intact |
| `HomeViewModel` & `HomeScreen` | `com.lofiq.feature.home` | Isolated `Recently Played` updates, off-main-thread snapshot construction, `Semaphore(3)` network concurrency throttling, 6 heterogeneous layouts, and `snapshotFlow` prefetching |

---

## 3. Three-Tier Windowed Pagination, Caching & Freshness TTLs

- **Separated Bounds (`ContinuousDiscoveryPager`)**:
  1. **Active RAM Payload Window (`MAX_ACTIVE_HYDRATED_SHELVES = 32`)**: At most 32 shelves (pinned hero top 4 + viewport neighbors within `VIEWPORT_HYDRATION_RADIUS = 12`) retain full `List<Song>` payloads in active `HomeUiState` and `shelfCache`. Far-offscreen shelves stay at their stable index as fixed-height dehydrated descriptors (`isDehydrated = true`) so scrolling never jumps, and automatically rehydrate via Room or bounded `Semaphore(3)` fetch when scrolled back into view.
  2. **Disk & L2 LRU Cache (`HomeFeedCacheManager.MAX_CACHED_SHELVES = 44`)**: Room metadata table + `inMemoryShelves` store up to 44 recent shelves for fast cold/warm boot (`<50ms` single-query batch load) and offline continuity.
  3. **Session Discovery Horizon (`MAX_SESSION_SAFETY_SHELVES = 140`)**: `DynamicShelfPlanner` combines user/session-discovered artists, track radio seeds, search history, 12 editorial discovery angles, 7 languages, and deep era/format facets so valid discovery continues well past 28 shelves, terminating gracefully only when planner angles/seeds exhaust, consecutive low-yield batches hit `3` (`MAX_CONSECUTIVE_LOW_YIELD_BATCHES`), offline mode pauses loading, or the 140-shelf defensive safety cap is reached.
- **Per-Shelf TTLs**:
  - `TRENDING_PREFERRED`: `4 hours`
  - `LANGUAGE_NEW_RELEASES`: `6 hours`
  - Personalized / Artist / Seed Radio / Language Mix shelves: `8 hours`
  - Mood / Decade / Cross-Language Discovery shelves: `14 hours`
- **Bounded Signals**: Behavioral interaction signals in `DiscoverySignalsBundle` remain capped at `MAX_INTERACTION_SIGNALS = 150`.

---

## 4. Performance & Safety Invariants

- All scoring, ranking, filtering, and deduplication run on `Dispatchers.Default` / `Dispatchers.IO`, never on Main/UI composition frames.
- `HomeShelf` and `HomeUiState` retain `@Immutable`, preserving Compose skipping verified by `PerformanceRegressionInvariantTest`.
- `HomeScreen` never collects high-frequency `playerState` or `playbackProgress`; playback interaction metrics are observed strictly inside `HomeViewModel`.
- Online network fetches on `HomeScreen` degrade gracefully when offline (`OfflineActionDialog` / cached downloaded & Room feed continuity) and automatically resume once validated internet connectivity returns.

---

## 5. Known Provider Limitations

- **No Direct Continuous Feed Token Pagination**: Public YouTube InnerTube/JioSaavn endpoints exposed in LofiQ (`musicRepository.searchSongs`, `getTrendingSongs`, `fetchRadioSongs`) return bounded page slices rather than infinite personalized Home continuation tokens; continuous Home scrolling relies on `DynamicShelfPlanner` generating distinct curated/taste-seeded angles, seed radio queues, and cross-language queries up to `MAX_FEED_SHELVES = 28` per session.
- **Spotify Taste Scoping**: Connected Spotify accounts provide synced library/favorites that enrich local seed selection (`refreshSpotifyPersonalization`), rather than invoking proprietary Spotify recommendation APIs beyond available session permissions.
- **Live Provider Verification in JVM Tests**: Discovery, language scoring, artist parsing, cache TTL, and pagination invariants are verified offline with deterministic mocks/fixtures; live InnerTube/Deezer/JioSaavn portrait quality and real 60/120fps frame pacing require physical-device validation.

