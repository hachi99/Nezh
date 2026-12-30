# Nezh Cast — automated test matrix

The automated side of Nezh Cast's tests: what each suite covers, where it runs, its last recorded result and its state. The physical battery is `hardware-battery.md` (the one reference for real devices); this matrix never repeats its tests and only points to them (column "Physical").

Created: 2026-12-23, from an inventory of every Cast test file and the recorded results in `stage6r-b1-design.md`, `stage7-d1-d2-fix-design.md` and `stage7-incident-investigation.md`.

## 0. Rules

**States** (the same six words as the battery):

| State | Meaning here |
|---|---|
| PASS | Run on the current working tree (after its last code change) in that environment, with the run named |
| FAIL | Run and failed; the failure is named |
| NEEDS_RETEST | Passed in a recorded run, but code changed after that run |
| PENDING | No recorded run in that environment |
| BLOCKED | Cannot run until the named condition is met |
| NOT_APPLICABLE | Does not run there by design (the reason is given) |

No state is inferred: a suite is PASS only for a run that is recorded. An emulator result is never a physical validation.

**Environments:** JVM (`./gradlew :app:testDebugUnitTest`), emulators `Nezh_API_23`, `Nezh_API_29`, `Medium_Phone_API_37.0` (one at a time; no Gradle while they run; CLAUDE.md §9). The Moto G7 Plus, `cine` and `traidor` appear only in `hardware-battery.md`.

**Steps, for every row:**
- JVM: `./gradlew :app:testDebugUnitTest --tests "<class>"`.
- Instrumented: build both APKs (`:app:assembleDebug :app:assembleDebugAndroidTest`), install them with `adb -s emulator-5554 install -r -g`, then `adb -s emulator-5554 shell am instrument -w -r -e listener com.nezhlabs.nezh.playback.PlaybackSessionIsolation -e class <class> com.nezhlabs.nezh.test/androidx.test.runner.AndroidJUnitRunner`. On API 37, wait 60 s after boot (startup ANRs were seen otherwise, `stage7-incident-investigation.md` 2026-12-22).
- Preconditions: none beyond these, unless the row says so. Every instrumented test starts without a saved session (the listener).

**Evidence:** the `am instrument` output (`OK (n tests)` or the failures), kept under `app/build/<run>/`; for JVM, `app/build/test-results/testDebugUnitTest/`.

**Gate:** rows marked **gate** run on the exact Debug build of a physical session before that session (`hardware-battery.md` §0c, step 2).

**Last code change at the time of writing:** 2026-12-29: command answers, on-demand status recovery after a silent reconnection, seek bounds and D8's reason (§11). Before it: 2026-12-23 (H1–H4 and F; the isolated ALAC → FLAC VERBATIM package). Instrumented runs recorded before 2026-12-29 are NEEDS_RETEST unless §11 ran them again.

## 1. Connection and sessions

