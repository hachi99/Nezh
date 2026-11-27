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
- **UI state:** there is currently no Jetpack `ViewModel` and no Navigation Compose. `MusicLibrary` lives in `NezhApplication` and survives Activity recreation; `MainActivity` creates the `PlayerConnection`. Adopting `ViewModel` or Navigation Compose is an architecture change and requires approval, even when a roadmap item (search, artist/album browsing) seems to call for it.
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

Do not implement these features again without first inspecting their current implementation.

### Implemented in the working tree, pending Git integration

The following work exists as uncommitted changes in the working tree. It is not yet integrated through Git and must not be described as committed or released:

- A library-wide "Aleatorio" action that replaces the queue with the entire music library, enables shuffle, and starts at a random track (`PlayerConnection.shuffleAll`). It includes related UI and tests.
- Changes to the playback screen layout (`NowPlaying`).
- `third_party/java-alac-decoder/SOURCE.md` (ALAC provenance documentation, referenced in Section 4) is untracked.

Do not discard, overwrite, or rework this work unless the task requires it. Before relying on it, check `git status` to confirm whether it has been committed since this document was written.

### Current development priorities

The product owner determines the order of work. The known roadmap includes:

1. Playback reliability and format compatibility.
2. Library-wide shuffle and advanced in-session queue management.
3. Playback screen visual improvements.
4. Persistent playback queue: restore the queue, current track, and playback position after the app process dies, including Media3 playback resumption for system and Bluetooth controls. This is a separate task from in-session queue management, and its storage strategy requires approval.
5. Static per-track waveform visualization.
6. Library search.
7. Artist and album browsing.
8. Playlist improvements and iTunes XML synchronization.
9. GitHub Releases-based application updates.
10. Automatic Spanish/English localization.
11. GitHub-based CI/CD.

Other planned capabilities include sleep timer, favorites, listening history, and additional playback controls.

Do not start roadmap items unless explicitly assigned.

### Language and localization

- Spanish is currently the base language. UI strings in `app/src/main/res/values/strings.xml` are written in Spanish, and there are no other locale resource folders yet.
- Spanish/English localization (roadmap item 10) is pending. Until it is assigned, add new user-visible strings in Spanish to `values/strings.xml`. Do not hardcode user-visible text in composables.
- Code, comments, identifiers, logs, and technical documentation are written in English.

### Static waveform requirements

The planned waveform is a static representation of each track, not a real-time equalizer.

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
