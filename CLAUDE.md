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
- AndroidX ExifInterface: 1.3.6, the same version Media3 already ships. It is declared because the playlist covers read the EXIF orientation directly. It was approved by the owner on 2026-12-04.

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
  - Adopting `ViewModel` or Navigation Compose is an architecture change and requires approval, even when a roadmap item (search, artist/album/genre browsing) seems to call for it.
- **Playback process model:**
  - `PlaybackService` is an exported `MediaSessionService` running as a `mediaPlayback` foreground service, so system UI, notifications, Bluetooth, and other media controllers can bind to it.
  - The player and the `MediaSession` live on a dedicated `HandlerThread` (`NezhPlayback`), accessed through `playerHandler`. Every access to the player or the session, and every player and session callback, happens on that thread.
  - The UI never touches the player directly. `PlayerConnection` talks to the session through a `MediaController` on the main thread.
  - `onTaskRemoved` stops the service when no playback is ongoing; ongoing playback continues after the task is removed.
  - The playback session survives the process and phone restarts (see "Playback session persistence" in Section 7). `PlaybackService` saves it and restores it; nothing else writes it.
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

#### Metadata fields

- Read by `PlatformMetadataReader` (`MediaMetadataRetriever`) for every track: title, `artist`, `albumArtist`, album, `genre`, `year`, `trackNumber`, `discNumber`, duration, format and the embedded cover. Stored in `tracks` (Room v3) and carried by `Track`.
- `artist` is the track's performer and `albumArtist` the album's; they are stored as tagged and never mixed. `Track.performer` (artist, else album artist) is what the UI shows and groups by artist; `Track.albumOwner` (album artist, else artist) owns the album.
- `genre` is the whole field as tagged, never split (several values in it stay one genre).
- `tagNumber` and `tagYear` (`TagValues.kt`) parse "3/12" and "2001-05-04". The totals are not kept. `METADATA_KEY_NUM_TRACKS` is the file's number of streams, never the album's tracks.
- For MP3, `Id3Tag` (Nezh's own reader) also gives TPE2, TCON, TYER/TDRC, TRCK and TPOS when the platform's reading may be wrong or missing, with the same merge rule as the other fields. The platform does not read ID3v2.4's TDRC, so a missing year triggers it too.
- Measured per format (`TagFormatMatrixTest`, fixtures from `tools/fixtures/make_tag_fixtures.py`, API 29 and 37 emulators, same results except where noted):
  - MP3 ID3v2.3, MP3 ID3v2.4, FLAC and M4A: artist, album artist, album, genre, track and disc numbers are read. The year: MP3 v2.3 and M4A through YEAR, FLAC through DATE, MP3 v2.4 only through `Id3Tag`.
  - M4A: Android reports the file's creation time as DATE (`19040101T000000.000Z` when unset); `tagYear` rejects it.
  - FLAC with two GENRE comments: Android gives one value (measured: the last).
  - ID3v1-style numeric genre "(17)": API 29 returns it as stored, API 37 as "Rock". When `Id3Tag` reads a Unicode-declared TCON, the stored text wins on both.
  - WAV (RIFF INFO): Android reads no tags at all; WAV tracks have only their file name.
  - Ogg Vorbis/Opus: not measured; no fixture can be made without an encoder (see `tools/README.md`).

#### SAF permissions as the source of truth

- Persisted SAF permissions are the only authority for reading a folder. Room rows describe what Nezh knows about folders and tracks; they never grant access.
- Folders that lose their persisted permission are marked, never removed automatically.
- `FolderStore` (SharedPreferences) holds the folder list format used before the Room index existed. It is kept only for the one-time migration into Room.

#### Artwork storage

- Covers are stored in a private persistent directory (`filesDir/artwork`), not in `cacheDir`, which Android may clear at any time.
- The cache deduplicates covers by image hash and enforces a size budget (`ArtworkCacheManager.DEFAULT_BUDGET_BYTES`, currently 100 MB). Eviction may remove covers that tracks still reference; they are regenerated as needed.

#### Room schema and migrations

- The database (`NezhDatabase`, file `nezh-library.db`) is at schema version 5 with `exportSchema = true`. Schemas are exported to `app/schemas/` and versioned in Git.
  - Version 1: the library tables `folders`, `tracks`, `folder_tracks` and `artwork`.
  - Version 2 (`MIGRATION_1_2`) adds `playback_session` and `playback_queue_entries` and does not touch the library tables. `NezhDatabaseMigrationTest` checks it on a real version 1 file built from `schemas/1.json`; it does not need `room-testing`.
  - Version 3 (`MIGRATION_2_3`, approved on 2026-12-02 for the collections milestone) adds `albumArtist`, `genre`, `year`, `trackNumber` and `discNumber` to `tracks`, all nullable, and marks every track whose metadata was read (`READ`) as `PENDING`.
    - The next scan of each folder (every app start scans) reads those files again, once. Until then each track keeps everything it had: `PENDING` only changes the state, so the library and the playback session are untouched. Afterwards only changed files are read again, as before.
    - Tracks that had failed are retried by the usual weekly full reconciliation.
    - `NezhDatabaseMigrationTest` checks it on a real version 2 file (library and saved session); `LibraryIndexTest.tracksIndexedBeforeVersion3AreReadAgainOnceAndKeepTheirMetadataMeanwhile` checks the re-read.
    - A file that cannot be read during that re-read loses its metadata, as any changed file that fails does (existing behavior, unchanged).
  - Version 4 (`MIGRATION_3_4`, approved on 2026-12-03 for Playlists Core) only creates `playlists` and `playlist_entries` with their indices (see "Playlists (Core)" in Section 8); no table of version 3 is touched. `NezhDatabaseMigrationTest` checks it on a real version 3 file (library, artwork and saved session unchanged, cascade, unique positions) on API 23, 29 and 37.
  - Version 5 (`MIGRATION_4_5`, approved on 2026-12-04 for Playlists Plus) adds the nullable `TEXT` columns `description` and `coverFile` to `playlists`, with two `ALTER TABLE` statements only. No table is rebuilt.
    - Existing playlists get `null` in both columns.
    - `NezhDatabaseMigrationTest` checks it on a real version 4 file on API 23, 29 and 37: ids, names, positions, dates, entries and every other table are unchanged, and the unique index and the cascade still hold.
- Every schema change requires prior approval (Section 3).
- An approved schema change must:
  - increment the database version;
  - provide an explicit `Migration` that preserves existing user data;
  - commit the newly exported schema JSON alongside the code;
  - include a migration test.
- Do not use `fallbackToDestructiveMigration` or any other mechanism that silently deletes user data.
- Do not edit exported schema files manually.
- The playback session (queue, position, shuffle, repeat) is stored in the same database since version 2. See "Playback session persistence" below.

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

The queue is saved and restored with the playback session (see "Playback session persistence").

### Playback session persistence

When Nezh opens after the process died, the app was closed or the phone restarted, the last playback session comes back. It is always restored paused, even if it was playing before.

What is saved:
- the queue and its order, with each entry's `entryId` (duplicates of one track stay separate entries);
- the current entry and its position;
- shuffle and its exact `NezhShuffleOrder` order;
- repeat;
- the "play next" block, with its members in order;
- `wasPlaying`, for diagnostics only.

Storage (Room v2):
- `playback_session` is a single row (`id = 0`).
  - No row: no session was ever saved.
  - A row without entries: the user emptied the queue. It is restored empty, never as an older queue.
- `playback_queue_entries` has one row per entry: `queueIndex`, `entryId` (unique), `trackId`, `documentUri`, and `shufflePosition` (only when shuffle is on).
  - There is no foreign key to `tracks`: a track leaving the index never deletes a queue entry.
  - `documentUri` is the entry's locator, not a copy of metadata. It lets an entry whose track left the index still be rebuilt.
- Code: `PlaybackSessionStore`, plus the pure model and rules in `PlaybackSession.kt` (`restorePlan`, `toRows`/`savedSessionOf`, `then`, `savedPosition`).

Ownership:
- `PlaybackService` (`SessionKeeper`, on `NezhPlayback`) is the only writer and the only restorer.
- ExoPlayer stays the authority of the live state, and `NezhShuffleOrder` of the order. The saved session is a copy of the player's state, never a second queue.

Restore:
- It is read in the background when the service is created, and applied on the player thread, directly on ExoPlayer. It never goes through `MediaController`: `onAddMediaItems` would give every entry a new id.
- Order of operations:
  1. shuffle and repeat, on the empty queue, so `ShuffleFromCurrentTrack` makes no order;
  2. `setMediaItems` with the saved ids, current entry and position;
  3. `setShuffleOrder(NezhShuffleOrder.ofPlayOrder(...))`, replacing the order `setMediaItems` made;
  4. the "play next" block;
  5. `playWhenReady = false`, then `prepare()`.
- Every saved entry is restored. Each item is rebuilt from the index when it knows the track, else from its saved `documentUri`. The restore does not depend on `MusicLibrary` being loaded, so it also works when another controller starts the service.
- A finished queue, or a position at the end of the entry, is restored at the start of that entry.
- The user's action wins. Anything that sets or changes the queue before the saved session is applied cancels the restore: a queue command, new items, or a timeline, shuffle or repeat change. An empty player alone does not count: the user may have emptied it.
- Nothing is saved until the restore is applied or given up, so a service starting empty can never overwrite the saved session.
- No boot receiver, media button receiver or `onPlaybackResumption`: the session is restored only when Nezh, or another controller, starts the service.

Saving:
- A change to the queue, the current entry, shuffle or repeat saves the whole session. This is detected with `Player.Listener.onEvents`, plus an explicit save after each of Nezh's queue commands.
- Play/pause, a seek, stop and the end of playback save the position. So does a timer every 10 s while it plays.
- `onDestroy` is not a save point: the process may die without it. At most the last ~10 s of position can be lost.
- One writer thread: saves never overtake each other, pending saves merge into the latest, and the whole session is replaced in one transaction.
- The player thread never waits for Room. Emptying the queue is saved at once, with no debounce. The only window is the time to commit the write.

Library pruning (`MainActivity.keepQueueWithinLibrary`, `QueueFilter`):
- It handles only the entries of folders the user removed from the library.
  - An entry whose track is still in a configured folder is relocated to that folder's file. Example: nested folders `Music` and `Music/Rock`, with `Music` removed. This applies even if that folder has no permission right now.
    - Where it goes: `TrackDao.locations` reads `folder_tracks`, which covers every configured folder whatever its status. `preferredLocations` picks a folder whose permission is held, else the first in the user's order.
  - The other entries of a removed folder leave the queue.
- Relocation happens before the removal:
  - `MusicLibrary.removeFolder(key, beforeRemoval)` computes the relocations and calls `beforeRemoval` before deleting anything or releasing the permission. `MainActivity` passes `PlaybackSessionStore.relocate`.
  - The store's single writer updates the saved entries in one transaction.
  - If `PlaybackService` is alive (it registers with `attach`/`detach`), the writer then tells it. The service moves its live queue on its thread, with the `RELOCATE_ENTRIES` logic, and saves.
  - The relocation ends after that save is written.
  - A service restoring at the same time either reads the moved session, or gets the move after its restore: both go through the writer and then the player thread, in order.
  - Media3 cannot change an item's file in place. `replaceMediaItem` adds the new item and removes the old one, and `NezhShuffleOrder` places it in the old one's position. The current entry is prepared again at its position, with play/pause unchanged.
  - The entry keeps its id, its place in the queue, its exact place in the shuffle order and its place in the "play next" block.
- Waiting for the relocation (`SessionRelocation`):
  - If it has not started after 2.5 s, it is cancelled and never runs. Once started, it is waited for up to 10 s.
  - If it did not finish, the folder is not removed. The user sees the "folder list could not be saved" notice and can retry, and nothing changes the session after a permission is released.
- The pruning above is a safety net. `MainActivity` gives it the same Room locations (`MusicLibrary.locationsOf`), so it relocates rather than removes too.
- Entries stay in the queue, and in the saved session, when their folder lost its permission, is unavailable or is still scanning, and when a scan no longer finds their file.
- Playing such an entry reports the existing permission or file error. (Owner decision, 2026-12-02.)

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
- A persistent playback session, restored paused after the process dies or the phone restarts (see "Playback session persistence" in Section 7). Implemented on 2026-12-02; check `git status` / `git log` to see whether it has been committed.
- Now Playing's segmented seek bar and the cover gestures (lyrics, track swipes, rewind / fast-forward), committed in `937d656` (details below).
- The main navigation: a bottom bar with seven sections, including the Más screen, committed in `a87970b` (details below). The Géneros section was added after `044d3b1`; check `git status` / `git log` to see whether it has been committed.
- Automatic English/Spanish localization (see "Language and localization"). It was implemented after `a87970b`; check `git status` / `git log` to see whether it has been committed.
- Library search in the Buscar section, with its contextual queue and the persistent «Reproducir coincidencias» checkbox (see "Library search (Buscar)"), committed in `def689b`.
- Artistas, Álbumes and Géneros, with their pages (see "Artistas, Álbumes and Géneros"). Implemented on 2026-12-02; check `git status` / `git log` to see whether it has been committed.
- Local playlists, Core (see "Playlists (Core)"), committed in `153b266`.
- Playlists Plus, milestones P1–P5 (see "Playlists Plus"), implemented on 2026-12-04:
  - the shared detail header;
  - Room v5;
  - name and description editing;
  - custom covers.
  - Check `git status` / `git log` to see whether they have been committed. P6 (iTunes XML) is not implemented.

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

- The bottom bar (`SectionBar` in `ui/MainNavigation.kt`) has seven sections. Their default order is Música, Artistas, Álbumes, Géneros, Playlists, Buscar and Más.
  - The six normal sections can be hidden, all six at once included.
  - Más can never be hidden, but it can be reordered like the others.
  - The full order of the seven sections is kept.
- Géneros (added on 2026-12-02) is hidden by default (`Section.hiddenByDefault`), so the default bar shows six sections and does not scroll on common phones.
  - New installs: Géneros sits after Álbumes, hidden. It opens from Más › Secciones ocultas, and Editar secciones can show it and move it.
  - Configurations saved before Géneros existed keep their bar unchanged. Géneros is added at the end of the order, hidden.
  - General rule (`SectionLayout.of`): a section missing from a stored order is added after the others, in its default order, with its default visibility.
  - With all seven sections visible, the bar probably scrolls sideways on 360–411 dp phones. This is an estimate, not measured.
- The model lives in `ui/Sections.kt`. `SectionLayout` can only be built valid: every section exactly once, and Más never hidden.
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
- Now Playing opens over the section, which stays composed under it. Opening it (`openNowPlaying` in `PlayerScreen`) clears the focus of what it covers, so a focused field cannot keep or bring back its keyboard over Now Playing, for example after unlocking the phone (`SearchKeyboardNowPlayingTest`). Only that transition clears focus; the keyboard is not hidden anywhere else.
- The bar keeps every label whole:
  - Labels shrink down to 10 sp (scaled by the user's font size).
  - If they still do not fit, or an item would be narrower than 48 dp, the bar scrolls sideways.
  - The bar does not scroll by itself to show the selected section.
- Playlists is described in "Playlists (Core)" (the section placeholder, `SectionPlaceholder`, was removed: it had no other use). Buscar is the library search (see "Library search (Buscar)"); Artistas, Álbumes and Géneros are described in "Artistas, Álbumes and Géneros".
- The bar's new icons are Material Design icons (Apache 2.0), the source already acknowledged in the license notice. Each file names its icon.

### Library search (Buscar)

- In memory, over `LibraryState.tracks`; no Room queries. Code: `ui/LibrarySearch.kt` (pure functions) and `ui/SearchScreen.kt`.
- Fields: title, artist (`Track.performer`), album and file name without extension. Not genre, not folder paths.
- Matching (`searchKey`, `search`): case and Latin accents ignored ("ñ" folds to "n"); punctuation and signs are separators; other scripts are kept as they are. Every word of the query must be part of at least one field. `isLatin` replaces `Character.UnicodeScript` (API 24); `LibrarySearchTest` checks it against every letter.
- The searchable text is built once per library version, and each query runs after a 200 ms pause, both off the main thread. Results of another library version are never shown nor played.
  - A library version is compared by content (`==`), never by identity. `MusicLibrary` builds a new `tracks` list on every update, including the ones that change no track (a scan starting or ending), and Compose effect keys compare with `equals`. An identity check (`===`) left Buscar blank for every query after the startup scan (fixed 2026-12-07, found on the Moto).
  - A test that replaces the whole `LibraryState` with an equal one does not reach the screen: Compose skips the call. Change another field too, as the scan does (`SearchScreenUiTest.equalLibrary`).
- Results are grouped by artist (`searchGroups`):
  - artists alphabetically (collator at secondary strength; artists equal at that strength are one group, headed by the spelling of its first song);
  - songs alphabetically within each artist (library order, `TitleOrder`);
  - songs without an artist (none or blank) last, under «Artista desconocido» / «Unknown artist»;
  - compact sticky headers (`LetterHeader`), the same `SongRow` and menus as Música; the count is of songs, not artists.
- Tapping a song replaces the queue through `PlayerConnection.playTracks` (`PlayerActions.onPlayTracks`), and the song plays first:
  - «Reproducir coincidencias» checked: every match, in the order shown, starting at that song;
  - unchecked: that song alone.
  - It is an ordinary queue: no second queue and no new service command. Shuffle, Repeat, "Reproducir a continuación", "Agregar a la cola" and the persistent session keep their own rules (owner decision, 2026-12-02): with Repeat All it wraps to the first match; with shuffle the song tapped plays first and the other matches follow at random, as in Música.
- «Reproducir coincidencias» is a checkbox under the field, above the results; it is not shown when the library is empty.
  - On by default on new installs.
  - Stored by `SearchSettingsStore` (SharedPreferences file `search`, key `play_matches`), as `SectionStore` stores the sections: read once on a background thread; `MainActivity` waits for it with the sections. It lives in `NezhApplication`, so it survives section changes, Activity recreation and app restarts.
- The query is kept while another section is shown (`rememberSaveable` in the section's saved state).
- Tests: `LibrarySearchTest` and `SearchGroupsTest` (JVM); `SearchScreenUiTest`, `SearchPlaybackTest` (real player: both modes, menus, shuffle, repeat, saved session), `SearchSettingsStoreTest`, `SearchKeyboardNowPlayingTest` and `SearchBenchmarkTest` (instrumented, API 29).
- The owner tested it by hand on the Moto G7 Plus (Android 15) on 2026-12-02, with the keyboard fix: all correct. No automated tests were run on that device.

### Artistas, Álbumes and Géneros

- Derived in memory from `LibraryState.tracks` (`libraryCollections` in `ui/LibraryCollections.kt`, pure); no Room tables or queries of their own.
  - Made off the main thread once per library version and shared by the three sections (`CollectionsCache` in `ui/CollectionScreens.kt`). While a newer version is grouped (a scan), the previous one stays shown; it holds tracks, never positions.
  - Measured (`CollectionsBenchmarkTest`, API 29 emulator, median of 5): 1,000 tracks 38 ms, 10,000 tracks 196 ms, 50,000 tracks about 960 ms. Not measured on a phone.
- Names are compared as in Buscar: the collator at secondary strength, so names differing only in case are one entry, shown with the spelling of its first song in library order. Names are never split or rewritten.
- Albums: identified by album name plus `Track.albumOwner`. Homonymous albums of different artists are separate. Songs without an album are «Álbum desconocido» / «Unknown album» of their artist. An album's year is the most common year of its songs (a tie: the earliest).
- Artists: the songs' performers (`Track.performer`). An album artist alone (e.g. "Various Artists") is not an artist; its albums are reached through their songs' performers. Songs without an artist are «Artista desconocido» / «Unknown artist».
- Genres: the whole genre field; songs without one are «Género desconocido» / «Unknown genre».
- Every list is alphabetical (`TitleOrder.sortByName`, the same rules as Música), unknown entries last in "#".
- Screens (`ui/CollectionScreens.kt`):
  - Artistas: names only (no covers or icons), letter headers, the same alphabet index as Música.
  - Artist page: only their albums, oldest first, without a year last, the same year alphabetically.
  - Álbumes: a row per album shaped like `SongRow` (cover, name, artist · year · N songs), alphabetical, with the alphabet index.
  - Album page: under a bar with only Back and «Seleccionar», a read-only identity block (`DetailHeader`, see "Playlists Plus") scrolls with the list. It shows the album's cover, title, artist, and «year · N songs».
    - Then its songs, alphabetically by title (never by track or disc number), grouped by artist with headers when several artists perform in it; `SongRow` and its menus.
    - Its song rows show no cover (`SongRow(showCover = false)`), since the header already shows it. Every other list keeps the covers.
    - Opened from Álbumes: all its songs. Opened from an artist's page (also through Géneros): only that artist's songs.
  - Géneros: names only, as Artistas. Genre page: its artists, as Artistas; an artist opens the same artist page (the whole discography).
  - Géneros stays hidden by default (`Section.hiddenByDefault`).
- Navigation: each section keeps a stack of `CollectionPage`s (`rememberSaveable`, inside the section's saved state), so switching sections keeps the page.
  - Back pops one page. It is disabled while Now Playing is open, so Back closes Now Playing first.
  - A page whose entry left the library (a rescan) goes back by itself.
  - No navigation library; Más and the sections bar are unchanged.
- «Todo aleatorio» / «Shuffle all»: Música's «Aleatorio» row (`ShuffleAllRow`, with its own label) first in the artist, genre and album pages only. The whole Artistas, Álbumes and Géneros lists do not have it (owner decision, 2026-12-02). It plays through `PlayerConnection.shuffleAll` (`PlayerActions.onShuffleTracks`), so the first song is random and shuffle is on, as in Música.
  - Artist page: all the artist's songs, from all their albums (`Artist.tracks()`); the page still shows only albums.
  - Genre page: all the genre's songs, whoever performs them (`Genre.tracks`).
  - Album page: the songs shown (with the artist filter when opened from an artist).
- Playback: tapping a song of an album page replaces the queue through `PlayerConnection.playTracks` (`PlayerActions.onPlayTracks`) with the songs shown, in that order, from the song tapped. Shuffle, Repeat, Play Next, Add to Queue and the persistent session keep their rules. There are no multi-track queue commands. Navigating alone never touches the queue.
- Tests: `LibraryCollectionsTest`, `TagValuesTest` and `TitleOrderTest` (JVM); `CollectionScreensUiTest` and `CollectionPlaybackTest` (API 29, the latter with the real player); `MetadataReaderTest`, `TagFormatMatrixTest`, `NezhDatabaseMigrationTest` and `LibraryIndexTest` (API 29 and 37); `CollectionsBenchmarkTest`.

### Playlists (Core)

Implemented on 2026-12-03 and committed in `153b266`. The owner split the milestone into Core (this section) and Plus (see "Playlists Plus").

Data (Room v4, `library/db`):
- `playlists` (`PlaylistEntity`): `id` (UUID), `name` (never blank; duplicates allowed), `position` (`Long`, unique), `createdAt`.
- `playlist_entries` (`PlaylistEntryEntity`): `entryId` (UUID: each appearance of a song is its own entry; duplicates allowed), `playlistId` (foreign key, `ON DELETE CASCADE`), `position` (`Long`, unique per playlist), `trackId`, `addedAt`, and snapshots written when added and never updated: `titleSnapshot` (`Track.title`), `artistSnapshot` (`Track.performer`), `albumSnapshot`, `albumOwnerSnapshot` (`Track.albumOwner`, already resolved: `albumArtist ?: artist`).
- No foreign key to `tracks`, on purpose: an entry survives its song leaving the library (file gone, folder removed, permission lost, folder unavailable) and works again when the same `trackId` comes back. No fuzzy matching.

`PlaylistStore` (`library/playlist`, created in `NezhApplication`):
- The only writer. Every operation takes a `Mutex`, runs on `Dispatchers.IO` with the blocking DAO (the project's DAO convention) inside one `runInTransaction`, so it is applied whole or not at all. A failure is logged and returns `PlaylistResult.Failed` with nothing changed.
- Operations name rows by id; an id that no longer exists (or belongs to another playlist) changes nothing (`Stale`); a move to where it already is changes nothing (`Unchanged`).
- `MainActivity` launches edits in `NezhApplication.appScope`: leaving a screen or the Activity does not cancel them; the process dying does (the transaction is then simply not applied).
- `create` returns the id after the row is written (the screen then opens the playlist). `createWithTracks` («Nueva playlist» from «Agregar a playlist») creates and adds in one transaction; the screen stays where it was.

Positions (`PlaylistPositions`, the same rules for playlists and for the entries of one playlist):
- `STEP` = 1024; every stored position is within `MIN_POS` = −2^61 … `MAX_POS` = 2^61, which keeps every calculation free of overflow (`next − prev` ≤ 2^62; room is checked by division or against `MIN_POS + STEP` / `MAX_POS − STEP`, never by adding first). Read order: `position`, then `entryId` / `id`.
- Appending N: after the last, `STEP` apart. Moving M after A (null: to the start): the neighbours are found without M; the midpoint `prev + (next − prev) / 2` (or one `STEP` before the first / after the last). Only M is written. Deleting renumbers nothing.
- No room (at the start, between neighbours, at the end, or for a batch): the set is compacted in the same transaction, in two phases so the unique index never sees two rows on one position: first to `Long.MIN_VALUE + i` (below every valid position), then to `i · STEP`, with one compiled `UPDATE` statement. Then the operation is computed again (there is always room after a compaction). A stored position out of bounds (corrupt data) fails the transaction.
- Measured (`PlaylistBenchmarkTest`, emulators, median of 5): read 10,000 entries ~80–120 ms; add 1,000 ~130–220 ms; remove 1,000 ~50 ms; a move ~10 ms. Compacting 10,000 entries ~1.1–2.0 s, above the original 500 ms target: accepted provisionally by the owner (2026-12-03); do not replace it with windowed compaction without approval. During a compaction the main thread stays free (longest stall 19–61 ms), reads are not blocked (WAL), and other Room writes (library scan, playback session saves, on background threads) wait until it ends.

Playback (`playback/PlaylistPlayback.kt`, `playableQueue`):
- The playlist's available songs (in `LibraryState.tracksById`), in their saved order, duplicates included, go to the existing `PlayerConnection.playTracks` (from the entry tapped, or the first) or `shuffleAll` («Todo aleatorio»). No new queue, no `PlaybackService` change; each song is a new queue entry. The queue is a copy: editing the playlist later never changes it.
- Unavailable entries are left out and counted in one notice; with none available nothing plays and a notice says so. Tapping an unavailable entry, or using «Reproducir a continuación» / «Agregar a la cola» on it, only shows a notice.

Screens (`ui/PlaylistScreens.kt`, `ui/SongSelection.kt`):
- Playlists section: «Nueva playlist» (asks only for a name, creates an empty playlist and opens it), the list in its manual order (long press and drag, or «Subir»/«Bajar»), each row (`CoverRow`, extracted from Álbumes' row, whose look is unchanged) with the playlist's thumbnail (its own cover, else the neutral one: see "Playlists Plus"), name and song count, and the menu Reproducir, Todo aleatorio, Renombrar (keeps the position), Eliminar (with confirmation; never deletes audio files).
- A playlist's page: the identity header (see "Playlists Plus"), then its entries in order; unavailable ones dimmed with «No disponible» and their snapshots. Song menu: Reproducir, Reproducir a continuación, Agregar a la cola, Eliminar de la playlist, Agregar a playlist. Long press and drag (or «Subir»/«Bajar») reorders.
- A drag shows the new order at once; if the store rejects the move (failed, stale, unchanged) the list goes back to the saved order (Room emits nothing then).
- «Agregar a playlist» in the song menu of Música, Buscar, the album page and a playlist's page: a dialog with the playlists in their order and «Nueva playlist». One notice per operation.
- Selection mode, entered with «Seleccionar» (never by long press, which drags in a playlist): Música, Buscar, the album page and a playlist's page (Artistas and Géneros list no songs). Tapping toggles; nothing plays, no menu, no drag. Track ids outside playlists, entry ids inside. Added in the list's order, not the tap order. Back leaves the mode first; changing Buscar's query clears it. Actions: «Agregar a playlist»; in a playlist also «Eliminar».
- The Room flows are collected only while a screen showing playlists (or the dialog) is composed.

Tests: `PlaylistPositionsTest`, `PlayableQueueTest` (JVM); `PlaylistStoreTest`, `PlaylistBenchmarkTest`, `NezhDatabaseMigrationTest` (API 23, 29, 37); `PlaylistScreensUiTest`, `PlaylistPlaybackTest` (real player) (API 23 and 29). Not yet tested on the Moto.

### Playlists Plus

The milestones P1–P5 were implemented on 2026-12-04, each reviewed by the owner.
- P6, iTunes XML import, is not implemented and needs its own authorization.
- The 2×2 album mosaic was dropped for good (owner decision). Do not propose it again.

Shared detail header (P1, `ui/DetailHeader.kt`):
- The album and playlist pages have a fixed bar with only Back and their actions (`PageHeader(title = null)`).
- The first list item is the identity block (`DetailHeader`), so it scrolls with the songs.
  - At the left, a square cover: 35 % of the width, 112–160 dp (`detailCoverSide`).
  - At its right:
    - the title, bold, 20 sp, up to 2 lines;
    - the secondary text, `bodyMedium`, up to 3 lines;
    - the metadata, 13 sp, secondary color, up to 2 lines.
  - A missing text takes no room.
- In a playlist the header item has a String key, so it is never draggable; the entries keep their Int keys.
- Artistas and Géneros keep their old `PageHeader` with the title.

Name and description (P3):
- In a playlist's header, tapping the title opens the existing `NameDialog` and saves through `PlaylistStore.rename`. There is no second rename path.
- Tapping the description opens `DescriptionDialog`.
  - With no description, the subtle hint «Agregar descripción» opens the same dialog.
  - The dialog has a multiline field, a «N / 300» counter, and Cancel and Save.
  - Typing stops at `MAX_DESCRIPTION_LENGTH` = 300 UTF-16 units. `limitDescription` never splits a surrogate pair.
- `PlaylistStore.setDescription`:
  - stores `playlistDescription(raw)`: trimmed at both ends, inner line breaks kept, blank stored as `null`;
  - returns `PlaylistResult.TooLong` over the limit, with nothing changed.
- `PlaylistSummary` (the list's query) carries `description` and `coverFile`, so Room's flow updates the page and the list at once.
- No pencil and no extra controls: the texts themselves are tappable.
  - TalkBack labels: «Renombrar», «Editar descripción».
  - While selecting songs, nothing in the header is tappable, and the hint is hidden.
- Tap areas (`IdentityTexts`, a small custom `Layout` in `DetailHeader`):
  - The editable title's area is at least 48 dp tall, and so is the part of the description's area that is the description's own.
  - The texts never move from where a Column puts them.
  - The title's area takes in the header's top padding and, when needed, the top strip of the description's line. The title is placed last, on top, so that strip is the title's.
  - The description's area grows down over the metadata, which is not tappable.
  - Read only (albums), it lays out exactly as a Column.
  - Measured: a one-line title is 24 dp tall.

Custom covers (P4 processing and storage, P5 on screen):
- Picker (`ui/CoverPicker.kt`, `rememberCoverPicker`): `ActivityResultContracts.PickVisualMedia` with `ImageOnly`. No storage permission.
  - API 23 and 29 open DocumentsUI; there, Back first goes up a folder.
  - API 37 opens the system photo picker (`com.google.android.photopicker`), which asks to confirm with «Done» even for one image.
  - The image is read right away, under the picker's temporary grant, and copied into the app, so no persistable permission is needed.
- Processing (`PlaylistCoverProcessor`, `library/playlist/PlaylistCovers.kt`):
  - It reads at most `MAX_COVER_SOURCE_BYTES` (5 MB) and stops right after the limit (`TooLarge`). An unreadable or undecodable source is `Unusable`.
  - It decodes subsampled (`coverSampleSize`: the largest power of two that keeps the shorter side ≥ 512 px).
  - It reads the EXIF orientation from memory with AndroidX `ExifInterface` on every API. All 8 orientations are applied, and a damaged EXIF block means "as stored".
  - It crops the centered square, scales it down to at most 512 × 512 (never up), puts transparency on white, and encodes JPEG quality 85.
  - The file name is `coverFileName`: the SHA-256 of the JPEG bytes plus `.jpg`.
  - It touches neither Room nor disk.
- Storage: `filesDir/playlist-covers/`, a second `ArtworkStore` (atomic writes, its own `tmp/`), apart from `filesDir/artwork` and its cleanup.
- `PlaylistStore` owns the files and `coverFile`, under the same mutex as every other playlist operation:
  - `setCover(id, cover | null)`:
    1. The new file is written first, or reused when its name already exists (never rewritten).
    2. One transaction then points `coverFile` at it. Until then, and on any failure, the previous cover stays.
    3. After a commit, the previous file is deleted if no playlist uses it (`coverUses`). If Room did not take the new file (failed or stale), it is deleted when unused.
    - The file deletion comes right after the commit, so Room may already show the change before the file is gone. Tests must wait for the file, not only for Room.
  - `delete(id)` also deletes its cover file when unused.
  - `sweepCovers()` runs once per process when the store is created (`NezhApplication`). It removes temporaries and files no playlist uses, such as those left by a process that died between writing and Room.
- On screen:
  - `PlaylistThumbnail` shows `coverFile` through `ArtworkImage`, with the same loading and cache as album covers. Names are content hashes, so a new cover is never a stale cached one.
  - With no `coverFile`, or when the file is gone or does not decode (`ArtworkImage(fallback = …)`), the neutral square with the playlist icon is shown.
  - The same thumbnail is used in the list, the header and the «Agregar a playlist» dialog.
- Tapping the header's cover:
  - With none, it opens the picker at once.
  - With one, a menu offers «Cambiar portada» and «Quitar portada». Removing asks no confirmation.
  - Not tappable while selecting.
  - TalkBack: «Portada de la playlist», action «Cambiar portada».
  - Errors keep the previous cover and show a notice: «La imagen supera los 5 MB», «No se pudo usar esa imagen», or the store's failure notice.

Tests:
- JVM: `DetailHeaderTest`, `PlaylistDescriptionTest`, `PlaylistCoverRulesTest`.
- `NezhDatabaseMigrationTest`, `PlaylistStoreTest`, `PlaylistCoverProcessorTest`, `PlaylistCoverStoreTest`: API 23, 29 and 37.
  - `PlaylistCoverStoreTest` makes Room refuse a change with a SQLite trigger.
  - `PlaylistCoverProcessorTest` checks orientation with an asymmetric four-quadrant fixture.
- `DetailHeaderUiTest`, `PlaylistScreensUiTest`, `CoverPickerTest`, `PlaylistCoverUiTest`: API 23 and 29.
  - `PlaylistCoverUiTest` checks covers by their pixels (`captureToImage`), which needs API 26. On API 23 it checks only Room and the files.
  - The picker is stood in for with a fake `ActivityResultRegistry`.
- `PlaylistCoverBenchmarkTest` logs times under the logcat tag `NezhCoverBench`.
- The real system picker was driven by hand through adb (`uiautomator dump`, `input`, `screencap`) on API 23, 29 and 37, covering:
  - pick, cancel, a non-image `.jpg`, a 6 MB file, replace and remove;
  - in the header and the list.
- Not yet tested on the Moto.

### Current development priorities

The product owner determines the order of work. The known roadmap includes:

1. Playback reliability and format compatibility.
2. Library-wide shuffle and advanced in-session queue management (implemented; see above).
3. Playback screen visual improvements (the segmented seek bar and the cover gestures are implemented; see above).
4. Persistent playback session (implemented; see "Playback session persistence" in Section 7). Media3 playback resumption for system and Bluetooth controls (`onPlaybackResumption`, a media button receiver) is not part of it and is not implemented.
5. Library search (implemented; see "Library search (Buscar)").
6. Artist, album and genre browsing (implemented; see "Artistas, Álbumes and Géneros").
7. Playlist improvements and iTunes XML synchronization. Playlists Core and Plus P1–P5 are implemented: see "Playlists (Core)" and "Playlists Plus". iTunes XML (P6) is not.
8. GitHub Releases-based application updates.
9. Automatic Spanish/English localization (implemented; see "Language and localization").
10. GitHub-based CI/CD.

Other planned capabilities include sleep timer, favorites, listening history, and additional playback controls.

Do not start roadmap items unless explicitly assigned.

### Language and localization

Nezh is localized in English and Spanish (roadmap item 9). The language follows the Android system language through Android's own resource selection. There is no in-app language selector or setting, and none may be added without approval.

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

- Audio test fixtures in `app/src/androidTest/assets/` are generated by the scripts in `tools/fixtures/` (Python standard library only, deterministic). Regenerate them with those scripts; do not edit fixture files by hand. `make_tag_fixtures.py` makes `assets/tags/` (the collection fields per format).
- Some fixtures are produced differently, as documented in `tools/README.md`: some are encoded on the device at test time, and the compressed ALAC files were encoded outside the project. Do not replace them without approval.
- `tools/README.md` documents the format compatibility matrix and library-scan benchmarks, including the `adb logcat` tags used to read their results.
- `tools/library-bench/generate_library.sh` creates files on the device. Use it only on an emulator, as its documentation states.
- Instrumented format tests depend on the decoders available on each device. When reporting results, state the device or emulator and API level used.

### Test devices

- Emulators:
  - `Nezh_API_29`: Compose UI tests, i.e. the `ui` package.
  - `Medium_Phone_API_37.0`: playback tests, i.e. the `playback` package.
  - Compose UI tests that use the compose rule cannot run on API 37. Espresso 3.5.1 fails there with `InputManager.getInstance`. For API 37 checks, use `ActivityScenario` (see `NezhDynamicColorTest`).
  - `Nezh_API_23` (google_apis x86_64, created on 2026-12-03): minSdk compatibility checks.
    - Right after its first boot its Android framework once restarted by itself and lost the installed apps; reinstall if `am instrument` cannot find the instrumentation.
    - On it, `listOf()` with 12 strings in a test (compiled to `filled-new-array/range`) ran as a null array; `NezhDatabaseMigrationTest` builds its SQL lists with `add()` for that reason. App code using the same instruction with 8–10 elements works there. Cause not proven.
  - Run one emulator at a time, and close it before starting the next (owner's instruction, 2026-12-03). Run targeted tests; full suites only with a reason.
  - `lint` must report no `NewApi` (minSdk 23): `Comparator.thenComparing` and similar Java 8 defaults need API 24; use Kotlin's `thenBy` / `compareBy`.
- The owner's physical device is a Moto G7 Plus. While it is connected:
  - Never use Gradle `connectedDebugAndroidTest`: it uninstalls the app and wipes the owner's data. Install with `adb -s <device> install -r` and run tests with `am instrument`.
  - Do not install on it or change it without the owner's explicit permission.
- Do not run Gradle on the host while instrumented tests are running. Avoid running the API 29 and API 37 suites in parallel. Host load has coincided with intermittent failures such as `FormatCompatibilityTest.formatMatrix`.
- Every instrumented test must start without a saved playback session.
  - `PlaybackSessionIsolation`, a `RunListener` registered as the `listener` runner argument in `build.gradle.kts`, stops `PlaybackService` and deletes the saved session before each test.
  - Gradle passes that argument; `am instrument` does not. Add `-e listener com.hachicorp.nezh.playback.PlaybackSessionIsolation`.
- Tests that launch `MainActivity` must not depend on the device's own state:
  - The language: find UI text through `uiText(R.string.…)`.
  - The section configuration: `MainNavigationPlayerTest` sets the defaults and restores the device's own settings afterwards. The owner may use the emulator app between test runs.
- Known intermittent tests, cause not proven. Each has passed when repeated in isolation:
  - `QueueDragUiTest`: first run after a cold boot, or during full-package runs.
  - `UnicodePlaybackTest`: in full-package runs.
  - `FormatCompatibilityTest.formatMatrix`.
  - `loadingAQueueOfThousandsOfTracksDoesNotBlockTheMainThread`.
  - `ArtworkImageTest.trackWithoutCoverShowsThePlaceholder` (API 29): failed in 2 of 4 full runs of the `ui` + `library` packages (its first wait, «cover shown»), passed 12 of 12 targeted runs, including with the same tests before it. The screen never turns off on that emulator. No relation with Playlists Core found; `ArtworkImage` was not changed.
- Emulator performance varies a lot between sessions. For example, the same cover benchmark gave 49, 79 and 70 ms in three API 29 sessions. Compare two implementations in the same session, alternating which runs first, never across sessions.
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
