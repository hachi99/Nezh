# Nezh Cast — Investigation of the S7 incidents: D5, resume position, open HTTP request

Status:
- **Diagnosis:** done (2026-12-19).
- **D5: closed (owner, 2026-12-20).**
  - Implemented with the owner's authorization (see "Implementation — D5" at the end).
  - Validated by JVM and instrumented tests on API 23, 29 and 37.
  - Validated on `cine` (`stage7-results.md`, sessions 2 and 4: every D5 path, including `ReceiverGaveUp` while playing, heard by the owner).
  - Risk 1 checked on `traidor` (session 3): in 3 of 3 failures the `MediaError` came before `IDLE/ERROR`.
  - The known limitations stay listed in `stage7-results.md` ("D5 closed").
- **Incident 2:** tested on hardware with the owner listening (2026-12-20, `stage7-results.md` session 8). The audio resumed correctly; the 4.1 s jump is in the receiver's position report only, and lasts a few seconds. No correction.
- **Incident 3:** unchanged. Session 8 also showed the open request completing normally once the receiver needed more data.
- **S7:** not closed.

**Sources:**
- The physical session of 2026-12-19, 22:00–22:41 (`docs/cast/stage7-results.md`, "Physical validation of D1 and L3 — session 1"), and its logs in `app/build/s7/hardware/2026-12-19_session1/` (`logcat_nezh.txt`, `state/`).
- The earlier S7.1–S7.4 results (same file).
- The current code: `CastFormatPolicy.kt`, `CastMediaServer.kt`, `CastDelivery.kt`, `SafMedia.kt`, `RemoteStatus.kt`, `RemoteFailures.kt`, `RemoteTrackRules.kt`, `CastModeController.kt`, and in `src/debug` `CastGateway.kt`, `CastTranslation.kt`, `GatewayLog.kt`.
- The existing JVM tests, run again for this investigation: `CastMediaServerTest` 19/19, `CastFormatPolicyTest` 10/10, `RemoteStatusTest` 6/6, `RemoteFailuresTest` 7/7.

**How positions are logged:**
- `sdk[pos=…]` is `MediaStatus.streamPosition` as the receiver sent it (`CastGateway.kt:267`).
- `t=` is the phone's `elapsedRealtime` when the status arrived.
- `nezh[pos=…]` is the same value after `CastTranslation`: an IDLE status with position 0 becomes "no position".

---

## 1. D5 — ALAC: `IDLE/ERROR` without a `MediaError`

### 1.1 Symptom
- The first H1 attempt (22:03) loaded the current entry "21 - What To Believe.m4a".
- The receiver accepted the load, then went `IDLE/ERROR` within 1.5 s with no `MediaError`.
- Nezh stayed in remote mode, paused, and did nothing. The attempt was voided by stopping casting.

### 1.2 Evidence
`logcat_nezh.txt`:

| Time | Line (abridged) |
|---|---|
| 22:03:19.482 | `load seq=0 container=mp4 codec=alac sampleRate=44100 channels=2 bits=16 castMime=audio/mp4 receiverSupport=NOT_DOCUMENTED mime=audio/mp4` |
| 22:03:19.509 | `sent Load gen=1 seq=0 startMs=0 autoplay=false` |
| 22:03:19.974 | `status sdk[state=5 (LOADING)] nezh[LOADING]` |
| 22:03:19.978 | `load-result sdk[success=true status=0 mediaError=none]` |
| 22:03:21.445 | `status sdk[state=1 (IDLE) idle=4 (ERROR) pos=0 dur=-1]`: no `MediaError` callback |
| 22:03:21.459 | `http #1 GET range=bytes=0- status=206 bytes=6684672 ms=1243 … type=audio/mp4 length=48251393 complete=false client disconnected after 6684672 bytes` |
| 22:03:56–22:04:01 | «Stop casting»: `StopMedia`; no confirming status (the receiver had no media any more); `EndSession` after the 5 s window |

**Earlier evidence (`stage7-results.md`):**
- **AAC-LC in the same container:** `.m4a`, `audio/mp4`, short and long, plays on `cine` (S7.1) and on `traidor` (S7.4).
- **ALAC 16/44.1 (short and the same 48 MB file):** `LOAD_FAILED` (2100) on both receivers.
- **ALAC 24/96:** `LOAD_FAILED`, or a "successful" load followed by `IDLE/ERROR`.
- **When the receiver gives up:** it ends a session left in `IDLE/ERROR` after 5 min 01 s (code 2055).
- **The owner's library:** 107 ALAC and 202 AAC among its `.m4a` files (S7 inventory; codecs only).

**Format policy:**
- `castFormat` reads the container from the file's first bytes and the codec from `MediaExtractor`, never from the extension or the provider's MIME. MediaStore reports `.m4a` as `audio/mpeg`, which is ignored.
- `mp4` with `audio/alac` gives `("alac", NOT_DOCUMENTED)` and MIME `audio/mp4` (`CastFormatPolicyTest.alacIsNotInGooglesList`).
- Google's "Supported Media for Google Cast" lists FLAC, HE-AAC, LC-AAC, MP3, Opus, Vorbis, WAV (LPCM) and WebM, with the MP4 container. ALAC is not mentioned (as read on 2026-12-18 and quoted in `CastFormatPolicy.kt`).

### 1.3 Reconstructed sequence
1. Delivery opens the SAF file, sniffs it as MP4 with ALAC 16/44.1 stereo, declares `audio/mp4` and registers a token.
2. The receiver accepts the `Load`. `success=true` only means the receiver took the request.
3. It fetches `bytes=0-` and reads 6.68 MB in 1.24 s, then closes the connection.
   - The server answered 206 with `length=48251393`, the file's size on the phone, so it sent the original bytes from the start.
4. The receiver reports `IDLE/ERROR` with no `MediaError`.
5. In Nezh, `idleMeaning(ERROR) = FAILED`, and `onPlaybackStatus` does nothing for it ("a failure comes as MediaFailed"). No `MediaFailed` comes, so the controller stays in `REMOTE_PAUSED` with a load the receiver no longer has.
6. «Stop casting» sent `StopMedia`. No status followed, so the stop was unconfirmed and resolved by the 5 s window (as also seen in S7.4).

### 1.4 Cause
**Identified, with a strong inference:** the receiver does not decode ALAC.
- The same MIME (`audio/mp4`) and container (MP4) work with AAC on both receivers, so neither the MIME nor the container is the cause.
- The server delivered the original bytes with a correct 206 response.
- Two receiver models refuse ALAC (as `LOAD_FAILED` or `IDLE/ERROR`), and Google's list does not include it.
- The receiver's exact internal error is unknown: the Default Media Receiver gave no `MediaError` and there is no receiver console.

**The Nezh gap (demonstrated in the code):** two receiver answers are not mapped to the file-failure path.
- `IDLE/ERROR` without `MediaError`: no reaction at all (D5).
- `LOAD_FAILED` without `MediaError`: classified OTHER, which stops without skipping (S7.2); on the session's first load it even counts as a transfer failure and ends casting.

### 1.5 Demonstrated / not demonstrated
- **Demonstrated:**
  - `CastFormatPolicy` classifies ALAC correctly: by codec, not by extension, and NOT_DOCUMENTED.
  - The MIME sent was `audio/mp4`.
  - The bytes were the originals, from offset 0.
  - AAC in the same container plays.
  - Nezh ignores `IDLE/ERROR` without `MediaError`.
- **Not demonstrated:**
  - The receiver's internal reason.
  - Whether some Cast device decodes ALAC.
  - Whether `IDLE/ERROR` without `MediaError` also happens for causes other than an unsupported codec, for example a network failure mid-stream. Not seen so far: the network failures of S7.3 ended the session instead.

### 1.6 User impact
- **One ALAC entry blocks the queue.** The UI shows the entry paused; Play sends `Play`, which the receiver (with no media) ignores. Nothing happens until the user skips, or until the receiver ends the session after about 5 min (involuntary return, paused).
- **If that entry was playing after a natural advance, remote playback simply stops.**
- **It is common:** about a third of the owner's `.m4a` files are ALAC, so with shuffle this is likely.
- **Cost on each attempt:** the receiver downloads several MB of a file it refuses (6.7 MB here). That follows from the no-conversion decision, and nothing breaks.

### 1.7 Recommended minimal correction (not implemented; needs authorization: it changes the §8 failure rules)
**Treat a receiver that gives up on a load it accepted as a failure of that load**, decided as the existing rules decide:
1. Add a signal for `IDLE/ERROR` of the current `seq` after a successful load, e.g. `RemoteFailureSignal.ReceiverGaveUp`.
   - A later `MediaFailed` for the same `seq` is then dropped by the state machine (`Failed` is not accepted from `LOAD_FAILED`/`REMOTE_STOPPED`), so the order of the two signals does not matter.
   - No timer is needed.
2. Classify it with the format verdict the delivery already computes (carried to the controller with `DeliveryResult.Ready`):
   - **Verdict NOT_DOCUMENTED or OUTSIDE_DOCUMENTED_LIMITS → FILE/DECODER:** skip if playing, otherwise stop and show the error, exactly like `MediaError` 102 on `traidor` (S7.4).
   - **Any other verdict → OTHER:** stop and report, nothing skipped. `firstLoad` is already false after a successful load, so this never counts as a transfer failure.
3. **Optional, same rule:** `LOAD_FAILED` (2100) without `MediaError` for a NOT_DOCUMENTED or OUTSIDE_DOCUMENTED_LIMITS verdict becomes FILE/DECODER instead of OTHER (the S7.2 proposal).
   - This also stops one ALAC first in the queue from ending the whole session as a transfer failure.

**Not recommended without an explicit owner decision:** skipping undocumented formats before sending them. That changes the approved policy ("attempt every format, serve originals, log").

### 1.8 Tests to verify it
- **JVM (`RemoteFailuresTest`):** the new signal with each verdict → FILE/DECODER or OTHER, never a transfer failure; `LoadFailed` with a NOT_DOCUMENTED verdict.
- **Instrumented (`CastRemoteModeTest` with `FakeCastLink`):**
  - Playing, then `IDLE/ERROR` with a NOT_DOCUMENTED verdict → skips to the next entry.
  - Paused, then the same → `REMOTE_STOPPED` with the error, and a «next» then loads normally.
  - `IDLE/ERROR` followed by a late `MediaFailed` → one failure only.
  - A documented format with `IDLE/ERROR` → stops, no skip.
- **Fail first:** each of these fails today (the controller stays in `REMOTE_PAUSED`/`REMOTE_PLAYING`).

### 1.9 Physical validation
Yes, short. A queue with an ALAC between two MP3s on `cine`:
- playing: it should skip within about 2 s;
- paused on the ALAC: it should show the error without waiting 5 min.

`traidor` optional.

---

## 2. Position jump on resume after a 16-minute pause

### 2.1 Symptom
- **First resume status:** at 22:40:46.189, 13,270 ms, the position where it had paused.
- **20 ms later:** 17,420 ms.
- **«Stop casting» 8 s later:** local came back paused at 21,622 ms.

### 2.2 Evidence
`logcat_nezh.txt`; `t` is the phone's elapsed time when each status arrived.

| Time | t (ms) | Receiver state | Receiver position (ms) | Note |
|---|---|---|---|---|
| 22:24:14.727 | 142038650 | PAUSED | 13,270 | after `Pause` |
| (16 min 31 s paused; no status, no command) | | | | |
| 22:40:46.116 | 143030039 | — | — | `sent Play` |
| 22:40:46.189 | 143030112 | PLAYING | **13,270** | 73 ms after Play |
| 22:40:46.209 | 143030132 | PLAYING | **17,420** | +4,150 ms in 20 ms |
| 22:40:46.668 | 143030590 | PLAYING | 17,429 | +9 ms in 458 ms |
| 22:40:47.169 | 143031091 | PLAYING | 17,439 | +10 ms in 501 ms |
| 22:40:50.670 | 143034592 | PLAYING | 17,791 | +352 ms in 3,501 ms |
| 22:40:54.419 | — | — | — | `sent StopMedia` |
| 22:40:54.500 | 143038423 | IDLE/CANCELED | 0 (no position) | confirms the stop |
| 22:40:54.518 | — | — | — | `back to local: position=21622 play=false (VOLUNTARY)` |

**Other evidence:**
- No `Seek` was sent, and no status was `BUFFERING`.
- No new HTTP request: the open request `http #2` continued (section 3).
- The file is the 7:23 MP3 (7,369,002 bytes, 443,226 ms): about 133 kbps on average, which fits 128 kbps CBR plus an ID3 tag of about 270 KB. So the byte positions follow time linearly.

### 2.3 Reconstructed sequence
1. **Pause:** the receiver reported PAUSED at 13,270.
2. **The 16 min:** no status arrived. The controller kept `shownStatus` and `RemoteContact.positioned` = PAUSED 13,270 at t=142038650. An estimate of a PAUSED status does not advance (`estimatePositionMs`), so Nezh showed 13,270 throughout.
3. **Play:** two receiver statuses 20 ms apart, 13,270 then 17,420. Nezh accepted both:
   - same `seq`;
   - `awaitingPlaying=true`, and both are PLAYING;
   - `shownStatus` follows the latest.
4. **After the jump:** the receiver's own position advanced about 0.37 s in 4.46 s, while it kept reporting PLAYING. `estimatePositionMs` extrapolates a PLAYING status at rate 1.0, so Nezh's shown position ran ahead of the receiver's between statuses, and was pulled back at each status.
5. **Stop:** the confirming IDLE has no position, so D2 used the last positioned status (PLAYING 17,791 at t=143034592) estimated up to the confirmation (t=143038423): 17,791 + 3,831 = **21,622**. That is exactly D2's approved rule.

### 2.4 Cause
**Nezh's controller: ruled out.**
- Every position Nezh used is one the receiver reported, or D2's approved extrapolation of one.
- Nezh sent no `Seek`, and the jump appears in the receiver's raw `MediaStatus.streamPosition`.

**Receiver behavior, hypotheses in order of probability:**
1. **Stale position at pause; the jump is a correction.** When it paused, the receiver's pipeline had already taken in audio beyond 13,270; on resume it reports where its media element really is. The slow advance afterwards (0.08 to 0.1 of real time) would be the pipeline refilling or the audio output restarting after a long idle, reported as PLAYING instead of BUFFERING.
   - **Weak hint:** 4,150 ms is about the play time of one 64 KiB block at 128 kbps (4,096 ms), the server's write unit.
2. **The receiver dropped its decoded pipeline during the long pause and rebuilt it on Play**, resuming from where its demuxer or byte position was rather than from the reported time, then refilling from the open connection.
   - This would explain both the jump and the slow advance.
   - The connection did not need to reopen: it was still open (section 3).
3. **Delivery was slow after the idle** (Wi-Fi power saving on either side after 16 min with no traffic), so the receiver starved while reporting PLAYING.
   - It explains the slow advance but not the forward jump.
   - The server has no per-chunk timing, so this cannot be checked from the logs.

Whatever the cause, the receiver reported PLAYING while not advancing at normal speed. Nezh has no notion of a stall (D4, already known), so its shown position and the D2 estimate run ahead of the receiver.

### 2.5 Demonstrated / not demonstrated
- **Demonstrated:**
  - The jump and the slow advance are in the receiver's own reports.
  - Nezh mirrored them, sent no command that could cause them, and computed 21,622 by D2's rule.
- **Not demonstrated:**
  - Which hypothesis is right.
  - What was audible: nobody listened in this session. Did the audio resume at 13 s or 17 s, and was there silence?
  - Whether it also happens after a short pause, or with AAC/MP4 (exact seeking).

### 2.6 User impact
- **Audio jump (if real):** about 4 s skipped after a long pause. Unconfirmed.
- **Shown position too high:** if the receiver stalls while reporting PLAYING, Nezh's position runs ahead between statuses (here up to about 3 s) and jumps back at each status.
- **After «Dejar de enviar»:** local comes back a few seconds later than the true position, here an estimated 3–4 s (21.6 s against 17.8–18.2 s). It is paused, so the user can correct it.
- **Nothing serious:** no data loss, no local audio, no wrong entry.

### 2.7 Recommended minimal correction
**None to Nezh yet.** The cause is on the receiver's side and not identified, and D2's rule is approved; the investigation must not change it.

**If hardware confirms a real stall reported as PLAYING:**
- **Option 1:** handle it under D4, with an event-based rule and no timer. For example, when two consecutive PLAYING statuses show progress far below real time, mark the state as stalled and stop extrapolating until progress resumes. This changes what Nezh shows and what D2 estimates, so it needs approval.
- **Option 2:** leave it, and note that the D2 estimate can be a few seconds ahead after a stall.

### 2.8 Tests needed
- **Only if option 1 is chosen:** JVM tests of `estimatePositionMs`/`RemoteContact` with a stalled status series, and a `CastRemoteModeTest` with `FakeCastLink` replaying the statuses of section 2.2.
- **Now:** none. The current behavior matches the approved rules and their tests (`RemoteStatusTest` 6/6).

