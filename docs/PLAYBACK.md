# Nezh — Playback

## 1. Scope and priorities

Playback is Nezh's highest technical priority.

The playback system must preserve:

- Reliable local audio playback.
- Background playback independent of the UI lifecycle.
- Android media session and notification controls.
- Bluetooth and external media controller integration.
- Audio focus and correct playback state transitions.
- Playback error handling.
- Queue identity, ordering and user-controlled shuffle.
- Session persistence and restoration.
- Supported audio formats and the ALAC decoder fallback.

Do not introduce a second playback engine, a parallel queue or another mechanism that competes with the established playback architecture.

For library scanning, metadata and storage behavior, see `LIBRARY.md`. For playback-related screens and interactions, see `UI.md`.

## 2. Playback architecture

### Service and player ownership

- `PlaybackService` is an Android `MediaSessionService`.
- The service owns the ExoPlayer instance and the `MediaSession`.
- Both live on the dedicated `HandlerThread` named `NezhPlayback`.
- `playerHandler` is the access point for that thread.
- Every player/session access and callback happens on the player thread.
- The service is the authority for live playback state and queue mutations.

The UI must not access ExoPlayer directly.

### UI connection

`PlayerConnection` communicates with the session through a `MediaController` on the main thread.

- `MainActivity` connects in `onStart`.
- It disconnects in `onStop`.
- UI commands are sent through the controller.
- Player state is exposed to the UI through the connection's published state.
- Commands must not be issued without a valid controller.

The UI must not block the main thread waiting for the player thread, except for the existing session creation in `PlaybackService.onCreate`.

### Service lifecycle

- The service runs as a `mediaPlayback` foreground service.
- System UI, notifications, Bluetooth and other controllers can bind to the session.
- `onTaskRemoved` stops the service when nothing is playing.
- Ongoing playback continues after the application task is removed.

Playback must not depend on whether `MainActivity` or a particular screen is visible.

## 3. Queue architecture

Queue management is a core feature. Preserve the existing architecture and semantics.

### Queue identity

- Every queue entry has a unique UUID, stored as `QueueItem.entryId`.
- `PlaybackService` assigns the entry ID.
- Multiple appearances of the same track are independent queue entries.
- A track ID is not a queue-entry identity.

Do not identify queue entries by their track ID or file URI.

### Queue mutation commands

Queue edits are serialized through custom `MediaSession` commands and identified by entry ID:

- `SET_SHUFFLE`
- `MOVE_ENTRY`
- `PLAY_NEXT`
- `ADD_TO_QUEUE`
- `REMOVE_ENTRY`
- `CLEAR_UPCOMING`
- `PLAY_ENTRY`
- `RELOCATE_ENTRIES`

Trusted controllers do not receive the standard shuffle command. Standard queue moves are refused by the session's `ForwardingPlayer`.

Queue replacement, transport controls and repeat continue to use standard Media3 commands.

Do not bypass the session command path with direct UI-side queue mutation.

### Shuffle

Shuffle is implemented by `NezhShuffleOrder`, including its explicit order state. It is not a random sort of the queue.

Established behavior:

- With shuffle enabled, manual moves change the shuffle order, not the base playlist.
- Turning shuffle off restores the base order starting from the current song.
- Turning shuffle on creates a new shuffle order.
- The order must remain predictable and consistent with the visible play order.

### Reordering

`QueueTab` supports drag-and-drop and the accessibility actions «Subir» and «Bajar» in both shuffle modes.

- The displayed list always represents the actual play order.
- `PlayerConnection.moveInQueue` receives positions in the displayed order, using `QueueSnapshot.shownOrder()`.
- Pending optimistic moves are included.
- Positions are translated through `dropAfter` in `QueueMoves.kt`.
- The command carries `expectShuffle`.
- The current song cannot be moved.
- Reordering is unavailable while `PlaybackUiState.shuffleChanging` is true.
- Moves are displayed optimistically and correlated by `opSeq`.
- A refused move produces one snackbar.

### Play Next block

`PLAY_NEXT` inserts a new entry after the upcoming block member that is latest in play order. If no block member exists, it inserts immediately after the current entry.

Insertion updates both the queue and shuffle order through a one-time `NezhShuffleOrder.NextInsertion`.

A member leaves the block when it is moved, removed, played or skipped past.

The block is cleared when:

- Shuffle changes.
- `CLEAR_UPCOMING` is executed.
- The queue is replaced.
- A song starts in an empty queue.
- The queue becomes empty.

`PlayNextBlockKeeper` also clears and returns when the timeline becomes empty.

### Append and next-track behavior

- `ADD_TO_QUEUE` appends at the end of the queue and play order.
- When the queue is empty or finished, both `PLAY_NEXT` and `ADD_TO_QUEUE` start the inserted song.
- Next-track availability is determined by `PlaybackUiState.canSkipToNext`, based on Media3's `COMMAND_SEEK_TO_NEXT`.
- Repeat All wraps around.
- Library-wide «Aleatorio» replaces the queue with every library track, enables shuffle and starts at a random track through `PlayerConnection.shuffleAll`.

