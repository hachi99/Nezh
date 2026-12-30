# Nezh Cast — Stage 6-R: B1 design (revised)

**Date:** 2026-12-18 · **Branch:** `cast-implementation`
**Status:** approved as direction. S1 passed on 2026-12-18 (§0.1); the [GATED-S1] items it validated are marked so. S2 to S5 closed by the owner; S6 done, awaiting validation. S7 and S8 not started.
**Supersedes:** `docs/cast/stage6-b1-design.md` (kept unchanged for reference).

## How to read this document

Every statement carries one tag:

| Tag | Meaning |
|---|---|
| **[APPROVED]** | Decided by the owner (Stage 0/6 answers and the Stage 6-R brief) |
| **[GATED-Sx]** | Technical choice that holds only if stage Sx validates it; if Sx fails, work stops and the owner decides |
| **[PROPOSED]** | Needs owner approval before it becomes behavior |
| **[LIMITATION]** | Known, accepted for the Debug PoC only; not approved for Release |
| **[F]** | Fact verified in source code or measured in Stages 1, 2 and 5 |
| **[A]** | Assumption to be verified (the stage that verifies it is named) |

---

## 0. What changed from Stage 6, and why

| # | Stage 6 said | Stage 6-R | Reason |
|---|---|---|---|
| 1 | A gated conversion lifecycle (artifacts, WAV/AAC feasibility F1–F4, `deliveryChoice`, Q1, Q8) | **Removed entirely.** Originals only, every format attempted, results logged. | [APPROVED] no conversion |
| 2 | Return to local "playing if it was playing" for every disconnect, with a 5 s fallback | Separate voluntary and involuntary rules. Local resumes playing only after a **confirmed** remote stop with a **reliable** position; otherwise it comes back paused. Timeouts are pending parameters, never proof that the receiver stopped. | Brief §2.B |
| 3 | `PlayNextBlockKeeper` "unchanged" | Needs an explicit remote-mode contract (§5.3) | Brief §2.F; it depends on `ExoPlayer.shuffleOrder` and on model transitions |
| 4 | `MediaSession.setPlayer` swap and idle model presented as the design | Both **[GATED-S1]**, behind a mandatory spike with a stop rule | Brief §2.D–E |
| 5 | Close in-flight connections of the previous token on track change (`closeConnectionsFor`) | Dropped. The lab behavior is kept: revoke the token, let in-flight transfers end. Closing is a hypothesis to evaluate only with S5/S7 evidence. | Brief §2.G |
| 6 | Service lifecycle: one line ("end remote mode on destroy") | A dedicated section (§7) with every case, what is a PoC limitation and what must be investigated | Brief §2.C |
| 7 | Stages S1–S8 as a table | Each stage has objective, scope, files, tests, acceptance, stop conditions and protected areas (§10) | Brief §5 |
| 8 | `CastGateway` placed in `playback/cast/` (main) | The gateway uses the Cast SDK, which is `debugImplementation` only [F]: it lives in `src/debug`. Main code depends only on a `CastLink` interface; a `src/release` stub provides "Cast unavailable". | Build correctness, discovered while ordering stages |

**Discrepancies with Stage 0 that were found in Stage 6 still stand:**
- the class is `SessionPlayer`, not `PlayerSession`;
- "end of song" uses `ExoPlayer.pauseAtEndOfMediaItems`;
- the session has 11 trusted custom commands plus 3 events;
- direct `prepare()`/`play()` call sites exist (§3.4);
- `SimpleBasePlayer` ignores shuffle order.

---

## 0.1 S1 results (2026-12-18) and the requirements they add

**Verdict: S1 passed.** Every check passed twice on API 23, 29 and 37 (`app/src/androidTest/.../castspike/`).
- `MediaSession.setPlayer` on the session thread keeps controllers connected; they get the swapped player's state, position and timeline.
- The media notification, the platform session (`dumpsys media_session`) and media keys (`input keyevent`) follow the swapped player. Notification and keys were measured on the real `PlaybackService`.
- The model `ExoPlayer` stays `STATE_IDLE` with `playWhenReady == false` and keeps `NezhShuffleOrder` through seeks, shuffle-order moves, insertions, removals and shuffle off/on.
- The controller's `QueueSnapshot` order matches the model's.
- The idle model holds no audio focus and no wake lock (positive control while playing locally).
- Swapping back restores local playback.

**[GATED-S1] items now validated:** §4 (session player swap), §5.2 (idle model as queue model), §6.2 step 2 (focus and wake lock released).

**Requirements added by S1 [F, measured]; `RemoteSessionPlayer` must meet them:**

| # | Finding | Requirement |
|---|---|---|
| R1 | Kotlin `by` delegation does not forward Java default methods, and every `Player.Listener` method is one | The listener filter implements all 37 `Player.Listener` methods explicitly |
| R2 | Media3 schedules its periodic position updates to controllers only after an `onIsPlayingChanged` from the player; getters alone left a controller extrapolating at 1x (6 s off after 12 s at a 0.5x remote clock) | Every remote state change is dispatched as events (`onPlayWhenReadyChanged`, `onIsPlayingChanged`, `onPlaybackStateChanged`, `onEvents`), never only exposed through getters |
| R3 | A controller clamps the position to the item's duration (42 000 ms showed as 19 963 ms) | The duration reported is the receiver's or the track's, consistent with the remote position; never a stale model value that contradicts it |
| R4 | An idle model that was never prepared does not offer `COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM`, and the controller silently dropped the seek | `RemoteSessionPlayer` computes its own available commands (seek when the receiver reports the media seekable) and passes **its** commands in `onAvailableCommandsChanged`, not the model's |
| R5 | `Player.nextMediaItemIndex` with `REPEAT_MODE_ONE` returns the same as with repeat off (`C.INDEX_UNSET` at the end) | §5.5 corrected: REPEAT_ONE is handled explicitly by reloading the current entry |
| R6 | In `IDLE`, `seekTo` emits `onMediaItemTransition` (reason `SEEK`) | `CurrentTrackReporter` follows the remote track unchanged. `PlayNextBlockKeeper` keeps the explicit remote trigger (§5.3), and ignores model transitions in remote mode so the block is updated exactly once. |

**Also measured:**
- `setPlayer` called on the session's thread runs synchronously (Media3 1.11.1 source). The session snapshots the new player's getters once, then applies each callback's arguments: the last callback wins.
- `cmd media_session dispatch` did not reach even the local player on the API 29 emulator; `input keyevent` works on 23, 29 and 37.
- The service stayed in the foreground for the few seconds measured after the swap. Long remote pauses are not measured (§7.2 still applies).

## 1. Summary

**[APPROVED]**
- Architecture B, B1: one remote track at a time; Nezh chooses and loads the next one.
- `NezhPlayback` and the local `ExoPlayer` + `MediaSession` stay where they are.
- The Cast SDK runs on Main.
- One logical playback session for the user.
- Nezh owns queue order, entry identity (UUID), shuffle, repeat and the play-next block.
- Never two audio outputs.
- Original files served from SAF over a temporary HTTP server, MIME from content, no conversion.
- `CastContext` only after an explicit user request.
- No permanent server, polling, periodic work or unnecessary wake locks.
- Local playback independent of Cast and Play services.
- API 23 compatible.

