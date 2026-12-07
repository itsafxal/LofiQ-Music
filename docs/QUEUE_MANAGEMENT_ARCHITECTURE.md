# Intelligent Queue Management, Context Recommendations & Smart Autoplay Architecture (`FIX 15`)

This document defines LofiQ Music's production queue management, context-aware recommendation ranking, and Smart Autoplay architecture.

---

## 0. Reference Repository Audit (Architectural Research Only)

Studied public GPL-3.0 repositories independently (no GPL code copied into LofiQ):

- **`kushagrasinghx/BitChord`** (`GPL-3.0`, `main@a085ac6f`):
  - `app/src/main/java/com/music/bitchord/playback/Autoplay.kt` (`MAX_QUEUED_AUTOPLAY = 10`, `autoplayQueueNeedsRefresh`, `youtubeSeedFor`, `loadAutoplayTracks`)
  - `app/src/main/java/com/music/bitchord/playback/BoundedContextRequests.kt` (`Request`, `publish`, `release`, `discard`)
  - **Adopted architectural concept**: Bound lookahead autoplay buffer size rather than pre-loading huge queues, and guard async track/radio context handoffs with generation/request tokens so stale responses never overwrite newer sessions.
- **`Clash-Projects/LastWave-Native`** (`GPL-3.0`, `main@112ef978`):
  - `app/src/main/java/com/lastwave/app/data/music/InnerTubeMusicApiRecommendations.kt` (`notInterestedToken`, `markNotInterested`, `feedbackWasProcessed`)
  - `app/src/main/java/com/lastwave/app/data/local/db/RelatedGraphEntity.kt`
  - **Adopted architectural concept**: Feed negative user feedback (`markSongDisliked` / manual queue removals) directly into recommendation exclusion sets.
- **`suvojeet-sengupta/SuvMusic`** (`GPL-3.0`, `main@ef9e4922`):
  - `app/src/main/java/com/suvojeet/suvmusic/recommendation/SmartQueueManager.kt` (`MIN_LOOKAHEAD = 15`, `EARLY_WARNING_LOOKAHEAD = 8`, `RECENTLY_SERVED_CAPACITY = 80`, `ensureQueueHealth`, `buildRadioQueue`, `markServed`)
  - **Adopted architectural concept**: Early lookahead replenishment before queue exhaustion (`AUTOPLAY_REPLENISH_THRESHOLD = 4`, `AUTOPLAY_TARGET_UPCOMING = 12`) combined with a bounded session-served canonical key window (`MAX_SESSION_EXCLUDED_KEYS = 80`) to suppress short-session repeats.

---

## 1. Queue Model & Session Provenance

- **`QueueSourceType`** (`app/src/main/java/com/lofiq/core/model/Song.kt`):
  - `SINGLE_SONG`, `SONG_RADIO`, `SEARCH_RESULT`, `HOME_SHELF`, `RECENTLY_PLAYED`, `PLAYLIST`, `ALBUM`, `ARTIST_RADIO`, `LIKED_SONGS`, `DOWNLOADS`, `LOCAL_MUSIC`
  - Every entry point (`SearchViewModel`, `HomeViewModel`, `HomeScreen`, `LibraryViewModel`, `LibraryScreen`, `LocalMusicScreen`, `AlbumSongsSheet`, `SongContextMenuSheet`) passes its truthful `QueueSourceType` (and `seedArtistName` for artist radios) to `PlaybackEngine.playSong` / `PlaybackEngine.playQueue`.
- **`QueueItemTier`** (`QueueItem.tier` & `QueueItem.addedAtMs`):
  - `CONTEXT_TRACK`: Original track(s) from the started track, album, playlist, likes, downloads, or local list.
  - `MANUAL_PLAY_NEXT`: User-triggered **Play Next** items (`playNextInQueue`), inserted LIFO directly after `currentIndex`.
  - `MANUAL_ADDED`: User-triggered **Add to Queue** items (`addToQueue`), inserted FIFO after existing manual items and ahead of automatic `AUTOPLAY_RECOMMENDATION` filler.
  - `AUTOPLAY_RECOMMENDATION`: Context-matched smart radio filler tracks appended/replenished dynamically when `isSmartAutoplayEnabled == true` (excluding offline `LOCAL_MUSIC` and `DOWNLOADS` sessions).

---

## 2. Contextual Recommendation Engine (`QueueRecommendationEngine` & `QueueRecommendationPlanner`)

Implemented in `app/src/main/java/com/lofiq/playback/engine/QueueRecommendationEngine.kt`:

1. **Candidate Sources**:
   - Primary: YouTube Music InnerTube `/next` radio (`YouTubeMetadataProvider.fetchRadioPage`) with per-seed continuation token tracking (`radioContinuationBySeed`) and single-hop `automixPreviewVideoRenderer` extraction.
   - Secondary: JioSaavn structured metadata searches (`JioSaavnClient.searchSongs`) preserving authoritative `Song.language` and album tags.
   - Fallback: Contextual YouTube Music searches when music-validated candidates fall short.
