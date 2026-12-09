# Nezh — Project Instructions

## 1. Project overview

Nezh is an Android local music player focused on owning and controlling the user's music library.

Product vision: **"Your music. Your rules."**

Nezh puts the user's local music, playback reliability and queue control first. It is offline-first: it must not depend on streaming services, user accounts, cloud infrastructure or an internet connection for normal playback.

### Product principles

- Local music playback is the primary purpose.
- Playback reliability takes priority over visual features.
- The user controls which folders are scanned. Do not index unrelated audio (e.g. messaging-app voice notes) unless the user chooses those locations.
- Queue management is a core feature, not an afterthought.
- Shuffle must remain predictable and respect user control.
- Support standard Android media controls and Bluetooth controls.
- Keep the application maintainable, stable and lightweight. Resource usage is a hard constraint: no polling, timers, wakelocks, persistent services, extra observers or recurring background work without a concrete need.
- No advertisements, subscriptions, accounts, streaming, analytics or cloud services without explicit approval.
- Prefer practical, native-feeling UI over unnecessary visual complexity. Preserve Nezh's own visual identity; do not imitate other players blindly.

## 2. Technical baseline

Verified against `gradle/libs.versions.toml` and `app/build.gradle.kts`. Always re-check the Gradle files before relying on a version.

- Kotlin, Jetpack Compose, Material 3 (Compose BOM `2026.02.01`). Gradle Kotlin DSL; dependency catalog `gradle/libs.versions.toml`.
- Single module `:app`. Namespace and application ID: `com.nezhlabs.nezh` (see "Identity" below before changing either).
- minSdk 23, compileSdk 37, targetSdk 37. Java source/target 11.
- Android Gradle Plugin 9.5.2 with AGP's built-in Kotlin (the `kotlin-android` plugin is not applied). Compose compiler plugin 2.2.10 (the catalog's `kotlin` entry). KSP 2.3.14 (Room compiler). Gradle wrapper 9.6.0; configuration cache enabled (`gradle.properties`).
- Media3 1.11.1 (`media3-exoplayer`, `media3-session`).
- Room 2.8.5. Schemas exported to `app/schemas/` (versioned in Git).
- Guava 33.3.1-android and AndroidX ExifInterface 1.3.6: the same versions Media3 already ships, declared because Nezh uses `ListenableFuture`/`Futures` and EXIF directly (ExifInterface approved by the owner on 2026-12-04).
- Other AndroidX: core-ktx 1.10.1, lifecycle-runtime-ktx 2.6.1, activity-compose 1.8.0. Tests: JUnit 4.13.2, androidx.test.ext:junit 1.1.5, Espresso 3.5.1, Compose ui-test-junit4.
- A Java ALAC decoder (third-party, see Section 4) is the fallback for devices without native ALAC decoding.
- Release build: R8 optimization enabled (`optimization { enable = true }`) with `packageScope` limited to `androidx.**`, `kotlin.**`, `kotlinx.**`. There is no signing configuration: the release APK is unsigned. versionCode 1, versionName "1.0".
- `androidResources.localeFilters` = `en`, `es`.

Do not assume a feature or dependency is absent because it is not listed here. Inspect the project first.

### Identity

- Visible name: «Nezh» (`app_name`). Developer identity: NezhLabs. Application ID, namespace and base package: `com.nezhlabs.nezh`. The GitHub repository stays `hachi99/Nezh`.
- Nezh's own identifiers use the same prefix: internal session actions and extras (`com.nezhlabs.nezh.*` in `PlaybackService` and `NezhPlayer.kt`), the Room schema folder (`app/schemas/com.nezhlabs.nezh.library.db.NezhDatabase/`) and test provider authorities (`com.nezhlabs.nezh.test.*`). Do not reintroduce references to the previous developer identity in code, resources, configuration or documentation.
- The application ID changed on 2026-12-09 (owner decision): installations made before that are a different Android app, with no upgrade path and no data migration. A new installation starts with empty app data, and music folders must be chosen and authorized again. Changing the application ID again would do the same, and changing the namespace/packages requires moving (never editing) the schema folder. Neither may change without the owner's decision.

#### Launcher icon: technically integrated, design provisional

- **The current icon is provisional, not Nezh's final design.** It stays as it is until the owner commissions and provides the definitive icon.
- Integration (done 2026-12-09): the owner's layers `res/drawable-xxxhdpi/ic_launcher_background.png` (opaque black) and `ic_launcher_foreground.png` (white on transparency), 1024 px each, kept unmodified (in `drawable-xxxhdpi` so they are not enlarged when decoded). `mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml` inset the foreground 11% per side so the whole design fits the 66 dp safe zone. API 23–25 use `mipmap-*dpi/ic_launcher.webp` and `ic_launcher_round.webp`, derived from the layers at the same scale. `LauncherIconTest` checks the adaptive layers, the safe zone and the legacy sizes.
- No monochrome layer, by explicit owner decision: Android 13+ shows the full-color icon. This is intentional and accepted (lint `MonochromeLauncherIcon` is ignored in those XML files).
- When the definitive design arrives, replace the graphic resources (the two layers and the derived legacy WebP files, and the inset if the new art needs another one) and keep the integration as it is.

## 3. Architecture

These are established design decisions. Changing any of them requires approval (Section 5).

- **Dependency wiring:** manual, no DI framework. `NezhApplication` lazily creates the app-wide objects: `NezhDatabase`, artwork cache, `MusicLibrary`, `PlaybackSessionStore`, `PlaylistStore`, `PlaylistImporter`, `SectionStore`, `SearchSettingsStore` and `LastPlaybackState`, plus an application `CoroutineScope` (`SupervisorJob`, `appScope`).
- **UI state:** no Jetpack `ViewModel`, no Navigation Compose. App-scoped holders survive Activity recreation; screen state uses `rememberSaveable` (survives recreation and process death while the task exists; it is not durable storage). `MainActivity` creates the `PlayerConnection`. Adopting `ViewModel` or Navigation Compose requires approval.
- **Playback process model:**
  - `PlaybackService` is an exported `MediaSessionService` running as a `mediaPlayback` foreground service, so system UI, notifications, Bluetooth and other controllers can bind to it.
  - The player and the `MediaSession` live on a dedicated `HandlerThread` (`NezhPlayback`), accessed through `playerHandler`. Every player/session access and callback happens on that thread.
  - The UI never touches the player: `PlayerConnection` talks to the session through a `MediaController` on the main thread. `MainActivity` connects in `onStart` and disconnects in `onStop`.
  - `onTaskRemoved` stops the service when nothing is playing; ongoing playback continues after the task is removed.
  - Do not block the main thread on the player thread, except the existing session creation in `PlaybackService.onCreate`.
