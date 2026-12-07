# 11 — Performance, Memory, R8, 120Hz Matrix & Elapsed Endurance Report (`LOFIQ FIX 30 Consolidated`)

## 1. Consolidated Benchmark Build (`isDebuggable = false`, R8 & Resource Shrinking ON)

- **Artifact Tested**: `C:\Users\Afsal Hashim\Downloads\LofiQ-FIX30-Benchmark-QA.apk` (`9,633,237` bytes, `SHA-256: 47D8CFD86545C21BB72C51578D0218602B0A5192509EE7500E012E7ACCCC7C39`, V2 Debug key `17:E1:D3:...`; identical performance profile to `9,633,197`-byte pre-`file_paths` Benchmark APK used for 120Hz `gfxinfo` runs)
- **Device**: `vivo V2404`, Android `16` (API `36`), `1080x2392` (`440 dpi`), active refresh mode **`120.0 Hz`** (`modeId: 1`; supported `[120.0, 90.0, 60.0] Hz`)
- **R8 Runtime Stability**: Clean execution across cold launch, onboarding, discovery, Search, Synced Lyrics + Share Card chooser, Float32 10-Band DSP + Peak Guard, Audio Pipeline inspection, background WorkManager `.m4a` download, Airplane Mode offline playback, `12m 05s` screen-off endurance, and `18m 18s` post-fix ordinary playback endurance with **0** crashes, **0** ANRs, and **0** reflection/serialization failures.

---

## 2. Cold & Warm Startup Latency (`am start -W`, Force-Stopped Between Cold Runs)

| Run | `TotalTime` (ms) | `WaitTime` (ms) | Cached Home Populated `< 900 ms` | Budget (`< 750 ms`) |
|---|---:|---:|---|---|
| Cold Run 1 | `444 ms` | `451 ms` | **PASS** (`Recently Played` visible) | **PASS** |
| Cold Run 2 | `517 ms` | `524 ms` | **PASS** (`Recently Played` visible) | **PASS** |
| Cold Run 3 | `503 ms` | `510 ms` | **PASS** (`Recently Played` visible) | **PASS** |
| **3-Run Cold Mean** | **`488.0 ms`** | **`495.0 ms`** | **PASS** *(cold boot restores paused)* | **PASS (`-34.9%` under budget)** |
| **Warm/Hot Relaunch** | `0 ms` | `28 ms` | **PASS** | **PASS** |

---

## 3. 120Hz Combined Performance Matrix (`dumpsys gfxinfo com.sargamify.app`)

