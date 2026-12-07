# 05 — Smart Playing Queue & Strict Language Lock QA (`LOFIQ FIX 30`)

## 1. Live Malayalam Session Strict Language Lock Verification

Started playback directly from **Malayalam** track *Theerame* (*Sushin Shyam, K. S. Chithra & Sooraj Santhosh*) while multi-language user onboarding preferences (`Malayalam`, `Tamil`, `English`) AND Udit Narayan / A.R. Rahman preferences were active:

| Queue Slot | Track Title | Artist | Verified Language / Eligibility |
|---|---|---|---|
| **NOW PLAYING** | *Theerame* | Sushin Shyam, K. S. Chithra & Sooraj Santhosh | Malayalam vocal soundtrack (Seed) |
| **UP NEXT #1** | *Thaniye* | Sooraj Santhosh | Malayalam vocal (Clean) |
| **UP NEXT #2** | *Vaanam* | Vidyasagar, K.S. Harisankar & Rajeev Nair | Malayalam vocal (Clean) |
| **UP NEXT #3** | *Kadukittu Varuthoru (Version, 01)* | Alex Paul, M.G. Sreekumar, Sangeeta Prabhu | Malayalam vocal (Clean) |
| **UP NEXT #4** | *Jeevana* | KS Harisankar | Malayalam vocal (Clean) |
| **UP NEXT #5** | *Oru Mezhuthiriyude* | Shahabaz Aman, Mridula | Malayalam vocal (Clean) |
| **UP NEXT #6** | *Himagirinirakal* | Perumbavoor G. Raveendranath & M.G. Sreekumar | Malayalam vocal (Clean) |
| **UP NEXT #7** | *Nilavinte Neelabhasma* | M. G. Sreekumar | Malayalam vocal (Clean) |

- **Result**: **100% pure Malayalam vocal queue** (`12` upcoming smart discovery items). Despite Tamil/English being active in `Music Preferences` and `A.R. Rahman` selected, **zero** Hindi, Tamil, English, BGM, or instrumental-only tracks drifted into the session queue.

## 2. Live Hindi Session Lock & Multi-Skip Queue Continuity Verification

Started *Kun Faya Kun* (`A.R. Rahman, Javed Ali & Mohit Chauhan`, `Search Radio` `13` tracks) and ran hardware skip testing (`KEYCODE_MEDIA_NEXT`) + 30-skip stress churn:
- **Upcoming Queue Observed**: *Tum Tak (From "Raanjhanaa")* -> *Chaiyya Chaiyya from "Dil Se"* -> *Tum Se Hi* (*Jab We Met*) -> *Raanjhan* (*Parampara Tandon*) -> *Dilruba Dilnasheen* (*Rito Riba*) -> *Melody* (*Abhijit Vaghani*).
- **Strict Language Lock**: Remained locked on Hindi vocal music across all skips without leaking Malayalam or Tamil despite Malayalam being the primary onboarding language (`AGENTS.md` Rule #17).

## 3. Queue Controls, Persistence & Edge Cases

- **`QueueSheet` Controls**: `Smart Autoplay` toggle switch, `Clear Upcoming`, per-track `Options`, drag `Reorder track` handle, and `Close Queue` button all verified.
- **Cold-Boot Snapshot Restoration**: Verified across process kill + app upgrade (`LofiQ-FIX30-Latest-debug.apk` -> `Final-QA-debug` -> `Benchmark-QA`): queue and current track restored intact cleanly in paused (`isPlaying=false`) state.
- **Defect Note Observed (`QueueSheet` Back Dismissal)**: During swiping inside `QueueSheet` (`ModalBottomSheet`), one `keyevent 4` press did not close `QueueSheet` until explicit `Close Queue` (`X`) button was tapped (`task-7889`). Tracked in Defect Log as minor ModalBottomSheet gesture-focus interaction item.
- **Automated Regression Verification**: All unit suites (`Fix18QueueAccuracyAndLanguageLockTest`, `Fix22QueueAndStreamIdentityHardeningTest`, `SmartQueueManagementTest`, `QueueReorderTest`) passed in `:app:testDebugUnitTest` and `:app:testReleaseUnitTest`. Note: the 2 `@Ignore`d live network audit tests in `LiveQueueRecommendationAuditTest` remained skipped in standard non-live Gradle test execution.
