# LofiQ Music — FIX 27: Advanced Music Search, Multi-Entity Discovery & Professional Synchronized Lyrics Report

**Date**: December 6, 2026  
**Scope**: FIX 27 (Multi-Entity Search Architecture, Relevance Ranking, Multilingual & Offline Search, Optional Voice Search, Multi-Source Synchronized & Word-Timed Lyrics, Identity Matching, Embedded Tags, Translation & Excerpt Sharing)  
**Conceptual References**:
- **BitChord** (`https://github.com/kushagrasinghx/BitChord`, commit `a085ac6fa7690f017f10ad49a22992c68061cd5f` — `LyricsRepository.kt`, `EnhancedLrc.kt`, `BetterLyrics.kt`, `LyricsShareCard.kt`, `docs/LYRICS_TRANSLATION.md`)
- **LastWave Native** (`https://github.com/Clash-Projects/LastWave-Native`, commit `cd8b55602520246a3774f17e1dc0c922872d10b3` — `SearchRepository.kt`, `LocalContainerLyricsReader.kt`, `LyricsRepository.kt`)  
**Licensing**: Clean-room independent Kotlin/Compose implementation under LofiQ's Apache-2.0 codebase (`0` GPL source lines copied).  
**Execution Posture**: Source-code audit, Debug & Release Kotlin compilation, JVM unit suites, live provider audit (`RUN_LIVE_DISCOVERY_AUDIT=true`), and Firestore rules verification (`0` physical-device/ADB actions executed; deferred to `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md` Phase Group I).

---

## 1. Confirmed Original Defects & Root Causes

### Search Subsystem
1. **No Multi-Entity Search Tabs, Detail Navigation, or Pagination**: `SearchScreen`/`SearchViewModel` flattened results into `List<Song>` with no `Songs`, `Albums`, `Artists`, or `Playlists` entities, no detail navigation, and no continuation tokens (`MusicRepository.searchSongs` ignored JioSaavn `searchSongsPage` pagination and InnerTube continuation).
2. **Sequential & Duplicate Provider Calls**: `MusicRepository.searchSongs()` invoked `jioSaavnClient.getAutocomplete()` (`durationSeconds = 0L`) sequentially before `youTubeMetadataProvider.searchSongs()`, while `SearchViewModel.performSearch()` simultaneously triggered `getSearchSuggestions()`, invoking `autocomplete.get` twice per search.
3. **Unsafe Room Cache Offline Fallback & Unclosed OkHttp Responses**: `MusicRepository.searchSongs()` fell back to `songDao.searchLocal()` on empty remote responses, surfacing unplayable cached online tracks offline, while `SongDao.searchLocal()` omitted `album`. OkHttp responses in `YouTubeMetadataProvider` and `JioSaavnClient` lacked `.use {}` resource closure on non-2xx paths.
4. **No Tracked Refresh Cancellation / Oversized Risk**: `SearchViewModel.refresh()` launched untracked coroutines without cancelling active jobs or checking atomic request generation IDs.

### Lyrics Subsystem
1. **Broken Offline Detection (`hadNetworkFailure` Always `false`)**: `LrcLibLyricsProvider` and `KugouLyricsProvider` caught all exceptions internally and returned `null`, preventing `LyricsRepository` from detecting `IOException` transport failures, mislabeling offline failures as `"None"` and negatively caching them.
2. **Stale Previous-Track Lyrics in `PlaybackEngine`**: `loadAndPlaySong()` skipped `fetchLyricsForSong(song)` for local tracks without `song.lyrics` or while offline, leaving the previous track's lyrics active; `stopLocked()` never cancelled `lyricsJob` or cleared `_currentLyrics`.
3. **Missing Recording Identity Guard & Unchecked Candidates**: `LrcLibLyricsProvider.trySearch` and `KugouLyricsProvider` selected candidate `#0` without checking artist/album/duration/version parity; `KugouLyricsProvider` used `android.util.Base64` directly (JVM test unsafe).
4. **Stripped Word Timings & Missing Features**: `LrcParser.parse()` actively stripped `<mm:ss.xx>` word tags; no TTML word/syllable parser, no ID3/MP4/FLAC/Ogg container extractor, no manual scroll pause pill, no per-recording timing offset, no user-triggered translation, and no share cards existed; `LyricsView` collected full `playerState` and Layout `.scale()` per item instead of Draw-phase `graphicsLayer`.