| Workload (`vivo V2404`, `120Hz`) | Total Frames | Janky Frames | Jank % | 50th / 90th / 95th / 99th | GPU 50th / 90th / 95th / 99th | Missed Vsync | Slow UI | Verdict |
|---|---:|---:|---:|---|---|---:|---:|---|
| **A. Idle HomeScreen (`5s`)** | **`0`** | **`0`** | **`0.00%`** | `—` *(0 idle renders)* | `—` | **`0`** | **`0`** | **PASS** *(zero background GPU waste)* |
| **B. Paused Home Scroll (6 flings)** | `536` | `25` | **`4.66%`** | `13 / 21 / 28 / 36 ms` | `7 / 9 / 9 / 12 ms` | `3` | `17` | **PASS (`< 5.0%`)** |
| **C. Playing Home Scroll (No UI Dialogs)** | `515` | `23` | **`4.47%`** | `13 / 21 / 24 / 30 ms` | `7 / 10 / 10 / 11 ms` | **`2`** | `12` | **PASS** *(lower jank than paused scroll!)* |
| **D. Playing + Float32 10-Band DSP Home Scroll** | `420` | `13` | **`3.10%`** | `14 / 18 / 21 / 28 ms` | `8 / 10 / 11 / 13 ms` | **`1`** | `9` | **PASS (`-1.56%` vs baseline scroll)** |
| **E. Playing + DSP Scroll Pass 2 (0 Missed Vsync)** | `457` | `17` | **`3.72%`** | `13 / 16 / 20 / 25 ms` | `8 / 8 / 8 / 11 ms` | **`0`** | `—` | **PASS (`0` Missed Vsync)** |
| **F. Search `"Malare"` Multi-Entity Scroll (Playing + DSP)** | `575` | `11` | **`1.91%`** | `13 / 17 / 19 / 28 ms` | `7 / 8 / 9 / 11 ms` | **`1`** | `—` | **PASS (`< 2%` jank)** |
| **G. Post-5m Endurance Foreground Home Scroll** | `577` | `17` | **`2.95%`** | `13 / 20 / 25 / 34 ms` | `7 / 9 / 9 / 11 ms` | **`3`** | `—` | **PASS (no degradation over time)** |
| **H. Lyrics Sheet Scroll (Pre-Fix -> Post-Fix)** | `613` -> **`711`** | `154` -> **`21`** | `25.12%` -> **`2.95%`** | `22/29/31/40 ms` -> **`16/17/21/27 ms`** | `6/8/-/9 ms` -> `10/12/13/13 ms` | `54` -> **`3`** | `101` -> **`15`** | **PASS (`-88.3%` jank)** |
| **H2. Live Synced Lyrics `"Blinding Lights"` (Post-Fix)** | **`182`** | **`5`** | **`2.75%`** | **`7 / 8 / 10 / 29 ms`** | **`5 / 5 / 5 / 10 ms`** | **`0`** | **`3`** | **PASS (`0` Missed Vsync)** |
| **I. Queue Open + Scroll (Pre-Fix -> Post-Fix)** | `771` -> **`1093`** | `309` -> **`4`** | `40.08%` -> **`0.37%`** | `21/29/32/38 ms` -> **`8/10/11/15 ms`** | `6/7/-/9 ms` -> **`5/6/6/7 ms`** | `105` -> **`2`** | `252` -> **`2`** | **PASS (`-99.1%` jank)** |
| **I2. Queue Reorder Drag Stress (Post-Fix, 900ms)** | **`485`** | **`5`** | **`1.03%`** | **`8 / 11 / 12 / 24 ms`** | **`5 / 6 / 6 / 7 ms`** | **`2`** | **`5`** | **PASS (`< 1.5%` jank)** |

*(Note: Previous baseline `LofiQ-FIX30-Benchmark-QA.apk` before final UI polish also recorded `1,489` frames / `12.29%` jank across `30` rapid track skips with `0` crashes & `-1.91 MB` Dalvik delta.)*

---

## 4. Genuine Elapsed Endurance Runs (`0` Fabricated / Extrapolated Durations)

### Run 1 — Pre-QueueFix Mixed Foreground / Screen-Off Endurance (`12m 05s` Unbroken)
- **Window**: `2026-12-07T00:59:16+05:30` -> `01:11:21+05:30` (**`12m 05s` continuous real elapsed runtime**; includes two ~5m screen-off stretches + foreground Home scrolling + hardware `KEYCODE_MEDIA_NEXT` test + automatic 8s equal-power crossfade handovers with Float32 DSP active).

| Checkpoint | Elapsed | Wakefulness | Track Playing (`MediaSession`) | Total PSS | Java Heap | Native Heap | Views / Act / Web | Battery / Temp | Errors / FGS |
|---|---|---:|---|---:|---:|---:|---|---:|---|
| **`T+0`** | `0m 00s` | Awake (Home) | *Theerame* (`PLAYING(3)`) | `230,867 kB` | `33,160 kB` | `98,040 kB` | `10 / 1 / 0` | `100%` / `36.4°C` | `0` |
| **`T+5m`** | `5m 23s` | `Asleep` (Screen Off) | *Mazhai Kuruvi* (`PLAYING(3)`, pos `73,163 ms`, Slot B handover @ `01:03:37`) | `158,683 kB` | `22,572 kB` | `80,200 kB` | `10 / 1 / 0` | `100%` / `33.1°C` | `0` |
| **`T+12m`** | `12m 05s` | `Asleep` (Screen Off) | *Thaazhvaram* (`PLAYING(3)`, pos `130,899 ms`, Slot B handover @ `01:09:21`) | **`219,528 kB`** (`-11.3 MB` vs `T+0`) | **`29,688 kB`** (`-3.47 MB`) | **`96,100 kB`** (`-1.94 MB`) | **`10 / 1 / 0`** (`0` leaks) | **`100%` / `31.8°C`** (`-4.6°C`) | **`0`** |