**Preliminary direction [APPROVED as direction; details below are PROPOSED or GATED]:**
- **`CastGateway`** (Main, Debug source set until S8): wraps the SDK; executes commands and reports events; no business logic.
- **`CastModeController`** (`NezhPlayback`): the only owner of Cast state; the state machine; B1 advancement; remote error policy.
- **`RemoteSessionPlayer`** (`NezhPlayback`, `ForwardingPlayer` over the local `ExoPlayer`): what the `MediaSession` exposes in remote mode. **[GATED-S1]**
- **`CastDelivery`:** serves originals (the lab's `CastMediaServer`, `HttpRange`, `SafOpenedMedia`, `CastFormatPolicy` moved to main).
- **Model `ExoPlayer` in `STATE_IDLE` keeps the queue in remote mode.** **[GATED-S1]**
- Generation and sequence numbers on every cross-thread message.

---

## 2. Components

```mermaid
flowchart LR
  subgraph Main["Main thread"]
    UI["Nezh UI / Debug lab entry"]
    GW["CastGateway (src/debug)\nCastContext, SessionManager,\nRemoteMediaClient"]
  end
  subgraph PB["NezhPlayback thread"]
    MS["MediaSession"]
    SP["SessionPlayer (existing, local)"]
    RSP["RemoteSessionPlayer (new, remote) [GATED-S1]"]
    EXO["ExoPlayer: local player and queue model"]
    CMC["CastModeController (new)"]
    K["Keepers"]
  end
  subgraph IO["NezhCastIo + server threads"]
    DEL["CastDelivery (new)"]
    SRV["CastMediaServer (moved from lab)"]
  end
  UI --> GW
  UI -- MediaController --> MS
  MS --> SP --> EXO
  MS -. remote mode .-> RSP --> EXO
  RSP -- transport --> CMC
  K -- listen --> EXO
  CMC -- explicit hooks --> K
  CMC -- "RemoteCommand (Handler.post)" --> GW
  GW -- "RemoteEvent (Handler.post)" --> CMC
  CMC -- "prepare(gen, seq, entry)" --> DEL
  DEL -- "DeliveryResult (Handler.post)" --> CMC
  DEL --> SRV
  GW <--> R[("Cast receiver")]
  R -- "HTTP GET/HEAD/Range" --> SRV
```

| Component | New or adapted | Thread | Responsibility | Inputs → outputs | Lifecycle | Failure handling |
|---|---|---|---|---|---|---|
| `CastLink` (interface, main) | New | — | The controller's only view of Cast | `send(RemoteCommand)`; events arrive through the controller's `Handler` | — | — |
| `CastGateway` (`src/debug`) | New (code from `CastLabController`) | Main | `CastContext` on request, discovery while the chooser is visible, session listener, `RemoteMediaClient` calls and callbacks | Commands → SDK calls; SDK callbacks → `RemoteEvent` | Lazy, app-scoped; `CastContext` is never released ([F] Stage 5) | `CastContext` failure → "Cast unavailable" to the UI; local never touched |
| Release stub (`src/release`) | New | — | `CastLink` factory returning "unavailable" | — | — | — |
| `CastModeController` | New | `NezhPlayback` | State machine (§6), transfer, advancement, seek coalescing, error policy, keeper hooks | Remote events, transport calls, model transitions, delivery results → commands, `setPlayer`, hooks | Created in `PlaybackService.onCreate`; `stop()` in `onDestroy` | Every failure ends in a defined state (§6, §8) |
| `RemoteSessionPlayer` | New [GATED-S1] | `NezhPlayback` | Remote-mode session player (§4) | Session calls → controller; controller state → listener events | Installed when entering remote, removed when leaving | — |
| `CastDelivery` | New wrapper; moved lab classes | Probe on `NezhCastIo`; server threads | Server start/stop, token per load, content-based MIME and verdict, per-token HTTP outcome | `prepare(gen, seq, entry)` → `Ready`/`Failed` | Server only during remote mode | §7.2, §8 |
| Advancement | Pure function + controller method | `NezhPlayback` | §5.5 | — | — | — |

---

## 3. Threading and concurrency contracts

### 3.1 Ownership [PROPOSED]

| Main | `NezhPlayback` | `NezhCastIo` and server threads |
|---|---|---|
| Every Cast SDK call and callback; route chooser | `ExoPlayer`, `MediaSession`, session players, `CastModeController`, keepers, queue commands | SAF open, head read, `MediaExtractor` probe, HTTP serving; never touch the player or session |

### 3.2 Messages [PROPOSED]

```kotlin
// NezhPlayback → Main
sealed interface RemoteCommand { val gen: Long }
data class Load(override val gen: Long, val seq: Long, val url: String, val mime: String,
                val meta: RemoteMeta, val startMs: Long, val autoplay: Boolean) : RemoteCommand
data class Play(override val gen: Long) : RemoteCommand
data class Pause(override val gen: Long) : RemoteCommand
data class Seek(override val gen: Long, val seq: Long, val positionMs: Long) : RemoteCommand
data class StopMedia(override val gen: Long, val seq: Long) : RemoteCommand
data class EndSession(override val gen: Long, val stopReceiverApp: Boolean) : RemoteCommand

// Main → NezhPlayback
sealed interface RemoteEvent { val gen: Long }
data class SessionStarted(override val gen: Long, val receiverModel: String?) : RemoteEvent
data class SessionStartFailed(override val gen: Long, val code: Int) : RemoteEvent
data class SessionSuspended(override val gen: Long, val reason: Int) : RemoteEvent
data class SessionResumed(override val gen: Long) : RemoteEvent
data class SessionEnded(override val gen: Long, val code: Int, val last: RemoteSnapshot?) : RemoteEvent
data class LoadResult(override val gen: Long, val seq: Long, val ok: Boolean, val statusCode: Int, val error: RemoteError?) : RemoteEvent
data class Status(override val gen: Long, val snapshot: RemoteSnapshot) : RemoteEvent

data class RemoteSnapshot(
    val seq: Long?,          // from contentId "nezh:<entryUuid>:<seq>"; null if the media is not ours
    val playerState: Int,    // MediaStatus.PLAYER_STATE_*
    val idleReason: Int,
    val positionMs: Long,    // MediaStatus.streamPosition when received
    val atElapsedMs: Long,   // SystemClock.elapsedRealtime() when received, on Main
    val playbackRate: Double,
    val durationMs: Long?,
)
data class RemoteError(val type: String?, val reason: String?, val detailedCode: Int?)
```

- **Status is push-only:** `RemoteMediaClient.Callback.onStatusUpdated` and `onMediaError`.
- **No progress listener, no timers polling the receiver.**
- **Position between updates** is estimated on `NezhPlayback` from the last snapshot.

### 3.3 Ordering and stale rejection [PROPOSED]

- **[F]** A `Handler` is FIFO per direction. Messages in opposite directions are not ordered. Every transition checks the controller's *current* state, never the state at send time.
- **`gen`:** incremented by the gateway on each session start or resume. The controller sets `activeGen` on `SessionStarted`. Events with another `gen` are dropped and logged.
  - After a session ends, `activeGen = NONE`.
  - The gateway also drops commands whose `gen` is not its live session.
- **`seq`:** incremented by the controller for each `Load`. `LoadResult`, `Status` and delivery results with another `seq` are dropped.
- **`contentId = "nezh:<entryUuid>:<seq>"`:** the UUID identifies a queue entry, not a file or track ([F] random). Never the track id, title or URI.
- **After shutdown:** `CastModeController.stop()` sets `closed`. After `playbackThread.quitSafely()`, `Handler.post` returns false ([F]); the gateway clears its handler reference when the service detaches and treats a false `post` as "controller gone".
- **No blocking:** no latch, `Future.get` or synchronous cross-thread call in new code. Waits are states plus, at most, one delayed `Handler` task each.

### 3.4 The no-simultaneous-audio invariant [APPROVED rule; mechanism PROPOSED, GATED-S1]

**Direct entry points that can start local audio today [F]:**

| Site | Call | Remote-mode route |
|---|---|---|
| `SessionCallback.insert`, empty queue (`PlaybackService.kt:643–648`) | `setMediaItem` + `prepare()` + `play()` | `Transport.playFrom(index)` |
| `insert`, ended queue (`:650–654`) | `seekToDefaultPosition` + `play()` | `Transport.playFrom(index)` |
| `playEntry` (`:770–773`) | `seekToDefaultPosition` + `prepare()` (if idle) + `play()` | `Transport.playFrom(index)` |
| `ErrorRecovery.onFailure` (`:928–929`) | `seekToNextMediaItem()` + `prepare()` | `Transport.skipToNextAfterFailure()` |
| `SleepTimerKeeper.expireIfDue` (`:332`) | `pause()` (stop, not start; routed for correctness) | `Transport.pause()` |
| `relocate` (`:374`) | `seekTo(index, position)` (no prepare: safe in `IDLE` [A, S1]) | Unchanged; controller reloads remote (§5.4) |
| `SessionKeeper.apply` (restore, `:183–189`) | `setMediaItems` + `prepare()` | Runs once at service start, before any Cast session can exist [F: restore happens in `onCreate`]. Guard: refused if remote mode is active. |
| Media3 session commands from controllers (`play`, `prepare`, `seekTo*`, `setMediaItems` + `play`) | Session player | In remote mode the session player is `RemoteSessionPlayer`, which never forwards transport to the model |
| `onTaskRemoved` (`:434–442`) | `pause()` | Reads the session player (logical) |

**Mechanism:**
1. **Construction:** the call sites above use `Transport` (§5.6); the remote implementation never touches the model's transport.
2. **Defense:** in remote mode the controller listens to the model. If the model ever reports `playWhenReady == true` or a state other than `IDLE`, it calls `stop()` and `playWhenReady = false` immediately and logs an error. A test (S5) proves no path triggers it.
3. **Order on return:** local audio may start only in `ReturningLocal`, which is entered only through the rules in §6.3. Those rules start local playback **only** after a confirmed remote stop. Otherwise local comes back paused, so a receiver that keeps playing its buffer is never doubled.

### 3.5 Race catalogue [PROPOSED]

| Race | Resolution |
|---|---|
| Next pressed while end-of-track is in flight | The model moves first (`seq++`); the old end event is stale |
| `PLAYING` status for the old track after a new `Load` | Stale (`seq`) |
| Pause during `RemoteLoading` | Recorded as logical intent; after `LoadResult` ok, `Pause` is sent (autoplay may have started) |
| The loading entry is removed by a queue command | Cancel (`seq++`, `StopMedia`); load the model's new current entry if logical `playWhenReady` |
| Session ends during `RemoteLoading` | §6.3 position rules (the load's `startMs`, unconfirmed) |
| Rapid seeks (`TrackScan`, every 200 ms) | At most one `Seek` in flight; later targets replace the pending one; sent on the next `Status` or after a short delay (one delayed task, no polling; value [PROPOSED] 300 ms) |
| Overlapping session start and resume | `gen` |
| Late HTTP requests for an old token | 404 (§7.2) |

---

## 4. Logical player and MediaSession [GATED-S1]

### 4.1 `RemoteSessionPlayer`

| API | Remote mode |
|---|---|
| Timeline, current index and item, metadata, shuffle flag, repeat | Forwarded to the model. The UI's `QueueSnapshot` walks the timeline's shuffle order ([F] `PlayerConnection.kt:75–79`), which is why `ForwardingSimpleBasePlayer` is excluded ([F] its timeline ignores shuffle order in 1.11.1). |
| `setRepeatMode` | To the model (Nezh owns repeat; never sent to the receiver) |
| Shuffle | Only through `SET_SHUFFLE` on the model, as today ([F] `NEZH_PLAYER_COMMANDS` removes the standard command) |
| `setMediaItems`/`addMediaItems`/`removeMediaItems` | To the model; the controller reacts to the resulting current entry |
| `moveMediaItem(s)` | Refused, as `SessionPlayer` |
| `play`, `pause`, `setPlayWhenReady`, `prepare`, `stop` | To the controller only |
| `seekTo(ms)` | Coalesced remote seek |
| `seekTo(index, ms)`, next, previous, `seekToDefaultPosition(index)` | Model moved (still `IDLE`), then remote load. Previous uses the model's `maxSeekToPreviousPosition` against the remote estimate. |
| Playback state, `playWhenReady`, `isPlaying`, `isLoading` | From the controller |
| `currentPosition` | Estimate from the last `RemoteSnapshot` (clamped). Media3's periodic session position update reads it ([F] S1), provided the playing state was dispatched as events (R2). No Nezh timer. |
| `duration` | Receiver's if reported; else the track index duration sent in `Load`. Must stay consistent with the position: controllers clamp the position to it (R3). |
| `playerError` | The controller's current remote error as a `PlaybackException` (§8) |
| `deviceInfo` | `PLAYBACK_TYPE_REMOTE` |
| Available commands | Computed by `RemoteSessionPlayer` (R4): the model's timeline-driven navigation commands (so `canSkipToNext` stays right), plus seek in the current item when the receiver reports it seekable, restricted by state (§4.2). Its own commands are what `onAvailableCommandsChanged` carries. |
| Listeners | Own dispatch: model callbacks for timeline, item transition, metadata, shuffle and repeat pass through, every `Player.Listener` method written out (R1); transport callbacks (`onIsPlayingChanged`, `onPlaybackStateChanged`, `onPlayWhenReadyChanged`, the deprecated `onPlayerStateChanged`/`onLoadingChanged`, `onIsLoadingChanged`, `onPlaybackSuppressionReasonChanged`, `onPlayerError*`) are filtered and replaced by the controller's events, with a matching `onEvents` (R2) |
| Title | `resolveTitle` applied, since `TitleFallback` only runs on `onTracksChanged` ([F]), which an idle model never gets |

### 4.2 Unavailable commands [PROPOSED]

- **`Connecting`/`RemoteLoading`:** play and pause are recorded as intent; seek in the current item is removed.
- **`Suspended`:** only stop and getters.
- **Changes** are dispatched through `onAvailableCommandsChanged`.
- **External controllers** keep `EXTERNAL_PLAYER_COMMANDS` ([F]), served by the same player.

### 4.3 PoC scope [APPROVED]

- **Volume:** the receiver's own volume; Nezh exposes no remote volume commands in B1. **Superseded 2026-12-22 (owner):** remote volume implemented; see `stage7-incident-investigation.md`, "Remote volume implemented".
- **Artwork:** none on the receiver in B1.
- **Metadata:** title (with file-name fallback), artist and album, as the lab sends.

---

## 5. Queue, keepers and Transport

### 5.1 Identity [F]

| Concept | Where it lives |
|---|---|
| Track id | `mediaId` |
| Queue entry | UUID in `requestMetadata.extras` (`entryId()`) |
| File | `requestMetadata.mediaUri` (SAF) |

- Duplicates are separate entries: separate loads (`seq`) and tokens.
- **Authoritative in Nezh:** queue, entry ids, current entry, shuffle flag and `NezhShuffleOrder`, repeat, play-next anchor, sleep timer, error state.
- **Reported by the receiver** (accepted only with a matching `gen`/`seq`): player state, position, duration, idle reason, `MediaError`.

### 5.2 Queue model in remote mode [GATED-S1: validated, §0.1]

- **Proposal:**
  - the model `ExoPlayer` is stopped (`STATE_IDLE`) and keeps the queue;
  - the controller moves its current entry with `seekTo(index, 0)`, **before** each `Load`;
  - queue commands keep operating on it.
- **S1 must show:** an idle `ExoPlayer` keeps `NezhShuffleOrder`; `seekTo`, `setShuffleOrder`, `nextMediaItemIndex`, `addMediaItem`/`removeMediaItems` and available commands behave; and nothing prepares or plays.
- **If S1 fails:** stop; the owner decides (no alternative queue model is designed here).

### 5.3 `PlayNextBlockKeeper` [PROPOSED adaptation]

**[F] Today** it is a `Player.Listener` on the `ExoPlayer`. On `onMediaItemTransition` it calls `playOrderOf(player)`, which reads `player.shuffleOrder as NezhShuffleOrder`, and updates `PlayNextAnchor`. It relies on ExoPlayer emitting transitions as playback advances.

**Adaptation:**
- Split it into the update logic and its trigger:
  - **local mode:** unchanged trigger (the listener) and unchanged behavior;
  - **remote mode:** the controller calls `playNextBlock.currentEntryChanged()` explicitly, right after it moves the model to the next or chosen entry and **before** `Load`. The keeper ignores model transitions while remote mode is active, so a transition the idle model may or may not emit [A, S1] cannot update it twice or not at all.
- **Play order source:** the model's `NezhShuffleOrder`, valid only if S1 confirms it survives in `IDLE`. If it does not, stop.
- **Ordering contract:** a "play next" command processed after the controller moved the model sees the updated block, because both run on `NezhPlayback` and the controller updates the block in the same task.

### 5.4 Queue changes while casting [PROPOSED]

| Change | Effect |
|---|---|
| `MOVE_ENTRY`, `ADD_TO_QUEUE`/`PLAY_NEXT` on a non-empty queue, `CLEAR_UPCOMING`, `RELOCATE_ENTRIES` for non-current entries | Model only |
| `RELOCATE_ENTRIES` for the current entry | Model updated (existing `relocate`), then reload of the current entry at the estimated position, new `seq` and token |
| Current entry removed (pruning, `keepCurrent = false`) | The controller sees a current-entry change it did not cause → loads the new current entry if logical `playWhenReady`, else stays paused there |
| `PLAY_ENTRY`, insert into an empty or ended queue, new queue from the UI | Through `Transport` / `RemoteSessionPlayer` → load |
| Queue emptied | `StopMedia`; logical `IDLE`; session and server kept, no token |
| Any change during `RemoteLoading` | Keep the load if its entry is still current; else cancel and load the current one |

### 5.5 End of track and advancement [PROPOSED]

```kotlin
/** Pure. Called on IDLE/FINISHED for currentSeq. */
fun afterRemoteTrackEnded(sleepEndOfSong: Boolean, repeatMode: Int, currentIndex: Int, nextIndex: Int): Advance = when {
    sleepEndOfSong -> Advance.StopHere                                      // mirrors pauseAtEndOfMediaItems
    repeatMode == Player.REPEAT_MODE_ONE -> Advance.LoadIndex(currentIndex) // R5: nextMediaItemIndex ignores REPEAT_ONE
    nextIndex == C.INDEX_UNSET -> Advance.QueueEnded
    else -> Advance.LoadIndex(nextIndex)                                    // model.nextMediaItemIndex: REPEAT_ALL and NezhShuffleOrder
}
```

- **`IDLE`/`INTERRUPTED`:**
  - for an old `seq`: stale;
  - for the current one: another sender took over → `RemotePaused`, no advance.
- **`IDLE`/`CANCELED`:** stopped from outside → logical `IDLE`, no advance.
- **`QueueEnded`:** logical `ENDED`; model on the last entry.

### 5.6 `Transport` [implemented in S4, local only]

```kotlin
internal interface Transport {           // NezhPlayback only (playback/PlaybackSeams.kt)
    val playWhenReady: Boolean
    fun playCurrent()                    // plays the model's current entry from the model's position
    fun skipToNextAfterFailure()
    fun pause()
}
```

- **Changed in S4:** `playFrom(index, positionMs)` became `playCurrent()`. The caller moves the model's current entry first (`setMediaItem`, `seekToDefaultPosition`), as §4.1 already requires in remote mode, then asks the transport to play it.
  - With `playFrom`, the local implementation would have added a `seekToDefaultPosition` that "insert into an empty queue" never made: an extra position discontinuity, and an extra position save.
- **Local implementation (`LocalTransport`):**
  - `playCurrent` = `if (STATE_IDLE) prepare(); play()`;
  - `skipToNextAfterFailure` = `seekToNextMediaItem(); prepare()`;
  - `pause` = `pause()`.
  - The conditional `prepare()` equals the unconditional one at the empty-queue site [F]: `ExoPlayerImpl.prepare()` returns at once unless `STATE_IDLE` (Media3 1.11.1 bytecode).
- **Remote implementation:** the controller (S5).

### 5.7 Observer and keeper matrix [PROPOSED]

| Component | Remote-mode contract | Change |
|---|---|---|
| `ErrorRecovery` | Local listener path dormant (idle model: no errors or tracks [A, S1]). The controller calls `onRemoteFailure(report)`, which uses the **same** counter, `maxConsecutiveSkips`, `stop` state, `GET_ERROR` and UI events. Skips go through `Transport`. The counter resets on `PLAYING` for the current `seq`. | Extract the skip decision into one pure function; add `onRemoteFailure` |
| `CurrentTrackReporter` | Reports the remote track: the idle model emits `onMediaItemTransition` on `seekTo` ([F] S1, R6), so it follows the controller's moves | None |
| `PlayNextBlockKeeper` | §5.3 | Adaptation |
| `SessionKeeper` | Must save the **remote** state: entry UUID = the remote entry (the model's current, moved by the controller); position = the controller's estimate through a `PositionSource`; `wasPlaying` = logical `playWhenReady`. The 10 s position timer is driven by logical `isPlaying` through a controller hook. Model events while remote never save `model.currentPosition`. Restore is refused while remote mode is active. | Inject `PositionSource`; timer hook; restore guard |
| `SleepTimerKeeper` | `At`: the existing task, with `Transport.playWhenReady`/`pause()`, so it pauses the receiver. `EndOfSong`: the controller checks it at the end of track (`StopHere`), keeps the finished entry with position = duration, paused, and calls `endOfSongReached()`, which clears the timer and notifies the UI as the local path does. | `Transport`; `endOfSongReached()` |
| `TitleFallback` | Dormant; title resolved in `RemoteSessionPlayer` | None |
| `ShuffleFromCurrentTrack` | Model shuffle change; works in `IDLE` ([F] S1: shuffle off/on made a new order from the current entry) | None |
| `SessionPlayer` | Swapped out while remote | None |
| `onTaskRemoved`/`onDestroy` | §7 | Small |

---

## 6. State machine and disconnects

### 6.1 States [PROPOSED]

```mermaid
stateDiagram-v2
  [*] --> Local
  Local --> CastRequested: user request (gateway creates CastContext)
  CastRequested --> Local: chooser closed / Cast unavailable
  CastRequested --> Connecting: route selected
  Connecting --> Local: SessionStartFailed (local untouched)
  Connecting --> Connected: SessionStarted(gen) / capture, model stop, swap player, start server
  Connected --> RemoteLoading: current entry
  Connected --> RemoteIdle: empty queue
  RemoteIdle --> RemoteLoading: play / new queue
  RemoteLoading --> RemotePlaying: LoadResult ok, PLAYING
  RemoteLoading --> RemotePaused: LoadResult ok, logical pause
  RemoteLoading --> LoadFailed: delivery or load failure
  LoadFailed --> RemoteLoading: skip allowed
  LoadFailed --> RemoteStopped: no skip (error kept)
  LoadFailed --> StoppingRemote: first load, non-file failure (transfer failure)
  RemotePlaying --> RemotePaused: pause
  RemotePaused --> RemotePlaying: play
  RemotePlaying --> TrackEnded: IDLE FINISHED(seq)
  TrackEnded --> RemoteLoading: next entry
  TrackEnded --> RemoteEnded: queue ended
  TrackEnded --> RemotePaused: sleep end of song
  RemotePlaying --> Suspended: SessionSuspended
  RemotePaused --> Suspended: SessionSuspended
  Suspended --> RemotePlaying: SessionResumed + status PLAYING
  Suspended --> RemotePaused: SessionResumed + status PAUSED
  Suspended --> ReturningLocal: SessionEnded or reconnection window elapsed
  RemotePlaying --> StoppingRemote: user stops casting
  RemotePaused --> StoppingRemote: user stops casting
  RemoteStopped --> StoppingRemote: user stops casting
  RemoteEnded --> StoppingRemote: user stops casting
  StoppingRemote --> ReturningLocal: stop confirmed, or confirmation window elapsed
  RemotePlaying --> ReturningLocal: SessionEnded (unexpected)
  ReturningLocal --> Local: model prepared at recovered entry and position; SessionPlayer back; server stopped
```

**Cleanup on every exit to `Local`:** `revokeAll()`; server stop on its own short thread; `seq++`; `activeGen = NONE`; `SessionPlayer` reinstated; remote position timer and seek task cancelled.

### 6.2 Entering remote [PROPOSED, GATED-S1]

On `SessionStarted(gen)`:
1. Capture the current entry, `model.currentPosition` and `model.playWhenReady` [APPROVED 2026-12-18, `captureOnEnter`]:
   - `READY` (or `BUFFERING`): the position and `playWhenReady` as they are.
   - `ENDED`: the last entry from position 0, **paused**. Media3 keeps `playWhenReady` true after the queue ends; that is not an intent to play again.
2. `model.playWhenReady = false`; `model.stop()` → `IDLE` ([A] S1: audio focus and wake lock released).
3. Install `RemoteSessionPlayer`.
4. Start delivery.
5. `Load(entry, pos, autoplay = captured playWhenReady)`.

Local audio stops before the receiver starts: a gap, never an overlap.

### 6.3 Returning to local: definitions and rules [APPROVED functional rule; mechanism PROPOSED]

**Definitions:**
- **Confirmed remote stop:** after Nezh asked for it, the receiver reported, for the current `gen` and `seq`, a status of `IDLE` (any reason) or `PAUSED`; or the gateway reports `SessionEnded` following our own `EndSession(stopReceiverApp = true)`, with no error code.
  - **[A, S7]:** whether the latter means "audio stopped" must be confirmed on hardware. Until then only the status counts as confirmation.
- **Reliable position:** the position carried by a non-playing status (`PAUSED`, or `IDLE` with a position) for the current `seq`. An extrapolation from a `PLAYING` status is **not** reliable once contact is lost.
- **A timeout never confirms a stop.**

**Voluntary disconnect** (user stops casting):
1. `StopMedia(gen, seq)`, then wait in `StoppingRemote` for a confirmed stop, within a confirmation window **[PENDING parameter; no value approved]**.
2. When confirmed: `EndSession(stopReceiverApp = true)`. Local resumes at the reliable position, and **plays** only if the logical `playWhenReady` was true before the request.
3. When not confirmed within the window: `EndSession(stopReceiverApp = true)` anyway. Local comes back **paused**, at the best known position (estimate, else the load's `startMs`, else 0).

**Involuntary disconnect** (suspended, ended unexpectedly, receiver gone, network lost):
1. `Suspended`: no local audio; wait for `SessionResumed` within a reconnection window **[PENDING parameter; 20 s proposed, not approved]**. On resume, the next status decides the remote state.
2. If, before contact was lost, a non-playing status for the current `seq` was received (the receiver had confirmably stopped) and the position is reliable: local may resume at it, and plays if the logical `playWhenReady` was true.
3. Otherwise (window elapsed, or `SessionEnded`, without confirmation): local comes back **paused** at the best known position.

**Connection failure** (`SessionStartFailed`): local was never touched (the model is stopped only at `SessionStarted`).

**Transfer failure** (first load fails for a non-file reason) [APPROVED 2026-12-18, `transferFailureResume`]:
- `StopMedia` + `EndSession`, then the **voluntary rules**.
- Not having received `PLAYING` does **not** count as silence: the receiver may have started playing and its `PLAYING` may never have reached the phone. A timeout, a disconnect or the absence of events prove nothing either.
- Without a confirmed stop: local comes back **paused** at the best known position (the estimate, else the load's `startMs`, which is the captured position).
- With a confirmed stop but no reliable position: **paused**.
- Only with a confirmed stop **and** a reliable position does local follow the previous `playWhenReady`.
- The controller records the load in `RemoteContact` when delivery starts, before `Load`. A server that cannot start therefore still returns to the captured position, paused (S5).

**Entry recovery, in order:**
1. The entry of the current `seq` if still in the queue.
2. Else the model's current entry.

---

## 7. Media delivery and the service lifecycle

### 7.1 `CastDelivery` contract

**Facts carried over:**
- **[F] Server** (Stages 1–2):
  - GET and HEAD of `/m/<128-bit token>` only;
  - one byte range (206), 416 for unsatisfiable ranges, the whole file (200) when there is no range;
  - 404 for unknown or revoked tokens;
  - 403 on `SecurityException` (revoked SAF permission); 404 on `FileNotFoundException`; 500 on other open failures;
  - `Connection: close`; each request opens its own SAF descriptor, closed when the request ends;
  - `complete=` logged per request; no tokens, URLs or file names in logs.
- **Validated with ExoPlayer over loopback on API 23, 29 and 37:** plays, seeks with Range, clients that leave (`complete=false`, file closed), server stop mid-transfer (files, threads and port closed).

**Requirements [APPROVED direction / PROPOSED details]:**

| Requirement | Contract |
|---|---|
| Source | The original file through SAF, read-only (`openAssetFileDescriptor(uri, "r")`). Nothing is written; no audio files are created; no conversion. |
| Token | Temporary: created for one load (`seq`), never persisted, revoked on the next load and when remote mode ends; the server and its tokens exist only in remote mode |
| MIME | `CastFormatPolicy` from the file's first bytes and the extractor (MP4 → `audio/mp4` whatever the provider says) |
| Formats | Every format is attempted, documented or not ([APPROVED]); the verdict is logged with the receiver's result |
| Range | One range per request; concurrent range requests on the same token are independent (one descriptor each) [F code]; S2 adds an explicit concurrency test |
| Late requests | A request with a revoked token gets 404 and is logged as `unknown resource`; it never reaches a file |
| Track change | `revokeAll()` then `register(new)`. In-flight transfers of the old token are **not** force-closed (lab behavior, kept). They end when the receiver closes them or the connection breaks. The server's 15 s timeout applies only to reading the request ([F] `soTimeout`); a write to a receiver that stops reading has no timeout of its own, which is a resource risk to evaluate. **Hypothesis to evaluate:** whether one live token per load is enough given the receiver's real Range pattern (late or concurrent requests for the previous track). Evidence from S5 (loopback) and S7 (hardware logs, `complete=`); no change without it. |
| Closing | Server stop closes the listening socket, open connections and SAF descriptors ([F] Stage 2) |
| Revoked permission | 403 response; the controller classifies it as PERMISSION (§8) |
| Outcome reporting | The last HTTP outcome per token (served / 403 / 404 / 500 / client gone) is readable by the controller for error classification |

### 7.2 Service lifecycle while casting

**Constraints [APPROVED]:** no permanent wake locks, no permanent service, no polling, no periodic work.

| Situation | What happens | Status |
|---|---|---|
| Remote playing, app in background | `RemoteSessionPlayer` reports playing, so Media3 keeps the service in the foreground ([A] S1: Media3 decides foreground from the session player's state). Process alive, server serving. | To verify in S1 |
| Remote playing, screen off | Process alive (foreground). Wi-Fi or CPU may sleep and starve the receiver. | **To investigate** (measurement with the receiver in S7, or Stage 3 with a PC client). Any Wi-Fi or CPU lock while remote is playing needs approval after measurement. |
| Remote paused, app in background | Media3 may take the service out of the foreground when not playing ([A] S1), and Android may then destroy the service or the process. The receiver is paused: it is silent. | **Recovery behavior pending decision** |
| Service destroyed normally (`onDestroy`) | `castMode.stop()` posts `StopMedia` + `EndSession(stopReceiverApp = true)` to Main and stops the server. **This does not prove the receiver stopped:** the process may go away before the SDK sends anything, and the receiver may keep playing what it buffered. Local playback is never started from `onDestroy`. | **Recovery behavior pending decision**; [LIMITATION] for the PoC |
| Process killed abruptly | Nothing is sent. The receiver plays its buffer, then fails when the server is gone; the receiver session ends on its own heartbeat timeout. On the next start, Nezh restores locally and paused (existing behavior). Cast resume is off ([F] lab options), so Nezh does not reattach. | [LIMITATION] for the PoC; **behavior pending decision** for Release |
| Receiver keeps playing buffered content after any of the above | Possible in every case where no confirmed stop was received. Nezh never starts local audio in these cases (§6.3), so no overlap; the user may hear the receiver for a while. | [LIMITATION]; measured in S7 |

**To investigate (S1/S7):**
- whether Media3 keeps the foreground for a remote-playing session player;
- how long a Default Media Receiver plays from its buffer after the server disappears;
- what `SessionEnded` codes look like after a normal destroy.

---

## 8. Errors and recovery [PROPOSED]

| Signal | Kind | Stage | Recovery |
|---|---|---|---|
| SAF file gone (delivery) or HTTP 404/410 for the live token | FILE | READ_FILE | Skip rules |
| SAF permission revoked (delivery) or HTTP 403 | PERMISSION | READ_FILE | Stop and report (skipping would fail the same way) |
| `MediaError` 104 `MEDIA_SRC_NOT_SUPPORTED` or 102 `MEDIA_DECODE` | FILE | DECODER | Skip rules; the verdict and the error are logged (no conversion, no retry) |
| `MediaError` 103/905 with the token's outcome 404/403 | As those rows | | As those rows |
| 103/905 with "served OK" or "no request at all" (receiver cannot reach the phone) | OTHER | OTHER | First load of the session: transfer failure (§6.3). Later: stop, keep the session, report. |
| Load failure without `MediaError` (e.g. 2100) | OTHER | OTHER | As the previous row |
| Server cannot start (no Wi-Fi IPv4, bind) | OTHER | OTHER | Transfer failure |
| `IDLE`/`INTERRUPTED` for the current `seq` | — | | `RemotePaused` (external) |
| Suspended / ended | — | | §6.3 |
| Stale callback | — | | Dropped and logged at debug level |
| Disconnect during a track transition | — | | §6.3: the loading entry, position = its `startMs` (not reliable → paused) |

**Skip rules:** exactly today's conditions ([F] `onFailure`):
- `kind == FILE`;
- logical `playWhenReady`;
- `consecutiveSkips < maxConsecutiveSkips(queueSize)`;
- a next entry exists.

They are extracted into one pure function both modes use. The `ITEM_SKIPPED`/`PLAYBACK_STOPPED` events are unchanged. The inaudible-track check has no remote equivalent; `MediaError` 102/104 cover that role.

---

## 9. Testing without a Chromecast [PROPOSED]

**Seams:**

```kotlin
internal interface CastLink { fun send(command: RemoteCommand) }
internal interface DeliveryPort {
    fun prepare(gen: Long, seq: Long, entry: MediaItem, onResult: (DeliveryResult) -> Unit)  // posted to NezhPlayback
    fun httpOutcome(seq: Long): HttpOutcome?
    fun stopAll()
}
```

**Doubles:**

| Double | Where | What it does |
|---|---|---|
| `FakeCastLink` | JVM and instrumented | Records commands. Injects session start/fail/suspend/resume/end, `LoadResult` ok/fail with any `MediaError`, `Status` snapshots (PLAYING, PAUSED, BUFFERING, `IDLE` FINISHED/INTERRUPTED/CANCELED/ERROR), positions, stale `gen`/`seq`, duplicated and reordered events. |
| `LoopbackCastLink` | Instrumented | A fake receiver playing the delivered URL with a second ExoPlayer over 127.0.0.1 (as `LoopbackReceiverTest`), reporting status and end of track. Exercises the real server, tokens, Range and timing. |
| `FakeDelivery` | JVM and instrumented | `Ready` or each failure, with delays (results after cancellation). |
| Clock | JVM and instrumented | Supplier for `elapsedRealtime` in the position estimate. |

**Matrix:**

| Area | JVM | Instrumented (API 23, 29, 37) | Physical receiver |
|---|---|---|---|
| Local regression | Existing suite | Existing playback suites, unchanged | — |
| Local → remote | Capture rules | Model idle, player swapped, first `Load` correct, **no local audio** (invariant) | Gap, latency |
| Remote → local | §6.3 rules, table-driven (confirmed/unconfirmed × reliable/unreliable × voluntary/involuntary) | Each disconnect case with `FakeCastLink` | Real codes; buffered playback after loss |
| Shuffle and repeat | `afterRemoteTrackEnded` | Advancement in `NezhShuffleOrder` order; UI `QueueSnapshot` order unchanged | — |
| Duplicates | `contentId` parse | Same track twice; stale status of the first dropped | — |
| Next/previous | Previous threshold | Through `MediaController` and the external command set; `cmd media_session` key dispatch where available | Bluetooth, lock screen |
| Queue mutations | — | Every row of §5.4 | — |
| Play-next block | Trigger rule | Remote advance updates the block once | — |
| Sleep timer | End-of-song decision | `At` pauses remote; `EndOfSong` stops after the track and clears | Long screen-off |
| Session persistence | `PositionSource` | Saved entry and position follow the remote; no stale local position; restore refused while remote | — |
| Stale callbacks | `gen`/`seq` filters | Reordered, duplicated, after `stop()`, after thread quit | — |
| Disconnect during loading / transition | — | Yes | Once each |
| Receiver disappearance | Window logic (parameterized) | Suspend → resume; suspend → end | Power off, Wi-Fi off |
| Delivery | — | Concurrent ranges, late requests, revoked permission, deleted file | Real Range pattern |
| API 23 | — | Full fake-based matrix | Not available [PENDING] |

---

## 10. Implementation stages

**Rules for every stage:**
- **Done means** the acceptance criteria are met and verified by the named tests, not that it compiles.
- **Stop** when a stop condition happens; report, do not improvise.
- **Emulators** one at a time; no Gradle while instrumented tests run; never the Moto without permission.

### S1 — Spike: session player swap and idle model (mandatory gate) — **PASSED 2026-12-18** (§0.1)

- **Objective:** validate [GATED-S1] before any production change.
- **Scope:** `androidTest` only. A test-local service or session on a test `HandlerThread` reproducing Nezh's arrangement: an `ExoPlayer` built by `buildNezhPlayer` on that thread, `NezhShuffleOrder`, a `MediaSession`, and a test `ForwardingPlayer` standing in for `RemoteSessionPlayer`.
- **Files:** new test files only.
- **Tests (instrumented, API 23, 29, 37):**
  1. A `MediaController` connects.
  2. `session.setPlayer(testForwardingPlayer)` on the session's thread: the controller stays connected (no disconnect callback) and receives the new state (playing state, position, timeline).
  3. Notification: the media notification exists and reflects the swapped player (`dumpsys notification` / `dumpsys media_session` from `UiAutomation`).
  4. External commands: `cmd media_session dispatch play|pause|next` (or `media dispatch` on API 23) reach the swapped player's overridden methods. Bluetooth: not available on emulators, deferred to S7.
  5. The model stays `STATE_IDLE` with `playWhenReady == false` through: `seekTo(index, 0)`, `setShuffleOrder`, `addMediaItem`/`removeMediaItems`, `MOVE`-style shuffle order changes; it emits (or not) `onMediaItemTransition`, recorded either way.
  6. Queue, current index, `NezhShuffleOrder`, `nextMediaItemIndex` under each repeat mode, and the controller's timeline shuffle order (as `QueueSnapshot` reads it) stay correct and usable.
  7. The overridden `getCurrentPosition` is what controllers see (Media3 periodic updates); Media3 keeps the service foreground while the swapped player reports playing (if measurable in the spike harness).
  8. Swap back to the original player: the controller sees local state; `prepare()`/`play()` work; no inconsistent state.
  9. Audio focus and wake lock are not held by the idle model.
- **Acceptance:** 1–9 pass on API 29 and 37. On API 23, with any API-specific failure documented and judged by the owner.
- **Stop if:** the controller has to reconnect; the swap is refused; the idle model loses the shuffle order or starts playing; notification or external commands do not follow the swap. Report, propose nothing new without authorization.
- **Do not modify:** any file in `src/main`.

### S2 — Delivery into production code — **DONE 2026-12-18** (closed by the owner)

- **Objective:** `CastDelivery`'s building blocks available to main code, with no Cast SDK.
- **Scope:** move `CastMediaServer`, `HttpRange`, `SafOpenedMedia`, `CastFormatPolicy` (and `containerOf`/`readHead`/`audioStreams`) from `src/debug/.../castlab` to `src/main/.../playback/cast`. Move their tests to `src/test`/`src/androidTest`. The lab imports them.
- **Tests:** existing 32 JVM tests and `SafMediaTest`/`LoopbackReceiverTest` green on 23/29/37; new tests for concurrent ranges on one token and late requests after revoke; release build contains the classes but no Cast SDK (manifest, classpath check as done for the lab).
- **Acceptance:** identical behavior (same tests, same logs); Release APK has no Cast SDK and no network security config; lint adds nothing.
- **Stop if:** moving requires behavior changes, or Release would need the SDK.
- **Do not modify:** playback classes; the lab's behavior.

### S3 — Pure core — **DONE 2026-12-18** (closed by the owner)

- **Objective:** every rule as a pure, JVM-tested function.
- **Scope:** new files in `playback/cast/`:
  - state transitions;
  - `gen`/`seq` filter;
  - §6.3 rules (confirmed/reliable);
  - `afterRemoteTrackEnded`;
  - skip decision (an extracted copy of today's conditions, not yet wired);
  - position estimate;
  - remote error classification;
  - seek coalescing decision.
- **Tests:** JVM, table-driven, including the full §6.3 matrix.
- **Acceptance:** every rule in §§3.5, 5.5, 6.3 and 8 has a failing-first test that now passes.
- **Stop if:** a rule cannot be expressed without SDK or Android types (design gap).
- **Do not modify:** existing classes.
- **Result:**
  - **Files** (`playback/cast/`): `RemoteIdentity.kt`, `RemoteStatus.kt`, `LocalReturn.kt`, `RemoteTrackRules.kt`, `SeekCoalescing.kt`, `RemoteFailures.kt`, `CastModeState.kt`, each with a JVM test.
  - **Tests:** 55 new JVM tests. 54 failed first with `NotImplementedError`; the constructor check passed from the start. 19 hand mutations of the rules were each caught.
  - **Review (2026-12-18):**
    - `captureOnEnter` and `transferFailureResume` were corrected to the approved rules (§6.2, §6.3).
    - `RemoteContact.playingSeen` was removed: it only served the rejected "no PLAYING = silence" rule.
    - `LocalReturnTest` went from 12 to 18 tests. The ENDED test failed on its assertion and the transfer-failure tests on `NotImplementedError` before the fix.
  - **Types:** only Media3 constants (`C`, `Player`) and the existing `PlaybackErrorKind`/`PlaybackErrorStage` are used. No Cast SDK or Android types: no stop condition happened.
- **Implementation details decided in S3 (owner to confirm):**
  - The receiver's state and idle reason are Nezh enums (`ReceiverState`, `IdleReason`); the gateway maps the SDK's ints (S6).
  - `RemoteSnapshot.positionMs` is nullable, to express "IDLE with a position" (§6.3).
  - A start or resume is adopted only with a `gen` newer than every `gen` seen, which resolves the overlap race (§3.5).
  - The remote classification lives in `RemoteFailures.kt`, not `PlaybackErrors.kt` (§11), so no existing class changed.
  - Confirmed stop with no reliable position (IDLE without a position): local comes back paused at the best known position. Local plays only with both a confirmed stop and a reliable position. **[APPROVED 2026-12-18]**
  - State machine edges that the §6.1 diagram leaves implicit but the text requires, each tested:
    - a new load from any session state;
    - the queue emptied from any session state;
    - a media error while playing or paused;
    - suspension and session end from any session state;
    - stop casting from any session state, suspended included;
    - after a resume, a receiver neither playing nor paused becomes `REMOTE_IDLE`.
  - **§8 gaps, classified OTHER:** `MediaError` codes the table does not name (e.g. 100, 999), HTTP 500 and a receiver that left mid-transfer. A load failure without `MediaError` does not consult the HTTP outcome, as written in §8.
- **Resolved (owner, 2026-12-18):** a cast started while the local queue had **ended** loads the last entry from 0, paused (§6.2).

### S4 — Seams, local implementation only — **DONE 2026-12-18** (closed by the owner)

- **Objective:** `Transport`, `PositionSource`, the extracted skip decision and the play-next trigger split, with **no** behavior change.
- **Scope:** `PlaybackService` call sites listed in §3.4; `ErrorRecovery` uses the S3 skip function; `SessionKeeper` reads `PositionSource` (local: the model); `SleepTimerKeeper` uses `Transport`; `PlayNextBlockKeeper` update logic callable explicitly.
- **Tests:** the existing playback, session-persistence, queue, sleep-timer and error suites on API 29 and 37 (plus targeted API 23 runs), unchanged and green; JVM suite green.
- **Acceptance:** zero test changes needed; identical logs for the existing scenarios.
- **Stop if:** any existing test needs changing, or a seam requires touching queue algorithms, `NezhShuffleOrder`, `PlayNextAnchor` or persistence.
- **Do not modify:** queue algorithms, shuffle, persistence schema, `buildNezhPlayer`, renderers.
- **Result:**
  - **New:** `playback/PlaybackSeams.kt` (`Transport`, `LocalTransport`, `PositionSource`, `LocalPositionSource`) and the instrumented `PlaybackSeamsTest` (5 tests; exact player calls and values).
  - **Changed:** `PlaybackService.kt` only.
    - `insert` (empty and ended queue) and `playEntry` call `transport.playCurrent()`; `ErrorRecovery` calls `transport.skipToNextAfterFailure()`; the sleep timer calls `transport.pause()`.
    - `SessionKeeper` reads entry, position and play intent from `positionSource`.
    - `ErrorRecovery` decides with `canSkipAfterFailure` (S3).
    - `PlayNextBlockKeeper.currentEntryChanged()` is the explicit trigger; locally the transition listener calls it, once.
    - No listener, timer, log line, restore guard or remote code added. The transports are fixed to the local ones.
  - **Skip decision vs `ErrorRecovery`:** the same four conditions, in the same order. The only difference is evaluation: the function receives its arguments already computed, so `playWhenReady`, `mediaItemCount` and `hasNextMediaItem()` are read even for a non-FILE error. They are side-effect-free getters; no behavior change.
  - **Tests:** no existing test changed.
    - JVM 670/0. `assembleDebug`, `assembleDebugAndroidTest`, `assembleRelease`, `lintVitalRelease` pass; `lintDebug` unchanged (12 pre-existing errors, 49 warnings).
    - Playback package: 178/178 on API 37 and 29. Spike S1: 5/5 on 37 and 29. UI playback tests: 49/49 on API 29.
    - API 23: 173/178. `PlaybackSessionRestoreTest.theWholeSession…` failed once with "the service stops" and passed when rerun alone.
    - The other 4 failures (`FormatCompatibilityTest.formatMatrix`, `NowPlayingDataTest`, both `UnicodePlaybackTest` tests) all concern FLAC: no FLAC plays and no tags are read, without a player error. A build **without** S4 (HEAD `PlaybackService`, no seams), run on the same emulator, fails the same 4 tests with the same messages and the same 13 files. This is a pre-existing limitation of the `Nezh_API_23` image, not S4.
  - **Not verified:** "identical logs" was not checked by capture; no log statement was added, removed or changed.

### S5 — Remote mode with fakes — **DONE 2026-12-18** (closed by the owner)

- **Objective:** remote mode end to end without the SDK.
- **Scope:** `CastModeController`, `RemoteSessionPlayer`, `CastDelivery`, `CastLink`, `FakeCastLink`, `LoopbackCastLink`; wiring in `PlaybackService.onCreate/onDestroy/onTaskRemoved` behind a `CastLink` that is null in normal runs (no Cast object exists unless remote mode is entered).
- **Tests:** the §9 instrumented matrix on 23/29/37; the no-simultaneous-audio invariant test; existing local suites again.
- **Acceptance:** every row of the §9 instrumented column passes; local suites unchanged and green.
- **Stop if:** the invariant can be violated; local behavior changes; a keeper needs more than the §5.7 contract.
- **Do not modify:** local playback paths beyond S4's seams.
- **Owner decisions taken before implementing (2026-12-18):**
  1. The three waits (P1 reconnection, P2 stop confirmation, seek settle) are parameters of `CastSessionConfig` with **no production value**. Tests pass their own; S5 has no production caller; S6/S7 decide the values.
  2. Sessions reach the service through an app-scoped `CastModeHub` (`NezhApplication.castMode`). The service attaches its controller in `onCreate` and detaches it in `onDestroy`; S6's gateway will use the same hub.
  3. `Transport.isEnded` is the logical end. Inserting into a finished queue asks it; locally it is exactly the player's `STATE_ENDED`.
  4. Both sleep-timer rules apply remotely: a play after a deadline passed while paused cancels the timer (`playStarted()`), and end of song is reported by the controller (`endOfSongReached()`).
- **Result:**
  - **New (main, `playback/cast/`):**
    - `RemoteMessages.kt`: commands, events, `CastLink`, `CastSessionConfig`;
    - `CastDelivery.kt`: `DeliveryPort` and the real delivery on `CastMediaServer`;
    - `RemoteSessionPlayer.kt`;
    - `CastModeController.kt`, with the `CastHost` interface;
    - `CastModeHub.kt`.
  - **Changed (main):**
    - `PlaybackService.kt`:
      - the `CastSeams` host;
      - the controller is created idle;
      - local seams are kept for the return;
      - play-next `explicitOnly`;
      - `SessionKeeper` restore guard, save timer from `PositionSource.isPlaying` and `remoteStateChanged()`;
      - sleep timer `stopsAtEndOfSong`, `endOfSongReached()` and `playStarted()`;
      - `ErrorRecovery` `onRemoteFailure`, `onRemotePlaying`, `Stop.Remote`;
      - insert uses `transport.isEnded`.
    - `PlaybackSeams.kt`: `Transport.isEnded`, `PositionSource.isPlaying`.
    - `CastMediaServer.kt`: `ServedMedia.onOutcome`; responses unchanged.
    - `NezhApplication.kt`: `castMode`.
  - **New (androidTest, `playback/cast/`):**
    - `CastFakes.kt`: `FakeClock`, `FakeCastLink`, `FakeDelivery`;
    - `LoopbackCastLink.kt`;
    - `RemoteModeHarness.kt`: watches the invariant in every test;
    - `CastRemoteModeTest.kt` (28 tests) and `CastLoopbackTest.kt` (2 tests).
  - **Deviations from this document:**
    - **Events and commands:**
      - `MediaFailed(gen, seq, error)` was added to §3.2 for a receiver error after `LoadResult`.
      - `SessionStarted` has no receiver model.
      - `Load` carries its `contentId`.
    - **`RemoteSessionPlayer`:**
      - `duration` is the receiver's only: queue items carry no track duration (§4.1).
      - `REMOTE_IDLE` with entries shows `STATE_READY`: logical idle, and play loads the current entry.
    - **Controller behavior:**
      - A Play or Pause not yet acknowledged makes an older contrary status be ignored.
      - After a resume, the state waits for the next status (§6.1 `Resumed(receiver)`).
      - §5.4 "hold" stops the old media (`StopMedia`) and goes to `REMOTE_IDLE`.
      - A seek before the receiver can seek reloads the entry at that position.
    - **Play-next trigger:** in remote mode, `PlayNextBlockKeeper` ignores model transitions. The controller's model listener (registered only in remote mode) is the single explicit trigger, before `SessionKeeper`'s save of the same event.
    - **Return order:** `returnLocal` moves to `LOCAL` before the local player is prepared and played.
- **Not covered by S5 (fakes cannot prove it):** see §12 and S7. In particular:
  - what a real receiver sends as a confirmed stop, and `SessionEnded` after `EndSession`;
  - the receiver's Range pattern;
  - whether it reports media as seekable;
  - screen-off, foreground while paused, and process death;
  - Bluetooth.
  - Restoring while remote is guarded but not exercised: restore happens only at service start, before any session can exist.

### S6 — Real gateway in Debug — **DONE 2026-12-18, closing correction 2026-12-19** (closed by the owner, 2026-12-19)

- **Objective:** the real SDK behind `CastLink`, Debug only.
- **Scope:**
  - `CastGateway` in `src/debug`;
  - a `src/release` stub (Cast unavailable);
  - a Debug-only entry point: the lab screen gains "cast the current queue" and "stop casting", so no product UI is decided;
  - `OPTIONS_PROVIDER_CLASS_NAME` as in the lab.
- **Tests without a receiver (emulators 23/29/37):**
  - `CastContext` lazy, only on request;
  - discovery only while the chooser is visible;
  - no Play services → "Cast unavailable" and local untouched;
  - cleanup as in Stage 5 (threads, wake locks, jobs, alarms);
  - S5 suites still green with the fake link;
  - Release build without the SDK.
- **Acceptance:** the above pass. A real session is **not** required to close S6.
- **Stop if:** the gateway needs logic beyond executing and reporting, or Release needs the SDK.
- **Do not modify:** controller rules (S3) without a test-first change.
- **Owner decisions taken before implementing (2026-12-18):**
  1. The waits of a real Debug session are 20 s (reconnection, P1), 5 s (stop confirmation, P2) and 300 ms (seek settle). They are one Debug-only constant, `DebugCastTimings`, provisional until S7 measures them. Release has none.
  2. The entry point is a **new** Debug activity, «Nezh Cast» (`NezhCastActivity`), not the lab. The lab and its tests are unchanged; the two must not be used at the same time, because both listen to Cast sessions.
- **Result:**
  - **New (`src/debug/.../castgateway/`):**
    - `CastTranslation.kt`: SDK values in Nezh terms, parsed once;
    - `GatewayCore.kt`: the gateway without the SDK, with `gen` numbering, stale-command dropping and event delivery;
    - `CastGateway.kt`: `CastContext` on request, the native chooser, session and media callbacks, and `DebugCastTimings`;
    - `NezhCastActivity.kt`;
    - `res/values/themes_nezhcast.xml`, and strings in `values` and `values-es`;
    - the activity entry in the debug manifest.
  - **Changed:** nothing in `src/main` (no S5 rule touched).
  - **Tests:**
    - `testDebug`: `CastTranslationTest` (7), `GatewayCoreTest` (10);
    - `test`: `MainCodeHasNoCastSdkTest`, which keeps `src/main` free of the SDK, the gateway, the lab, the options provider and any network config;
    - `androidTest`: `CastGatewayTest` (5).
  - **How the gateway reaches S5:** route chosen → `onSessionStarting` → `CastModeHub.connect(config)` → the controller waits (`CONNECTING`) → `onSessionStarted` → `SessionStarted(gen)`.
    - Commands come back through `CastLink.send`, posted to the main thread and dropped unless their `gen` is live.
    - Without an attached playback service, the session is ended and the problem shown.
- **Deviations from this document:**
  - **No `src/release` stub.** Main code never names a gateway; only Debug code calls `CastModeHub.connect`, so Release has no Cast caller at all. Verified on the Release APK: 0 references to the SDK, the gateway, the lab, mediarouter or `CastContext`.
  - ~~The native chooser is `MediaRouteChooserDialogFragment`.~~ Corrected on 2026-12-19: the entry point is the native `MediaRouteButton` (see "Closing correction"). `MediaRouteButton` extends `View`; it needs no AppCompat at compile time.
    - AppCompat comes at runtime through the SDK, and mediarouter's button and dialogs read AppCompat attributes from the activity theme, hence `Theme.NezhCast` (this activity only).
    - The SDK brings `androidx.mediarouter` 1.8.0-beta01, a beta.
  - **IDLE positions:** an IDLE status keeps its position only when positive (`CastTranslation`). What a real receiver reports after a stop is S7's to measure.
- **Measured on the emulators (no receiver):**
  - Google Play services let `CastContext` start on API 23, 29 and 37.
  - The native chooser opened and closed on all three.
  - Without an AppCompat theme the chooser crashed (`MediaRouterThemeHelper`: "background can not be translucent"); `Theme.NezhCast` fixed it.
- **Found while testing (not caused by S6, which changes nothing in `src/main`):**
  - **Intermittent crash, API 29, once in 4 runs of the cast package:** `startForegroundService() did not then call startForeground()`.
    - Media3 had asked to put the service in the foreground right after a test returned to local playback.
    - 25 ms later the test isolation listener (`PlaybackSessionIsolation`) stopped the service; the system logged "Bringing down service while still waiting for start foreground".
    - Three later runs of the 40 cast tests were clean.
    - It is a race between the test infrastructure's `stopService` and Media3's foreground start. Nezh itself stops the service only from `onTaskRemoved` when nothing plays.
    - Why Media3 asked for the foreground on a return that leaves local paused is not proven; to be looked at with S7's real sessions.
  - **`PlaybackSessionRestoreTest.theWholeSession…` ("the service stops")** failed on API 29 as well, alternating with a build without S5 and S6 in the same emulator session: 4 of 6 failed with each build. Pre-existing, environment-related.
- **Limitations needing S7 (real receiver):**
  - every session callback's real order and codes;
  - load results and `MediaError`s;
  - the confirmed-stop status;
  - Range requests;
  - suspension and resume;
  - screen-off and process death;
  - the three waits.
  - Discovery is the chooser's own, while it is shown; the test checks the chooser's visibility, not the platform's discovery state, which has no public query.

- **Closing correction (2026-12-19, owner request after the S6 audit):**
  - **Entry point:** «Nezh Cast» shows the native `MediaRouteButton` (Compose `AndroidView`) once Cast is ready. Its dialog factory (`CastGateway.ChooserFactory`) makes the native chooser (`VisibleChooser`, observed by the screen and tests); the connected-route dialog is the library's own. Opening «Nezh Cast» is the user's request for Cast (`CastGateway.requestCast()`), because the button needs Cast's route selector; Nezh's own screens and `PlaybackService` still create nothing of Cast.
  - **Independence from the lab:**
    - `CastLabController.lanAddress` was a stateless helper reached across packages. Nezh Cast now has its own `lanIpv4Address()` (`LanAddress.kt`, same rule, failures logged).
    - `CastLabOptionsProvider` stays the app's provider (**accepted by the owner, 2026-12-19**): the SDK reads one `OPTIONS_PROVIDER_CLASS_NAME` per app, so both screens share it (stateless, no lab initialization involved). Nezh Cast no longer trusts it blindly: `NezhCastRequirements` checks, when `CastContext` is ready, the Default Media Receiver, the SDK media session and notification off, no reconnection service and no resumed saved session; if one is broken, Cast stays unavailable and says which.
    - The lab, its manifest entries and `CastLabLifecycleTest` are unchanged.
  - **Localization:** availability, session phases and problems are values (`SessionView`, `GatewayProblem`); the screen turns them into strings in `src/debug/res/values` and `values-es`. SDK codes, exception class names and option names are technical and not translated. `DebugStringResourcesTest` (testDebug) checks the Debug strings exist in both languages with the same arguments.
  - **Lifecycle tests added (`CastGatewayTest`, now 9):** the button opens the native chooser and discovery lasts only while it is shown; closing «Nezh Cast» leaves no wake lock, no new job or alarm and no Cast thread of Nezh's; a recreation keeps one gateway and restores the chooser once; asking for Cast again (every screen creation) starts it once, and "unavailable" stays so in the process; the shared options suit Nezh Cast. JVM: `NezhCastRequirementsTest` (4), `DebugStringResourcesTest` (1); `GatewayCoreTest` asserts the typed problems.
  - **Results:** JVM 693/0; `assembleDebug`, `assembleDebugAndroidTest`, `assembleRelease`, `lintVitalRelease` OK; `lintDebug` 12/49 unchanged. `castgateway` 9/9, startup check in a fresh process 1/1, lab 2/2 on API 37, 29 and 23. Release APK: 0 references to GMS, gateway, lab, mediarouter, `CastContext`, `NezhCastActivity`; same permissions as Debug.
  - **Earlier failures, compared with a build of the last commit without any Cast code, alternating on the same emulator:**
    - `startForegroundService() did not then call startForeground()` (API 29): the baseline crashed the same way in `QueueMoveTest` (1 of 5; current 0 of 5), and the current build once in a full `playback` run. Cause seen in logcat: a test starts playback, Media3 asks for the foreground, and 17 ms later `PlaybackSessionIsolation` stops the service for the next test while the system was throttling the app's notifications. Pre-existing test-infrastructure race on API 29; not Cast.
    - `PlaybackSessionRestoreTest` ("the service stops"): baseline 1 of 4 and current 0 of 4 on API 29; baseline 1 of 3 and current 2 of 3 on API 23. Pre-existing intermittent.
    - `QueueDragUiTest` (API 29): baseline 0 of 3, current 1 of 3; passed in the UI suite. Known intermittent; no code it uses changed.
    - New in this run: the S1 spike's `theNotificationAndMediaKeysFollowTheSwappedPlayer` failed 4 of 12 runs on API 37 (notification label not updated within 5 s); 5/5 on 29 and 23. Not compared with the baseline (the spike is not in it); no code it uses changed.
    - `CastMediaServerTest.aLateRequestForARevokedTokenOpensNoFile` (JVM) failed once in a full run, 8/8 alone: the server writes the 404 before it logs it, and the test reads the log right after the response. A race in the S2 test; not changed.

### S7 — Hardware validation (Chromecast or Google TV)

- **Objective:** confirm the assumptions only hardware can confirm.
- **Scope:**
  - sessions (start, end, suspend, resume, codes);
  - load, play, pause, seek, stop, next, previous;
  - per-format results (MP3, AAC/MP4, FLAC, ALAC, WAV);
  - the receiver's Range pattern and late requests;
  - the confirmed-stop definition (§6.3);
  - buffered playback after loss;
  - external controls and Bluetooth;
  - screen-off behavior;
  - process-death behavior.
- **Tests:** Moto + receiver, live `logcat -s NezhCast` (owner's permission per session).
- **Acceptance:** a written report; every [A]/[GATED] item touching hardware resolved or escalated.
- **Stop if:** simultaneous audio is observed in any scenario.

### S8 — Release enablement

- **Preconditions (mandatory):**
  - license review of `play-services-cast-framework` (proprietary);
  - inspection of its telemetry (`datatransport`) against Nezh's privacy principles;
  - S7 validation judged sufficient;
  - UI entry point decided.
- **Scope:** dependency in Release, manifest, options provider, UI.
- **Not started without explicit approval.**
- **Deferred (owner decision, 2026-12-21):**
  - not authorized, because the SDK's analytics are not accepted (Q2);
  - Release keeps excluding the Cast SDK;
  - Debug keeps it provisionally, with its telemetry under investigation.

  See `s8-preconditions.md`.

---

## 11. Production classes affected

| Class | Stage | Change |
|---|---|---|
| `PlaybackService` | S4, S5 | `Transport` at the §3.4 sites; `ErrorRecovery` shared decision and `onRemoteFailure`; `SessionKeeper` `PositionSource`, timer hook and restore guard; `SleepTimerKeeper` `Transport` and `endOfSongReached()`; `PlayNextBlockKeeper` explicit trigger; wiring in `onCreate/onDestroy/onTaskRemoved` |
| `PlaybackErrors.kt` | S3 | Remote classification next to `classifyPlaybackError` |
| New `playback/cast/` | S2, S3, S5 | Delivery (moved), pure core, controller, remote session player, ports |
| `src/debug` | S6 | `CastGateway`, lab entry point |
| `src/release` | S6 | `CastLink` stub |
| `NezhApplication` | S6 | Lazy gateway access through the variant-specific factory |

**Untouched:** `NezhShuffleOrder`, `QueueMoves`/`PlayNextAnchor`, `PlaybackSessionStore`, Room, `buildNezhPlayer`, `NezhRenderersFactory`, the ALAC decoder, `SessionPlayer`, `PlayerConnection` (until a UI decision).

---

## 12. Risks, limitations and pending decisions

### Risks

1. **S1 fails** (session player swap or idle model): the architecture's core changes. Stop and decide.
2. **Listener filtering** in `RemoteSessionPlayer` leaves controllers with stale state.
3. **The confirmed-stop signal** may not exist as assumed on real receivers (S7).
4. **Process and service lifetime** while remote is paused or after destroy (§7.2).
5. **Screen-off starvation** of the receiver (unmeasured).
6. **Gaps between tracks in B1** (unmeasured).
7. **Formats:** undocumented ones will often fail; the user sees skips and reports. Accepted behavior: no conversion.

### Known limitations for the PoC [LIMITATION]

- Process death or service destruction may leave the receiver playing its buffer.
- No Cast resume after process death.
- API 23 covered by emulators only.
- No remote volume control by Nezh; no artwork on the receiver.

### Pending decisions (not decided by this document)

| # | Decision |
|---|---|
| P1 | Reconnection window for involuntary disconnects (20 s proposed). **Postponed (owner, 2026-12-20):** with the SDK's reconnection off, a suspended session ends at once or within 64 ms, and a resume never happens (S7.3), so there is no effective window to validate. The Debug constant stays at 20 s and only bounds the suspended state. No new reconnection is implemented |
| P2 | Confirmation window for voluntary stop. **Decided (owner, 2026-12-20): 2 s.** Confirmations measured at 62–88 ms on `cine` (S7.1, sessions 1 and 4). Applied in `DebugCastTimings.STOP_CONFIRMATION_WINDOW_MS`, Debug only; Release has no value until S8 |
| P3 | Recovery behavior after a normal service destruction |
| P4 | Behavior after an abrupt process death (for Release) |
| P5 | License review of the Cast SDK (mandatory before Release) |
| P6 | Telemetry inspection and privacy compatibility (mandatory before Release) |
| P7 | Final volume behavior |
| P8 | Remote artwork |
| P9 | Cast entry point in the product UI |
| P10 | Physical API 23 coverage |
| P11 | Seek coalescing delay. **Decided (owner, 2026-12-20): 300 ms**, current behavior kept. A human burst on the seek bar is 0.6–0.8 s apart and the bar seeks only on release, so the coalescing rarely acts (S7.1) |
| P12 | Wi-Fi or CPU lock while remote is playing, only if measurements show it is needed |

## Cast UI from Now Playing, steps 3–5 (Debug only, 2026-12-21)

Owner-authorized. It follows the UI proposal of the 2026-12-21 audit (steps 1–2: `stage7-incident-investigation.md`, "Automated batch: T1, T2 and Cast UI steps 1–2"). Owner decisions for this batch: the chooser's own screen may be registered in the Debug manifest; Now Playing's slot may receive the playback state.

**What the user can now do from Now Playing (Debug):**
- **Tap the Cast button without a session:** the native chooser opens over Now Playing (step 3). The first tap is the user's request for Cast: it creates `CastContext`; discovery lasts while the chooser is shown. Cancelling returns to Now Playing with no session.
- **Choose a receiver:** the session starts through the existing gateway and controller, exactly as from «Nezh Cast»; the button shows «Connecting», then «Connected».
- **Tap with a session (or with Cast unavailable):** Nezh's sheet (step 4) shows the receiver's model (its name is not kept, on purpose), the status (connecting, playing or paused on the receiver, reconnecting, stopping, or why Cast is unavailable), «Stop casting» and «Close».
- **«Stop casting»:** calls `CastGateway.stopCasting()`, as «Nezh Cast» does (D2 and D7 rules unchanged). It acts once; the sheet shows «Stopping» and closes by itself when the session ends. Any end (voluntary, involuntary, failed start) closes it.

**How (no new architecture):**
- `main`: Now Playing's slot is `castButton: (@Composable (PlaybackUiState) -> Unit)?`, given the playback state it already has (owner-approved signature change; no Cast reference; no playback change). Release still returns `null`.
- Debug, `castgateway/`:
  - `NezhCastChooserActivity` (new): a see-through `FragmentActivity` (`Theme.NezhCast.Chooser`, not exported) that only shows `CastGateway.VisibleChooser`. Now Playing's activity is paused, not stopped, so its player connection stays. It uses `CastGateway.whenReady`; it closes with the chooser, when Cast is unavailable, or on Back while Cast starts; a recreation keeps one chooser.
  - `CastNowPlayingButton.kt`: `castButtonState` (now also `STOPPING`, for the gateway's `ENDING`), `castTap` and `castSheetStatus` (pure, JVM-tested); `CastControl` (the button and sheet for a given gateway state); `CastNowPlayingButton` reads the gateway only if it exists, again on each resume; a tap asks for the chooser screen once until Now Playing is back.
  - `NezhCastActivity.problemText` became `internal` (reused by the sheet).
- Resources (Debug): strings in English and Spanish, the chooser theme, the activity in the Debug manifest.
- Not changed: `PlaybackService`, the Cast Core (`playback/cast/`), `CastGateway`, `GatewayCore`, the state machine, Gradle, the Release manifest.

**«Nezh Cast» keeps:** the diagnostic view (availability, session phase with its code, receiver model, the gateway's problems) and the native `MediaRouteButton` with the library's connected-route dialog. It is not needed for the usual flow.

**Step 5, theme review** (emulator API 29, `CastUiScreenshotTest`; captures in `app/build/uis/shots/`):
- The button and the sheet follow Nezh's theme (AMOLED and Light captured).
- The native chooser is AppCompat (`Theme.NezhCast`, system day/night): a light dialog over AMOLED black. Matching it to Nezh's in-app theme is not done; it would be an owner decision.

**Automated tests (no receiver; not a physical validation):**
- **JVM 744/0:** `CastButtonStateTest` (states, taps, sheet status, stop) and `CastStringsTest` (Debug Cast texts in both languages, same arguments).
- **`CastNowPlayingButtonTest`** (Compose, 7): states, 48 dp, click action; showing it creates no gateway; a tap without a session opens the chooser screen once (double tap) and creates nothing of Cast; with a session, the sheet, not the chooser; the sheet follows play/pause, stops once, closes on an end and on a failed start; a new session can stop again; unavailable explains why, with no stop.
- **`NezhCastChooserTest`** (2): the chooser shows (Cast requested), Back cancels it, the screen closes, no session starts; a recreation keeps one chooser and it still closes the screen.
- **Also run:** `CastGatewayTest` (12, with `usingNezhCreatesNothingOfCast`), `NowPlayingHeaderButtonTest`, `NowPlayingLandscapeTest`, `RecreationStateUiTest`.
- **Results:** API 29 38/38 and 9/9; API 23 38/38 and 9/9; API 37 14/14 and 2/2 (chooser and gateway only: Compose rule tests do not run there). A first run caught the button at 40 dp (Material's `IconButton`); it was fixed to 48 dp before these results.
- **Release:** no Cast SDK, `castgateway`, `mediarouter`, chooser screen, Cast strings or icons. `lintVitalRelease` OK; `lintDebug` has only its 12 known errors, none in these files.

**Pending:**
- Physical: HB-UI (`hardware-battery.md`), with HB-10 and HB-11. Step 6 is HB-UI.
- Not automated (no receiver on emulators): choosing a receiver, the sheet with a real session, the chooser's device list.
- The sheet shows the player's play/pause; it has no "loading" (the player state the UI gets offers none).
- Q2 (SDK telemetry) unchanged: more Debug Cast use means more SDK sessions.
