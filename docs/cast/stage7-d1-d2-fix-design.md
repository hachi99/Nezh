# Nezh Cast — Fix design for D1 and D2

Status: **APPROVED (2026-12-19).**
- **D2:** option A, implemented together with **D3**, awaiting the owner's review (see "Implementation" below).
- **D2 and D3:** closed by the owner (2026-12-19).
- **D1:** implemented; R1 corrected and R2 decided after the code review (see "D1 review: R1, R2 and the removed task").
  - **Accepted by the owner (2026-12-20)** for the tested environment: Moto G7 Plus, LineageOS Android 15, `cine`; physical session 1 in `stage7-results.md`.
  - R1, R2 suspended and L3 on other Android builds remain open there.
- **D5** (a later S7 defect, ALAC rejected by the receiver): designed and closed in `stage7-incident-investigation.md` (closed 2026-12-20).

Sources: `stage7-results.md` (evidence), `stage6r-b1-design.md` (§6.3 return rules, §7.2 service lifecycle).

Both changes touch approved rules:
- D1 changes `PlaybackService`'s lifecycle while casting.
- D2 changes an S3 rule (`LocalReturn`).

Neither touches Room, the queue, the local playback path, the gateway or the dependencies.

---

## D1 — Casting ends when the receiver is paused and no Nezh screen is open

### Evidence

Seven or more occurrences in S7.1–S7.3:
- leaving «Nezh Cast» with Home or Back while the receiver was paused;
- the receiver idle after F4.

Always the same chain: `castMode.stop()` → `StopMedia` → `EndSession` → `ENDED 2161` → "no playback service".

While the receiver plays, the service stays alive (L1, L2, L4a).

### Mechanism

`PlaybackService` follows the local rules for its own life: it is kept alive only by bound controllers (screens), or by Media3's foreground state, which Media3 holds only while playback is ongoing. A paused remote session has neither, so Android ends the service in one of three ways:

| How it ends | When | Seen in S7 |
|---|---|---|
| Unbound, never started | The service was only ever bound (paused since connecting) and the last screen leaves | 12:45:56, 12:46:12, 13:26:45, 13:26:58, 14:15:07 |
| Started, not foreground, app in background | Android's background limits stop an idle started service | 14:32:37 (receiver idle, queue empty) |
| Task removed while not playing | `onTaskRemoved` → `stopSelf()` (an existing rule) | Not tested remotely (L4b skipped) |

`onDestroy` then ends the session (§7.2, "service destroyed normally"). That is correct for a dying service. The defect is that the service dies at all while a receiver session exists.

**Root cause:** remote mode has an outside party (the receiver session) whose life depends on the service, but the service's life is still decided only by local playback.

### Proposal: remote mode keeps the service in the foreground

1. **A remote flag.**
   - `CastModeController` publishes a thread-safe flag through `CastHost`: a `@Volatile` boolean, or an `AtomicBoolean` owned by `PlaybackService`.
   - It is set when a session starts (`SessionStarted` → remote mode).
   - It is cleared in `returnLocal` and `close`.
   - The controller is the flag's only writer (one writer, enforced by the structure).
2. **Foreground while the flag is set.**
   - `PlaybackService` overrides Media3's `onUpdateNotification(session, startInForegroundRequired)` and calls `super` with `startInForegroundRequired || remoteActive`.
   - Media3 then keeps the service started and in the foreground, with its media notification, for as long as remote mode lasts, paused or not.
   - The session-player swap at entry and at exit already makes Media3 recompute the notification: S1 proved that the notification follows the swapped player.
3. **Back to normal when remote mode ends.** With the flag clear, Media3's usual rule applies again: local paused drops the foreground, and the service can stop as it does today. Local behavior is unchanged.
4. **`onTaskRemoved` stays as it is.** Swiping Nezh away while the receiver is paused still ends casting and stops the service, consistent with the local rule ("nothing is playing → stop"). While the receiver plays, swiping keeps casting (L4a).