### 2.9 Physical validation: required (the diagnosis depends on it)
**Minimal test, about 25 min, `cine` only, the owner listening:**
1. **Long pause:** the same MP3, 7:23. Play from 0, pause at about 13 s, Nezh in the background 16 min, back, Play.
   - The owner notes where the audio resumes (the song's known content, or a stopwatch) and whether there is silence.
   - Let it play 30 s, then pause.
2. **Short pause, same file:** pause 1 min, then Play.
3. **AAC/MP4:** "Army of One" (AAC, 6:17), paused 16 min. This tells whether the jump depends on progressive MP3.
4. **Capture, read-only:**
   - existing `NezhCast` logs;
   - at the pause, before Play and 10 s after Play, `adb shell cat /proc/net/tcp /proc/net/tcp6` filtered by the server's port, to see the send queue (`tx_queue`) of the open request. It shows whether data was waiting in the phone or flowing.

**Expected:**
- A jump only after the long pause, with the audio actually resuming around 17 s → hypothesis 1 or 2.
- A large stuck `tx_queue` while the position creeps → hypothesis 3.

---

## 3. HTTP request open during the 16-minute pause

### 3.1 Symptom
`http #2 GET range=bytes=262144- status=206 bytes=6553600 ms=1013606 concurrent=1 type=audio/mpeg length=7106858 complete=false client disconnected after 6553600 bytes`. It was logged at 22:40:54.511, when casting stopped.

### 3.2 Evidence
**The two requests of the second session (gen 2):**
- **#1:** `bytes=0-`, 206, 2,359,296 bytes (36 × 64 KiB), 465 ms, ended at 22:05:25.5 by the receiver right after the paused load.
- **#2:**
  - started 1,013,606 ms before 22:40:54.511, that is at **22:24:00.9**, the first `Play`;
  - `bytes=262144-`, 206, `length=7106858` (the file's 7,369,002 bytes minus 262,144);
  - 6,553,600 bytes written (exactly 100 × 64 KiB);
  - ended only by `http server stopped … openConnections=0 workersStopped=true` at the session end.
- **No other request** during the 16 min (`requests=2`), and `concurrent=1` throughout.

**From the code (`CastMediaServer.kt`):**
- One request per connection (`Connection: close`), one worker thread per connection (a cached thread pool).
- `soTimeout` 15 s applies to reading the request only. Writing the body has no timeout: `copy()` blocks in `out.write` while the receiver does not read.
- Each request opens its own file (`SafMedia`: an `AssetFileDescriptor` and a `FileInputStream`) and closes it when the request ends (`opened.use`).
- `revokeAll()` on every new load forgets the tokens; transfers in progress run to their end (`aTransferUnderWayWhenItsTokenIsRevokedFinishes`).
- `stop()` closes the listening socket and every open connection, then interrupts and waits for the workers (2 s).
- **No `WakeLock`, `WifiLock` or TCP keep-alive** anywhere in Cast delivery.

**Earlier hardware:**
- S7.2 F3: an in-flight transfer of a previous token ran until the receiver closed it, with no request to a revoked token.
- S7.2 F4: emptying the queue ended the open transfer.
- Concurrency was always 1.

### 3.3 Reconstructed sequence
1. **Paused load:** the receiver opened #1 (`bytes=0-`) for the paused load and closed it after 2.36 MB.
2. **First Play (22:24:00.9):** it opened #2 from byte 262,144. Inference: it kept the first 256 KiB from #1.
3. **Reading:** it read, or let its TCP stack accept, 6.55 MB, about 6.3 MB of audio, that is about 6.5 min at 128 kbps.
4. **Blocked:** when the receiver stopped reading, the socket buffers filled and the worker thread blocked in `write`. That is normal TCP back-pressure: the server holds one socket, one SAF descriptor, one 64 KiB buffer and one parked thread, and uses no CPU.
5. **Through the pause:** the connection stayed open, idle, for the whole pause.
6. **Resume:** it was the same connection; no new request was needed, since most of the file was already on the receiver's side.
7. **«Stop casting»:**
   - `EndSession` stops the receiver application, and `stopAll()` stops the server;
   - the server closed the connection, the blocked write failed (`client disconnected after …`), the worker closed the SAF descriptor and ended;
   - the log confirms `openConnections=0 workersStopped=true`.

### 3.4 Cause
**Normal behavior of a progressive HTTP receiver and of this server.** The receiver keeps one open stream and reads ahead; the server serves one stream and is paced by TCP.
- The 16-minute duration is just the pause.
- It is not a leak: the request ended exactly when casting stopped.

### 3.5 Demonstrated / not demonstrated
- **Demonstrated:**
  - A single Range request (not a full download from 0, not several connections).
  - The resources held: one thread, one socket, one SAF descriptor.
  - Release on «Stop casting» (logged).
  - No accumulation in this session (`concurrent=1`, `requests=2`).
- **Not demonstrated on hardware:**
  - How bytes flowed over time: there is no per-chunk timing, so it cannot be told whether the 6.55 MB went in seconds or over the 14 s of playback plus the pause.
  - What the receiver does with its open connection on a track change after a long pause. The code and F3 say the old transfer lives until the receiver closes it.
  - What happens if the receiver vanishes (power or Wi-Fi loss) while a write is blocked.

### 3.6 User impact and risks
- **In this session:** none observable. One idle connection; no CPU; no wake or Wi-Fi lock.
- **Risk A: lingering after a track change.**
  - The old request stays open until the receiver closes it (one thread, one socket, one SAF descriptor each).
  - The receivers seen so far close it (F3, concurrency 1), so accumulation needs a receiver that opens new connections without closing old ones.
  - The cached thread pool is unbounded, so nothing caps it.
- **Risk B: the receiver vanishes during a blocked write.**
  - Without keep-alive or a write timeout, the write ends only when TCP gives up retransmitting (Linux default `tcp_retries2`: about 15 min). If nothing is in flight, it lasts until the session ends.
  - The session ends then anyway (S7.3: Wi-Fi loss ends the session, then `stopAll()` closes everything), so the hold is bounded by the session.
- **Risk C: the SAF descriptor stays open while the user removes the folder.** Reading an open descriptor keeps working, so the server keeps sending a file whose permission was just withdrawn until the transfer ends. Low; F4 saw the transfer end when the queue was emptied.

### 3.7 Recommended minimal correction
**None required now.** The behavior is correct and bounded by the session.

**If the owner wants hardening (needs authorization: it touches the approved §7.1 rule "a transfer in progress runs to its end"):**
1. **On a new load,** close in-flight connections of revoked tokens once the new load's first request arrives. That event already exists; no timer. It caps the server at one stream.
2. **Or cap the worker pool** (for example 4) and refuse extra connections with 503. Simpler, and it bounds the worst case.

**Not recommended:** a write timeout. A paused receiver legitimately leaves a blocked write for as long as the pause lasts (this session: 16 min), so any timeout short enough to matter would cut legitimate pauses.

### 3.8 Tests needed (only if a hardening is chosen)
- **`CastMediaServerTest`:** a client that stops reading; a new registration and request; the old connection closed and its file closed. Or N+1 concurrent requests → 503.
- **A test for today's behavior (missing, recommended in any case):** a client that stops reading keeps one worker blocked and the file open, and `stop()` releases both within its 2 s wait. Today this is only covered on hardware (this session's log).

### 3.9 Physical validation
- **Today's behavior:** no; already shown by this session's log.
- **If a hardening is implemented:** one short run on `cine`.
  - Play, pause 2 min, «next» while paused, then «next» while playing.
  - Check `concurrent=1`, that the old request ends when the new one starts, and resume after the pause.

---

## 4. Priority, dependencies and order

| Incident | Severity | Certainty of cause | Fix needs | Priority |
|---|---|---|---|---|
| D5: ALAC `IDLE/ERROR`/`LOAD_FAILED` without `MediaError` | **High:** a common format (a third of the owner's `.m4a`) blocks remote playback for up to 5 min, or ends the session on the first load | High: the receiver does not decode ALAC; the Nezh gap is shown in code | Approval of a §8 rule change; small, event-based | **1** |
| Position jump and slow advance after a long pause | Low to medium: a few seconds; unconfirmed audibly | Low: receiver-side, cause unknown | Hardware evidence first (§2.9); then maybe a D4 rule | **2** |
| HTTP request open during a pause | Low: correct, bounded, no CPU | High: normal back-pressure | Nothing now; an optional hardening | **3** |

**Dependencies:**
- **Incident 2 and incident 3:** the open connection in 3 is the channel through which the receiver resumes in 2. The `tx_queue` capture in §2.9 answers hypothesis 3 of incident 2 and the "how bytes flowed" gap of incident 3 at the same time.
- **Incident 2 and D4:** any change for incident 2 belongs with D4 (stalls), not with D2. D2's estimate is correct given what the receiver reports.
- **D5:** independent of the other two. It shares the failure-classification code with D4's possible future rule (`RemoteFailures.kt`).

**Recommended order:**
1. **D5:** design the failure rule above, implement, then the short physical check (§1.9).
2. **The §2.9 physical test:** one session, which also covers incident 3's open questions.
3. **Then decide:** on incident 2 (option 1 under D4, or leave it), and whether incident 3's hardening is wanted.

**What can wait until after S8:**
- **Cannot wait:** D5. It blocks or ends remote playback on a common format, and S8 testing with real libraries would hit it constantly.
- **Can wait:**
  - Incident 2's correction. The diagnostic test (§2.9) is cheap and should come before S8 if S8 relies on resume behavior.
  - Incident 3's hardening, and the missing server test for a blocked client. The test is cheap and harmless; add it whenever the server is next touched.

---

## Implementation — D5 (2026-12-19)

Authorized by the owner: only D5 as described in §1.7, including the `LOAD_FAILED` 2100 variant. No device or receiver was used.

### Files changed
**Main:**
- `playback/cast/RemoteFailures.kt`:
  - new signal `RemoteFailureSignal.ReceiverGaveUp(support, outcome)`;
  - `LoadFailed` gains `support` (default null: unknown);
  - constant `CAST_STATUS_FAILED = 2100`;
  - the classification rule below.
- `playback/cast/CastDelivery.kt`: `DeliveryResult.Ready` carries `support`, the verdict `castFormat` already computed for the file. Nothing else in delivery changed: same server, same original bytes, same MIME.
- `playback/cast/CastModeController.kt`:
  - `loadSupport` is the current load's verdict, cleared by each `startLoad` and set when its delivery is ready;
  - `LoadFailed` now carries it;
  - an `IDLE/ERROR` of the current load is a failure;
  - the error code `CAST_RECEIVER_IDLE_ERROR (HTTP <outcome>)`.

**Tests:**
- `test/…/RemoteFailuresTest.kt`: 5 tests.
- `androidTest/…/CastFakes.kt`: `FakeDelivery.support`, the verdict a fake load reports (default DOCUMENTED, so the existing tests are unchanged).
- `androidTest/…/CastRemoteModeTest.kt`: 7 tests.

**Not changed:** `PlaybackService`, `LocalReturn`, `RemoteIdentity`, `CastModeState`, the HTTP server, `CastFormatPolicy`, the gateway (`src/debug`).

### The rule implemented
1. **When the receiver gave up on an accepted load:** an `IDLE` status with `idleReason=ERROR` for the current `seq` (stale `seq`/`gen` are dropped as before), in either of two cases:
   - it arrives in `REMOTE_PLAYING` or `REMOTE_PAUSED`;
   - it arrived while loading, and the load result then says `success` (checked right after `LoadSucceeded`).

   It becomes `ReceiverGaveUp(verdict of that load, HTTP outcome of its token)`. In any other state it is ignored, because `Failed` is only accepted with media (`REMOTE_LOADING`/`PLAYING`/`PAUSED`).
2. **Classification:**
   - **Verdict NOT_DOCUMENTED or OUTSIDE_DOCUMENTED_LIMITS → FILE/DECODER.**
   - **Any other verdict, including unknown → OTHER.**
   - `ReceiverGaveUp` is **never a transfer failure**: the receiver had accepted the load.
3. **`LOAD_FAILED` without a `MediaError`:**
   - status code 2100 with a NOT_DOCUMENTED or OUTSIDE_DOCUMENTED_LIMITS verdict → FILE/DECODER, so it is not a transfer failure even on the session's first load;
   - any other code or verdict → OTHER as before (on the first load still a transfer failure).
4. **What follows is the existing path** (`fail` → `host.remoteFailure`, the shared skip decision):
   - FILE while playing skips to the next entry;
   - FILE while paused, or OTHER, goes `LOAD_FAILED` → `REMOTE_STOPPED` with the error shown, and does not skip.
5. **One failure per load:**
   - A later `MediaFailed` or `IDLE/ERROR` for the same load is refused by the state machine (`Failed` is not accepted from `LOAD_FAILED`/`REMOTE_STOPPED`).
   - After a skip, the old `seq` is stale and dropped.
6. **No timer, polling or wake lock;** the format policy is unchanged (every format is still sent).

### Tests and results
**Failing first (before the rule):**
- **JVM:** 3 of the 5 new tests failed (the undocumented cases were OTHER). The other 2 assert cases that stay OTHER and passed as expected.
- **Instrumented (API 37):** all 7 new tests failed for the expected reason:
  - "no Load sent" (no skip);
  - "cast state REMOTE_STOPPED (is REMOTE_PAUSED/REMOTE_PLAYING)";
  - for `LOAD_FAILED`: `StopMedia` and `EndSession`, the transfer-failure path.

**The new instrumented tests (`CastRemoteModeTest`):**

| Test | Checks |
|---|---|
| `anUndocumentedFormatTheReceiverGivesUpOnWhilePlayingIsSkipped` | `IDLE/ERROR`, NOT_DOCUMENTED, playing → next entry loaded; that load plays; no `EndSession` |
| `anUndocumentedFormatTheReceiverGivesUpOnWhilePausedStopsAndIsReported` | Paused → `REMOTE_STOPPED`, `playerError` shown, no new `Load`. Then the user moves to the next entry and plays: it loads and plays |
| `aLateMediaErrorAfterTheReceiverGaveUpIsTheSameFailure` | `IDLE/ERROR` then a late `MediaError` 102 for the same load → one skip, 2 loads in all |
| `aLateMediaErrorWhilePausedKeepsOneStop` | Paused: `IDLE/ERROR`, late `MediaError`, another `IDLE/ERROR` → still `REMOTE_STOPPED`, 1 load |
| `aDocumentedFormatTheReceiverGivesUpOnStopsWithoutSkipping` | DOCUMENTED → `REMOTE_STOPPED`, error shown, no skip, no `EndSession` |
| `aGivenUpLoadReportedBeforeItsResultIsStillAFailure` | `IDLE/ERROR` while loading, then `success` → skipped |
| `aGenericLoadFailureOfAnUndocumentedFirstLoadSkipsWithoutEndingCasting` | First load, `LOAD_FAILED` 2100, NOT_DOCUMENTED → skipped, the next load plays, no `EndSession` |

**Results:**

| Check | API 37 | API 29 | API 23 |
|---|---|---|---|
| The 7 new tests | 7/7 ×3 | 7/7 ×3 | 7/7 ×3 |
| `playback.cast` package | 55/55 | 55/55 | 55/55 |
| `castgateway` | 9/9 | 9/9 | 9/9 |

- **JVM:** 723/0 (718 + 5).
- **Builds:** `assembleDebug`, `assembleDebugAndroidTest`, `assembleRelease`, `lintVitalRelease` OK.
- **`lintDebug`:** 12/49, unchanged; none in the changed files.
- **Release:** 0 Cast SDK references.
- **Not run:** the full `playback` package. D5 touches only the cast package, whose tests ran in full; the known API 29 crash and API 23 failures there are unrelated.

### D1, D2, D3
**Intact.** No file of theirs changed (`PlaybackService`, `LateArtworkNotifications`, `LocalReturn`, `RemoteIdentity`). Their tests pass on the three API levels within `playback.cast`: `CastForegroundTest` (D1, R1, R2, task removal), the stop and return tests (D2), and the content-id tests (D3).

### Risks and cases not covered
1. **The order of `MediaError` and `IDLE/ERROR` (main risk, needs hardware).**
   - The Cast SDK does not promise which comes first.
   - With an undocumented format both orders end the same (FILE).
   - With a documented format, if `IDLE/ERROR` arrives before a `MediaError` 102/104, the rule decides first (OTHER: stop, no skip), and the later `MediaError` is the same failure and is dropped. Before D5, that `MediaError` skipped. The S7.4 case (AAC `m4a_full`, `MediaError` 102 on `traidor`, skipped in 40 ms) did not keep its log order.
   - If hardware shows `IDLE/ERROR` first, the owner decides whether a later `MediaError` may refine an OTHER into FILE. That would deviate from "one failure".
2. **A documented format the receiver refuses without a `MediaError`** now stops with an error, where Nezh used to wait up to 5 min for the receiver's idle end. This is intended (§1.7), but it is not a skip.
3. **An unknown verdict is OTHER.** The verdict is set only from the delivery's `Ready`, so a load always has one before the `Load` is sent.
4. **`IDLE/ERROR` in states other than playing or paused is still ignored** (for example `TRACK_ENDED`, `REMOTE_IDLE`). Not seen on hardware.
5. **ALAC is still sent and downloaded** (several MB), by the no-conversion policy.

### Next physical validation of D5 (needs the owner's authorization)
**Short, `cine` only, about 15 min; `traidor` optional, for the order of risk 1.**
1. **Setup:** in Nezh Debug, a queue of MP3, ALAC 16/44 (`alac_16_44k_stereo.m4a`), MP3, ALAC 24/96, MP3 (the S7 folder), shuffle off.
2. **Playing into an ALAC:** play from the first MP3 and let it reach the ALAC. Expected:
   - Nezh skips to the next MP3 within about 2 s;
   - the skip notice;
   - no `EndSession`;
   - a log line `load seq=N failed: ReceiverGaveUp(support=NOT_DOCUMENTED, …) -> FILE/DECODER` or `LoadFailed(statusCode=2100, support=NOT_DOCUMENTED) -> FILE/DECODER`.
3. **Paused on an ALAC:** select the ALAC while paused, which loads it paused. Expected:
   - `REMOTE_STOPPED` with the error shown, no skip, no 5 min wait;
   - «next» and Play then load and play the MP3.
4. **ALAC as the first load of a session:** make it current locally, paused, with media «next». Then connect with the intent to play (press Play once connected). Expected: skipped or stopped with the error, **never** casting ended as a transfer failure.
5. **Risk 1:** play `m4a_full` (AAC, the `MediaError` 102 case).
   - Record from `NezhCast` the order of the `media-error` and the `IDLE/ERROR` status lines, and whether Nezh skipped.
   - On `traidor` if authorized, since that is where 102 was seen.
6. **Capture:** `logcat -s NezhCast ActivityManager AndroidRuntime`, as in session 1.

---

## MediaError deduplication (2026-12-20)

Asked by the owner after session 3, where `traidor` delivered every `MediaError` twice. Tests only; no production change.

### How it works today (from the code)
1. **Attribution, in the gateway (`GatewayCore.onMediaError`):** a `MediaError` gets the `seq` parsed from the content id the SDK holds when the callback runs (`remoteMediaClient.mediaInfo`, "seqFrom=content"). Without one, it gets the last status's `seq` ("last-status"). The gateway does not filter duplicates.
2. **Deduplication, in the controller:** there is none by identity. A second report of the same failure is dropped by one of two existing mechanisms:
   - **Stale load:** after a skip, the old `seq` is no longer the current load, so the event is dropped as stale. On hardware: 3 of 3 cases in session 3.
   - **State machine:** without a skip (paused, or OTHER), `Failed` is not accepted from `LOAD_FAILED`/`REMOTE_STOPPED`, so it is "ignored". On hardware: session 2.
3. **A new load's own error** carries the new `seq`, so it is current and counts.

### Tests added
**Instrumented (`CastRemoteModeTest`, with `FakeCastLink`):**

| Test | Scenario |
|---|---|
| `aMediaErrorThenIdleErrorWhilePlayingIsOneSkip` | `MediaError` then `IDLE/ERROR` of the same load while playing → one skip; the next entry plays |
| `aMediaErrorThenIdleErrorWhilePausedIsOneStop` | Same while paused → one stop with the error |
| `aDuplicatedMediaErrorIsOneSkip` | The same `MediaError` twice → one skip |
| `aDuplicatedMediaErrorWhilePausedIsOneStop` | Same while paused → one stop |
| `anOldErrorArrivingAfterTheNextLoadWasRequestedIsDropped` | A late copy of the old error and its `IDLE/ERROR`, while the next load is still loading → dropped; that load then plays |
| `aRealErrorOfTheNextLoadStillCountsAfterAnOldDuplicateWasDropped` | After an old duplicate is dropped, the new load's own `MediaError` → skips again |
| `lateEventsOfAReplacedLoadChangeNothing` | The old load's `IDLE/FINISHED`, `IDLE/ERROR`, failed result and `PAUSED` after the skip → nothing changes, no extra load |

**JVM (`GatewayCoreTest`):**

| Test | Scenario |
|---|---|
| `aDuplicatedMediaErrorIsDeliveredTwiceForTheSameLoad` | The gateway passes both copies on, with the same `seq` |
| `aMediaErrorNamesTheLoadOfItsMediaNotTheLatestStatus` | An error whose content id names the old load keeps the old `seq`, even after a status of the next load |

**Results:**
- The tests passed at once: they pin the existing behavior; none failed first, because no defect was found.
- **JVM:** 725/0.
- **Instrumented:** the 7 tests 7/7 three times on API 37, 29 and 23; `playback.cast` 62/62 on each level.

### Remaining theoretical risk (not reproduced; no change)
- **What could go wrong:** if the SDK delivered a copy of the old load's `MediaError` after its `mediaInfo` already named the next load, the gateway would attribute it to the next load, which would then be failed (skipped or stopped) wrongly.
- **Why it has not happened:** the SDK's `mediaInfo` changes only when the receiver reports the new media. In session 3:
  - the duplicate came 2–15 ms after the first copy;
  - Nezh sent the next `Load` 37–121 ms after the failure;
  - the receiver reported the new media about 50–60 ms after that.
- **Why no change:** by the owner's rule, no mechanism is added for a theoretical case. If it is ever seen (a skip right after a skip, with a `media-error` whose `seqFrom=content` names a load that never played), the candidate correction is to attribute errors by the SDK's request identity rather than by content id. Not investigated further.

---

## Review of D4, D6, D7 and D8 (2026-12-20)

Diagnosis only, at the owner's request; no correction implemented. Sources: `stage7-results.md` (S7.1, S7.3), the code (`CastModeController`, `CastModeState`, `GatewayCore`, `CastGateway`).

### D4 — The receiver stalls in `BUFFERING` and Nezh does not notice
- **What:** the receiver stays in `BUFFERING`, silent, for a long time (39 s, and 4.7 min) and never reports an error. Nezh shows the entry as buffering and waits indefinitely.
- **Known steps:** cast `tone_pcm.wav` (WAV PCM 16-bit) on `cine`. It is intermittent: sometimes it plays fully.
- **Reproduced:** yes, on hardware (S7.1, WAV only on `cine`). On `traidor` the same WAV played (S7.4). In session A6 (2026-12-20) the WAV played on `cine` with two short `BUFFERING` phases.
- **From the code:** there is no stall rule. `BUFFERING` maps to the session's `STATE_BUFFERING`, and no window is armed.
- **Severity:** low to medium. Silence with no error; the user can press next or stop. No data or safety issue.
- **Dependencies:** the stalled "PLAYING" after a long pause (incident 2) is a related receiver behavior; any stall rule should cover both. D2's return estimate assumes a receiver that advances.
- **Minimal correction (proposal):** a one-shot window armed only while the current load is in `BUFFERING` with intent to play, cleared by any status that leaves `BUFFERING`. When it elapses, treat it as a failure of the load: OTHER (stop and report), or FILE for an undocumented format.
  - This adds a timer, armed only in that state, like the existing three windows. It needs approval and a value; 30 s is a starting point.
  - It must not run in pause or while loading.

### D6 — A connection cancelled before it starts is not reported to the controller
- **What:** the SDK can end a session that never started (`onSessionEnded` with code 2154 after `onSessionStarting`, without `onSessionStarted`). `GatewayCore.onSessionEnded` delivers `SessionEnded` only for a live `gen`, and there is none before the start, so nothing is delivered. The controller stays in `CONNECTING`.
- **Known steps:** choose `cine` and cancel or switch it off during the connection (S7.1 A9). Code 2154.
- **Reproduced:** the cancelled connection and code 2154 on hardware (S7.1); the stuck `CONNECTING` state is shown by the code.
- **Consequence, inferred from the code (not reproduced):**
  - `CastModeController.connect` accepts only from `LOCAL`.
  - The next session's `onSessionStarting` calls `hub.connect`, which returns false. The gateway then reports `PlayerNotRunning` and ends that new session.
  - So after a cancelled connection, the next connection is probably refused until the service is recreated.
  - Local playback is untouched throughout.
- **Severity:** medium for usability (casting refused, with a misleading message), none for audio safety.
- **Dependencies:** none with other S7 criteria; it touches the debug gateway and the `CONNECTING` state.
- **Minimal correction (proposal):** in `GatewayCore.onSessionEnded`, when there is no live `gen` but a connection was requested (`onSessionStarting` connected the hub), deliver `SessionStartFailed(nextGen, code)`. The controller already handles it (`CONNECTING` → `LOCAL`, local untouched). Debug gateway only, plus a `GatewayCoreTest` case.
  - First, confirm the inferred consequence with an instrumented test (cancel, then connect again).

### D7 — «Dejar de enviar» is ignored while connecting
- **What:** `CastInput.StopCasting` is accepted only from a live session or `SUSPENDED`. In `CONNECTING` it is ignored ("ignored StopCasting in CONNECTING"), so the session then starts and loads the entry, paused.
- **Known steps:** choose the receiver and press «Stop casting» before the session starts (S7.1).
- **Reproduced:** yes, on hardware (S7.1).
- **Severity:** low. The user's stop is lost, but the load is paused; no audio, no overlap. The user must stop again.
- **Dependencies:** D6, since both concern the connecting phase. A fix should keep the controller and the SDK session consistent.
- **Minimal correction (proposal):**
  - Accept `StopCasting` in `CONNECTING` as an abandon: `CONNECTING` → `LOCAL`, local untouched.
  - The gateway then ends the pending SDK session (`SessionManager.endCurrentSession(true)`).
  - If `onSessionStarted` still arrives, the controller ignores it, because it is no longer `CONNECTING`. The gateway must then end that session rather than leave it open.
  - Controller, state machine and debug gateway, with tests for both orders.

### D8 — The receiver keeps playing its buffer after a phone-side network loss
- **What:**
  - When the phone loses Wi-Fi, the SDK ends the session at once (code 2155), and Nezh returns local, paused, as designed.
  - The receiver keeps playing what it has buffered: in S7.3, about 4 min of audio was buffered at the loss, and the owner heard the TV go on "for a while".
  - Nezh has no session left to stop it. If the user presses Play on the phone meanwhile, phone and TV both sound.
- **Known steps:** cast a long track that the receiver has buffered well ahead (most MP3/AAC: it fetches minutes ahead), then turn the phone's Wi-Fi off (S7.3 N1/N2).
- **Reproduced:**
  - The receiver playing on after the loss: yes, on hardware (S7.3, heard by the owner).
  - The overlap itself: **not tested**, because it requires the user to press Play during it.
  - Network-loss tests are outside the current authorization.
- **Severity: high in principle.** It contradicts the core rule "never two outputs". But it needs a user action during the overlap, and Nezh itself never starts local audio there (it returns paused).
- **Why Nezh cannot stop it today:**
  - The SDK's reconnection is off (P1 postponed), so there is no session to send `StopMedia` to.
  - The receiver does not know the phone is gone until its own idle or connection timeout.
- **Dependencies:** P1 (reconnection), R2 (resume), §7.2 of the design (the receiver playing its buffer is a listed limitation).
- **Options (owner decides; none implemented):**
  1. **Warn (smallest, no timer):** after an involuntary end while the receiver was `PLAYING` (the last positioned status), show a one-time notice such as «El receptor puede seguir sonando unos minutos». It needs two strings (en/es) and the UI path for the existing playback notices. It does not prevent the overlap; it explains it.
  2. **Rejoin and stop when the network returns:** needs the SDK's reconnection or a manual rejoin (a new session to the same route) followed by `StopMedia`. This depends on the P1 decision and is larger.
  3. **Hold local Play for the estimated buffered time:** an estimate from bytes served ahead versus position. It needs a timer and is fragile; not recommended.
  4. **Accept** as a documented limitation (design §7.2), with option 1 as mitigation.
- **Recommendation:** option 1 now (small, explains the risk), and option 2 considered together with P1.

---

## Investigation of D6 and D7 (2026-12-20)

Requested by the owner after the review above. Code, tests and one hardware session (`stage7-results.md`, session 9). **D6 and D7 stay open.**

### Correction to the review of D6
- **What the review said:** "the next connection is probably refused (`PlayerNotRunning`)". **That inference was wrong.**
- **Why:** `CastModeHub.connect` returns whether the call could be **posted** to an attached controller, not what `CastModeController.connect` answered. So `GatewayCore.onSessionStarting` sees `true` and reports no problem, even when the controller refuses a new `connect` because it is not `LOCAL`.
- **What actually happens after a cancelled connection, from the code:**
  - The controller stays in `CONNECTING`, keeping the `CastSessionConfig` of the cancelled attempt.
  - The next attempt's `connect` is refused silently (no "connecting" line).
  - When that attempt's `SessionStarted` arrives, the controller, still in `CONNECTING`, adopts it with the **old config**. It still works today, because the gateway is one object per process (the same `CastLink`) and the old config's `CastDelivery` was never used.
- **Conclusion:** this matches S7.1's original wording ("stays in CONNECTING **until the next session**").

### D6 — technical sequence (from the code, confirmed by a test)

| Step | Component | What happens |
|---|---|---|
| Route chosen | SDK → `CastGateway.sessionListener.onSessionStarting` | `GatewayCore.onSessionStarting()` → `CastModeHub.connect(config)` → `CastModeController.connect`: `LOCAL` → `CAST_REQUESTED` → `CONNECTING` |
| Cancelled before the start | SDK → `onSessionEnded(2154)`, without `onSessionStarted` | `GatewayCore.onSessionEnded`: `liveGen` is null (it is only set in `onSessionStarted`), so **nothing is delivered**; `clear()` |
| Result | `CastModeController` | Stays in `CONNECTING` with the old config. `stopCasting` is ignored there (D7), and nothing else moves it except a later `SessionStarted` or `SessionStartFailed` |

- **Does the 2154 reach Nezh?** It reaches `CastGateway` (logged `SessionView(phase=ENDED, code=2154)`) and `GatewayCore.onSessionEnded(code)`, but not the controller.
- **Effects while stuck:**
  - Local playback is untouched: `CONNECTING` is not remote (`isRemote` false), so D1's foreground flag stays off.
  - No audio, no session, no receiver involvement.
  - The controller's state is simply wrong until the next start.

**Reproduction:**
- **Test (verified):** `CastGatewayTest.aConnectionCancelledBeforeItStartsGoesBackToLocalAndTheNextOneWorks`, with the real `GatewayCore`, the real service and controller, and a fake SDK.
  - It drives `onSessionStarting` → `onSessionEnded(2154)`.
  - Before the fix it failed with "back to local: CONNECTING" (API 37).
- **JVM:** `GatewayCoreTest.aSessionThatEndsBeforeItStartedIsReportedAsAFailedStart` failed with "List is empty" (nothing delivered).
- **Hardware (session 9): not reproduced.** Two attempts on `cine`; the connection lasts 3.1–5.1 s.
  - Opening the native route dialog during "starting" and pressing its STOP CASTING did not cancel the start. The SDK completed the start, loaded paused, then ended the started session (`ENDED 2154` 3.9 s later), which Nezh handled as an involuntary end (local paused, correct).
  - The S7.1 case (an end before the start) needs the receiver to drop or refuse the connection; it could not be produced from the UI.

**Correction implemented** (debug gateway only, as the owner allowed for a confirmed D6):
- **File:** `app/src/debug/.../castgateway/GatewayCore.kt`.
- **What changed:**
  - a `startPending` flag, set when `onSessionStarting` reached the controller, and cleared by `onSessionStarted`, `onSessionStartFailed` and `onSessionEnded`;
  - `onSessionEnded` without a live `gen` but with a start pending delivers `SessionStartFailed(nextGen, code)`. The controller already handles it: `CONNECTING` → `LOCAL`, `config = null`, local untouched.
- **Not changed:** `CastModeController`, `CastModeState`, `main`.
- **Tests:**
  - **New JVM (`GatewayCoreTest`, 3):**
    - an end before the start → `SessionStartFailed(2154)`;
    - an end with no pending start → nothing, and a failed start is reported once;
    - a started session's end → `SessionEnded`, never `SessionStartFailed`.
  - **New instrumented (`CastGatewayTest`, 1):** the cancelled start goes back to `LOCAL`, and the next connection reaches remote mode, then ends cleanly.
- **Results:**
  - JVM 728/0;
  - `CastGatewayTest` 10/10: three times on API 37, twice on API 29 and on API 23 (run with `adb am instrument` on emulators, not Gradle);
  - Release and `lintVitalRelease` OK; `lintDebug` 12/49 unchanged; Release has no gateway class.
- **Side effects:**
  - The next connection now starts from `LOCAL` with its own config (the stale one is no longer used).
  - A failed start no longer sets a `problem` for the cancel case: the screen already shows "ended (2154)".
- **Not installed on the Moto yet;** it still runs the 02:05 build.
- **Why it stays open:** the fix is proven by tests only. A hardware case of an end before the start was not produced, and the owner has not reviewed it.

### D7 — exact documentation, sequence and reproduction
**Documented in S7.1:** "«Dejar de enviar» is ignored while CONNECTING. What: the session then connects and loads, paused."

**Sequence (from the code, confirmed on hardware):**
1. Nezh Cast's «Stop casting» → `CastGateway.stopCasting()` → `CastModeHub.stopCasting()`. That returns `true` because a controller is attached, so the gateway does **not** call `SessionManager.endCurrentSession` itself.
2. `CastModeController.stopCasting()` → `move(StopCasting)`. `StopCasting` is accepted only from a live session or `SUSPENDED`. In `CONNECTING` it is refused and logged "ignored StopCasting in CONNECTING".
3. Nothing else happens. The SDK completes the start; `SessionStarted` arrives; the controller, still `CONNECTING`, enters remote mode and loads the current entry with the captured intent.

**Conditions:** «Stop casting» pressed between `onSessionStarting` and `onSessionStarted`. That window measured 3.1–5.1 s on `cine` (session 9).

**Reproduced on hardware (session 9, 02:50):**
- 02:50:25.471 `STARTING`;
- 02:50:26.625 "ignored StopCasting in CONNECTING";
- 02:50:29.117 `STARTED`;
- `Load … autoplay=false`, paused at the saved position.
- No audio played. The session was then stopped normally.

**Within D7's documented scope:**
- **Duplicated audio:** no. Local had already stopped, and the load is paused.
- **Remote control lost:** no. The session is fully Nezh's after the start.
- **Orphan session:** no. It is a normal session, stoppable afterwards.
- **Wrong local resume:** no.
- **What is lost:** the user's stop request; the user has to stop again.
- **Not observed (inference):** if local was playing when casting started, the captured intent would be "play", so the receiver would start playing after the ignored stop. The documented case and session 9 had local paused.

**Minimal correction (proposal only; D7 is not to be implemented in this phase):**
- **Gateway only, building on D6's `startPending`:**
  - when «Stop casting» is pressed while a start is pending, `CastGateway` asks the SDK to end the session (`endCurrentSession(true)`) and `GatewayCore` tells the controller `SessionStartFailed` at once (`CONNECTING` → `LOCAL`);
  - if the SDK still completes the start (as session 9 showed it does), `onSessionStarted` ends that session at once instead of delivering `SessionStarted`.
- **What it touches:** no change to the controller or the state machine.
- **Tests:**
  - JVM `GatewayCoreTest` for both orders: a stop then an end before the start; a stop then a start that still completes;
  - an instrumented `CastGatewayTest` case;
  - a short hardware check (the session 9 procedure).
- **Alternative:** accept `StopCasting` in `CONNECTING` in the controller (an abandon), plus the same gateway step. It changes `CastModeState`, so it is more to review.
- **Dependency:** the gateway-only proposal reuses D6's `startPending`, so D6's fix should be approved first.

### D6 physical check and D7 implementation (2026-12-20, owner-authorized)

**D6, normal flow on hardware (`stage7-results.md`, session 10):**
- with the D6 fix: connection, paused load, remote playback started by the owner, «Stop casting» of the established session, and a second connection;
- no regression found.
- The end-before-start case itself was not provoked (owner's instruction).

**D7, implemented** (gateway only, as authorized; `CastModeController`, `CastModeState` and `main` unchanged):
- **`GatewayCore.kt`:**
  - `startPending` now holds the starting SDK session's identity (instead of `true`).
  - A new `cancelled` field holds the identity of the session the user stopped while it started.
  - New `stopCasting()`, with the logic that was in `CastGateway.stopCasting`. With a start pending it:
    - delivers `SessionStartFailed(nextGen, START_CANCELLED = -1)` at once, so the controller goes `CONNECTING` → `LOCAL`, local untouched;
    - returns `true`, so the gateway ends the SDK session.
  - Callbacks of the cancelled session:
    - `onSessionStarted` ends it at once and does not deliver it;
    - `onSessionStartFailed` and `onSessionEnded` are only logged.
  - The callbacks take the SDK session as `attempt` (identity only; default: one shared attempt). `RemoteHub` gains `stopCasting()`.
- **`CastGateway.kt`:**
  - passes each callback's `CastSession` as the attempt;
  - `stopCasting()` delegates to `core.stopCasting()`;
  - a cancelled session is never attached or detached, so it cannot replace a later connection's `session`.

**Late callbacks:**
- `cancelled` is not cleared by a terminal callback, so any later callback of that session is still recognized (one reference, replaced by the next cancel).
- A later connection is a different `CastSession`, so neither its `startPending` nor its `liveGen` is touched by the old session's callbacks.
- No timers or polling: if the SDK never sends a terminal callback, nothing waits for it.

**Local audio:** the controller stops local only when entering remote mode, which never happens for a cancelled start. So local is neither paused nor resumed by the cancel: it keeps its state (playing or paused).

**Tests** (each failed before the fix, against a scaffold with the same signatures and the old behaviour, except the second):
- **JVM `GatewayCoreTest`:**
  - `aStopWhileStartingGoesBackToLocalAndTheGatewayEndsTheSession`;
  - `aStopWithoutAPendingStartIsTheControllersAsBefore` (regression guard; passes before and after);
  - `aCancelledStartThatTheSdkEndsBeforeItStartedReportsNothingMore`;
  - `aCancelledStartThatTheSdkStillCompletesIsEndedAndNeverDelivered`;
  - `lateCallbacksOfACancelledStartDoNotTouchTheNextConnection`.
- **Instrumented `CastGatewayTest.aStopWhileTheSessionStartsGoesBackToLocalAndALateStartIsEndedNotLoaded`:** real service and controller, local playing.
  - The stop returns to `LOCAL` and local keeps playing.
  - The late start is ended, with nothing loaded.
  - A's late end does not affect B in `CONNECTING`.
  - B then loads, and local stops for it.
- **Results:**
  - JVM 733/0;
  - `CastGatewayTest` 11/11: three times on API 37, twice on API 29 and on API 23;
  - `playback.cast` 62/62 on API 37, 29 and 23;
  - Release and `lintVitalRelease` OK; `lintDebug` 12/49 unchanged; Release has no gateway class.

**Hardware (session 11):**
- Two stops during «starting» (0.12 s and 0.9 s in): each logged the cancel, then the controller's «session start failed code=-1; local untouched».
- In both, the SDK ended the session **before** starting it (`ENDED 2161`), with no load.
- A following normal connection loaded paused and stopped normally.
- The "SDK completes the start anyway" order was not seen on hardware; it is covered by tests only.

**D6 and D7 stay open** until the owner reviews.

### D6 closed (2026-12-20, owner decision)

**D6 is closed.**

| Ground | Evidence |
|---|---|
| Cause shown by code and tests | `GatewayCore.onSessionEnded` delivered nothing without a live `gen`; `GatewayCoreTest` and `CastGatewayTest` failed before the fix |
| The fix passed its tests | JVM, `CastGatewayTest` on API 37, 29 and 23 (results above) |
| No regression on hardware | Session 10 on the Moto and `cine`: connections, paused load, remote playback, stop and reconnection were normal |

**Not reproduced on hardware:** an end before the start (2154). It could not be produced from the UI.

**The D6 code was not changed** after its acceptance; `startPending` keeps its role.

### D7 audit: several stopped sessions (2026-12-20)

The owner asked whether late callbacks stay harmless when more than one session was stopped while starting.

**Finding: they did not** (code and tests).
- **The flaw:** `cancelled` held only the **last** stopped session. After A and then B were stopped, a late callback of A was treated like a normal session.
- **What that caused:**
  - **A's late start, with the controller in `LOCAL`:** delivered as a session. The controller ignored it, but the gateway kept A as its live session, with no load, and nothing ended it on the receiver.
  - **A's late start while a session C was in `CONNECTING`:** the controller adopted A and loaded on it. The instrumented test showed `REMOTE_LOADING` instead of `CONNECTING`.
  - **A's late failure or end while C was in `CONNECTING`:** C's start was reported as failed.
  - **A's late end with C live:** `SessionEnded` was delivered with C's `gen`, ending C in the controller while its receiver went on.
- **No SDK guarantee is assumed:** that only one stopped session can have callbacks due is not documented, so the fix does not depend on it.

**Fix (Debug gateway only; no change to `CastModeController`, `CastModeState`, `main` or D6):**
- In `GatewayCore`, `cancelled` became a set of every stopped session, an identity set with weak keys (`Collections.newSetFromMap(WeakHashMap())`).
- **Identity:** `CastSession` and `Session` in `play-services-cast-framework` 22.3.1 do not override `equals`/`hashCode` (checked with `javap` on the cached AAR), so the keys compare by identity.
- **Lifetime:** an entry goes only when nothing references the session, which is exactly when the SDK can no longer call back with it. So the set cannot grow without bound, and no assumption about terminal callbacks is needed.
- **Limit:** if a future SDK made `CastSession` override `equals`, two sessions could compare equal. Check it again on an SDK update.

**Audit cases and their tests** (each failed before the fix, passes after):

| Case | Test |
|---|---|
| A stopped, B stopped, then A's late start, failure and end: A ended, nothing delivered | JVM `aLateStartOfAnEarlierStoppedSessionIsEndedAfterAnotherStop` |
| Two stopped sessions' late callbacks while C is in `CONNECTING`: C neither started nor failed; its own D6 end is still reported | JVM `lateCallbacksOfTwoStoppedSessionsDoNotTouchAConnectionThatIsStarting` |
| Two stopped sessions' late callbacks with C live (an old session's end or failure after a new one connected): C stays live; its commands reach only its receiver | JVM `lateCallbacksOfTwoStoppedSessionsDoNotTouchAnEstablishedConnection` |
| Real service and controller, local playing | Instrumented `CastGatewayTest.lateCallbacksOfTwoStoppedSessionsNeverReachTheNextConnection` |

The instrumented test checks:
- A's late start while C is in `CONNECTING` is ended, not adopted, and local is untouched;
- C loads on its own session;
- B's and A's late ends leave C remote, with no local playback beside it.

**Can a stopped session be attached, get a `gen` or load?**
- **In `GatewayCore`:** a stopped session returns before `sdk`, `liveGen` or `deliver(SessionStarted)` are set.
- **In `CastGateway`:** `attach`/`detach` are skipped for it.
- **Load:** commands need the live `gen`, so nothing is ever loaded on it.

**Results:**
- JVM 736/0;
- `playback.cast` 62/62 on API 37 and 23; on API 29, one crash (separate findings below);
- Release and `lintVitalRelease` OK; `lintDebug` 12/49 unchanged; Release has no gateway class.
- `CastGatewayTest` with 12 tests is **not green**: test isolation finding below. The audit test passed in every class run. The D6 test passes alone on API 29 and 23.

**Not covered:** callbacks of an old session that was **not** stopped (for example an earlier live session whose end arrives after a new session started). They still use the existing `liveGen` and `startPending` logic, unchanged since S6/D6; the same ordering question applies to them, outside D7.

### Separate findings during the audit (not D7 code; open)

**Test isolation in `CastGatewayTest`:**
- **What fails:** a test that builds its own `GatewayCore` restarts the session numbers at `gen = 1`. If `PlaybackService` survives `PlaybackSessionIsolation` (the listener gave up after 10 s: "PlaybackService still running before …", captured on API 29), the next such test meets the old controller. That controller drops "an older session gen=1", so the test waits in `CONNECTING`.
- **Where it showed:**
  - the D6 test after the new audit test: API 37 1 of 3, API 29 2 of 2, API 23 2 of 2;
  - the D7 test after the audit test: API 23.
- **Each test alone passes.**
- **Production is not affected:** there is one `GatewayCore` per process, so the numbers only grow.
- **Not proven:** why the service outlives the isolation. Every case followed an involuntary end of a remote session in loading.
- **Proposal (not implemented):** let these tests share one `GatewayCore` per test class, as in the app. The surviving service is a question of its own.

**`playback.cast` on API 29: one process crash:**
- **What:** «Context.startForegroundService() did not then call Service.startForeground()», in `playNextEntriesPlayInTheirOrderAndTheBlockFollowsTheRemoteAdvance`. The same 10 s isolation gap preceded it, and an involuntary end came right before the crash.
- **Not from today's change:** the package does not use the gateway.
- **Before today:** 62/62 earlier today on API 29, and on API 37 and 23 today.
- **Open:** not investigated further. It touches the service's foreground handling in remote mode (D1 area), which may not change without the owner's decision.

**D7 stays open** until the owner reviews.

---

## PlaybackService lifetime, foreground and test isolation (2026-12-20, 22:41–)

Owner-authorized diagnostic session. D6 and D7 are closed (owner decisions). No change to `main`.

**Evidence:** `app/build/svc/`.
- **Full logcat** of each run (`*.logcat_all.txt`).
- **`PlaybackService` state sampled from the host** while the tests ran (`*.samples.txt`: `dumpsys activity services`, about every 0.1–0.3 s; a host-side diagnostic loop, not app code).
- **Diagnostic test** `ServiceLifetimeDiagnosticTest` (androidTest, new):
  - (a) local playback paused;
  - (b) a remote session ended involuntarily, then stopped at once;
  - (c) the same after 2 s.
- In each case the test releases the last controller, then calls `stopService` and waits up to 10 s (`PlaybackServiceControl.stop`).

### What the code does (Media3 1.11.1, read with `javap` from the cached AAR)
- **The only start in `media3-session`** is `MediaNotificationManager.startForeground()` (besides the media button receivers, not involved here). It calls `ContextCompat.startForegroundService(service, startSelfIntent)` and then, synchronously, `Util.setForegroundServiceNotification` on the service instance it holds.
- **Calls during playback:** every notification update that must run in the foreground calls both. `lastStartId` grows by one or more per player event.
- **Leaving the foreground:** `Util.stopForeground` is not a stop; the service stays *started*.
- **Stop calls in Nezh:** the only one is `onTaskRemoved` → `mainHandler.post { stopSelf() }`, on the main thread.
- **Stop calls in the tests:** `PlaybackSessionIsolation` calls `stopService` from the instrumentation thread.
- **Cast:** D1 only widens the condition (`startInForegroundRequired || remoteModeActive`) and asks for an update through `requestNotificationUpdate()`, which posts to the main thread and checks `mediaSession != null`. R1's `refresh()` uses the same call.

### Finding 1: the surviving service is a start that arrives after `stopService` (confirmed on emulators)

| Run | Result |
|---|---|
| API 29, local only (a) | 1 of 2 runs: still running after 10 s |
| API 29, remote ended (b), (c) | 0 of 4 |
| API 37, local only (a) | 1 of 3 |
| API 37, remote ended (b) | 0 of 3 |
| API 29, `CastGatewayTest` class | 2 of 2 runs reproduced the D6-test failure |

**What the samples show in every surviving case:**
- `lastStartId` grows (5 → 8 on API 29; 6 → 9 on API 37; 10 → 13 in the class run) right around the controller's release and the `stopService`.
- After that, the service is `startRequested=true`, without any binding, for the whole 10 s, foreground in the local cases.
- A `stopService` with no later start leaves `startRequested=false`, so a start arrived **after** it.

**Cause, confirmed:** a race between the test's `stopService` (instrumentation thread) and Media3's notification updates for the last player events (pause, or back to local), which run on the main thread and call `startForegroundService` again.

**Not specific to Cast, D1 or R1:** it happens with local playback only, on API 29 and 37.

**What survives:** the `PlaybackService` instance with its state:
- the player queue;
- its `CastModeController`, including `highestGen`;
- the saved session's writer.

The next test meets it. In `CastGatewayTest` that is the "dropped start/resume of an older session gen=1".

**Classification (the owner's categories):**
- **In the tests:** contaminated state from an earlier run. The service should stop and does not, but only because a start arrives after the stop.
- **In the app:** a paused service that stays started is Media3's normal behaviour (the system limits background services). No evidence yet of a service that should stop and does not.

### Finding 2: the API 29 crash (hypothesis, not reproduced tonight)
- **The crash:** «Context.startForegroundService() did not then call Service.startForeground()».
- **Hypothesis:** the instrumentation thread's `stopService` lands between Media3's two synchronous calls (`startForegroundService`, then `startForeground`). The service is then brought down while the system still waits for `startForeground`. Android 8–11 then crashes the app with this message.
  - The crashed run fits: the isolation's 10 s gap and an involuntary end came right before.
  - **Not proven:** the full log of that run was not kept (`one.sh` filters tags), and one `playback.cast` run tonight on API 29 (62 tests, 19 tests started with the service still running) did not crash.
- **In Nezh's own code:** the only stop (`onTaskRemoved`) runs on the main thread, the thread where Media3 makes both calls, so it cannot land between them. That points to a test-only crash. Inference, not tested.
- **Android 12+:** the stop behaviour is not verified.

### Finding 3: other suites are touched
- In the API 29 `playback.cast` run, 19 of 62 tests began with the service still running.
- One test failed: `anOldErrorArrivingAfterTheNextLoadWasRequestedIsDropped`, expected entry id ≠ actual, after such a warning.
- **Not proven, but likely:** contamination. It passed 62/62 in earlier runs today.

### Test isolation: assessment
- **The contamination is real:** `PlaybackSessionIsolation` already logs it and goes on.
- **Sharing one `GatewayCore` per test class:** it would make session numbers grow as in the app, so the D6 test would pass. But the next test would still run on the old service (queue, controller, saved-session writer). It **hides** the problem. **Not recommended** as the fix.
- **What the tests need:** a service that really stopped.
- **Proposed (not implemented; it touches the shared test infrastructure):**
  1. In `PlaybackSessionIsolation`, issue the `stopService` on the main thread (`runOnMainSync`), after `waitForIdleSync`. It then cannot land inside Media3's synchronous pair (the suspected crash), and the pending updates run first.
  2. If the service is still running afterwards, fail the test **explicitly** at once ("PlaybackService survived isolation"), instead of only logging. A contaminated test then reports that, not an unrelated assertion.
  3. Keep `ServiceLifetimeDiagnosticTest` as the measurement.
- **Not tried tonight:** whether step 1 removes every late start. An update that completes later, such as a notification future waiting for a cover, could still start the service after the stop.

### On hardware: the service after a Cast session (session 12, `cine` and `traidor`)

Evidence: `stage7-results.md`, session 12.

**The same sequence with both receivers:**

| Moment | Service |
|---|---|
| Nezh Cast open | Bound only |
| Remote and paused | Foreground and started (D1 as designed) |
| «Stop casting» | Out of the foreground, still started; paused notification |
| Home | No binding |
| About 55–60 s after Home | Android stops the idle service (`am_stop_idle_service`: 23:03:06.790 `cine`, 23:05:46.929 `traidor`); its notification goes |

The end callbacks were the same for both receivers: `ENDED 2161`, back to local paused, VOLUNTARY.

**Conclusion:**
- **On the device:** the service that stays after Cast is **legitimate and temporary**. It does not depend on the receiver, and nothing showed a service that should stop and does not.

### API 29 crash: reproduction attempt (inconclusive)
- **The attempt:** opt-in diagnostic `ServiceLifetimeDiagnosticTest.d_…` (`-e nezhDiag crash`; skipped otherwise). It toggled play/pause on the main thread while the instrumentation thread called `stopService`.
- **Result on API 29:** two runs of 20 s, about 19,000 rounds: no crash.
- **Why that proves nothing:**
  - the controller stayed bound, and a bound service is not brought down by `stopService`;
  - the suspected crash needs the last binding gone, as right after the isolation releases the controller.
- **The hypothesis stays open.**

**Open:** the API 29 crash and the test isolation finding stay open pending the owner's review. The service lifetime on the device is classified as legitimate.

### Test isolation fix (2026-12-20/21, owner-authorized; tests only)

**Cause of the contamination (confirmed):**
- The test's `@After` releases the controller and stops or clears the player.
- Those events run on the player thread (`NezhPlayback`), and Media3 then posts notification updates to the main thread. While playback counts as engaged, each update calls `startForegroundService`.
- The isolation called `stopService` from the instrumentation thread before that work had run out. A later update started the **same** instance again (no new instance: its `MediaSessionImpl` stayed until it was finally released), so it stayed started and the next test inherited it.
- A first fix (wait for the main thread to go idle, then stop on the main thread) was **not enough**. With it, the API 29 runs reported the isolation failure 1–3 times per `CastGatewayTest` run and 14–25 times per `playback.cast` run: what had only been logged before.

**Changed file (tests only):** `app/src/androidTest/.../playback/PlaybackSessionIsolation.kt`.
- **`PlaybackServiceControl.stop()`** first lets queued work run out, all from the test thread and with no sleep: main thread, then player thread (a barrier posted to the `NezhPlayback` looper, at most 5 s), then main thread again, twice. Then it sends `stopService` **from the main thread**, so it cannot land between Media3's `startForegroundService` and `startForeground`. Then it waits up to 10 s for the service to be destroyed (the existing check loop, unchanged).
- **After the stop**, the same settling runs once more. If the service is running again, it is stopped again and the test is **failed explicitly** ("PlaybackService not isolated before …: started again after the stop"). A service still running after 10 s is failed the same way. The failure is a JUnit "test mechanism" failure, so the run goes on; the instrumentation output reports it under the test that was about to start. Before, it was only a warning.
- **It runs only on the test thread** (`check` against the main thread). Every caller already does.

**Diagnostics (`ServiceLifetimeDiagnosticTest`, androidTest):**
- The opt-in pair `e_…`/`f_…` (`-e nezhDiag leak`) leaves a controller bound on purpose. On API 29 the run then reported `IllegalStateException: PlaybackService not isolated before f_runsAfterTheLeakedController …` (Tests run: 2, Failures: 1).
- The pair is skipped in normal runs. So is `d_…` (`-e nezhDiag crash`).

**Validation:** `ServiceLifetimeDiagnosticTest`, `CastGatewayTest` and `playback.cast`, 3 times per API, after the final fix.

| API | Diagnostic | `CastGatewayTest` | `playback.cast` | Isolation failures | Started again after cleanup | Foreground crash |
|---|---|---|---|---|---|---|
| 29 | 3/3 OK | 3/3 OK (12/12) | 1 OK; 2 with 1 failure (below) | 0 | 0 | 0 |
| 37 | 3/3 OK | 3/3 OK | 2 OK; 1 with 1 failure (below) | 0 | 0 | 0 |
| 23 | 3/3 OK | 3/3 OK | 3/3 OK | 0 | 0 | 0 |

Plus one quick API 29 pass before the matrix: `CastGatewayTest` 12/12 and `playback.cast` 62/62, with 0 isolation failures. JVM 736/0.

**Failures in the matrix, not caused by the isolation:**
- **`LoopbackReceiverTest.stoppingTheServerMidTransferEndsTheTransferItsThreadsAndItsPort` (API 29, 2 of 3 package runs):** "server threads left: [NezhCastHttp]".
  - The class alone: 0/5 failures with the listener; 1/5 **without any listener**. So it is independent of the isolation.
  - Likely cause (not proven): the test checks every `NezhCast*` thread of the process right after `server.stop()`; a pool worker can still be alive for a moment after `awaitTermination` returns.
  - Pre-existing, intermittent; not changed (outside this task).
- **`CastLoopbackTest.theReceiverPlaysTheQueueAdvancesAndLocalComesBackPausedAfterAConfirmedStop` (API 37, 1 of 3 package runs):** "timed out: next entry loaded".
  - The class alone 3/3 OK, with no isolation failure in that run.
  - Intermittent; cause not investigated.

**API 29 crash:** not seen in any run tonight. That is no proof that it is fixed: it was not reproduced before either. It stays open and separate.

**Remaining risk:**
- **Late work:** work that reaches the threads after the second settling (a cover still loading, say) can still start the service. It is then caught by the next test's isolation and reported, not inherited silently.
- **Leaked clients:** the isolation cannot release a client a test leaks; it reports it.

---

## D4 investigation (2026-12-21, no hardware)

Owner's task: find where a WAV load stalls, reproduce it under control, and design a minimal correction **without implementing it**. Tools: emulators API 23, 29, 37; `FakeCastLink`; the loopback receiver over Nezh's real HTTP server. No production code changed.

### Hardware evidence re-read (S7.1 log, `app/build/s7/s7_1_logcat.txt`)

| WAV load | HTTP | Receiver | Outcome |
|---|---|---|---|
| seq1 | `bytes=0-`, 206, 705,644 bytes in 84 ms, `complete=true` | PLAYING at 0, then BUFFERING at 264 ms about 1 s later | Stuck **4.7 min**, until the next load |
| seq3 | Whole file in 54 ms | PLAYING, then BUFFERING at 281 ms | The user skipped at once |
| seq5 | Whole file in 62 ms | PLAYING, then BUFFERING at **200 ms** | Stuck **39 s**, until the next load |
| seq12, seq14, seq20 | Whole file | PLAYING | The user skipped within 1–2 s |
| seq16 | Whole file in 76 ms | PLAYING, then `IDLE/FINISHED` 4 s later | Played fully |

**What the log shows:**
- **Same bytes, same response:** every WAV load got the same bytes and the same response.
- **No request during a stall:** no HTTP request at all.
- **No connection left open:** the request after each stall shows `concurrent=1`.
- **The response:** `206`, `Content-Range`, `Accept-Ranges`, `Content-Length`, `Content-Type: audio/wav`, `Cache-Control: no-store`, `Connection: close`. It is the same for every format.
- **`complete=true` means:** the server wrote every byte to the socket. It does not prove that the receiver consumed them.

### What Nezh does during a receiver stall (code; test below)
- `BUFFERING` maps to `REMOTE_PLAYING`.
- `onPlaybackStatus` ignores it (`else -> Unit`).
- The shown state is `STATE_BUFFERING`.
- `estimatePositionMs` does not extrapolate outside `PLAYING`, so the position stays frozen at the last report. What Nezh shows is true.
- **No window, no reaction.** Nezh waits until the user acts.
- **Recovery:** on hardware, «next» after the 39 s stall loaded the next entry normally (seq6), without a restart.

### Controlled reproduction (new diagnostic tests)

**In `LoopbackReceiverTest`** (Nezh's real server; Nezh's player over loopback as the client):

| Test | Scenario | Observed |
|---|---|---|
| `d4_theWavThatStalledOnCineIsServedWholeAndPlaysToTheEndFiveTimes` | **The exact file** (`tone_pcm.wav`, 705,644 bytes), 5 loads in a row | Each served whole (`complete=true`), each played to the end, every file closed |
| `d4_aWavServedSlowerThanItPlaysBuffersThenPlaysToTheEnd` | 4 KB every 50 ms (below the PCM rate) | Plays to the end; request complete; files closed |
| `d4_aWavCancelledMidTransferLeavesNoFileOpen` | Raw client reads the first bytes and closes mid-transfer | `complete=false client disconnected`; file closed |
| `d4_aWavWhoseServerStopsMidTransferEndsInAnErrorAndANewServerPlaysIt` | Server stopped mid-transfer, then a new server | The player is **not left waiting**: `ERROR_CODE_IO_NETWORK_CONNECTION_FAILED` after 3.0–3.1 s; on a new server the WAV plays to the end |
| `d4_aClientThatStopsReadingHoldsItsRequestUntilItLeaves` | Raw client reads 4 KB, then reads nothing (WAV 220 KB, and the 1.2 MB ALAC) | Loopback buffers absorb both files: the request ends at once (19–20 ms); after the close, one request and the file closed |

**In `CastRemoteModeTest`** (`FakeCastLink`, fake clock):

| Test | Observed |
|---|---|
| `d4_aReceiverStuckInBufferingIsShownBufferingAtAFrozenPositionUntilTheUserSkips` | PLAYING then BUFFERING at 200 ms. After 5 min of fake clock: still remote, `STATE_BUFFERING`, position frozen at 200 ms, no command sent. «Next» loads the next entry and plays: **Nezh's side of D4 reproduced deterministically** |

**Results:**

| API | Runs | Result |
|---|---|---|
| 37 | 6 tests × 2 runs, plus the first 5 tests × 3 | All OK |
| 29 | 6 tests × 2, plus 5 × 3 | All OK |
| 23 | 6 tests × 2, plus 5 × 3 | All OK after one test was reworked (below) |

The reworked cancel test passed 3/3 on each API.

**Test note (API 23):**
- **What failed:** the first cancel test released the ExoPlayer client.
- **What was seen:** on API 23 the request still completed (2.78 s), as if the client went on reading. The inference (not proven) is that Android 6's HTTP stack drains the rest of the response when the stream is closed, instead of disconnecting.
- **What changed:** the test now uses a raw socket. This says nothing about a Cast receiver.

### Diagnosis

**Classification: reproduced (on hardware, S7.1), cause still uncertain.** Nezh's missing reaction is reproduced deterministically. The receiver's stall itself cannot be reproduced without a Cast receiver.

**Hypotheses, by evidence:**
1. **Most likely: a stall inside the receiver's media pipeline** (Chromecast HD, `cine`) with this short PCM WAV, after it already had the whole file.
   - **Delivery:** complete, with no further request and no connection left open.
   - **Intermittent:** with identical bytes and an identical response (seq16 played fully).
   - **Elsewhere:** the same WAV played on `traidor` (S7.4) and in session A6. It plays 5/5 per run with a standard player over Nezh's server on three API levels.
2. **Possible: an interaction between the receiver and Nezh's response** (`Connection: close`, `Cache-Control: no-store`, a 206 to `bytes=0-`). Against it:
   - the stalled receiver asked for nothing more;
   - the same response worked in most loads.

   Not excluded without hardware.
3. **Weak: the file's shortness** (4 s). The stall happens at 200–280 ms, far from the end.

**Not the cause, on the evidence:**
- the server hanging, or an open connection or thread;
- the server's Range handling (only `bytes=0-` was asked for);
- the gateway or callbacks (statuses arrived and were applied correctly);
- the state machine (consistent: buffering shown, position frozen).

**Specific to WAV?**
- **Seen with:** WAV on `cine` only.
- **Not seen with:** MP3, AAC or FLAC on either receiver.
- **On Nezh's side:** the missing reaction applies to **any** format that stalls in `BUFFERING`.

### Minimal correction design (not implemented; needs approval)

**Constraint:**
- **Why a window is needed:** a stalled receiver sends no further status, so no event marks the stall. An event-based rule cannot detect it without a time limit.
- **What it would be:** one one-shot window, like the existing reconnection, stop-confirmation and seek-settle windows. It is not polling, and it is armed only in one state.

**Proposal A, recommended:**
- **Where:** in `CastModeController`.
- **Armed:** when a status of the current load reports `BUFFERING` while the intent is to play.
- **Cleared:** by any status of that load that leaves `BUFFERING`, by a pause, a stop, a new load, a suspension or the session's end.
- **When it elapses:**
  - the first time for this load, the same entry is loaded once more at the last reported position;
  - if it stalls again, it is a load failure: `OTHER` stops and reports, as the existing failure path does.
- **Value:** 30 s as a starting point (S7.1 stalls lasted 39 s and 4.7 min; normal `BUFFERING` phases lasted under 0.2 s).
- **Touches:** `CastModeController` and the failure classification (`RemoteFailures.kt`), plus a timing value in the session config (`DebugCastTimings`). No new `CastModeState` (the retry is a load).
- **Tests:** `FakeCastLink` with the fake clock for every path:
  - stall then retry;
  - retry that plays;
  - second stall then failure;
  - each clearing event;
  - a late status of the old load after the retry.

**Alternatives:**
- **B:** same window, no retry: stop and report at once. Simpler; loses a recoverable hiccup.
- **C:** same window, skip to the next entry. Silently drops a track; inconsistent with D5's "documented format: stop" rule.
- **D:** accept, document, and keep the user's «next» as the recovery. No code; the silence stays.

**Owner decisions needed:** A, B, C or D; the window value; whether the retry reloads at the frozen position or from the start.

### Needs hardware (see `hardware-battery.md`, HB-10)
- Whether `tone_pcm.wav` still stalls on `cine`, and how often (for example 10 loads).
- Whether a longer WAV stalls.
- Whether the same file served by another plain HTTP server stalls, to rule Nezh's response in or out (hypothesis 2).
- With a correction: its reaction on `cine` and `traidor`.

**Package check after the test changes:** `playback.cast` (72 tests, including the 6 D4 diagnostics) 72/72 on API 23, 29 and 37, one run each.

**D4 stays open:** reproduced on hardware, cause uncertain, correction designed (A–D) and awaiting the owner's decision.

### D4 policy A implemented (2026-12-21, owner decision)

**Cause: still uncertain.** Most likely a stall inside the receiver (`cine`), see the investigation above. The policy below makes Nezh react to a stall of any cause; it does not fix the receiver.

**Before:**
- A receiver stuck in `BUFFERING` left Nezh showing «buffering» at a frozen position, with no end.
- Only the user's «next» or «stop» recovered.

**Policy (owner's decisions):**
- **Arming:** a `BUFFERING` status of the current load while playing is wanted arms one one-shot window of **30 s** (`CastSessionConfig.stallWindowMs`; Debug: `DebugCastTimings.STALL_WINDOW_MS`).
- **Cancelling:** any other status of that load (PLAYING, PAUSED, IDLE…), a pause, a stop, a new load (the user's, or any other), a suspension, the session's end, or a failure.
- **Repeats:** further `BUFFERING` statuses do not re-arm or extend the window.
- **When it elapses (first time):** the same entry is loaded once more **from the frozen position**, the last position the receiver reported for that load, not extrapolated. `autoplay` follows the intent (play).
- **When it elapses for that reload:** a terminal load failure.
  - **Receiver:** `StopMedia` is sent to it, because it still holds the media and must not start playing later.
  - **Report:** the existing failure path (`LOAD_FAILED`, then `REMOTE_STOPPED`) with the error `CAST_RECEIVER_STALLED`.
  - **Next entry:** never a skip (the new signal `ReceiverStalled` is always `OTHER`).
  - **Casting:** not treated as a transfer failure, so casting is not ended.
- **No new retries:** a stall of the reload is terminal. A later load started by the user is a new load, with its own one reload.

**Load identity (reused, nothing new):**
- **Which load:** the window keeps the `seq` that armed it (`stallSeq`). The reload's `seq` is kept in `stallReloadSeq`.
- **When it elapses, it acts only if:**
  - that `seq` is still the current load;
  - the state is `REMOTE_PLAYING`;
  - playing is wanted;
  - transport is accepted;
  - the model's current entry is still the load's entry.
- **Late events:**
  - statuses of earlier loads or sessions are dropped before they reach the policy (`isCurrentLoad`);
  - an old window cannot reload a new song, even if its removal were missed.

**Position not available:**
- **Contract:** `RemoteSnapshot.positionMs` may be null, and then the window is **not armed** (the previous behavior: no invented position).
- **With the real gateway:** a `BUFFERING` always carries a position (`CastTranslation` maps it with `coerceAtLeast(0)`; only `IDLE` can lack one). So the case does not occur today.
- **Owner decision, if ever wanted:** another rule for a null position (for example the load's own start position).

**Files changed:**
- `CastModeController.kt`: the window, its clearing points, the reload and the terminal failure (with `StopMedia`), and the error code.
- `RemoteFailures.kt`: the signal `ReceiverStalled`, classified `OTHER` and counted as an accepted load.
- `RemoteMessages.kt`: `CastSessionConfig.stallWindowMs`, default 30 s.
- `CastGateway.kt` (Debug): only `DebugCastTimings.STALL_WINDOW_MS` and passing it to the config, the existing place of the timings.
- **Tests:**
  - `GatewayCoreTest.kt` and `GatewayLogTest.kt`: their config's clock named, because a new last parameter rules out the trailing lambda;
  - `CastRemoteModeTest.kt`: the D4 tests.
- **Not changed:** `CastModeState`, `PlaybackService`, the HTTP server, R2.

**Tests (`CastRemoteModeTest`, `FakeCastLink`, deterministic timing):**
- **Timing:** a short window where it must fire, awaited by its command. Where it must not fire, a longer window and a delayed barrier on the controller's own looper, which runs after the window would have. No 30 s waits.

| Test | Covers (owner's list) |
|---|---|
| `d4_aLoadStuckInBufferingIsLoadedAgainOnceFromItsFrozenPosition` | 1, 13: one reload, same entry, `startMs` = frozen 4,200 ms, autoplay; position not extrapolated (fake clock +60 s) |
| `d4_playingAgainBeforeTheWindowCancelsIt` | 2 |
| `d4_aPauseBeforeTheWindowCancelsIt` | 3 |
| `d4_aStopBeforeTheWindowCancelsIt` | 4 |
| `d4_anotherSongBeforeTheWindowIsNotReloadedByTheOldWindow` | 5 |
| `d4_aSuspensionBeforeTheWindowCancelsIt` | 6 |
| `d4_theSessionEndingBeforeTheWindowCancelsIt` | 7 |
| `d4_repeatedBufferingStatusesReloadOnce` | 8, and a late status of the old load after the reload |
| `d4_theReloadThatPlaysEndsTheRecoveryAndLateStatusesOfTheOldLoadChangeNothing` | 9, 10 |
| `d4_aReloadThatStallsAgainFailsWithoutSkippingAndIsNotRetried` | 11, 12: `StopMedia`, `REMOTE_STOPPED`, `CAST_RECEIVER_STALLED`, no skip, no further reload; a late PLAYING of the old load does not clear the reload's window |

**Test evidence:**
- **Before the policy:** the 4 tests that need a reload or a failure failed ("no Load sent"). The 6 cancelling tests passed, as nothing reacted then.
- **Mutation check:** without the clearing by a non-`BUFFERING` status, `d4_playingAgainBeforeTheWindowCancelsIt` fails ("no reload"). Reverted.
- **First failure of the terminal test:** the policy acted, but the test waited for the transient `LOAD_FAILED`. That also showed the failure path sends no `StopMedia`, which a stalled receiver needs; both corrected.
- **The earlier diagnostic** (`d4_aReceiverStuckInBuffering…UntilTheUserSkips`) described the old behavior and was replaced by these tests.

**Results:** see "D4 policy A: results" below.

**Validation state:**
- **Automated:** yes.
- **Physical:** pending (`hardware-battery.md`, HB-10). **D4 is not closed** until the recovery is seen on hardware.

**D4 policy A: results.**

| Suite | API 37 | API 29 | API 23 |
|---|---|---|---|
| `playback.cast` (81, including the 10 D4 policy tests) | 2/2 OK | 2/2 OK | 2/2 OK |
| `CastGatewayTest` (12) | 2/2 OK | 2/2 OK | 2/2 OK |
| `ServiceLifetimeDiagnosticTest` | 2/2 OK | 2/2 OK | 2/2 OK |

The D4 tests alone also passed 10/10 four times on API 37 (two of those runs were before the StopMedia correction and failed only the terminal test).

- **Isolation:** 0 failures, 0 services started again.
- **JVM:** 736/0.
- **Release and lint:** `assembleRelease` and `lintVitalRelease` OK; `lintDebug` 12/51, none in a changed file.

**D4 stays open** until the recovery is validated on hardware (HB-10).

---

## D8 investigation: a network loss during remote playback (2026-12-21, no hardware)

Owner's task: what each part does when the phone loses connectivity while the receiver plays its buffer. No production code changed. Hardware evidence: S7.3 (`stage7-results.md`), log `app/build/s7/s7_1_logcat.txt`.

### What the code does today

**Path of data and events:**
```
Receiver --HTTP GET/Range--> CastMediaServer (Wi-Fi address, one per session) <-- CastDelivery.prepare (each load)
Receiver --Cast channel--> SDK --SessionManagerListener--> CastGateway/GatewayCore --RemoteEvent--> CastModeController
CastModeController --RemoteCommand--> GatewayCore --> SDK --> Receiver
```

**The shared options** (`CastLabOptionsProvider`, checked by `NezhCastRequirements`):
- reconnection service off;
- `resumeSavedSession` off;
- `stopReceiverApplicationWhenEndingSession` on.

**Phone loses Wi-Fi (S7.3, measured):**
- 14:37:09.671: the server's `accept` fails (`http accept error SocketException`).
- 278 ms later: the SDK ends the session (`ENDED 2155`), with no `SUSPENDED`.
- The controller returns local **paused** at the estimate (involuntary end), and `stopAll` stops the server.
- Nothing reconnects when Wi-Fi returns.
- The receiver plays its buffer for minutes; Nezh cannot reach it. This is D8's overlap risk if the user presses Play.

**Receiver lost (S7.3 N3):** `SUSPENDED` (2256), then `ENDED 2155` 64 ms later. The same return to local.

**So with today's options, the session does not survive a phone-side loss.** A session that stays connected while the phone has no network was never observed. A suspension ends almost at once.

**What detects what:**

| Event | Detected by | Not detected |
|---|---|---|
| Phone loses Wi-Fi | The SDK (session end, 2155); the server (accept error) | — |
| Receiver keeps playing its buffer after the end | Nothing (no session) | The overlap with local playback |
| Receiver runs out of data, session alive | The receiver's `BUFFERING` status, then D4's window | Whether the cause is the network or the receiver (D4 reports `CAST_RECEIVER_STALLED`) |
| Server unreachable or stopped, session alive | Only indirectly: receiver errors (`MediaError` 103 → `OTHER`) or a stall (D4) | — |
| Process death | Nothing in Nezh; the receiver plays its buffer (L5, P4) | — |

**Differences between the three:**
- **Network loss:** today the SDK ends the session, so Nezh goes local paused while the receiver plays on.
- **Cast disconnection** (stop from outside, receiver off): the session ends the same way, and the receiver usually stops.
- **Process death:** nothing runs, so the receiver plays its buffer and Nezh restores paused on the next start.

### Defect found: the server stays "running" after an accept failure (confirmed in code and test)
- **In `CastMediaServer.acceptLoop`:** an `IOException` from `accept()` while the socket is still open ends the loop (`break`). The socket stays open, so `isRunning` stays `true`, but nothing accepts any more.
- **In `CastDelivery`:** it reuses the same server for the whole session (`server ?: startServer()`) and never checks it. It also keeps the address it was started on.
- **Effect:** if a session survives an accept failure, every later request and every later load gets no answer until the session ends. That would happen with reconnection on (P1), or with a short loss the SDK does not notice. The receiver would then stall (D4 would reload once and then report `CAST_RECEIVER_STALLED`, a misattribution), or report a network error (`OTHER`, stop).
- **Today's impact:** none observed. On hardware the session ended 278 ms after the accept failure, and `stopAll` stopped the server. It is a latent defect that matters as soon as a session can outlive a network loss.
- **Reproduction:** `LoopbackReceiverTest.d8_characterization_afterAnAcceptFailureTheServerSaysRunningButAnswersNothing`. The fault is injected through reflection: the server socket's accept timeout is set to 1 ms, so the next accept throws with the socket open.
  - Result: `running=true answered=false`.
  - It is a characterization of the current behavior; it should be inverted when the defect is fixed.
  - It is a transport-fault simulation, not a real network loss.

### Tests added (simulations, not real network loss)

| Test | Kind | Result |
|---|---|---|
| `LoopbackReceiverTest.d8_aReceiverThatHasTheWholeFilePlaysOnAfterTheServerIsGone` | Server stopped after the client buffered the whole file | The client plays to the end with no error; no server threads; files closed |
| `LoopbackReceiverTest.d8_characterization_afterAnAcceptFailureTheServerSaysRunningButAnswersNothing` | Accept failure injected | Current defect recorded (above) |
| `CastRemoteModeTest.d8_lateEventsOfASessionLostToTheNetworkChangeNothingOnceLocalIsBack` | Session ended (as 2155), then late events of that session: PLAYING, BUFFERING, load result, `MediaError` 103, suspend and resume | Local stays paused at the estimate; nothing sent; no error shown |

**Existing tests that already cover other cases:**
- the session ending while playing or paused comes back paused at the estimate (`aSessionEndedWhilePlaying…`, `aSessionEndedAfterAPausedStatus…`);
- a session that does not resume comes back paused (`aSessionThatDoesNotResume…`);
- no transport while suspended (`aSuspendedSessionThatResumesKeepsPlayingRemotely`);
- queue changes while suspended (the R2 tests);
- a server stopped mid-transfer ends the client in an error after about 3 s, and a new server serves again (`d4_aWavWhoseServerStops…`).

**Results:**
- **D8 tests:** 3/3, twice each on API 23, 29 and 37.
- **`playback.cast`** (84): 84/84 on API 37 and API 23; on API 29, 83/84. The one failure is the known independent intermittent `stoppingTheServerMidTransferEndsTheTransferItsThreadsAndItsPort` ("server threads left: [NezhCastHttp]", which also fails without any listener). It is not D8.

**Not reproducible without hardware:**
- a real Wi-Fi loss and its SDK callbacks;
- the receiver playing its buffer after the session ends;
- whether a short loss can leave the session alive on this phone;
- the overlap when the user presses Play.

### Recommended policy per case

| Case | Today | Recommended |
|---|---|---|
| Receiver keeps playing its buffer (session ended, today's options) | Local paused; the receiver plays on; overlap if the user plays | **P-D8-2:** a one-time notice after an involuntary end while the receiver was playing («El receptor puede seguir sonando unos minutos»). No timer; two strings |
| Receiver runs out of data, `BUFFERING` (session alive) | D4 window: one reload, then `CAST_RECEIVER_STALLED` | Keep D4. With **P-D8-1** the reload gets a working server again. Later, a D4 decision could report a transfer cause instead of a stall when the server is known dead. Not changed now: D4 is frozen |
| Network back before the buffer runs out | Session already ended; nothing reconnects | Accept for now. Rejoin and stop the receiver only with **P1** (reconnection), a separate decision |
| Network back after playback failed | Local paused, or `REMOTE_STOPPED` with the error if the session survived | No automatic play. The user's retry starts a new load, which needs **P-D8-1** to work |
| Session ends during the loss | Local paused at the estimate; late events dropped (tested) | Keep |
| User skips or stops during the loss | Session ended: local actions only. Suspended: transport refused; queue edits reconciled on resume (R2) | Keep. The overlap risk is covered by P-D8-2's notice |

**How the priorities are met:**
- **Nezh keeps the queue:** the model stays the authority throughout.
- **No local start:** no automatic local play anywhere.
- **No skipping on ambiguous network errors:** `OTHER` never skips.
- **Recoverable sessions are not destroyed:** none is destroyed without evidence (today the SDK ends them).
- **Nothing kept alive:** `stopAll` stops the server at the session's end.
- **Not confused with D4 or D5:** the misattribution risk exists only in the latent case above.

### Production changes proposed (not implemented; need authorization)
- **P-D8-1, a self-healing server (small, recommended).**
  - **`CastMediaServer.acceptLoop`:** on an accept failure with the socket open, close the server socket, so `isRunning` becomes false.
  - **`CastDelivery.prepareNow`:** reuse the server only if it is running; otherwise start a new one on the **current** address.
  - **Result:** the next load (the user's, or D4's reload) gets a working URL.
  - **Tests:** invert the characterization test, and add a `CastDelivery` loopback test (accept failure → the next `prepare` serves).
  - **No timer, no polling.**
- **P-D8-2, a notice after an involuntary end while the receiver was playing.**
  - **Touches:** the controller's involuntary-end path, the existing notice path to the UI, and two strings in `values` and `values-es`.
  - **Effect:** it does not prevent the overlap; it explains it.
- **P-D8-3, rejoin and stop the receiver when the network returns.** Depends on P1 (the SDK's reconnection, refused by `NezhCastRequirements` today). Larger; a decision of its own.

### D8 status
- **Investigated:** yes.
- **Automated:** in part (the three simulations above).
- **Pending decision:** P-D8-1, P-D8-2, P-D8-3.
- **Pending physical:** HB-11.
- **Open.**

### D8: P-D8-1 and P-D8-2 implemented (2026-12-21, owner decisions)

P1 (the SDK's reconnection) stays off; P-D8-3 is not implemented.

**P-D8-1, a self-healing server.**
- `CastMediaServer.acceptLoop`: an accept failure with the socket still open now closes the socket (`http accept error …: server closed`), so `isRunning` turns false. `stop()` still releases the connections and workers.
- `CastDelivery.prepareNow`, through the new `runningServer()`: the current server is reused only while it runs. One that stopped accepting is stopped and replaced on the address Wi-Fi has **now**.
- Both run on the delivery's single `NezhCastIo` thread, as `stopAll`, so replacement and stop never race.
- No timer, no polling.
- **Residual race:** an accept failing just after a load was handed its URL leaves that one load on the dead server. It then fails as any network error (`OTHER`, or D4's stall), and the next load gets a new server.

**P-D8-2, a notice that the receiver may play on.**
- **Condition** (reliable, in the controller): `onSessionEnded` outside `STOPPING_REMOTE` (an involuntary end) **while the state was `REMOTE_PLAYING`**.
- **Never shown for:**
  - a voluntary stop;
  - an end while paused, loading or suspended (a suspension then an end means the receiver itself was lost, as in S7.3 N3);
  - the change between local and remote.
- **Once per end:** a session ends once, so late events of it are dropped.
- **Path** (the existing one for playback notices):
  - `CastHost.receiverMayPlayOn()`;
  - `PlaybackService.CastSeams` → `notifyNezhControllers(CAST_RECEIVER_MAY_PLAY_ON_COMMAND)`, which goes to Nezh's own controllers only;
  - `PlayerConnection` (`castReceiverMayPlayOn`, cleared with the other messages when the user acts, and not carried over to a reconnection);
  - `PlayerScreen.PlaybackMessages`, as information text, not an error color.
- **Strings:** `cast_receiver_may_play_on`.
  - en: "The receiver may continue playing for a few minutes."
  - es: "El receptor puede seguir reproduciendo durante unos minutos."
- **Local playback:** comes back paused as before; nothing starts it.

**Files:**
- Production:
  - `CastMediaServer.kt`, `CastDelivery.kt` (P-D8-1);
  - `CastModeController.kt` (the `CastHost` call and interface), `PlaybackService.kt` (owner-authorized: `CastSeams` and the command), `PlayerConnection.kt`, `PlayerScreen.kt`, `values/strings.xml`, `values-es/strings.xml` (P-D8-2).
- Tests:
  - `LoopbackReceiverTest.kt`: the characterization test inverted into `d8_afterAnAcceptFailureTheServerStopsSayingItRunsAndANewOneServes`, and the new `d8_theDeliveryDoesNotReuseAServerThatStoppedAcceptingAndTheNextLoadIsServed`;
  - `CastRemoteModeTest.kt`: 4 notice tests;
  - `RemoteModeHarness.kt`: a record of the custom actions the service sends, and a request/answer barrier;
  - `ProvisionalPlaybackStateTest.kt`: the notice is not carried over;
  - `CastReceiverNoticeUiTest.kt`: new UI test.

**Test exclusion (owner decision):**
- **Which:** the two P-D8-1 tests are skipped below API 24, through `Assume` in their shared injection helper.
- **Why:**
  - the fault is injected with `ServerSocket.setSoTimeout` on a socket whose accept thread is already blocked;
  - on API 23 (Harmony `ServerSocket`) that call deadlocks the test thread: seen in the stuck run, with the test thread in `futex_wait`, both accept threads in the kernel's accept, and no request made.
- **A test-only limit:** Nezh never calls `setSoTimeout` on its server socket.
- **The stack dump** (`kill -3`) was lost: the API 23 emulator has no `/data/anr`. The Harmony locking itself is not checked against source (only the API 37 platform is installed).

**Test environment note (API 23):**
- **What failed:** every activity-based test (also the unrelated `LicensesNoticeTest`), in the final run and after a cold boot.
- **Why:** the emulator reported `mIsPowered=false`, so its `stay_on_while_plugged_in` did not apply, and the screen slept after 60 s (`Display Power: state=OFF`).
- **Fix:** `adb emu power ac on`, after which the same 20 tests passed.
- **Not a Nezh defect.** Start API 23 runs with the emulator on AC power.

**Results:**

| Suite | API 23 | API 29 | API 37 |
|---|---|---|---|
| `playback.cast` (89) | 86 OK, 2 skipped (P-D8-1 injection), 1 failure (media key, below) | 89/89 | 89/89 |
| `CastGatewayTest` (12) | 12/12 (after AC power) | 12/12 | 12/12 |
| `ServiceLifetimeDiagnosticTest` | OK | OK | OK |
| D8 notice tests (4) | 2/2 runs | 2/2 runs | 2/2 runs |
| `ProvisionalPlaybackStateTest` | OK (after AC power) | OK | OK |
| `CastReceiverNoticeUiTest` | OK (after AC power) | OK | not run (Compose rule tests do not run on API 37) |

- **The API 23 media-key failure:** `aMediaKeyFromTheSystemReachesTheReceiver` failed in the run with the sleeping screen, then passed twice once the screen was on.
- **Before in this task:**
  - the P-D8-1 matrix passed twice on API 37 and API 29;
  - its only failure was the known intermittent `stoppingTheServerMidTransfer…` (API 29).
- **JVM:** 736/0. Once, `CastMediaServerTest.aLateRequestForARevokedTokenOpensNoFile` failed: the test reads the log before the server's thread writes it. It is a test race, 10/10 when repeated; not changed here.
- **Release and lint:** `assembleRelease` and `lintVitalRelease` OK; no Cast SDK class in the Release APK. `lintDebug` 12/51, none new: the 12 `UnsafeOptInUsageError` in `PlaybackService` and the `tech_bits` plural warning are the known ones.

**D8 status:**
- **Automated:** P-D8-1 and P-D8-2.
- **Physical:** pending (HB-11).
- **Not implemented:** P-D8-3 (needs P1).
- **Open.**

---

## Automated batch: T1, T2 and Cast UI steps 1–2 (2026-12-21)

Owner-authorized. Emulators only (API 23, 29, 37); no physical device. **Automated validation, not a Chromecast validation.** Evidence: `app/build/uit/` (final run), `app/build/r1/t1_37.*`, `t2_37.*`, `t2b_37.*` (first runs).

### T1 — D4 end to end (`CastLoopbackTest.d4_aStalledTransferIsLoadedAgainOnceFromTheFrozenPositionOverARangeAndPlaysAgain`)

**Setup:**
- `LoopbackCastLink` (an ExoPlayer receiver) fetches from Nezh's real HTTP server through the real `CastDelivery`, over 127.0.0.1.
- A test-only gate in `LoopbackCastLink` lets the first load's transfer give 64 KB (about 4 s of `mp3_cbr_untagged.mp3`), then blocks. The receiver runs out of data and reports a real `BUFFERING`.
- D4's window is 1.5 s, through `CastSessionConfig.stallWindowMs`; the production value (30 s) is unchanged.

**Observed (identical on API 37, 29 and 23):**
- `load seq=0 stalled in BUFFERING at 4089 ms: loading it again once`;
- exactly one reload of the same entry, with `startMs = 4089`;
- the receiver asks the real server for `range=bytes=65052-` and gets **206**;
- the receiver plays the reload;
- after another window: no other load, no error, no local playback (the harness checks the local player throughout).

**Results:** 3/3 on API 37, 3/3 on API 29, 3/3 on API 23 (`playback.cast` once, plus two targeted runs).

### T2 — a real Wi-Fi loss inside the emulator (`CastRemoteModeTest.d8_aRealWifiLossClosesTheServerAndTheNextLoadIsServedOnTheCurrentAddress`)

**First attempt, withdrawn (API 37 only):**
- **The setup:** a `LoopbackCastLink` receiver fetching from the Wi-Fi address.
- **Why it was withdrawn:** it never fetched (`requests=0`). The receiver runs inside the Debug app, whose network security config allows cleartext HTTP to 127.0.0.1 only.
- **A test-environment limit:** a Chromecast is not bound by it.
- **Not part of the results below.**

**Final test:**
- **Real:** the interface loss (the emulator's own Wi-Fi turned off with `cmd wifi` / `svc wifi`; the host's network untouched), Nezh's `CastDelivery` on `wlan0`'s address, and the controller.
- **Simulated:** the receiver is `FakeCastLink`, and its HTTP fetch is a raw socket, which is not subject to that policy.
- **The session:** the fake link keeps it through the loss, which is the case P-D8-1 is for.
- **Wi-Fi is always turned back on** (`finally`).

| API | Observed | Runs |
|---|---|---|
| **29** | Wi-Fi off: the listening socket is broken, and `accept()` fails 0.7–1.3 s later (`http accept error SocketException: server closed`). On the next load `CastDelivery` logs `http server no longer accepting: starting a new one`; the new server serves it (200, whole body) on the current address. **P-D8-1 exercised by a real interface loss** (emulator) | 3/3 pass |
| **37** | Wi-Fi off: `wlan0`'s address goes (checked: no IPv4 after about 2 s). Android destroys only live connections ("Destroyed live tcp sockets for local address /10.0.2.16 … states=14", no LISTEN), so the **listening socket survives** and `accept()` does not fail in 20 s. **P-D8-1 does not act** (the server still accepts). The address comes back the same, and the same server serves the next load | 3/3 pass |
| **23** | **Skipped:** no `wlan0` on this emulator image. Not a product failure | 3/3 skipped |

**Pending investigation (hypothesis, not reproduced, not a confirmed bug):**
- **The scenario:** where the listening socket survives a Wi-Fi loss (as on the API 37 emulator), but Wi-Fi comes back with a **different** address.
- **What could happen:** the server would still be "running", bound to the old address. `CastDelivery` reuses a running server, so the next load's URL could be unreachable.
- **Not seen:** in every run the address came back the same.
- **Not changed:** the Cast Core, by owner decision.
- **A hardware note:** on the Moto (S7.3) `accept()` did fail on a Wi-Fi loss, so that phone behaved like the API 29 emulator.

### Cast UI, steps 1 and 2 (Debug only)

**Step 1, the slot:**
- `NowPlayingScreen` and `PlayerScreen` take an optional `castButton` composable, passed from `MainActivity` into Now Playing's header, just before the options (⋮).
- `main` has no Cast reference: `nowPlayingCastButton()` is defined per build type.
  - **Debug:** `src/debug/java/com/nezhlabs/nezh/NowPlayingCastButton.kt` gives the button.
  - **Release:** `src/release/java/com/nezhlabs/nezh/NowPlayingCastButton.kt` returns `null`, so there is no button.

**Step 2, the button (`castgateway/CastNowPlayingButton.kt`, Debug):**
- **The state function:** `castButtonState(CastGatewayState?)` maps the gateway's own state, its one source of truth, to `INACTIVE`, `CONNECTING`, `CONNECTED`, `RECONNECTING` or `UNAVAILABLE`.
- **The button** (`CastButton`):
  - 48 dp, with no click action yet;
  - a content description and a state description for each state;
  - no animation;
  - theme colors: accent when connected, muted otherwise; dimmed when unavailable.
- **Resources:** strings in the Debug `values` and `values-es`; the Material icons `ic_cast` and `ic_cast_connected` (Apache 2.0) in Debug resources only.
- **No Cast is started:** the button reads the gateway only if «Nezh Cast» already created it (`CastGateway.existing()`), again on each resume, with no polling. It never creates the gateway or `CastContext`, starts no discovery, opens no chooser and makes no connection.

**Tests:**
- **JVM `CastButtonStateTest`:** every phase and availability covered. JVM 740/0.
- **Compose** (`CastNowPlayingButtonTest`: states, 48 dp, no click action, no gateway created; `NowPlayingHeaderButtonTest`: placement before ⋮, absent without a slot): 4/4 on API 29 and API 23. Not run on API 37 (the known Compose-rule limitation there).
- **`CastGatewayTest.usingNezhCreatesNothingOfCast`:** passes on API 37, 29 and 23.

**Steps 3–6:** not part of this batch. Steps 3–5 were done later the same day (`stage6r-b1-design.md`, "Cast UI from Now Playing, steps 3–5"); step 6 is HB-UI in `hardware-battery.md`.

### Release check (after this batch)
- **Builds:** `assembleRelease` OK; `lintVitalRelease` OK (forced to re-analyze the current code, result 0).
- **The Release APK contains:**
  - no Cast SDK class, no `castgateway` and no `mediarouter`;
  - no `ic_cast` resources and no `nezhcast_*` strings;
  - no Cast manifest entry.
- **Its only related symbols** are the Release no-op `NowPlayingCastButtonKt.nowPlayingCastButton` (which returns `null`).

### Status
- **D4 and D8:** still open; HB-10 and HB-11 pending hardware. T1 and T2 are emulator evidence only.

## Physical findings of 2026-12-21 — investigation (2026-12-22)

The owner's physical tests of 2026-12-21 evening (mostly `traidor`, Google Home Mini), reported in writing. **No log of that session exists:** none was recorded on the PC, and the Moto's log buffers (256 KiB each) no longer held 22:00–22:40 the next morning (read-only dump, owner-authorized: `app/build/moto/logcat_all.txt`; `main` starts 07:23, `radio` only covers that time and holds nothing of Nezh or Cast). Everything below comes from the code and from automated tests; **nothing is validated physically**. Working assumption: `cine` behaves the same unless shown otherwise.

Evidence: `app/build/fnd/`, `fnd2/`, `fnd3/` (emulator runs). Investigation tests: `CastRemoteModeTest` `f7_…`, `f2a_…`, `f2b_…`, `f2c_…` (FakeCastLink, real service).

| # | Finding | Status | Cause |
|---|---|---|---|
| 1 | Phone Wi-Fi off: no notice seen | **Changed** (UI) | The P-D8-2 notice was a line in the library's message area, which Now Playing covers. Now one Material 3 snackbar over every screen (`CastReceiverNotice`, `MainActivity`'s host), text «The connection to the Cast device was lost. The music may keep playing on it.» Same trigger (P-D8-2: involuntary end from REMOTE_PLAYING; never a voluntary stop); nothing reconnects, stops the receiver or plays locally |
| 2A | Receiver unplugged: no notice | Investigated; fix needs approval | **Confirmed in code and test (`f2a`):** an unplugged receiver suspends the session (not an end); after the reconnection window Nezh sends `EndSession` and returns local paused, by `onReconnectWindowElapsed`, which never tells P-D8-2 (by design: an unplugged receiver cannot play on). The physical report says reconnection lasted until the receiver came back, longer than the 20 s window: **not explained** (hypothesis: the SDK keeps its own suspended session after Nezh's `EndSession`); needs a log |
| 2B | Receiver unplugged: Nezh still shows playing, the position runs on | **Fixed** (owner-approved 2026-12-22); automated only | While SUSPENDED `estimatePositionMs` keeps extrapolating from the last PLAYING status (6,000 → 11,000 ms in 5 s), `playWhenReady` stays true and the state is BUFFERING, so the UI shows the pause button. Never local playback (the harness checks it) |
| 2C | After a manual reconnection the audio resumed at the old position but Nezh showed 0:00 | **Not reproduced** (`f2c`, API 23/29/37) | Nezh loads from where local came back (8,000 ms) and shows 8,000 ms before and after Play. Hypothesis: the real receiver's first statuses report position 0 (not testable without hardware); needs a log |
| 3 | WAV on the Home Mini: one played, one stopped after ~1 s, one skipped | Investigated | WAV/LPCM is DOCUMENTED (Google's list names it, with no limits). So a failure without `MediaError` is OTHER (stops, no skip), and a skip happens only on `MediaError` 102/104 (decoder): the skip followed the rules. "Stopped after ~1 s" fits a receiver `IDLE/ERROR` (OTHER) or a receiver end; which one needs a log, and the files' format lines (`receiverSupport=`, bits, rate). Not D4 (D4 waits 30 s). No rule changed |
| 4 | Receiver shows «Default Media Receiver», title only; Now Playing loses artist/album/cover in Cast | Investigated; fix needs approval | **Confirmed in code:** queue items carry only the tag title and the cached cover (`queueItem`, `NezhPlayer.kt`); artist and album come from ExoPlayer reading the file's tags when it plays locally. In remote mode the model never prepares the file, so neither the `Load` (`RemoteMeta`) nor Now Playing has them. No image is sent (`RemoteMeta` has no image; the server serves only audio tokens). «Default Media Receiver» is Google's generic receiver app (`DEFAULT_MEDIA_RECEIVER_APPLICATION_ID`); showing Nezh there needs a receiver app registered in Google's Cast developer console (external service, owner decision) |
| 5 | Volume changes the phone, not the receiver | Investigated; fix needs approval | By design (§4.3, B1): `RemoteSessionPlayer` removes the volume commands and reports a remote device without volume, so Media3 and the system keep the phone's volume |
| 6 | The Cast button pushed the header title off centre | **Fixed** (UI) | The title had `weight(1f)` in a row; now it is centred on the header's whole width with the buttons at both ends. `NowPlayingHeaderButtonTest.theTitleStaysCentredWithOrWithoutTheButton` |
| 7 | Title frozen on the last skipped song | **Fixed** (owner-approved 2026-12-22); automated only | Untagged files (all WAVs: Android reads no WAV tags) have equal `MediaMetadata` in the model (title null, no cover; `equals` ignores the extras holding the file-name title). ExoPlayer then sends no metadata change on the transition, and `RemoteSessionPlayer`'s file-name title is never re-read: the receiver got «Tres», Nezh showed «Dos» |
| 8 | Spontaneous disconnection 22:30–22:35 («Butterfly») | Not reproducible without a log | Nothing to analyse. Needed: a `NezhCast` log running from before the session (session code, HTTP lines, load seq) and, if the phone keeps it, a larger log buffer |

**Changed in this task (UI only):** `ui/NowPlaying.kt` (header), `ui/PlayerScreen.kt` (`CastReceiverNotice`; the line removed from the library's messages), `MainActivity.kt` (one call), the `cast_receiver_may_play_on` text in English and Spanish. Tests: `CastReceiverNoticeUiTest` (rewritten: once per end, not repeated by other changes, not in the library's messages), `NowPlayingHeaderButtonTest` (+1), `CastRemoteModeTest` (+4; `f7` and `f2b` `@Ignore`d with their reason until their fixes are approved).

**Results:** JVM 744/0. API 29 and 23: findings 2/2 (+2 ignored), UI 5/5. API 37: `playback.cast` 92/94 before the two were ignored (the two failures are `f7` and `f2b`, the findings themselves). `lintVitalRelease` OK; `lintDebug` its 12 known errors. Release: no Cast SDK, `castgateway` or `mediarouter`.

**Proposals awaiting approval** (Cast Core / shared contracts): 2B freeze the position and show paused while suspended; 2A tell the snackbar also when the window ends a session that was playing (with wording that does not claim the receiver plays on, or the same); 7 re-read the shown metadata on every transition in `RemoteSessionPlayer`; 4 put the index's artist and album in queue items (changes local metadata too) and serve the cached cover with a second token per load; 5 remote volume (device-volume commands to the receiver, as a Cast sender does); the receiver identity needs an external registration.

**Fixes of findings 7 and 2B (owner-approved 2026-12-22; not validated physically):**
- **7, `RemoteSessionPlayer.Filtered`:** on each transition the listener recomputes the shown metadata (model metadata plus the file-name title) from the model's current entry and, when it differs from what that listener was last told, reports `onMediaMetadataChanged` and `EVENT_MEDIA_METADATA_CHANGED`. Nothing is kept per entry, so a late callback of an earlier load cannot bring its title back. D5 rules unchanged.
- **2B, `CastModeController`:** the position is captured when the session is suspended and shown frozen while SUSPENDED (no extrapolation from the last PLAYING status); the shown `playWhenReady` is false while SUSPENDED (Now Playing shows paused). The logical intent is untouched: the resume, the reconnection window and the return to local read it as before. No local playback.
- **Tests:** `f7` (plus late `MediaFailed`/`IDLE ERROR` of the skipped loads, and a normal transition afterwards) and `f2b` (plus paused while suspended, then resume to playing at the receiver's position; this test uses a 30 s reconnection window through a new test variable). API 23, 29 and 37: the four findings tests 3/3 runs each; `playback.cast` 94/94 (API 23: 91 + 3 known skips), FakeCastLink and LoopbackCastLink; `CastGatewayTest` 12/12. JVM 744/0. `lintVitalRelease` OK; `lintDebug` its 12 known errors. Release without Cast. Evidence: `app/build/fix/`.
- **Pending physical:** the frozen, paused display while a receiver is unplugged; the title after consecutive incompatible WAVs on `traidor`.

## Pending Stage 7 points 2A, 2C, 4, 5, 8 — investigation (2026-12-22)

Investigation only: no production change. Evidence: code; the S7 hardware logs of 2026-12-20 (`app/build/s7/hardware/`, `cine` = Chromecast HD, `traidor` = Google Nest Mini); diagnostic tests `CastRemoteModeTest.d2c_…` and `d2a_…` (record current behaviour; pass) in `app/build/diag/`, `diag37/`.

### The four ways a cast session leaves remote mode

| Case | What the SDK does | Nezh's path (`CastModeController`) | Local | Told to the user |
|---|---|---|---|---|
| Voluntary («Stop casting») | `StopMedia`, then Nezh's `EndSession` | `stopCasting` → STOPPING_REMOTE → `returnLocal(VOLUNTARY)` | Paused, at the confirmed position (D2) | Nothing (the user acted) |
| Involuntary end (phone Wi-Fi lost: S7.3, code 2155; receiver app closed; another sender) | `onSessionEnded(code)` | `onSessionEnded` → `returnLocal(INVOLUNTARY)`; from REMOTE_PLAYING also P-D8-2 | Paused | Snackbar (P-D8-2) only if the receiver was playing |
| Receiver suspension (receiver unplugged; its network gone) | `onSessionSuspended(reason)`; the SDK may later resume or end it | SUSPENDED (2B: frozen, paused) → after `RECONNECT_WINDOW_MS` (20 s) `EndSession` + `returnLocal(INVOLUNTARY)`; a resume within the window goes back to the receiver's state | Paused | Nothing |
| A resume failed | `onSessionResumeFailed` | Treated as an end (gateway) | Paused | As an involuntary end |

### 2A — receiver gone (suspension)

- **Diagnosis:** the behaviour follows the design: no notice on the window path, and the P-D8-2 text ("may keep playing") would be wrong for an unplugged receiver.
- **New finding (`d2a`, API 23/29/37, 6/6):** if the SDK resumes that session after the window (the receiver came back), the controller ignores `SessionResumed` (it adopts one only while SUSPENDED) and nothing ends that SDK session: Nezh stays local while the gateway keeps a live session (`liveGen`), and the Cast button follows the SDK (RECONNECTING/CONNECTED). This can explain the reported "reconnecting until the Home Mini came back"; whether the SDK resumes or ends a suspended session after `endCurrentSession` needs a hardware log.
- **Proposal (not implemented):**
  - (a) the gateway ends a resumed session the controller does not adopt (needs `hub.deliver` to say "not adopted"; a contract change);
  - (b) a notice when the window ends a session that was playing: «Se perdió la conexión con el dispositivo Cast.» / "The connection to the Cast device was lost." (no claim about the receiver playing on), shown when local is back.
- **Recommendation:** (a) after a hardware log of a power-cut receiver; (b) owner's choice of wording, low risk.

### 2C — 0:00 after reconnecting

- **Physical evidence (S7 logs, `cine`, 9 loads with `startMs` > 0):** the receiver always reports LOADING pos=0 and BUFFERING pos=0 first, then PAUSED at the requested position 0.6–1.3 s later. Sent: `Load startMs=X`; reported: 0, 0, X; shown: each as it comes.
- **`traidor` (S7 logs):** after a load it sends LOADING at 0 and then one PLAYING or PAUSED, and **no status while playing** (15 s and more). No load with `startMs` > 0 was ever logged on it.
- **Reproduced in Nezh (`d2c`, API 23/29/37):** with those statuses Nezh shows 0 until the status carrying X; and if a receiver sends one PLAYING at 0, Nezh counts up from 0 with nothing to correct it.
- **Hypothesis for the report:** on the Nest Mini the one status after a load from X carried 0 (or the user pressed Play before PAUSED at X). Not proven.
- **Needed:** one hardware log on `traidor` of a load with `startMs` > 0 (the gateway already logs every status with its raw position).
- **Proposal (not implemented):** in `CastModeController.onStatus`, a status of the current load reporting position 0 before the load has reported its start position keeps the load's start position (`loadStartMs`). Risk: a receiver that truly starts at 0 after a seek request.
- **Recommendation:** wait for the `traidor` log.

### 4 — metadata and cover on the receiver

| Field | Sent today | Why | Without re-reading the file or new architecture |
|---|---|---|---|
| Title | Yes (tag title, else file-name title) | Queue item carries it | — |
| Artist | No (null) | Queue items carry no artist; ExoPlayer adds it only when it reads the file locally | Yes: from the library index (`Track.artist`/`performer`) |
| Album | No (null) | Same | Yes: `Track.album` |
| Cover | No | `RemoteMeta` has no image; the server serves audio tokens only | Only by serving the cached cover (`filesDir/artwork`, ≤ 512 px JPEG) over the same server, with a second token per load |

- **Receiver side:** the Default Media Receiver takes a music-track metadata (title, artist, album title, album artist, images as HTTP URLs) and shows what its device can (a speaker shows nothing; Google Home and other phones' media controls show it). Its name, «Default Media Receiver», belongs to Google's generic receiver; showing Nezh needs a registered receiver app (Google's Cast developer console; an external service; not proposed).
- **Alternatives for artist and album:**
  - (A) put the index's artist and album in the queue items (`queueItem`/`Track.toMediaItem`, `NezhPlayer.kt`): fixes the receiver and Now Playing in remote mode at once, but local playback would then show the index's values instead of ExoPlayer's (MediaItem metadata wins), which changes local behaviour and restored sessions;
  - (B) remote only: the host supplies artist/album for the entry when the controller builds `RemoteMeta` (a `CastHost` addition; `PlaybackService` looks the track up in the library): local unchanged, but a contract and service change.
- **Cover:** `CastDelivery.prepare` registers the cover file as a second `ServedMedia` (`image/jpeg`) and `RemoteMeta` carries its URL; same server, same revocation per load, no new service. The Debug network rules do not apply (the receiver fetches it).
- **Recommendation:** (B) for artist/album and the cover in one approved stage, if the owner wants it now; nothing is blocked by hardware except seeing the result.

### 5 — remote volume

- **Today:** Nezh has no volume control of its own; the system volume keys and panel act on the active media session. In remote mode `RemoteSessionPlayer` reports `DeviceInfo(PLAYBACK_TYPE_REMOTE)` without a volume range and removes every volume command (design §4.3, B1), and the Cast SDK's own media session is off (`NezhCastRequirements`), so nothing routes the keys to the receiver: the phone's volume changes.
- **SDK:** `CastSession.setVolume(double 0..1)`, `getVolume()`, `isMute()`/`setMute()`; changes arrive in `Cast.Listener.onVolumeChanged()`. Some receivers report a fixed volume.
- **Feasible without touching local volume:** yes; the remote player exists only in remote mode, and on return the session's player is the local one again.
- **Changes:** `RemoteCommand.SetVolume`, a `RemoteEvent` for the receiver's volume, `CastSdk`/gateway calls and listener, controller state, `RemoteSessionPlayer` with a `DeviceInfo` volume range, device-volume commands and their events; a design change of §4.3. No UI is needed (system keys/panel); Now Playing could later show the level.
- **Tests:** FakeCastLink command/event, controller and session-player tests; hardware for the keys on Android 13–15 (system behaviour for remote sessions varies by version).
- **Recommendation:** a separate approved stage; validate on the Moto with `cine` and `traidor`.

### 8 — spontaneous disconnection

- **Paths that end or leave remote mode without the user:** SDK `onSessionEnded` (any code), `onSessionResumeFailed`, suspension plus the 20 s window, a transfer failure on the first load (ends casting), no playback service for an event (the gateway ends the session), the service destroyed, the queue emptied (R2). A receiver stopped by another sender or a voice command does not end the session (IDLE INTERRUPTED/CANCELED: Nezh stays connected and stopped).
- **Already logged (`NezhCast`, no personal data):** session callbacks with the SDK's codes (`session SessionView(phase=…, code=…)`), suspension reasons, every receiver status with raw and derived values, load results, media errors, commands sent and dropped, HTTP lines, the controller's decisions (`session ended code=… (involuntary)`, `reconnection window elapsed`, `back to local …`).
- **Missing:**
  - (1) the log itself: the phone's buffers keep under an hour (2026-12-21 lost);
  - (2) the receiver application's own end (`Cast.Listener.onApplicationDisconnected(code)`, `onApplicationStatusChanged`), which tells "the receiver app closed" from "the network dropped";
  - (3) one line when Nezh's view and the SDK's disagree (e.g. a resume ignored, see 2A);
  - (4) the phone's network loss as seen by the app, only if (1)–(3) are not enough (it would need a network callback: not proposed now).
- **Minimal scheme (proposal):**
  - (a) a Debug-only file copy of the `NezhCast` lines in the app's private storage, a fixed small size (e.g. two 256 KiB files, rotated), written only when a line is logged (no timer), pulled with adb when needed;
  - (b) log (2);
  - (c) log (3).
  - Same privacy rules as `GatewayLog` (no names, URLs, tokens, addresses or titles).
- **Recommendation:** (a)–(c) before the next hardware session, if approved; otherwise record `adb logcat` from the PC for the whole session.

## Point 8 — persistent Debug diagnostics (implemented 2026-12-22)

Owner-authorized observability only: no session behaviour, transition, contract or window changed. Not validated physically.

**What was added:**
- **`CastLog` (main, `playback/cast`):** the one way Nezh Cast's lines are written. Each goes to Logcat exactly as before (same tag, same priority). A Debug build may set `CastLog.copy`; Release never does, so it writes nothing more. The core's `Log` calls (`CastModeController`, `CastDelivery` and its server lines, `RemoteSessionPlayer`) and the gateway's (`GatewayCore`, `CastGateway`, `LanAddress`) now go through it.
- **`CastDiagnosticsLog` (Debug, `castgateway`):** the persistent copy, started when the gateway is created (the user's first request for Cast).
  - **Files:** `files/cast-diagnostics/nezhcast-0.log` (current) and `nezhcast-1.log` (previous), 256 KiB each. At the limit the current becomes the previous, the older is dropped: at most 512 KiB.
  - **Writing:** only when a line is logged, on one thread (`NezhCastDiag`, background priority) that ends 1 s after the last line. No timer, worker, service or wake lock. Callers never touch the disk.
  - **Order:** each line gets `#n` under the lock that queues it, so `#n` increases through the two files. `#n` restarts with each process; the line `diagnostics: persistent copy started pid=…` marks a new one. Wall time is in each line, to match a user's report.
  - **Overload:** the queue holds 2,000 lines. If it is full, lines are dropped and the next written line says how many.
  - **Privacy:** the lines already carry no names, titles, URLs, tokens or addresses (`GatewayLog`); `scrub` removes any URL (`content://` included), IPv4 address, `/m/<token>` and `nezh:` content id anyway.
- **Receiver application end:** `Cast.Listener.onApplicationDisconnected(code)` on the attached `CastSession` → `receiver-app-disconnected t= gen= sdk[code=] sessionPhase=`. Logged only; not treated as a network loss.
- **Discrepancies, logged only:**
  - controller: `discrepancy: the SDK resumed session gen=N; not adopted in <state>` and `discrepancy: the SDK started session gen=N; not adopted in <state>`;
  - gateway: `discrepancy t= sdk-suspended|sdk-resumed after EndSession gen=N sent t= (… ms before); sdk gen now=M`.
- **Session lines now carry the gateway's gen:** `session SessionView(phase=…, code=…) gen=N`.

**Line format:** `2026-12-22T10:33:34.292-0600 e=306153 #16 I [NezhPlayback] session ended code=2161 (involuntary)` (wall time, `elapsedRealtime`, sequence, level, thread, message).

**What a sequence now shows (all were already logged except the new lines):**
- session start, suspension (SDK reason and controller position), resume, end (SDK code);
- the receiver application's end;
- every raw and translated status;
- loads (format verdict, `Load`, result);
- transfer failures;
- commands sent and dropped;
- the reconnection window's end and the return to local;
- the discrepancies.

**Extraction (Debug is debuggable; no root; the phone's settings untouched):**

```
adb -s <serial> exec-out run-as com.nezhlabs.nezh.debug ls -l files/cast-diagnostics/
adb -s <serial> exec-out run-as com.nezhlabs.nezh.debug cat files/cast-diagnostics/nezhcast-1.log > nezhcast-1.log
adb -s <serial> exec-out run-as com.nezhlabs.nezh.debug cat files/cast-diagnostics/nezhcast-0.log > nezhcast-0.log
```

Read `nezhcast-1.log` then `nezhcast-0.log` (`-1` exists only after a rotation). On the owner's Moto this needs the owner's permission for that task.

**Tests:**
- **JVM:** 756/0.
  - `CastDiagnosticsLogTest`, 8 tests: format; rotation and bounds; consecutive order after rotation; 8 threads × 200 lines in one order with none lost; the writer thread ends; a full queue is reported; sensitive text removed; ordinary lines unchanged.
  - `GatewayCoreTest` +2: a session resumed after `EndSession` is a discrepancy, and an ordinary suspend/resume/end is not.
  - `GatewayLogTest` +2.
- **Instrumented, API 23, 29 and 37:**
  - `CastRemoteModeTest.point8_aResumeAfterTheWindowIsRecordedAsADiscrepancyInOrder` and `CastDiagnosticsFileTest` 2/2, twice each;
  - `playback.cast` 97/97 (API 23: 94 + 3 known skips);
  - `CastGatewayTest` 12/12;
  - extraction with `run-as` worked on all three; no URL, address, token or content id in the extracted files.
- **Release:** no `CastDiagnosticsLog`, `cast-diagnostics`, `nezhcast-*.log` or `NezhCastDiag` in the APK; no Cast SDK, `castgateway` or `mediarouter`. `lintVitalRelease` OK; `lintDebug` its 12 known errors.

**Pending physical:**
- `onApplicationDisconnected` has not been seen firing; no receiver on emulators.
- The SDK discrepancy lines need the 2A scenario on hardware.
- The file's behaviour over a long session on the Moto.

**Not changed:** 2A behaviour, the 20 s window, transitions, gateway contracts, 2C, metadata, volume, `PlaybackService`, the local player, the Moto's settings.

## Point 4 — remote metadata, alternative B: detailed proposal (2026-12-22; not implemented)

**Goal:** the receiver (and Now Playing in remote mode) gets title, artist, album and the cached cover, without reading the audio file again, without a new server or service, and without changing local playback.

**What already exists:**
- The queue item carries the title and **the cached cover's URI** (`mediaMetadata.artworkUri`, a `file://` URI under `filesDir/artwork/`, ≤ 512 px, from the index). No library lookup is needed for the cover.
- The library state (`MusicLibrary.state`, tracks with `performer`, `album`, `albumOwner`) is in memory; `PlaybackService` already reaches `NezhApplication.library`.
- `CastMediaServer` serves any `ServedMedia` by token; `SafOpenedMedia.open` uses `openAssetFileDescriptor`, which opens `file://` URIs too.

**Minimal change:**

| # | Where | Change | Contract? |
|---|---|---|---|
| 1 | `CastHost` (+ `PlaybackService`) | `fun remoteTags(mediaId: String): RemoteTags?` (artist = `performer`, album, album artist), read from the in-memory library state | Yes: one `CastHost` method; one `PlaybackService` implementation |
| 2 | `RemoteMessages.kt` | `RemoteMeta` gains `albumArtist` and `imageUrl` (nullable) | Yes: `RemoteMeta` |
| 3 | `CastDelivery.prepareNow` | If the entry has an `artworkUri`, register it as a second `ServedMedia` (`anonId = "seq$seq-cover"`, type from its first bytes: JPEG/PNG/WebP) with **its own token** and **its own outcome slot** (never the audio's `outcomes[seq]`, which D4/D5/D8 read); revoked with the audio at the next load (`revokeAll`) | `DeliveryResult.Ready` gains `imageUrl` |
| 4 | `CastModeController.onDelivery` | Builds `RemoteMeta` from the entry's title, `host.remoteTags(entry.mediaId)` and `result.imageUrl` | No transition change |
| 5 | `CastGateway.SdkSession.load` | `KEY_ALBUM_ARTIST`, and `addImage(WebImage(Uri.parse(imageUrl)))` | Debug only |

- **Now Playing in remote mode:** artist and album still come from the session's metadata (`RemoteSessionPlayer` shows the model's). Showing them there too is a separate step: `RemoteSessionPlayer.getMediaMetadata` would add the same `RemoteTags` (Cast Core; the finding 7 path, so its tests apply).
- **Unchanged:** the local player and its metadata (`queueItem`, `TitleFallback`), the HTTP architecture (same server, same token rules, same revocation), the gateway contracts other than `RemoteMeta`.

**Risks:**
- **Diagnostics:** the receiver fetching the cover adds HTTP lines; they must be told apart (`track=seq3-cover`), and the cover's outcome must never count as the audio's (point 3 above).
- **Missing or evicted cover:** the artwork cache evicts covers (100 MB budget): a missing file serves 404 to the image request only; the audio is unaffected. Send no `imageUrl` when the file is absent at load time.
- **Library not loaded or the track gone:** `remoteTags` null → title only, as today; no invented metadata.
- **Privacy:** the cover is served on the LAN under an unguessable token, revoked at the next load, as the audio already is.
- **Receivers:** a speaker shows nothing; whether Google Home and Android media controls show the cover from the Default Media Receiver is to be seen on hardware.

**Tests:**
- **JVM:** `RemoteTags` from a track (performer and album rules); `RemoteMeta` built with and without tags and cover.
- **Instrumented:**
  - `CastRemoteModeTest` (FakeCastLink): the `Load` carries artist, album and an image URL; none when the entry has no cover; the cover's HTTP outcome never changes the audio's (D4/D5 tests unchanged);
  - real `CastDelivery` over loopback (`rawGet`, as T2): the cover URL serves the cached bytes with an image type, and is revoked at the next load;
  - `GatewayCoreTest`: the meta reaches the SDK call.
- **Hardware:** `cine` (TV shows art), `traidor`, the Google Home app and another phone's media controls.

**Alternatives:**
- **A:** put artist and album into the queue items themselves. One change, also fixes Now Playing in remote mode, but local playback then shows the index's values instead of ExoPlayer's (MediaItem metadata wins), and restored sessions change. Not recommended.
- **B without the cover:** steps 1, 2 and 4 only; no server change.
- **Cover from the embedded picture:** rejected: it reads the audio file again.

**Recommendation:** B in one approved stage (tags first, cover in the same stage, behind the separate outcome slot), Debug only like the rest of Cast.

## Point 8 logger audit and session-generation coverage (2026-12-22)

Work without hardware. Changes only inside the Debug diagnostics (`CastDiagnosticsLog`) and in tests; no playback, session or connection behaviour changed.

**Logger audit:**

| # | Scenario | Finding | Now |
|---|---|---|---|
| 1 | Process killed with lines queued | Queued lines are in memory only: lost (the writer drains the queue within milliseconds) | Documented limit; no synchronous write (it would put disk work on the callers) |
| 2 | App closed right after an event | Same as 1 only if the process dies; otherwise the writer finishes | — |
| 3 | Rotation or write interrupted | **Defect:** a write cut by a killed process left a line without its end, and the next process's first line was glued to it | Fixed: each instance ends such a line (` [cut]`) before writing. An interrupted rotation (after the delete or after the rename) leaves one complete part and goes on (tested) |
| 4 | Process restart | Earlier lines kept (append) | Tested |
| 5 | Reconstructing the order | `#n` restarts per process; a process's start line could rotate away | Fixed: every line carries `p=<pid>`; file order is chronological; `#n` shows gaps; the gateway's `gen` restarts with the process too, so `p=` also separates gens |
| 6 | Full queue | **Defect:** the note went on the next line written, which was older than the dropped ones, and said "earlier" | Fixed: dropped lines skip their numbers and the next line queued says `dropped #a-#b` |
| 7 | Main thread | `append` never waits on the disk; a full queue rejects at once (tested: 100 lines with a stalled writer in < 500 ms) | — |
| 8 | Sensitive data | **Gaps:** IPv6, storage paths and SAF document ids were not removed | Fixed: also IPv6 (full and compressed, with zone), `/storage`, `/sdcard`, `/mnt`, `/data` paths and `primary:` / volume document ids. Ordinary diagnostic lines unchanged (tested) |
| 9 | Extraction of a partly written file | `cat` copies it as it is; the reader keeps the partial last line | Tested |
| — | A very long message | **Defect:** one line could exceed a part | Fixed: messages cut at 2,000 characters |
| — | A non-IO failure while writing | **Defect:** only `IOException` was caught | Fixed: any exception is caught and reported to Logcat (tag `NezhCastDiag`) |

**New tests:**
- **JVM**, `CastDiagnosticsLogTest` (+8):
  - a cut line;
  - a new process;
  - rotation interrupted after the delete, and after the rename;
  - a long message;
  - a partly written file;
  - a stalled writer;
  - IPv6, paths and document ids;
  - full-queue naming rewritten.
- **JVM**, `GatewayCoreTest` (+1): a session alive after `EndSession` still reports under its gen until the SDK ends it; then nothing is delivered.
- **Instrumented**, `CastRemoteModeTest` (+4, current guarantees):
  - events of the previous session (end, suspension, error status) change nothing in a new one;
  - a suspension of the earlier generation arriving after the resume is dropped;
  - a session the SDK starts without a request is not adopted, and is recorded as a discrepancy;
  - a resume of an older generation is refused and the reconnection window still applies.

**Results:**
- **JVM:** 765/0.
- **API 37, 29 and 23:**
  - the four generation tests and the two point 8 tests pass;
  - `gen_eventsOfThePreviousSessionChangeNothingInTheNewOne` failed first through a test error (it answered the previous session's `Load`); fixed, then 3/3 on each API;
  - `playback.cast` otherwise passes, with API 23's 3 known skips;
  - `CastGatewayTest` 12/12.
- **Extraction** with `run-as` worked on all three.
- **Lint and Release:** `lintVitalRelease` OK; `lintDebug` its 12 known errors. Release without the persistent copy or Cast.

**Guarantees still missing (not changed, recorded):**
- **2A:** a session the SDK resumes after Nezh ended it stays alive at the SDK while Nezh is local.
- **No end for unadopted sessions:** a session the SDK starts without a request is not ended by Nezh either.
- **The SDK's own ordering of callbacks** (for example a status after `onSessionEnded`) is only modelled, not measured on hardware.

## Point 4 — remote metadata: pre-implementation audit (2026-12-22; nothing implemented)

Checked in the code (and, for `file://` delivery, in tests that already run on API 23/29/37). Supersedes the details of the proposal above where they differ.

**Current flow:**
- **Library → queue:**
  - `Track` (`LibraryModel.kt`) has `tagTitle`, `fileTitle`, `title`, `artist`, `albumArtist`, `album`, `performer` (artist, else album artist), `albumOwner`, and `artworkUri`.
  - `artworkUri` is `Uri.fromFile(filesDir/artwork/<hash>.jpg|png)`, built in `MusicLibrary` from the row's `artworkFile`. `ArtworkEncoder` makes it at most 512 px: JPEG 85 when opaque, PNG otherwise.
  - `Track.toMediaItem()` → `queueItem(id, uri, tagTitle, fileTitle, artworkUri)` (`NezhPlayer.kt`). The queue item carries the media id (= track id), the document URI (request metadata), the tag title (or none), the cached cover URI and the file-name title in the extras. **No artist or album.**
  - Restored items (`PlaybackSessionStore`, `queueItem(trackId, uri, info?.title, fileTitle, artwork)`) have the same shape.
- **Title:** the tag title; otherwise `displayTitle()` (the file-name title, from the extras).
- **Remote metadata today:**
  - `CastModeController.onDelivery` builds `RemoteMeta(entry.displayTitle(), entry.mediaMetadata.artist, entry.mediaMetadata.albumTitle)`. The last two are always null, because the item has none and ExoPlayer adds them only when it reads the file locally.
  - `GatewayCore` passes `Load.meta` through unchanged.
  - `CastGateway.SdkSession.load` sets `MEDIA_TYPE_MUSIC_TRACK` with `KEY_TITLE` (`KEY_ARTIST` and `KEY_ALBUM_TITLE` only when non-null), and no image.
  - **The receiver gets the title only.**
- **Library lookup:** `MusicLibrary.state` (a StateFlow, safe to read from any thread); `LibraryState.tracksById` (lazy map, built once per library version); `LibraryState.loaded` false until the folders are read.

**Cover delivery, checked:**
- `CastMediaServer` serves any registered `ServedMedia` under `/m/<128-bit token>`: GET and HEAD, one range, `Connection: close`, `Cache-Control: no-store`, bound to the Wi-Fi address. Its log line names the item by `anonId` only.
- It opens through `ServedMedia.open`. `CastDelivery` uses `SafOpenedMedia.open` → `ContentResolver.openAssetFileDescriptor(uri, "r")`, which accepts `content://` and `file://`. **Evidence:** the loopback and T1 tests serve `file://` items from the app's own `cacheDir` through the real `CastDelivery`, passing on API 23/29/37. The cover cache is the app's own `filesDir`: same case. Other apps' `file://` paths are not concerned (covers are always in Nezh's own storage).
- **Missing file:** `FileNotFoundException` on open → 404 for that request (`track=<anonId> file gone`); other requests unaffected. Covers can be evicted (100 MB budget) while the track still names them.
- **Protection:** an unguessable token per registered item; `revokeAll()` at every `prepareNow` (each load), and everything goes at `stopAll()`. A second registration per load gets its own token and is revoked with the audio's.
- **Outcomes:** `ServedMedia.onOutcome` is per item. The audio's writes `outcomes[seq]`, which D4/D5/D8 read through `httpOutcome(seq)`; a cover must not write there.

**Feasibility of B:** feasible without changing the server, the local player or the queue items.

**Real risks found in the code:**
- **Mismatched metadata (existing):** `onDelivery` takes `model.currentMediaItem`, not the entry that was prepared. If the current entry changes between `prepare` and the result (before the posted reconcile runs), the `Load` carries one entry's audio and content id with another's title; the reconcile then loads again. With tags and a cover the mismatch would be more visible. **Fix in B:** build the meta from the prepared entry (`loadEntryId` → `model.indexOfEntry`, or the entry carried by the delivery).
- **The cover's outcome** must not count as the audio's (above).
- **Evicted covers:** 404 for the image.
- **Logs:** `GatewayLogTest` already checks that titles, artists and albums never reach the log; the cover's URL must not either (the `Load` description logs no URL).

**Hypothetical (to be seen on hardware):**
- whether the Default Media Receiver on `cine` fetches and shows the image;
- whether Google Home or another phone's controls show it;
- `traidor` has no screen.

**Edge cases (intended behaviour):**

| Case | Behaviour |
|---|---|
| No artist / album | Keys omitted; title as today |
| No cover / evicted | No image URL when the file is absent at prepare; evicted later: 404 for the image only |
| Library not loaded | No tags (title only); never invented |
| Fast track changes | Stale delivery results are dropped (`isCurrentLoad`); each prepare revokes the previous tokens |
| Skipped incompatible track | Its tokens are revoked by the next load; its meta is never reused |
| Disconnection during the cover | `stopAll` closes the server; audio handling as today (D8) |
| Receiver cannot fetch the image | Nothing reported (the receiver sends no error for images); audio unaffected |

**Contracts and files:**
- **Change:**
  - `CastHost` + `PlaybackService.CastSeams`: `remoteTags(mediaId): RemoteTags?`.
  - `RemoteMessages.kt`: `RemoteMeta(title, artist, album, albumArtist, imageUrl)`; test callers updated.
  - `CastDelivery.kt`: `DeliveryResult.Ready.imageUrl`, plus the cover registration in `prepareNow` (entry's `artworkUri`; type from the file name; `anonId = "seq<n>-cover"`; no outcome slot).
  - `CastModeController.onDelivery`: the meta from the prepared entry.
  - `CastGateway.SdkSession.load` (Debug): `KEY_ALBUM_ARTIST`, `addImage(WebImage)`.
  - `CastFakes.FakeDelivery`: an optional image URL.
- **No change:** `CastMediaServer`, `SafMedia`, `NezhPlayer.queueItem`, `RemoteSessionPlayer`, `GatewayCore`, the local player, Release.

**Tests to call the automated part done:**
- **JVM:**
  - `RemoteTags` from a `Track` (performer, album, album owner);
  - the cover's type from its name;
  - the Load's description never shows a URL or tag value.
- **FakeCastLink:**
  - the `Load` carries tags and an image URL; none without a cover or before the library loads;
  - after a queue change between prepare and result, the meta matches the prepared entry;
  - fast changes and skips never send another entry's meta;
  - D4/D5 results unchanged.
- **Real delivery over loopback (`rawGet`):**
  - the image URL serves the cached bytes as `image/jpeg` / `image/png`;
  - it is revoked at the next load (404);
  - an evicted file gives 404 while the audio of the same load is served;
  - `httpOutcome(seq)` stays the audio's after image requests.
- **Gateway:** the meta reaches the SDK call (`GatewayCoreTest`, existing pattern).

**Pending physical:** `cine` shows title, artist, album and cover; `traidor` (no screen) plays as before; Google Home and Android media controls; the HTTP lines of the image request; no change to D4/D5 on either receiver.

**B without the cover:**
- `CastHost`, `RemoteMeta` (without `imageUrl`), the controller and the gateway only;
- no `CastDelivery` change, no new HTTP traffic;
- half the tests.
- A fallback if serving images proves harder than this audit shows; the audit found nothing that requires it.

## Point 4 — remote metadata implemented (alternative B with the cover; 2026-12-22)

Owner-authorized: proposal B in full, and the fix of the metadata mismatch found by the audit. Automated only; **no physical validation**.

**What each `Load` now carries, all of the load's own entry:** title (tag title, else the file-name title, as before), artist (the index's performer), album, album artist (as tagged), and the cached cover's URL. Missing values are omitted; nothing is invented.

**Changes:**
- `playback/cast/RemoteTags.kt` (new):
  - `RemoteTags(artist, album, albumArtist)`;
  - `remoteTagsOf(Track)`: artist = `performer`, album artist as tagged;
  - `remoteTagsFor(LibraryState, mediaId)`: null while `!loaded` or without the track; uses `tracksById`;
  - `remoteMeta(title, tags, imageUrl)`.
- `CastHost.remoteTags(mediaId)`, implemented in `PlaybackService.CastSeams` from `NezhApplication.library.state.value` (in memory, read-only).
- `RemoteMeta` gains `albumArtist` and `imageUrl` (defaults null: existing callers unchanged).
- `DeliveryResult.Ready` gains `imageUrl` (default null).
- `CastDelivery.prepareNow`:
  - `offerCover` registers the entry's `artworkUri` as a second `ServedMedia` (`anonId = seq<n>-cover`), with its own token and **no outcome callback**, so `httpOutcome(seq)` stays the audio's;
  - only a `file://` whose canonical parent is the app's own `files/artwork` and that exists now, typed by `coverMimeType` (`.jpg`/`.jpeg` → `image/jpeg`, `.png` → `image/png`, anything else not offered);
  - revoked with the audio at the next load (`revokeAll`), and closed by `stopAll`;
  - any failure: no image, the audio as before.
- `CastModeController.onDelivery`:
  - **identity fix:** the meta is built from the entry the load prepared (`preparedEntry()`: `loadEntryId` → `indexOfEntry`), no longer from `model.currentMediaItem`; the result is still accepted only if `isCurrentLoad(gen, seq)` and `REMOTE_LOADING`;
  - if the prepared entry left the queue, nothing is sent (logged); the reconcile loads the new current entry;
  - D4 and D5 untouched.
- `CastGateway` (Debug): `musicTrackMetadata(meta)` sets title, artist, album, album artist and `addImage(WebImage)`, each only when present.
- **Not changed:** `CastMediaServer`, `SafMedia`, `queueItem` and the queue, `RemoteSessionPlayer`, `GatewayCore`, the local player, D4/D5/D8 rules, Release.

**Tests:**
- **JVM** (770/0):
  - `RemoteMetadataTest`: tag rules; not loaded or missing track; the meta composition; MIME by name;
  - `GatewayCoreTest`: the meta reaches the SDK call unchanged;
  - `GatewayLogTest`: no title, artist, album, album artist or cover URL in any line.
- **`CastRemoteMetadataTest`**, instrumented, 7 tests.
  - With FakeCastLink and FakeDelivery:
    - own title and cover, no invented tags;
    - no cover, no image;
    - the current entry changes between prepare and result: the load still carries its own entry, then the reconcile loads the new one with its own meta;
    - the entry left the queue: nothing sent for it;
    - fast changes send only the last entry's meta;
    - skipped incompatible entries never lend theirs.
  - With the real `CastDelivery` over loopback and a raw socket client:
    - the cover's own token serves the exact bytes as `image/jpeg`;
    - it does not touch the audio's outcome;
    - it is revoked at the next load (404);
    - a PNG is typed `image/png`;
    - an evicted cover gives 404 while that load's audio is served;
    - a missing cover gives no image;
    - a cover outside the cache is never offered.
- **`CastMusicMetadataTest`**, instrumented, 2 tests: the real SDK metadata gets every field and the image; a bare meta gets neither.
- **Not automated:** a `Load` with artist and album taken from the app's real library index end to end. The tests' tracks are not in the app's index; the lookup and the composition are covered on the JVM.

**Results by API:**
- **The two new classes:**
  - API 23: 9/9 ×4;
  - API 29: 9/9 ×4 after the test fix;
  - API 37: 9/9 ×4 after the first instrumentation following boot.
- **`playback.cast`:**
  - API 23: 108 with the 3 known skips;
  - API 37: 108/108 twice;
  - API 29: 107/108 once, `LoopbackReceiverTest.stoppingTheServerMidTransferEndsTheTransferItsThreadsAndItsPort` ("server threads left"), which then failed 1/3 run alone, with no cover involved.
- **`CastGatewayTest`:** 12/12 on all three.
- **Lint and Release:** `lintVitalRelease` OK; `lintDebug` its 12 known errors and 51 warnings (a `UseKtx` warning added by this change was fixed). Release: no Cast SDK, `castgateway`, `mediarouter`, `WebImage`, diagnostics or Cast network config.

**Failures kept apart:**
- **Test errors fixed:**
  - `aCurrentEntryChangeBetweenPrepareAndResultNeverMixesTheMeta` read the latest `Load` instead of the first;
  - a manual `stop()` of the controller was removed before the first run.
- **Environment:** on API 37 the first instrumentation after boot twice ended in an ANR at process start ("failed to complete startup", CPU pressure 84–94%), before any test ran. On API 29 one run's first service start waited over 10 s for its player thread, before any cast session (the new code runs only in `onDelivery`). Both passed when repeated.
- **Existing intermittent, newly observed:** `LoopbackReceiverTest.stoppingTheServerMidTransferEndsTheTransferItsThreadsAndItsPort` on API 29. Evidence: `app/build/meta2/`, `meta3/`.

**Pending physical:** HB-META in `hardware-battery.md`.

## 2A — sessions Nezh abandoned: fix implemented (2026-12-22; automated only)

**Confirmed cause (code):**
- `CastGateway.onSessionResumed` always attached the session (callbacks, screen state «Connected»).
- `GatewayCore.onSessionResumed` always adopted it as the live session (a new gen) and delivered `SessionResumed`.
- Nothing remembered that Nezh had ended it. After the reconnection window the controller is LOCAL and ignores the resume, so the SDK session stayed alive, unowned.
- In the same way, `onSessionEnded` and `onSessionSuspended` did not check which session they came from, so an old session's late callback could clear a new live session.
- The responsible callback is `SessionManagerListener.onSessionResumed` (the SDK's resume of a suspended session), with `onSessionSuspended`/`onSessionEnded` as the out-of-order risk.

**Policy (gateway only; controller, the 20 s window and local playback unchanged):**
- **Abandoned:** when the gateway executes Nezh's `EndSession`, the live SDK session's identity (the `CastSession` object) is recorded as abandoned (weak identity set, as the D7 cancelled set).
- **Not adopted:** a resume of an abandoned session is not adopted (no gen, nothing delivered, not attached). It is ended only if the SDK still holds it as its current session (`CastSdk.endIfCurrent`: `sessionManager.currentCastSession === s`), so a newer session is never ended.
- **Stale callbacks:** suspension, ending, end and resume-failed callbacks of an abandoned session that is not the live one are ignored by the core and do not change the screen state or the attached session.
- **A new session:** a session that starts is never treated as abandoned.
- **No loop:** ending an abandoned resume produces only its own (stale) callbacks.
- **Diagnostics:** the line `abandoned session resumed by the SDK: not adopted; ended | not current, left alone`, besides the point 8 discrepancy lines.

**Files:**
- `GatewayCore.kt`: `liveAttempt`, `abandoned`, `isStale`, `onSessionResumed` returns whether it adopted, identity on suspended/ended, `CastSdk.endIfCurrent`.
- `CastGateway.kt`: the listener's guards; `SdkSession.endIfCurrent`.
- SDK fakes in the tests.

**Tests:**
- **JVM** (`GatewayCoreTest`, +5):
  - a late resume of an abandoned session is not adopted and is ended;
  - with a new live session, the old one's late resume, suspension and end change nothing, and the new one is never ended and still gets its commands; a stale-gen command reaches nobody;
  - repeated late resumes are ended each time, never adopted;
  - a live session's own duplicate suspend/resume behaves as before;
  - a session stopped while connecting stays cancelled (D7), not abandoned.
- **Instrumented:** at the controller level (FakeCastLink, no gateway), `d2a_…`, `point8_…` and the `gen_…` tests keep passing: local stays paused, a new session is not modified.
- **Results:** JVM 779/0; `playback.cast` and `CastGatewayTest` pass on API 23, 29 and 37 (see the volume section for the runs).
- **Not possible on emulators:** the real SDK's resume after a power cut (no receiver). Whether the SDK resumes or ends a suspended session after `endCurrentSession` stays a hardware question (HB-F2).

## Remote volume implemented (2026-12-22; automated only)

Owner-authorized; supersedes the volume line of `stage6r-b1-design.md` §4.3 (B1 had no remote volume).

**How it works:**
- **The receiver's own volume is the one source of truth:** the gateway reports it (`VolumeChanged(gen, RemoteVolume(level 0.0–1.0, muted, steps, fixed))`) when a session starts or resumes and on every `Cast.Listener.onVolumeChanged` (any controller); the controller keeps the last report of the current session and drops other gens'.
- **In remote mode only**, `RemoteSessionPlayer` publishes it as Media3's device volume:
  - `DeviceInfo(PLAYBACK_TYPE_REMOTE, 0..steps)`;
  - `getDeviceVolume`/`isDeviceMuted`;
  - the device-volume commands, only for an adjustable receiver.
  - Media3's session then exposes a remote volume to Android, so **the system's volume keys and volume panel change the receiver**, not the phone.
- **Setting it:** `setDeviceVolume` (clamped to `0..steps`), `increase`/`decrease` (one step from the receiver's reported value) and `setDeviceMuted` send `SetVolume`/`SetMuted` to the gateway, which calls `CastSession.setVolume(double)`/`setMute(boolean)` (exceptions caught and logged). The shown value changes when the receiver reports it back.
- **Range:** Cast's level is 0.0–1.0; steps come from the selected Cast route (`MediaRouter` route matching Cast's selector, `volumeMax`; 20 when unknown). A route with `PLAYBACK_VOLUME_FIXED` makes the receiver not adjustable: no volume commands, no `SetVolume`.
- **Not sent:** while suspended, after the end, before the receiver reported its volume, or for a fixed receiver.
- **Local and remote apart:**
  - in local mode the session's player is the local one, unchanged (the phone's volume);
  - in remote mode the idle model's own device-volume events are filtered out, so the phone's volume is never shown as the receiver's;
  - back to local, the device is the phone again.
- **UI:** no screen changed. The existing volume controls are the system's (keys and panel). An optional receiver-volume slider in Now Playing's Cast sheet is a possible later step (not done: no visual change was authorized without a proposal).

**SDK API used (22.3.1, checked in the jar):** `CastSession.getVolume(): Double`, `setVolume(Double)` (IOException), `isMute()`, `setMute(Boolean)` (IOException, IllegalStateException), `Cast.Listener.onVolumeChanged()`; `MediaRouter.RouteInfo.volumeMax`, `volumeHandling`, `matchesSelector`.

**Files:**
- `RemoteMessages.kt`: `SetVolume`, `SetMuted`, `RemoteVolume`, `VolumeChanged`.
- `CastModeController.kt`: `receiverVolume`, `setVolume`, `setMuted`.
- `RemoteSessionPlayer.kt`: device volume, its commands and events; the model's device-volume events filtered.
- `GatewayCore.kt`: execute and `onVolume`.
- `GatewayLog.kt`: `SetVolume`/`SetMuted` lines and the `volume …` line.
- `CastGateway.kt`: `reportVolume`, `onVolumeChanged`, `SdkSession.setVolume/setMuted`.
- `LoopbackCastLink` applies volume and mute to its player and reports them, as a receiver does.

**Tests:**
- **JVM** (+4): commands reach the live session only; reports are delivered under the live gen; an abandoned or ended session's report is not; fixed or no-steps is not adjustable; log lines.
- **`CastRemoteVolumeTest`** (instrumented, 6, through a MediaController as the system sees it):
  - remote-only device volume and back to the phone's;
  - set within the range, both ends, one step up and down, mute and unmute;
  - another controller's change shown;
  - a fixed receiver offers nothing;
  - nothing sent while suspended or after the end;
  - other gens' reports dropped.
- **Results:**
  - **`CastRemoteVolumeTest`:** 6/6 ×3 on API 23, 29 and 37.
  - **`CastGatewayTest`:** 12/12; other gateway tests 5/5.
  - **`playback.cast`:** passed apart from the first version of `CastRemoteVolumeTest`. That version asserted out-of-range values reach the player, but a MediaController drops them itself; its failure then left the service bound for the two next tests. It was fixed to the range's ends.
  - **Known intermittents:** API 29 once again showed `LoopbackReceiverTest.stoppingTheServerMidTransferEndsTheTransferItsThreadsAndItsPort`; API 23 had its 3 known skips.
  - **JVM:** 779/0.
  - **Lint and Release:** `lintVitalRelease` OK; `lintDebug` its 12 known errors and 51 warnings (two `RestrictedApi` errors this change introduced were fixed with the public `matchesSelector`). Release without Cast.
- **Evidence:** `app/build/vol/`, `vol2/`.

**Pending physical:** HB-VOL in `hardware-battery.md`.

## Pre-hardware pass: 2C early zero and the D8 address change (2026-12-22; automated only)

**2C — what the evidence allowed to fix:**
- **Hardware evidence (S7 logs, `cine`, all 34 loads from X > 0, all paused):** the receiver reports LOADING at 0 and BUFFERING at 0, then PAUSED at X. After Play on a paused load it reports PLAYING at the right position.
- **Consequences in Nezh:**
  - (shown) 0:00 for about a second;
  - (code) the last contact took the 0, so an involuntary end in that window would bring local back at 0;
  - (code) an autoplay load from X (connect while playing, D4 reload, retry) that stalled in its early BUFFERING would have frozen 0 and reloaded from 0.
- **Fix (`CastModeController.startPositionKept`):** until the current load's first PLAYING or PAUSED, a LOADING or BUFFERING status at position 0 of a load asked to start at X > 0 reads as X, for the shown position, the contact (return to local) and D4's frozen position. Applied to statuses and to the last status a `SessionEnded` carries. No policy changed.
- **Tests:**
  - `d2c_…` (now expects X during the early zero);
  - `c2_anEndDuringTheEarlyZeroBringsLocalBackAtTheStartPosition`;
  - `c2_aStallOfALoadFromAPositionReloadsFromThatPositionNotZero`.
- **Still hardware only:** whether `traidor` reports its first PLAYING or PAUSED at 0 (no `traidor` load from X > 0 was ever logged). If it does, the shown position counts from 0 until its next status (it sends none while playing): HB-F2C decides.

**D8 — the address change, reproduced and fixed:**
- **`CastDeliveryAddressTest`** reproduced it before the fix (API 29): after the delivery's address changed (127.0.0.1 → 127.0.0.2, both listening on the loopback interface), the next load was still offered on the old address, because `runningServer()` reused any server that still accepted. On hardware that URL would be unreachable.
- **Fix (`CastDelivery.runningServer`):** a running server bound to an address other than the current one is stopped and replaced on the current address (log `network address changed: starting a new http server`). An extension of P-D8-1, same rule; nothing else in the server changed.
- **Hardware:** HB-11f (optional; needs a second network that gives another address).

**Metadata regression:** `CastRemoteMetadataTest.aStallReloadCarriesTheSameEntrysMetaAndCover` (D4's reload carries the same entry's meta and cover).

**Results:**
- **API 29 and 23:** the five new or changed tests 3/3; `playback.cast` 118/118 (API 23 with its 3 known skips); `CastGatewayTest` 12/12.
- **API 37:** the same after a 60 s idle following install: 12/12, 5/5 ×2, 118/118. Before the idle, three runs ended in a system ANR at process start ("failed to complete startup"), then two runs timed out starting local playback (one in the existing `CastForegroundTest`). This is environment: the freshly booted emulator compiling the newly installed APK; no test code ran.
- **JVM** 779/0. `lintVitalRelease` OK; `lintDebug` its 12 known errors and 51 warnings. Release without Cast.
- **Evidence:** `app/build/fin/`, `fin37/`, `addr/`.

**Audit, no further code defect found (D5, P-D8-2, lifecycle):**
- D5 classification follows the documented rules.
- P-D8-2 fires only from REMOTE_PLAYING, as designed; the suspension path has no notice by design (2A).
- 2B's frozen position and the volume both reset on the return to local.
- The cover's token is revoked with the audio's at every prepare and closed by `stopAll`.
- Volume commands are refused while suspended.

**Open, hardware only:**
- the Cast button's state when the SDK neither resumes nor ends a session Nezh abandoned (HB-F2);
- `traidor`'s first status after a load from X (HB-F2C);
- the SDK's real callback order on power loss and Wi-Fi loss (HB-F2, HB-11).

## Physical session of 2026-12-22: defects C and A fixed (2026-12-23; automated only)

Evidence: the forensic report `captures/cast-forensics-2026-12-22/REPORT.md` (Nezh's persistent copy; the session's logcat was lost).

**Defect C — a start failure while a session was live (21:56:36, `traidor`):**
- **Cause:** the SDK reported `onSessionStartFailed` (2252) with no start pending while session gen 9 was live and paused.
  - `GatewayCore.onSessionStartFailed` cleared the live session unconditionally and `CastGateway` detached it.
  - The controller ignored the `SessionStartFailed` outside CONNECTING, so it stayed remote with the HTTP server running.
  - Every later command (Play, Load, StopMedia, EndSession) was dropped (`live gen=none`).
- **Fix (gateway only):** `onSessionStartFailed` returns a `StartFailure` outcome:
  - a pending start: as before;
  - a cancelled start (D7): as before;
  - an abandoned session's failure: ignored (as 2A);
  - **no start pending while a session is live:** if the live session is still the SDK's current, connected one and the failure is about another session (`liveStillUsable`), ignored; otherwise the live session is ended with `SessionEnded(gen, code, last status)`, the existing involuntary end. The controller then returns to local, paused, stops the delivery and the HTTP server, and shows the P-D8-2 notice only by its existing rule (from REMOTE_PLAYING).
  - `CastGateway` shows ENDED and detaches only in that case.
  - The cause of the SDK's 2252 itself is not known and is not assumed.

**Defect A — a load lost to a suspension (20:26, `traidor`):**
- **Cause:** at a track end the next load was being prepared when the SDK suspended the session (2271).
  - The delivery result was dropped (not REMOTE_LOADING), so no `Load` was sent.
  - The SDK resumed 300 ms later; the controller waited for a status of the current load (`resumedAwaitingStatus`), but the cached status was the previous load's (stale) and no other came.
  - The reconnection window then ended a working session.
- **Fix (`CastModeController`):** `loadSent` marks that the current load's `Load` was sent. On an adopted resume, if the current load was never sent (`loadNeverSent`), the resume completes at once (REMOTE_IDLE: the receiver has none of it) and the entry is loaded again, once, from its own start position with the user's play intent (`resumeWithUnsentLoad`). If the queue moved during the suspension, the existing reconcile (R2) decides. A load that was sent keeps the previous path (wait for its status). No timer, no polling, no retry loop.

**Tests:**
- **JVM `GatewayCoreTest` +4:**
  - no start pending ends the live session as an involuntary end (with its last status) and later commands reach nobody;
  - another session's failure is ignored while the live one is current and connected;
  - an abandoned session's failure is ignored;
  - a pending start still fails as before.
- **Instrumented `CastRemoteModeTest` +5:**
  - A:
    - the lost load is sent once after the resume (playing wanted, from 0, the due entry), no EndSession;
    - a paused intent is kept (no autoplay);
    - a queue moved during the suspension loads the new current entry, once;
    - a late delivery result of the lost load sends nothing more;
  - C, controller side: a session ended this way while paused returns local, paused, at the position, the delivery stopped, no notice, the device local again; a `SessionStartFailed` alone is still ignored outside CONNECTING.
- **Results:**
  - API 23, 29 and 37: the five new tests 3/3; `playback.cast` 123/123 (API 23 with its 3 known skips); `CastGatewayTest` 12/12.
  - JVM 783/0.
  - `lintVitalRelease` OK; `lintDebug` its 12 known errors and 51 warnings.
  - Release without Cast.
  - Evidence: `app/build/defca/`.

**Residual risks:**
- (C) If the SDK ever reports a start failure for the live session while that session is in fact still usable but not "current" in the SessionManager, Nezh now ends it (local, paused); the opposite error (staying remote and deaf) was the observed one.
- (A) A `Load` that was sent just before a suspension and whose result and status were both lost still waits for a status (unchanged; not observed).
- The SDK codes 2271, 2252, 2256 and 2251 stay unexplained.

**Pending physical:** HB-CA in `hardware-battery.md`.

## Diagnostics H1–H4 and F (2026-12-23; Debug only, automated only)

**H1 — session context in the persistent copy** (`GatewayLog.sessionContext`, `CastGateway.logContext`, `CastModeController.move`):
- One `session-context` line per adopted session (`how=started|resumed`): gen, receiver model, firmware (`CastDevice.deviceVersion`), audio/video outputs, the receiver application's name and id, and the phone's network kind (`wifi|cellular|ethernet|other|none`, `+validated`). Never the device's name, id or address.
- Every session line with a code also carries `sdkReason=` (`CastContext.getCastReasonCodeForCastStatusCode`, named after `CastReasonCodes`).
- The `Cast.Listener` callbacks that were not logged are now: `receiver-app-metadata`, `receiver-app-status-changed` (no status text: it may carry a title), `receiver-active-input`, `receiver-standby`, `receiver-name-changed` (the name itself is not logged).
- Every controller state transition: `state A -> B (input)`.
- Already logged before H1 and left as they were: session phases with gen and code, `receiver=<model>`, volume, `receiver-app-disconnected`, statuses (raw and derived), loads and delivery outcomes.

**H2 — rotation and retention: not changed (decision with evidence).**
- The 2026-12-22 session (12.5 h, 631 lines) took 95 KB of the 512 KiB kept (2 × 256 KiB); median line 135 bytes. The current bound keeps about five such sessions, three or more with the H1/H4 lines.
- Each line is written and closed at once by the writer thread: that is what survives a killed process (with the existing cut-line repair). Batched writes would lose the lines still in the batch on a kill.
- Deleting records older than 7 days would delete the only evidence of a session extracted late; the files hold no personal data (scrubbed), so age adds no privacy reason. H3's export is the way to keep a session.
- Revisit only if a real session shows the bound losing lines that were still needed.

**H3 — «Export Cast diagnostics» and «Mark a Cast incident»** (`NezhCastDiagnosticsActivity`, `CastDiagnosticsExport`, launcher shortcuts of «Nezh Debug»; Debug manifest and resources only):
- Export: the system's document picker (`CreateDocument("text/plain")`, no storage permission), written with mode `"wt"` off the main thread, after every line already queued (`CastDiagnosticsLog.afterPending`), header (app version, Android version, phone model) then the previous part then the current one, unchanged. A failure is a toast and a `diagnostics export failed: <class>` line (never the URI); cancelling closes the screen.
- Incident mark: one `incident marked by the user: gen=… phase=… availability=…` line; works with or without a session.
- Both create nothing of Cast (`CastGateway.ensureDiagnostics` starts only the persistent copy).

**H4 — device context while a session is attached** (`CastDeviceObserver`, from `attach` to `detach`):
- `device-context start` (network, screen, Doze, battery saver, battery %, charging), then one line per change: network kind (connectivity callback, only when the kind changes), screen on/off, Doze, battery saver, charger. `device-context stop` when the session is detached.
- Broadcasts and one connectivity callback only, registered on attach and unregistered on detach; no polling, timer, service or wake lock. The battery level is read from the sticky broadcast when a line is written.

**F — diagnostic reading of remote failures** (`RemoteFailureDiagnosis.kt`; logs only):
- `diagnosis=` next to each failure's decision: `FORMAT_UNSUPPORTED`, `FILE_DEFECTIVE`, `NETWORK_TRANSIENT`, `RECEIVER_STUCK`, `HTTP_DELIVERY`, `DECODE_ERROR`, `UNDETERMINED`; and `afterPlaying=` (the load had reported a position before failing).
- Ambiguous evidence is `UNDETERMINED`. The decision (D5's kind, stage, skip) is unchanged and never reads the diagnosis (one call site, inside a log line; tested).
- The `load` line gains a fingerprint: the MP4 major brand (`brand=`) and the AAC audio object type (`aot=`, from `csd-0`). Edit lists are not read (that needs an MP4 box parser; not added).
- **The MP3 with MediaError 102 at 14.7 s (`traidor`, 2026-12-22):** D5 classifies 102 as FILE/DECODER, so it was skipped; the new reading is `DECODE_ERROR afterPlaying=true`, not "defective file". Whether that file is damaged or the receiver's decoder failed on something valid is not known: the same file should be played locally and on `cine` (HB-F-1). D5 itself is not changed (outside this order).

**Tests and results:**
- JVM, 798 tests, 0 failures. New: `SessionContextLogTest` (5), `CastDiagnosticsExportFileTest` (4), `RemoteFailureDiagnosisTest` (6). The last one covers the categories, the ambiguous cases, that the diagnosis blames the file only where D5 already does, that the decision code never reads it, and the fingerprint.
- Instrumented, 3 runs each on API 37, 29 and 23: `CastDeviceObserverTest` (5), `CastDiagnosticsExportTest` (5), `AacObjectTypeTest` (3) and `CastReasonCodesProbeTest` (1) pass, 14/14 each run.
  - API 23 skips the network-callback check: its `dumpsys connectivity` has no request log, so the unregistration cannot be observed there.
  - The observer test reads REGISTER/RELEASE by request id. Two earlier approaches were rejected, both proven not to work: a second `unregisterNetworkCallback` only logs, and API 29/37 accept a second registration.
- With the H1/F code, before the final test-only and Debug-only changes: `playback.cast` 126/126 and `CastGatewayTest` + `CastDiagnosticsFileTest` 13/13 on API 37, 29 and 23. API 23 has its 3 known skips.
- `lintVitalRelease` OK; `lintDebug` at its known 12 errors and 51 warnings.
  - The shortcuts XML is in `res/xml-v25`.
  - The export uses `activityResultRegistry.register`: `registerForActivityResult` was flagged because Cast brings Fragment 1.1 to the Debug classpath.
- The Release APK has no Cast SDK, `castgateway` or `mediarouter`.
- Evidence: `app/build/hdiag/` to `app/build/hdiag4/`.

## Investigations of 2026-12-23 (proposals; nothing implemented)

**1.1 `routingControllerId` («Other device»):**
- Media3 1.11.1: `DeviceInfo.Builder.setRoutingControllerId(String)`; `MediaSessionLegacyStub` passes it to the platform volume provider as its control id (`VolumeProviderCompat` with a control id, used by the platform from API 30). The system's output switcher uses that id to match the session with a routing controller; without it the system cannot name the device.
- Nezh's `RemoteSessionPlayer` sets `PLAYBACK_TYPE_REMOTE` and the volume range, no id.
- Where a correct id would come from: the platform `MediaRouter2.RoutingController` of the Cast session. It exists in Nezh's process only when the session is created through MediaRouter2 (androidx MediaRouter's media transfer, enabled by a `MediaTransferReceiver` in the manifest). Nezh does not enable it (forbidden by this order) and the merged manifest has none. `MediaRouter.RouteInfo.getId()` (androidx) is a provider route id, not a routing controller id. Reading the system's controllers (`MediaRouter2.getInstance(context, package)`) needs a privileged permission.
- **Conclusion:** without media transfer there is no correct, stable id to give; any value would be invented. Proposal: keep «Other device» on API 30+ (API 23/29: no such UI). Revisit only together with a decision on media transfer, which would change the session system and volume and needs its own approval and tests (a `MediaRouter2` controller id compared with `DeviceInfo.routingControllerId` on API 34/37 emulators).

**1.2 Default Media Receiver and external controls:**
- Nezh loads one item per `Load` (no `queueLoad`, no `MediaQueueItem`). Any Cast controller (Google Home app, another phone, a Nest Hub's screen, voice) can send play, pause, seek, stop and volume to the receiver; Nezh sees them as statuses through `RemoteMediaClient` and follows them.
- Next and previous: the receiver has no queue, so external controllers offer no next/previous (a Default Media Receiver limit with one item, not Nezh's code). Track-to-track transitions depend on the phone: at the end of an item Nezh sends the next `Load`, so the phone must be awake enough to receive the status and serve the next file (the context of defect A).
- A real Cast queue would give: transitions decided by the receiver (phone asleep or not), external next/previous. It would cost: mapping Nezh's queue (entry ids, shuffle order, play-next block) to receiver item ids and keeping both in sync both ways; a live HTTP token per queued item; queue edits translated into `queueInsertItems`/`queueRemoveItems`/`queueReorderItems`; a new owner of the "current entry" during casting. It is a design of its own (not implemented; not proposed for now).

**1.3 Nezh's icon in media controls:**
- Nezh controls: the playback notification's small icon (`ic_stat_nezh`, `PlaybackService`), the session's metadata and cover, and its app label. `MiniPlayerBar` has no icon (by design).
- Play Services controls: the Cast dialog, the device icons, the Cast notification and its own session (disabled in Nezh: `CastLabOptionsProvider` sets no notification options and `setMediaSessionEnabled(false)`), and what the receiver shows (the Default Media Receiver shows the item's title, artist and image; no sender icon).
- The system's output switcher and «Other device» belong to Android (1.1). No change proposed.

**1.4 Volume and MediaRouter routes:**
- Today the route's steps and `volumeHandling` are read once, from `MediaRouter.getInstance(context).selectedRoute` when it matches the Cast selector, when the session is adopted. `MediaRouter.Callback.onRouteVolumeChanged`/`onRouteChanged` would let Nezh follow a change of `volumeHandling` (gen 9 reported `fixed=true` while the others reported variable, 50 steps) and of `volumeMax`.
- Proposal: a callback added in `attach` and removed in `detach` (same lifecycle as H4's observer), with `CALLBACK_FLAG_UNFILTERED_EVENTS` not set, updating `RemoteVolume` only when the selected route's handling or steps change; tests: a route change from variable to fixed and back with a test `MediaRouteProvider` (androidx allows registering one in tests), and a check that no callback is left after detach. Not implemented: it changes remote-volume behaviour (forbidden by this order).

**1.5 SDK codes 2155, 2161, 2251, 2252, 2256, 2271:**
- They are not constants of `CastStatusCodes` 22.3.1. `CastContext.getCastReasonCodeForCastStatusCode(int)` reads a table that Play Services hands over at run time (a `Bundle`), so the meaning depends on the phone's Play Services version, not on the SDK.
- H1 now logs `sdkReason=` next to every code, so the next physical session records the phone's own reading. The emulator probe (`CastReasonCodesProbeTest`) gives the reading of the emulator's Play Services: on API 37 (Play Services 26.45): 2155 `CASTING_ROUTE_CHANGED`, 2161 `CASTING_STOPPED`, 2251, 2252, 2256 and 2271 `CAST_SOCKET_ERROR`, 2100 `UNKNOWN_REASON`, 15 `CAST_TIMEOUT`. On API 23 and 29 (Play Services 20.24) every code reads `UNKNOWN_REASON`. These are an emulator's Play Services, not the Moto's: HB-1.5-1 records the Moto's reading.
- Which callbacks tell the cases apart (facts of the SDK's API): suspension = `onSessionSuspended(reason)`; end = `onSessionEnding`/`onSessionEnded(error)`; failed start = `onSessionStartFailed(error)` (with or without a start pending, defect C); failed resume = `onSessionResumeFailed(error)`. No cause is attributed to the codes beyond what the SDK reports.

**1.6 Timers and deep sleep:**
- The four controller timers use `Handler.postDelayed` (uptime, which stops while the CPU sleeps): the reconnect window, the stop confirmation, the seek settle and the D4 stall window.
  - Reconnect window: in deep sleep it lasts longer in real time (the 2026-12-22 window ended after 31 s instead of 20 s). Longer means more lenient (a resume has more time); the session ended in that case because of defect A (fixed), not the timer.
  - Stop confirmation and seek settle: they follow a user action, with the phone awake.
  - Stall window: while the phone sleeps no status arrives either; measured in uptime it never fires earlier than intended.
- No timer has proven wrong semantics: none is changed. Every persistent line already carries `e=` (elapsedRealtime), so the real duration of any window can be read from the log. An `elapsedRealtime` deadline checked on arriving events would only matter if a timer had to fire earlier in real time; no case needs that today.

**H5 — the last lines of Nezh's own Logcat (not implemented):**
- An app can read its own process's lines without `READ_LOGS` (`logcat -d --pid=<own pid> -t N`; `--pid` from API 24). It would run only at export time (no recurring work).
- Risks: other components in the process (Media3, the system) may log file names or URIs, so the lines would need the same scrubbing; a few hundred ms of work per export. Proposal: on export, append the last 500 lines of the own process, scrubbed, Debug only. Needs approval.

**J — ALAC to WAV for Cast (design only):**
- The decoder: `AlacPacketDecoder` (Nezh's adapter) decodes one ALAC packet at a time from the magic cookie; packets do not depend on each other, so decoding can start at any packet.
- Shape: a new `OpenedMedia` that serves a WAV stream: a 44-byte header (size computed from the track's sample count, channels and bits) followed by PCM decoded packet by packet. The HTTP server stays as it is; local playback is not touched.
- Demuxing: Media3's MP4 extractor (already a dependency) gives the cookie, the packet table and seek points; `MediaExtractor` is not reliable for ALAC on API 23–27.
- Range and exact seek: byte offset → frame index → the packet that holds it (from the sample table) → decode from there and drop the leading frames. Duration and size are exact before serving.
- Cost: memory, one packet buffer (about 24 KB for 4096 frames, 24-bit stereo); bandwidth 1.4 Mbit/s at 16/44.1, 4.6 Mbit/s at 24/96; CPU proportional to the duration served (to be measured on the Moto). Screen off: work only on receiver requests, no wake lock; if the CPU sleeps mid-transfer the transfer pauses as with any file today.
- Expected compatibility: WAV 16/44.1 played on `traidor` (2026-12-22); 24/96 WAV on the Default Media Receiver is not documented by Google and not measured. Proposal: first 16-bit ALAC (44.1 and 48 kHz); 24-bit as a hardware experiment (HB-J). WAV and FLAC are not labelled incompatible in general.
- Tests: `LoopbackCastLink` playing the WAV stream, Range requests at packet boundaries and in the middle of a packet, exact size and duration. Needs separate approval.