| ID | Description | Component | Env. | Expected | Last recorded run | State | Physical | Refs |
|---|---|---|---|---|---|---|---|---|
| AT-SES-01 **gate** | `GatewayCoreTest` (43): route chosen → connect; session generations; failed start; D6 end-before-start; D7 stop while connecting and its late callbacks; abandoned sessions (2A); volume; defect C start failure while live; media commands' answers handed on with their load and gen; the SDK's reading of an end (2026-12-29) | `castgateway/GatewayCore` (SDK replaced) | JVM | 43/43 | JVM 849/0 (2026-12-29) | PASS | HB-6, HB-7, HB-CA-2 | D6, D7, 2A, C |
| AT-SES-02 **gate** | `CastGatewayTest` (12): the real gateway with no receiver: nothing of Cast before use, chooser and discovery lifetime, no wake lock/job/alarm/thread left, recreation, D6/D7 against the real SDK | `castgateway/CastGateway` | API 23, 29, 37 | 12/12 (one `assumeTrue`: Cast available) | 12/12 on 23, 29 and 37 (2026-12-29, §11) | PASS | HB-UI-a, HB-DISC-1 | S6, D6, D7 |
| AT-SES-03 | `RemoteIdentityTest` (10): content ids per process, entry and load; generations adopted only when newer | `playback/cast/RemoteIdentity` | JVM | 10/10 | JVM 849/0 (2026-12-29) | PASS | — | D3 |
| AT-SES-04 | `CastModeStateTest` (8): the state machine's edges (design §6.1) | `CastModeState` | JVM | 8/8 | JVM 849/0 (2026-12-29) | PASS | — | §6.1 |
| AT-SES-05 | `LocalReturnTest` (26): the return matrix and positions, transfer failures, D2 | `LocalReturn` | JVM | 26/26 | JVM 849/0 (2026-12-29) | PASS | HB-UI-e, HB-11a | D2, §6.3 |
| AT-SES-06 | `NezhCastRequirementsTest` (4): Cast options Nezh needs; other receivers refused; SDK session and notification off | `castgateway` | JVM | 4/4 | JVM 849/0 (2026-12-29) | PASS | — | S6 |
| AT-SES-07 | `CastTranslationTest` (9): SDK states and idle reasons → Nezh's; command answers (accepted, failed, indeterminate, superseded) and end reasons (2026-12-29) | `castgateway` | JVM | 9/9 | JVM 849/0 (2026-12-29) | PASS | — | §6.3 |
| AT-SES-08 **gate** | `CastRemoteModeTest`, return and involuntary groups (12): confirmed and unconfirmed stops, suspension and resume, session ended while playing/paused/loading, server that does not start | `PlaybackService` + `CastModeController` with FakeCastLink | API 23, 29, 37 | All pass | `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-11a, HB-F2 | §6.3, D2 |
| AT-SES-09 **gate** | `CastRemoteModeTest`, generations and 2026-12-21 findings (13): `gen_*`, `f7_*`, `f2a/b/c_*`, `c2_*`, `d2a/c_*`, `point8_*` | Same | API 23, 29, 37 | All pass | Same run | PASS | HB-F2, HB-F2C, HB-F7 | findings 2A–2C, 7, 8 |
| AT-SES-10 **gate** | `CastRemoteModeTest`, defects A and C (5): a load lost to a suspension is sent once after the resume; a start failure while live returns local paused | Same | API 23, 29, 37 | 5/5 | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11); before: «the five new tests 3/3» (`stage7-incident-investigation.md`, 2026-12-23) | PASS | HB-CA-1, HB-CA-2 | A, C |
| AT-SES-11 | `SessionSwapSpikeTest` (4), `ServiceSwapSpikeTest` (1): S1 spikes: controller through player swaps, idle model, no own timers, no focus or wake lock | Media3 session swap | API 23, 29, 37 | All pass | None found in the stage 7 docs | PENDING | — | S1, §10 |

**Without automated coverage:** discovery of a real receiver, a second sender taking the receiver (HB-F8b), the SDK's real reason codes on the Moto (HB-1.5-1).

## 2. Playback and queue

| ID | Description | Component | Env. | Expected | Last recorded run | State | Physical | Refs |
|---|---|---|---|---|---|---|---|---|
| AT-PLY-01 **gate** | `CastRemoteModeTest`, core transport and queue (14): stop local then load; play/pause/seek to the receiver; next in shuffle order; repeat one/all/off; play-next block; empty queue ends casting; stale events dropped | `PlaybackService` remote mode | API 23, 29, 37 | All pass | `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-1, HB-Q-1, HB-Q-2 | §5 |
| AT-PLY-02 | `RemoteTrackRulesTest` (11): next entry, repeat, sleep-timer end of song, idle reasons, previous near the start, queue edits that keep or change the remote entry, removing the loading entry | `RemoteTrackRules` | JVM | 11/11 | JVM 849/0 (2026-12-29) | PASS | HB-Q-2, HB-Q-3 | R5 |
| AT-PLY-03 **gate** | `CastRemoteModeTest`, sleep timer and saved session (3) | Same as AT-PLY-01 | API 23, 29, 37 | 3/3 | Same run | PASS | HB-2 | — |
| AT-PLY-04 **gate** | `CastRemoteModeTest`, R2 while suspended (4): queue emptied, refilled or current entry removed during a suspension | Same | API 23, 29, 37 | 4/4 | Same run | PASS | HB-4 (BLOCKED) | R2, §4.2 |
| AT-PLY-05 | `RemoteStatusTest` (11), `SeekCoalescingTest` (3): position estimate; rapid seeks keep the latest; seek targets within 0 and the duration; a load that played past its end; the end reasons that silence D8 (2026-12-29) | `RemoteStatus`, `SeekCoalescing` | JVM | 14/14 | JVM 849/0 (2026-12-29) | PASS | HB-SEEK-1 | — |
| AT-PLY-06 **gate** | `CastRemoteVolumeTest` (6): receiver volume as the session's device volume; set, mute, other controllers, fixed volume, suspended | `PlaybackService` remote volume | API 23, 29, 37 | 6/6 | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-VOL-1 to -6 | point 5 |
| AT-PLY-08 **gate** | `CastRemoteModeTest` `r_*` (9) and `d_*` (1), 2026-12-29: accepted and replaced answers ask nothing; a failed or unknown answer of the current load asks for the status once; an answer of an older load asks nothing; a request without an answer keeps the state; a receiver without the load gets it again where Nezh showed it, with the user's intent; the incident (no FINISHED, silent reconnection): a seek asks at once and reloads from its target, a seek past the end moves the queue on, a pause at the end stays and the next Play moves on; seeks within 0 and the receiver's duration, the queue model untouched | `CastModeController` with FakeCastLink | API 23, 29, 37 | 10/10 | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) (all passed in the first run) | PASS | HB-REC-1, HB-FIN-1, HB-FIN-2 | 2026-12-27 incident |
| AT-PLY-07 **gate** | `CastLoopbackTest` (3): the real `CastDelivery` with a loopback receiver plays, advances and returns local paused after a confirmed stop; D4 reload over a range; a FINISHED lost to a silent drop recovered by the user's seek (2026-12-29) | `CastDelivery` + loopback | API 23, 29, 37 | 3/3 | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-10b | D2, D4 (T1); known intermittent on API 37 |

**Without automated coverage:** moving an entry (a drag or «Subir»/«Bajar», `MOVE_ENTRY`) while casting. Only the rule that a change keeping the remote entry does nothing is tested (`RemoteTrackRulesTest.aChangeThatKeepsTheRemoteEntryDoesNothing`, JVM); no instrumented test sends `MOVE_ENTRY` in remote mode (`a_aQueueMovedDuringTheSuspension…` changes the current entry with `seekTo`, not a move). Physical: HB-Q-2.

## 3. Delivery and seek