---

## 2. Reference Findings & Independent LofiQ Architecture

- **BitChord (`a085ac6f`) Conceptual Takeaways**:
  - Multi-source waterfall preferring word-synced TTML (`BetterLyrics` public metadata endpoint without bypassing Turnstile challenges) before line-synced fallbacks (`LRCLIB`, `Kugou`).
  - Enhanced A2 `<mm:ss.xx>` LRC parser with HTML entity decoding and tail duration handling without fabricating fake word timings when only line stamps exist.
  - Off-UI-thread `android.graphics.Canvas` share-card rendering (`1080px` wide) and optional batch translation keeping original timestamps untouched.
- **LastWave Native (`cd8b5560`) Conceptual Takeaways**:
  - Cancellable search suggestions + bounded LRU result caching across structured entity tabs (`TRACKS`, `ALBUMS`, `ARTISTS`, `PLAYLISTS`, `LOCAL`).
  - Read-only binary container lyrics extraction (`ID3v2 SYLT`/`USLT`, `MP4 ©lyr`, `FLAC`/`Ogg` Vorbis comments) with strict 1 MB header read bounds.

---

## 3. Search Implementation Details

- **Structured Multi-Entity Discovery (`SearchModels.kt`, `JioSaavnClient.kt`, `YouTubeMetadataProvider.kt`, `Repositories.kt`)**:
  - `SearchFilterCategory` (`All`, `Songs`, `Albums`, `Artists`, `Playlists`) backed by concurrent provider requests: YouTube InnerTube `/youtubei/v1/search` (Song, Album `MPREb_`/`OLAK`, Playlist `VL`/`PL`/`RDCLAK`), `ArtistImageProvider.searchArtistsDynamic` (verified channel/CDN portraits only, stripping track thumbnails), and JioSaavn structured autocomplete + paginated song search + album/playlist detail loaders.
- **Relevance, Multilingual & Conservative Typo Engine (`SearchRankingEngine.kt`)**:
  - Unicode NFKC normalization preserving Indic vowel signs/matras (`\u0900-\u0DFF` for Malayalam, Tamil, Hindi, Telugu, Kannada), transliteration-tolerant keys (`TrackIdentityMatcher.normalizeTransliteration`), unrestricted Search language autonomy, explicit BGM/Instrumental/Karaoke query preservation (`userRequestsExplicitSpecialVersion`), bounded local tie-breakers, and conservative `"Did you mean"` chips (never silently rewriting or auto-playing alternatives).
- **Cancellation, Pagination, Suggestions, Offline & Optional Voice Search (`SearchViewModel.kt`, `SearchScreen.kt`)**:
  - `220ms` debounce, `AtomicLong` generation checks, `Job` cancellation on rapid typing/clear/refresh, bounded short-lived LRU search/suggestion cache (`40` entries, `120s` TTL), paginated continuation loading capped at `120` tracks with seen-ID deduplication, offline separation via `LibraryRepository.searchOfflineLibrary` (`OfflinePlayabilityChecker` distinguishing saved offline audio from cached-only metadata), and tap-triggered `RecognizerIntent.ACTION_RECOGNIZE_SPEECH` Voice Search without `RECORD_AUDIO` permission bloat.

---

## 4. Synchronized Lyrics Implementation Details

- **Parsing & Strict Identity Validation (`LyricsModels.kt`, `LrcParser.kt`, `LyricsIdentityMatcher.kt`)**:
  - `LrcParser` supports plain text, standard `[mm:ss.xx]` LRC, multi-timestamps, `[offset:+/-ms]`, Enhanced A2 `<mm:ss.xx>` authentic word spans, and XXE-hardened TTML `<p>`/`<span>` syllable XML + RTL script detection. Word highlighting runs strictly on genuine timestamps (`WORD_SYNCED`) — never fabricated by dividing line durations.
  - `LyricsIdentityMatcher` enforces title similarity, artist/album confirmation, `<= 18s` duration tolerance, and version parity across `BetterLyricsProvider`, `LrcLibLyricsProvider`, and `KugouLyricsProvider`.
