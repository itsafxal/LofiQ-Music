# 09 — Multi-Entity Search & Synced Lyrics QA (`LOFIQ FIX 30`)

## 1. Search Architecture & Multi-Entity Tabs (`SearchScreen`)

- **Entity Tabs Verified Live (`vivo V2404`)**: `All`, `Songs`, `Albums`, `Artists`, `Playlists`, plus `Voice search` trigger button and `Clear` button.
- **Live Query Results**:
  - `"kun faya kun"` returned `Top Result: BEST MATCH Kun Faya Kun (A.R. Rahman, Javed Ali & Mohit Chauhan • Song)`, `Playlists (Bollywood Qawwali Night • 41 songs)`, search suggestion chips, and matching songs list.
  - `"rockstar"` on **`Albums` tab** returned multi-source structured album results: *Rockstar* (`A.R. Rahman • 2011`), *Rockstar* (`Ilkay Sencan, Dynoro • 2019`), *Rockstar* (`Lisa • 2024`), *Rockstar (Post Malone Parody)* (`Dan Bull • 2017`), *Desi Rockstar* (`Gippy Grewal • 2010`).
- **IME Keyboard Behavior Fixed**:
  - Initial testing revealed starting `FullPlayerSheet` from Search left the IME software keyboard covering bottom player controls (`22_lyrics_hindi.png`). Fixed via `MainScreen.kt` `LaunchedEffect(isFullPlayerVisible, isOnboardingVisible)` (`focusManager.clearFocus(force = true); keyboardController?.hide()`); verified `mInputShown=false`.

## 2. Synchronized Lyrics & Provider Pipeline (`LyricsView`, `LyricsRepository`)

- **Live Multi-Line Synced Lyrics (*Kun Faya Kun*)**:
  - Retrieved Devanagari synchronized lyrics via **`LRCLIB`** (`...`, `कदम बढ़ा ले`, `हदों को मिटा ले`, `आजा खाली पल में`, `पी का घर तेरा`, `रंगरेज़ा`), rendered with artwork header, `Lyrics Timing Offset`, `Translate Lyrics`, `Share`, and `Resume Sync` floating control.
- **Defects Caught & Fixed**:
  1. **Header Attribution Truncation (`LyricsView.kt`)**: Long artist strings (`Sushin Shyam, K. S. Chithra...` / `A.R. Rahman, Javed Ali...`) truncated before `"• LRCLIB (Synced)"` was visible. Refactored `LyricsHeaderBar` into constrained artist `Text(weight(1f, fill = false))` + non-wrapping source badge (`• $sourceTag`).
  2. **Placeholder `"♪ Instrumental ♪"` LRC Short-Circuit (`LyricsRepository.kt`)**: Observed *Theerame* (`Malik`) stopping on a 1-line LRCLIB `"♪ Instrumental ♪"` placeholder instead of querying remaining providers (`Kugou`, `BetterLyrics`). Fixed `LyricsRepository` not to `break` early on placeholder stubs (`lines.size <= 2` containing `"instrumental"` for non-instrumental tracks); verified with unit test `lyricsRepositoryContinuesPastPlaceholderInstrumentalStub`.
  3. **Search Sub-Result Miss Boundary**: *Kun Faya Kun (Sonu Worldwide)* YouTube upload cleanly surfaced honest `"Lyrics Not Available — Retry Fetch"` without mismatched lyrics injection.