2. **Strict Session Language & Mood Continuity**:
   - Locks session language (`anchorLanguage`) primarily to `seedSong` (`Song.language`, script/soundtrack signals via `UserTasteProfiler` & `MusicVibeEngine`, and mono-regional artist cues) before recent context tracks, preventing pan-India singers from drifting a Malayalam session to Hindi/Tamil or vice versa.
   - `QueueMood` (`ROMANTIC_MELODY`, `CHILL_ACOUSTIC`, `SAD_HEARTBREAK`, `HIGH_ENERGY_DANCE`, `TRIP_DRIVE`, `RAP_HIPHOP`, `DEVOTIONAL`, `NEUTRAL`) rejects stark tonal whiplash (e.g., club DJ remixes during a romantic melody session). `MusicVibeEngine` prioritizes explicit `song.language`, uses word-boundary matching, removes rain/sleep noise false-positives, and defaults safely to `ALL_ROUNDER`.
3. **Music-Only Safety, Cross-Provider Deduplication & Movie/Album Anti-Flooding**:
   - Rejects rain/thunder ambience, ASMR, meditation loops, podcasts/interviews, karaoke, BGM/background score/instrumental/tune-only recordings, dialogues, and trailers via `MusicContentClassifier` + title tokens while preserving legitimate film vocals and Rap/Hip-Hop tracks.
   - Deduplicates by `Song.id`, canonical track identity (`ArtistIdentityNormalizer.canonicalTrackIdentity`), normalized title + overlapping/blank artist credits, recently played items, manually removed queue items, and session disliked tracks (`PlaybackEngine.markSongDisliked`).
   - `QueueRecommendationPlanner.canonicalAlbumKey` + `selectDiverseSequence` prevents soundtrack/movie flooding (e.g., repeated *Khalifa* soundtrack tracks) by capping tracks per movie/album and spacing identical primary artists.
4. **Strict Song Identity & Stream Resolution Validation (`FIX 17`)**:
   - `PlaybackEngine.resolveMediaItemForSong` and `PrefetchManager` pass the selected song's `providerId` hint (`"youtube"` / `"jiosaavn"`) into `ResolverManager`, and `TrackIdentityMatcher.extractYouTubeVideoId` strips `yt_` prefixes so direct YouTube video extraction runs before cross-provider search.
   - `TrackIdentityMatcher.evaluate` enforces normalized title matching, primary artist consistency (never bypassing artist mismatch via generic provider trust), version group symmetry (`bgm_instrumental`, `karaoke`, `slowed_reverb`, `lofi`, `remix_mashup`, `unplugged_reprise`, `live`), language safety, and bounded duration drift. Explicit user track taps never silently skip to a different song when validation fails, instead reporting `"This song is currently unavailable."` cleanly.

---

## 3. PlaybackEngine Session Persistence & Controls

- **Consolidated Generation-Guarded Fetch**: Track starts and gapless/crossfade handovers execute one generation-guarded `refreshOrReplenishAfterTrackStartLocked(...)` path (`recommendationsJob?.cancel()`), preventing duplicate or stale track fetches overwriting the active session.
- **History Preservation**: Retains up to `MAX_RETAINED_HISTORY_ITEMS = 30` played entries before trimming oldest history, enabling responsive Back/Previous navigation.
- **Reversible Shuffle**: `toggleShuffle()` preserves the current track and leading `MANUAL_PLAY_NEXT` queue entries while shuffling remaining context/autoplay tracks, storing `unshuffledUpcomingItems` and restoring original relative order when toggled off.
- **Smart Autoplay Persistence**: `LofiQPreferences.smartAutoplayEnabled` persists autoplay state. Turning Smart Autoplay off strips unplayed `AUTOPLAY_RECOMMENDATION` filler without removing `MANUAL_PLAY_NEXT` or `MANUAL_ADDED` tracks; turning it on replenishes recommendations immediately for online sessions.
- **Cold-Boot Paused Session Restore**: `QueueSessionSnapshot` persists `schemaVersion = 2`, `sourceType`, `seedArtistName`, `lockedLanguageName`, `lockedMoodName`, `isSpecialContentSession`, `playedCanonicalKeys`, `removedCanonicalKeys`, and per-item `QueueItemTier` in `LofiQPreferences.queueSessionMetadataJson`, restoring on cold boot in a **paused** state (`isPlaying = false`). All restored `AUTOPLAY_RECOMMENDATION` entries are revalidated through `QueueAdmissionGate` on load.

---

## 4. Critical Queue Recommendation Accuracy, Strict Language Lock & Vocal Validation (`FIX 18`)

Implemented across `QueueAdmissionGate.kt`, `QueueRecommendationEngine.kt`, `PlaybackEngine.kt`, `MusicContentClassifier.kt`, `MusicVibeEngine.kt`, `JioSaavnClient.kt`, `Repositories.kt`, and `HomeViewModel.kt`:

