# Nezh Cast — Stage 6: B1 detailed design (custom remote adapter, one remote track at a time)

**Date:** 2026-12-18 · **Branch:** `cast-implementation` · **Status:** design only, awaiting approval.

**Sources read for this design**
- `PlaybackService.kt` (complete), `NezhPlayer.kt`, `PlaybackErrors.kt`, `SleepTimer.kt`, `NezhShuffleOrder.kt`, `QueueMoves.kt` (`PlayNextAnchor`), `CurrentTrackReporter.kt`, `PlayerConnection.kt` (state, `QueueSnapshot`).
- The Cast lab: `castlab/*`, including `CastFormatPolicy`, `CastMediaServer`, `HttpRange` and `SafMedia`.
- Media3 1.11.1 sources: `ForwardingSimpleBasePlayer`, `SimpleBasePlayer`, `RemoteCastPlayer`, `CastPlayerImpl`.
- The Stage 0 audit.

**Tags**
- **[F] Fact:** verified in source or measured.
- **[D] Design:** this document's proposal.
- **[A] Assumption:** must be verified, usually by a spike or a test.
- **[Q] Open question:** needs the owner.

---

## 0. Stage 0 audit: discrepancies found while verifying against the source

| # | Stage 0 said | The source says | Impact |
|---|---|---|---|
| 1 | The task brief names `PlayerSession` | The class is `SessionPlayer` (`PlaybackService.kt:1099`), a private `ForwardingPlayer` that refuses standard moves | Naming only |
| 2 | Sleep timer "end of song" relies on `PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM` | The mechanism is `ExoPlayer.pauseAtEndOfMediaItems` (`PlaybackService.kt:320`), an ExoPlayer-only API. The reason code only clears the timer. | Remote mode needs its own end-of-song rule (§6) |
| 3 | "Eight own commands" | Eight queue commands are right, but the session also has `GET_ERROR`, `SET_SLEEP_TIMER` and `GET_SLEEP_TIMER`, plus three session→UI events (`ITEM_SKIPPED`, `PLAYBACK_STOPPED`, `SLEEP_TIMER_CHANGED`). `REMOVE_ENTRIES_COMMAND` uses the action string `REMOVE_ENTRY`. | All of them must work in remote mode |
| 4 | **Not mentioned** | `insert` (empty or ended queue: `prepare()`/`play()`), `playEntry` (`prepare()` + `play()`) and `ErrorRecovery.onFailure` (`seekToNextMediaItem()` + `prepare()`) start playback **on the ExoPlayer directly** | In remote mode these would make the phone play at the same time as the receiver. This is the main safety requirement (§3.4). |
| 5 | **Not mentioned** | `SimpleBasePlayer`'s timeline ignores the shuffle order: its `getNextWindowIndex` and similar methods carry `// TODO: Support shuffle order.` (Media3 1.11.1) | A session player built on `ForwardingSimpleBasePlayer` would lose `NezhShuffleOrder` for controllers. Nezh's UI walks the timeline's shuffle order (`PlayerConnection.kt:75–79`, `QueueSnapshot`). Rules out that base class (§3.1). |
| 6 | "Listeners registered on the concrete ExoPlayer" | `ErrorRecovery` takes `Player` (`:867`). `TitleFallback` and `ShuffleFromCurrentTrack` (in `buildNezhPlayer`) were not listed. | Covered in §5 |
| 7 | "Seven uses of `setShuffleOrder`/`shuffleOrder`" | Lines `PlaybackService.kt` 101, 185–186, 367, 603, 615; `NezhPlayer.kt` 60, 75; `PlaybackSession.kt` 56 | Count imprecise; no design impact. Under this design they all stay on the local model. |
| 8 | The brief: "preserve the existing decision to convert incompatible formats" | No such decision exists in the record. Stage 1 forbade transcoding, and Stage 0 Q6 left conversion out of scope. | [Q1] Conversion is designed as an isolated, feature-gated lifecycle (§7). Its feasibility is a separate investigation. |

---

## 1. Executive architecture summary

**[D] The local `ExoPlayer` stays the single queue model, on `NezhPlayback`, in every mode.**
- In remote mode it is **stopped (`STATE_IDLE`)** and never played.
- It still holds:
  - the queue, the entry UUIDs and `NezhShuffleOrder`;
  - repeat, the current entry and the play-next block.
- Queue commands, `PlayNextBlockKeeper`, `ShuffleFromCurrentTrack`, `CurrentTrackReporter` and most of `SessionKeeper` therefore keep working **unchanged**: Nezh "moves" the model's current entry with `seekTo` and never prepares it.

**[D] The session player is swapped, not modified.**
- Local mode keeps today's `SessionPlayer`, byte for byte.
- Remote mode installs a new `RemoteSessionPlayer` (a `ForwardingPlayer` over the same model) with `MediaSession.setPlayer` on `NezhPlayback`.
  - It forwards the timeline, metadata, queue, repeat and shuffle.
  - It replaces transport and state (play/pause, seek, position, playback state, errors, device info) with the receiver's.

**[D] Cast code is split across two threads with message passing only.**
- **`CastGateway` (Main):** a thin, stateless-by-policy wrapper around `CastContext`, `SessionManager` and `RemoteMediaClient`. It executes commands and reports events.
- **`CastModeController` (`NezhPlayback`):** the state machine, the only writer of Cast state, and the queue advancement.
- Every message carries a **session generation** and a **load sequence**. Stale ones are dropped on arrival. No blocking calls in either direction.

**[D] B1: one remote track at a time.**
- When the receiver reports the end of the loaded track, the controller asks the model for the next entry (repeat and shuffle included), moves the model there, and loads that single track.

**[D] Delivery reuses the lab:** SAF → `CastMediaServer` (token per load, Range) → receiver, with `CastFormatPolicy` deciding the declared MIME and whether an alternative artifact is needed. The server lives only while remote mode does.

---

## 2. Components

```mermaid
flowchart LR
  subgraph Main["Main thread"]
    UI["Nezh UI (PlayerConnection, Cast chooser)"]
    GW["CastGateway (new)\nCastContext, SessionManager,\nRemoteMediaClient"]
  end
  subgraph PB["NezhPlayback thread"]
    MS["MediaSession"]
    SP["SessionPlayer (existing, local mode)"]
    RSP["RemoteSessionPlayer (new, remote mode)"]
    EXO["ExoPlayer = queue model\n(NezhShuffleOrder, entry ids)"]
    CMC["CastModeController (new)\nstate machine, advancement"]
    K["Keepers: ErrorRecovery, SessionKeeper,\nSleepTimerKeeper, PlayNextBlockKeeper,\nCurrentTrackReporter"]
  end
  subgraph IO["NezhCastIo + server threads"]
    DEL["CastDelivery (new, from lab)\nprobe, policy, tokens, artifacts"]
    SRV["CastMediaServer (from lab)"]
  end
  UI -- MediaController --> MS
  MS --> SP --> EXO
  MS -. remote mode .-> RSP --> EXO
  RSP -- transport --> CMC
  K -- listen --> EXO
  CMC -- hooks --> K
  CMC -- "RemoteCommand (post)" --> GW
  GW -- "RemoteEvent (post)" --> CMC
  CMC -- "prepare(entry) (executor)" --> DEL
  DEL -- "Delivery result (post)" --> CMC
  DEL --> SRV
  GW <--> Receiver[("Cast receiver")]
  Receiver -- "HTTP GET/Range" --> SRV
```

