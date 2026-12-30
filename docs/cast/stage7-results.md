# Nezh Cast — Stage 7 results

Plan: `stage7-hardware-plan.md`. Evidence: `app/build/s7/s7_1_logcat.txt` (local, not versioned), filtered to Nezh's tags (`NezhCast`, `NezhPerf`, `AndroidRuntime:E`).

## S7.1 — Session and transport (2026-12-19)

**Setup:**
- **Phone:** Moto G7 Plus (LineageOS, Android 15), Nezh Debug with S7.0 logging plus the `sent` command lines.
- **Receiver:** `cine`, which reports its model as **Chromecast HD**, on Google's Default Media Receiver.
- **Folder:** `Music/Nezh Cast Test`, 10 files.
- **Roles:** the owner pressed every control and listened.

**Stop condition:** local and remote audio were never heard at the same time.

### Results per row

| Row | Result | Evidence |
|---|---|---|
| A1 Connect with a paused queue | Pass | `CastContext` created when «Nezh Cast» opened. Session started in 1.0–4.7 s (12 sessions). The receiver loaded at the captured position and reported `PAUSED` there. |
| A2 Play / pause / play | Pass | Through the notification. Play → `PLAYING` in 86 ms. The position is kept across a pause. |
| A3 Seeks (one, then a burst of 10) | Pass | Every `Seek` reached the receiver and was applied exactly in 35–60 ms. The last one wins. The owner hears a few seconds of distortion after a seek (receiver-side; no network request was needed). |
| A4 Next / previous / natural end | Pass, with defects D4 and D5 | Natural end: the next load goes out about 10 ms after `IDLE/FINISHED`, and the gap is 0.38–0.78 s. «Previous» past 3 s seeks to 0 (standard). Stale statuses of the previous load are always dropped. |
| A5 Queue edits | Pass (owner's ear plus logs) | Play Next and Add to queue do not interrupt the receiver. Repeat One reloads the same entry at its end. A removed entry is not played. Logs do not identify entries (privacy), so the order is confirmed by ear. |
| A6 Sleep timer | **Skipped** (owner) | The shortest timer is 15 min. Not tested remotely. |
| A7 «Dejar de enviar» while playing / paused | Pass on safety, **defect D2** on position | Confirmed stop (`IDLE/CANCELED` or `IDLE/NONE`) arrives 62–88 ms after `StopMedia` (6 cases). Local always comes back paused, but at the load's start position, not where the receiver was. |
| A8 Stop not started by Nezh | Pass (native dialog, and from outside the phone) | The first A8 attempt used «Dejar de enviar» (that is A7). Repeated at 14:20:55 from the native connected-route dialog: `ENDING` → `ENDED 2154` without any Nezh command, handled as **involuntary**. Local came back **paused** at the estimate 7,692 ms (the last `PLAYING` status plus elapsed time); there was no confirming status to wipe it, so D2 did not apply. Stop from outside the phone (owner, 14:27:34): the receiver ended the session (`ENDED 2055`), handled as involuntary; local came back paused at the estimate 15,553 ms. |
| A9 Connection failure | Pass, with defects D6 and D7 | A connection cancelled before it started ended with code 2154. Local was untouched (CONNECTING keeps local mode). |

### Measurements for the pending decisions

| Item | Measured | Proposal (owner decides) |
|---|---|---|
| P2 stop-confirmation window (5 s provisional) | 62–88 ms in 6 cases | 5 s leaves a wide margin. It can stay, or go down to about 2 s. |
| P11 seek settle (300 ms provisional) | A human burst on the seek bar is 0.6–0.8 s apart. The bar seeks only on release, so coalescing never acted. | Keep 300 ms. It has little practical effect. |
| [A] `SessionEnded` after our `EndSession` | Always code **2161**, right after the confirming status | Treat 2161 as "ended by Nezh". The status remains the confirmation. |
| P1 reconnection window | Not measured (S7.3) | — |

**Session end codes seen:**
- 2161: after Nezh's `EndSession`.
- 2055: the receiver ended the session: after **5 min 01 s** idle (`IDLE/ERROR`), and when stopped from outside the phone.
- 2154: the session ended from the phone's Cast UI (native dialog), and also a connection cancelled before it started.
- 2002: a load result that arrived after the session had ended.

**Formats on the Chromecast HD:**

| Format | Result |
|---|---|
| MP3 (CBR, VBR) | Plays |
| AAC-LC `.m4a` (short and long) | Plays |
| FLAC 16-bit, 44.1 kHz | Plays |
| WAV PCM 16-bit | Sometimes plays fully; sometimes stalls in `BUFFERING` at about 200 ms, silent (D4) |
| ALAC 16-bit, 44.1 kHz | `LOAD_FAILED` (2100) |
| ALAC 24-bit, 96 kHz | `LOAD_FAILED`, or a "successful" load followed by `IDLE/ERROR` (D5) |

**Range pattern** (input to S7.2):
- **Paused load:** `bytes=0-`, dropped after about 2 MB, then short ranges near the start position.
- **While playing:** the receiver fetched the rest of a 7 MB MP3 in 2–6 s.
- **Seeks:** a backward seek requests a new range; a seek inside fetched data requests none.

### Defects found (none fixed during S7; each needs an owner decision)

- **D1 (P3), the service dies with the remote paused.**
  - **What:** when no Nezh screen is bound (Home, or Back from «Nezh Cast») and the receiver is paused, Android destroys `PlaybackService`, and `castMode.stop()` ends the session (`StopMedia` → `EndSession` → 2161).
  - **How often:** seen 7 times.
  - **When it does not happen:** while the receiver plays, the service stays in the foreground.
  - **Impact:** a product blocker for remote pause.
- **D2, the return position is lost.**
  - **What:** `RemoteContact` keeps only the last status. The confirming `IDLE` (position 0, so `n/a`) replaces the last `PAUSED` position and the last `PLAYING` estimate. Local returns at the load's `startMs`.
  - **Consequence:** with this receiver, "resume playing after a confirmed stop" is unreachable, because the confirming status never carries a position.
  - **Where:** an S3 rule (`LocalReturn.kt`).
- **D3, the content id repeats across processes.**
  - **What:** `nezh:<entry>:<seq>` restarts with `seq` 0 in a new process. After a process death the receiver still had the old media, and its `PAUSED` status was accepted as the new load's.
  - **Risk:** a stale status could count as a confirmed stop.
- **D4, a receiver stall goes undetected.**
  - **What:** the receiver stayed in `BUFFERING` for 39 s and for 4.7 min with a WAV, silent.
  - **Gap:** Nezh has no notion of a stalled receiver.
- **D5, `IDLE/ERROR` without a `MediaError` is not handled.**
  - **What:** after a "successful" load, the receiver goes to `IDLE/ERROR` and Nezh waits, until the receiver's 5 min idle end.
  - **Gap:** design §8 has no row for it.
- **D6, a connection cancelled before it starts is not reported.**
  - **What:** `onSessionEnded` without a live `gen` delivers nothing, so the controller stays in CONNECTING until the next session.
  - **Impact:** local is unaffected.
- **D7, «Dejar de enviar» is ignored while CONNECTING.**
  - **What:** the session then connects and loads, paused.

### Other observations

- The «Nezh Debug» launcher brings up «Nezh Cast»: both screens share one task. Back from «Nezh Cast» opened from its own icon closes the app (and triggers D1 when paused).
- The session log line prints `SessionView(phase=…, code=…)`. It is readable; cosmetic.
- Hand-offs are not logged with their origin: a user's "next" and an automatic skip look the same.

## S7.2 — Formats and delivery (2026-12-19)

Same setup as S7.1. F1 and F2 were mostly measured during S7.1 (see above); S7.2 added F1b, F3 and F4.

| Row | Result | Evidence |
|---|---|---|
| F1b Long ALAC from the owner's library (16-bit, 44.1 kHz, 48 MB) | Fails on the receiver, as the short ALAC did | First load: the receiver read 6.6 MB in about 1 s, then `LOAD_FAILED` (2100). Nezh classifies it OTHER (§8): it stops and waits, it does not skip. A retry: `success=true`, then `IDLE/ERROR` without `MediaError` (D5 again). The phone stayed silent. |
| F2 Range pattern | Measured | See S7.1. Concurrency was always 1; no two ranges at once. |
| F3 Next three times quickly | Pass | Three loads in 0.58 s (seq 10, 11, 12). The older loads' results came back as code **2103** and were dropped as stale, together with their statuses. The receiver ended on the last load requested. No late request reached a revoked token (no 404). An in-flight transfer of the previous token ran until the receiver closed it (by design, §7.1). |
| F4 Permission withdrawn (variant: folder removed in Nezh) | Pass on safety | Removing the folder pruned the queue to empty. Nezh sent `StopMedia`; the receiver went `IDLE/CANCELED` in 63 ms; the session stayed open, idle; the open transfer ended; no local audio. The 403/PERMISSION path itself was **not exercised**: Android has no setting to withdraw a single folder grant, and removing the folder also removes its entries from the queue. |

**Proposals from S7.2 (owner decides):**
- A `LOAD_FAILED` without `MediaError` for a format Nezh already marks NOT_DOCUMENTED (ALAC here) could be treated as a file failure, which is skipped, instead of OTHER, which stops. Today one ALAC in a queue stops remote playback until the user acts.
- The receiver downloads several MB of a format it then refuses (6.6 MB for the long ALAC). Expected with the no-conversion decision; no change proposed.

**More codes:** 2103 is the result of a load replaced by a newer one (always stale).

## S7.3 — Network loss (2026-12-19)

| Row | Result | Evidence |
|---|---|---|
| N1 / N2 Phone Wi-Fi off (about 10 s / 40 s) | Safe (local stays paused). **P1 never applied** | Playing "Army of One" since 14:36:19. At 14:37:09 the phone lost Wi-Fi: the open transfer ended, the server's accept failed, and **the SDK ended the session at once** with code **2155**. There was no `SUSPENDED`, so the 20 s reconnection window never started. Nezh handled it as involuntary: local came back **paused** at the estimate 51,100 ms. When Wi-Fi came back, **nothing reconnected**: the options turn off the reconnection service and resumed sessions. Both outages behaved the same; there was only one session to lose. |

| N3 Receiver unplugged while playing | Safe (local paused at an accurate estimate) | Playing since 14:42:45 at 53,491 ms. At 14:43:52.98 the SDK reported `SUSPENDED` (reason **2256**), and **64 ms later** `ENDED 2155`. Nezh logged the suspension, then handled the end as involuntary: local came back **paused** at the estimate 121,426 ms, which matches the 67.8 s played. |
| N4 Out of Wi-Fi range | Skipped (proposed; N1/N2 cover a phone-side loss) | — |

**The receiver plays its buffer after the loss.** The owner heard the TV go on "for a while, until the buffer ran out". The receiver had fetched up to byte 8,781,824 of 13,301,932 (about 4 min of audio at that bitrate), while the position at the loss was 51 s. So it could play for up to about 3 minutes with nobody able to stop it.

**D8 (new): the phone and the TV can overlap after a network loss.**
- **The sequence:** Nezh shows local paused, with no session, while the TV keeps playing its buffer for minutes.
- **The trigger:** if the user presses Play on the phone in that time, both sound. The user starts it, not Nezh, but it is the S7 stop condition in practice.
- **The limit:** Nezh cannot reach the receiver without a session.
- **Options to decide:** rejoin and stop the receiver when the network returns; or warn the user; or accept the limitation (design §7.2 already lists the receiver playing its buffer).
- **Not tested:** pressing Play on the phone during the overlap.

**Code:** 2155 is the session ending because the connection to the receiver was lost.

**For P1:** a suspension does happen when the receiver is lost (N3), but with the current options (reconnection service off) the SDK ends the session 64 ms later; on a phone-side loss (N1/N2) it ends at once. So the 20 s window cannot complete a resume in any measured case. Making P1 meaningful would need the SDK's reconnection turned on: an options change that `NezhCastRequirements` refuses today, and an owner decision.

## S7.4 — Lifecycle, screen and external controls (2026-12-19)

**Who ran it:** Claude, through ADB on the Moto, on the owner's explicit authorization for this session. That authorization covered starting playback on the Moto (an exception to CLAUDE.md, for Nezh Debug towards `cine` only) and `am force-stop` for L5.

**Method:** taps, keys and screenshots on the device. No one listened during most rows; each row was judged from:
- the receiver's statuses;
- the server's transfers;
- Android's state: the media session, the foreground service, the notification, and the app's local audio players (`dumpsys audio`, players in state `started`).

**Setup:** "Army of One" (AAC, 6:17) with Repeat One. **The phone was charging over USB the whole time.**

| Row | Result | Evidence |
|---|---|---|
| L1 Background 5 min (Home) | Pass | After 5 min: session PLAYING, service in the foreground, notification present, **0 local players**. Repeat One reloaded the track by itself at its end. The owner heard no cut. |
| H2 Volume keys | Expected (P7); one side effect | Nezh's session publishes **remote, fixed** volume (`REMOTE`, `FIXED`, max 0), so the keys cannot change the TV's volume. While casting, volume-up changed nothing, but **volume-down lowered the phone's speaker music volume from 5 to 4**. Shell commands could not restore it; the owner has to raise it one step. |
| H3 Media keys (the headset and Bluetooth path, `input keyevent`) | Pass | Pause → `PAUSED` in 90 ms; Play → `PLAYING` in 69 ms; Next → next track playing in 0.47 s; Previous past 3 s → seek to 0. 0 local players. |
| L4a Swipe away from Recents while playing | Pass | The task disappeared; the process, the foreground service and remote playback went on; nothing abnormal logged. |
| L2 Screen off and locked 15 min | Pass **while charging** | After 15 min: PLAYING, foreground, notification, 0 local players. Two automatic reloads with the screen off (15:05:57, 15:12:15); each file (12.7 MB) was served completely over about 3 min. No mid-track `BUFFERING`. A charging phone does not enter deep Doze, so **on battery this is not proven** (P12 open for battery). |
| H1 Lock-screen media controls | Pass | The lock screen shows Nezh's player labelled "Other device". Real taps: Pause → `PAUSED` in 42 ms; Play → `PLAYING` in 52 ms. Next and Previous were not repeated there (same session path as H3). |
| L3 Paused in the background 15 min | Not run (already evidenced) | D1 seen 7+ times in S7.1–S7.3. |
| L4b Swipe away while paused | Not run | Same mechanism as D1. |
| L5 `am force-stop` while playing | Process gone at once | 15:17:09.6: no process, no service, no notification, no local audio; nothing more can be logged. At the kill the receiver held the whole track (286 s of 377 played), so it is expected to play to the end (about 15:18:40) with no one able to stop it (design §7.2 limitation). After the restart (15:23, phone unlocked) Nezh Debug restored **paused** at 282,328 ms; the kill was at about 286 s, and Nezh saves the position every 10 s while playing. 0 local players. |
| H4 Media3 foreground request on a return to local | Not observed | No return to local happened in S7.4. |

### Second receiver: `traidor` (reports itself as Google Nest Mini, audio only), 2026-12-19 15:23–15:26

| Format | Result |
|---|---|
| MP3 CBR and VBR (short and 7:23) | Plays |
| AAC-LC, long stereo (6:17) | Plays |
| AAC-LC, 4 s mono fixture (`m4a_full`) | Starts, then `MediaError` **102** (decode). Nezh classified it FILE/DECODER and **skipped to the next track in 40 ms**: the skip rule working on real hardware. The app showed the skip notice («…cannot be decoded on this device (CAST_MEDIA_ERROR_102 (HTTP SERVED))»); its wording says "this device" for a receiver-side failure. |
| FLAC 16-bit, 44.1 kHz | Plays |
| WAV PCM 16-bit | Played its 4 s to `FINISHED`, then reloaded by Repeat One (no stall in this short test) |
| ALAC 16-bit, 44.1 kHz (short and the 48 MB long one) | `LOAD_FAILED` (2100), as on the Chromecast |

**The stop window on hardware (P2).**
- **Case:** «Dejar de enviar» at 15:26:21.00, while the receiver was already in `IDLE/ERROR` from the ALAC. It sent no new status, so the stop could not be confirmed.
- **What Nezh did:** at 15:26:26.00 it logged `stop not confirmed within the window`, sent `EndSession`, and local came back **paused** (`VOLUNTARY`).
- **Meaning:** the timeout was not taken as a confirmation, as §6.3 requires. A status that arrived before the stop request (the earlier `IDLE/ERROR`) does not count either; that is by design.

**Left as found:**
- **Repeat:** Claude turned Repeat One on for S7.4 and back off at the end.
- **Shuffle:** on, as the owner had it.
- **Phone speaker music volume:** 4 instead of 5 (H2; for the owner to restore).

---

## Physical validation of D1 and L3 — session 1 (2026-12-19, 22:00–22:41)

Owner-authorized: install Debug, ADB inspection and logs, operating the Moto and `cine` as needed for these tests. Run by Claude through ADB; no `force-stop`, no network or power tests, `traidor` not used, phone volume keys not touched (receiver volume left as found).

**Setup:**

| Item | Value |
|---|---|
| Device | moto g(7) plus (ZY226PHNRB), LineageOS `lineage_lake-userdebug 15 BP1A.250505.005`, Android 15 / API 35 |
| App | `com.nezhlabs.nezh.debug` 1.1.0 (versionCode 2), APK built 2026-12-19 20:29 from the working tree (D1 + R1 + R2), installed 22:00:15 with `install -r` |
| Release | `com.nezhlabs.nezh` untouched (lastUpdateTime 2026-12-16) |
| Receiver | `cine` (reported as Chromecast HD) only |
| Queue | Debug's restored session: the 10 files of `/sdcard/Music/Nezh Cast Test/`, shuffle on |
| Notifications | Neither app declares `POST_NOTIFICATIONS` (appop `ignore`); the media notification was posted anyway (media-session exemption), id 1001 |

**Evidence:** `app/build/s7/hardware/2026-12-19_session1/`:
- `logcat_nezh.txt`: Nezh's lines only, 150. No URLs or tokens.
- `logcat.txt`: raw capture of the listed tags; also has 33 `ActivityManager`/`MediaSessionService` lines about other apps. It is local only and was not used in this report.
- `state/*_monitor.txt`: a snapshot every 15 s of the process id, the service record (`isForeground`, type), the notification flags, the platform session state, and `curProcState`.
- `state/timeline.txt`, plus screenshots.

**Timeline:**

| Time | Event |
|---|---|
| 22:03:13 | H1 attempt 1: `cine` chosen; current entry was ALAC "21 - What To Believe.m4a" |
| 22:03:21 | Receiver `IDLE/ERROR` without `MediaError` (known D5; Nezh ignores it). Attempt voided |
| 22:03:56–22:04:01 | «Stop casting»: `StopMedia`, not confirmed in 5 s, `EndSession` (2161), local paused at 0 (D2) |
| 22:04:08 | Media NEXT ×3 while local paused (no playback) → "Moment of Surrender" (MP3, 7:23) |
| 22:05:19–22:05:25 | H1 attempt 2: `cine`; `Load autoplay=false`; receiver `PAUSED` at 0 ms, never played |
| 22:05:24 | FGS started from TOP: `isForeground=true`, type `0x2` (mediaPlayback), notification `FOREGROUND_SERVICE` |
| 22:05:44–22:10:12 | H1: Home; 4 min in the background; back to Nezh Cast |
| 22:10:21–22:23:49 | H3: Home again, same never-played paused session, 13 min 28 s in the background; back |
| 22:24:00–22:24:14 | H2: media PLAY → receiver `PLAYING`; media PAUSE → receiver `PAUSED` at 13,270 ms |
| 22:24:21–22:40:42 | H2: Home; 16 min 21 s in the background; back to Nezh Cast |
| 22:40:46 | Media PLAY → receiver `PLAYING` from 13,270 ms |
| 22:40:54 | «Stop casting»: `StopMedia`, receiver `IDLE/CANCELED` (confirmed in 81 ms), `EndSession`; local paused at 21,622 ms |

**Results:**

| Test | Result | Evidence |
|---|---|---|
| **H1** paused from the start, Home, ≥3 min | **Pass** | 16 samples over 4 min: same pid (23925), `isForeground=true`, notification `FOREGROUND_SERVICE`, platform session `PAUSED`, `curProcState=4` (foreground service). No `EndSession`, no Cast line at all in the background. Back: «Session: started · Receiver: Chromecast HD». No local audio focus request from the process |
| **H2** played, paused, ≥12 min in the background (L3) | **Pass** | 61 samples over 16 min (10-min system window ended 22:34:14): same values throughout. No `setFgs*`, `notifyInactive*`/`notifyActive*`, `ForegroundServiceStartNotAllowed`, demotion or kill line. Receiver kept the session paused; resume played from 13,270 ms (the paused position) |
| **H3** never played, ≥12 min in the background | **Pass** | 50 samples over 13 min: same values throughout, nothing logged |
| **H4** how long `cine` keeps a paused session | **More than 15 min in both cases** | Never played: paused 22:05:25, still started at 22:23:49 (18 min 24 s). After playing: paused 22:24:14, still started at 22:40:42 (16 min 28 s). No autonomous end seen; stopped observing past 15 min as agreed |

**Android versus the receiver:**
- **Android:**
  - The service stayed in the foreground because of D1's flag. With the receiver paused, Media3's own rule would have given up the foreground (H1/H3: never played; H2: past Media3's 10-min timeout).
  - The system's media-session engagement path described by AOSP (`setFgsInactiveLocked` → `notifyInactiveMediaForegroundService`, guarded by `enableNotifyingActivityManagerWithMediaSessionStatusChange`) produced **no log line on this build**, neither on engagement (PLAY) nor after the 10-min window. Its `MediaSessionService` does log at debug level (key events, playback state changes). So the feature is most likely absent or disabled on this Android 15 build. That is an inference: no flag dump was taken.
- **Receiver:** `cine` kept paused sessions beyond 15 min, whether or not they had played. This differs from the `IDLE/ERROR` case (5 min 01 s, code 2055, S7.1).

**Incidents and observations (not fixed; evidence only):**
- **ALAC (D5):** the first attempt hit the known D5 case (ALAC, `IDLE/ERROR` without `MediaError`); voided and repeated on an MP3.
- **Position jump on resume:** after the resume at 22:40:46 the receiver reported 13,270 ms, then 17,420 ms 20 ms later. Not investigated.
- **Open HTTP request:** the receiver kept one HTTP request open for the whole pause (`http #2`, 1,013,606 ms, 6.5 MB of 7.1 MB) until the session ended.
- **Foreground after the return:** after «Stop casting» the service was still in the foreground. That is Media3's rule after recent playback (its 10-min timeout), not D1's flag. Not observed to its end.
- **No harm found:** no local and remote audio at the same time, no crash, no ANR, no dropped notification posts.

**Conclusions:**
- **D1:** on this device, its requirement holds in hardware.
  - With the receiver paused and no Nezh screen in front, the service stays in the foreground and the session survives: 4, 13 and 16 min, never played and after playing.
  - Returning to Nezh shows the live session, and resuming continues at the paused position.
  - The return to local after «Stop casting» behaves as approved (D2).
- **L3:** no Android degradation of the media FGS on this Android 15 build after more than 10 min paused. This says nothing about devices whose Android has the media-session FGS feature enabled (seen on the API 37 emulator).

**Still to investigate or decide:**
1. Whether the AOSP media FGS engagement feature is enabled on stock Android 15/16 devices. If so, H2 should be repeated on such a device (or on the API 37 emulator, with a fake receiver).
2. Not covered by this session (out of scope): R1 on hardware (a cover loading late while paused), R2 on hardware (emptying the queue while casting), and process death (`force-stop` was not needed).
3. The position jump on resume and the long-lived HTTP request during a pause.
4. D5 (ALAC `IDLE/ERROR` without `MediaError`) remains open.

D1 is not closed by this report; the owner decides.

---

## Physical validation of D5 — session 2 (2026-12-20, 00:15–00:19)

Owner-authorized: D5 validation with `cine`.
- Run by Claude through ADB, with media keys and taps on the Moto. Nezh Debug was always local and paused when it moved through the queue, so there was no local audio.
- No `force-stop`, no network or power tests; `traidor` not used.

**Setup:**
- **Build:** Debug APK built 2026-12-19 23:21 (D1 + R1 + R2 + D5), installed at 00:15:07 with `install -r`. Release untouched.
- **Queue:** the 10 files of the S7 folder, restored. Shuffle stayed on; its order was mapped first with «next» while local and paused: What To Believe (ALAC), `alac_16_44`, `alac_24_96`, Moment of Surrender (MP3), `m4a_full` (AAC, 4 s), `mp3_cbr_tagged`, Army of One, `mp3_vbr_xing`, FLAC, WAV. So the two short ALACs sit right before the MP3.

**Evidence:** `app/build/s7/hardware/2026-12-20_session2_d5/`:
- `logcat_nezh.txt`: Nezh's lines only. No URL or token value: the only lines matching "token" are "media tokens revoked count=1".
- `state/timeline.txt`, plus screenshots.

**Results:**

| Test | Steps | Result | Evidence |
|---|---|---|---|
| **A** Playing into an ALAC | «Moment» playing; «previous» within 3 s → `alac_24_96` loaded with `autoplay=true` | **Pass** | `LOAD_FAILED` 2100, `mediaError[type=LOAD_FAILED detailed=n/a]` → `LoadFailed(statusCode=2100, support=NOT_DOCUMENTED) -> FILE/DECODER transfer=false`; the next entry («Moment») loaded 49 ms later and played. The `IDLE/ERROR` that followed belonged to the replaced load and was dropped as stale. No `EndSession` |
| **B** Paused on an ALAC | Paused; «previous» down to `alac_24_96` (loaded with `autoplay=false`) | **Pass** | `LOAD_FAILED` 2100 → FILE/DECODER, **no skip**. The later `IDLE/ERROR` → "ignored Failed in REMOTE_STOPPED" (one failure). Platform session `ERROR(7)`. Nezh showed «"alac_24_96k_stereo" could not be played: the audio cannot be decoded on this device (CAST_LOAD_FAILED_2100)». Then «next» loaded «Moment» paused and Play made it play |
| **C** ALAC as the session's first load | «Stop casting»; locally «previous» to `alac_16_44`; connect to `cine` | **Pass (the original D5 case)** | `load-result success=true`, then `IDLE/ERROR` with no `MediaError` → `ReceiverGaveUp(support=NOT_DOCUMENTED, outcome=SERVED) -> FILE/DECODER transfer=false`. The session stayed open («Session: started»), platform session `ERROR`, no `EndSession`, no return to local. «Stop casting» afterwards: unconfirmed (the receiver had no media, as in S7.4), `EndSession` after 5 s, local paused |
| **D** Risk 1: order of `MediaError` and `IDLE/ERROR` | «Moment» playing; «next» → `m4a_full` (AAC, the `MediaError` 102 case on `traidor`) | **Not exercised** | `cine` played it normally (PLAYING, then `IDLE/FINISHED` after 4 s, then the next entry): no `MediaError` on this receiver. The order question remains open; it needs `traidor` |

**Observations:**
- **The two D5 signals:** a short ALAC answers either `LOAD_FAILED` 2100 (A, B: 24/96) or `success` then `IDLE/ERROR` (C: 16/44). Both now take the file-failure path; neither ends casting.
- **Message wording:** the error says "cannot be decoded on this device". In remote mode the device that cannot decode is the receiver. This is the existing local message; changing it would be a separate string change.
- **The SDK's error object:** for 2100 the SDK passed a `MediaError` of type `LOAD_FAILED` with no detailed code. Nezh treats "no detailed code" as no `MediaError`, which is what the rule expects.

**Conclusion:**
- D5 behaves as approved on `cine`: skip while playing, stop with a visible error while paused, never a transfer failure, one failure per load, and the next load works.
- Still open: risk 1 (`MediaError` versus `IDLE/ERROR` order for a documented format), only reproducible on `traidor`.

D5 is not closed by this report; the owner decides.

---

## D5 risk 1 on `traidor` — session 3 (2026-12-20, 00:22–00:23)

Owner-authorized: test D with `traidor` (Google Nest Mini). Same build and queue as session 2; run by Claude through ADB.

**Setup:**
- Local and paused, «next» moved the queue to `m4a_full` («Canción de prueba», AAC, mono, 4 s).
- Then `traidor` was chosen in Nezh Cast.

**Evidence:** `app/build/s7/hardware/2026-12-20_session3_traidor/`: `logcat_nezh.txt` (89 lines, no URLs) and `state/timeline.txt`.

**The three failures seen** (all DOCUMENTED formats):

| Run | Load | `MediaError` 102 (2 callbacks) | `IDLE/ERROR` status | Nezh |
|---|---|---|---|---|
| 1 | seq 10, `m4a_full` (AAC mono), Play pressed after a paused load | 00:22:20.426 and .432 | 00:22:20.436 | `Media(detailedCode=102, outcome=SERVED) -> FILE/DECODER transfer=false` at .429; next entry loaded 23 ms later and played; the `IDLE/ERROR` and the second `MediaError` dropped as stale |
| 2 | seq 11, `mp3_cbr_tagged` (MP3 mono, 20 s). «Previous» at 00:22:31, 10.4 s into play, seeked it to 0; the error came 14.8 s after that seek | 00:22:45.938 and .940 | 00:22:45.943 | Same: FILE/DECODER from the code, skipped (Army of One played) |
| 3 | seq 13, `mp3_cbr_tagged`, about 14.7 s into playback | 00:23:04.358 and .373 | 00:23:04.383 | Same |

**Result: in 3 of 3 failures the `MediaError` arrived before the `IDLE/ERROR` status** (by 5 to 25 ms).
- Nezh decided by the detailed code (FILE/DECODER → skip), as before D5.
- D5's `ReceiverGaveUp` rule never had to decide. The later `IDLE/ERROR` arrived after the skip and was dropped as stale.
- Risk 1 did not happen in these samples. Three samples on one receiver do not prove the SDK always keeps this order.

**Observations (not investigated):**
- **`traidor` and `mp3_cbr_tagged`:** `traidor` reported `MediaError` 102 on this MP3 fixture, mono 44.1 kHz. In run 3 it came about 14.7 s into its 20 s. The S7.4 table lists MP3 as playing on `traidor`, so this fixture or its ending may be the trigger. Nezh handled it with the existing skip rule.
- **The double `MediaError`:** the SDK delivered every `MediaError` twice, a few ms apart. The second one was always dropped (stale `seq`).

**Ending:** «Stop casting» while paused: `StopMedia`, `EndSession` 38 ms later, local paused at 15,636 ms (Army of One).

---

## D5 `ReceiverGaveUp` while playing — session 4 (2026-12-20, 01:10–01:25)

Owner-authorized: one session on `cine` to validate the last D5 path not yet seen on hardware.
- Run by Claude through ADB, with media keys and taps on the Moto, under the owner's authorization.
- The owner confirmed by ear that the next track played on `cine`.
- `traidor` not used; CastLab closed. No `force-stop`, no build or install, no network or power tests.

**Setup:**
- **Device:** moto g(7) plus, API 35.
- **App:** `com.nezhlabs.nezh.debug` 1.1.0 (versionCode 2), the D5 build installed for session 2 (2026-12-20 00:15:07, APK of 2026-12-19 23:21; no source changed since). Release untouched.
- **Receiver:** `cine` (Chromecast HD).
- **Files:**
  - `alac_16_44k_stereo.m4a` (ALAC 16-bit, 44.1 kHz, stereo, 386,589 bytes);
  - control: «03 Moment of Surrender.mp3», which played on `cine` in sessions 1 and 2.
- **Queue:**
  - local and paused, media «previous» made `alac_16_44k_stereo` current;
  - Música › ⋮ › «Play next» put «Moment of Surrender» right after it (11 entries, shuffle on);
  - the order was checked in the queue sheet before connecting.

**Evidence:** `app/build/s7/hardware/2026-12-20_d5_receiver_gave_up_playing/`:
- `logcat_nezh.txt`: 46 lines (`NezhCast`, `NezhPerf`, `AndroidRuntime`), sanitized; no URI, IP, path or token.
- `timeline.txt`.
- `state/` screenshots: the menu, the queue, the chooser, the state after the skip.
- `logcat_raw.txt`: local only.

**Timeline:**

| Time | Event |
|---|---|
| 01:18:52 | Local, paused: «previous» until `alac_16_44k_stereo` is current (no audio) |
| 01:19:20 | «Moment of Surrender» → «Play next» |
| 01:19:44 | Queue checked: current ALAC, next «Moment of Surrender» |
| 01:19:54 | `cine` chosen in Nezh Cast |
| 01:20:01–02 | First load, paused (`autoplay=false`). The receiver accepted it, then `IDLE/ERROR` without `MediaError` → `ReceiverGaveUp -> FILE/DECODER transfer=false`, no skip (paused). This repeats session 2's test C |
| 01:20:09 | Media PLAY: the ALAC is loaded again with intent to play |
| 01:20:10.716 | «Moment of Surrender» `PLAYING` on `cine` |
| 01:20:28 | Check: playing (15 s), session open |
| After 01:20:28 | The owner confirmed it was audible |
| 01:24:53 | «Stop casting» (by Claude, at the owner's request) |

**The SDK sequence of the load with intent to play:**

| Time | Event |
|---|---|
| 01:20:09.716 | `Load seq=16 autoplay=true`. Format `mp4/alac 44100 Hz 2 ch 16 bits`, `castMime=audio/mp4`, `receiverSupport=NOT_DOCUMENTED` |
| 01:20:09.777 | `load-result success=true status=0 mediaError=none` |
| 01:20:09.880 | The receiver fetched the whole file (206, 386,589 bytes, complete) |
| 01:20:09.960 | Status `IDLE`, `idleReason=ERROR` (183 ms after the accepted load) |
| 01:20:09.961 | `ReceiverGaveUp(support=NOT_DOCUMENTED, outcome=SERVED) -> FILE/DECODER transfer=false` |
| 01:20:09.979 | Skip: `Load seq=17` («Moment of Surrender», MP3, DOCUMENTED), 18 ms after the failure |
| 01:20:10.131 | `load-result success=true` |
| 01:20:10.716 | `PLAYING` |

**Across the whole session:** 0 `media-error` lines (no `MediaError` reached Nezh), 0 `AndroidRuntime` errors, and no `EndSession` before the final stop.

**Ending:**
- 01:24:53.778: `StopMedia`.
- 01:24:53.862: the receiver confirmed with `IDLE/CANCELED`, 84 ms after `StopMedia`.
- Then `EndSession`; the server stopped (3 requests, `openConnections=0`).
- Local paused at 283,148 ms on «Moment of Surrender» (D2).

**Result: scenario A, validated.**
- The receiver accepted the ALAC load with intent to play, then went `IDLE/ERROR` with no `MediaError`.
- Nezh recognized `ReceiverGaveUp` and skipped to the next playable track; the MP3 was heard.
- The session stayed open until the deliberate stop.

**D5 on hardware, all paths now seen on `cine`:**

| Path | Session |
|---|---|
| `LOAD_FAILED` 2100, undocumented, playing → skip | 2 |
| Same, paused → stop with a visible error | 2 |
| `ReceiverGaveUp`, paused, first load → stop, session kept | 2, 4 |
| `ReceiverGaveUp`, playing → skip | 4 |
| `MediaError` before `IDLE/ERROR` (documented formats, `traidor`) → decided by the code, as before D5 | 3 |

**Limitations:**
- `ReceiverGaveUp` while playing was seen once.
- ALAC was not tested on `traidor` with the D5 build.
- A documented format with `IDLE/ERROR` before its `MediaError` has not been observed on either receiver.

D5 is not closed by this report; the owner decides.

---

## D5 closed (2026-12-20)

**Decision:** the owner closed D5 after reviewing session 4.

**Validated by automated tests:**
- JVM: `RemoteFailuresTest`, 5 D5 tests.
- Instrumented: 7 D5 tests in `CastRemoteModeTest`, on API 23, 29 and 37 (three runs each).

**Validated on hardware (`cine`, Moto G7 Plus, Android 15):** every D5 path, in sessions 2 and 4 (see the table in session 4):
- `LOAD_FAILED` 2100 while playing (skip) and while paused (stop with an error);
- `ReceiverGaveUp` while paused (first load) and while playing (skip; audible confirmation by the owner).

**Known limitations, kept open (not part of D5's closure):**
- `ReceiverGaveUp` while playing was seen once.
- ALAC with the D5 build was not tried on `traidor`.
- A documented format answering `IDLE/ERROR` before its `MediaError` has never been observed. On `traidor` the `MediaError` always came first (session 3, 3 of 3).
- The gateway attributes a `MediaError` to a load through the content id the SDK holds at that moment. Whether a delayed duplicate could ever be attributed to the next load is analyzed in `stage7-incident-investigation.md` ("MediaError deduplication").

---

## R1 on hardware — session 5 (2026-12-20, 01:57–01:58)

Owner-authorized (Moto and `cine`). Run by Claude through ADB.

**Criterion:** with the receiver paused (never played), a change to an entry whose cover arrives late must not drop the foreground. When the late path happens, Nezh logs `Late cover in remote mode: notification update asked for`.

**Actions:**
- Local and paused, «next» to «Canción de prueba».
- Connect to `cine`: paused load, never played.
- «Next» four times while paused: «Título de prueba» (cover), «Army of One» (cover), `mp3_vbr_xing` (none), «Título FLAC» (cover).
- «Stop casting».

**Evidence:** `app/build/s7/hardware/2026-12-20_r1_late_artwork/`: `logcat_nezh.txt` (74 lines, sanitized), `timeline.txt` (the state after each change).

**Result: the foreground held; the late path was not exercised (inconclusive for R1 itself).**
- After each of the 4 changes:
  - the service was in the foreground (`isForeground=true`);
  - the platform session was `PAUSED`;
  - the notification carried a large icon for the three entries with a cover, and none for `mp3_vbr_xing`.
- **Not exercised:** no `NezhNotification` line was logged, so no cover arrived late in this run. R1's correction is therefore only proven by the emulator tests (`LateArtworkNotificationProviderTest` and `CastForegroundTest`, with covers held by a test provider).
- **Ending:** «Stop casting» → `StopMedia`, `EndSession` 68 ms later, local paused. 0 `AndroidRuntime` errors.

---

## S7 status after D5 (2026-12-20)

Only hardware results count as validated here. Emulator or code-only evidence is marked as such.

### Plan rows (`stage7-hardware-plan.md` §4)

| Row | Status | Evidence / what is missing |
|---|---|---|
| A1 Connect, paused queue | Validated | S7.1; sessions 1–5 (more than 15 connections) |
| A2 Play / pause | Validated | S7.1; sessions 1, 2 |
| A3 Seeks | Validated | S7.1 (P11 measured) |
| A4 Next / previous / natural end | Validated, with D4 open | S7.1; D5 closed |
| A5 Queue edits while casting | Validated | S7.1 (by ear and logs); «Play next» also in session 4 |
| A6 Sleep timer while casting | **Not tested** | Skipped in S7.1 (shortest timer 15 min). «End of song» on a short track would take about 1 min |
| A7 «Dejar de enviar» | Validated, D2 closed | S7.1; local comes back paused at the receiver's position (sessions 1–5) |
| A8 Stop from outside Nezh | Validated | S7.1 (native dialog, TV side) |
| A9 Connection failure | Validated; D6 and D7 closed 2026-12-20 | S7.1 |
| F1 Formats | Measured | S7.1, S7.4 (both receivers); ALAC now handled by D5 |
| F2 Range pattern | Measured | S7.1, S7.2 |
| F3 Quick next | Validated | S7.2 |
| F4 Permission withdrawn | Validated on safety only | The 403/PERMISSION path was not exercised: Android has no per-folder revoke |
| N1/N2 Phone Wi-Fi loss | Safe; P1 never applies | S7.3 (code 2155, no suspension); D8 open |
| N3 Receiver unplugged | Safe | S7.3 (`SUSPENDED` then `ENDED` 64 ms later) |
| N4 Out of range | Skipped | Covered in substance by N1/N2 |
| L1 Background while playing | Validated | S7.4 |
| L2 Screen off 15 min | Validated **while charging only** | S7.4; on battery not proven (P12 open) |
| L3 Paused in the background | Validated on this device | Session 1 (H1 4 min, H3 13 min, H2 16 min after playing), Moto LineageOS Android 15. Other Android builds: open |
| L4a Swipe away while playing | Validated | S7.4 |
| L4b Swipe away while paused | **Not run on hardware** | Behavior decided by the owner (casting ends); covered only by an emulator test (`CastForegroundTest`) |
| L5 Process killed | Measured | S7.4 (P4) |
| H1 Lock-screen controls | Validated for play/pause | S7.4; next/previous there not repeated |
| H2 Volume keys | Information | S7.4 (remote fixed volume; one side effect on the phone's volume) |
| H3 Media keys | Validated | S7.4; also used throughout sessions 2–5 |
| H4 Media3 foreground request on a return to local | No problem seen | Returns to local in sessions 1–5 without an error (`AndroidRuntime` 0); the API 29 test race never appeared on hardware |

### Pending decisions (design §12)

| Item | Measured | Status |
|---|---|---|
| P1 reconnection window (20 s) | The SDK ends the session at once (phone side) or 64 ms after `SUSPENDED` (receiver side); a resume was never seen | **Owner decision:** the window cannot complete with reconnection off. Keep it as is, or decide on the SDK's reconnection (a `NezhCastRequirements` change) |
| P2 stop confirmation (5 s) | 62–88 ms (S7.1), 81 and 84 ms (sessions 1 and 4); the unconfirmed cases (receiver already in `IDLE/ERROR`) ended by the window, correctly | **Owner decision:** keep 5 s, or about 2 s |
| P11 seek settle (300 ms) | Human bursts 0.6–0.8 s apart; the bar seeks on release | Proposal: keep 300 ms |
| P12 Wi-Fi or CPU lock | No starvation while charging | **Open:** a battery run (screen off, not charging) is needed |
| P3 recovery after a service destruction | D1 | Accepted for this device |
| P4 process death | L5 | Answered (receiver plays its buffer; restore paused) |
| [A] meaning of 2161 | Always after Nezh's `EndSession` | Answered |

### Open S7 items

| Item | Status | Needs |
|---|---|---|
| R1 late cover on hardware | Foreground held, late path not triggered (session 5) | Only emulator proof; a late cover cannot be forced on the device. Accept the emulator proof, or try a large uncached cover |
| R2 queue emptied while suspended | No hardware evidence; a resume never happens with reconnection off | Tied to P1. The one-line fix (`scheduleReconcile()` after a resume) is designed but not approved |
| L3 on other Android builds | The Moto build shows none of the system's media FGS demotion lines; the API 37 emulator does track media FGS | A stock Android 14+ device; or an API 37 emulator run with the fake link (emulator evidence only) |
| Resume after a long pause (incident 2) | The receiver jumped 4.15 s and advanced slowly after 16 min | A listening test (`stage7-incident-investigation.md` §2.9) |
| D4 WAV stall | Open | Design decision (no stall detection exists) |
| D6, D7 connection edge cases | Open | Small controller fixes to design |
| D8 receiver plays its buffer after a phone-side loss | Open | Owner decision (rejoin, warn, or accept) |
| `mp3_cbr_tagged` on `traidor` | Observation | Not a Nezh defect so far; optional diagnosis |

S7 is not closed: A6, L4b on hardware, P12 on battery, the decisions above and the open defects remain.

---

## Decisions P1, P2, P11 (owner, 2026-12-20)

Recorded in `stage6r-b1-design.md` §12, and applied in `DebugCastTimings` (Debug only; Release has no Cast).

| Item | Decision | Applied |
|---|---|---|
| P2 stop confirmation | **2 s** (confirmations measured at 62–88 ms) | `STOP_CONFIRMATION_WINDOW_MS` 5,000 → 2,000. JVM 725/0, builds and `lintVitalRelease` OK, `castgateway` 9/9 (API 37). On the Moto from 02:05:20; it acted once in session 6 (an unconfirmed stop ended after 2 s) |
| P11 seek settle | **300 ms**, unchanged | No code change |
| P1 reconnection window | **Postponed.** With the SDK's reconnection off there is no effective window; no new reconnection | The 20 s constant stays, only bounding the suspended state |

---

## A6 sleep timer «at the end of the current song» while casting — session 6 (2026-12-20, 02:05–02:18)

Owner-authorized (Moto and `cine`); run by Claude through ADB, including the UI taps.

**Evidence:** `app/build/s7/hardware/2026-12-20_a6_sleep_timer_end_of_song/`:
- `logcat_nezh.txt`: 117 lines, sanitized.
- `timeline.txt`.
- `state/monitor.txt`: a snapshot every 30 s.
- Screenshots.

**Attempts 1 and 2 (void):** «Título FLAC» (20 s). Over ADB, the timer menu did not open in time and the track ended without a timer. Without a timer, Nezh loaded the next entry (`tone_pcm`) as expected. These are not a failure of Nezh, but they do not count.

**Attempt 3 (counts), «Army of One» (AAC, 6:17):**

| Time | Event |
|---|---|
| 02:10:50 | `PLAYING` on `cine` (seq 6) |
| 02:11:11.544 | `PlaybackService: Sleep timer: EndOfSong` (set from Now Playing › ⋮ › Sleep timer) |
| 02:11–02:17 | Monitor every 30 s: same process, foreground, platform session `PLAYING` |
| 02:17:07.588 | The receiver's `IDLE/FINISHED` for seq 6 |
| 02:17:07.591 | `Sleep timer: null` (cleared) |
| 02:17:07.593 | `NezhCast: sleep timer: stopped at the end of the song` |
| 02:17:30 | Platform session `PAUSED` at 376,883 ms (the end), still «Army of One» |

**Checks:**
- No `Load` after 02:17:07 (the next entry was not loaded).
- No `EndSession`: the session stays open, paused at the end. That is the design: the timer stops playback, not casting.
- 0 local players in `started` (`dumpsys audio`).
- No `AndroidRuntime` error.

**Afterwards:** «Stop casting» at 02:18:14. The receiver, already at its end, sent no confirming status. After the new 2 s window Nezh logged "stop not confirmed within the window", sent `EndSession`, and local came back paused. The timer was already cleared, and the next sessions (7, 8) played and paused normally.

**Result: A6 validated on hardware** («end of song» mode, one run). The 15–60 min modes were not tested remotely.

---

## L4b swipe Nezh away from Recents while the receiver is paused — session 7 (2026-12-20, 02:18–02:20)

Owner-authorized; run by Claude through ADB (the system's Recents view, a swipe on Nezh's card). No `force-stop`.

**Evidence:** `app/build/s7/hardware/2026-12-20_l4b_swipe_away_paused/`: `logcat_nezh.txt` (28 lines), `timeline.txt`, `state/snapshots.txt`, screenshots.

**Steps:**
- Connect to `cine`; «Army of One» loaded paused.
- Play (02:18:59), then pause at 1,501 ms (02:19:01).
- Recents, then the card swiped up (02:19:19).

**Before the swipe:** same process, service in the foreground, platform session `PAUSED`, notification present.

**After the swipe** (all within 45 ms, 02:19:19.88–.93):
- `Pause` (Nezh's `onTaskRemoved`: nothing was playing);
- tokens revoked, server stopped (`openConnections=0`);
- `StopMedia`, `EndSession`, then `ENDED 2161` from the SDK.

**State afterwards:**
- No service record, no foreground, no notification, no platform session.
- The **process stayed alive** (the same pid). Android did not kill it; only the service ended.
- 0 local players, also 10 s later.

**Result: L4b validated on hardware.** Swiping Nezh away while the receiver is paused ends casting cleanly, as the owner decided in S7. The receiver's session ends because Nezh ends it (`stopReceiverApp=true`), not because the phone's process died.

---

## Resume after a long pause — session 8 (2026-12-20, 02:20–02:40)

Owner-authorized; run by Claude through ADB; **the owner listened at the resume.** No seeks during the test.

**Evidence:** `app/build/s7/hardware/2026-12-20_long_pause_resume/`:
- `logcat_nezh.txt`: 35 lines.
- `timeline.txt`.
- `state/tcp.txt`: the server connection's TCP state and send queue, read-only from `/proc/net/tcp*`, addresses removed.

**Track:** «Moment of Surrender» (MP3, 7:23).

| Time | Event |
|---|---|
| 02:20:21.047 | `PLAYING` from 0 |
| 02:21:15.625 | Pause → receiver `PAUSED` at **54,102 ms** (54.5 s played) |
| 02:21–02:36 | Paused for **15 min 38 s**; service in the foreground |
| 02:36:54.077 | `Play` |
| 02:36:54.244 | Receiver: `PLAYING`, position **58,240** (+4,138 ms over the paused position) |
| 02:36:54.291 | 58,251 |
| 02:36:55.222 | 58,254 |
| 02:36:58.704 | 58,741 |
| After the resume | **The owner: it continued where it had paused (about 54 s), and everything sounded right** |
| 02:39:37 | The open HTTP request (opened at the first Play) completed: the rest of the file, 6,058,282 bytes, open 19 min 16 s |
| 02:39:54.321 | «Stop casting»: `StopMedia`; confirmed by `IDLE/CANCELED` in 88 ms; `EndSession` |
| 02:39:54.421 | Local back paused at **234,447 ms** |

**TCP state of the server connection:**
- At the pause, before the resume and 10 s after it, the phone's send queue was the same: 384,720 bytes, unchanged.
- So no data flowed from the phone around the resume, and the receiver played from what it already held.

**Result: no audible jump, no silence, no slow playback.**
- **Where the 4.1 s "jump" comes from:** the receiver's **report**, not the audio.
  - At the resume it reported a position 4.1 s ahead of where the audio was. Its reported position then hardly moved until the audio caught up: 58,741 at 02:36:58.704 matches 54,102 plus the 4.6 s elapsed.
  - The same pattern was seen in session 6: a jump from 316 to 4,754 ms 82 ms after starting, on a freshly paused load. So it is not specific to long pauses.
- **Effect on Nezh:** for about 4 s after a resume, the position Nezh shows, and the D2 estimate if the user stopped then, can be up to about 4 s ahead. After that it is right: the return position at 02:39:54 was 234,447 ms against an expected 54.1 s + 180.2 s = 234.3 s.
- **Incident 2 is therefore a reporting artifact of the receiver**, with a short effect on the shown position. No audio problem. No correction proposed. A possible later refinement: do not extrapolate a `PLAYING` status that jumps ahead right after a `Play`. It would need the owner's approval and belongs with D4.

---

## S7 status update (2026-12-20, after sessions 6–8)

Changes to the table in "S7 status after D5":

| Row / item | New status |
|---|---|
| A6 Sleep timer while casting | **Validated on hardware** («end of song», session 6). The minute modes not tested remotely |
| L4b Swipe away while paused | **Validated on hardware** (session 7) |
| P2 | **Decided, 2 s**, applied in Debug; acted correctly once on hardware (session 6) |
| P11 | **Decided, 300 ms** |
| P1 | **Postponed** (no effective window with reconnection off) |
| Resume after a long pause (incident 2) | **Resolved as a receiver reporting artifact**: audio correct (owner), a short position-display effect. No correction |
| D4, D6, D7, D8 | Reviewed; diagnoses and proposals in `stage7-incident-investigation.md` ("Review of D4, D6, D7 and D8"). Not implemented |

**Still open in S7:**
- P12 on battery (screen off, not charging);
- R1's late path on hardware (emulator proof only);
- R2 suspended (tied to P1);
- L3 on other Android builds;
- the owner's decisions on D4, D6, D7 and D8.

---

## D6 and D7 on hardware — session 9 (2026-12-20, 02:49–02:51)

Owner-authorized (Moto, `cine`). Run by Claude through ADB. No music started: every load was paused (local was paused). Debug build of 02:05:20 (without the D6 fix).

**Evidence:** `app/build/s7/hardware/2026-12-20_d6_d7_connecting/`: `logcat_nezh.txt` (104 lines, sanitized), `timeline.txt`, screenshots.

**Connection windows measured:** from `STARTING` to `STARTED`, 5.1, 3.1, 3.6 and 3.8 s.

| Attempt | Action | Result |
|---|---|---|
| D6 #1 | `cine`, then the Cast button at once | The native dialog opened only after the start; normal session, paused load. Not reproduced |
| D7 #1 | `cine`, then Nezh Cast «Stop casting» at once | The tap landed while the chooser closed (no log line); normal session. Not effective |
| **D7 #2** | `cine`, wait for "starting", then «Stop casting» | **Reproduced:** 02:50:26.625 "ignored StopCasting in CONNECTING"; `STARTED` 02:50:29.117; `Load autoplay=false`, paused at the saved position. No audio |
| D6 #2 | `cine`, after "starting" the native dialog's STOP CASTING | **Not reproduced:** the SDK completed the start (02:50:52.7), loaded paused, then ended the started session (`ENDED 2154`, 02:50:56.6). Nezh: involuntary end, local paused (correct) |

Every session was ended normally afterwards; 0 `AndroidRuntime` errors.

**Conclusions:**
- **D7:** reproduced on hardware, as documented.
- **D6:** an end before the start could not be produced from the UI. It is shown by code and tests (`stage7-incident-investigation.md`, "Investigation of D6 and D7"), where a fix is implemented in the debug gateway and passes its tests; not validated on hardware.
- **Both stay open.**


---

## D6 normal flow — session 10 (2026-12-20, 03:12–03:16)

Debug with the D6 fix (installed 03:12:33), `cine`. The owner started remote playback. Evidence: `app/build/s7/hardware/2026-12-20_d6_normal_flow/` (61 log lines, sanitized, 0 `AndroidRuntime`).

| Step | Result |
|---|---|
| 1 Connection | `STARTING` 03:12:57.6 → `STARTED` 03:13:01.4 (3.8 s) |
| 2 Paused load | `Load gen=1 autoplay=false` at 234 447 ms; receiver `PAUSED` |
| 3 Remote playback (owner) | `Play` 03:15:27.654 → `PLAYING`; the owner confirmed audio on `cine` |
| 4 «Stop casting» (established) | `StopMedia` → `IDLE/CANCELED` → `EndSession` → local at 270 462 ms, paused (VOLUNTARY); 0 local players started |
| 5 Second connection | `STARTED` 03:16:17.8 (4.0 s), `Load gen=2` paused at 270 462 ms; then stopped normally |

No `PlayerNotRunning`, no failed start, no regression.

## D7 fix — session 11 (2026-12-20, 03:50–03:52)

Debug with D6 and D7 (installed 03:50:44), `cine`. No music started; local paused at 270 462 ms throughout. Evidence: `app/build/s7/hardware/2026-12-20_d7_fix/` (42 lines, sanitized, 0 `AndroidRuntime`).

| Attempt | Result |
|---|---|
| Stop 0.12 s after `STARTING` | Cancel logged 03:51:18.469; the controller logged «session start failed code=-1; local untouched»; SDK `ENDED 2161` 03:51:18.473 without a start; no load |
| Stop 0.9 s after `STARTING` | Same: cancel 03:51:33.324, `ENDED 2161` 03:51:33.327; no load |
| Normal connection afterwards | `STARTED` after 5.3 s, `Load gen=1` paused; «Stop casting» → local at 270 462 ms, paused |

**Totals:** one load in the whole session (the normal connection's), no remote playback.

**Not observed on hardware:** the late start of a cancelled session (tests only). Compared with session 9, the SDK now ends the session before it starts, because the gateway itself calls `endCurrentSession` while starting.

**D6 and D7 stay open** pending the owner's review.

## D6 closed; D7 audit (2026-12-20)

**D6 closed** (owner decision). Grounds:
- the cause is shown by code and tests;
- the fix passes its tests;
- session 10 showed no regression in normal connections on the Moto and `cine`.

The 2154 end before the start was not reproduced on hardware: it could not be produced from the UI.

**D7, audit** (`stage7-incident-investigation.md`, "D7 audit"):
- **Found:** the late callbacks of an earlier stopped session were no longer recognized after a second stop.
- **Fixed in the Debug gateway:** a weak identity set of stopped sessions. 4 new tests, failing before and passing after.
- **No new hardware session.**

**Separate open findings:**
- a test isolation problem in `CastGatewayTest`;
- an API 29 foreground crash in `playback.cast`.

**D7 stays open** until the owner reviews.

**D7 closed** (owner decision, 2026-12-20 evening).
- **Kept:** the multiple-stopped-session fix (weak identity set), its tests and its documentation.

## Service lifetime on hardware — session 12 (2026-12-20, 23:01–23:06)

Debug installed 23:01:11 (D6, D7 with the weak set). The Release app was not touched. No audible playback: every load was paused (local paused at 270 462 ms). Evidence: `app/build/s7/hardware/2026-12-20_service_lifetime/`:
- `service_samples.txt` (`dumpsys` of `PlaybackService` and its notification at each step);
- `am_events.txt` (system service events);
- `logcat_nezh.txt` (112 lines, sanitized, 0 `AndroidRuntime`).

| Step | `cine` (Chromecast HD) | `traidor` (Google Nest Mini) |
|---|---|---|
| Nezh Cast open | Bound, not started, not foreground | Same |
| Connected, paused load | Start 3.8 s → foreground + started (`lastStartId` 6) | Start 0.23 s → foreground + started (`lastStartId` 4) |
| «Stop casting» | `ENDED 2161`, local paused (VOLUNTARY); out of the foreground, still started | Same |
| Home | No binding; started; paused notification | Same |
| Idle stop by Android | 23:03:06.790, about 58 s after Home | 23:05:46.929, about 55–60 s after Home |

**Conclusions:**
- The service lifetime after Cast is the same with both receivers.
- It is legitimate: started and paused, then stopped by the system.
- Analysis: `stage7-incident-investigation.md`, "PlaybackService lifetime, foreground and test isolation".

## R2 while suspended: fixed in code (2026-12-21)

- **Fix:** the queue change made while suspended is reconciled on the resume (one line in `CastModeController`). Details: `stage7-d1-d2-fix-design.md`, "R2 while suspended".
- **Automated:** 4 tests; API 23, 29 and 37, 3 runs each.
- **Physical:** pending (no resume seen on hardware; P1). Listed as HB-4 in `hardware-battery.md`, the cumulative hardware list from now on.
- **R2 stays open** until the owner reviews and the physical item can be run.