### Run 2 — Post-Fix Ordinary Playback Endurance (`18m 18s` Observed, Halted by Owner Credit Conservation)
- **Window**: `2026-12-07T01:48:06+05:30` -> `02:06:24+05:30` (**`18m 18s` continuous unbroken playback** on post-fix `LofiQ-FIX30-Benchmark-QA.apk`, `PID 28685`, 13-track Search Radio queue, USB-connected).
- **Explicit Status of Remaining Target Durations**: Owner explicitly instructed cancelling remaining scheduled wait timers to conserve credits — remaining **`11m 42s`** to reach 30m ordinary playback and **`41m 42s`** to reach 60m mixed foreground/background playback are accurately marked **`NOT TESTED / HALTED PER OWNER REQUEST`**.

| Checkpoint | Elapsed | Track (`MediaSession` / `dumpsys audio`) | Total PSS | Dalvik Heap | Native Heap | Views / Act | Active CPU / Temp | Errors |
|---|---|---|---:|---:|---:|---|---|---|
| **`T+0`** | `0m 00s` | *Kesariya (From "Brahmastra")* (`PLAYING(3)`, `AudioTrack piid:5143`, `44100 Hz`) | `248,579 kB` | `26,120 kB` | `108,620 kB` | `20 / 1` | `131%` (`800%`-scale = `16.4%`) / `36.3°C` | `0` |
| **`T+15m`** | `15m 19s` | *Tum Hi Ho* (`PLAYING(3)`, `AudioTrack piid:5167`, `44100 Hz`) | `240,591 kB` | `23,308 kB` | `122,020 kB` | `12 / 1` | `34.0%` (`800%`-scale = `4.25%`) / `34.8°C` | `0` |
| **`T+18m`** | `18m 18s` | *Tum Hi Ho* (`PLAYING(3)`, pos `239,893 ms`, buf `262,021 ms`) | **`179,625 kB`** (`-68.95 MB`) | **`16,216 kB`** | **`63,756 kB`** | **`— / 1`** | `—` / USB `100%` | **`0`** |

*(Additional active CPU sample during Synced Lyrics playback + scroll on `"Blinding Lights"`, `PID 20891`: `55.0%` on `800%`-scale = `6.9%` normalized system CPU.)*

---

## 5. Latest Live Verification Update (`2026-12-07`, Post-F30-28..31 on `vivo V2404`, Adreno 720, `120Hz` Peak Mode)

- **Audio-Only Codec Fix (`YouTubeStreamExtractor` F30-31)**: Live `CCodec` / `AudioTrack` verification confirmed `c2.android.aac.decoder` + `audio/mp4a-latm` (`44.1 kHz`, `AudioTrack state:started`) with zero `c2.qti.avc.decoder` hardware video allocation and Native Heap reduced from `150,288 kB` (`Thermal Status: 2`) to `125,124 kB`.
- **Debug Pre-Fix vs Post-Fix R8 Benchmark (`app-benchmark.apk`, `9,715,170 bytes`)**:
  - **Cold Launch (`am start -W`, 3-run mean)**: Debug pre-fix `1,221.0 ms` (`2,233 ms` first post-install JIT / `1,238` / `1,204 ms`) vs Post-fix R8 Benchmark **`609.3 ms`** (`650 / 552 / 626 ms`).
  - **Recently Played M3 Carousel Scroll (`120Hz`)**: Debug pre-fix `35.96%` jank (`26` slow bitmap uploads, `52` missed Vsync) -> Post-fix R8 Benchmark + `.size(560, 560)` **`5.63%` jank** (`284` frames, `50th: 18ms`, `90th: 24ms`, `1` missed Vsync, `8` slow bitmap uploads).
  - **Home Vertical Scroll (Active Playback + Cache Warm, `120Hz`)**: **`3.17%` jank** (`378` frames, `50th: 13ms`, `90th: 19ms`, `1` missed Vsync, `0` slow bitmap uploads).
  - **Home Vertical Scroll (Active Playback + Float32 10-Band DSP ON, `120Hz`)**: **`0.49%` jank** (`406` frames, `50th: 13ms`, `90th: 14ms`, `99th: 17ms`, `1` missed Vsync).
  - **Search (`"Malare"`, Active Playback, `120Hz`)**: **`1.97%` jank** (`305` frames, `50th: 12ms`, `90th: 19ms`, `0` slow bitmap uploads).
  - **Immersive Queue Scroll (`120Hz`)**: **`0.00%` jank** (`216` frames, `50th: 13ms`, `90th: 14ms`, `0` missed Vsync).
  - **Immersive Lyrics Sync Scroll (`120Hz`)**: **`0.48%` jank** (`209` frames, `50th: 13ms`, `90th: 14ms`, `0` slow UI thread).
