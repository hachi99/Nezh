# Nezh Cast — cumulative hardware battery

The **one** reference for the physical Cast tests: Moto G7 Plus (Android 15, LineageOS), Chromecast `cine` (Chromecast HD), Google Home Mini `traidor` (reports itself as Google Nest Mini). Scenarios already passed on hardware are not repeated; their evidence is in `stage7-results.md`.

Last updated: 2026-12-29 (§3c ALAC → FLAC VERBATIM with a real ALAC and the 24/96 fixture; §4g recovery after a silent reconnection and commands after FINISHED, from the 2026-12-27 incident; §3b files now on the Moto; §0c blocks M and N). The automated side has its own matrix: `automated-test-matrix.md` (it points here and never repeats these tests).

Earlier: 2026-12-23 (states moved to the six-state vocabulary below; §3b FLAC VERBATIM compatibility, §4f coverage the battery lacked, and §0c the execution sequence for the next session added).

Earlier: 2026-12-22 (rewritten as the single reference: preparation, steps, expected result, evidence and state per test; physical findings of 2026-12-21 and point 8 diagnostics added).

**States** (since 2026-12-23; an emulator result is never a physical validation, and no test becomes PASS by inference):

| State | Meaning | Earlier name |
|---|---|---|
| **PENDING** | Not yet run on the real devices (it may be automated on emulators: the note says by which tests) | PENDING |
| **PASS** | Run on real hardware with the expected result; the session and its evidence are named in the row | Physically validated |
| **FAIL** | Run on real hardware; a defect was reproduced; the evidence is named | Failed |
| **BLOCKED** | Cannot run until the named condition is met | Blocked |
| **NEEDS_RETEST** | Was PASS, but the code it checks changed since that session | — |
| **NOT_APPLICABLE** | Does not apply to this device or build (the reason is given) | — |

Nothing here runs without the owner's explicit authorization for that session. Playback is coordinated with the owner, at low volume. One receiver at a time.

---

## 0. Preparation for every session

1. **Build:** the current Debug installed on the Moto (`adb -s ZY226PHNRB install -r app-debug.apk`, owner-authorized). Never `am instrument` or `connectedDebugAndroidTest` on the Moto.
2. **Library:** «Nezh Debug» with the test folder authorized: `tone_pcm.wav`, a long track (> 5 min, MP3 or AAC), and for HB-F3/HB-F7 several WAV files (16-bit 44.1 kHz and others, untagged).
3. **Network:** phone and receiver on the same Wi-Fi.
4. **Evidence, two sources:**
   - **Live log from the PC** (USB; Wi-Fi changes do not affect it), one file per block:
     `adb -s ZY226PHNRB logcat -v threadtime -s NezhCast:V NezhNotification:V PlaybackService:V AndroidRuntime:E > hbXX.txt`
   - **Persistent copy kept by Nezh Debug** (point 8; survives Logcat's recycling; extract after the block, with the owner's permission):
     ```
     adb -s ZY226PHNRB exec-out run-as com.nezhlabs.nezh.debug cat files/cast-diagnostics/nezhcast-1.log > nezhcast-1.log
     adb -s ZY226PHNRB exec-out run-as com.nezhlabs.nezh.debug cat files/cast-diagnostics/nezhcast-0.log > nezhcast-0.log
     ```
     Read `-1` then `-0`; lines carry wall time, `p=<pid>` and `#n`.
   - Screenshots for anything only seen on screen (snackbar, header, sheet).