- **Package structure** (`app/src/main/java/com/nezhlabs/nezh/`): `library/` (folders, scanning, metadata, `MusicLibrary`), `library/db/` (Room), `library/artwork/`, `library/playlist/` (store, covers), `library/playlist/imports/` (playlist import), `playback/` (service, connection, queue, session, technical info), `playback/alac/`, `ui/` (screens), `ui/theme/`.
- **Backup:** `android:allowBackup="false"`. Do not change without approval.
- No `configChanges` in the manifest: rotation and other configuration changes recreate `MainActivity`. Do not add `configChanges` to avoid recreation; preserve state instead (Section 8, "State and lifecycle").

## 4. Licensing and third-party code policy

**This is a mandatory project rule.**

Before proposing or implementing any dependency, library, codec, third-party code or externally sourced implementation that may introduce copyright, licensing, attribution, distribution or commercial obligations:

1. Identify its origin and exact version or commit.
2. Inspect the actual license and relevant source-file notices.
3. Identify attribution, redistribution, source-disclosure, modification and other obligations.
4. Explain the implications for Nezh, including APK distribution and the public repository.
5. Present the findings to the project owner.
6. Wait for explicit approval before integration.

Do not assume a library is safe because it is popular, open source or used elsewhere, nor that downstream projects' practices establish permission. Do not remove, merge, rewrite or simplify existing copyright notices or license texts. Preserve third-party attribution, license files, provenance documentation and required notices. The Java ALAC decoder and its license documentation are established components: do not replace, rewrite or alter them without explicit approval. Do not reintroduce FFmpeg without approval and a new licensing review. If licensing is unclear, stop and explain.

### Byte-for-byte protected files

`.gitattributes` marks these paths `-text` (no end-of-line conversion):

- `app/src/main/assets/licenses/**`
- `app/src/main/java/com/beatofthedrum/alacdecoder/**`
- `third_party/java-alac-decoder/**`

Contents:

1. **Upstream license texts, verbatim.** `ThirdPartyNoticesTest` (`app/src/test/java/com/nezhlabs/nezh/ui/ThirdPartyNoticesTest.kt`) verifies their SHA-256: `Apache-2.0.txt`, `BSD-java-alac-decoder.txt` (identical to `third_party/java-alac-decoder/license.txt`), `Hammerton-ALAC-decoder.txt` (identical to `third_party/java-alac-decoder/LICENSE-Hammerton.txt`), `MIT-checker-qual.txt`, all in `app/src/main/assets/licenses/`.
2. **Third-party sources** from the Java Apple Lossless Decoder at upstream commit `afd5bf30`, with upstream Git blob ids in `third_party/java-alac-decoder/SOURCE.md` (no automated check; `git hash-object <file>` must equal the listed blob for unmodified files). Unmodified: `AlacFile.java`, `LeadingZeros.java`, `Defines.java`, `third_party/java-alac-decoder/license.txt`, `README`. Modified by Nezh: `AlacDecodeUtils.java` (documented in `NEZH-CHANGES.md` and `nezh-changes.diff`).
3. **Nezh-authored files:** `AlacPacketDecoder.java` (adapter in the third-party package); provenance docs `SOURCE.md`, `NEZH-CHANGES.md`, `nezh-changes.diff`; library lists `app/src/main/assets/licenses/androidx-libraries.txt` and `media3-libraries.txt` (`ThirdPartyNoticesTest` checks their format).

Rules: do not edit, reformat, re-encode, normalize line endings or auto-clean these files; do not change their `.gitattributes` entries. Changes to groups 1 or 2 require explicit approval and must update the provenance docs. Group 3 changes only within an approved task and must match what the APK ships.

## 5. Roles, decisions and working procedure

The project owner has final authority over product scope, architecture, dependencies, licensing and priorities. Your role: implement approved tasks, investigate problems, write and maintain tests, review implementations, identify risks, and recommend improvements with reasons, alternatives and trade-offs.

### Approval required

Do not independently: change the architecture; add or replace major dependencies or Gradle plugins; introduce third-party code; change minSdk, targetSdk, compileSdk, namespace or application ID; add modules or layers; change database schemas or persistence strategies; introduce network services, analytics or external APIs; perform broad refactors; remove functionality, files or compatibility without justification; change established product behavior. When a task needs one of these, stop and ask. Small implementation details inside an approved task may be decided independently.

The owner normally assigns work in stages and reviews each one: stop after each stage, do not start the next on your own, and do not declare a stage closed before the owner validates it (often on the Moto G7 Plus).

### Before changing code

1. Read `CLAUDE.md` and `SKILL.md` completely (`SKILL.md` is not loaded automatically; it defines the "ub-mode" workflow: Make it Work → Make it Right → Practice).
2. Read the relevant source files and existing conventions.
3. Check the dependency catalog before considering a dependency.
4. Identify the minimum set of files to change; state assumptions, risks and scope.

### While and after implementing

- Keep changes scoped; no unrelated formatting, refactoring or "improvements"; do not overwrite user work; do not edit generated files or the Gradle wrapper without approval.
- Prefer tests first (TDD) and see them fail for the expected reason.
- Report: what changed and why, files touched, tests and builds run with exact results, what was not verified, and the final state.

### Git

