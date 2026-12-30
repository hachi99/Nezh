# Nezh Cast — Stage 7: hardware validation plan

Status: **PROPOSED (2026-12-19), awaiting the owner's approval.** Nothing in this plan has started.

Context: `stage6r-b1-design.md` (§6.3 return rules, §7 delivery and lifecycle, §8 errors, §10 S7, §12 pending decisions). S1–S6 are closed by the owner. S6 left a working Debug gateway, the «Nezh Cast» screen, and provisional waits (20 s / 5 s / 300 ms) that only hardware can confirm.

## 1. Objective

Confirm, with a real receiver, what emulators and fakes cannot. Every measurement either confirms an assumption of the design or feeds a pending decision (§5). S7 produces a written report; it changes no playback rule.

**Stop condition (from the design, unchanged):** if local and remote audio are ever heard at the same time, stop that session, keep the logs, and report before going on.

## 2. Preconditions (owner decisions and permissions)

| # | Needed | Why |
|---|---|---|
| R1 | Approval of S7.0 (§3) | Today no receiver status is logged; most measurements below depend on it |
| R2 | Permission, **per session**, to use the Moto G7 Plus: install the Debug APK (`com.nezhlabs.nezh.debug`, beside the release app, which is not touched), read `logcat` filtered to Nezh's tags, and `am force-stop com.nezhlabs.nezh.debug` for the process-death scenario only | CLAUDE.md: nothing on the Moto without explicit permission per task |
| R3 | The receiver's type (Chromecast generation or Google TV); it is logged as a model name only | Results are per receiver |
| R4 | A test folder chosen by the owner and authorized in «Nezh Debug» (separate app data: the release app's library and session are untouched). Suggested content: MP3, AAC `.m4a`, ALAC `.m4a`, FLAC, WAV; at least two tracks of 5 min or more; three short tracks for transitions. The fixtures in `androidTest/assets` are only seconds long: useful for formats, not for the timing scenarios. Pushing files to the Moto needs its own permission; using files already there needs none | Formats and timings |
| R5 | Whether a Bluetooth headset or car unit is available for H3 | Optional row |

**Rules on the Moto (CLAUDE.md, unchanged):**
- No `am instrument`, no Gradle device tasks, no ADB server restart.
- Claude never starts playback: the owner presses every control.
- The Cast lab stays closed while «Nezh Cast» is used: both listen to Cast sessions.

## 3. S7.0 — Diagnostic logging, Debug only (needs approval)

**Gap:** the gateway logs session callbacks and the server logs every HTTP request (`range`, `complete=`), but no component logs the receiver's statuses: state, idle reason, position, `seq`. Without them S7 cannot measure the confirmed stop, the reliable position, the buffered playback after loss, or the seek behavior.

**Proposed change (smallest):**
- `GatewayCore` (`src/debug`): one `NezhCast` log line per receiver status: `gen`, `seq` (or "not Nezh's"), state, idle reason, position, duration, rate.
- `GatewayCore`: one line per `LoadResult` with its status code and `MediaError` (type, reason, detailed code).
- No change in `src/main`, in the controller or in any rule. No URIs, file names, tokens or device names in logs (same rule as today).

**Check:** on an emulator (no receiver), the gateway tests stay green, and a `GatewayCoreTest` case checks that a status is reported through an injected logger. Honest scope: the real log content is seen only in S7.1.

**Not proposed:** any wake lock, polling or periodic log. Statuses are logged when the SDK delivers them.

**Result (2026-12-19, awaiting the owner's review):**
- **New:** `GatewayLog.kt` (pure line formatting, `StatusSource`, `RawStatus`).
- **Changed:** `GatewayCore` (injectable `logger`, Logcat by default; one line per status, load result and media error); `CastGateway` (the status read again on a resume is marked `sdk-cached-on-resume`).
- **Privacy fix:** the existing "dropped" line printed a whole `Load` (URL with the private address and token, title, artist, album). Commands and events are now described by kind and Nezh's numbers only.
- **Line formats:** `status t= gen= source= sdk[...] nezh[...]`, `load-result t= gen= seq= sdk[success= status= mediaError...]`, `media-error t= gen= seq= seqFrom= sdk[...]`. `sdk[...]` holds the SDK's raw values; `nezh[...]` holds what Nezh derives from them; `n/a` where a value is missing.
- **Tests:** `GatewayLogTest` (7, JVM, injected logger). JVM 700/0. `castgateway` 9/9 on API 37, 29 and 23; `playback.cast` 40/40 on API 37. The default logger was seen writing to Logcat on the API 37 emulator.
- **Builds:** Debug, test APK, Release and `lintVitalRelease` OK; `lintDebug` 12/49 unchanged. The Release APK has 0 references to the Cast SDK, `CastContext`, MediaRouter or `NezhCastActivity`.
- No physical device used.
- **Addition during S7.1 (2026-12-19, owner-approved):** one `sent t= <command>` line per command handed to the SDK (Load, Play, Pause, Seek, StopMedia, EndSession), described as the dropped ones are; needed to count seeks for P11. `GatewayLogTest` 8; JVM 701/0; `castgateway` 9/9 on API 37; Release unchanged. Reinstalled on the Moto.

## 4. Sessions and scenarios

Each session takes about 30–45 minutes of the owner's time with Claude capturing:
`adb -s <moto> logcat -v threadtime -s NezhCast:* NezhPerf:* AndroidRuntime:E`.
Each capture is saved under `app/build/s7/` (local, not versioned).

In each row the owner acts and listens. The logs give the evidence. **Feeds** names the decision or assumption the row closes.

### S7.1 — Session and transport (baseline)

| ID | Owner action | Observe and log | Feeds |
|---|---|---|---|
| A1 | Open «Nezh Cast», tap the Cast button, choose the receiver, with a queue already paused in Nezh | Order and codes of the session callbacks; `CastContext` start time; the first load | Session model §6.1 |
| A2 | Play, pause, play | Status sequence; time from command to `PLAYING`/`PAUSED` | Command latency |
| A3 | Seek once; then five quick seeks on the seek bar | Statuses; how many `Seek` commands reach the receiver; whether the receiver reports the media as seekable | P11 (300 ms) |
| A4 | Next, previous, and let a short track end by itself | Gap between tracks (ear and timestamps); `IDLE/FINISHED` followed by the next load | §5.5; risk "gaps in B1" |
| A5 | Change the queue while casting: Play Next, add to the queue, remove the next entry, shuffle on and off, Repeat One and All | Nezh keeps the order; the receiver gets one track at a time | Queue authority |
| A6 | Sleep timer: 1 min, and "end of song" | Remote stop at the deadline; local stays silent | Sleep timer remote rules |
| A7 | «Dejar de enviar» while playing, and again while paused | Status after `StopMedia` (state, idle reason, position), time to it, `SessionEnded` code; local resumes playing only after a confirmed stop with a reliable position | **P2** and the §6.3 definition of a confirmed stop |
| A8 | Stop from the native connected-route dialog (Cast button while connected), and from the TV remote or the Google Home app | Treated as involuntary; local comes back **paused** | §6.3 involuntary rules |
| A9 | Choose the receiver and cancel or switch the receiver off during the connection | `SessionStartFailed`; local untouched | §6.3 connection failure |

### S7.2 — Formats and delivery

| ID | Owner action | Observe and log | Feeds |
|---|---|---|---|
| F1 | Play one track of each format (MP3, AAC, ALAC, FLAC, WAV; Ogg/Opus if present) | Format verdict (`CastFormatPolicy`), declared MIME, `LoadResult`/`MediaError`, audible or not; unsupported ones are skipped according to the skip rules (§8) | Formats table (no conversion, owner decision) |
| F2 | Same as F1, watching the HTTP lines | Range pattern per format: number of requests, sizes, concurrent ranges, `complete=` | "One live token is enough" hypothesis (§7.1) |
| F3 | Next quickly three times in a row | Late requests on revoked tokens (404, `unknown resource`), transfers left open | §7.1 late requests |
| F4 | Remove the folder's permission in Android settings while a track casts, then press Next | 403 → PERMISSION: stop and report, no skip loop | §8 |

### S7.3 — Network loss and reconnection

| ID | Owner action | Observe and log | Feeds |
|---|---|---|---|
| N1 | Phone Wi-Fi off for about 10 s, then back on | Suspended → resumed within the window; the next status decides; no local audio meanwhile | **P1** (20 s) |
| N2 | Phone Wi-Fi off for about 40 s | Window elapses; local comes back **paused**; how long the receiver kept playing from its buffer | P1; buffered playback |
| N3 | Receiver unplugged while playing | Session callbacks and codes; local paused | §6.3 |
| N4 | Phone walks out of Wi-Fi range and back | As N1 and N2, with a real radio loss | P1 |

### S7.4 — Lifecycle, screen and external controls

| ID | Owner action | Observe and log | Feeds |
|---|---|---|---|
| L1 | Cast, then leave Nezh in the background for 5 min | Service stays in the foreground while remote plays; the notification shows the remote state | §7.2 row 1 |
| L2 | Screen off for 15 min while casting a long track | Underruns or stalls on the receiver; HTTP gaps; `complete=false` | **P12** (Wi-Fi or CPU lock only if needed) |
| L3 | Pause remotely, background Nezh for 15 min, come back | Whether Android destroyed the service or the process; what the receiver did; what Nezh shows | **P3** |
| L4 | Swipe Nezh Debug away from recents while casting; then once while paused | `onTaskRemoved` behavior; the receiver; the session | §7.2 |
| L5 | While casting: `am force-stop com.nezhlabs.nezh.debug` (Claude, with R2) | How long the receiver plays its buffer after the server is gone; how its session ends; Nezh restores locally, paused, on the next start | **P4**; §7.2 buffer row |
| H1 | Notification and lock-screen controls while casting | They act on the receiver | External controls |
| H2 | Volume keys while casting | Observed only (no remote volume control in Nezh: P7) | P7 (information) |
| H3 | Bluetooth headset or car buttons, if R5 | Play/pause/next reach the receiver; no local audio | Bluetooth requirement |
| H4 | Watch for the Media3 foreground request on a return to local (seen once in tests on API 29) | Whether it happens on a real return, and with what effect | S6 open finding |

## 5. What each result decides

| Pending item (design §12) | Decided from |
|---|---|
| P1 reconnection window (20 s provisional) | N1, N2, N4 |
| P2 stop-confirmation window (5 s provisional) | A7 (time from `StopMedia` to the confirming status) |
| P11 seek settle (300 ms provisional) | A3 |
| P12 Wi-Fi or CPU lock | L2 (only if starvation is measured) |
| P3 recovery after a normal service destruction | L3, L4 |
| P4 behavior after a process death (Release) | L5 |
| P7 volume, P8 artwork | H2 (information only) |
| [A] Does `SessionEnded` after our `EndSession` mean "audio stopped"? | A7, A8 |
| Formats table and the one-token hypothesis | F1–F3 |

S7 **proposes** values and answers. The owner decides them; they go into the design document. The Debug constants change only after that decision.

## 6. Deliverables

1. `docs/cast/stage7-results.md`: per-row results (pass, fail, measured value), formats table, receiver model, Android version, and the evidence excerpts (anonymous logs).
2. Proposed values for P1, P2, P11 and answers for P3, P4, P12, with the measurements behind them.
3. Design updates (§6.3 confirmed stop, §7.2, §12) once the owner decides.

## 7. Out of scope

- Any change to playback rules, the controller or `src/main`. S7.0 is the only code change, and it is Debug-only logging.
- Release enablement (S8: licence review, telemetry review, UI entry point).
- Product UI for Cast; remote volume; remote artwork; transcoding.
- Fixing the pre-existing test flakiness found in S6. It is reported separately if the owner wants it.

## 8. Suggested order

S7.0 (emulator only, no Moto) → S7.1 → S7.2 → S7.3 → S7.4.

Each session ends with a short result note. The next session starts only with the owner's go-ahead and permission. S7.1 has to pass before the others: if A7 or A8 shows simultaneous audio, S7 stops there.