5. **Safety stop:** «Dejar de enviar» (Now Playing's Cast sheet). If the receiver keeps playing without a session, stop it from the TV or Google Home. Never press Play on the phone while the receiver may be playing. Stop the test at the first simultaneous audio or ambiguous state, and record it.

---

## 0b. Order for the home session (2026-12-22; historical, replaced by §0c)

One receiver at a time, low volume, the PC log (USB) running for each block, the persistent copy extracted at the end of each block. Non-destructive blocks first; receiver loss and Wi-Fi loss last but one; long runs last. Stop a block at the first simultaneous audio or ambiguous state.

| Block | Receiver | Tests (in order) | About |
|---|---|---|---|
| A. Setup | — | §0 (install the current Debug: it carries 2A, remote volume, metadata, 2C and the address fix) | 10 min |
| B. Cast from Now Playing | `cine` | HB-UI-a → HB-UI-e, HB-F6, HB-UI-h | 15 min |
| C. Metadata and volume | `cine` | HB-META-1, -2, -3, -6, -5; HB-VOL-1, -2, -3, -6, -5 | 20 min |
| D. Transport | `cine` | HB-1, HB-2 | 10 min |
| E. Stalls and formats | `cine` | HB-10a → HB-10d | 20 min |
| F. The Home Mini | `traidor` | HB-UI-g, HB-META-4, HB-VOL-1 → -3, HB-F7, HB-F3, HB-10e, HB-F2C, HB-F8b | 30 min |
| G. Receiver loss (2A, 2B) | `traidor`, then `cine` | HB-F2, HB-UI-f | 15 min |
| H. Wi-Fi loss (authorized for HB-11 only) | `cine`, then `traidor` | HB-11a → HB-11e, HB-11f if possible | 20 min |
| I. Long runs | `cine` | HB-3 (on battery), HB-F8 (≥ 30 min), HB-VOL-4, HB-LOG | 45 min+ |
| J. Defects C and A | `traidor` | HB-CA-1 (track ends, 30 min+), HB-CA-2 (long pause) | 60 min+ |

## 0c. Execution sequence for the next physical session (prepared 2026-12-23)

**Scope of that session: execution only.** When the owner authorizes it, Claude only runs the tests of this battery, in this order, and records their results. During the session Claude does not implement, fix, refactor, change configuration, change tests, or try experiments outside the battery. A test that reveals a defect is recorded as FAIL with its evidence, and the session stops at that point for the owner's decision. No test is marked PASS without its evidence.

**Equipment:** the laptop, the Moto G7 Plus over USB (`ZY226PHNRB`), `cine`, `traidor`, the same Wi-Fi for all three.

| Step | What | Done when |
|---|---|---|
| 1. Build | The Debug APK of the working tree the owner chooses. Record `versionName`/`versionCode` (today 1.1.0 / 2, from `gradle.properties`), the SHA-256 of `app-debug.apk`, and the date of the tree | The three values written at the top of the session's results |
| 2. Automated gate (emulators, before the session day) | Every row of `automated-test-matrix.md` marked "gate", on that same build, on the APIs the matrix names; JVM; lint; the Release APK check (AT-REG-01) | All gate rows PASS on that build, or the owner accepts the listed exceptions |
| 3. Install | `adb -s ZY226PHNRB install -r app-debug.apk` (owner-authorized); then `adb -s ZY226PHNRB shell dumpsys package com.nezhlabs.nezh.debug` and read `versionName` and `lastUpdateTime` | Version and update time match step 1 |
| 4. Files | Ready since 2026-12-29: the folder `/sdcard/NezhCastPruebas/` (the four §3b files and the two §3c FLAC files) is authorized in «Nezh Debug» beside `jodidofy`, and the playlist «Nezh Cast pruebas» holds the test files in the battery's order (§3c). Check only that the scan finished (no «Escaneando biblioteca…») | The playlist shows 7 songs |
| 5. Evidence | Live log from the PC per block (§0); the H3 shortcut «Exportar diagnóstico Cast» after each block (HB-H3-1 is its first use); «Marcar incidente Cast» at any surprise | One log file and one export per block |
| 6. Blocks | In order: B (UI) → C (metadata, volume) → D (transport) → **K (§3b FLAC VERBATIM)** → **M (§3c ALAC → FLAC VERBATIM, only once its files are prepared)** → E (stalls, formats) → F (Home Mini) → **L (§4f)** → **N (§4g recovery and commands after FINISHED)** → G (receiver loss) → H (Wi-Fi loss) → I (long runs) → J (defects C and A) | Each row of the block has a state and its evidence |
| 7. Incidents | Every unexpected behaviour: the time, the block and test id, «Marcar incidente Cast», the export; the test is FAIL | Listed in the results with its evidence |
| 8. Repeats | A FAIL is repeated **once** with the same steps, only if the owner agrees, to tell a reproducible defect from a one-off; both runs are recorded. Nothing is changed between the two runs | Both results recorded |
| 9. Summary | Per test: state, evidence file, time; the list of FAIL and BLOCKED with reasons; nothing inferred | The results are written in `stage7-results.md` (new section) and the states here are updated |

The physical session also follows §0's safety stop (simultaneous audio, ambiguous state).

## 1. Session and transport

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-1 | `cine`, then `traidor` | Casting a queue of ≥ 3 | Lock screen: **next**, then **previous** | Each press: one `Load` of the next/previous entry; no local audio | Live log (`sent … Load`) | PENDING (partly automated: `aMediaKeyFromTheSystemReachesTheReceiver`) |
| HB-2 | `cine` | Casting | Sleep timer, shortest **minutes** choice | Receiver stops at the deadline (±2 s); local paused | Live log; time | PENDING (`aTimedSleepTimerPausesTheReceiver`) |
| HB-3 | `cine` | Long track, **on battery** | Screen off 15 min while casting (P12) | No underrun or stall; if one appears, P12 needs a decision | Live log (HTTP gaps, `complete=false`); persistent copy | PENDING (not automatable) |

## 2. Cast from Now Playing (UI steps 3–4)

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-UI-a | `cine` | Fresh process (force-stop by the owner) | First tap on the Cast button | Native chooser over Now Playing; `cast context ready` only now | Live log; screenshot | PENDING (`NezhCastChooserTest`) |
| HB-UI-b | — | Chooser open | Back, or tap outside | Back on Now Playing; button «Sin conexión»; no session | Screenshot | PENDING |
| HB-UI-c | `cine` | Chooser open | Choose `cine` | «Conectando» then «Conectado» (accent); queue loads paused | Live log; screenshot | PENDING |
| HB-UI-d | `cine` | Connected | Tap the button; play, then pause | Sheet: receiver model; «Reproduciendo en el receptor» / «En pausa en el receptor» follows | Screenshots | PENDING (`CastNowPlayingButtonTest`) |
| HB-UI-e | `cine` | Sheet open, playing | «Dejar de enviar» | «Deteniendo», sheet closes by itself; local paused | Live log; screenshot | PENDING |
| HB-UI-f | `cine` | Sheet open | Involuntary end (HB-11a) | Sheet closes; button «Sin conexión» | Screenshot | PENDING |
| HB-UI-g | `traidor` | — | HB-UI-a to HB-UI-f | Same | Same | PENDING |
| HB-UI-h | — | Más › Tema: AMOLED, then Light | Look at the button, sheet and chooser | Button and sheet in Nezh's colours; chooser AppCompat (system light/dark) | Screenshots (emulator ones: `app/build/uis/shots/`) | PENDING (owner's judgment) |
| HB-F6 | — | Now Playing open, Debug | Look at the header | «Reproduciendo» centred on the screen, Cast button left of ⋮ | Screenshot | PENDING (`theTitleStaysCentredWithOrWithoutTheButton`) |