### Bounds and constraints

- **No new work:**
  - no timer, polling, wake lock or Wi-Fi lock;
  - only the existing notification, which the user already sees while casting.
- **Duration:**
  - The foreground lasts only while a receiver session exists.
  - Receivers end idle sessions themselves: 5 min after `IDLE`, measured on the Chromecast HD.
  - How long a receiver keeps a **paused** session is not measured. It is the first thing to measure after implementing.
  - A cap of Nezh's own would need a timer, so it is **not proposed**.
- **Android's foreground-start rules (API 31+):**
  - Remote mode always starts from a visible screen (the chooser), so starting the foreground is allowed.
  - If Android refuses anyway, Media3 calls `onForegroundServiceStartNotAllowedException`: Nezh logs it and keeps today's behavior.
- **Service type:** `mediaPlayback` already declares controlling playback.
- **Not solved:**
  - a process death while casting (L5; the design's limitation stands);
  - a low-memory kill of a foreground process (rare).

### Tests (failing first)

- **Instrumented, with `FakeCastLink`, on API 23, 29 and 37:**
  - Enter remote mode, receiver paused, release every controller, wait beyond the unbind point and Android's background limit. Expect: the service is alive, `isForeground=true`, and the controller is still in remote mode with no `EndSession` sent.
  - Return to local (stop casting), release the controllers. Expect: the service stops as today.
  - A remote mode that never played: the same as the first case. This is the case that failed most on hardware.
- **Existing suites:** the local service and session tests unchanged and green; local behavior must not change.
- **Hardware recheck:**
  - Home with the receiver paused;
  - L3 (paused, background, 15 min);
  - how long the receiver keeps a paused session.

### Files

- `PlaybackService.kt`: the override, and the flag's holder.
- `CastModeController.kt`: setting and clearing the flag through `CastHost`.
- Design §7.2 rows updated.

---

## D2 — Stopping casting returns local at the load's start position

### Evidence

| Case | Last useful status before the stop | Confirmation | Local came back at |
|---|---|---|---|
| A7a, stop while playing | `PLAYING`, for about 2:36 | `IDLE/CANCELED`, position 0 | 0 (the load's start) |
| A7b, stop while paused | `PAUSED 6,862` | `IDLE/CANCELED`, position 0 | 0 (the load's start) |
| A8, ended from the native dialog | `PLAYING` | none (involuntary) | 7,692, a correct estimate |

### Mechanism

- `RemoteContact` keeps only the **last** status (`last`).
- The status that confirms a stop (`IDLE`) never carries a position on this receiver: position 0, which `CastTranslation` maps to `n/a`. That `IDLE` replaces the `PAUSED` or `PLAYING` status that had the position.
- `bestKnownPositionMs` then falls back to `startMs`.
- As a consequence, "resume playing after a confirmed stop with a reliable position" can **never** happen with this receiver.

**Measured facts that shape the fix:**
- `LOADING` and the first `BUFFERING` of a load report position **0** even when the load starts later: seen with start positions of 6,437, 15,553 and 121,426 ms. So "the last status with a position" would be wrong.
- `PLAYING` and `PAUSED` carry exact positions; seeks were applied and reported to the millisecond.
- During steady playback statuses are sparse (none for minutes), so a `PLAYING` position must be extrapolated, as today.

### Proposal: keep the last positioned status beside the last status

1. **New field.** `RemoteContact` gains `positioned`: the last **`PLAYING` or `PAUSED`** status for the current load, which `status()` updates only for those two states.
   - `last` keeps its role: confirmation, and the "after the stop request" check.
   - `LOADING`, `BUFFERING` and `IDLE` never replace `positioned`.
   - A new load clears it, as it clears everything.
2. **Reliable position.** `positioned.positionMs` when `positioned` is `PAUSED`.
   - Nothing can make the receiver play after a `PAUSED` without a `PLAYING` status, and a `PLAYING` would have replaced `positioned`. So the receiver has been silent at that position since.
   - An extrapolation stays **never reliable**: the §6.3 principle is kept.
3. **Best known position.** It is `estimatePositionMs(positioned, until)`, else `startMs`, else 0. `until` is:
   - the confirming status's time, when the stop is confirmed (the receiver was silent by then);
   - else the stop request's time, if a stop was requested (what the user heard when pressing);
   - else now (involuntary loss, unchanged).

   This needs one more field: `stopRequestedAtMs`.
4. **The rule of whether local plays is unchanged:** confirmed stop, and a reliable position, and the intent before the stop.
5. **`transferFailureResume`** uses the same fields; its rules are unchanged.

### Result

| Case | Today | After |
|---|---|---|
| Stop while paused (A7b) | paused at 0 | **paused at 6,862** (a reliable `PAUSED` position) |
| Stop while playing (A7a) | paused at 0 | **paused at the estimate up to the confirmation** (about 2:36) |
| Stop not confirmed (timeout) | paused at the start | paused at the estimate up to the stop request |
| Involuntary end (N1, N3, A8) | estimate up to now | unchanged |

### Owner decision inside D2

After «Dejar de enviar» while the receiver **was playing**, what should the phone do?

- **A (recommended):** come back **paused** at the estimated position. This keeps the approved principle that an extrapolation never makes local play. The estimate's error is the status latency (62–88 ms measured) plus any silent stall the receiver did not report.
- **B:** treat the estimate up to the confirmation as reliable, so the phone **continues playing** where the TV stopped. This needs a change to the §6.3 definition, and it accepts the stall risk above (D4 showed stalls happen with WAV).

### Interplay with D3

With D2 fixed, a stale `PAUSED` status from a previous process that has the same content id (D3) would become `positioned`. Fixing D3 together (a per-process nonce in the content id) is advisable but is a separate decision.

### Tests (failing first)

- **`LocalReturnTest` (JVM), with the measured sequences:**
  - `PAUSED 6862` → stop → `IDLE` (no position): resumes at 6,862, paused.
  - `PLAYING 0 @t0` → stop at t1 → `IDLE @t2`: resumes at about t2 − t0, paused (option A).
  - `LOADING 0` → `BUFFERING 0` → `PAUSED 15553`: `positioned` is the `PAUSED`, not 0.
  - Stop not confirmed: the estimate up to the request time.
  - Involuntary: unchanged results (the existing tests stay green).
  - A new load clears `positioned`.
- **`CastRemoteModeTest` (instrumented, `FakeCastLink`):** A7a and A7b end to end. Local's position after the return equals the expected one.

### Files

- `LocalReturn.kt` and `LocalReturnTest.kt`.
- `CastModeController.kt` (if `until` needs the request time from it).
- Design §6.3 updated.

---

## Proposed order

1. D2: pure logic, small, test-first.
2. D1: lifecycle, instrumented tests.
3. Hardware recheck of A7, Home while paused, L3, and how long a paused session lasts.

Each step needs the owner's approval. D2 also needs decision A or B.

---

## Implementation — D2 and D3 (2026-12-19)

**Owner decisions applied:**
- **D2, option A:** «Dejar de enviar» always comes back paused, never playing.
- **Involuntary ends and transfer failures:** their rules are unchanged.
- **Unconfirmed stop:** keeps the existing safe policy, the estimate up to *now*. This replaces this document's "up to the stop request" for that case, per the owner's instruction to keep the existing policy.
- **D3:** a per-process run in the content id.

**Changed (main):**
- `LocalReturn.kt`:
  - `RemoteContact.positioned` (the last PLAYING or PAUSED status);
  - `voluntaryStopResume()`, which chooses the position in this order: the confirming status's own position; the last PAUSED; the last PLAYING extrapolated up to the confirmation; the existing best known position. It never plays.
- `CastModeController.kt`: the voluntary branch of `returnLocal` uses `voluntaryStopResume`. The involuntary and transfer-failure branches are unchanged.
- `RemoteIdentity.kt`:
  - `RemoteContentId.run`, a 64-bit random hex token made once per process (`PROCESS_RUN`);
  - the format is now `nezh:<run>:<entry>:<seq>`;
  - `parse` returns null for another run and for the old format.

  The queue, the entry ids and the tracks' identities are unchanged.

**Tests:**
- **`LocalReturnTest`:** 8 new tests, built from the measured sequences (A7a, A7b, LOADING/BUFFERING at 0, an unconfirmed stop, "never plays", involuntary unchanged). They failed first, then passed.
- **`RemoteIdentityTest`:** 2 new tests (another run and the old format are refused; the run is a technical token) and updated format expectations.
- **Instrumented tests updated to decision A:**
  - `CastRemoteModeTest`: `aConfirmedStopWithAPositionComesBackPausedThere` (was "…ResumesLocallyAsItWas"), `aConfirmedStopWithoutAPositionComesBackPausedAtTheEstimate`, and the new `aStopWhilePausedComesBackWhereTheReceiverPaused` (A7b).
  - `CastLoopbackTest`: `…LocalComesBackPausedAfterAConfirmedStop` (was "…LocalResumes…").

**Results:**
- **JVM:** 711/0.
- **Builds:** `assembleDebug`, `assembleDebugAndroidTest`, `assembleRelease`, `lintVitalRelease` OK. `lintDebug` 12/49 unchanged.
- **Release APK:** rebuilt; 0 Cast SDK references; same permissions.
- **API 37:**
  - first run: \`playback\` 208/209, \`playback.cast\` 40/41 (the old-rule loopback test); after updating it, \`playback.cast\` 41/41;
  - \`castgateway\` 9/9.
- **API 29:**
  - \`playback.cast\` 40/41: \`endOfSongStopsAfterTheRemoteTrackAndClearsTheTimer\` failed once (after Play, the next load was not entry 1). It passed 6/6 alone and 2/2 in full class runs (29/29). Intermittent, cause not proven; it exercises neither the stop return (D2) nor a cross-process id (D3).
  - \`castgateway\` 9/9.
- **API 23:** \`playback.cast\` 41/41; \`castgateway\` 9/9.

### Investigation of the API 29 intermittent (2026-12-19)

**The test:** `endOfSongStopsAfterTheRemoteTrackAndClearsTheTimer`.

**Cause found: state leaking between tests.** Not D2 or D3.

**Reproduced without any change:** the shuffle test followed by this test, in one instrumentation, 12 times on API 29.

| Case | Runs | Failed |
|---|---|---|
| The `PlaybackService` of the shuffle test **survived** the isolation (the load `seq` went on 2, 3 instead of restarting at 0) | 8 | 5 |
| A fresh service | 4 | 0 |

- **Every failure** loaded queue index **2** after Play.
- **Every pass with a survived service** loaded index 1.

That is the leaked shuffle order choosing the next entry; with shuffle off the next entry is index 1.

**Mechanism:**
1. `PlaybackSessionIsolation` cannot always stop the service. It logs "still running before …"; in 5 full `playback.cast` runs it did so before 9–12 of 41 tests, often several in a row.
2. `RemoteModeHarness.@Before` resets the queue (`stop`, `clearMediaItems`) but not the shuffle or repeat mode.
3. So a test after a shuffle or repeat test can inherit them.

The controller picks the next entry with `model.nextMediaItemIndex` (shuffle and repeat aware), which is correct product behavior.

**Pre-existing:**
- A full API 29 logcat from before D2 and D3 (12-19 00:53, `s6c/api29_playback2_logcat.txt`) already shows the same isolation warning before 7 of 96 tests.
- D2 changes only the voluntary return.
- D3 is not involved: ids are made and parsed in one process, and the wrong entry is a queue-order effect.

**Why the service survives** is not proven. The listener's message suggests a controller still bound.

**Other intermittents seen in the 5 package runs** (not investigated, outside this request):
- `CastLoopbackTest` timed out at "next entry loaded". That step comes before the assertions D2 changed.
- `LoopbackReceiverTest` reported "server threads left: [NezhCastHttp]". S2 code, untouched since.

## Implementation — D1 (2026-12-19)

**Changed (main):**
- `CastModeController.kt`:
  - `CastHost.remoteModeChanged(active)`, called only from `move()` whenever `isRemote` changes;
  - the controller is the flag's single writer.
- `PlaybackService.kt`:
  - a `@Volatile remoteModeActive`, set only through `CastSeams.remoteModeChanged`;
  - that call posts `triggerNotificationUpdate()` to the main thread, so the foreground is recomputed at once (a paused receiver sends no player events);
  - an override of **`onUpdateNotificationAsync`** that passes `startInForegroundRequired || remoteModeActive` to `super`.

**Deviation from the design (Media3 1.11.1 bytecode):**
- **Why `onUpdateNotificationAsync`:**
  - `onUpdateNotificationAsync(session, b)` calls `onUpdateNotification(session, b)`, whose default only marks that the default ran.
  - It then hands **its own** `b` to `MediaNotificationManager.updateNotification`, which calls `startForeground` only when `b` is true.
  - So overriding `onUpdateNotification(session, Boolean)`, as the design said, cannot change the decision. Measured: with that override, the D1 test still failed.
- **Local playback unchanged:** with the flag clear, the override passes Media3's value through unchanged.

**Tests:** `CastForegroundTest` (instrumented, 2 tests). Both failed before the change for the expected reason ("timed out: foreground while remote, paused"); now:
1. **Paused receiver, never played, every controller released:** the service stays alive and in the foreground for 3 s, checked every 100 ms; the controller stays in `REMOTE_PAUSED`; no `EndSession`.
2. **Stop casting:** back to `LOCAL`, the foreground is given up, and local stays paused.

A third test (a receiver paused after playing) was dropped: it passed without D1, because Media3 keeps the foreground for a while after a pause (its foreground timeout), longer than the test waited.

**Results:**
- **JVM:** 711/0.
- **Builds:** `assembleDebug`, `assembleDebugAndroidTest`, `assembleRelease`, `lintVitalRelease` OK.
- **`lintDebug`:** 12/49 unchanged; the override and the trigger use `@OptIn(UnstableApi::class)`.
- **Release:** 0 Cast SDK references.

| API | `CastForegroundTest` | `playback` package | `castgateway` |
|---|---|---|---|
| 37 | 2/2 | 209/211 | 9/9 |
| 29 | 6/6 (3 runs) | Did not complete: the process crashed twice | 9/9 |
| 23 | 2/2 | 206/211: the 5 known failures (4 FLAC on this image, plus `PlaybackSessionRestoreTest` "the service stops") | 9/9 |

**API 37, the two failures in `playback`:**
- **Tests:** `ProvisionalPlaybackStateTest.aNewConnectionShows…` and `QueueMoveTest.withoutShuffleEntriesMoveUpDown…`, both "still playing".
- **D1 was not active:** no remote-mode test had run yet in that process (the first was at position 169; these were at 45 and 84), so the flag had never been set.
- **Reruns:** 3/3 each alone, and their whole classes passed.

**API 29, the crashes:**
- **Cause:** the known pre-existing `startForegroundService() did not then call startForeground()` race, in local tests (`QueueMoveTest`, `QueueCommandChannelTest`).
- **D1 was not active:** both crashes came before any remote-mode test.
- **Pre-existing:** the same crash happened with the pre-Cast build (S6 closing investigation).

**Not verified:**
- Hardware: the Moto with a receiver (Home or Back while paused, L3, how long a receiver keeps a paused session).
- Android's background limit on a long idle service: covered by the foreground in principle, but not measured; the test window is 3 s.

## D1 review: R1, R2 and the removed task (2026-12-19)

The code review of D1 found two Media3 paths that do not go through `onUpdateNotificationAsync`. Owner decisions: correct R1; R2 ends casting; `onTaskRemoved` stays as it is.

### R1 — a cover that loads late

**Media3 1.11.1, read in the bytecode:**
- `DefaultMediaNotificationProvider.createNotification` builds the notification at once. When the cover's future is not done, it registers `OnBitmapLoadedFutureCallback` on the session's thread. On success that callback calls `Provider.Callback.onNotificationChanged`. On failure it only logs ("Failed to load bitmap") and never calls back.
- `onNotificationChanged` reaches `MediaNotificationManager.onNotificationUpdated`, which decides with `shouldRunInForeground(false)` by itself. With the receiver paused (or never played), that is `stopForeground(false)`, whatever `remoteModeActive` says.
- The provider keeps its own `CacheBitmapLoader` (the last request, matched by `artworkUri`, else by `artworkData`), wrapping `SizeLimitedBitmapLoader` over the session's loader. A second build for the same cover therefore finds the future done and builds synchronously.
- **Measured (API 37 probe, a cover held by a test provider):**
  - The late callback does fire in remote mode.
  - In the same millisecond, `MediaSessionLegacyStub$ControllerLegacyCbForBroadcast$1.onSuccess(Bitmap)` (the platform session's copy of the same cover) calls `onNotificationRefreshRequired()`, a full update through `onUpdateNotificationAsync`.
  - So without the fix the foreground flips off and back on within milliseconds. When the refresh starts first, Media3 drops the late notification as stale (`totalNotificationCount`).
  - The flip was too short to observe by polling. The legacy refresh is conditional (only while its callback is current), and re-entering the foreground from the background can be refused on API 31+ (Media3 then only calls `onForegroundServiceStartNotAllowedException`).

**Fix:**
- `LateArtworkNotificationProvider` (`playback/LateArtworkNotifications.kt`) wraps the `DefaultMediaNotificationProvider` (same small icon).
- In remote mode the late notification is not forwarded. `PlaybackService.requestNotificationUpdate()` (main thread, `triggerNotificationUpdate()`) is asked for instead; that update finds the cover in the provider's cache and goes through `onUpdateNotificationAsync`.
- In local mode every late notification is forwarded unchanged. The only addition is reading the session's `mediaMetadata` (already on the session's thread) to note the cover.

**Bounded (`LateArtworkGate`, session thread only):**
- One update per cover: if the same cover comes back late again before another cover is built (a cache that did not serve it), it is dropped with a warning. The notification then lacks the cover until the next update, and the foreground is kept.
- A different cover allows a new update.
- Covers are compared like the cache compares them: URIs by value, embedded data by identity (no byte comparison on every update).
- A failing cover (missing file, undecodable, provider error) never comes back late, so it asks for nothing.

### R2 — an emptied remote queue

- `CastModeController.reconcileCurrentEntry`, `STOP_MEDIA`: instead of stopping the media and keeping an empty session (`REMOTE_IDLE`), it calls `stopCasting()`, which is «Dejar de enviar»'s path:
  - `StopMedia`, the confirmation window, `EndSession`;
  - back to local with `voluntaryStopResume` (paused; the queue is empty, so nothing is prepared).
- Media3 removes the notification (empty timeline), and the D1 flag is cleared when `LOCAL` is reached.
- Not changed: connecting with an already empty queue still enters `REMOTE_IDLE` (adding a song then plays it remotely).
- A queue emptied while `SUSPENDED` is not reconciled until the next change (as before). **Superseded on 2026-12-21:** it is now reconciled on the resume; see "R2 while suspended" below.

### `onTaskRemoved`

Unchanged: swiping Nezh away while the receiver is paused stops the service, `onDestroy` sends `StopMedia` and `EndSession` (S7 decision).

### Tests

- **JVM:** `LateArtworkGateTest` (7).
- **`LateArtworkNotificationProviderTest`** (instrumented, 5): a real `MediaSession`, and a delegate that holds the late callback.
  - Local: the late notification is forwarded.
  - Remote: one update is asked for instead.
  - The same cover late again: no more updates.
  - Another cover: its own update.
  - Back in local: forwarded.
- **`CastForegroundTest`** (instrumented, now 7):
  - **R1 remote:** the cover is held by `TestCoverProvider` (androidTest, Java, its own process, released through `ContentResolver.call`). After the late cover: the cover is shown and the foreground is kept for 1.5 s.
  - **R1 failures:** an undecodable file, a missing file, a provider failure after the hold. The foreground is kept, no cover, at most one new post in 2 s.
  - **R1 local:** the late cover is shown; paused, never played: no foreground (Media3's rule); playing: foreground.
  - **R2:** `StopMedia`, `EndSession`, `LOCAL`, paused, empty queue, no foreground, no notification.
  - **Task removed while paused:** `EndSession` and the service destroyed.
- **`CastRemoteModeTest.emptyingTheQueueEndsCastingAndComesBackPaused`** replaces `emptyingTheQueueStopsTheReceiverAndKeepsTheSession` (the old rule).

**Test notes:**
- **Failed first:**
  - R2: both tests ("cast state STOPPING_REMOTE (is REMOTE_IDLE)", "no EndSession sent").
  - The R1 integration test did not fail before the fix (see the probe above); `LateArtworkNotificationProviderTest` is the deterministic proof of the decision.
- **Posting rate:** Android drops a package's notification posts above about 5 per second ("Shedding … enqueue rate", seen on API 37) and never retries them. The tests wait until the notification has settled (no post for 1 s) before the change they watch.
- **Covers on API 37:** the posted cover is only in `extras["android.largeIcon"]`; `Notification.largeIcon` is null there.
- **Fixtures:** `mp3_cbr_tagged.mp3` has an embedded cover (APIC), so the R1 tests use the three MP3 fixtures without one.

**Results:**
- **JVM:** 718/0.
- **Builds:** `assembleDebug`, `assembleDebugAndroidTest`, `assembleRelease`, `lintVitalRelease` OK.
- **`lintDebug`:** 12/49 unchanged.
- **Release:** 0 Cast SDK references.

| API | `CastForegroundTest` + `LateArtworkNotificationProviderTest` + `MediaNotificationIconTest` | `playback.cast` | `castgateway` | `playback` |
|---|---|---|---|---|
| 37 | 14/14 ×3 | 48/48 (twice) | 9/9 | 220/221 (see below) |
| 29 | 14/14 ×4 | 48/48 | 9/9 | not run (known crash) |
| 23 | 14/14 ×3 | 48/48 | 9/9 | not run |

**Two failures, neither in R1 or R2:**
- **`playback` on API 37:** `CastLoopbackTest.theReceiverPlaysTheQueue…` failed once ("next entry loaded": the loopback receiver did not finish the track within 15 s). It passed 3/3 alone and in both `playback.cast` runs. Its log shows neither a late cover nor an emptied queue.
- **API 29:** the first version of the removed-task test failed 2 times in 5 ("Unable to find task ID"; the inferred cause is a Nezh task still listed from an earlier run). The test now removes earlier Nezh tasks before casting: 6/6 alone, then the package.

**Not verified:**
- Hardware.
- Whether the system's media session service on Android 14+ (`setFgsInactiveLocked`, seen in the API 37 log when the session leaves the notification) demotes a paused media FGS after a long time. This matters for L3 (15 min paused) on the Moto (Android 15).


## R2 while suspended (2026-12-21)

**Investigated without hardware** (code, emulators API 23, 29, 37). Owner's task: "the queue emptied while Cast is suspended".

### Reachability (confirmed in code and tests)
- **Media3's standard queue commands: blocked.** While `SUSPENDED`, the session's own player (`RemoteSessionPlayer`) offers only `SUSPENDED_COMMANDS` (stop and getters, design §4.2). So Media3 refuses `clearMediaItems`/`setMediaItems` from a controller: those paths cannot empty the queue (the first test version showed it).
- **Nezh's custom queue commands: not blocked.** They (`queueCommand`, `PlaybackService`) edit the model directly and are not limited while suspended. Folder pruning (`MainActivity.keepQueueWithinLibrary` → `REMOVE_ENTRY` with `keepCurrent = false`) can therefore empty the queue, or remove its current entry, while the session is suspended. `PLAY_ENTRY` can change the current entry the same way.

### Cause (confirmed)
1. The model's change reaches `modelWatch` → `scheduleReconcile()` → `reconcileCurrentEntry()`, which returns at once because `acceptsTransport()` is false in `SUSPENDED`. The reconciliation is **dropped**, not deferred.
2. On the resume (`SessionResumed`, then the first status of the current load), `onStatus` moves to the remote state and nothing reconciles.

**Before:**
- **Emptied queue:** the receiver kept playing an entry no longer in the queue, with Nezh in remote mode and an empty queue, until the next model change.
- **Changed current entry:** the receiver kept the old entry.

### Fix (one line, `CastModeController.onStatus`, `SUSPENDED` branch)
- **The change:** after `move(CastInput.Resumed(...))`, `scheduleReconcile()`, which is the same posted reconcile the model watch uses.
- **The reconciliation point is an event:** the resume's first status. No polling, timer or delay.
- **Results:**
  - **emptied queue:** «Dejar de enviar»'s path (`StopMedia`, `EndSession`, local paused);
  - **new current entry:** loaded with the resumed intent;
  - **unchanged entry:** nothing.
- **Not changed:**
  - `CastModeState`;
  - the gateway;
  - `PlaybackService`;
  - the queue's authority (the model);
  - a session that never resumes, which the reconnection window still ends, as before.

### Tests (`CastRemoteModeTest`, instrumented, fake link)

| Test | What it checks | Before the fix |
|---|---|---|
| `aQueueEmptiedWhileSuspendedEndsCastingOnceTheSessionResumes` | Nothing sent while suspended. On resume: one `StopMedia`, `STOPPING_REMOTE`; a duplicated status adds nothing; `EndSession`, `LOCAL`, paused, empty queue, delivery stopped | Failed: no `StopMedia` |
| `aQueueRefilledWhileSuspendedLoadsItsCurrentEntryOnResumeAndKeepsCasting` | Emptied, then one entry added while suspended: no load while suspended; on resume the new entry is loaded; no stop or end; still remote; no local audio | Failed: no `Load` |
| `aCurrentEntryRemovedWhileSuspendedIsReplacedOnResume` | The current entry pruned while suspended: on resume the new current entry is loaded; session kept | Failed: no `Load` |
| `aQueueEmptiedWhileSuspendedThatNeverResumesComesBackPaused` | No resume: the window ends the session (`EndSession`), local paused, empty queue | Passed (regression guard) |

**Results after the fix:**
- **JVM:** 736/0.
- **`playback.cast`** (66, including the 4 new tests), **`CastGatewayTest`** (12) and **`ServiceLifetimeDiagnosticTest`:** 3 runs each on API 37, 29 and 23, all OK.
- **Isolation:** 0 isolation failures, 0 services started again.
- **Release and lint:** `assembleRelease` and `lintVitalRelease` OK. `lintDebug`: 12 errors (unchanged); 51 warnings, none in a changed file.

### Independent observation (not R2, not changed)
- **What happens:** a resume is recognized only by a status of the current load (`matchLoad` needs its `seq`). A session with no media on the receiver (connected with an empty queue, or a receiver that lost its media) never completes a resume, and the reconnection window ends it.
- **Tied to P1:** on hardware no resume has been seen at all.

### Validation state
- **Automated:** yes (above).
- **Physical:** pending, and not reachable today. On hardware the SDK has never resumed a session (reconnection off: S7.3, P1 postponed). See `hardware-battery.md`, HB-4.
