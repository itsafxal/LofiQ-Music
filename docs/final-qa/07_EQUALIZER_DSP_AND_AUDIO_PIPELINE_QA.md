# 07 — Equalizer, Float32 DSP, ReplayGain & Audio Pipeline QA (`LOFIQ FIX 30`)

## 1. Equalizer & Float32 DSP Chain Verification (`vivo V2404`)

- **UI & Engine Inspection**:
  - `Equalizer & DSP` displays active architecture & slot header: `10-Band Float32 DSP • Slot A`.
  - Presets verified: `Flat`, `Bass Boost`, `Deep Bass`, `Vocal`, `Rock`...
  - Switching Equalizer ON and selecting `Bass Boost` immediately updated the filter target curve (`31 Hz: +6 dB`, `62 Hz: +5 dB`, `125 Hz: +3 dB`, `250 Hz: +2 dB`, `500 Hz: 0 dB`) and activated headroom protection: **`Peak Guard Triggered (Soft Limiter Active)`**.
  - Verified rotary controls: `Bass Boost (0%..)` and `Stereo Width (0% (M/S))`, plus `Preamp +0.0 dB / Unity / Cut (+0.0 dB)`.
  - Verified ReplayGain selector (`Off`, `Track Gain`, `Album Gain`): selecting `Track Gain` on untagged streaming audio (*Kun Faya Kun*) honestly surfaced **`Track Gain: Unavailable (No ReplayGain tags)`**.
- **Defect Found & Fixed**:
  - `EqualizerBottomSheet.kt` master `GlassSwitch` lacked `contentDescription` (`desc=''` in UIA hierarchy). Fixed (`contentDescription = "Enable Equalizer"` matching `EqualizerScreen.kt`) and guarded via `Fix30DeviceDefectRegressionTest`.

## 2. Live Audio Pipeline Signal Path Inspector Verification (`AudioPipelineDialog`)

| Tested Track / Slot | Source & Stream Metadata | Decoder & Resampler Inspection | Truthfulness Gate (`AGENTS.md` #6) |
|---|---|---|---|
| *Theerame* (`Slot A`) | `Source: JioSaavn` · `AAC-LC` · `MPEG-4 Audio (m4a)` · `Compression: Lossy` · `Bit Depth: Lossy (N/A)` · `44.1 kHz` · `320 kbps` · `Requested: HIGH` · `Stereo` | `Active Slot: Slot A` · `c2.android.aac.decoder` · `Software (Platform)` · `PCM Rate: 44.1 kHz` · `Init Time: 141 ms` · `Renderer State: Active` | `Format: Unknown` honestly reported when unverified (zero fabricated `"16-bit PCM"` / `"Hi-Fi"` claims) |
| *Tum Tak* (`Slot B` after `NEXT` handover) | `Source: YouTube` · `AAC-LC` · `MPEG-4 Audio (m4a)` · `Lossy` · `44.1 kHz` · `~169 kbps (Est.)` · `Requested: HIGH` · `Stereo` | `Active Slot: Slot B` · `PCM Rate: 44.1 kHz` · `I/O Rate: 44.1 kHz → 48 kHz` | `Decoder Name: —`, `Decoder Type: Unknown`, `Format: Unknown` honestly reported without fabrication; playback stayed uninterrupted when opening dialog |

## 3. Hardware & Ear-Check Boundaries (`NOT TESTED`)

- Bluetooth A2DP/LDAC/SBC/LE Audio codecs, USB-C DAC exclusive caps, wired headset unplug (`ACTION_AUDIO_BECOMING_NOISY`), telephony SCO isolation, and human audible quality/clipping ear checks require physical external audio peripherals / human listening (`NOT TESTED` in automated USB ADB session).
