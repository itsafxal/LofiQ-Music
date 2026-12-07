# 06 — HomeScreen Discovery, Onboarding & Artist Identity QA (`LOFIQ FIX 30`)

## 1. Mandatory Centered Liquid Glass Preferences Modal (`FIX 16` / `FIX 17`)

- **Cold Launch Gate**: Clean install immediately presented centered `GlassPreset.MODAL` (`Step 1 of 2 — What languages do you listen to?`) over blurred HomeScreen backdrop.
- **Strict Rules Verified Live**:
  - Outside scrim taps (`(20, 500)`) did **not** dismiss onboarding.
  - `Continue` remained `enabled=false` at `0/3` and `2/3` selected languages; became `enabled=true` (`3 of 3+ languages selected • Ready to continue`) at `3` languages.
  - No Skip button on Step 1; `"Skip Artists"` present cleanly on Step 2 only.
  - System `BACK` from Step 2 returned to Step 1 preserving selected languages cleanly.
  - Settings editor (`Settings -> Player & UI -> Music Preferences`) likewise enforced `Select at least 3 languages (2/3)` validation gate preventing under-specified saves.

## 2. Onboarding Step 2 Dynamic Artist Defects Caught & Fixed

| Bug Found on Live `vivo V2404` | Root Cause | Fix & Live Re-Verification Result |
|---|---|---|
| `"All"` and `"Malayalam"` artist filters showed identical top 6 list (`Udit Narayan, Sujatha Mohan, Shankar Mahadevan, Nazriya Nazim, Rafnas Ponnani, Anshid Ambayathod`) | `MusicOnboardingViewModel.loadSuggestedArtists` flattened `targetLangs` sequentially (`Malayalam` filled top 6 slots before `Tamil`/`English`), and `ArtistImageProvider` ranked raw YouTube channel searches ahead of JioSaavn/curated icons | Added round-robin language interleaving in `MusicOnboardingViewModel`; bumped `artist_catalog_v2_`; prioritized curated icons + JioSaavn structured artists before YouTube; deduplicated identical portrait URLs; blocked `"best singer"`/cover channels. **Re-verified**: `"All"` renders `Udit Narayan, Sujatha Mohan, A.R. Rahman, Anirudh Ravichander, The Weeknd, Sushin Shyam`; `"Malayalam"` renders `..., Sushin Shyam, Jakes Bejoy, Hesham Abdul Wahab` with studio portraits |
| Search `"Rahman"` returned `Waheeda Rehman` before `A.R. Rahman` | `searchArtistsDynamic` queried language-prefixed unranked hits without word/canonical relevance scoring | Added `OnboardingCatalog` seed check + relevance sorting (exact/word/curated boost) in `ArtistImageProvider.searchArtistsDynamic`. **Re-verified**: `"Rahman"` now surfaces `Rahman`, `A.R. Rahman`, `Shaan Rahman` ahead of `Waheeda Rehman` |
| Step 2 grid 2nd row text tightly clipped above `"Get Started"` CTA | `LazyVerticalGrid` vertical padding lacked bottom breathing room | Updated `contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp)` in `MusicOnboardingScreen.kt` |

## 3. HomeScreen Shelf Hierarchy & Regional Purity Defect Caught & Fixed

- **Top Shelf Separation**: `Recently Played` sits at top below header (`Jump back into songs you just played`), descending in live recency (`Theerame` -> `Kun Faya Kun` -> `Tum Se Hi` -> `Raanjhan`), cleanly excluded from `Quick Picks` below it.
- **Defect Caught (`Deep loneliness` / `Doesn't Hurt Anymore` by `Dj Sereno Bom-Official` in Quick Picks & Malayalam New Releases)**:
  - **Root Cause**: `HomeViewModel.filterByDetectedLanguage` passed any track where `detectLanguagesFromSong` returned `emptyMap()` AND fell back to `else songs` (unfiltered raw results!) when fewer than 4 matched; `RecommendationQualityGate.curateCandidates` likewise skipped filtering when `detected.isEmpty()`.
  - **Fix & Re-Verification**: Removed `else songs` fallback in `HomeViewModel.filterByDetectedLanguage`, added explicit `song.language` mismatch check + foreign DJ/spam rejection (`-official`, `dj `) for regional non-English targets in both `HomeViewModel` and `RecommendationQualityGate`, and added regression unit test `qualityGateRejectsForeignDjSpamFromMalayalamDiscoveryAndQuickPicks`. Re-verified clean HomeScreen after double-tap refresh: **`Has Dj Sereno? False`**, displaying `Raanjhan`, `Dilruba Dilnasheen`, `Melody`, `Galatta (From "Aavesham")`, `RANJHA RANJHA`, `Your Malayalam Mix`.