## 4. Playback session persistence

The last playback session survives process death and device restarts.

It includes:

- Queue entries and their unique IDs.
- Queue order.
- Current entry and playback position.
- Shuffle state and its exact order.
- Repeat mode.
- Play Next block membership.

A restored session is always paused.

### Storage model

Persistence is implemented with Room:

- `playback_session`: a single row with `id = 0`.
- No row means no session has ever been saved.
- A row without queue entries means the user explicitly emptied the queue.
- `playback_queue_entries`: stores `queueIndex`, unique `entryId`, `trackId`, `documentUri` and `shufflePosition` when shuffle is active.
- Queue entries have no foreign key to `tracks`.

Implementation: `PlaybackSessionStore` and the pure model in `PlaybackSession.kt`.

### Ownership

- `PlaybackService`, through `SessionKeeper` on `NezhPlayback`, is the only writer and restorer.
- ExoPlayer is the authority for live playback state.
- `NezhShuffleOrder` is the authority for playback order.

Do not introduce another session writer or restore path.

### Restore procedure

The following steps form an ordered sequence. They must not be reordered, executed concurrently or otherwise altered without specific owner approval.

- The saved session is read in the background when the service is created.
- It is applied directly to ExoPlayer on the player thread, never through `MediaController`.
- Shuffle and repeat are applied to the empty queue.
- `setMediaItems` restores saved IDs, current entry and position.
- `setShuffleOrder(NezhShuffleOrder.ofPlayOrder(...))` restores the exact play order.
- The Play Next block is restored.
- `playWhenReady` is set to `false`.
- `prepare()` prepares the restored items.

Items are resolved from the library index when possible, otherwise from the saved `documentUri`.

Any user queue change before restoration is applied cancels the restore. Nothing is saved until restoration has been applied or abandoned.

### Save behavior

- Queue, current-entry, shuffle and repeat changes save the complete session.
- `Player.Listener.onEvents` observes relevant player changes.
- Queue commands trigger an explicit save.
- Play/pause, seek, stop and end save the position.
- Position is also saved every 10 seconds while playing.
- `onDestroy` is not a save point.
- Saves use one writer thread and merge into the latest session.
- Each save uses one transaction.
- The player thread never waits for Room.

### Deliberately absent mechanisms

There is no boot receiver, media button receiver or `onPlaybackResumption` implementation for session restoration.

The session is restored only when Nezh or another controller starts the service.

Do not add automatic startup or background restoration without explicit approval.

## 5. Library interaction

Playback uses the library as its source of available tracks, but the queue has its own entry identity and persistence.

### Queue pruning after folder removal

`MainActivity.keepQueueWithinLibrary` and `QueueFilter` handle entries belonging to folders the user removed.

- If the track is still in another configured folder, its queue entry is relocated to that folder, even if Nezh does not have permission for it at that moment.
- Otherwise, the entry leaves the queue.
- Relocation preserves the entry ID, queue position, shuffle position and Play Next membership.

The operation uses `TrackDao.locations` and `preferredLocations`.

The relocation is coordinated before folder removal:

`MusicLibrary.removeFolder(key, beforeRemoval)` → `PlaybackSessionStore.relocate` → live service through `RELOCATE_ENTRIES`.

If relocation does not start within 2.5 seconds, it is cancelled. Once started, it is awaited for up to 10 seconds. If it does not finish, the folder is not removed and the existing folder-save failure notice is shown.

Entries belonging to folders that lost permission, are unavailable or are still scanning remain in the queue. They report the existing error when played. This behavior is an owner decision dated 2026-12-02.

## 6. Audio formats and decoder fallback

Nezh uses Media3/ExoPlayer for playback and includes a Java ALAC decoder as a fallback on devices without native ALAC decoding.

The decoder and renderer integration are established components.

- Do not introduce another playback engine.
- Do not modify the ALAC decoder or renderer integration without a concrete reason and explicit approval.
- Preserve existing format compatibility behavior.
- Do not change or replace third-party decoder code without following `THIRD_PARTY.md`.

Format compatibility evidence, fixtures and test limitations belong in `LIBRARY.md` and `TESTING.md`.

## 7. Cast playback

### Status and release boundary

**Cast is currently Debug-only and remains provisional.**

The Cast SDK integration is not approved for Release. The SDK's licensing and telemetry implications remain unresolved, including Google analytics behavior without a publicly documented disable option.

The Release APK must remain free of Cast SDK, MediaRouter and Cast gateway resources.

Do not add Cast dependencies or implementation to Release as part of unrelated work. Any future Release integration requires a separate owner decision after the licensing and telemetry review.

### Architecture

Nezh uses the official Google Cast SDK directly in the Debug implementation.

It does not use Media3 `CastPlayer`: the local player and MediaSession live on `NezhPlayback`, while the Cast gateway operates on the main thread. The looper mismatch makes the direct SDK integration the established approach.