| ID | Description | Component | Env. | Expected | Last recorded run | State | Physical | Refs |
|---|---|---|---|---|---|---|---|---|
| AT-DLV-01 | `CastMediaServerTest` (19): GET and HEAD; a single range → 206; range past the end → 416; whole file without positioning; suffix and open ranges (`rangeParsing`); refused tokens and methods; revocation (also mid-transfer); a client leaving mid-transfer; concurrent requests each opening their own file; stop closes the socket; logs without tokens or paths; a file shorter than its declared length logged incomplete | `CastMediaServer`, `HttpRange` | JVM | 19/19 | JVM 849/0 (2026-12-29) | PASS | HB-SEEK-1, HB-CORR-1 | §7.1 |
| AT-DLV-02 | `ContainerSniffTest` (3): container from the first bytes | `CastFormatPolicy` | JVM | 3/3 | JVM 849/0 (2026-12-29) | PASS | — | — |
| AT-DLV-03 **gate** | `LoopbackReceiverTest`, basic (5): each format served and played to the end by Nezh's decoders (FLAC from API 27); a seek past what is loaded asks for a range; a player leaving leaves no file open; stopping the server mid-transfer; revoked track | Server + loopback ExoPlayer + SAF | API 23, 29, 37 | 5/5 | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-SEEK-1 | `stoppingTheServerMidTransfer…` known intermittent on API 29 |
| AT-DLV-04 **gate** | `SafMediaTest` (5): document length, type and positions; extension only in logs; audio stream from the file (ALAC from API 29); missing document; a range of the real document | `SafMedia` | API 23, 29, 37 | 5/5 | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | — | — |
| AT-DLV-05 **gate** | D4 (15): `CastRemoteModeTest.d4_*` (10: one reload from the frozen position, cancelled by play/pause/stop/another song/suspension/end; a second stall fails without a skip) and `LoopbackReceiverTest.d4_*` (5: slow WAV, the `cine` WAV five times, cancelled mid-transfer, server stops mid-transfer, a client that stops reading) | Remote mode, server | API 23, 29, 37 | All pass | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-10a–e, HB-FLV-5 | D4 (open) |
| AT-DLV-06 **gate** | `CastDeliveryAddressTest` (1): after an address change the load is offered and served on the new address | `CastDelivery` | API 23, 29, 37 | 1/1, or skipped where a second loopback address cannot be bound | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-11f | D8 |

**Without automated coverage:** a receiver's own pattern of range requests (physical only: HB-FLV-2, HB-SEEK-1).

## 4. Lifecycle