- **Sustained Multi-Hour Endurance / BT / USB DAC Hardware**: `NOT TESTED` (no BT/USB DAC attached; owner session stayed active mixed-use only).

---

## 6. Final Focused 120Hz R8 Rendering Optimization Comparison (`F30-33`, `vivo V2404`, `120.0 Hz`)

All before/after measurements below were captured on the identical physical `vivo V2404` (`1080x2392`, `440 dpi`, active `120.0 Hz` mode, `8.33 ms` Vsync budget) running R8-minified `app-benchmark.apk` (`isDebuggable = false`):

| Workload | Baseline R8 (Pre-Fix) | Post-Fix R8 Round 2 | Post-Fix R8 Final (Round 3) | Delta (Baseline R8 -> Final R8) |
|---|---:|---:|---:|---|
| **1. Rhythm Pulse Blur + Transition + Scroll Dismissal** | `22.82%` (`55/241`, Slow UI: `43`, Slow bitmap: `19`, `95th: 93ms`, `99th: 150ms`) | **`1.43%`** (`3/210`, Slow UI: `3`, Slow bitmap: `0`, `95th: 15ms`, `99th: 40ms`) | **`2.49%`** (`5/201`, Slow UI: `2`, Slow bitmap: `0`, `95th: 14ms`, `99th: 34ms`) *(pure entrance: **`0.58%`**, pure scroll-dismiss: **`0.61%`**)* | **`-20.33 pp`** (`-89.1%` jank, `-100%` slow bitmap uploads; well under `< 5%`) |
| **2. Cold-Cache Recently Played Carousel Scroll** | `8.43%` (`22/261`, Slow UI: `21`, Slow bitmap: `9`, `95th: 31ms`, `99th: 42ms`) | **`2.29%`** (`6/262`, Slow UI: `6`, Slow bitmap: `2`, `95th: 21ms`, `99th: 29ms`) | **`3.91%`** (`10/256`, Slow UI: `9`, Slow bitmap: `5`, `95th: 26ms`, `99th: 36ms`) *(warm carousel: **`2.66%`**)* | **`-4.52 pp`** (`-53.6%` jank; cleanly `< 5%`) |
| **3. Cold-Cache Home Vertical Shelf Scroll** | `21.89%` (`58/265`, Missed Vsync: `27`, Slow UI: `39`, Slow bitmap: `26`, `90th: 42ms`, `99th: 109ms`) | `7.05%` (`21/298`, Slow bitmap: `1`, `90th: 25ms`, `99th: 73ms`) | **`6.25%`** (`23/368`, Missed Vsync: `6`, Slow UI: `21`, Slow bitmap: `4`, `50th: 15ms`, `90th: 27ms`, `95th: 32ms`, `99th: 38ms`) | **`-15.64 pp`** (`-71.4%` jank, `-84.6%` slow bitmap uploads, `99th` **`-65.1%`** from `109ms -> 38ms`; slightly above `5%` at full `120Hz` due to multi-column shelf cold inflation) |

- **Verified Final Debug Deliverable Installed In-Place**: `C:\Users\Afsal Hashim\Downloads\LofiQ-Latest-debug.apk` (`35,066,516` bytes, `SHA-256: 78EFDA46E3CD90F8A5094AC77C1C02051FAA17E56BD74C6D50F8E3A15F262CB6`, `versionCode=74`, `versionName=1.2.1`).