**Placement [D]**
- New production code goes in `playback/cast/`.
- Lab classes that move to production (`CastMediaServer`, `HttpRange`, `SafOpenedMedia`, `CastFormatPolicy`) move unchanged, with their tests.
- The lab stays in Debug and is reduced to using them.

### 2.1 `CastGateway` — new

| | |
|---|---|
| **Responsibility** | Lazily obtain `CastContext` (only on a user request); route discovery while the chooser is visible; session listener; `RemoteMediaClient` callbacks; execute `RemoteCommand`s; report `RemoteEvent`s. No queue, policy or recovery logic. |
| **Thread** | Main only ([F]: the Cast SDK requires it; the lab does the same). |
| **Inputs** | UI: `requestCast()`, `selectRoute(id)`, `stopCasting()`. From the controller: `RemoteCommand`s posted on the main `Handler`. SDK callbacks. |
| **Outputs** | `RemoteEvent`s posted to the controller's `Handler`. Chooser state (`StateFlow`) for the UI. |
| **Dependencies** | `play-services-cast-framework` (Release needs license approval, [Q2]), AndroidX MediaRouter. |
| **Lifecycle** | App-scoped object created lazily by `NezhApplication`, the same pattern as the other app-wide objects. `CastContext` is created on the first `requestCast()` and is never released ([F] stage 5: process singleton). |
| **Failure** | `CastContext` failure (`ModuleUnavailableException`, Play services missing or too old: [F] stage 5) → `castAvailable = false` and a UI message. Local playback is never involved. |
| **New or adapted** | New. Its code comes from `CastLabController` (sessions, `load`, callbacks). |

**State it may hold [D], and nothing else:**
- `sessionGen: Long`: incremented on each `onSessionStarting`/`onSessionResuming`;
- `castSession`;
- `remoteMediaClient`;
- `controllerHandler: Handler?` (null when no `PlaybackService`);
- `lastStatusSentAt`, only for coalescing.

### 2.2 `CastModeController` — new

| | |
|---|---|
| **Responsibility** | The Cast state machine (§6); the only writer of Cast state; entering and leaving remote mode (transfer); B1 advancement; seek coalescing; remote error policy (with `ErrorRecovery`); the hooks used by the keepers. |
| **Thread** | `NezhPlayback` only. |
| **Inputs** | `RemoteEvent`s from the gateway; transport calls from `RemoteSessionPlayer`; model transitions (as a `Player.Listener` on the `ExoPlayer`); delivery results; `stop()` from `PlaybackService.onDestroy`. |
| **Outputs** | `RemoteCommand`s to the gateway; `MediaSession.setPlayer(…)`; state changes dispatched by `RemoteSessionPlayer`; hooks into `ErrorRecovery`, `SessionKeeper` and `SleepTimerKeeper`; `notifyNezhControllers` events. |
| **Dependencies** | The model `ExoPlayer`, `MediaSession`, `CastDelivery`, the gateway (through `CastLink`, an interface: §9). |
| **Lifecycle** | Created in `PlaybackService.onCreate` next to the keepers. Idle (local mode) until the first `SessionStarted`. `stop()` in `onDestroy`. |
| **Failure** | Every failure ends in a defined state (§6, §8). Never throws into Media3 callbacks. |
| **New or adapted** | New. |

### 2.3 `RemoteSessionPlayer` — new

| | |
|---|---|
| **Responsibility** | What the `MediaSession` and every controller see in remote mode (§3). |
| **Thread** | `NezhPlayback`. `getApplicationLooper()` is the model's ([F]: `MediaSession.setPlayer` requires the same application looper, [A1] to confirm in the spike). |
| **Base** | `ForwardingPlayer(model)`, not `ForwardingSimpleBasePlayer` (discrepancy 5). |
| **Lifecycle** | Built and installed on entering remote mode; replaced by the existing `SessionPlayer` on leaving it, then dropped. |
| **New or adapted** | New. The existing `SessionPlayer` is unchanged. |

### 2.4 `CastDelivery` — new, built on lab classes moved to main