| ID | Description | Component | Env. | Expected | Last recorded run | State | Physical | Refs |
|---|---|---|---|---|---|---|---|---|
| AT-LIF-01 **gate** | `CastForegroundTest` (7): a paused remote session keeps the foreground service with no screen bound; returning local gives it up; late covers (R1); queue emptied while remote (R2); task removed while paused | `PlaybackService` foreground | API 23, 29, 37 | 7/7 | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-3, HB-5 (BLOCKED), HB-8 (BLOCKED) | D1, R1, R2, L4b |
| AT-LIF-02 **gate** | D8 (16): `CastRemoteModeTest.d8_*` (9, including a real emulator Wi-Fi loss, skipped without wlan IPv4, i.e. API 23, and since 2026-12-29 no notice for `RECEIVER_APP_NOT_RUNNING` or `CASTING_STOPPED`, still one for a lost connection), `LoopbackReceiverTest.d8_*` (3; two skipped below API 24), `ProvisionalPlaybackStateTest` (2), `CastReceiverNoticeUiTest` (2, Compose) | Remote mode, server, notice | API 23, 29, 37 (Compose: 23, 29) | All pass or the named skips | `d8_*` and `LoopbackReceiverTest.d8_*`: in `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11); the three new ones 3/3 per API after a test fix, and `d8_aRealWifiLoss…` on API 29 after an isolated rerun (§11). `ProvisionalPlaybackStateTest` and `CastReceiverNoticeUiTest`: D8 batch of 2026-12-21 | PASS (`d8_*`); NEEDS_RETEST (the other two classes) | HB-11a–f | D8 (open) |
| AT-LIF-03 **gate** | `CastDeviceObserverTest` (5): H4's screen, Doze, battery saver, charger and network lines; receivers and the network callback really unregistered | `CastDeviceObserver` | API 23, 29, 37 | 5/5 (API 23 skips the callback check) | 14/14 ×3 per API (2026-12-23, hdiag4) | NEEDS_RETEST (code changed after: ALAC package only) | HB-H4-1, HB-DOZE-1 | H4 |
| AT-LIF-04 | `LateArtworkGateTest` (7, JVM) and `LateArtworkNotificationProviderTest` (5, instrumented): late covers in remote mode ask for one update | Notification | JVM; API 23, 29, 37 | All pass | JVM 849/0 (2026-12-29); instrumented 14/14 (2026-12-19) | PASS (JVM); NEEDS_RETEST (instr.) | HB-5 | D1, R1 |
| AT-LIF-05 | `ServiceLifetimeDiagnosticTest` a–c (3): the service stops within 10 s after local and remote ends (asserted), and logs `NezhServiceDiag` | `PlaybackService` | API 37 | 3/3 | OK (6 tests: a–c passed, d–f skipped) twice on API 37 (2026-12-29, §11) | PASS | — | S7 |
| AT-LIF-06 | `ServiceLifetimeDiagnosticTest` d–f (3) | Same | — | Only with `nezhDiag=crash` or `leak`: diagnostics, not checks | Skipped by their assumption in the 2026-12-29 runs (not run with `nezhDiag`) | NOT_APPLICABLE | — | — |
| AT-LIF-07 | `CastLabLifecycleTest` (2): the lab opens and closes with no receiver; rotation | `castlab` | API 23, 29, 37 | 2/2 | 2/2 (stage 6-R) | NEEDS_RETEST | — | — |

**Without automated coverage:** delivery under real Doze or battery saver (H4 only logs it), very long pauses and sessions (HB-CA-2, HB-F8, HB-3).

## 5. Compatibility

| ID | Description | Component | Env. | Expected | Last recorded run | State | Physical | Refs |
|---|---|---|---|---|---|---|---|---|
| AT-CMP-01 | `CastFormatPolicyTest` (10): verdict per container and codec against Google's list; FLAC limits; ALAC not listed; log names no file | `CastFormatPolicy` | JVM | 10/10 | JVM 849/0 (2026-12-29) | PASS | HB-F3, HB-FLV-* | — |
| AT-CMP-02 | `RemoteFailuresTest` (12): failure rules (§8), D5 rules, skip conditions | `RemoteFailures` | JVM | 12/12 | JVM 849/0 (2026-12-29) | PASS | HB-F3, HB-F7 | D5 |
| AT-CMP-03 **gate** | `CastRemoteModeTest`, D5 and MediaError deduplication (14) | Remote mode | API 23, 29, 37 | All pass | `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-F3, HB-F7, HB-META-6 | D5 |
| AT-CMP-04 **gate** | `AacObjectTypeTest` (3): AAC object type from `csd-0` | `SafMedia` | API 23, 29, 37 | 3/3 | In `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11) | PASS | HB-F-1 | F |
| AT-CMP-05 | ALAC decoder (local path): `AlacPacketDecoderTest` (15), `AlacDecoderTest` (5): bit-exact against the source PCM; malformed packets only fail as decoding errors | `alacdecoder`, `playback/alac` | JVM | 20/20 | JVM 849/0 (2026-12-29) | PASS | — | ALAC D1, D2, D5 |
| AT-CMP-06 | ALAC → FLAC VERBATIM, JVM (39): `Mp4AlacTrackTest` (22), `FlacVerbatimTest` (6), `AlacFlacConverterTest` (11); see §9 | `playback/cast/alac` (isolated) | JVM | 39/39 | 39/39 (2026-12-23, after MP4-01 to -04 and the sample-rate limit, in a full run of 837/0; before them 29/29 in the 827) | PASS | HB-FLV-* | — |
| AT-CMP-07 | ALAC → FLAC VERBATIM, instrumented: `AlacFlacPlatformDecodeTest` (4): Android's FLAC decoder gives back the source PCM; speed | Same | API 23, 29, 37 | 16-bit sources bit-exact; 24-bit when the output holds 24 bits | API 37 and 29, two runs each: 3 passed and the 24-bit check skipped (16-bit output); API 23: 3 skipped (Android cannot open the project's own FLAC fixture either) (2026-12-23; the same again, two runs per API, after MP4-01 to -04 and the sample-rate limit). 2026-12-29: in the `playback.cast` runs, OK on 37 and 23; on 29 an `OutOfMemoryError` (16 MB heap, the emulator's known state) in the package run, OK (4) in an isolated rerun | PASS on 37 and 29 (16-bit); NOT_APPLICABLE on 23 and for 24 bits | HB-FLV-* | — |

**Without automated coverage:** what a receiver really plays (physical only: HB-F3, HB-FLV-*, HB-10e).

## 6. Diagnostics

| ID | Description | Component | Env. | Expected | Last recorded run | State | Physical | Refs |
|---|---|---|---|---|---|---|---|---|
| AT-DIA-01 | `CastDiagnosticsLogTest` (16): line format, rotation at 2 × 256 KiB, order across threads, full queue, a stalled writer never blocks, killed processes, interrupted rotation; URLs, addresses, tokens, content ids, paths and document ids never reach the file | `CastDiagnosticsLog` | JVM | 16/16 | JVM 849/0 (2026-12-29) | PASS | HB-LOG | point 8 |
| AT-DIA-02 **gate** | `CastDiagnosticsFileTest` (1): a NezhCast line kept in the private file, scrubbed | Same | API 23, 29, 37 | 1/1 | 13/13 with `CastGatewayTest` | NEEDS_RETEST | HB-LOG | point 8 |
| AT-DIA-03 **gate** | H3 export and incident mark: `CastDiagnosticsExportFileTest` (4, JVM), `CastDiagnosticsExportTest` (5, instrumented: header and every kept line in order; failed write logged without the URI; mark with no session; shortcut; cancelled picker) | `NezhCastDiagnosticsActivity` | JVM; API 23, 29, 37 | All pass | JVM 849/0 (2026-12-29); instrumented 14/14 ×3 (hdiag4) | NEEDS_RETEST (instr.) | HB-H3-1 | H3 |
| AT-DIA-04 | `GatewayLogTest` (12): every status, load result, media error, command and command answer (2026-12-29) logged with SDK values apart from Nezh's; no URL, token, address, title or entry | `GatewayLog` | JVM | 12/12 | JVM 849/0 (2026-12-29) | PASS | HB-H1-1 | S7.0 |
| AT-DIA-05 | `SessionContextLogTest` (5, JVM) and `CastReasonCodesProbeTest` (1, instrumented probe that logs) | `GatewayLog` | JVM; API 23, 29, 37 | All pass; the probe logs `reason-codes` | JVM 849/0 (2026-12-29); probe 2026-12-23 | NEEDS_RETEST (instr.) | HB-H1-1, HB-1.5-1 | H1, 1.5 |
| AT-DIA-06 | `RemoteFailureDiagnosisTest` (6): diagnosis categories, logs only; the decision never reads it | `RemoteFailureDiagnosis` | JVM | 6/6 | JVM 849/0 (2026-12-29) | PASS | HB-F-1 | F |
| AT-DIA-07 | `CastLabLogTest` (2) | `castlab` | JVM | 2/2 | JVM 849/0 (2026-12-29) | PASS | — | — |

## 7. UI, metadata and regression

| ID | Description | Component | Env. | Expected | Last recorded run | State | Physical | Refs |
|---|---|---|---|---|---|---|---|---|
| AT-UI-01 | `CastButtonStateTest` (7): button state per session phase | `castgateway` | JVM | 7/7 | JVM 849/0 (2026-12-29) | PASS | HB-UI-c–e | UI 2–4 |
| AT-UI-02 **gate** | `CastNowPlayingButtonTest` (7), `NowPlayingHeaderButtonTest` (3) (Compose); `NezhCastChooserTest` (2, no Compose rule: also on API 37, where stage 6-R recorded «chooser and gateway only» 2/2) | Now Playing Cast UI | API 23, 29 (chooser also 37) | All pass | API 29 and 23: «38/38 and 9/9», sets that hold these classes and other UI tests (`stage6r-b1-design.md`, UI steps 3–5) | NEEDS_RETEST | HB-UI-a–h, HB-F6 | UI 1–4 |
| AT-UI-03 | `CastNowPlayingButtonTest` and `NowPlayingHeaderButtonTest` on API 37 | — | API 37 | — | — | NOT_APPLICABLE (Espresso 3.5.1 fails there, CLAUDE.md §9) | — | — |
| AT-UI-04 | `CastUiScreenshotTest` (2): screenshots for a person; no assertions | Sheet, chooser | API 29 | Files in `app/build/uis/shots/` | Stage 6-R | NEEDS_RETEST | HB-UI-h | UI 5 |
| AT-UI-05 | Metadata: `RemoteMetadataTest` (4, JVM), `CastMusicMetadataTest` (2), `CastRemoteMetadataTest` (8) | Remote metadata and cover | JVM; API 23, 29, 37 | All pass | JVM 849/0 (2026-12-29); `CastRemoteMetadataTest` in `playback.cast` 143 on 23, 29, 37 (2026-12-29, §11); `CastMusicMetadataTest` not run since stage 7 | PASS (JVM, `CastRemoteMetadataTest`); NEEDS_RETEST (`CastMusicMetadataTest`) | HB-META-1–6 | point 4 |
| AT-UI-06 | `CastStringsTest` (1), `DebugStringResourcesTest` (1): every Cast text in both languages | Debug resources | JVM | 2/2 | JVM 849/0 (2026-12-29) | PASS | — | — |
| AT-REG-01 **gate** | Release isolation: `MainCodeHasNoCastSdkTest` (1, JVM); `:app:assembleRelease`; `:app:lintVitalRelease`; the Release APK holds no `gms`, `castgateway` or `mediarouter` entry (`unzip -l app/build/outputs/apk/release/app-release-unsigned.apk`, count 0) | Build | JVM, build | All three | 2026-12-29, after the recovery change: `assembleRelease` OK, `lintVitalRelease` OK, 0 entries; `MainCodeHasNoCastSdkTest` in the 849 | PASS | NOT_APPLICABLE on devices | S6, S8 |
| AT-REG-02 **gate** | `PlaybackSeamsTest` (5): local seams make the same player calls as before | `PlaybackService` | API 23, 29, 37 | 5/5 | No per-API result recorded | PENDING | HB-REG-1 | S4 |
| AT-REG-03 **gate** | Local playback regression: the instrumented `playback` package (local playback, MediaSession, notification) on API 37, and `ui` on API 29 (CLAUDE.md §9) | App | API 37; API 29 | All pass, or only the known intermittents of CLAUDE.md §9 | No full run recorded during stage 7 | PENDING | HB-REG-1, HB-REG-2 | — |
| AT-REG-04 **gate** | Full JVM suite and `:app:lintDebug` (baseline: 12 errors, 51 warnings; new code adds none) | App | JVM | All pass; lint at its baseline | 849/0; `lintDebug` 12 errors, 51 warnings, none in Cast files (2026-12-29) | PASS | — | — |
| AT-REG-05 | No wake locks, jobs, alarms or threads after Cast closes; no focus or wake lock in the idle model | Resources | API 23, 29, 37 | Covered by `closingNezhCastLeavesNoWakeLockJobAlarmOrThread` (AT-SES-02) and `theIdleModelHoldsNeitherAudioFocusNorAWakeLock` (AT-SES-11) | As those rows | As those rows | HB-3 | CLAUDE.md §1 |

## 8. Results of 2026-12-23 (this matrix's own runs)

Filled from the runs of 2026-12-23 after the ALAC → FLAC VERBATIM package was added (§9).

**Command** (one invocation, after the instrumented runs had finished): `./gradlew :app:testDebugUnitTest :app:assembleRelease :app:lintVitalRelease :app:lintDebug --continue -q`. It ended «BUILD FAILED» only because `lintDebug` fails on its known baseline; the JVM results are the XML files in `app/build/test-results/testDebugUnitTest/` (timestamps 2026-12-23 20:46–20:47 UTC); `lintVitalRelease` was run again alone afterwards: BUILD SUCCESSFUL. The Release APK was checked with `unzip -l app/build/outputs/apk/release/app-release-unsigned.apk`.

**Where the 827 JVM tests come from** (counted from those XML files): `src/test` 730, `src/testDebug` 97. By package (prefix `com.nezhlabs.nezh`): `playback.cast` 119, `playback.cast.alac` 29 (new), `playback.alac` 20, `playback` 102, `castgateway` 95, `castlab` 2, `library` 94, `library.artwork` 8, `library.favorites` 4, `library.playlist` 30, `library.playlist.exports` 27, `library.playlist.imports` 107, `ui` 115, `ui.theme` 17, `update` 57, root 1. The previous full run had 798; 798 + 29 new = 827.

**Run today versus historical:** only the rows of this table ran on 2026-12-23 on the current tree. Every other "Last recorded run" in this matrix is historical and comes from the cited document.

| Run | Result | State it gives |
|---|---|---|
| JVM, full suite (`:app:testDebugUnitTest`) | 827 tests, 0 failures, 0 skipped | Every JVM row: PASS |
| `:app:lintDebug` | 12 errors, 51 warnings: the known baseline; none in the new files | AT-REG-04: PASS |
| `:app:assembleRelease`, `:app:lintVitalRelease`, Release APK entries | OK, OK, 0 `gms`/`castgateway`/`mediarouter` | AT-REG-01: PASS |
| `AlacFlacPlatformDecodeTest` (two runs per API, `app/build/alacflac/`) | API 37 and 29: OK (4 tests) ×2; the 16-bit stereo and mono sources come back bit-exact through `MediaExtractor` (which hands out `audio/raw` on both); the 24-bit check is skipped: the extractor gives 16-bit PCM. API 23: OK (4 tests) ×2 with 3 skips: the extractor does not open the project's own `flac_untagged.flac` either ("Failed to instantiate extractor"); the speed test passes | AT-CMP-07 |

Instrumented Cast suites were **not** run again on this tree: their rows stay NEEDS_RETEST or PENDING as written; the gate (§0) runs them on the build of the physical session.

Conversion speed (`conversionSpeedOnThisDevice`, 5 conversions after 2 warm-ups; emulators on the build PC, not phones):

| API | 16/44.1 stereo, 4.0 s of audio | 24/96 stereo, 3.0 s of audio | Seek to a byte + first byte |
|---|---|---|---|
| 37 | 48–190 ms (21–82× real time) | 72–418 ms (7–42×) | 2.0–9.7 ms |
| 29 | 38–116 ms (34–105×) | 71–172 ms (17–42×) | 2.3–13.9 ms |
| 23 | 69–92 ms (43–58×) | 148–186 ms (16–20×) | 2.8–5.5 ms |

Each range covers four runs per API: two from the first invocation (its decoding checks failed for the reason above; its speed test passed) and two from the second.

## 9. ALAC → FLAC VERBATIM (isolated; not used by delivery)

Package `playback/cast/alac`: `Mp4AlacTrack.kt` (MP4 sample tables, exact edit list), `FlacVerbatim.kt` (layout and frame writer), `AlacFlacStream.kt` (`AlacFlacConverter`: the FLAC file as arithmetic, readable from any byte). No other code calls it; `CastDelivery`, `CastMediaServer`, `PlaybackService` and local playback are unchanged. Integration waits for HB-FLV-1 to -4 (`hardware-battery.md` §3b).

| Test | What it checks |
|---|---|
| `Mp4AlacTrackTest` | The fixtures' tables read as they are (cookie, offsets, durations, `packetAt`); moov after mdat; several stsc entries; co64 offsets past 4 GiB; version 1 boxes and QuickTime sound descriptions v1/v2; fixed packet size; packets of different durations; a leading trim and a shorter edit cut at exact frames; an edit within one movie tick of the end; packets split over two mdat boxes; movie timescales 1 and 2^32 − 1 and a media timescale of 2^31 − 1; refusals: two edits, an empty edit, rate ≠ 1, an edit after the media, a non-integer edit, an edit past the media, truncated files, stts/stsz disagreement, two ALAC tracks, a media timescale other than the sample rate, no moov, a 20-bit cookie; mvhd and mdhd cut at every boundary of the fields read (0, 1, 3, 4, 12/20, 15/23 bytes; 16/24 accepted) or of version 2 and 255; a cut box followed by one whose size field would have passed for its timescale; an edit whose comparison with the end passes 2^64 (it wrapped in Long arithmetic); a duration too long for 64 bits; packets onto the moov, ftyp, an mdat header, the free gap, across into the next box or a second mdat's header, and past the end of the file; 1500 random damages to the moov only ever fail as a refusal or a read error |
| `FlacVerbatimTest` | CRC-8 and CRC-16 standard check values and a bit-by-bit implementation; frame-number lengths; offsets = sum of frame sizes and every byte finds its frame; the lengths of the Python fixtures VLC's libFLAC accepted; frames up to number 2^21 with their number, size and CRCs; streams of 1 to 8192 samples in every channel and bit combination read back exactly by the test's own reader |
| `AlacFlacConverterTest` | 16/44.1 stereo, 16/48 mono and 24/96 stereo: the FLAC's PCM has the SHA-256 of the source PCM; declared length = bytes served; STREAMINFO; a read from any byte (header, header end, frame boundaries, inside frames, the second channel's subframe, the last frame, the end) is the rest of the file; 40 forward and back seeks; 64 concurrent requests on 8 threads; a closed stream reads nothing more; a bad packet fails only the read that reaches it, after exact bytes; a packet shorter than its table entry is an error; `open` at −1, 0, length − 1, length, length + 1 and the Long extremes; measurements |
| `AlacFlacPlatformDecodeTest` | Android's own FLAC support gives back the 16-bit sources exactly; the 24-bit source when its output holds 24 bits (skipped otherwise); a control (the project's own `flac_untagged.flac`) tells an API that cannot open FLAC at all; speed on the device |

**Manual check, not an automated test (2026-12-23):** the compiled converter (`app/build/intermediates/built_in_kotlinc/debug/...`, unchanged code) was run from a launcher in the session scratchpad on the three ALAC fixtures; VLC 3.0.21 (libFLAC) decoded each FLAC to PCM with the source's SHA-256: 16/44.1 stereo, 16/48 mono and **24/96 stereo** (`channels:2 samplerate:96000 bitspersamples:24` in VLC's log). Control: one bit flipped inside frame 30 of the 24-bit file; VLC dropped the damaged data (279 808 instead of 288 000 frames). This is the only independent decoding of the converter's 24-bit bytes so far; it is not repeatable by Gradle.

**Parser hardening (MP4-01 to -04, 2026-12-23), after the VLC check.** It changes what is refused, not the bytes of an accepted file: the three fixtures' SHA-256 tests pass unchanged, so the VLC result still describes their output.

| Id | Weakness | Now |
|---|---|---|
| MP4-01 | The mvhd and mdhd timescale was read without checking the box held it: a short box lent it from the next box's bytes | Version 0 or 1 only; the body must hold version and flags, both times and the timescale (16 or 24 bytes), else «short mvhd/mdhd» |
| MP4-02 | `rest × movieTimescale` in the edit's end check could pass 2^63 (up to about 2^66) and wrap | Exact arithmetic (`BigInteger`, once per file) |
| MP4-03 | Packet offsets were only checked against the file's length: they could point into the moov or any other box | Every packet lies inside the body of one top-level mdat box, else «not inside an mdat box» |
| Sample rate | A rate above 2^20 − 1 Hz passed the parser and failed later, in `FlacLayout`, with `IllegalArgumentException` | The parser refuses it («sample rate N Hz does not fit FLAC's 20-bit field (at most 1048575)»): STREAMINFO's field has 20 bits, and rates without a frame-header code are written as 0b0000, «from STREAMINFO». 1 and 1 048 575 Hz are accepted and converted exactly; 1 048 576, 2 000 000 and 2^31 − 1 are refused; 0 and negative values were already refused by the cookie's own check. The set of rates is unchanged |
| MP4-04 | `open(start)` outside 0..length threw `IllegalArgumentException` | 0 until length: the rest of the file; length: an empty stream; anything else: `FlacRangeException`, an `IOException` with the start and the length. A server resolves the range first (`RangeRequest` answers 416 for a start at or past the length), so it never reaches that exception |

Eight tests are new. The six aimed at these weaknesses failed on the code before the change (a file accepted, a timescale of 1 953 196 132 read from a trak's header, or `IllegalArgumentException`) and pass after it; the other two (two mdat boxes, extreme timescales) check that valid files stay accepted, and pass on both.

## 10. Instrumented classes to run again, one by one

Every instrumented class this matrix names, with its rows and the emulators it runs on. Counts are the `@Test` methods in the file. On 2026-12-29 the whole `playback.cast` package, `CastGatewayTest` and `ServiceLifetimeDiagnosticTest` ran on the current tree (§11); the other classes have not run since their last recorded run.

| Class (package under `com.nezhlabs.nezh`) | Tests | Rows | Emulators | Notes |
|---|---|---|---|---|
| `playback.cast.CastRemoteModeTest` | 94 | AT-SES-08, -09, -10, AT-PLY-01, -03, -04, -08, AT-DLV-05, AT-LIF-02, AT-CMP-03 | 23, 29, 37 | `d8_aRealWifiLoss…` skips without wlan IPv4 (API 23) |
| `playback.cast.LoopbackReceiverTest` | 13 | AT-DLV-03, -05, AT-LIF-02 | 23, 29, 37 | FLAC parts from API 27; two `d8_*` skip below API 24 |
| `playback.cast.CastRemoteMetadataTest` | 8 | AT-UI-05 | 23, 29, 37 | — |
| `playback.cast.CastForegroundTest` | 7 | AT-LIF-01 | 23, 29, 37 | — |
| `playback.cast.CastRemoteVolumeTest` | 6 | AT-PLY-06 | 23, 29, 37 | — |
| `playback.cast.SafMediaTest` | 5 | AT-DLV-04 | 23, 29, 37 | ALAC check from API 29 |
| `playback.cast.AacObjectTypeTest` | 3 | AT-CMP-04 | 23, 29, 37 | — |
| `playback.cast.CastLoopbackTest` | 3 | AT-PLY-07 | 23, 29, 37 | Known intermittent on 37 |
| `playback.cast.CastDeliveryAddressTest` | 1 | AT-DLV-06 | 23, 29, 37 | Skips without a second loopback address |
| `playback.cast.alac.AlacFlacPlatformDecodeTest` | 4 | AT-CMP-07 | 23, 29, 37 | Ran 2026-12-23 (§8) |
| `castgateway.CastGatewayTest` | 12 | AT-SES-02 | 23, 29, 37 | — |
| `castgateway.CastDeviceObserverTest` | 5 | AT-LIF-03 | 23, 29, 37 | Callback check skipped on 23 |
| `castgateway.CastDiagnosticsExportTest` | 5 | AT-DIA-03 | 23, 29, 37 | — |
| `castgateway.CastDiagnosticsFileTest` | 1 | AT-DIA-02 | 23, 29, 37 | — |
| `castgateway.CastReasonCodesProbeTest` | 1 | AT-DIA-05 | 23, 29, 37 | A probe: it logs |
| `castgateway.CastMusicMetadataTest` | 2 | AT-UI-05 | 23, 29, 37 | — |
| `castgateway.CastNowPlayingButtonTest` | 7 | AT-UI-02 | 23, 29 | Compose |
| `castgateway.NezhCastChooserTest` | 2 | AT-UI-02 | 23, 29, 37 | — |
| `castgateway.CastUiScreenshotTest` | 2 | AT-UI-04 | 29 | Screenshots for a person |
| `castgateway.ServiceLifetimeDiagnosticTest` | 6 | AT-LIF-05 (a–c), AT-LIF-06 (d–f) | 37 | d–f only with `nezhDiag` |
| `castlab.CastLabLifecycleTest` | 2 | AT-LIF-07 | 23, 29, 37 | — |
| `castspike.SessionSwapSpikeTest` | 4 | AT-SES-11 | 23, 29, 37 | — |
| `castspike.ServiceSwapSpikeTest` | 1 | AT-SES-11 | 23, 29, 37 | — |
| `playback.LateArtworkNotificationProviderTest` | 5 | AT-LIF-04 | 23, 29, 37 | — |
| `playback.ProvisionalPlaybackStateTest` | 2 | AT-LIF-02 | 23, 29, 37 | — |
| `playback.PlaybackSeamsTest` | 5 | AT-REG-02 | 23, 29, 37 | — |
| `ui.CastReceiverNoticeUiTest` | 2 | AT-LIF-02 | 23, 29 | Compose |
| `ui.NowPlayingHeaderButtonTest` | 3 | AT-UI-02 | 23, 29 | Compose |

The `playback.cast` package without `alac` is the "`playback.cast` 126" of the stage 7 documents (81 + 13 + 8 + 7 + 6 + 5 + 3 + 2 + 1); on 2026-12-29 it is 140 (94 + 13 + 8 + 7 + 6 + 5 + 3 + 3 + 1), 144 with `alac` (the first run of that day counted 143: one D8 test was split in two afterwards). AT-REG-03 (the whole `playback` and `ui` packages) is a separate, larger run.

## 11. Results of 2026-12-29 (recovery after a silent reconnection)

The code change of 2026-12-29 (after the 2026-12-27 incident): media commands report the SDK's answer (`CommandResult`: accepted, failed, indeterminate, superseded), the controller asks the receiver for its status once (`RequestStatus`) after a failed or unknown answer or when the load played past its end, a seek stays within 0 and the receiver's duration, and D8's notice is not given when the SDK says `RECEIVER_APP_NOT_RUNNING` or `CASTING_STOPPED`. No timer, polling or wake lock. Debug APK of these runs: `app-debug.apk`, SHA-256 `dd170ae32fbc2adfde92dfb3e8efa1ec14d9bf201f1da50ff5d7dfc19a896983` (the build installed on the Moto since 2026-12-29 10:25).

| Run | Result | Rows |
|---|---|---|
| JVM, full suite | 849 tests, 0 failures, 0 skipped (837 + 12 new) | Every JVM row |
| `playback.cast` package (`-e package`), API 37 | 143 run, 1 failure: the new `d8_anEndWhereCastingWasStoppedIsNotToldButALostConnectionIs` (a test error: it reused the previous session's `Load`); fixed by splitting it in two | AT-SES-08 to -10, AT-PLY-01, -03, -04, -06 to -08, AT-DLV-03 to -06, AT-LIF-01, -02, AT-CMP-03, -04, -07, AT-UI-05 |
| Same, API 29 | 143 run, 3 failures: the same test error; `d8_aRealWifiLoss…` («Wi-Fi back» timed out: the emulator's real Wi-Fi toggle); `AlacFlacPlatformDecodeTest` 24-bit case (`OutOfMemoryError`, 16 MB heap) | Same |
| Same, API 23 | 143 run, 1 failure: the same test error | Same |
| Isolated reruns | The three D8 end-reason tests: OK (3) on 37, 29 and 23. On 29: `d8_aRealWifiLoss…` OK (1), `AlacFlacPlatformDecodeTest` OK (4) | AT-LIF-02, AT-CMP-07 |
| `CastGatewayTest` | OK (12) on 37, 29 and 23 | AT-SES-02 |
| `ServiceLifetimeDiagnosticTest`, API 37, twice | OK (6 tests) both times: a–c passed, d–f skipped (no `nezhDiag`). The `NezhServiceDiag` timings were not captured (the logcat filter named the wrong tag) | AT-LIF-05, -06 |
| `:app:assembleRelease`, `:app:lintVitalRelease`, Release APK entries | OK, OK, 0 `gms`/`castgateway`/`mediarouter` | AT-REG-01 |
| `:app:lintDebug` | 12 errors, 51 warnings (the baseline); none in Cast files; no compiler warnings | AT-REG-04 |

Evidence: `app/build/castrecovery/` (the `am instrument` outputs), `app/build/test-results/testDebugUnitTest/`. Not run on 2026-12-29: `LoopbackReceiverTest` alone (it ran inside the package), the `castgateway` classes other than `CastGatewayTest` and `ServiceLifetimeDiagnosticTest`, the Compose classes, `castspike`, `castlab`, `PlaybackSeamsTest` and AT-REG-03.

**Assumption the emulators cannot check:** `LoopbackCastLink` refuses media commands once its media ended (as a Default Media Receiver is assumed to after FINISHED). What a real receiver answers there is HB-FIN-1 (`hardware-battery.md` §4g).