## 3. Receiver formats and stalls (D4, D5, findings 3 and 7)

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-10a | `cine` | `tone_pcm.wav` | Load it 10 times while playing is wanted | Stall count recorded (BUFFERING > 30 s); each load `complete=true` | Live log; persistent copy | PENDING |
| HB-10b | `cine` | A stall happens | Touch nothing for 30 s | `stalled in BUFFERING at X ms: loading it again once`; one `Load` of the same entry from X | Live log | PENDING (T1, `d4_…`) |
| HB-10c | `cine` | The reload stalls | Wait 30 s more | `stalled again`, `StopMedia`, error `CAST_RECEIVER_STALLED`; no skip, no third load, no local audio | Live log; screenshot | PENDING |
| HB-10d | `cine` | During a stall | Pause (another time: next; another: «Dejar de enviar») | No reload after 30 s; only the user's command | Live log | PENDING |
| HB-10e | `traidor` | Same WAV | Several loads | Whether it stalls; if so, as HB-10b/c | Live log | PENDING |
| HB-10f | `cine` | — | The same file from another plain HTTP server | Whether the receiver still stalls | — | **BLOCKED:** needs a sender that loads an arbitrary URL (CastLab not to be used) |
| HB-F3 | `traidor` | Several WAV files of different formats | Play each | Per file: played, stopped (which state and code) or skipped (MediaError 102/104) | Live log: `load seq=N container=wav codec=… bits=… sampleRate=… receiverSupport=…`, statuses, `failed: …`; persistent copy | PENDING (D5 rules automated) |
| HB-F7 | `traidor` | Queue: ≥ 2 untagged WAVs the receiver refuses, then one it plays | Play from the first | After the skips, the title, artist line and cover are those of the song that plays | Screenshot; live log (`Load` seqs) | PENDING (`f7_…`, fixed 2026-12-22) |

## 3b. FLAC VERBATIM compatibility (prerequisite for ALAC → FLAC VERBATIM, 2026-12-23)

