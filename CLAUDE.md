# Nezh — Project Instructions

## 1. Project overview

Nezh is an Android local music player focused on owning and controlling the user's music library.

Product vision: **"Your music. Your rules."**

Nezh aims to be the Android music player that puts the user's local music, playback reliability, and queue control first.

It is an offline-first application. It must not depend on streaming services, user accounts, cloud infrastructure, or an internet connection for normal playback.

### Product principles

- Local music playback is the primary purpose.
- Playback reliability takes priority over visual features.
- The user controls which folders are scanned.
- Avoid indexing unrelated audio such as messaging-app voice notes unless the user explicitly chooses those locations.
- Queue management is a core feature, not an afterthought.
- Shuffle must remain predictable and respect user control.
- Support standard Android media controls and Bluetooth controls.
- Keep the application maintainable, stable, and reasonably lightweight.
- No advertisements, subscriptions, accounts, streaming, analytics, or cloud services without explicit approval.
- Prefer practical, native-feeling UI over unnecessary visual complexity.
- Do not imitate other music players blindly. Preserve Nezh's own visual identity.

## 2. Current technical baseline

The following technologies are part of the current project baseline:

- Language: Kotlin.
- UI: Jetpack Compose.
- UI components: Material 3.
- Build system: Gradle.
- Build scripts: Kotlin DSL.
- Dependency catalog: `gradle/libs.versions.toml`.
- Android application module: `:app`.
- Namespace: `com.hachicorp.nezh`.
- Application ID: `com.hachicorp.nezh`.
- Minimum SDK: API 23.
- Compile SDK: API 37.
- Target SDK: API 37.
- Android Gradle Plugin: 9.5.2.
- Kotlin: AGP 9 built-in Kotlin support. The `kotlin-android` plugin is not applied; the compiler version is determined by AGP.
- Compose compiler plugin (`org.jetbrains.kotlin.plugin.compose`): 2.2.10 (the `kotlin` entry in the version catalog).
- KSP: 2.3.14 (used by the Room compiler).
- Java source/target compatibility: 11.
- Gradle wrapper: 9.6.0.
- Gradle configuration cache: enabled (`gradle.properties`).
- Media3: 1.11.1 (`media3-exoplayer`, `media3-session`).
- Room: 2.8.5.

The project uses a single Android application module.

Playback is based on Android Media3. Room is used for persistent library data. Folder access is based on Android Storage Access Framework.

A Java-based ALAC decoder is integrated as a fallback for devices without native ALAC decoding support.

These versions describe the known project baseline. Always inspect the actual Gradle configuration and source code before changing or relying on a particular implementation detail.

**Do not assume a feature or dependency is absent simply because it is not mentioned in this document. Inspect the project first.**

### Established architecture

These are current design decisions. Changing any of them requires approval (Section 3).