- Local ExoPlayer and MediaSession remain in `NezhPlayback`.
- The local player acts as the queue model while a remote track is playing.
- The Cast gateway runs on the main thread.
- Cast is user-initiated; `CastContext` is not initialized as continuous background work.
- The remote delivery model handles one track at a time.
- A temporary tokenized HTTP server serves the original SAF media to the receiver.
- The server remains available while remote playback is active, including pauses.
- Original files are not modified.
- No extra wakelocks, polling or recurring background work are introduced.

### Delivery and metadata

The Cast delivery path separates audio delivery from artwork delivery.

Remote metadata includes the current track's:

- Title.
- Artist.
- Album.
- Album artist.
- Album artwork.

`loadEntryId` ties metadata to the exact queue entry being delivered. Generation, sequence and state checks prevent stale asynchronous delivery from replacing metadata for a newer track.

Artwork is an independent resource with its own token. Artwork failure or a 404 must not affect audio delivery. `httpOutcome(seq)` represents the audio outcome only.

### Established behavior decisions

- User-initiated Cast disconnection resumes playback locally. This does not apply to an unexpected connection loss; see "Recovery and disconnection".
- The HTTP server remains available for the duration of remote playback.
- Incompatible tracks are skipped.
- Original media files remain unchanged.

Do not reinterpret these decisions or change them as incidental cleanup.

### Recovery and disconnection

Cast recovery must respect the actual remote session state and the user's playback intent.

The implementation has evolved to include command-result reporting and on-demand recovery when a command fails or its outcome is indeterminate, or when the observed remote position appears to have advanced beyond the end without a confirmed `FINISHED` state.

A recovery request may reload the current track from the destination/position when the receiver's load state is unavailable, while preserving the intended play/pause state.

Do not introduce continuous status polling as a recovery mechanism.

A lost phone-to-receiver connection does not necessarily mean the receiver stopped playing. The receiver may continue playing buffered media after the phone disconnects. UI state and notifications must not claim that playback stopped unless that is confirmed.

User-initiated disconnection and unexpected phone-to-receiver connection loss are distinct scenarios:

- User-initiated disconnection: playback resumes locally.
- Unexpected connection loss: the receiver may continue playing buffered media, the phone remains silent and the Cast UI reports the disconnected state.

Do not treat an unexpected connection loss as an intentional user disconnection, and do not automatically resume local playback because of it.

The user-approved Wi-Fi-loss behavior on the physical Home Mini was: the receiver could continue playing, the phone remained silent, and the Cast UI showed the disconnected state. Manual reconnection started a new session and did not preserve the previous track position.

The connection-loss notice should be a single, non-repeating snackbar:

"Se perdió la conexión con el dispositivo Cast. La música podría seguir reproduciéndose en él."

### Known validation limitations

Automated tests do not replace physical receiver validation.

Physical receiver validation requires explicit owner authorization for the specific task before accessing or operating the receiver. The Moto G7 Plus authorization policy in `TESTING.md` does not authorize access to any other physical device, including `cine` and `traidor`.

The following behaviors have required or still require hardware observation:

- Receiver suspension and reconnection.
- Receiver power loss and restoration.
- Wi-Fi loss while remote playback is active.
- WAV and other format behavior on actual receivers.
- Remote metadata and artwork display.
- Remote volume control and Android media controls.
- Ensuring the phone does not play audio simultaneously with the receiver.
- Accurate Now Playing state while the receiver is disconnected or suspended.

The Google Home Mini (`traidor`) and the other physical receiver (`cine`) have shown receiver-specific behavior. Do not generalize a result from one receiver to all Cast devices.

Remote volume control is a separate concern from local phone volume. Do not claim it is implemented unless verified in the current code and on hardware.

### Diagnostics

Cast diagnostics must make it possible to distinguish:

- Phone-to-receiver connection loss.
- Receiver playback continuing independently.
- Receiver-side media errors.
- Command failure or indeterminate command results.
- Track completion.
- Recovery and reload attempts.

Preserve useful diagnostic information. Do not add continuous logging or polling that violates Nezh's resource constraints.

## 8. Change constraints

The following changes require explicit owner approval of that specific change. Approval of a general task does not authorize them:

- Replacing ExoPlayer or the MediaSession architecture.
- Moving player/session ownership to another thread or component.
- Introducing another playback engine or queue.
- Changing queue identity, shuffle semantics or session persistence.
- Changing database persistence or restore behavior.
- Changing established format compatibility or the ALAC decoder.
- Adding a boot receiver, automatic service startup or recurring background work.
- Adding Cast to Release or changing its SDK integration boundary.
- Changing established Cast disconnect, delivery or recovery behavior.

For every playback change:

1. Inspect the relevant implementation and tests first.
2. Identify the smallest set of files needed.
3. Preserve queue identity and session behavior.
4. Add or update targeted tests.
5. Run the relevant automated tests and builds.
6. State exactly what was not verified, especially physical playback and receiver behavior.

See `TESTING.md` for commands, test environments, known limitations and hardware authorization rules.