**Files:** `profile-a.wav` / `profile-a.flac` (16-bit 44.1 kHz stereo) and `profile-b.wav` / `profile-b.flac` (24-bit 96 kHz stereo), 120 s each, in `C:\Users\EQP 203\Downloads\Nezh-Cast-FLAC-Verbatim\out\` (SHA-256 and generation in its `INFORME.md`; VLC's libFLAC decoded both FLAC files to PCM identical to their WAV). The FLAC files use VERBATIM subframes and frames of 4096 samples, as the converter writes them. They are not in the repository. **On the Moto since 2026-12-29** (copied over adb with the owner's authorization; size and SHA-256 on the phone equal to `INFORME.md`'s): in `/sdcard/NezhCastPruebas/`, the folder «Nezh Debug» uses (an earlier copy in `/sdcard/Music/` was deleted on 2026-12-29 at the owner's request).

**Signal:** each second a note (a rising chromatic cycle from A3, repeating every 24 s); the right channel a fifth above the left. Beeps every 10 s: 1 at 0:00, 2 at 0:10 … 6 at 0:50, then 1 again at 1:00 … 6 at 1:50.

**Order:** the playlist «Nezh Cast pruebas» (§3c), paused locally before connecting: entries 1–4 are `profile-a.flac`, `profile-b.flac`, `profile-a.wav`, `profile-b.wav`. The titles come from the file names without the extension, so «profile-a» and «profile-b» appear twice: the first two are the FLAC files, the next two the WAV files (the technical-information sheet shows the format). Each row runs on `cine` and on `traidor`; the state is per receiver.

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-FLV-1 | `cine`, then `traidor` | Queue paused on `profile-a.flac` | Connect; Play; listen 40 s | Audible from the start; a note per second; right channel higher; no stall over 5 s | Live log (`load seq=… container=flac codec=flac sampleRate=44100 channels=2 bits=16 castMime=audio/flac receiverSupport=CODEC_DOCUMENTED`, statuses, `http #…` lines); export | PENDING |
| HB-FLV-2 | Same | HB-FLV-1 playing | Seek to about 0:48, wait for 0:50; seek to about 1:28, wait for 1:30; seek back to about 0:08, wait for 0:10 | 6, then 4, then 2 beeps; audio within 5 s of each seek | Live log (the range requests after each seek); the owner's count of beeps | PENDING |
| HB-FLV-3 | Same | `profile-a.flac` | Seek to about 1:50; let it end | Plays to the end; the next entry loads by itself | Live log (`IDLE/FINISHED`, next `Load`) | PENDING |
| HB-FLV-4 | Same | `profile-b.flac` | HB-FLV-1 to HB-FLV-3 | Same, with `sampleRate=96000 bits=24` | Same | PENDING |
| HB-FLV-5 | Same | `profile-a.wav` (control) | HB-FLV-1 to HB-FLV-3 | Same; on `cine` a stall is D4 (record it by the HB-10 rules), not a FLAC result | Same | PENDING |
| HB-FLV-6 | Same | `profile-b.wav` (control) | HB-FLV-1 to HB-FLV-3 | Same; a refusal here may come from the classic PCM header (format 1) at 24 bits | Same | PENDING |

**Decision (owner):** FLAC VERBATIM is viable if HB-FLV-1 to -4 pass on both receivers. If they fail and HB-FLV-5/-6 pass, the plan moves to WAV. The converter is not integrated before this decision.

## 3c. ALAC → FLAC VERBATIM with the converter's own output (2026-12-29)

