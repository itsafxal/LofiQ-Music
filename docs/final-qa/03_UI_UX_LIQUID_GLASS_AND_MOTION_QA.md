# 03 — UI/UX, Liquid Glass & Motion QA Report (`LOFIQ FIX 30`)

## 1. Visual Material & Optical Rendering (`Kyant0/backdrop`)

| Area | Observed Result (`vivo V2404`, API 36, `120Hz`) | Verdict |
|---|---|---|
| **Bottom Navigation Pill & Compact Circular Chrome** | Expanded 3-tab glass pill (`Home \| Library \| Search`) refracts underlying artist circles smoothly with crisp active pill contrast; collapses on downward scroll into circular `64.dp` Home (`[44,2072][220,2248]`) and circular Search (`[860,2072][1036,2248]`) | **PASS** |
| **MiniPlayer Single-Instance Adaptive Capsule** | Stacked cleanly above expanded nav (`[44,1868][1036,2039]`) and nestled smoothly between circular Home & Search in compact mode (`[248,2072][833,2248]`) with single-bar track progress | **PASS** |
| **Modals & Overlays (`GlassPreset.MODAL`)** | `MusicOnboardingScreen`, `AccountDialog`, `AudioPipelineDialog`, and `SongContextMenuSheet` show crisp frosted translucency, balanced white/secondary contrast, and soft background dim/blur | **PASS** |
| **FullPlayerSheet & Atmospheric Glow** | Edge-to-edge hero artwork (*Malik*, *Rockstar*), equal-spaced transport controls (`Previous`, `Pause`/`Play`, `Next`), `AnimatedWaveformSeekbar` glowing thumb, and `Listen Together \| Phone Speaker` pill verified | **PASS** |
| **Performance Mode Toggle (`Player & UI`)** | Toggle and `Liquid Glass UI` / `Dynamic Atmosphere Glow` controls visible and responsive | **PASS** |

## 2. Motion, Transitions & Navigation Ergonomics

- **Adaptive Scroll Hysteresis**: Vertical downward swipes on `HomeScreen` cleanly collapse expanded BottomNavBar without horizontal carousel swipes prematurely hiding it.
- **Contextual Compact Button**: Inside `Downloads` and `Local Music`, the bottom-left circular `64.dp` button switches icon & action cleanly to `Library`; inside `Settings` and its subpages, bottom-left remains `Home` and locks permanently in `COMPACT` mode across upward/downward scrolls (`AGENTS.md` Rule #10).
- **Double-Tap Home Return**: Double-tapping `Home` triggers smooth scroll to index `0`, navigation expansion, and clean Home discovery refresh.
- **Font Scale `1.3x` Stress Check**: Tested `settings put system font_scale 1.3` on `HomeScreen`; `Recently Played` 2-column grid tiles (`Theerame`, `Tum Se Hi`, `Kun Faya K...`), `Quick Picks` (`Galatta`, `RANJHA RANJHA`), and `Sign in to YouTube Music` banner adapted cleanly with zero vertical overlap (`38_home_font13.png`).

## 3. UI/UX Observations Logged (Non-Blocking & Fixed)

1. **[FIXED] Soft Keyboard Covering `FullPlayerSheet` on Search Playback**: Opening `FullPlayerSheet` directly from Search left the IME visible (`22_lyrics_hindi.png`). Fixed via `MainScreen.kt` `LaunchedEffect(isFullPlayerVisible, isOnboardingVisible)` calling `focusManager.clearFocus(force = true)` and `keyboardController?.hide()`; verified `mInputShown=false`.
2. **[FIXED] `Music Preferences` Artist Grid Bottom Padding**: Added `bottom = 20.dp` grid content padding in `MusicOnboardingScreen.kt` to prevent bottom-row artist text from crowding above footer CTA.
3. **[MINOR / OBSERVED] System 3-Button Navigation Bar Scrim Overlap (`QueueSheet`)**: When Vivo 3-button system nav bar (`= O <`) is enabled, translucent system bar slightly overlays bottom row behind `QueueSheet` (`11_queue_sheet.png`). Kept as documented low-priority visual inset note.
4. **[MINOR / OBSERVED] Step 1 Language Chip Width Growth**: Selecting a chip appends its checkmark badge inline, slightly widening the chip horizontally in `FlowRow`.