- **Embedded Container Extraction, Caching & Controls (`LocalEmbeddedLyricsReader.kt`, `LyricsRepository.kt`, `PlaybackEngine.kt`, `LyricsView.kt`, `LyricsTranslationProvider.kt`, `LyricsShareCardHelper.kt`)**:
  - Read-only `LocalEmbeddedLyricsReader` reads `ID3v2 SYLT`/`USLT`, `MP4 ©lyr`, and `FLAC`/`Ogg` Vorbis comments (`SYNCEDLYRICS`, `LYRICS`, `UNSYNCEDLYRICS`) cleanly without modifying files or FIX 24 ReplayGain tags.
  - Bounded `40`-entry memory LRU + `14`-day Room `MetadataCacheDao` persistence keyed by canonical recording key; transient `OFFLINE`/`ERROR` misses are never persisted as negative proof.
  - `PlaybackEngine` refreshes/clears lyrics safely across local, offline, crossfade handover, and stop transitions, persists `-5000..+5000 ms` per-recording offsets in `LofiQPreferences`, and updates `LyricsView` with Draw-phase `graphicsLayer` motion, `LocalReducedMotionEnabled`, `"Resume Sync"` manual-scroll non-interference, user-triggered translation (`Translation unavailable` handling), and `FileProvider`-backed `1080px` PNG share cards (`MAX_SELECTED_LINES = 6`).

---

## 5. Verification Results (After Final Code Edit)

| Check | Source / Scope | Outcome |
|---|---|---|
| Debug & Release Compilation | `.\gradlew.bat :app:compileDebugKotlin :app:compileReleaseKotlin --no-daemon` | **PASSED** (`exit 0`) |
| Full Debug Unit Suite | `:app:testDebugUnitTest` (`85` XML suites) | **554 total: 543 passed, 0 failed, 11 skipped** |
| Full Release Unit Suite | `:app:testReleaseUnitTest` (`85` XML suites) | **554 total: 543 passed, 0 failed, 11 skipped** |
| FIX 27 Search & Lyrics Suites | `Fix27AdvancedSearchTest` (`7/7`), `Fix27LyricsEngineTest` (`7/7`), `SearchViewModelTest` (`3/3`), `SearchOfflineRecoveryTest` (`1/1`), `SearchHistoryRepositoryTest` (`5/5`) | **23/23 passed, 0 failed** |
| Authorized Live Provider Audit | `LiveSearchAndLyricsAuditTest` (`RUN_LIVE_DISCOVERY_AUDIT=true`) | **2/2 passed** (`12/12` live Search scenarios across Malayalam, Tamil, Hindi, Telugu, Rap, BGM/Instrumental, Ambiguous, Albums/Artists/Playlists + live `BetterLyrics` `WORD_SYNCED`, missing-track `NOT_FOUND`, version-mismatch rejection, ID3v2 embedded verified) |
| Regression & Security Suites | `Fix26*` (`6/6`), `LiquidGlass*` (`8/8`), `Performance*` (`6/6`), `Fix25*` (`19/19`), `Fix24*` (`16/16`), `Fix23*` (`7/7`), `Fix22*` (`8/8`), `Fix21*` (`7/7`), `TrackIdentityMatcherTest` (`28/28`), `DatabaseMigrationAndSafetyTest` (`10/10`), `MediaSessionServiceLoopSafeguardTest` (`6/6`), `ScreenOff*` (`12/12`), `Gapless*` (`9/9`), `security.*` (`19/19`) | **All passed, 0 failed** |
| Firestore Rules Suite | `node test/firestore_rules_test.js` | **60/60 passed, 0 failed** |
| Workspace & Manifest State | `Test-Path app/google-services.json`, `DATABASE_VERSION = 2`, `com.sargamify.app` | **`google-services.json` absent (`False`)**, schema & app ID untouched |

**Deferred Hardware Items**: Voice Search device microphone chooser prompt, live 120Hz scroll/lyric `dumpsys gfxinfo`, physical crossfade lyrics handover timing, and concurrent DSP + download CPU/RAM footprint remain documented in `docs/FINAL_PHYSICAL_DEVICE_QA_CHECKLIST.md` Phase Group I (`[UNVERIFIED]`).