The converter (`playback/cast/alac`) is still not part of Cast delivery (owner decision: not before §3b's result). These rows play **files the converter wrote beforehand**: the receiver gets an ordinary FLAC, served as any library file. They check what HB-FLV cannot: the converter's bytes from real ALAC sources, not Python fixtures. Run after block K, and only if HB-FLV-1 to -4 did not fail.

**Files (prepared 2026-12-29 with the owner's authorization; in `/sdcard/NezhCastPruebas/` on the Moto, size and SHA-256 checked on the phone):**

| File | Source | Profile | Preparation and checks |
|---|---|---|---|
| `alac-real-16-44.flac` (36 541 768 bytes, SHA-256 `a80cbd85…ace874d`) | `Kanye West/Graduation/05 Good Life.m4a` in the microSD folder `jodidofy`: ALAC 16-bit, 44 100 Hz, stereo, 207.0 s, 24 929 666 bytes (SHA-256 `37d238d8…bff003e1`), no edit list | 16/44.1 stereo, 3:27 | The `.m4a` copied to the PC (identical SHA-256); converted by the compiled converter of the current tree from a launcher outside the app: the parser accepted it, declared length = bytes written. VLC 3.0.21: its own ALAC decoder gives 9 125 888 frames, identical bit for bit to the first 9 125 888 of the 9 129 288 libFLAC decodes from the FLAC; the last 3 400 frames (77 ms, the final short packet) VLC's ALAC path does not output (it does the same with the fixture's last packet, whose frames match the source PCM there) |
| `alac-fixture-24-96.flac` (1 728 754 bytes, SHA-256 `c4c838c4…7306a7f`) | `app/src/androidTest/assets/formats/alac_24_96k_stereo.m4a` (1 191 782 bytes, SHA-256 `80d1309f…25de8`) | 24/96 stereo, **3.0 s** (a test tone) | Converted again with the current tree: byte for byte the 2026-12-23 output. libFLAC (VLC) decodes it to 288 000 frames, 96 kHz, 24 bits, with the source PCM's SHA-256 (`50549271…`) |

**Playlist «Nezh Cast pruebas»** (imported in «Nezh Debug» on 2026-12-29 from `/sdcard/NezhCastPruebas/Nezh Cast pruebas.m3u8`, 7 of 7 found): `profile-a.flac`, `profile-b.flac`, `profile-a.wav`, `profile-b.wav`, `alac-real-16-44.flac`, `alac-fixture-24-96.flac`, then `05 Good Life.m4a` (the original in `jodidofy`, for HB-AFL-1c). The playlist is a copy of entries: it plays only these files, whatever else the library holds.

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-AFL-1 | `cine`, then `traidor` | `alac-real-16-44.flac` in the queue, paused | Connect; Play; listen 60 s; seek to about 1:30, then to about 3:15; let it end | Audible from the start and after each seek within 5 s; the end loads the next entry; `load seq=… container=flac codec=flac sampleRate=44100 channels=2 bits=16 castMime=audio/flac` | Live log (`load`, statuses, `http #…` with ranges); export; the owner's listening note (no clicks or gaps) | PENDING |
| HB-AFL-1c | Same | The source `.m4a` itself in the queue (control) | Play it remotely | As on 2026-12-27 14:39 for another ALAC: `LOAD_FAILED` 2100, `diagnosis=FORMAT_UNSUPPORTED`, the next entry plays | Live log | PENDING |
| HB-AFL-2 | Same | `alac-fixture-24-96.flac` in the queue, followed by another entry (in the playlist: the `.m4a`) | Play it remotely to its end (3 s) | Audible; `sampleRate=96000 bits=24`; the next entry loads by itself | Live log; the owner's note | PENDING |

**Reading:** HB-AFL-1 and -2 passing on both receivers, with HB-FLV-1 to -4, is the evidence the owner asked for before integrating the converter. A failure is recorded with its log and stops block M.

## 4. Network loss and receiver loss (D8, findings 1, 2A, 2B, 2C, 8)

Wi-Fi loss on the phone is authorized for HB-11 only.

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-11a | `cine`, then `traidor` | Long track playing remotely; Nezh in the foreground (Now Playing or the library) | Wi-Fi off on the phone | Session code (2155 expected); `session ended code=… (involuntary)`; local **paused**; no local audio; nothing skipped; how long the receiver plays on (stopwatch) | Live log (USB); persistent copy; time | PENDING |
| HB-11b | Same | Right after HB-11a | Look at the screen | **One snackbar**: «Se perdió la conexión con el dispositivo Cast. La música podría seguir reproduciéndose en él.», over Now Playing too; it goes by itself | Screenshot (the snackbar writes no log line) | PENDING (`CastReceiverNoticeUiTest`; finding 1) |
| HB-11c | Same | Playing remotely | Wi-Fi off 3–5 s, then on | Whether the session survives on this phone; only if it does: `http server no longer accepting: starting a new one` and the next load served | Live log | PENDING (emulator: API 29 accept fails, API 37 does not) |
| HB-11d | Same | After HB-11a | Wi-Fi on; new cast session | A new session with its own server plays | Live log | PENDING |
| HB-11e | `cine` | — | «Dejar de enviar» while playing; and an end while the receiver is paused | No snackbar in either case | Screenshot; live log | PENDING |
| HB-11f | `cine` | A second Wi-Fi network (or band) that gives the phone another address, if available | While casting, move the phone to it; if the session survives, play the next song | `network address changed: starting a new http server`, then the load is served (`http #… complete=true`) | Live log; persistent copy | PENDING, optional (`CastDeliveryAddressTest`, fixed 2026-12-22) |
| HB-F2 | `traidor` (then `cine`) | Long track playing remotely; Now Playing open | **Unplug the receiver**; wait 60 s; plug it back; wait until it is up | While suspended: position frozen, shown paused (2B). After 20 s: `reconnection window elapsed`, `back to local … (INVOLUNTARY)`, local paused, no snackbar (2A, current design). After plugging back: whether the SDK resumes (`session SessionView(phase=RESUMED…)`, `discrepancy … sdk-resumed after EndSession`, `discrepancy: the SDK resumed session … not adopted`) or ends the session; what the Cast button shows | Persistent copy (essential: the session spans minutes); screenshots of Now Playing and the button at each stage | PENDING (`f2b_…` fixed; `d2a_…`, `point8_…` record 2A) |
| HB-F2C | `traidor` (then `cine`) | A track paused locally at > 2 min | Connect to `traidor` (it loads from there, paused); press Play | Position shown = the real one (not 0:00) at every moment | Live log: the `status` lines right after `Load … startMs=X` (raw `pos=`); screenshot | PENDING. Fixed 2026-12-22: a LOADING/BUFFERING at 0 before the load's first PLAYING/PAUSED reads as X (`c2_…`, `d2c_…`; `cine`'s measured pattern). **Not covered:** a receiver whose first PLAYING or PAUSED itself carries 0; this test tells whether `traidor` does that |
| HB-F8 | `cine` or `traidor` | Persistent copy running; a long queue | Cast and play normally for ≥ 30 min; note the time of any disconnection | If one happens: the lines around it tell suspension, session end (code), receiver application end, network or HTTP errors | Persistent copy (essential); the owner's note of the time | PENDING |
| HB-F8b | `traidor` | Playing remotely | Say «Ok Google, stop» to the Home Mini (another time: cast from another phone to it) | `receiver-app-disconnected … sdk[code=…]` or a receiver status `IDLE` with its reason; what Nezh shows | Persistent copy; screenshot | PENDING (line format automated; the callback never seen firing) |