| | |
|---|---|
| **Responsibility** | Start and stop `CastMediaServer`. For an entry: open it through SAF, read its head, ask `audioStreams` and `castFormat`, decide original or artifact ([Q1]), register a token, return a URL, MIME and verdict. Report per-token HTTP outcomes (served, 404, 403, client gone). Own temporary artifacts. |
| **Thread** | Probing and conversion on one single-thread executor, `NezhCastIo`. Server threads as in the lab. Results are posted to `NezhPlayback`. |
| **Lifecycle** | Server started when remote mode is entered and stopped (on its own short thread, as the lab's `NezhCastStop`) when it is left. One live token per B1 load. |
| **Failure** | No Wi-Fi IPv4 or bind failure → `DeliveryFailed(Server)`. SAF `SecurityException` → `Permission`. `FileNotFound` → `Gone`. Conversion error → `ConversionFailed`. |
| **New or adapted** | New wrapper. The server, range, SAF and policy code move from the lab. |

### 2.5 Queue advancement

**[D]** Not a separate class: a pure function plus one controller method, KISS.

```kotlin
/** Pure: what to do when the loaded remote track ended (receiver IDLE/FINISHED for the current load). */
fun afterRemoteTrackEnded(
    sleepEndOfSong: Boolean,
    nextIndex: Int,          // model.nextMediaItemIndex (repeat, NezhShuffleOrder, Player semantics)
): Advance = when {
    sleepEndOfSong -> Advance.StopHere            // like pauseAtEndOfMediaItems: stay on this entry
    nextIndex == C.INDEX_UNSET -> Advance.QueueEnded
    else -> Advance.LoadIndex(nextIndex)          // REPEAT_ONE gives the same index: reload it
}
```

### 2.6 Thread bridge

The `RemoteCommand` and `RemoteEvent` types (§3.1). It has no logic of its own.

---

## 3. Threading and concurrency contracts

### 3.1 Ownership

| Runs on Main | Runs on `NezhPlayback` | Runs on `NezhCastIo` and server threads |
|---|---|---|
| Every Cast SDK call: `CastContext`, `SessionManager`, `RemoteMediaClient.load/play/pause/seek/stop`, callbacks | Model `ExoPlayer`, `MediaSession`, `SessionPlayer`/`RemoteSessionPlayer`, `CastModeController`, the keepers, queue commands | SAF open, head read, `MediaExtractor` probe, conversion, HTTP serving |
| Route chooser UI | The `Handler.post` that receives every Cast event | Never touch the player or session |

**Messages [D]:**

```kotlin
// NezhPlayback → Main (posted on the main Handler)
sealed interface RemoteCommand { val gen: Long }
data class Load(override val gen: Long, val seq: Long, val url: String, val mime: String,
                val meta: RemoteMeta, val startMs: Long, val autoplay: Boolean) : RemoteCommand
data class Play(override val gen: Long) : RemoteCommand
data class Pause(override val gen: Long) : RemoteCommand
data class Seek(override val gen: Long, val seq: Long, val positionMs: Long) : RemoteCommand
data class StopMedia(override val gen: Long) : RemoteCommand
data class EndSession(override val gen: Long, val stopReceiverApp: Boolean) : RemoteCommand

// Main → NezhPlayback (posted on playerHandler)
sealed interface RemoteEvent { val gen: Long }
data class SessionStarted(override val gen: Long, val receiverModel: String?) : RemoteEvent
data class SessionStartFailed(override val gen: Long, val code: Int) : RemoteEvent
data class SessionSuspended(override val gen: Long, val reason: Int) : RemoteEvent
data class SessionResumed(override val gen: Long) : RemoteEvent
data class SessionEnded(override val gen: Long, val code: Int, val last: RemoteSnapshot?) : RemoteEvent
data class LoadResult(override val gen: Long, val seq: Long, val ok: Boolean,
                      val statusCode: Int, val error: RemoteError?) : RemoteEvent
data class Status(override val gen: Long, val snapshot: RemoteSnapshot) : RemoteEvent

/** What the receiver last reported; positions are estimated from it on NezhPlayback, never polled. */
data class RemoteSnapshot(
    val seq: Long?,              // parsed from MediaInfo.contentId "nezh:<entryId>:<seq>"; null if not ours
    val playerState: Int,        // MediaStatus.PLAYER_STATE_*
    val idleReason: Int,
    val positionMs: Long,        // MediaStatus.streamPosition at receipt
    val atElapsedMs: Long,       // SystemClock.elapsedRealtime() at receipt (Main)
    val playbackRate: Double,
    val durationMs: Long?,
)
data class RemoteError(val type: String?, val reason: String?, val detailedCode: Int?)
```

### 3.2 Ordering

- **[F]** Each `Handler` is FIFO, so messages in one direction keep their order.
- **[D]** Messages in opposite directions are not ordered. The controller makes every state transition idempotent and checks the current state, never what it assumed when it sent a command.

### 3.3 Stale rejection [D]

- **`gen`:** the gateway increments it at each session start or resume. On `SessionStarted(gen)` the controller sets `activeGen = gen`. Any event with `gen != activeGen` is dropped and logged at debug level.
  - After `SessionEnded`, `activeGen` becomes `NONE`, so late status updates are dropped.
- **`seq`:** the controller increments it for every `Load`.
  - `LoadResult(seq != currentSeq)` is dropped.
  - A `Status` whose `snapshot.seq != currentSeq` is dropped. This covers status for the previous track arriving after the new `load`, and `IDLE/INTERRUPTED` caused by our own replacement.
- **`contentId`:** `"nezh:<entryUuid>:<seq>"`. The UUID is random and not private ([F]: it identifies a queue entry, not a file). The gateway parses `seq` back for the snapshot. Never the track id, title or URI.
- **Gateway side:** a command whose `gen` is not the live session's is dropped. For example, a `Load` posted just before the session ended.

### 3.4 Invariant: never two audio outputs [D]

- In remote mode the model `ExoPlayer` must stay `playWhenReady == false` and `STATE_IDLE`.
- **Enforcement 1 (by construction):** every place that today calls `prepare()`/`play()` on the ExoPlayer goes through a small `Transport` seam (§5.6) whose remote implementation sends commands to the receiver instead.
- **Enforcement 2 (defense):** in remote mode the controller listens to the model.
  - If `onPlayWhenReadyChanged(true)` or `onPlaybackStateChanged(!= IDLE)` ever happens, it calls `model.stop()` and `playWhenReady = false` at once, and logs an error.
  - A test pins that this never happens (§9).
- **Order when returning to local:**
  1. stop the remote media;
  2. end the session, or have it already ended;
  3. only after `SessionEnded`, or a 5 s fallback timeout, prepare and play locally (§6).

  The receiver is told to stop **before** local audio starts. If the session cannot be reached, the receiver may keep playing what it buffered; local playback then starts paused ([Q3]).

### 3.5 Cancellation and shutdown [D]

- **Session replacement** (a new `SessionStarted` while one is active, e.g. another receiver chosen):
  - the controller treats it as `SessionEnded(previous)` without returning to local;
  - it re-enters `Connected` with the new `gen` and reloads the current entry at the estimated position.
- **Disconnect:**
  - `activeGen = NONE` and `currentSeq++`, which invalidates any `LoadResult` or delivery result in flight;
  - `CastDelivery.revokeAll()`, then server stop on its own thread.
- **Delivery results** carry `(gen, seq)` too and are dropped if stale. A conversion that finishes after its load was cancelled deletes its artifact (§7).
- **`PlaybackService.onDestroy`** (inside the existing `onPlayerThread` block, the only blocking call, already sanctioned):
  1. `castMode.stop()`: sets `closed`, `activeGen = NONE`, posts `EndSession(gen, stopReceiverApp = true)` to Main, and stops delivery asynchronously;
  2. then the existing keeper stops and releases.

  After `playbackThread.quitSafely()`, `playerHandler.post` returns false ([F] `Handler` contract), so Main can no longer reach destroyed state.
  - The gateway checks `controllerHandler != null` and the post's return value, and clears `controllerHandler` when the service detaches.
- **No blocking:** no `CountDownLatch`, `Future.get` or `runOnMainSync` in any new code. Waits are state-machine states plus one delayed `Handler` task where needed.

### 3.6 Race catalogue [D]

| Race | Resolution |
|---|---|
| User presses Next while the remote track just ended (end event in flight) | Next is applied to the model first (index computed from the model); `seq++`; the end event for the old `seq` is dropped |
| Status `PLAYING` for the old track arrives after the new `Load` was sent | Dropped (`seq` mismatch) |
| User pauses while `RemoteLoading` | Recorded as logical `playWhenReady = false`; when `LoadResult` ok arrives, send `Pause` (the receiver may have auto-started) |
| Queue command removes the entry being loaded | The model transition is observed; the controller cancels (`seq++`, `StopMedia`) and loads the model's new current entry if `playWhenReady` |
| Session ends during `RemoteLoading` | Return to local at that entry, position = `startMs` of the pending load (§6.3) |
| `TrackScan` seeks every 200 ms in remote mode | Coalesced: at most one `Seek` in flight; later targets replace the pending one; the next one is sent on the previous `Status` or after 300 ms, whichever comes first (a single delayed task, not polling) |
| Two sessions overlap (resume and start) | `gen` resolves it: only the last started one is active |
| Process death during remote playback | Cast resume is disabled ([F], lab options); restore is local and paused as today. The receiver plays what it buffered and then fails on its own. Nezh does not chase it ([Q4]). |

---

## 4. Logical player and MediaSession

### 4.1 `RemoteSessionPlayer`: what is forwarded and what is replaced [D]

| Player API | In remote mode |
|---|---|
| Timeline, `currentMediaItemIndex`, `currentMediaItem`, `mediaMetadata`, playlist metadata | **Forwarded** to the model, so the controllers see `NezhShuffleOrder` and entry ids exactly as today |
| `getShuffleModeEnabled`, `getRepeatMode` | Forwarded |
| `setShuffleModeEnabled` | Not available to Nezh's controllers ([F] `NEZH_PLAYER_COMMANDS` removes it); shuffle changes only through `SET_SHUFFLE` on the model. External controllers do not have it either. |
| `setRepeatMode` | Forwarded to the model: Nezh owns repeat in B1 and never sends repeat to the receiver |
| `setMediaItems`/`addMediaItems`/`removeMediaItems` (from `onSetMediaItems`/`onAddMediaItems`) | Forwarded to the model; the controller reacts to the transition (loads if `playWhenReady`) |
| `moveMediaItem(s)` | Refused, as `SessionPlayer` |
| `play`/`pause`/`setPlayWhenReady`/`prepare` | **Replaced:** `controller.setPlayWhenReady(x)` / `controller.prepare()`; never reach the model |
| `stop` | Replaced: `StopMedia`, logical `STATE_IDLE`; the session stays connected |
| `seekTo(ms)` within the current entry | Replaced: coalesced remote `Seek` |
| `seekTo(index, ms)`, `seekToNext*`, `seekToPrevious*`, `seekToDefaultPosition(index)` | Replaced: the model is moved (`model.seekTo(index, ms)`, still `IDLE`) and the controller loads that entry. "Previous" applies the model's `maxSeekToPreviousPosition` rule to the **remote** position estimate. |
| `getPlaybackState`, `getPlayWhenReady`, `isPlaying`, `isLoading` | **Replaced:** from the controller's logical state (§6) |
| `getCurrentPosition`, `getContentPosition` | Replaced: estimate from `RemoteSnapshot` (`positionMs + (now − atElapsedMs) × rate` while playing, clamped to the duration). Media3's own periodic session position update ([A2]) calls this; Nezh adds no timer. |
| `getDuration` | Receiver duration if reported, else the model's (track index duration). [A3] the model in `IDLE` may report `TIME_UNSET`; then the `Load`'s `streamDuration`. |
| `getBufferedPosition` | `= currentPosition` (unknown) |
| `getPlayerError` | The controller's current remote error mapped to a `PlaybackException` (§8) |
| `getDeviceInfo` | `DeviceInfo.Builder(PLAYBACK_TYPE_REMOTE)`. Volume: [Q5] |
| `getAvailableCommands` / `isCommandAvailable` | The model's commands (they follow timeline, repeat and shuffle, so `canSkipToNext` stays correct, [A4]) minus device-volume commands unless [Q5], plus play/pause and seek-in-item only when a remote load exists |
| Listeners | **Own dispatch:** the model's callbacks for timeline, item transition, metadata, shuffle, repeat and available commands are forwarded; its transport callbacks (`onIsPlayingChanged`, `onPlaybackStateChanged`, `onPlayWhenReadyChanged`, `onPlayerError*`) are filtered out and replaced by the controller's (`dispatchTransportChanged()`), with a matching `onEvents` |

**Why swap and not a mode flag inside `SessionPlayer` [D]:** local mode keeps today's class untouched ("do not silently change local behavior"). The swap is one call on each transition, and Media3 tells every controller the new state at once.
- **[A1]** `MediaSession.setPlayer` with a player on the same looper works without reconnecting controllers. Spike S1.

### 4.2 Unsupported or temporarily unavailable commands [D]

- **While `Connecting` or `RemoteLoading`:**
  - play and pause are kept, recorded as intent;
  - seek in the current item is removed;
  - `onAvailableCommandsChanged` is dispatched.
- **While `Suspended`:** only `STOP` and the getters.
- **Speed:** a command outside the set is refused by Media3 before reaching the player. `setPlaybackParameters` is not offered in remote mode: B1 sends no rate.
- **External controllers** (Bluetooth, lock screen, system UI): unchanged command list (`EXTERNAL_PLAYER_COMMANDS`), served by the same `RemoteSessionPlayer`. The notification (`DefaultMediaNotificationProvider`) follows `isPlaying` and the metadata as today.

### 4.3 Metadata for the receiver

**[D]** `RemoteMeta(title = displayTitle() (file-name fallback), artist, album)`, as the lab sends.
- **[F]** `TitleFallback` only runs on `onTracksChanged`, so a model in `IDLE` never gets it.
- **[D]** `RemoteSessionPlayer.getMediaMetadata()` applies `resolveTitle` the same way, so the notification shows a title in remote mode too.
- Artwork for the receiver: none in B1 ([Q6]). It would need another served token.

---

## 5. Queue, shuffle and existing keepers

### 5.1 Identity [F/D]

| Concept | Where it lives |
|---|---|
| **Track id** | `MediaItem.mediaId` |
| **Queue-entry id (UUID)** | `requestMetadata.extras[EXTRA_ENTRY_ID]` |
| **File** | `requestMetadata.mediaUri` (SAF) |

- **Authoritative in Nezh, in every mode:** the queue, entry ids, current entry, shuffle flag and `NezhShuffleOrder`, repeat, the play-next anchor, the sleep timer, error state.
- **Reported by the receiver:** player state, position, duration, idle reason, `MediaError`. Treated as untrusted input; only accepted when `(gen, seq)` match.
- **Duplicates:** two entries of the same track get two `seq`-tagged loads and two tokens. Entry identity is the UUID in `contentId`, never the track id.

### 5.2 Shuffle and repeat [D]

- **[F]** The model keeps `NezhShuffleOrder` through `stop()`. **[A5]** It stays valid in `IDLE` (`setShuffleOrder`, transitions, `nextMediaItemIndex`). Spike S1.
- `SET_SHUFFLE`, `ShuffleFromCurrentTrack` and `MOVE_ENTRY` work unchanged on the model.
- **Next:** `model.nextMediaItemIndex`, which applies repeat (ALL wraps; ONE returns the same index → reload of the same entry, new `seq`).
- The receiver never gets repeat or shuffle, and never more than one item.

### 5.3 `PlayNextBlockKeeper` [D]

- **Unchanged.** It listens to model transitions, and in remote mode the model's current entry is moved by `seekTo` exactly when the remote track changes. So the block shrinks as tracks are reached or skipped, as today.
- The dependency on `player.shuffleOrder` stays valid because the model keeps it ([A5]).
- **Ordering contract:** the controller moves the model **before** sending the `Load`. Any "play next" command processed in between already sees the new current entry.

### 5.4 Queue changes while casting [D]

| Change | Effect |
|---|---|
| `MOVE_ENTRY`, `PLAY_NEXT` (non-empty queue), `ADD_TO_QUEUE` (non-empty), `CLEAR_UPCOMING`, `RELOCATE_ENTRIES` for non-current entries | Model only; nothing sent |
| `RELOCATE_ENTRIES` for the current entry | Model replaced (the existing `relocate`), then the controller reloads the current entry at the estimated position (a new token for the new URI) |
| `REMOVE_ENTRIES` with `keepCurrent = false` (pruning) removing the current entry | The model moves to its new current entry; the controller observes a transition it did not cause and loads that entry if `playWhenReady`, else stays paused there |
| `PLAY_ENTRY` | Through `Transport` (§5.6): model `seekToDefaultPosition(index)`, then a remote load with autoplay |
| `PLAY_NEXT`/`ADD_TO_QUEUE` on an empty or ended queue | Through `Transport`: the model gets the item, then a remote load with autoplay |
| New queue from the UI (`setMediaItems` + `play` via the session) | Forwarded to the model; `play()` is the remote session player's; load |
| Queue emptied | `StopMedia`; logical `STATE_IDLE`; session kept; server kept (cheap, no token) |
| Change during `RemoteLoading` | If the loading entry is still current, keep the load; else cancel (`seq++`) and load the current one |

### 5.5 End of track [D]

- **Trigger:** `Status` with `PLAYER_STATE_IDLE` and `IDLE_REASON_FINISHED` for `currentSeq`.
- **Ignored:**
  - `IDLE_REASON_INTERRUPTED` for an old `seq` (our own replacement) is dropped as stale;
  - `INTERRUPTED` for the current `seq` means another sender took the receiver, so the controller goes to `RemotePaused`, external, without advancing;
  - `CANCELED` means stopped from the receiver side, so the controller goes to logical `STATE_IDLE` without advancing.
- Then `afterRemoteTrackEnded` (§2.5):
  - **`LoadIndex(i)`:** `model.seekTo(i, 0)`, then load with `autoplay = true`.
  - **`QueueEnded`:** logical `STATE_ENDED`, model on the last entry. The remote media stays idle and the session is kept.
  - **`StopHere`:** sleep timer end of song (§5.7).

**Unavailable or deleted file:** delivery fails before `Load` (§8). No receiver round trip is wasted.

### 5.6 `Transport` seam (the only change to queue commands) [D]

```kotlin
/** Where "start playing" goes. Local: the ExoPlayer, exactly as today. Remote: the controller. NezhPlayback only. */
internal interface Transport {
    fun playFrom(index: Int, positionMs: Long = C.TIME_UNSET) // seek model, prepare+play (local) or load (remote)
    fun playCurrent()                                         // prepare-if-idle + play (local) or play/load (remote)
    fun skipToNextAfterFailure()                              // ErrorRecovery: seekToNextMediaItem+prepare (local) or advance (remote)
    val playWhenReady: Boolean
    fun pause()
}
```

Call sites that change:
- `insert` (lines 643–655);
- `playEntry` (770–773);
- `ErrorRecovery.onFailure` (927–929);
- `SleepTimerKeeper.expireIfDue` (332).

Every other `player.*` call in the queue commands keeps operating on the model, unchanged.

### 5.7 Sleep timer in remote mode [D]

- **`At` (duration):** the existing delayed task. `expireIfDue` reads `transport.playWhenReady` and calls `transport.pause()`, so in remote mode it pauses the receiver.
  - **[F]** The `Handler` counts uptime; while remote is playing the device may sleep.
  - **[A6]** The Media3 foreground service keeps the process alive, but not necessarily awake.
  - The deadline is real time, so a late task still pauses on its first run. Whether a CPU lock is needed is part of the screen-off measurement (Stage 3).
- **`EndOfSong`:** the model's `pauseAtEndOfMediaItems` has no effect in `IDLE`.
  - The controller asks `sleepTimer.isEndOfSong` in `afterRemoteTrackEnded`. On `StopHere`, the model stays on the finished entry, position = its duration, logical paused.
  - `SleepTimerKeeper` gets an explicit `endOfSongReached()` that does `replace(null)` and notifies the UI, as the local reason-code path does today.

### 5.8 Observer and keeper adaptation matrix

| Component | Today ([F]) | Remote mode ([D]) | Change |
|---|---|---|---|
| `ErrorRecovery` | Listener on the ExoPlayer: `PlaybackException`, `Tracks` inaudible check, skip counter, `stop` state for `GET_ERROR` | Local listener path dormant (model `IDLE`: no errors, no tracks). The controller calls `onRemoteFailure(report)`, which uses the **same** counter, `maxConsecutiveSkips`, `stop` state and notifications. Skip via `Transport.skipToNextAfterFailure`. Counter reset on a remote `PLAYING` for `currentSeq` (the equivalent of "audio selected"). | **Contract redesign (small):** extract the skip decision into a pure function used by both paths; add `onRemoteFailure`; route skip through `Transport` |
| `CurrentTrackReporter` | Model transitions → library cover protection | Unchanged: the model moves with the remote track | None |
| `PlayNextBlockKeeper` | Model transitions + `NezhShuffleOrder` | Unchanged (§5.3) | None ([A5]) |
| `SessionKeeper` | Model events; position from `player.currentPosition`; 10 s timer while `player.isPlaying` | Structural saves unchanged (model). **Position:** from a `PositionSource` (local: model; remote: controller estimate and logical `playWhenReady`). **Timer:** started and stopped by the controller on logical `isPlaying` changes. A model position discontinuity caused by the controller's `seekTo` while moving entries saves the remote-start position, not stale local time. | **Contract redesign:** inject `PositionSource`; expose `isPlayingChanged(isPlaying)` for the remote path |
| `SleepTimerKeeper` | `pauseAtEndOfMediaItems`, delayed task, reason-code clear | §5.7 | **Small:** `Transport` for pause; `endOfSongReached()`; `pauseAtEndOfMediaItems` stays model-only (harmless in `IDLE`) |
| `TitleFallback` | `onTracksChanged` on the ExoPlayer | Dormant; `RemoteSessionPlayer` resolves the title (§4.3) | None in the class |
| `ShuffleFromCurrentTrack` | Model shuffle change | Unchanged | None |
| `SessionPlayer` | Session player | Swapped out in remote mode | None |
| `onTaskRemoved` | Reads `session.player.playWhenReady` | Reads the remote session player in remote mode (logical). If not ongoing: `castMode.stop()` path, then `stopSelf()`. | Behavior defined, small |
| `onDestroy` | Keepers stop, release | `castMode.stop()` first (§3.5) | Small |
| `PlayerConnection` (UI) | MediaController state | Unchanged data path; new optional "casting to …" field from `DeviceInfo`/the gateway | UI scope, [Q7] |

**`SessionKeeper` guarantee [D]:** while remote, nothing saves `model.currentPosition`, because `PositionSource` is the controller's. The saved entry id is the model's current entry, which is the remote one by construction.

---

## 6. Cast lifecycle state machine

**Owner:** `CastModeController` (`NezhPlayback`). `CastRequested` and `Connecting` are reflected from the gateway.

```mermaid
stateDiagram-v2
  [*] --> Local
  Local --> CastRequested: UI requestCast (gateway inits CastContext, chooser)
  CastRequested --> Local: chooser closed / CastContext failed
  CastRequested --> Connecting: route selected (onSessionStarting)
  Connecting --> Local: SessionStartFailed (local never touched)
  Connecting --> Connected: SessionStarted(gen) / capture local, stop model, swap session player, start server
  Connected --> RemoteLoading: current entry exists / prepare delivery, Load(seq)
  Connected --> RemoteIdle: empty queue
  RemoteIdle --> RemoteLoading: play / new queue
  RemoteLoading --> RemotePlaying: LoadResult ok + PLAYING
  RemoteLoading --> RemotePaused: LoadResult ok, logical pause
  RemoteLoading --> LoadFailed: delivery or LoadResult failure
  LoadFailed --> RemoteLoading: skip allowed (next entry) / retry with artifact
  LoadFailed --> RemoteStopped: skip not allowed (error kept for GET_ERROR)
  LoadFailed --> Disconnecting: server unusable / receiver unreachable
  RemotePlaying --> RemotePaused: pause (user, timer)
  RemotePaused --> RemotePlaying: play
  RemotePlaying --> TrackEnded: IDLE FINISHED(currentSeq)
  TrackEnded --> RemoteLoading: next entry
  TrackEnded --> RemoteEnded: queue ended
  TrackEnded --> RemotePaused: sleep end of song
  RemotePlaying --> Suspended: SessionSuspended
  RemotePaused --> Suspended: SessionSuspended
  Suspended --> RemotePlaying: SessionResumed (reload if needed)
  Suspended --> Disconnecting: suspend timeout [Q3]
  RemotePlaying --> Disconnecting: user stop casting / service destroy
  RemotePaused --> Disconnecting: user stop casting / service destroy
  RemoteStopped --> Disconnecting: user stop casting
  RemoteEnded --> Disconnecting: user stop casting
  Disconnecting --> ReturningLocal: SessionEnded or 5 s fallback
  RemotePlaying --> ReturningLocal: SessionEnded (receiver gone)
  ReturningLocal --> Local: model prepared at recovered entry/position, session player swapped back, server stopped
```

**Summary:** `Remote*` stands for any remote state. An unexpected `SessionEnded` in any remote state goes to `ReturningLocal`.

### 6.1 Cleanup obligations per exit [D]

| Exit | Must do |
|---|---|
| Leaving `Connected` and any `Remote*` state | `revokeAll()`; server stop on its own thread; delete artifacts; `seq++`; `activeGen = NONE`; swap back to `SessionPlayer`; stop the `SessionKeeper` remote timer; cancel the seek-coalescing task |
| `CastRequested` → `Local` | Gateway removes the discovery callback (the lab pattern: discovery only while the chooser is visible) |
| Service destroyed | §3.5 |

### 6.2 Entering remote (local → remote) [D]

On `SessionStarted(gen)`:
1. Capture `entry = model current entry`, `pos = model.currentPosition` (or 0 if `ENDED`), `wanted = model.playWhenReady`.
2. `model.playWhenReady = false`; `model.stop()` (`IDLE`; [A7] audio focus and wake lock are released, as Media3's audio focus manager does for `IDLE`).
3. `session.setPlayer(RemoteSessionPlayer)`.
4. Start delivery.
5. Load `(entry, pos, autoplay = wanted)`.

Local audio stops at step 2, before the receiver starts: a gap, never an overlap.

### 6.3 Returning to local: deterministic recovery rules [D]

Evaluated in order.

**Entry:**
1. **Entry:** the entry of `currentSeq` if it is still in the model, else the model's current entry.
2. **Model already moved:** if the model's current entry differs from the remote one (the user moved during the transition), the model's wins.

**Position:**
3. **Remote status known:** if a `Status` for `currentSeq` was received, the estimate at the moment `SessionEnded` was processed, clamped to `[0, duration]`.
   - The gateway includes its last `RemoteSnapshot` in `SessionEnded`, since `getApproximateStreamPosition` is Main-only.
4. **Load sent, no status yet:** if no status was received but a load was sent, the load's `startMs`.
5. **Otherwise:** 0.

**End state:**
6. **Queue ended remotely** (`RemoteEnded`): local paused on the last entry at 0.
7. **Play or pause:**
   - user-initiated disconnect: local `playWhenReady` = the logical `playWhenReady` just before the disconnect (the fixed decision: "attempt to resume local playback");
   - receiver disappearance, suspend timeout or transfer failure: the same rule by default, but see [Q3].

**Then:** `model.seekTo(index, pos)`; swap back to `SessionPlayer`; `model.prepare()`; `model.playWhenReady = rule 7`.
- If preparing fails, the existing local `ErrorRecovery` handles it as any local error.

### 6.4 The four disconnect cases [D]

| Case | Signal | Behavior |
|---|---|---|
| **User-initiated** | UI `stopCasting()` | Logical state frozen; `EndSession(stopReceiverApp = true)`; `Disconnecting`; on `SessionEnded` (or 5 s) → `ReturningLocal` with rule 7 |
| **Receiver disappearance** | `onSessionSuspended` (network) then `onSessionEnded`, or `onSessionEnded` directly | `Suspended`: logical `BUFFERING`, no local audio; one delayed task of N s ([Q3], proposed 20 s). `SessionResumed` → back. Timeout or `SessionEnded` → `ReturningLocal`. |
| **Connection failure** | `onSessionStartFailed` | `Connecting` → `Local`: the model was never stopped (stop happens only at `SessionStarted`); UI message |
| **Transfer failure** (first load cannot be delivered or loaded for a non-file reason) | `LoadFailed` with kind `OTHER` on the first load of the session | `EndSession(stopReceiverApp = true)` → `ReturningLocal` with the captured `(entry, pos, wanted)`; UI message. File-kind failures follow §8. |

---

## 7. Media delivery and conversion lifecycle

### 7.1 Facts reused [F]

- Server per lab: GET/HEAD, one range, 206/416, 404 for unknown tokens, 403 on `SecurityException`, `Connection: close`, `complete=` per request.
- Validated with ExoPlayer over loopback on API 23, 29 and 37, including seeks, clients that leave and a server stop mid-transfer.
- Policy: MIME from the container; verdicts `DOCUMENTED`, `CODEC_DOCUMENTED`, `OUTSIDE_DOCUMENTED_LIMITS`, `NOT_DOCUMENTED`.
- **[F]** Google's list is attributed to Chromecast Audio and Google Home only, so a verdict is not a guarantee for every receiver.

### 7.2 Lifecycle [D]

- **Server:**
  - starts at `SessionStarted`;
  - stops when leaving remote mode;
  - never runs in local mode;
  - one port per remote mode episode.
- **Token:**
  - one live token per B1 load;
  - `register` when delivery for `seq` is ready;
  - `revokeAll()` immediately before registering the next one, so the old track's in-flight requests get 404 on their next request;
  - an active transfer finishes or fails on the client side ([F], the lab closes nothing mid-copy on revoke, only new requests are refused);
  - **[D]** on track change, in-flight transfers for the old token are also closed (`CastMediaServer.closeConnectionsFor(token)`, a small addition), so the old file is released at once.
- **Availability:** a served file stays reachable while its load is current, including while remote is paused, so the receiver can re-request ranges.
- **Aborted downloads:** handled by the server (`complete=false`, file closed: [F] stage 2). They are not errors by themselves; only the receiver's `MediaError` or idle reason drives the state machine.
- **Delivery result to the controller:** `Ready(gen, seq, url, mime, verdict)` | `Failed(gen, seq, Gone | Permission | Server | ConversionFailed | Unsupported)`.
- **Per-token HTTP outcome:** `CastDelivery` keeps, per token, the last outcome (served / 404 / 403 / 500). The controller reads it when classifying a remote error (§8).

### 7.3 Original or alternative artifact [D, gated by Q1]

```kotlin
/** Pure. What to serve for this file to this receiver. */
fun deliveryChoice(verdict: ReceiverSupport, failedOnThisReceiver: Boolean, conversion: ConversionSupport): Choice = when {
    failedOnThisReceiver && conversion.available -> Choice.Artifact
    verdict == ReceiverSupport.NOT_DOCUMENTED || verdict == ReceiverSupport.OUTSIDE_DOCUMENTED_LIMITS ->
        if (conversion.available) Choice.Artifact else Choice.Original   // [Q8]: original anyway, or refuse?
    else -> Choice.Original                                               // DOCUMENTED, CODEC_DOCUMENTED: try the original
}
```

- **"Failed on this receiver":** remembered in memory for the current remote episode, keyed by `(receiverModel, codec)`, after a `MediaError` of decode or unsupported kind (§8). This handles "documented ≠ supported on every receiver" without assuming.

**Artifact lifecycle, if conversion is approved [D]:**
- **Location:** `cacheDir/cast-delivery/`, never next to the music. Originals are opened read-only through SAF ([F] `openAssetFileDescriptor(uri, "r")`).
- **Name:** `sha256(trackId + documentUri + size + lastModified + targetFormat)`, so a re-cast of the same entry reuses it within the episode.
- **Created:** on `NezhCastIo`, before the load. Served only when complete, so its length is known and Range works unchanged.
- **Kept:** at most the current one and the previous one, so "Previous" does not reconvert.
- **Deleted:** when evicted; and all of them when leaving remote mode; and a sweep when entering remote mode, for leftovers of a crash.
- **Size guard:** refuse to create one if free cache space is below a threshold → `ConversionFailed`.

**Feasibility questions for a separate investigation (no library is assumed):**
- **F1:** Decode with the platform (`MediaCodec`/`MediaExtractor`) or Nezh's Java ALAC decoder to PCM, and wrap it as WAV (LPCM, on Google's list).
  - Needs no encoder and no dependency.
  - Cost: size (24-bit/96 kHz stereo ≈ 2 GB per hour, so likely downsampling to 16-bit/48 kHz ≈ 0.7 GB per hour); time to first byte for a whole-file conversion; battery.
- **F2:** Encode to AAC in MP4 with the platform `MediaCodec` encoder and `MediaMuxer`. Lossy, and that is a product decision.
- **F3:** Streaming conversion (serve while converting) breaks known `Content-Length` and Range: out of scope for B1 unless F1/F2 time to first byte is unacceptable.
- **F4:** Which formats truly fail on the owner's receiver: needs the physical test first. Conversion may only be needed for ALAC.

---

## 8. Error and recovery policy

### 8.1 Mapping to `PlaybackErrorReport(kind, title, stage, code, mediaId)` [D]

`code` keeps the existing diagnostic format, e.g. `CAST_104_MEDIA_SRC_NOT_SUPPORTED`.

| Signal | Kind | Stage | Recovery |
|---|---|---|---|
| Delivery `Gone` (SAF file not found) or server 404/410 for our live token | FILE | READ_FILE | Skip (rules below) |
| Delivery `Permission` / server 403 | PERMISSION | READ_FILE | Stop; report (as local: skipping would fail the same way) |
| `MediaError` detailed 104 `MEDIA_SRC_NOT_SUPPORTED` or 102 `MEDIA_DECODE` | FILE | DECODER | Mark `failedOnThisReceiver`. If an artifact is possible and not yet tried, reload the same entry (new `seq`, not counted as a skip). Else skip. |
| `ConversionFailed` | FILE | DECODER | Skip |
| `MediaError` 103 `MEDIA_NETWORK` or 905 `LOAD_FAILED` with the token's HTTP outcome 404/403 | As those rows | | As those rows |
| 103/905 with outcome "served OK" or "no request at all" (receiver cannot reach the phone: AP isolation, wrong network) | OTHER | OTHER | First load of the episode: transfer failure (§6.4). Later: stop, keep the session, report. |
| `LoadResult` failure without `MediaError` (e.g. 2100) | OTHER | OTHER | As the previous row |
| Server cannot start (no Wi-Fi IPv4, bind failure) | OTHER | OTHER | Transfer failure → return local |
| `IDLE`/`INTERRUPTED` for `currentSeq` (another sender) | — (not an error) | | `RemotePaused` (external), no advance |
| Suspended / network lost | — | | §6.4 |
| Stale callback | — | | Dropped, debug log |
| Disconnect during a track transition (`RemoteLoading`) | — | | §6.3 rules 1–4: the new entry at `startMs` |

### 8.2 Skip rules, shared with local [D]

- Skip only when:
  - `kind == FILE`;
  - logical `playWhenReady`;
  - `consecutiveSkips < maxConsecutiveSkips(queueSize)`;
  - `model.hasNextMediaItem()`.

  These are exactly today's conditions ([F] `onFailure`), extracted into one pure function both paths call.
- **Reset of the counter:**
  - local: on audio selected;
  - remote: on `PLAYING` for `currentSeq`;
  - both: on a user-caused transition (the existing `skipTargetIndex` logic).
- **UI events:** the same `ITEM_SKIPPED` and `PLAYBACK_STOPPED` notifications. `GET_ERROR` returns the shared `stop` state.
- **Not reused unchanged:** the inaudible-track detection (`Tracks`) has no remote equivalent. Its role is taken by `MediaError` 102/104.

---

## 9. Testing strategy (most of it without a Chromecast)

### 9.1 Seams [D]

```kotlin
/** What the controller needs from the Cast side. Production: CastGateway (posts to Main). */
internal interface CastLink {
    fun send(command: RemoteCommand)   // never blocks; results come back as RemoteEvent via the controller's handler
}
/** What the controller needs from delivery. Production: CastDelivery. */
internal interface DeliveryPort {
    fun prepare(gen: Long, seq: Long, entry: MediaItem, onResult: (DeliveryResult) -> Unit)  // result posted to NezhPlayback
    fun httpOutcome(seq: Long): HttpOutcome?
    fun stopAll()
}
```

**Test doubles:**
- **`FakeCastLink` (JVM and instrumented):** records commands; the test injects `SessionStarted/Ended/Suspended`, `LoadResult` ok/fail with any `MediaError`, `Status` snapshots (position, PLAYING, PAUSED, `IDLE` FINISHED/INTERRUPTED/CANCELED/ERROR), stale `gen`/`seq`, duplicated and reordered events.
- **`LoopbackCastLink` (instrumented):** a fake receiver that plays the delivered URL with a second ExoPlayer over 127.0.0.1, as `LoopbackReceiverTest` does today, and reports `Status`/end of track from it. It exercises the real server, tokens, Range and timing.
- **`FakeDelivery`:** `Ready` or each `Failed` kind, with delays, to test results arriving after cancellation.
- **Clock:** the position estimate takes an `elapsedRealtime` supplier.

### 9.2 Test matrix

| Area | JVM (pure functions) | Instrumented (emulator, API 23/29/37) | Physical Cast |
|---|---|---|---|
| Local playback regression | Existing JVM suite | Existing playback suite unchanged (local path untouched; `Transport`-local refactor pinned by it) | — |
| Local → remote transfer | Capture rules (§6.2) | Model stopped and `IDLE`; session player swapped; first `Load` has entry, pos and autoplay; **no local audio** (invariant test) | Latency, audible gap |
| Remote → local return | Recovery rules 1–7 table-driven | Each disconnect case with `FakeCastLink`; local resumes at the expected entry and position | Real `SessionEnded` codes, position accuracy |
| Shuffle and repeat | `afterRemoteTrackEnded` with REPEAT_OFF/ALL/ONE | With `NezhShuffleOrder`: remote advances in play order; controllers see the same timeline order (`QueueSnapshot`) | — |
| Duplicate entries | `contentId` parse | Same track twice: two `seq`, correct entry each, stale status of the first dropped | — |
| Next/previous | Previous threshold on the remote estimate | Through `MediaController` (Nezh UI path) and the external command set | Bluetooth/lock screen buttons |
| Queue mutations | — | Each row of §5.4, including removal of the loading entry | — |
| Sleep timer | End-of-song decision | `At` pauses the remote; `EndOfSong` stops after the track and clears the timer | Screen-off long run |
| Session persistence | `PositionSource` selection | Process kill during remote: restore is local, paused, at the last remote estimate saved; no stale local position saved while remote | — |
| Stale callbacks | `gen`/`seq` filters | Reordered and duplicated events; events after `stop()`; posts after thread quit | — |
| Disconnect during loading | — | `SessionEnded` while `RemoteLoading` | Yes, once |
| Disconnect during track transition | — | `SessionEnded` between end-of-track and `LoadResult` | Yes, once |
| Receiver disappearance | Suspend timeout decision | Suspended → resumed; suspended → timeout | Pull receiver power, Wi-Fi off |
| Errors | Mapping table §8 | Each delivery failure; `MediaError` 102/103/104/905; skip limits | Real codes per format |
| API 23 | — | The full instrumented matrix with `FakeCastLink` (no SDK needed) | Phone on API 23: not available ([Q9]) |

**Needs hardware only:**
- real session codes;
- receiver format support;
- receiver range pattern on seek;
- transfer latency;
- external controls on a real session;
- long screen-off sessions.

---

## 10. Implementation sequence (each stage independently verifiable)

| Stage | Content | Proof | Production classes touched |
|---|---|---|---|
| **S1 Spike (test-only)** | Verify [A1] `setPlayer` swap with a `ForwardingPlayer` on `NezhPlayback`; [A4]/[A5] model in `IDLE` keeps `NezhShuffleOrder`, transitions, next index, commands; [A2] Media3 periodic position reads the overridden getter; [A7] focus and wake lock released in `IDLE` | Instrumented tests in `androidTest` only | None |
| **S2 Move delivery to main** | `CastMediaServer`, `HttpRange`, `SafOpenedMedia`, `CastFormatPolicy` into `playback/cast/` (no Cast SDK); lab imports them; `closeConnectionsFor` | Moved JVM and instrumented tests green on 23/29/37 | New package only |
| **S3 Pure core** | State machine transitions, recovery rules, `afterRemoteTrackEnded`, skip decision, `deliveryChoice`, position estimate | JVM tests | New files |
| **S4 Seams, local only** | `Transport` (local impl), `PositionSource`, skip decision extracted from `ErrorRecovery`, `SleepTimerKeeper` via `Transport` | Existing local suites unchanged and green; no behavior change | `PlaybackService` (`insert`, `playEntry`, `ErrorRecovery`, `SessionKeeper`, `SleepTimerKeeper`) |
| **S5 Remote mode with fakes** | `CastModeController`, `RemoteSessionPlayer`, `CastDelivery`, `FakeCastLink`/`LoopbackCastLink` | Instrumented matrix §9 on 23/29/37; invariant "never two outputs" | `PlaybackService` (`onCreate`, `onDestroy`, `onTaskRemoved` wiring) |
| **S6 Real gateway (Debug)** | `CastGateway` on the SDK (Debug only, like the lab); minimal Debug entry point | Physical test on the Moto + Chromecast with live `logcat` (owner's permission) | `NezhApplication` (lazy gateway, Debug) |
| **S7 Hardware matrix** | Disconnect cases, errors, formats, external controls | Physical report | — |
| **S8 Release enablement** | Only after [Q2]: dependency in `implementation`, options provider and manifest in main, R8 check, UI entry point ([Q7]) | Release build; `lintVitalRelease` | Gradle, manifest, UI |
| **F (separate, if Q1 approved)** | Conversion feasibility F1–F4 | Measured report | None until approved |

---

## 11. Production classes affected (future implementation)

| Class | Change | Scope |
|---|---|---|
| `PlaybackService` | Create and stop `CastModeController`; `Transport` at the four call sites; `SessionKeeper`: `PositionSource` and remote timer hook; `SleepTimerKeeper`: `Transport` and `endOfSongReached()`; `ErrorRecovery`: shared decision and `onRemoteFailure`; `onTaskRemoved`/`onDestroy` | Medium; no change to queue algorithms |
| `PlaybackErrors.kt` | Remote error classification next to `classifyPlaybackError` | Small |
| `NezhPlayer.kt` | None (title resolution reused by `RemoteSessionPlayer`) | — |
| `PlayerConnection` | Optional casting indicator ([Q7]) | Small |
| `NezhApplication` | Lazy `CastGateway` | Small |
| New in `playback/cast/` | `CastGateway`, `CastModeController`, `RemoteSessionPlayer`, `CastDelivery` + moved lab classes | New |
| Debug lab | Reuses the moved classes | Small |
| Gradle and manifest (S8 only) | Cast SDK in Release, options provider | Needs [Q2] |

**Untouched:** `NezhShuffleOrder`, `PlayNextAnchor`/`QueueMoves`, `PlaybackSessionStore`, Room, `buildNezhPlayer`, `NezhRenderersFactory`, the ALAC decoder, `SessionPlayer`.

---

## 12. Risks, open questions and decisions requiring approval

### Main technical risks

1. **`RemoteSessionPlayer` listener filtering:** a missed or duplicated event leaves controllers (notification, Bluetooth, the UI) with stale state. Mitigation: S1 spike plus instrumented tests through a real `MediaController`.
2. **Assumptions [A1]–[A7]** (session player swap, model in `IDLE`, periodic position): if [A1] fails, the fallback is a mode flag inside a new session player, which then touches the local path. That would need re-approval.
3. **Process lifetime while remote is paused:** Media3 leaves the foreground when not playing. The service may then be stopped, taking the server with it, while the receiver still holds the session. It needs a defined rule: end remote mode when the service is destroyed (§3.5 already does this), plus measurement.
4. **Screen-off delivery:** Wi-Fi or CPU sleep may starve the receiver. A Wi-Fi lock only while remote is playing is plausible but unmeasured (Stage 3).
5. **B1 gaps between tracks:** a full load per track; latency is unknown until the hardware test.
6. **Receiver variability:** documented formats are not guaranteed for every device. "Failed on this receiver" memory plus conversion only partly covers it.
7. **SDK lifetime:** `CastContext` cannot be released ([F] stage 5); it stays until process death once used.

### Questions for the owner

| # | Question |
|---|---|
| **Q1** | Conversion: there is no prior decision on record (discrepancy 8). Approve a feasibility investigation (F1–F4), and is lossy AAC (F2) acceptable or only lossless WAV (F1)? |
| **Q2** | Release: license review of `play-services-cast-framework` (proprietary) and of its `datatransport` telemetry against "no analytics". Blocks S8. |
| **Q3** | Involuntary disconnects (receiver gone, suspend timeout, transfer failure): resume local **playing** as the fixed rule says, or come back **paused** to avoid unexpected sound from the phone? And the suspend timeout (proposed 20 s)? |
| **Q4** | After a process death during remote playback, Nezh does not reconnect or stop the receiver (no resume): accepted? |
| **Q5** | Volume keys and Bluetooth volume during Cast: control the receiver volume (`DeviceInfo` remote with volume) in B1, or later? |
| **Q6** | Artwork on the receiver: out of B1? |
| **Q7** | UI entry point and indicator: where (Now Playing menu, a Cast button)? This is product scope. |
| **Q8** | `NOT_DOCUMENTED` formats without conversion: try the original (the receiver decides, Nezh reports the error) or refuse before loading? |
| **Q9** | API 23 on a real device with Cast: no such device is available. Accept emulator-only coverage for API 23? |

**Decisions taken in this design that you should confirm:**
- The model ExoPlayer stays `IDLE` as the queue model in remote mode.
- The session player is swapped (not modified).
- Seek coalescing (one in flight).
- `contentId = "nezh:<entryUuid>:<seq>"`.
- One live token per load, with old connections closed on track change.
- The 5 s disconnect fallback.