1. **Centralized Queue Admission Gate (`QueueAdmissionGate`)**:
   - Mandatory gatekeeper governing every automatic queue append, infinite continuation, continuation token / JioSaavn fallback batch, `MusicRepository.getRelatedSongs`, cold-boot snapshot restoration of `AUTOPLAY_RECOMMENDATION` entries, and pre-playback (`preloadNextTrack`, `handleTrackEnded`) checks.
   - Emits bounded structured diagnostics (`ACCEPT_CONTEXT_COMPATIBLE`, `REJECT_LANGUAGE_MISMATCH`, `REJECT_UNKNOWN_LANGUAGE`, `REJECT_BGM`, `REJECT_INSTRUMENTAL`, `REJECT_NON_MUSIC`, `REJECT_DUPLICATE`, `REJECT_STALE_SESSION`, `REJECT_MOOD_MISMATCH`, `REJECT_DISLIKED`).
2. **Song-Level Language Evidence & Strict Unrelaxed Lock**:
   - `QueueAdmissionGate.extractSongLanguageEvidence` resolves language strictly from structured catalog metadata (`Song.language` / verified catalog enrichment), regional Unicode scripts, explicit word-boundary language tags in title/album, and unambiguous song/soundtrack clues. It **never** infers track language from artist/composer names or user onboarding preferences, and **never** relaxes language lock when the candidate pool is small.
   - Removed cross-language false-positive tokens (`"ishq"` from Hindi short tokens, `"uyire"` from Tamil keywords) so Malayalam films like *Ishq* (`Parayuvaan`) and tracks like `Uyire` do not trigger false Hindi/Tamil language drift.
   - Tracks lacking confirmed language confidence (`LanguageConfidence.UNKNOWN`) are rejected when a session language is locked unless bounded JioSaavn catalog cross-verification (`TrackIdentityMatcher.evaluate`) confirms both recording identity and matching language.
3. **Immutable Original Listening Context Across Refills**:
   - `PlaybackEngine` locks `sessionSeedSong`, `lockedSessionLanguage`, `lockedSessionMood`, and `sessionIsSpecialContent` at session start (`resetSessionTrackingLocked`) and preserves them across gapless/crossfade handovers, track skips, and refills via `QueueSessionExecutionContext` without letting transitioned tracks or multi-language onboarding prefs shift active session language.
   - Manual `playNextInQueue` and `addToQueue` insert items at their manual tiers without mutating the automatic session anchor context.
4. **Vocal Song Validation & Multi-Refill Depth**:
   - `MusicContentClassifier` excludes BGM, background/film scores, announcement/teaser/trailer themes, flute/piano/violin/guitar/orchestral instrumentals, karaoke, ringtones, dialogues, and full-album jukeboxes from automatic queues while preserving vocal soundtrack songs and Rap/Hip-Hop discovery. Explicit BGM playback runs cleanly in single-track special-content mode without polluting vocal queues.
   - Multi-refill depth combines `/next` continuation tokens, validated alternate same-language seed rotation, and paginated JioSaavn queries (`JioSaavnClient.searchSongsPage`), stopping safely when valid candidates exhaust instead of injecting filler.

---

## 5. Final Queue Intelligence & Stream Identity Hardening (`FIX 22`)

Implemented across `QueueRecommendationEngine.kt`, `PlaybackEngine.kt`, `TrackIdentityMatcher.kt`, `ResolverCore.kt`, `ResolutionCache.kt`, `ResolverManager.kt`, `JioSaavnProviderAdapter.kt`, `YouTubeResolver.kt`, `DirectHttpProviderAdapter.kt`, `PrefetchManager.kt`, and `Repositories.kt`:

1. **Unmatched Radio Seed Fallback Eliminated**: Removed the fallback to `searchHits.firstOrNull { ... }` inside `QueueRecommendationEngine.resolveYouTubeVideoId` when `TrackIdentityMatcher.evaluate` fails, and excluded BGM/special-content alternate seeds so non-matching YouTube searches cannot poison radio seeds or `resolvedVideoIdCache`.
2. **Empty-Refill Session Language Persistence**: `PlaybackEngine.fetchSmartRecommendations` and `fetchAndPlayNextInfiniteTrack` track newly resolved `lockedSessionLanguage` / `lockedSessionMood` under `commandMutex` + `expectedGen` and invoke `persistQueue()` even when `toAdd` / `candidates` is empty.
3. **End-to-End Language & Identity Propagation**: Added `ResolveRequest.language` (populated from `Song.language` in `PlaybackEngine.resolveMediaItemForSong` and `PrefetchManager.prefetchNextTracks`) and `ResolutionResult.resolvedTitle` / `resolvedArtist` / `cachePolicyVersion`, checked across `JioSaavnProviderAdapter`, `YouTubeResolver`, `DirectHttpProviderAdapter`, and `ResolverManager.isCacheEntryCompatible`.
4. **Symmetric Single-Token Matching & Cache Expiry Protection**: Fixed symmetric single-token title over-scoring in `TrackIdentityMatcher.calculateTitleScore`, removed blank/generic artist score inflation (`0.75`/`0.60` -> `0.0`), upgraded `ResolutionCache` to `res_v6_` with `cachePolicyVersion = 6` + embedded YouTube URL `expire=` parameter validation, enforced `blockedCanonicalKeys` deduplication inside `MusicRepository.getRelatedSongs`, and marked legacy `MusicVibeEngine` `@Deprecated` with zero production runtime callers.