## 4b. Remote metadata and cover (point 4, implemented 2026-12-22)

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-META-1 | `cine` | Library loaded; a queue of tagged tracks with covers | Cast; play | The TV shows title, artist, album and the cover of the song playing | Photo of the TV; live log (`media registered track=seqN-cover`, `http #… type=image/…`) | PENDING (`CastRemoteMetadataTest`, `CastMusicMetadataTest`) |
| HB-META-2 | `cine` | Same | Next, previous, and a fast double «next» | Each song shows its own data and cover; never the previous song's | Photos; live log | PENDING |
| HB-META-3 | `cine` | A track without a cover, and one without artist/album tags | Play each | Title only (and what exists); no stale cover; audio unaffected | Photo; live log | PENDING |
| HB-META-4 | `traidor` | Same queue | Cast; play several songs | Plays as before (no screen); the image request, if any, does not disturb the audio | Live log | PENDING |
| HB-META-5 | `cine`, `traidor` | Playing remotely | Look at Google Home and the Android media controls of another phone | Whatever they show is the song playing | Screenshots | PENDING (receiver-side behaviour) |
| HB-META-6 | `cine` | Untagged WAVs refused by the receiver, then a playable one | Play | No data or cover of a skipped song on the TV | Photo; live log | PENDING |

## 4c. Remote volume and abandoned sessions (implemented 2026-12-22)

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-VOL-1 | `cine`, then `traidor` | Casting and playing, Nezh in the foreground | Phone's volume keys up and down; open the volume panel | The receiver's volume changes (the panel shows the cast volume); the phone's media volume does not | Live log (`sent … SetVolume`, `volume … sdk[level=…]`); screenshot of the panel | PENDING (`CastRemoteVolumeTest`) |
| HB-VOL-2 | Same | Same | Mute from the panel (if offered), then unmute | Receiver muted, then back | Live log (`SetMuted`) | PENDING |
| HB-VOL-3 | Same | Same | Change the volume from Google Home or the TV remote | Nezh's panel follows (`volume …` line) | Live log | PENDING |
| HB-VOL-4 | Same | Nezh in the background, screen off | Volume keys | Whatever Android routes (remote session volume, Android 15); record it | Live log | PENDING (system behaviour) |
| HB-VOL-5 | — | Not casting | Volume keys | The phone's volume, exactly as before | — | PENDING |
| HB-VOL-6 | — | After «Dejar de enviar» | Volume keys | The phone's volume again | Live log (no `SetVolume`) | PENDING |

HB-F2 now also checks the 2A fix: after the receiver comes back, either `abandoned session resumed by the SDK: not adopted; ended` (and the Cast button «Sin conexión»), or the SDK ends the session itself; never a session left «Conectado» while Nezh is local.

## 4d. Defects C and A of the 2026-12-22 session (fixed 2026-12-23)

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-CA-1 | `traidor` | A queue of short songs, persistent copy running | Let several songs end and the next start, for 30 min or more | No disconnection at track ends; if `SUSPENDED` appears right after a song ends, `resumed: load seq=N was never sent; loading its entry again` follows and the next song plays | Persistent copy (`suspended`, `resumed`, `Load` lines) | PENDING (defect A; `a_…` tests) |
| HB-CA-2 | `traidor` | Casting, paused | Leave it paused 30–60 min, then press Play, then next | Either it plays, or, if the SDK reports a start failure (`start failed code=… with no start pending … the live session ended`), Nezh is local and paused with the Cast button «Sin conexión»; never «remote but deaf» (no `dropped … live gen=none`) | Persistent copy; screenshot | PENDING (defect C; `GatewayCoreTest`, `c_…`) |

## 4e. Diagnostics H1–H4 and F (2026-12-23)

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-H1-1 | `traidor`, `cine` | Debug with H1 | Start a session, lock the phone 5 min, unlock | One `session-context` line per session (model, firmware, app, network); `sdkReason=` beside every code; `state A -> B` lines | Exported diagnostics | PENDING |
| HB-H3-1 | Moto | Debug with H3 | Long-press «Nezh Debug» › «Exportar diagnóstico Cast», save to Downloads; then «Marcar incidente Cast» | A text file with the header and the kept lines; a toast; the mark appears in the next export | The exported file | PENDING |
| HB-H4-1 | `traidor` | Casting | Screen off 10 min, Wi-Fi off and on, plug the charger | `device screen=off`, `device network=…`, `device charger=connected` lines; `device-context stop` after ending the session | Exported diagnostics | PENDING |
| HB-F-1 | `traidor`, `cine` | The MP3 that failed with 102 at 14.7 s | Play it locally, then cast it to each receiver | Local: plays or fails; remote: `diagnosis=DECODE_ERROR afterPlaying=true` if it fails again, and at what position | Exported diagnostics | PENDING |
| HB-1.5-1 | Moto | Debug with H1 | Any session with a suspension or a failure | The `sdkReason=` the Moto's Play Services gives for 2155, 2161, 2251, 2252, 2256, 2271 when they appear | Exported diagnostics | PENDING |