- No commit, push, pull, merge, rebase, checkout, branch switch, reset, stash or history rewrite unless the owner explicitly asks. The owner normally performs Git operations through the IDE.
- Do not discard uncommitted changes or stage unrelated files. Do not delete backups, fixtures, diagnostics or user data without approval.
- `SKILL.md` is a versioned project document: do not modify, move, rename or delete it without authorization.
- Commit messages, when requested, follow the existing style: Conventional Commits in English, lowercase (e.g. `feat(playlists): add playlist import from itunes`).

### Communication

Be concise, technical and transparent. Before a significant decision, explain what must change, why, alternatives and trade-offs. If requirements are ambiguous, ask instead of inventing behavior. Distinguish confirmed facts, inferences, hypotheses and unverified assumptions. Do not overstate test coverage. The owner reads reports in Spanish.

## 6. Engineering principles

- Simple, readable, maintainable Kotlin; official Android and Kotlin conventions; immutable data where practical.
- Keep UI separate from business logic; no database, file-scanning or playback logic in composables.
- Do not duplicate logic; reuse existing components and mechanisms instead of parallel implementations.
- Handle errors explicitly; never swallow exceptions silently.
- Never block the main thread; use coroutines for asynchronous work.
- Respect lifecycle and background execution limits; request only the permissions a feature needs.
- Preserve user data; avoid destructive operations.
- Keep API 23 compatible: lint must report no `NewApi` (e.g. `Comparator.thenComparing` needs API 24; use Kotlin's `thenBy`/`compareBy`).
- KISS: the smallest change that correctly solves the problem; no speculative abstractions.

### Android guidelines

- Jetpack Compose for UI. Storage through the Storage Access Framework (SAF). Never scan the entire device storage without product approval; do not assume filesystem paths are accessible.
- Playback behavior is independent of screen lifecycle; do not change playback as a side effect of UI changes. Preserve media controls and Bluetooth integration.

### Language and localization

- English is the default (`app/src/main/res/values/strings.xml`); Spanish in `values-es/strings.xml` for every Spanish region. The language follows the system; there is no in-app selector, and none may be added without approval. With any other system language everything is English (`localeFilters`).
- Every user-visible string goes into both files with the same name and format arguments; `StringResourcesTest` (JVM) enforces it. Spanish plurals need `one`, `many` and `other`; English `one` and `other`. `app_name` is `translatable="false"`.
- Never hardcode user-visible text in Kotlin/Compose, including content descriptions. Non-UI code receives text from resources (`StringLookup` in `playback/TechnicalInfo.kt`). Use format arguments and plurals, not concatenation.
- Not translated on purpose: license texts and notices, codec/container/unit names, technical error codes, user content and music metadata.
- Instrumented tests find text through resources (`uiText(R.string.…)`), never literals; `LocalizationTest` checks language selection. Code, comments, identifiers, logs and technical docs are in English.

## 7. Library and playback

### Library

The library is built from user-selected folders (SAF tree permissions). Respect the existing behavior for folder persistence, background scanning and indexing, metadata extraction, artwork, `.nomedia` exclusion, inaccessible folders, and track identity (`TrackIdentity`: SAF authority plus document id; the same file reached through nested folders is one track; content hashes are not used). There is no duplicate detection by content or metadata; duplicates in the queue are allowed by design.

- **SAF permissions are the only authority** for reading a folder. Room rows describe what Nezh knows; they never grant access. Folders that lose their permission are marked, never removed automatically. `FolderStore` (SharedPreferences) holds the pre-Room folder list only for the one-time migration.
- **Scanning:** `MusicLibrary` scans folders one at a time on every app start (changed files only), with a full reconciliation every 7 days (`FULL_RECONCILE_INTERVAL_MS`). The folders being scanned are its in-memory state; `LibraryState.isScanning` is derived from it.
- **Artwork:** private persistent `filesDir/artwork` (not `cacheDir`), deduplicated by image hash, budget `ArtworkCacheManager.DEFAULT_BUDGET_BYTES` (100 MB). Evicted covers are regenerated when needed.

#### Metadata

- `PlatformMetadataReader` (`MediaMetadataRetriever`) reads title, artist, albumArtist, album, genre, year, trackNumber, discNumber, duration, format and the embedded cover; stored in `tracks` and carried by `Track`.
- `artist` and `albumArtist` are stored as tagged and never mixed. `Track.performer` (artist, else album artist) is what the UI shows and groups by artist; `Track.albumOwner` (album artist, else artist) owns the album. `genre` is the whole field, never split.
- `tagNumber`/`tagYear` (`TagValues.kt`) parse "3/12" and "2001-05-04"; totals are not kept. `METADATA_KEY_NUM_TRACKS` is the number of streams, never the album's tracks.
- For MP3, Nezh's own `Id3Tag` reader supplies TPE2, TCON, TYER/TDRC, TRCK and TPOS when the platform's value is missing or wrong (the platform does not read ID3v2.4 TDRC).
- Measured per format (`TagFormatMatrixTest`, fixtures from `tools/fixtures/make_tag_fixtures.py`, API 29 and 37):
  - MP3 ID3v2.3/2.4, FLAC and M4A: artist, album artist, album, genre, track and disc numbers are read. Year: MP3 v2.3 and M4A via YEAR, FLAC via DATE, MP3 v2.4 only via `Id3Tag`.
  - M4A reports the file's creation time as DATE (`19040101T000000.000Z` when unset); `tagYear` rejects it.
  - FLAC with two GENRE comments: Android returns one (measured: the last).
  - ID3v1-style numeric genre "(17)": API 29 returns it as stored, API 37 as "Rock"; a Unicode TCON read by `Id3Tag` wins on both.
  - WAV (RIFF INFO): no tags at all. Ogg Vorbis/Opus: not measured (no encoder for fixtures).
- **Lyrics:** only lyrics embedded in the file (`EmbeddedLyrics`: ID3 USLT, FLAC LYRICS/UNSYNCEDLYRICS, MP4 ©lyr), read on demand, returned as stored. There are no synchronized lyrics, no network lookup and no sidecar files.

### Room database

`NezhDatabase`, file `nezh-library.db`, **schema version 6**, `exportSchema = true`.

| Version | Change | Migration |
|---|---|---|
| 1 | `folders`, `tracks`, `folder_tracks`, `artwork` | — |
| 2 | `playback_session`, `playback_queue_entries` | `MIGRATION_1_2` |
| 3 | `tracks`: nullable `albumArtist`, `genre`, `year`, `trackNumber`, `discNumber`; READ tracks marked PENDING so the next scan reads them once (they keep their metadata meanwhile) | `MIGRATION_2_3` |
| 4 | `playlists`, `playlist_entries` | `MIGRATION_3_4` |
| 5 | `playlists`: nullable `description`, `coverFile` (two `ALTER TABLE`) | `MIGRATION_4_5` |
| 6 | `playlist_entries`: `trackId` nullable and new `sourceFileName`; the table is rebuilt (SQLite cannot drop NOT NULL), every row copied | `MIGRATION_5_6` |

- `NezhDatabaseMigrationTest` checks each migration on a real file of the previous version (built from the exported schema's SQL, no `room-testing`), on API 23, 29 and 37.
- Every schema change requires prior approval and must: increment the version, provide an explicit data-preserving `Migration`, commit the exported schema JSON, and add a migration test. Never use `fallbackToDestructiveMigration`. Never edit exported schema files by hand.
- DAO convention: blocking DAO methods called on `Dispatchers.IO`.

### Playback

Reliable playback is the highest technical priority. Preserve background playback, media session behavior, notification controls, audio focus, error handling, supported formats and the decoder fallback, queue identity and current playback state. Do not introduce a second playback engine or a parallel queue. Do not modify the ALAC decoder or renderer integration without a concrete reason and explicit approval.

### Queue management

Queue management is central. Preserve its architecture:

- Every queue entry has a unique id (UUID, `QueueItem.entryId`) assigned by `PlaybackService`. Duplicates of a track are separate entries.
- Queue edits go through a serialized channel of custom session commands, by entry id: `SET_SHUFFLE`, `MOVE_ENTRY`, `PLAY_NEXT`, `ADD_TO_QUEUE`, `REMOVE_ENTRY`, `CLEAR_UPCOMING`, `PLAY_ENTRY`, `RELOCATE_ENTRIES`. Trusted controllers do not get the standard shuffle command; standard moves are refused by the session's `ForwardingPlayer`. Replacing the queue, transport controls and repeat stay standard Media3 commands.
- Shuffle is `NezhShuffleOrder` (with state), never a plain random sort. With shuffle on, manual moves change only the shuffle order, never the base playlist; turning shuffle off restores the base order from the current song; turning it on makes a new order.
- **Reordering:** `QueueTab` offers drag and the accessibility actions «Subir»/«Bajar» in both modes; the list always shows the play order. `PlayerConnection.moveInQueue` takes positions in the order shown (`QueueSnapshot.shownOrder()`, pending optimistic moves included), translates them with `dropAfter` (`QueueMoves.kt`) and sends `expectShuffle`. The current song cannot be moved. While a shuffle change is on its way (`PlaybackUiState.shuffleChanging`) no reordering is offered. Moves show optimistically (correlated by `opSeq`); a refused move shows one snackbar.
- **Play next block:** `PLAY_NEXT` inserts after the upcoming block member that is latest in the play order, else right after the current entry (in the queue and the shuffle order, via a one-time `NezhShuffleOrder.NextInsertion`). A member leaves the block when moved, removed, played or skipped past (`PlayNextBlockKeeper`, which empties the block and returns when the timeline is empty: regression fix C1). The block empties when shuffle changes, on `CLEAR_UPCOMING`, on queue replacement, when a song starts in an empty queue, and when the queue becomes empty.
- `ADD_TO_QUEUE` appends at the end (and the end of the play order). With an empty or finished queue, both insertions start playing the song.
- Next buttons use `PlaybackUiState.canSkipToNext` (Media3's `COMMAND_SEEK_TO_NEXT`); Repeat All wraps around.
- The library-wide «Aleatorio» replaces the queue with every track, shuffle on, starting at a random track (`PlayerConnection.shuffleAll`).

### Playback session persistence

The last session (queue and order with entry ids, current entry and position, shuffle with its exact order, repeat, the play-next block) survives process death and phone restarts. It is always restored **paused**.

- Storage (Room v2+): `playback_session` (single row `id = 0`; no row = never saved; a row without entries = the user emptied the queue) and `playback_queue_entries` (`queueIndex`, unique `entryId`, `trackId`, `documentUri` as the locator, `shufflePosition` when shuffling; no foreign key to `tracks`). Code: `PlaybackSessionStore` and the pure model in `PlaybackSession.kt`.
- Ownership: `PlaybackService` (`SessionKeeper`, on `NezhPlayback`) is the only writer and restorer. ExoPlayer is the authority of the live state, `NezhShuffleOrder` of the order.
- Restore: read in the background when the service is created and applied on the player thread directly on ExoPlayer, never through `MediaController`. Order: shuffle and repeat on the empty queue; `setMediaItems` with saved ids, current entry and position; `setShuffleOrder(NezhShuffleOrder.ofPlayOrder(...))`; the play-next block; `playWhenReady = false`; `prepare()`. Items come from the index when known, else from the saved `documentUri`. Any user change to the queue before the restore is applied cancels it. Nothing is saved until the restore is applied or given up.
- Saving: queue, current entry, shuffle or repeat changes save the whole session (`Player.Listener.onEvents` plus an explicit save after each queue command); play/pause, seek, stop and end save the position, plus every 10 s while playing. `onDestroy` is not a save point. One writer thread; saves merge into the latest; one transaction each. The player thread never waits for Room.
- No boot receiver, media button receiver or `onPlaybackResumption`: the session is restored only when Nezh or another controller starts the service.

#### Library pruning

`MainActivity.keepQueueWithinLibrary` (`QueueFilter`) handles only entries of folders the user removed. An entry whose track is still in another configured folder is relocated to it (`TrackDao.locations`, `preferredLocations`), even without permission at that moment; the rest leave the queue. Relocation happens before the removal (`MusicLibrary.removeFolder(key, beforeRemoval)` → `PlaybackSessionStore.relocate`, then the live service via `RELOCATE_ENTRIES`), keeping entry id, queue place, shuffle place and play-next membership. If it does not start within 2.5 s it is cancelled; once started it is awaited up to 10 s; if it does not finish, the folder is not removed and the "folder list could not be saved" notice is shown. Entries of folders that lost permission, are unavailable or still scanning stay in the queue and report the existing error when played (owner decision, 2026-12-02).

## 8. Features and UI

### Main navigation

- Bottom bar (`SectionBar`, `ui/MainNavigation.kt`) with seven sections; default order Música, Artistas, Álbumes, Géneros, Playlists, Buscar, Más. Géneros is hidden by default (`Section.hiddenByDefault`). The six normal sections can be hidden (all six at once included); Más can never be hidden but can be reordered.
- `SectionLayout` (`ui/Sections.kt`) can only be built valid. A section missing from a stored order is added after the others with its default visibility.
- `SectionStore` (SharedPreferences `sections`): order, hidden sections and last visited section, read once on a background thread (the screen waits for it). Never change `Section.key` values: that would lose every user's configuration. Damaged values are repaired.
- Start: the last section visited if still in the bar; else Música; else Más.
- Más lists the hidden sections (only when there are some), Editar secciones (switches, drag or «Subir»/«Bajar»), Carpetas de música (SAF folder management) and the license notice. Pages opened from Más keep Más selected; Back returns to Más.
- Labels are never cut: they shrink to 10 sp; if they still do not fit, or an item would be under 48 dp, the bar scrolls sideways.
- `PlayerScreen` holds the saveable `Destination`; each section keeps its own state through a `SaveableStateHolder`. Changing section never touches playback.
- Icons are Material Design icons (Apache 2.0), each file naming its icon.

### Responsive layout (portrait and landscape)

Decisions use the space actually available (`BoxWithConstraints`), never the device orientation alone. No `WindowSizeClass` or adaptive library.

- **Navigation rail:** `useNavigationRail(width, height)` = wider than tall **and** at least 360 dp of content beside the 80 dp rail. Then `SectionRail` (Material `NavigationRail`, same sections, order, icons, labels and colors as the bar; it scrolls vertically when short) sits at the left, and the title bar, content, scan ribbon and mini player form the column at its right. Otherwise the bottom bar. A narrow split-screen window keeps the bar.
- **Now Playing:** `coverBesideDetails(width, height)` puts the cover beside the details when the area is wider than tall and at least 320 dp remain for the details; the cover takes the full height but at most half the width; details are capped at 480 dp and scroll in short windows. Otherwise the portrait arrangement (unchanged). The lyrics open/closed state lives above both arrangements so it survives a rotation.
- **Alphabet index:** shown only when its 27 letters can be at least 10 dp tall (`alphabetIndexFits`: 360 dp of letters); otherwise it is not composed at all (no touch area, no back-gesture exclusion) and the list scrolls normally. Rows keep their 24 dp end margin either way (all list rows have it).
- **Buscar:** below 360 dp of height (`FixedSearchHeaderMinHeight`) the field, checkbox and count scroll with the results; the selection bar stays fixed. Taller areas keep the field fixed.
- **Scan ribbon:** `ScanRibbon` («Escaneando biblioteca…», string `library_scanning`) appears in every section, right above the mini player, while `LibraryState.isScanning`. Accent background with white text: `primary` when white text reaches 4.5:1 contrast, else `primaryContainer` (dark themes). It is not interactive, takes its own row, is a polite live region, and stays 500 ms after a scan ends so it does not blink between folders. It replaced Música's progress bar and scanning message. Now Playing covers it.
- The queue sheet keeps Material's 640 dp maximum width, centered, in landscape (owner decision).

### Library lists

- **Música:** «Aleatorio» row, then songs alphabetically (`TitleOrder`) under sticky letter headers, the alphabet index, and per-song menus («Reproducir a continuación», «Agregar a la cola», «Agregar a playlist»). Tapping a song plays the library from it.
- **Buscar** (`ui/LibrarySearch.kt`, `ui/SearchScreen.kt`): in memory over `LibraryState.tracks`, no Room queries. Fields: title, performer, album, file name without extension. Case and Latin accents ignored (`searchKey`; `isLatin` replaces `Character.UnicodeScript`, API 24); every word must match some field. The index is built once per library version and each query runs after 200 ms, off the main thread. Library versions are compared by content (`==`), never identity: an identity check left Buscar blank after the startup scan (fixed 2026-12-07). Results are grouped by artist (`searchGroups`), unknown artist last. Tapping plays every match from that song when «Reproducir coincidencias» is checked (default on; `SearchSettingsStore`, SharedPreferences `search`, key `play_matches`), else that song alone. Opening Now Playing clears focus so the search keyboard cannot come back over it.
- **Artistas, Álbumes, Géneros** (`ui/LibraryCollections.kt`, `ui/CollectionScreens.kt`): derived in memory from `LibraryState.tracks` once per library version (`CollectionsCache`, shared by the three), compared with a secondary-strength collator. Albums are identified by name plus `albumOwner`; artists are performers (an album artist alone is not an artist); genres are the whole field; unknown entries last. Artist page: albums oldest first; album page (`DetailHeader` identity block, songs alphabetically grouped by artist, no per-row covers); genre page: its artists. «Shuffle all» (`collection_shuffle_all`) only on artist, genre and album pages (owner decision). Each section keeps a saveable stack of `CollectionPage`s; Back pops one page (disabled while Now Playing is open); a page whose entry left the library goes back by itself. Measured `CollectionsBenchmarkTest` (API 29): 1,000 tracks 38 ms, 10,000 196 ms, 50,000 ≈ 960 ms.
- **Selection mode** («Seleccionar», never long press) in Música, Buscar, album pages and playlist pages: tapping toggles; the action bar offers «Agregar a playlist» (and «Eliminar» in a playlist). Added in list order. Back leaves the mode first; changing Buscar's query clears it.

### Playlists

- **Data:** `playlists` (UUID `id`, non-blank `name`, unique `Long` `position`, `createdAt`, `description`, `coverFile`) and `playlist_entries` (UUID `entryId` per appearance, `playlistId` with `ON DELETE CASCADE`, `position` unique per playlist, nullable `trackId`, `addedAt`, snapshots `titleSnapshot`/`artistSnapshot`/`albumSnapshot`/`albumOwnerSnapshot` written when added, `sourceFileName` for imported entries). No foreign key to `tracks`: an entry survives its song leaving the library and works again when the same `trackId` returns. No fuzzy matching.
- **`PlaylistStore`** (`library/playlist/`) is the only writer: a `Mutex`, `Dispatchers.IO`, one `runInTransaction` per operation; failures return `PlaylistResult.Failed` with nothing changed; stale ids return `Stale`; no-op moves `Unchanged`. `MainActivity` launches edits in `appScope`.
- **Positions** (`PlaylistPositions`): `STEP` 1024 within ±2^61; appends after the last; a move writes one row at the midpoint; no room → two-phase compaction in the same transaction. Compacting 10,000 entries takes ~1.1–2.0 s (accepted by the owner; do not replace with windowed compaction without approval).
- **Playback** (`playback/PlaylistPlayback.kt`, `playableQueue`): the available entries, in order, duplicates included, go to `playTracks` or `shuffleAll`; unavailable entries are skipped with one notice. The queue is a copy.
- **Screens** (`ui/PlaylistScreens.kt`): the list in manual order (drag or «Subir»/«Bajar»), «Nueva playlist» (empty playlist via `NameDialog`, or import from a file), per-playlist menu (play, shuffle, rename, delete with confirmation). A playlist page: `DetailHeader` (35 % width cover, 112–160 dp; tappable title → rename; description → `DescriptionDialog`, max 300 UTF-16 units, `limitDescription` never splits surrogates; «Agregar descripción» hint), then entries (unavailable ones dimmed). «Agregar a playlist» from song menus and selection.
- **Custom covers:** `PickVisualMedia` (no storage permission); `PlaylistCoverProcessor` reads ≤ 5 MB, decodes subsampled, applies EXIF orientation (AndroidX `ExifInterface`), crops a centered square ≤ 512 px, JPEG 85, named by its SHA-256. Stored in `filesDir/playlist-covers/` (own `ArtworkStore`); `PlaylistStore.setCover` writes the file first, then Room, then deletes unused files; `sweepCovers()` once per process. The 2×2 album mosaic was dropped for good (owner decision).

### Playlist import

Importing a file creates a new, independent playlist (`library/playlist/imports/`, `ui/PlaylistImport.kt`). Entry point: Playlists › «Nueva playlist» › import. «Agregar a playlist» › «Nueva playlist» only asks for a name.

- **Formats** (`parsePlaylistFile`, by extension): `.m3u` (encoding detected), `.m3u8` (UTF-8), iTunes text export `.txt`/`.tsv` (UTF-8/UTF-16, CR line endings, HFS or Windows paths; rows must have the header's field count; POSIX paths in TSV are not handled), iTunes XML `.xml`/`.plist` (`android.util.Xml`; DOCTYPE internal subsets and undeclared entities rejected). Limits: 10 MB (`MAX_IMPORT_BYTES`) and 20,000 entries (`MAX_IMPORT_ENTRIES`).
- **Matching** against the accessible library only (`LibraryState`):
  1. Exact file name with extension (NFC, case-sensitive; `LibraryFileIndex`). Ties: folders by position, then depth-first with files before subfolders.
  2. TXT/TSV/XML only: tags must agree (a conflict blocks the entry); when the name was not found, exactly one song with equal title+artist+album (`TrackTags.kt`, using the tag title, never the file-name title).
  3. M3U/M3U8 only, when the name misses: the iTunes `#EXTINF` form "Title - Artist" (exactly one " - ") against tag title and artist, exactly one candidate (`TitleArtistIndex`).
  4. M3U, when strict title+artist finds none: composite artist credits ("A / B", "A; B", first component) become **suggestions** the user confirms per entry in the preview (`CompositeCreditIndex`; `ImportStep.Preview.chosen`). Never imported automatically.
- Only matched (or confirmed) songs are stored, in the file's order; repeats are separate entries; each keeps its `sourceFileName`. Entries not found appear only in the report.
- **Flow:** `PlaylistImporter` (app-scoped, in `NezhApplication`) keeps the step, the pending open and the pending report separately, so a recreation keeps the preview and its selections. The preview (one `LazyColumn`, sticky header «Posibles coincidencias por confirmar · X de N seleccionadas») lets the user edit the name. Import is blocked while the library loads or scans. After creation the playlist opens, and a report can be saved with `CreateDocument("text/plain")`, written with mode `"wt"` (plain `"w"` left stale bytes on API 29/37). The report is bilingual (English then Spanish, `ReportLanguages`), with CR/LF/tab escaped, and lists not-found entries with similar-name suggestions (`SimilarFileNames`, never treated as matches).
- Validated with the owner's real iTunes exports (TXT, XML, M3U/M3U8) on the Moto on 2026-12-08.

### Now Playing

- `NowPlayingScreen` (`ui/NowPlaying.kt`) opens over the current section (`AnimatedVisibility`); the section stays composed under it and is hidden from accessibility. Opening it clears focus. Back closes it.
- Cover (`CoverWithLyrics`), title/artist/album right-aligned, segmented seek bar (`ui/SegmentedSeekBar.kt`, "Retro Accent": 4 dp segments, 2 dp gaps, 14 dp tall, 48 dp touch area; seeks once on release; a cancelled gesture does not seek), transport with shuffle and repeat, and a technical-information sheet (scrollable; `TechnicalInfo`).
- **Cover gestures** (`ui/PlaybackGestures.kt`, `coverGestures`, one recognizer, zones by touch-down third): center tap shows/hides lyrics; hold left/right third rewinds/fast-forwards (`TrackScan`: 4× doubling each second up to 32×, one seek every 200 ms within the same entry via `seekWithinEntry`, stopping 1 s before the end; never touches play/pause); horizontal swipe from anywhere changes track. **Swipe left = next, swipe right = previous** (confirmed twice by the owner; ask before changing). A swipe needs ≥ 64 dp, ≥ 400 dp/s and horizontal ≥ 2× vertical; it uses `seekToNextMediaItem`/`seekToPreviousMediaItem`, gated by `canSkipToNext`/`canSkipToPreviousTrack`. Accessibility actions «Retroceder»/«Avanzar» step 10 s. The gesture loop reads current state through `rememberUpdatedState`.
- **Lyrics overlay:** white text, horizontally centered line by line, vertically scrollable, over a darkened cover.
- **Queue:** a bottom sheet (`QueueTab`, peek strip «Cola · N» with shuffle/repeat state).
- **Mini player** (`MiniPlayerBar`): title, artist · album, previous/play-pause/next in the accent color; tap or swipe left opens Now Playing.

### State and lifecycle

- Saved across recreation (rotation): section and Más page, collection page stacks, open playlist, list positions (Música, collections, Playlists), Buscar query and selection, song selection mode and ids (`SongSelection.Saver`; ids no longer in the list are dropped by `KeepSelectionWithin`), lyrics open, queue sheet state, text dialogs with their text (new playlist, rename, description, the new-playlist chooser, «Agregar a playlist» by track ids). Destructive confirmations and menus are not saved (owner decision).
- The Playlists list composes its `LazyColumn` only after Room delivers (before that, the «Nueva playlist» row alone): a list measured with one row clamped the restored position.
- **Reconnection:** `PlayerConnection` starts from `LastPlaybackState` (the last real player state another connection saw, in memory, written only by `publishState`), marked `CONNECTING`, without past messages (`provisionalState`). The mini player and Now Playing stay visible while connecting; their controls and cover swipes are disabled until `CONNECTED`, and the position bar is not polled. Every `PlayerConnection` command is ignored without a controller. `MainActivity.onDestroy` forgets the copy unless `isChangingConfigurations`. After process death there is no copy: the UI starts empty, as before.
- **Window theme:** `Theme.Nezh` extends `android:Theme.Material.Light.NoActionBar`; `values-night/themes.xml` uses `android:Theme.Material.NoActionBar`, so the window shown before Compose draws is dark in dark mode. Compose uses `NezhTheme` (dynamic color on API 31+, else the template purple schemes). `enableEdgeToEdge()`; the `Scaffold` applies system bars and display cutout insets.
- **Dialogs and keyboard:** in landscape the software keyboard (Compose disables fullscreen IME) leaves no room for a whole dialog. `NameDialog`'s keyboard Done confirms when the name is valid; the description dialog is multi-line (Enter is a new line), so Back closes the keyboard and then shows Save/Cancel (`DialogKeyboardTest`). The import preview behaves like the latter.
- **Open issue (not resolved):** an intermittent 1–2 s white screen when unlocking the Moto before Now Playing appears. It does not happen every time and has no confirmed root cause: the logs of the reported incident were gone, and the window-theme and reconnection changes above are not a proven fix. Capture the next incident with logcat filtered to Nezh (owner authorization per capture). Any investigation or fix must stay neutral in CPU, memory and battery: no polling, timers, wakelocks, persistent services or other continuous activity.

## 9. Testing and validation

After implementing: run the most relevant unit tests, relevant instrumented tests, lint when appropriate, build Debug (and Release when R8 could matter), verify API compatibility, inspect the final diff. Do not modify tests merely to make them pass; do not disable tests, reduce coverage, add arbitrary delays or retries to hide intermittent failures. For flaky tests: report the exact tests, distinguish app from environment failures, keep the evidence, investigate before proposing changes. Do not claim device behavior without testing on that device. Do not ask the owner for checks that automated tests or ADB can do; ask only for listening, visual inspection or physical interaction.

### Commands

- JVM: `./gradlew :app:testDebugUnitTest`.
- Builds: `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`, `:app:assembleRelease`.
- Lint: `:app:lintVitalRelease` passes. `:app:lintDebug` currently fails on 12 pre-existing `UnsafeOptInUsageError` in `PlaybackService.kt` (Media3 unstable API); its other warnings are known (dependency versions, unused template colors, `AppBundleLocaleChanges` from the bilingual import report). New code must add none, and never `NewApi`.
- Instrumented: install both APKs with `adb -s <serial> install -r -g`, then
  `adb -s <serial> shell am instrument -w -r -e listener com.nezhlabs.nezh.playback.PlaybackSessionIsolation -e class <Class[#method],…> com.nezhlabs.nezh.test/androidx.test.runner.AndroidJUnitRunner`.
  The `listener` (also set in `build.gradle.kts` for Gradle runs) stops `PlaybackService` and deletes the saved session before each test; every instrumented test must start without a saved session.

### Devices and coverage

- `Nezh_API_29`: Compose UI tests (`ui` package). `Medium_Phone_API_37.0`: playback tests (`playback` package); Compose rule tests cannot run there (Espresso 3.5.1 fails with `InputManager.getInstance`), use `ActivityScenario` (e.g. `NezhDynamicColorTest`, `WindowThemeTest`, `ProvisionalStateLifecycleTest`). `Nezh_API_23` (google_apis x86_64): minSdk checks.
- `Nezh_API_29` and `Nezh_API_23` have `hw.keyboard=no`, so the software keyboard really shows (`SearchKeyboardNowPlayingTest`, `DialogKeyboardTest`).
- Run one emulator at a time and close it before starting the next. Do not run Gradle while instrumented tests run (host load has caused intermittent failures). Run targeted tests; full suites only with a reason.
- Landscape is tested with real rotation (`UiAutomation.setRotation`, e.g. `NowPlayingLandscapeTest`, `MainNavigationLandscapeTest`) and with sized boxes (`requiredSize`). Recreation is tested with `ActivityScenario.recreate()` and re-setting content (`RecreationStateUiTest`, `PlaylistImportUiTest`) or `StateRestorationTester`.
- Tests that launch `MainActivity` must not depend on device state: find text through resources; `MainNavigationPlayerTest` sets default sections and restores the device's own.
- In Compose UI tests, long-press and snackbar timeouts run on `compose.mainClock`; advance it (`SystemClock.sleep` does not). For long-press drags, send raw `MotionEvent`s (`QueueTabReorderTest`).
- Emulator performance varies a lot between sessions: compare implementations in the same session, alternating order.

### Known API-specific limitations

- API 23: `captureToImage` needs `PixelCopy` (API 26): pixel tests fail with `NoClassDefFoundError` (`SegmentedSeekBarUiTest`, `NowPlayingControlsColorTest`, `NowPlayingGesturesUiTest.theDirectionIsShownOverTheCoverOnlyWhileHolding`); `PlaylistCoverUiTest` and `ScanRibbonUiTest` skip their pixel checks there.
- API 23: `SearchKeyboardNowPlayingTest` fails (the keyboard does not hide when Now Playing opens); documented for API 29 only.
- API 23: a long `listOf()` in a test can run as a null array (`QueueDragUiTest` NPE; `NezhDatabaseMigrationTest` builds lists with `add()` for this reason). Cause not proven. Right after its first boot the API 23 framework once restarted and lost installed apps.
- API 23: an `AlertDialog` with a text field needs two Backs (the import preview works around it; `NameDialog` does not).
- API 29 emulator: once had a 16 MB app heap (fixed by `adb root; adb shell stop; adb shell start`) and host GPU errors (fixed with `-gpu swiftshader_indirect`).

### Known intermittent tests (cause not proven; each passed when repeated in isolation)

- `QueueDragUiTest` (first run after cold boot, or full-package runs).
- `UnicodePlaybackTest` (full playback-package runs).
- `FormatCompatibilityTest.formatMatrix` (coincided with a host Gradle build).
- `loadingAQueueOfThousandsOfTracksDoesNotBlockTheMainThread`.
- `ArtworkImageTest.trackWithoutCoverShowsThePlaceholder` (API 29, full `ui` + `library` runs).
- `PlaylistImportUiTest`: once "Detected multithreaded access to SnapshotStateObserver" on API 29 (0 of 15 reruns failed; likely Compose/test infrastructure).
- `PlaylistPlaybackTest.aPlaylistQueueIsRestoredAfterTheProcessDies`: once "the service stops" in a long API 23 run; 9/9 twice in isolation.

### Owner's device: Moto G7 Plus (Android 15)

- Never use Gradle `connectedDebugAndroidTest` while it is connected: it uninstalls the app and wipes the owner's data. When it is connected, pin emulator commands with `ANDROID_SERIAL=emulator-5554` (or `-s`), and never restart the ADB server.
- Do not install on it, run tests on it, read its logs or folders, or change it without the owner's explicit permission for that task. Folder access is limited to the folders named in each authorization.
- Never start playback on it. `am instrument` force-stops Nezh (interrupting the owner's playback), and the `PlaybackSessionIsolation` listener would delete the owner's saved session.

### Fixtures and tools

- Audio fixtures in `app/src/androidTest/assets/` are generated by the Python scripts in `tools/fixtures/` (standard library only, deterministic). Regenerate them with those scripts; never edit them by hand. Some fixtures are encoded on the device or outside the project, as `tools/README.md` documents; do not replace them without approval.
- `tools/README.md` documents the format compatibility matrix, scan benchmarks and their logcat tags. `tools/library-bench/generate_library.sh` creates files on the device: emulators only.

## 10. Roadmap

The owner sets the order; do not start roadmap items unless assigned.

### Completed

- Local playback with Media3 and the ALAC fallback; SAF folders, Room index, metadata and artwork.
- Advanced queue management; persistent playback session and its restoration.
- Segmented seek bar and cover gestures; main navigation with configurable sections; English/Spanish localization.
- Library search; Artistas, Álbumes and Géneros.
- Playlists Core. Playlists Plus: custom covers, descriptions, the approved detail header, and playlist import (M3U/M3U8, iTunes TXT/TSV and XML). The 2×2 cover mosaic was dropped for good; do not reopen approved Playlists Plus decisions.
- P7.1–P7.7: centered lyrics, landscape layouts, navigation rail when it fits, global scan ribbon, adaptive alphabet index, state preservation and lifecycle improvements, technical-information and dialog fixes.
- Identity transition to NezhLabs (`com.nezhlabs.nezh`).
- Launcher icon integration (technical). Its design is provisional (Section 2, "Launcher icon").

### Open

- The intermittent white screen on unlock (Section 8, "State and lifecycle"). Not resolved.
- The definitive launcher icon design, when the owner provides it.

### Next (in this order)

1. **CI/CD and automatic updates through GitHub** (one stage). Integration, build and delivery automation (GitHub Actions or other tools decided during the stage), plus Nezh's distribution and automatic update mechanism through GitHub Releases. The concrete technical choices still have to be investigated and approved.
2. **Sleep timer and favorites** (one stage). Sleep timer: stop playback automatically after a chosen period. Favorites: mark songs as favorites and reach them from the library.
3. **Audio ducking.** Start with a read-only audit of audio focus and the current playback behavior; implement nothing until the audit defines a concrete scope.
4. **Metadata enrichment.** A separate stage after audio ducking, not mixed with it.
5. **Cast.**
6. **Android Auto.**

### Ideas and backlog (not committed)

- Listening history: an idea still to be evaluated.
- iTunes library synchronization beyond playlist import (library metadata, ratings, play counts, macOS and Windows exports): a future possibility. Nezh must remain fully usable without iTunes; metadata synchronization and file transfer are separate concerns.
- The definitive launcher icon design: pending; the integrated icon is provisional (Section 2, "Launcher icon").