- **Dependency wiring:** manual, without a DI framework. `NezhApplication` creates the app-wide objects lazily (database, artwork cache, `MusicLibrary`) and owns an application `CoroutineScope` with a `SupervisorJob`. Do not introduce Hilt, Koin, or another DI framework without approval.
- **UI state:** there is currently no Jetpack `ViewModel` and no Navigation Compose.
  - `MusicLibrary` and `SectionStore` (the bar's sections) live in `NezhApplication` and survive Activity recreation. `MainActivity` creates the `PlayerConnection`.
  - The main navigation is a single saveable `Destination` value held by `PlayerScreen` (see "Main navigation" in Section 8).
  - Adopting `ViewModel` or Navigation Compose is an architecture change and requires approval, even when a roadmap item (search, artist/album browsing) seems to call for it.
- **Playback process model:**
  - `PlaybackService` is an exported `MediaSessionService` running as a `mediaPlayback` foreground service, so system UI, notifications, Bluetooth, and other media controllers can bind to it.
  - The player and the `MediaSession` live on a dedicated `HandlerThread` (`NezhPlayback`), accessed through `playerHandler`. Every access to the player or the session, and every player and session callback, happens on that thread.
  - The UI never touches the player directly. `PlayerConnection` talks to the session through a `MediaController` on the main thread.
  - `onTaskRemoved` stops the service when no playback is ongoing; ongoing playback continues after the task is removed.
- **Release build:** R8 optimization is enabled for the `release` build type (`optimization { enable = true }`) with `packageScope` limited to `androidx.**`, `kotlin.**`, and `kotlinx.**`. Consider its impact on any code that relies on reflection, and build Release when a change could be affected by it.
- **Backup:** `android:allowBackup="false"`. The library index, artwork cache, and settings are not included in Android backups. Do not change this without approval.

## 3. Roles and decision-making

The project owner has final authority over product scope and architectural decisions.

Your role is to:

- Implement explicitly approved tasks.
- Investigate technical problems.
- Write and maintain tests.
- Review existing implementations.
- Identify risks and technical debt.
- Recommend improvements with clear reasoning.

You may recommend architectural changes, libraries, or improvements, but explain the reason, alternatives, trade-offs, and impact before implementation.

### Approval required

Do not independently:

- Change the application architecture.
- Add or replace major dependencies.
- Introduce third-party libraries, codecs, or externally sourced code.
- Change minSdk, targetSdk, compileSdk, namespace, or application ID.
- Introduce new Gradle plugins.
- Add new modules or architectural layers.
- Change database schemas or persistence strategies.
- Introduce network services, analytics, or external APIs.
- Perform broad refactors unrelated to the assigned task.
- Remove existing functionality, files, or compatibility without justification.
- Change established product behavior.

When a task requires one of these changes, stop and ask for approval.

Small implementation details within an approved task may be decided independently, provided they do not change architecture, product behavior, or introduce additional obligations.

## 4. Licensing and third-party code policy

**This is a mandatory project rule.**

Before proposing or implementing any dependency, library, codec, third-party code, or externally sourced implementation that may introduce copyright, licensing, attribution, distribution, or commercial obligations:

1. Identify its origin and exact version or commit.
2. Inspect the actual license and relevant source-file notices.
3. Identify attribution, redistribution, source-disclosure, modification, and other applicable obligations.
4. Explain the implications for Nezh, including APK distribution and the public repository.
5. Present the findings to the project owner.
6. Wait for explicit approval before integration.

Do not assume that a library is safe because it is popular, open source, or used by other projects.

Do not assume that downstream projects' practices establish permission or resolve licensing uncertainty.

Do not remove, merge, rewrite, or simplify existing copyright notices or license texts.

Preserve third-party source attribution, license files, provenance documentation, and required notices.

The existing Java ALAC decoder and its associated license documentation must be treated as established project components. Do not replace, rewrite, or alter their licensing documentation without explicit approval.

### Byte-for-byte protected files

`.gitattributes` marks the following paths `-text`, which disables end-of-line conversion on every checkout:

- `app/src/main/assets/licenses/**`
- `app/src/main/java/com/beatofthedrum/alacdecoder/**`
- `third_party/java-alac-decoder/**`

Their contents fall into three groups.

1. **Upstream license texts, verbatim.** `ThirdPartyNoticesTest` (`app/src/test/java/com/hachicorp/nezh/ui/ThirdPartyNoticesTest.kt`) verifies their SHA-256:
   - `app/src/main/assets/licenses/Apache-2.0.txt`
   - `app/src/main/assets/licenses/BSD-java-alac-decoder.txt`, which must also be identical to `third_party/java-alac-decoder/license.txt`
   - `app/src/main/assets/licenses/Hammerton-ALAC-decoder.txt`, which must also be identical to `third_party/java-alac-decoder/LICENSE-Hammerton.txt`
   - `app/src/main/assets/licenses/MIT-checker-qual.txt`
2. **Third-party source and upstream files** from the Java Apple Lossless Decoder at upstream commit `afd5bf30`. `third_party/java-alac-decoder/SOURCE.md` lists their upstream Git blob ids. No automated test checks them; `git hash-object <file>` must equal the listed blob for each unmodified file.
   - Unmodified: `AlacFile.java`, `LeadingZeros.java`, and `Defines.java` in `app/src/main/java/com/beatofthedrum/alacdecoder/`, plus `third_party/java-alac-decoder/license.txt` and `README`.
   - Modified by Nezh: `AlacDecodeUtils.java`. The changes are documented in `NEZH-CHANGES.md` and `nezh-changes.diff`.
3. **Nezh-authored files.**
   - `app/src/main/java/com/beatofthedrum/alacdecoder/AlacPacketDecoder.java`: an adapter written for Nezh that lives in the third-party package.
   - Provenance documentation: `third_party/java-alac-decoder/SOURCE.md`, `NEZH-CHANGES.md`, and `nezh-changes.diff`.
   - Library list snapshots: `app/src/main/assets/licenses/androidx-libraries.txt` and `media3-libraries.txt`. `ThirdPartyNoticesTest` checks their format, not their hash.

Rules:

- Do not edit, reformat, re-encode, normalize line endings, or apply automatic code cleanup to any file in these paths.
- Do not change their `.gitattributes` entries.
- Any change to group 1 or 2 requires explicit approval and must update the provenance documentation.
- Group 3 may change only as part of an approved task, such as a dependency update that changes the shipped library lists. Keep them consistent with what the APK actually ships.

Do not reintroduce FFmpeg or its previous integration without explicit approval and a new licensing review.

If licensing is unclear, stop and explain the uncertainty rather than making assumptions.

## 5. Engineering principles

Follow Clean Code principles and the project’s existing architecture.

- Prefer simple, readable, maintainable Kotlin.
- Follow official Android and Kotlin conventions.
- Prefer immutable data structures where practical.
- Keep UI code separate from business logic.
- Avoid unnecessary abstractions and premature optimization.
- Do not duplicate logic.
- Handle errors explicitly; do not silently swallow exceptions.
- Avoid blocking the main thread.
- Use coroutines for asynchronous work when appropriate.
- Respect Android lifecycle and background execution restrictions.
- Request only the permissions required by a feature.
- Preserve user data and avoid destructive operations.
- Consider API 23 compatibility when implementing Android features.
- Reuse existing components and mechanisms instead of creating parallel implementations.
- Make the smallest change that correctly solves the assigned problem.

Do not create an elaborate architecture before actual requirements justify it.

KISS (Keep It Simple, Stupid): Prefer the simplest solution that correctly satisfies the requirements. Avoid unnecessary abstractions, layers, indirection, configuration, dependencies, and premature generalization. Do not complicate working code to anticipate hypothetical future needs.

### Development approach

Follow this sequence:

1. **Make it Work:** implement the requested behavior correctly.
2. **Make it Right:** improve clarity and maintainability without expanding scope.
3. **Practice:** validate the result through appropriate tests and builds.

Prefer tests before or alongside implementation when practical.

## 6. Android application guidelines

- Use Jetpack Compose for new UI.
- Keep composables focused and reusable when appropriate.
- Do not put database, file-scanning, or playback logic directly inside composables.
- Keep playback behavior independent from screen lifecycle.
- Treat background playback and media-session integration as dedicated concerns.
- Prefer Android Storage Access Framework or other approved storage APIs for user-controlled file access.
- Never scan the entire device storage without explicit product approval.
- Do not assume filesystem paths are always directly accessible on modern Android versions.
- Preserve Android media controls and Bluetooth integration.
- Avoid changing playback behavior as a side effect of visual UI changes.

## 7. Music library and playback

### Library

The library is based on user-selected music folders.

Respect existing behavior for:

- SAF folder permissions.
- Folder persistence.
- Background scanning and indexing.
- Metadata extraction.
- Artwork handling and caching.
- Exclusion of `.nomedia` subtrees.
- Track identity (`TrackIdentity`): SAF authority plus document id. The same file reached through nested authorized folders is one track. Content hashes are deliberately not used.
- Inaccessible folders.

There is currently no detection of duplicate songs by content or metadata. Duplicates inside the playback queue are allowed by design (see Queue management).

#### SAF permissions as the source of truth

- Persisted SAF permissions are the only authority for reading a folder. Room rows describe what Nezh knows about folders and tracks; they never grant access.
- Folders that lose their persisted permission are marked, never removed automatically.
- `FolderStore` (SharedPreferences) holds the folder list format used before the Room index existed. It is kept only for the one-time migration into Room.

#### Artwork storage

- Covers are stored in a private persistent directory (`filesDir/artwork`), not in `cacheDir`, which Android may clear at any time.
- The cache deduplicates covers by image hash and enforces a size budget (`ArtworkCacheManager.DEFAULT_BUDGET_BYTES`, currently 100 MB). Eviction may remove covers that tracks still reference; they are regenerated as needed.

#### Room schema and migrations

- The database (`NezhDatabase`, file `nezh-library.db`) is at schema version 1 with `exportSchema = true`. Schemas are exported to `app/schemas/` and versioned in Git.
- Every schema change requires prior approval (Section 3).
- An approved schema change must:
  - increment the database version;
  - provide an explicit `Migration` that preserves existing user data;
  - commit the newly exported schema JSON alongside the code;
  - include a migration test.
- Do not use `fallbackToDestructiveMigration` or any other mechanism that silently deletes user data.
- Do not edit exported schema files manually.
- The playback queue is intentionally not stored in the library database today. Queue persistence is a separate roadmap item (Section 8), and its storage strategy requires approval.

Do not modify Room, SAF, scanning, or indexing unless directly required by the assigned task and approved.

### Playback

Reliable playback is the highest technical priority.

The application uses Media3 and its existing playback architecture.

Preserve:

- Background playback.
- Media session behavior.
- Notification controls.
- Audio focus handling.
- Playback error handling.
- Existing supported formats and decoder fallback behavior.
- Queue identity and current playback state.

Do not introduce a second playback engine or parallel queue implementation.

Respect the playback threading model described in Section 2: player and session access only on the player thread, and UI access only through `PlayerConnection` and its `MediaController`. Do not block the main thread waiting on the player thread, except for the existing session creation in `PlaybackService.onCreate`.

Do not modify the ALAC decoder or renderer integration without a concrete technical reason and explicit approval.

### Queue management

Queue management is a central product feature.

Preserve the existing queue architecture and behavior.

When implementing queue features, consider:

- Current track identity.
- Pending tracks.
- Playback history.
- Duplicate tracks.
- Shuffle state.
- Repeat state.
- Manual reordering.
- Next-track behavior.
- Queue replacement versus insertion.

Do not treat shuffle as a simple random sort if the existing implementation maintains additional state.

Manual queue operations must not unexpectedly interrupt current playback or corrupt playback history.

Reuse the existing shuffle and queue mechanisms wherever possible.

The queue currently exists only within the playback session. It is not persisted and is lost when the app process dies. Do not assume queue persistence exists.

## 8. Current product status and roadmap

This section describes known project status, not a substitute for inspecting the actual source code.

### Existing functionality

The project already includes:

- Local music playback.
- User-selected music folders.
- Persistent library indexing using Room.
- Metadata and album artwork handling.
- Media3-based playback.
- Background playback and media notifications.
- Queue and shuffle functionality.
- ALAC decoding fallback for devices without native support.
- A third-party licenses screen.
- A library-wide "Aleatorio" action that replaces the queue with the entire music library, enables shuffle, and starts at a random track (`PlayerConnection.shuffleAll`).
- Advanced in-session queue management, committed in `d07dd04` (details below).
- Now Playing's segmented seek bar and the cover gestures (lyrics, track swipes, rewind / fast-forward), committed in `937d656` (details below).
- The main navigation: a bottom bar with six sections and the Más screen, committed in `a87970b` (details below).
- Automatic English/Spanish localization (see "Language and localization"). It was implemented after `a87970b`; check `git status` / `git log` to see whether it has been committed.

Do not implement these features again without first inspecting their current implementation.

### Advanced queue management (committed in `d07dd04`)

The feature was implemented in five stages and integrated by the owner in a single commit. Its decisions, validation, residual risks and process deviations, as recorded at approval:

- Advanced queue management, implemented in stages. Progress:
  - Stage 1 (completed and approved): a unique id (UUID) for every queue entry, assigned by `PlaybackService` and exposed as `QueueItem.entryId`.
  - Stage 2 (completed and approved): serialized channel of custom session commands, and shuffle moved to it (`SET_SHUFFLE`). Trusted controllers no longer have the standard shuffle command.
  - Stage 3 (completed and approved): manual reordering through `MOVE_ENTRY` (entry ids, relative destination, `expectShuffle`). Without shuffle it moves the playlist; with shuffle it changes only `NezhShuffleOrder`. Standard moves are refused by the session's `ForwardingPlayer`. The UI shows moves optimistically (correlated by `opSeq`) and a snackbar when one is refused.
    - Dragging with shuffle on was deferred to stage 5, which now implements it.
  - Stage 4 (completed and approved): "Reproducir a continuación" and "Agregar a la cola" in each song's menu (only those two actions), and queue edits by entry id.
    - `PLAY_NEXT` inserts right after the play-next anchor while it is upcoming, else right after the current entry, in the queue and in the shuffle order. Existing entries keep their relative order. (In stage 5 the single anchor became the play-next block described below.)
    - `ADD_TO_QUEUE` appends to the end of the queue and, with shuffle, to the end of the play order. Consecutive additions keep their order, and the anchor is not affected.
    - With an empty or finished queue, both start playing the song.
    - Remove, clear upcoming, tapping a queue row, and library pruning use `REMOVE_ENTRY`, `CLEAR_UPCOMING` and `PLAY_ENTRY` by entry id. Replacing the queue, transport controls and repeat stay standard Media3 commands.
    - Insertions with shuffle place the new entry through a one-time `NezhShuffleOrder.NextInsertion` placement, set on the player thread right before `addMediaItem`.
    - The Next buttons in Now Playing and `MiniPlayerBar` use `PlaybackUiState.canSkipToNext`, which is Media3's own `COMMAND_SEEK_TO_NEXT` availability. It follows the queue, shuffle and repeat (Repeat All wraps around; Repeat One does not count).
    - Validated on the emulators and, for the song menu with a real library, on the owner's Moto G7 Plus (`SongMenuOnLibraryTest`, which skips when the library is empty).
    - Known and not yet investigated:
      - `QueueDragUiTest.aRefusedMoveShowsOneMessageAndTheQueueShowsThePlayersOrder` has failed on the first run after an emulator cold boot.
      - `UnicodePlaybackTest.everyUnicodeCombinationIsIndexedWithItsOwnTextAndActuallyPlays` fails intermittently in full playback-package runs (metadata stage).
      - "Play next" with shuffle produces one more Timeline update than without shuffle in large queues; its cause is not proven.
  - Stage 5 (completed and approved, with fixes C1 and `QueueCommandChannelTest`): manual reordering with shuffle on, and the final queue screen. The final technical audit found no known blocking defect and rated it "apto con reservas"; the reservations are listed below.
    - `QueueTab` offers dragging and the accessibility actions "Subir"/"Bajar" in both modes. The list always shows the order that plays. With shuffle on, a move changes only `NezhShuffleOrder`, never the base playlist. The current song cannot be moved.
    - The note asking to turn shuffle off in order to reorder was removed, together with its string (`queue_shuffled_note`).
    - `PlayerConnection.moveInQueue` takes positions in the list shown (`QueueSnapshot.shownOrder()`, pending optimistic moves included) in both modes.
      - It finds the current entry's position in that order; with shuffle on, that is not `currentMediaItemIndex`.
      - It translates a drop with the pure function `dropAfter` (`QueueMoves.kt`): the destination is computed on the order without the moved entry, so it matches `planMove` in the service.
      - It sends `expectShuffle = snapshot.shuffled`.
    - While a shuffle change is on its way (`PlaybackUiState.shuffleChanging`: the shown shuffle mode differs from the snapshot's), the screen shows no drag handle and offers no gesture and no "Subir"/"Bajar". `moveInQueue` refuses the move, and the service keeps checking `expectShuffle`. `canReorder` is a `pointerInput` key, so a drag in progress is cancelled when the change starts.
    - Turning shuffle off restores the base order from the current song. Moves made only while shuffling are discarded, removed songs do not come back, and songs already played while shuffling may be upcoming again. Turning shuffle on again makes a new random order.
    - Removal is unchanged: `REMOVE_ENTRY` by entry id in both modes, the current song protected, history removal kept, and no optimistic view for removals.
    - The play-next block: `PlayNextAnchor` holds an ordered list of entry ids instead of a single anchor.
      - `PLAY_NEXT` inserts after the block member that is upcoming and latest in the play order. The block need not be contiguous. With no upcoming member, it inserts right after the current entry.
      - A member leaves the block when it is moved by hand (wherever it lands) or removed, library pruning included.
      - A member also leaves when it stops being upcoming: it plays, or playback jumps past it. `PlayNextBlockKeeper` (`onMediaItemTransition`, player thread) does this, so going back does not bring it back. Repeat One does not change the block.
      - Moving other songs, and `ADD_TO_QUEUE`, do not change membership.
      - The block is emptied when shuffle changes, by `CLEAR_UPCOMING`, by an accepted queue replacement (`onSetMediaItems`), when a song starts playing in an empty queue, and when the queue becomes empty (fix C1).
    - Fix C1 (crash when the queue is emptied):
      - Defect: with shuffle on and a non-empty block, emptying the queue made `PlayNextBlockKeeper.onMediaItemTransition` call `NezhShuffleOrder.positionOf` on an empty order. The `ArrayIndexOutOfBoundsException` on `NezhPlayback` crashed the app.
      - Two paths triggered it: `REMOVE_ENTRY` with `keepCurrent = false` (library pruning), and the standard `clearMediaItems()`. Media3 reports the transition synchronously, inside the call that empties the queue, before `entryChanged` runs.
      - Fix: if the timeline is empty, the listener empties the block and returns without looking up any position. Only that listener changed; `NezhShuffleOrder` and `PlayNextAnchor` did not.
      - Regression tests in `QueueInsertTest`:
        - Two tests remove every entry or clear the queue. Both crashed the app before the fix, with the same stack trace, and both pass after it.
        - A third removes the current song without emptying the queue. It passed before and after the fix; that path never crashed.
        - The tests also check that, after the queue is emptied, "Agregar a la cola" plays, "Reproducir a continuación" goes right after the current song, and an added song goes last.
      - Every other call to `positionOf` runs only with a non-empty queue (`insertNext`, and `moveEntry` after `indexOfEntry`). Checked by inspection.
    - Fix in `QueueCommandChannelTest.customCommandsRunInTheOrderTheyWereSent` (test only):
      - The test failed intermittently (7/30 and 14/30 in isolated runs, with and without C1): the last result was missing from the list.
      - Cause: Guava's `AbstractFuture.complete()` releases the threads waiting in `get()` before it runs the listeners. The test read the list before the last listener had run. Media3's future is a Guava `AbstractFuture`.
      - Fix: the test waits until all 21 results are recorded, then checks the exact FIFO order `[0..20]` and the final shuffle state as before. After the fix it passed 30/30 in isolated runs.
      - This was a race in the test, not in production: it could only cause false failures, never false passes.
    - Validation of the final code, on emulators only:
      - JVM tests: 211/211.
      - Playback package (API 37): 121/121.
      - UI package (API 29): 33 run, 32 passed, 1 skipped (`SongMenuOnLibraryTest`, which skips when the emulator's library is empty).
      - `assembleRelease` (R8) and `lintVitalRelease` pass. They last ran after fix C1; after the test-only change Gradle reported them up to date.
      - The installed APKs match the final build (same hash).
    - Residual risks and limitations:
      - Not verified on physical hardware, nor with real TalkBack: "Subir"/"Bajar" were invoked through semantics.
      - No tests were run against the release (R8) APK.
      - No test can observe the block being emptied on queue replacement (`onSetMediaItems`), because entry ids are never reused. It is defense in depth.
      - A theoretical race, not reproduced and present since stage 4: a "Reproducir a continuación" that arrives within milliseconds of a track ending could land before the new current song. It is inherent to Media3's asynchronous model.
      - Accepted without action: minor findings M1–M5 from the audit (a list copy per transition, `shuffleChanging` with an empty queue, field order, a JVM test that uses repeated ids, a log message).
      - Intermittent failures, not yet investigated:
        - `UnicodePlaybackTest` (listed under stage 4).
        - `QueueDragUiTest` after an emulator cold boot (listed under stage 4).
        - `FormatCompatibilityTest.formatMatrix` failed once (three MP3s "no se reproduce completo") during a run that overlapped a Gradle build on the host, and passed when repeated without that load. The suspected cause is host load; this is not proven.
      - Do not run Gradle builds on the host while instrumented tests are running.
    - Deviations from the `SKILL.md` process in stages 1–5, recorded as they happened:
      - TDD: the stage 5 JVM tests were written before the code, but were not run to see them fail. The instrumented and UI tests were written after the code. Only the C1 regression tests were seen failing for the expected reason before the fix.
      - The `crapper`, `dryer` and `mutator` tools do not exist in the repository or the environment and were not used. No CRAP or duplication measurement was made.
      - Mutation testing was manual only. Nine hand-picked mutants: 6 in `QueueMoves.kt` (5 killed, 1 equivalent), 2 in `QueueTab` (killed), and the removal of `PlayNextBlockKeeper` (killed by 2 instrumented tests). There was no systematic sweep.
      - The log of actions and reasons was kept only partially, in the reports.
  - The owner integrated the whole feature in a single commit, `d07dd04`, after approving stages 1–5.

### Now Playing: seek bar and cover gestures (committed in `937d656`)

The owner dropped the static waveform (roadmap item 5) on 2026-12-01 in favor of this design. Do not reopen PCM analysis or waveform work unless the owner asks for it.

- Seek bar (`ui/SegmentedSeekBar.kt`, "Retro Accent"):
  - It replaces the Material `Slider` in `PositionBar`.
  - Segments are 4 dp wide, with a 2 dp gap, 14 dp tall, inside a 48 dp touch area. Played segments use `colorScheme.primary`; pending segments use `outlineVariant`.
  - Tapping or dragging seeks once, on release. A cancelled gesture (delivered by Compose as an already-consumed release) does not seek. Accessibility services can set the progress.
- Cover gestures (`ui/PlaybackGestures.kt`, `coverGestures`): one recognizer, so one touch is never two gestures. The cover is split into three thirds, and the zone is that of the touch-down point.
  - A tap in the center third shows or hides the lyrics. A tap in a side third does nothing; a hold in the center third does nothing.
  - A hold in the left third rewinds; a hold in the right third fast-forwards. Movement after the hold has started is ignored.
  - A horizontal swipe from any zone changes the track. **Swipe left = next track, swipe right = previous track.** The owner confirmed this direction twice on 2026-12-01; if a request says otherwise, ask before changing it.
  - A swipe needs at least 64 dp of travel, at least 400 dp/s of velocity at release, and a horizontal distance of at least twice the vertical one. It uses `seekToNextMediaItem` / `seekToPreviousMediaItem` (never a restart of the current track), gated by `canSkipToNext` / `canSkipToPreviousTrack`.
  - Scanning (`TrackScan`) starts at 4× real time, doubles every second, and is capped at 32×. It seeks once every 200 ms, only within the same queue entry (`seekWithinEntry`), and stops 1 s before the end so the track never changes. It never touches play/pause.
  - Accessibility custom actions "Retroceder" / "Avanzar" step 10 s.
- The gesture loop outlives recompositions and track changes, so its callbacks must read the current state through `rememberUpdatedState`.

### Main navigation (committed in `a87970b`)

- The bottom bar (`SectionBar` in `ui/MainNavigation.kt`) has six sections: Música, Artistas, Álbumes, Playlists, Buscar and Más.
  - The five normal sections can be hidden, all five at once included.
  - Más can never be hidden, but it can be reordered like the others.
  - The full order of the six sections is kept.
- The model lives in `ui/Sections.kt`. `SectionLayout` can only be built valid: all six sections exactly once, and Más never hidden.
- Persistence: `SectionStore` (SharedPreferences file `sections`) stores the order, the hidden sections and the last section visited.
  - It is read once on a background thread; the screen waits for it.
  - Each section is stored with a fixed key (`Section.key`). Never change those keys: doing so would lose every user's configuration.
  - Damaged stored values are repaired, not fatal.
- Start: the last section visited if it is still in the bar; else Música; else Más.
- Más lists, in this order:
  - the hidden sections, a group shown only when there are any;
  - Editar secciones;
  - Carpetas de música (the SAF folder management, unchanged);
  - the license notice.
- Pages opened from Más keep Más selected in the bar, and Back returns to Más. A hidden section opened from Más is shown normally but stays hidden.
- Editar secciones: a switch per normal section; Más shows "Siempre visible". A long press and drag reorders a row, reusing the queue's drag math. "Subir" / "Bajar" are offered to accessibility services.
- The mini player is unchanged and sits right above the bar in every section. Changing section never touches playback, the queue, shuffle, repeat or the play-next block (`MainNavigationPlayerTest`).
- The bar keeps every label whole:
  - Labels shrink down to 10 sp (scaled by the user's font size).
  - If they still do not fit, or an item would be narrower than 48 dp, the bar scrolls sideways.
  - The bar does not scroll by itself to show the selected section.
- Artistas, Álbumes, Playlists and Buscar are placeholders (an icon and one line, no controls) until their own milestones.
- The bar's new icons are Material Design icons (Apache 2.0), the source already acknowledged in the license notice. Each file names its icon.

### Current development priorities

The product owner determines the order of work. The known roadmap includes:

1. Playback reliability and format compatibility.
2. Library-wide shuffle and advanced in-session queue management (implemented; see above).
3. Playback screen visual improvements (the segmented seek bar and the cover gestures are implemented; see above).
4. Persistent playback queue: restore the queue, current track, and playback position after the app process dies, including Media3 playback resumption for system and Bluetooth controls. This is a separate task from in-session queue management, and its storage strategy requires approval.
5. ~~Static per-track waveform visualization.~~ Dropped by the owner on 2026-12-01 in favor of the segmented seek bar.
6. Library search. The Buscar section exists as a placeholder.
7. Artist and album browsing. The Artistas and Álbumes sections exist as placeholders.
8. Playlist improvements and iTunes XML synchronization.
9. GitHub Releases-based application updates.
10. Automatic Spanish/English localization (implemented; see "Language and localization").
11. GitHub-based CI/CD.

Other planned capabilities include sleep timer, favorites, listening history, and additional playback controls.

Do not start roadmap items unless explicitly assigned.

### Language and localization

Nezh is localized in English and Spanish (roadmap item 10). The language follows the Android system language through Android's own resource selection. There is no in-app language selector or setting, and none may be added without approval.

- `app/src/main/res/values/strings.xml`: English, the default. It is the fallback for every language without a translation.
- `app/src/main/res/values-es/strings.xml`: Spanish, for every Spanish region (es, es-MX, es-ES...).
- `app/build.gradle.kts` sets `androidResources.localeFilters` to `en` and `es`, so the APK packages only these languages, also from the libraries (Media3's notification, Compose's built-in accessibility texts). With any other system language, every text is in English. Keep this list in step with the languages Nezh supports.
- Every new user-visible string goes into both files, with the same name and the same format arguments. `StringResourcesTest` (JVM) enforces this.
  - Spanish plurals need the quantities `one`, `many` and `other` (CLDR); English plurals need `one` and `other`.
  - `app_name` is `translatable="false"` and exists only in the default file.
- Do not hardcode user-visible text in Kotlin or Compose, including content descriptions and accessibility labels. Text built in non-UI code receives it from resources; see `StringLookup` in `TechnicalInfo.kt`.
- Use format arguments and plurals instead of concatenating sentence fragments. Numbers formatted through resources follow the region's convention: es-MX uses a decimal point, es-ES a comma.
- Not translated, on purpose:
  - license texts, their document titles and copyright notices;
  - codec, container and unit names;
  - technical error codes;
  - user content and music metadata.
- Instrumented tests find UI text through its resource (`uiText(R.string.…)` in androidTest), never through a literal in one language, so they pass in any device language. `LocalizationTest` checks which language Android picks for each system language. The emulators normally run en-US.
- Code, comments, identifiers, logs, and technical documentation are written in English.

### Static waveform requirements (dropped)

The owner dropped this item on 2026-12-01 in favor of the segmented seek bar. The requirements below are kept only as a record, in case the owner reopens it. Do not implement them unless the owner explicitly asks for it.

The planned waveform was a static representation of each track, not a real-time equalizer.

Its intended behavior:

- Derive a visual amplitude representation from PCM audio samples.
- Generate a track-specific waveform.
- Cache the result locally.
- Distinguish played and pending portions.
- Support seeking by tapping and dragging.
- Work offline.
- Support playable formats through the existing decoding architecture.
- Avoid continuous real-time analysis.
- Avoid new dependencies and unnecessary architectural changes.

Do not implement a different interpretation without discussing it with the project owner.

### iTunes compatibility

iTunes library synchronization is a project goal.

The intended direction is to use iTunes XML as a source of library metadata and playlists.

The design should support:

- Initial library and playlist import when appropriate.
- Comparing existing data with the imported library.
- Adding new songs and playlists without unnecessarily duplicating existing data.
- Preserving useful metadata such as ratings and play counts where feasible.
- Compatibility with macOS and Windows library exports.

Metadata synchronization and transferring audio files are separate concerns.

Nezh must remain fully usable without iTunes.

Do not implement this integration unless explicitly assigned.

## 9. Testing and validation

Use the existing test infrastructure and conventions.

After implementation:

1. Run the most relevant unit tests.
2. Run relevant instrumented tests when appropriate.
3. Run lint when appropriate.
4. Build Debug.
5. Build Release when appropriate.
6. Verify API compatibility when relevant.
7. Inspect the final diff.

Do not modify tests merely to make them pass.

Do not disable tests, reduce test coverage, add arbitrary delays, or introduce retries to hide intermittent failures.

If tests are flaky:

- Report the exact failing tests.
- Distinguish application failures from emulator or environment failures.
- Preserve the original failure evidence.
- Investigate before proposing changes.

Do not claim that a feature works on physical hardware unless it has actually been verified there.

Do not ask the project owner to perform tests that can reasonably be performed through existing automated tests or ADB. Request physical interaction only when human listening, visual inspection, or physical hardware interaction is genuinely necessary.

### Test fixtures and tools

- Audio test fixtures in `app/src/androidTest/assets/` are generated by the scripts in `tools/fixtures/` (Python standard library only, deterministic). Regenerate them with those scripts; do not edit fixture files by hand.
- Some fixtures are produced differently, as documented in `tools/README.md`: some are encoded on the device at test time, and the compressed ALAC files were encoded outside the project. Do not replace them without approval.
- `tools/README.md` documents the format compatibility matrix and library-scan benchmarks, including the `adb logcat` tags used to read their results.
- `tools/library-bench/generate_library.sh` creates files on the device. Use it only on an emulator, as its documentation states.
- Instrumented format tests depend on the decoders available on each device. When reporting results, state the device or emulator and API level used.

### Test devices

- Emulators:
  - `Nezh_API_29`: Compose UI tests, i.e. the `ui` package.
  - `Medium_Phone_API_37.0`: playback tests, i.e. the `playback` package.
  - Compose UI tests that use the compose rule cannot run on API 37. Espresso 3.5.1 fails there with `InputManager.getInstance`. For API 37 checks, use `ActivityScenario` (see `NezhDynamicColorTest`).
- The owner's physical device is a Moto G7 Plus. While it is connected:
  - Never use Gradle `connectedDebugAndroidTest`: it uninstalls the app and wipes the owner's data. Install with `adb -s <device> install -r` and run tests with `am instrument`.
  - Do not install on it or change it without the owner's explicit permission.
- Do not run Gradle on the host while instrumented tests are running. Avoid running the API 29 and API 37 suites in parallel. Host load has coincided with intermittent failures such as `FormatCompatibilityTest.formatMatrix`.
- Tests that launch `MainActivity` must not depend on the device's own state:
  - The language: find UI text through `uiText(R.string.…)`.
  - The section configuration: `MainNavigationPlayerTest` sets the defaults and restores the device's own settings afterwards. The owner may use the emulator app between test runs.
- Known intermittent tests, cause not proven. Each has passed when repeated in isolation:
  - `QueueDragUiTest`: first run after a cold boot, or during full-package runs.
  - `UnicodePlaybackTest`: in full-package runs.
  - `FormatCompatibilityTest.formatMatrix`.
  - `loadingAQueueOfThousandsOfTracksDoesNotBlockTheMainThread`.
- In Compose UI tests, long-press and snackbar timeouts run on `compose.mainClock`; advance it, because `SystemClock.sleep` does not. For long-press drags, send raw `MotionEvent`s to the window, as `QueueTabReorderTest` does.

## 10. Working procedure

Before making changes:

1. Read `CLAUDE.md` and `SKILL.md` completely. `SKILL.md` is not loaded automatically; read it manually at the start of every task.
2. Inspect the current Git branch and HEAD.
3. Inspect modified, staged, and untracked files.
4. Read relevant source files.
5. Inspect existing project conventions.
6. Check the dependency catalog before considering a dependency.
7. Understand the requested behavior.
8. Identify the minimum set of files that need to change.
9. Mention important assumptions, risks, and scope.

While implementing:

- Keep changes scoped to the assigned task.
- Avoid unrelated formatting or refactoring.
- Do not overwrite user work.
- Do not modify generated files manually.
- Do not edit Gradle wrapper files unless required and approved.
- Do not introduce unrelated improvements.
- Do not make product decisions on behalf of the owner.

After implementing:

1. Summarize what changed.
2. Explain relevant implementation decisions.
3. List files created, modified, or removed.
4. Run the most relevant tests.
5. Run builds appropriate to the task.
6. Report test and build results honestly.
7. Mention anything that could not be verified.
8. Report the final Git status.

If a build or test fails, investigate the cause. Do not hide failures or claim success without evidence.

## 11. Git discipline

- Do not commit unless explicitly requested.
- Do not push unless explicitly requested.
- Do not pull, merge, rebase, checkout, switch branches, reset, or rewrite Git history without explicit approval.
- Do not discard uncommitted user changes.
- Do not stage unrelated files.
- `SKILL.md` is a versioned project document that defines the development methodology. Do not modify, move, rename, or delete it without explicit authorization.
- Never include unrelated untracked files in staging.
- Keep commits focused and descriptive when asked to commit.
- Do not delete backups, fixtures, diagnostics, or user data without explicit approval.

The project owner normally performs Git operations through the IDE.

## 12. Communication

Be concise, technical, and transparent.

Before a significant decision, explain:

- What needs to change.
- Why it needs to change.
- Alternatives considered.
- Risks and trade-offs.

If requirements are ambiguous, ask instead of inventing behavior.

When reporting work, distinguish:

- Confirmed facts.
- Inferences.
- Hypotheses.
- Unverified assumptions.

Do not overstate test coverage or validation.

The project owner has final authority over product scope, architecture, dependencies, licensing, and implementation priorities.