## 4f. Coverage the battery lacked (inventory of 2026-12-23)

Behaviours automated on emulators only, or not tested at all, that only the receivers can confirm. Block L of §0c.

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-DISC-1 | `cine` and `traidor` both on | Not casting | Open the chooser from Now Playing; wait 10 s; close it | Both receivers listed; discovery stops when the chooser closes | Screenshot; live log | PENDING (`theCastButtonOpensTheNativeChooserAndDiscoveryLastsOnlyWhileItIsShown`, emulator without receivers) |
| HB-Q-1 | `cine` | Casting a queue of ≥ 5, shuffle off | Shuffle on; next twice; shuffle off; next | Each «next» loads the entry the queue shows next; no local audio | Live log (`Load` seqs); screenshot of the queue | PENDING (`theEndOfATrackLoadsTheNextOneInShuffleOrder`) |
| HB-Q-2 | `cine` | Casting, playing | In the queue sheet: move an upcoming entry, remove another, «Reproducir a continuación» on a third; let the song end | The receiver keeps playing during the edits; at the end the entry the queue shows next loads | Live log; screenshot | PENDING (`aChangeThatKeepsTheRemoteEntryDoesNothing`, `playNextEntriesPlayInTheirOrderAndTheBlockFollowsTheRemoteAdvance`) |
| HB-Q-3 | `cine` | Casting, playing | Remove the entry that is playing | The next entry loads (or casting ends if there is none) | Live log | PENDING (`removingTheLoadingEntryCancelsTheLoad`; R2) |
| HB-SEEK-1 | `cine`, then `traidor` | A long MP3 or AAC (> 5 min) playing remotely | Seek forward to about 4:00, back to about 0:30, forward to the last 10 s | Audio near each target within 5 s; range requests after each seek, or none (the receiver kept the data); no `416` | Live log | PENDING (`aSeekBeyondWhatIsLoadedAsksForARangeAndPlaysFromThere`, loopback receiver) |
| HB-DOZE-1 | `traidor` | Casting a long queue; phone on battery; battery saver on | Screen off 20 min | Songs keep advancing; `device` lines and any HTTP gaps recorded | Export (H4 lines) | PENDING (H4 only logs; no automated test of delivery under Doze or battery saver) |
| HB-REG-1 | Moto only | After «Dejar de enviar» | Play locally: notification play/pause/next, lock-screen controls, a Bluetooth device if at hand | Local playback and its controls as before casting | Live log; screenshot of the notification | PENDING (`PlaybackSeamsTest`, `returningToLocalGivesUpTheForeground`) |
| HB-REG-2 | Moto only | Casting, playing | Notification controls: pause, play, next | Each reaches the receiver (`sent … Pause`, `Play`, `Load`); no local audio | Live log | PENDING (`aMediaKeyFromTheSystemReachesTheReceiver`) |
| HB-CORR-1 | `cine` | A copy of a song cut to half its size by the owner (a truncated file) | Cast it; play to where it was cut | The receiver stops or reports an error at the cut; Nezh logs `complete=false` or the receiver's error, then skips or stops by the D5 rules; no loop | Live log; export | PENDING (`aFileShorterThanItsDeclaredLengthIsLoggedAsIncomplete`) |

## 4g. Recovery after a silent reconnection and commands after FINISHED (2026-12-29)

From the 2026-12-27 incident: the Cast connection dropped and came back without the SDK telling Nezh; the receiver's FINISHED was lost, the queue stopped, and the receiver closed its application after 5 min idle (2055, `RECEIVER_APP_NOT_RUNNING`). Since 2026-12-29 (Debug installed on the Moto at 10:25, `app-debug.apk` SHA-256 `dd170ae3…96983`): every Play, Pause and Seek logs `command-result … sdk[status=…] nezh[outcome=…]`; a failed or unknown answer, or a user command on a load that played past its end, sends one `RequestStatus` (`status check: …` lines); seeks stay within the receiver's duration; D8's notice is not given for `RECEIVER_APP_NOT_RUNNING` or `CASTING_STOPPED`. Automated: AT-PLY-08, AT-PLY-07, AT-LIF-02.

| Id | Device | Preparation | Steps | Expected | Evidence | State |
|---|---|---|---|---|---|---|
| HB-FIN-1 | `cine`, then `traidor` | Casting a queue of ≥ 3; sleep timer «al final de la canción» | Let the song end (the sleep timer stops there: the receiver reports FINISHED, Nezh shows it paused at the end); then seek to about 0:30 from Now Playing | A `command-result … command=SEEK` line with the receiver's real answer. If refused: `status check` lines, then the same entry loaded again from about 0:30, paused. If accepted: record what the receiver does (plays, stays idle) and what Nezh shows. No local audio | Live log; export | PENDING (the refusal is assumed by the loopback receiver, not verified) |
| HB-FIN-2 | `cine` | Casting, repeat off, on the last entry | Let it end; then press Play; then choose another entry in the queue | The queue ends (`queue ended`), nothing loads by itself; record what Play does; choosing an entry loads it (`load seq=…`) | Live log; screenshot | PENDING |
| HB-REC-1 | `traidor` or `cine` | Casting a long queue on battery, screen off ≥ 10 min (the incident's conditions) | If the music stops between songs: turn the screen on and seek, from the notification or Now Playing | `status check: asking the receiver … after SEEK`, then the receiver's answer and either the entry loaded again from the target or the queue moving on; no 5-minute wait for 2055 | Live log; export; the time the music stopped | PENDING (opportunistic: the silent drop cannot be forced; if it does not happen, the row stays PENDING) |
| HB-REC-2 | `traidor` | Casting, playing, Nezh in the foreground | Stop the receiver from outside the phone («Ok Google, stop», or the Google Home app) | `session … ENDED, code=2055 … sdkReason=RECEIVER_APP_NOT_RUNNING` (or the reason given); with that reason no snackbar «Se perdió la conexión con el dispositivo Cast…»; local paused | Live log; screenshot | PENDING |

## 5. Needs a condition that cannot be forced today

| Id | Device | Topic | Blocked by | Expected when run | State |
|---|---|---|---|---|---|
| HB-4 | `cine` | **R2:** queue pruned while suspended, then resumed | The SDK never resumed on hardware (reconnection off; S7.3); needs P1 | «queue emptied: ending the session» or the new entry loaded | BLOCKED (4 automated tests) |
| HB-5 | `cine` | **R1:** a cover that loads late while paused | The late path did not trigger (session 5) | `Late cover in remote mode: notification update asked for` | BLOCKED (automated) |
| HB-6 | `cine` | **D7:** a cancelled start the SDK completes anyway | The SDK ended it before it started (session 11) | «a stopped session started anyway: ending it, not delivered» | BLOCKED (automated) |
| HB-7 | `cine` | **D6:** a connection ended before it started (2154) | Not produced from the UI (session 9) | Controller back to `LOCAL` | BLOCKED (automated) |
| HB-8 | — | **L3** on stock Android 14+ | No such device | Service kept while remote | BLOCKED (partly automated, API 37) |
| HB-9 | — | **F4:** HTTP 403 / PERMISSION | Android has no per-folder revoke | 403 → PERMISSION, no skip loop | BLOCKED (server side automated) |
| HB-LOG | — | Persistent copy over a whole day | None (runs alongside the others) | ≤ 2 × 256 KiB; rotation keeps `#n` order; no personal data | PENDING (automated on emulators) |

## 6. Optional observations

| Id | Device | Topic | Note |
|---|---|---|---|
| HB-12 | `traidor` | `mp3_cbr_tagged` | Not a Nezh defect so far |

## Notes

- **Launcher (2026-12-22, owner decision):** «Nezh Debug» is the only Debug launcher entry; casting is done from Now Playing. «Nezh Cast lab» and «Nezh Cast» have no icon any more. The diagnostic «Nezh Cast» screen opens over adb when needed: `adb -s ZY226PHNRB shell am start -n com.nezhlabs.nezh.debug/com.nezhlabs.nezh.castgateway.NezhCastActivity` (opening it requests Cast).
- **The snackbar (P-D8-2) reaches only a Nezh screen in the foreground and connected:** `MainActivity` connects in `onStart`; the event is not stored. Nezh in the background or on the «Nezh Cast» screen: no snackbar, by design.
- **Wi-Fi and the receiver:** on the emulators a real Wi-Fi loss broke the listening socket on API 29 but not on API 37; the Moto decides in HB-11c. The address-change case (a surviving socket on the old address) was reproduced and fixed on 2026-12-22 (`CastDeliveryAddressTest`); HB-11f checks it on hardware if a second network is at hand.
- **All Cast work built so far is in this battery.** Nothing here is physically validated yet (no row is PASS).
- **Files on the Moto for this battery (2026-12-29):** `/sdcard/NezhCastPruebas/` (authorized in «Nezh Debug»; the six test files and the playlist file), and the playlist «Nezh Cast pruebas» in «Nezh Debug».
- **Not applicable on hardware:** Release isolation (no Cast in Release) is checked on the build, not on a device: AT-REG-01 in `automated-test-matrix.md`.
