# Nezh — Architecture

## 1. Project overview

Nezh is an Android local music player focused on owning and controlling the user's music library.

**Product vision:** "Your music. Your rules."

Nezh puts the user's local music, playback reliability and queue control first. It is offline-first: normal playback must not depend on streaming services, user accounts, cloud infrastructure or an internet connection.

### Product principles

- Local music playback is the primary purpose.
- Playback reliability takes priority over visual features.
- The user controls which folders are scanned. Do not index unrelated audio (e.g. messaging-app voice notes) unless the user chooses those locations.
- Queue management is a core feature, not an afterthought.
- Shuffle must remain predictable and respect user control.
- Support standard Android media controls and Bluetooth controls.
- Keep the application maintainable, stable and lightweight.
- Resource usage is a hard constraint: no polling, timers, wakelocks, persistent services, extra observers or recurring background work without a concrete need.
- No advertisements, subscriptions, accounts, streaming, analytics or cloud services without explicit approval.
- Prefer practical, native-feeling UI over unnecessary visual complexity. Preserve Nezh's own visual identity; do not imitate other players blindly.

## 2. Identity

- Visible application name: `Nezh`.
- Developer identity: `NezhLabs`.
- Application ID and namespace: `com.nezhlabs.nezh`.
- Base package: `com.nezhlabs.nezh`.
- GitHub repository: `hachi99/Nezh`.

Nezh's own identifiers use the `com.nezhlabs.nezh.*` prefix, including internal session actions and extras, test provider authorities and database-related identifiers.

Do not reintroduce references to the previous developer identity in code, resources, configuration or documentation.

### Application ID and namespace

The application ID changed on 2026-12-09 by owner decision. Installations made before that change are a different Android app, with no upgrade path or data migration. A new installation starts with empty app data, and music folders must be chosen and authorized again.

Changing the application ID again would have the same consequences. Changing the namespace or packages also requires moving (never editing) the exported Room schema folder, `app/schemas/com.nezhlabs.nezh.library.db.NezhDatabase/`, because its name follows the database package.

Neither may change without the owner's explicit decision.

### Debug variant

Debug builds use a separate application ID, `com.nezhlabs.nezh.debug` ("Nezh Debug"), and can be installed alongside the Release app. Debug uses the debug signing configuration. The test application ID is fixed: `com.nezhlabs.nezh.test`.

### Launcher icon

The current launcher icon is technically integrated but its design is provisional. It remains in place until the owner provides the definitive design.

When replacing it, preserve the existing adaptive-icon and legacy API 23–25 integration unless the owner approves a different approach. Do not alter the owner's original graphic assets without authorization.

Current integration (under `app/src/main/res/`):

- `drawable-xxxhdpi/ic_launcher_background.png` and `ic_launcher_foreground.png`: the owner's layers, 1024 px each, kept unmodified.
- `mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml`: the foreground is inset 11% per side so the whole design fits the 66 dp safe zone. Adjust the inset only if new art needs another one.
- `mipmap-*dpi/ic_launcher.webp` and `ic_launcher_round.webp`: legacy icons for API 23–25, derived from the layers at the same scale.
- No monochrome layer, by explicit owner decision: Android 13+ shows the full-color icon. Do not add one to resolve the `MonochromeLauncherIcon` lint check, which is intentionally ignored in those XML files.
- `LauncherIconTest` checks the adaptive layers, the safe zone and the legacy sizes.

## 3. Technical baseline

The sources of truth are `gradle/libs.versions.toml`, `app/build.gradle.kts`, `gradle.properties` and `gradle/wrapper/gradle-wrapper.properties`. **Re-check them before relying on any version or configuration value.** Do not assume a feature or dependency is absent because it is not listed here.

- Language: Kotlin.
- UI: Jetpack Compose and Material 3.
- Build scripts: Gradle Kotlin DSL.
- Dependency catalog: `gradle/libs.versions.toml`.
- Modules: single application module, `:app`.
- Namespace and application ID: `com.nezhlabs.nezh`.
- Minimum SDK: 23.
- Compile SDK: 37.
- Target SDK: 37.
- Java source/target compatibility: 11.
- Android Gradle Plugin: 9.5.2, with its built-in Kotlin support. The `kotlin-android` plugin is not applied; adding it requires approval, like any Gradle plugin.
- Gradle wrapper: 9.6.0. The configuration cache is enabled in `gradle.properties`.
- Compose compiler plugin: 2.2.10.
- KSP: 2.3.14.
- Media3: 1.11.1 (`media3-exoplayer`, `media3-session`).
- Room: 2.8.5.
- Room schemas: `app/schemas/`.
- Guava: 33.3.1-android. The same version Media3 already ships; declared because Nezh uses `ListenableFuture`/`Futures` directly.
- AndroidX ExifInterface: 1.3.6. The same version Media3 already ships; declared because Nezh reads EXIF directly. Approved by the owner on 2026-12-04.
- Google Cast sender SDK: `play-services-cast-framework` 22.3.1, declared with `debugImplementation` only. Experimental and under a proprietary license; it must not be added to Release. See `PLAYBACK.md` and `THIRD_PARTY.md`.
- Compose BOM: `2026.02.01`.
- Other AndroidX: core-ktx 1.10.1, lifecycle-runtime-ktx 2.6.1, activity-compose 1.8.0.
- Tests: JUnit 4.13.2, androidx.test.ext:junit 1.1.5, Espresso 3.5.1, Compose ui-test-junit4.
- A Java ALAC decoder is used as a fallback on devices without native ALAC decoding.

### Build and release considerations

- Release builds use R8 optimization.
- Release signing credentials come from outside the repository, as environment variables or user-level Gradle properties: `NEZH_KEYSTORE_FILE`, `NEZH_KEYSTORE_PASSWORD`, `NEZH_KEY_ALIAS` and `NEZH_KEY_PASSWORD`.
- Enforced by the build: with none of the credentials, the release APK is unsigned; with only some, every Gradle build stops, including Debug. A keystore inside the project directory is rejected, and Release never falls back to the debug key.
- `nezh.versionName` and `nezh.versionCode` are set only in `gradle.properties`.
- Owner policy, not enforced by the Gradle build: `versionCode` must increase with every release and never be reused or lowered.
- The recorded R8 package scope is limited to `androidx.**`, `kotlin.**` and `kotlinx.**`.
- Supported resource locales are English (`en`) and Spanish (`es`).

Do not change build configuration, signing, optimization, SDK levels or dependency versions without the owner's explicit approval of that specific change. Approval of a general task does not authorize it: when a task needs one of these changes, stop and ask. See `CLAUDE.md`, Section 5.

## 4. Application architecture

These are established architectural decisions, not suggestions for a new implementation. Changes require owner approval.

### Dependency wiring

- Dependency wiring is manual; there is no DI framework.
- `NezhApplication` creates the application-wide objects. All of these are initialized lazily except `LastPlaybackState`, which is initialized eagerly:
  - Library: `NezhDatabase`, `ArtworkCacheManager`, `MusicLibrary` and `FavoritesStore`.
  - Playlists: `PlaylistStore`, `PlaylistCoverProcessor`, `PlaylistImporter`, `PlaylistExporter` and `PlaylistRestorer`.
  - Playback: `PlaybackSessionStore`, `CastModeHub` and `LastPlaybackState`.
  - Settings: `SectionStore`, `SearchSettingsStore` and `ThemeSettingsStore`.
  - Updates: `SessionInstaller` and `UpdateManager`.
- The application also owns a `CoroutineScope` based on `SupervisorJob` (`appScope`).

Do not introduce a DI framework or a new application-wide dependency layer without approval.

### UI state and navigation

- No Jetpack `ViewModel`.
- No Navigation Compose.
- App-scoped holders survive Activity recreation.
- Screen state uses `rememberSaveable` where appropriate. It survives recreation and process death while the task exists, but it is not durable storage.
- `MainActivity` creates the `PlayerConnection`.

Adopting `ViewModel` or Navigation Compose requires approval.

### Playback process model

- `PlaybackService` is an exported `MediaSessionService` running as a `mediaPlayback` foreground service.
- The service allows system UI, notifications, Bluetooth and other controllers to bind to the session.
- The player and `MediaSession` live on a dedicated `HandlerThread` named `NezhPlayback`.
- `playerHandler` is used to access that thread.
- Every player/session access and callback happens on that thread.
- The UI never accesses the player directly. `PlayerConnection` communicates with the session through a `MediaController` on the main thread.
- `MainActivity` connects in `onStart` and disconnects in `onStop`.
- `onTaskRemoved` stops the service when nothing is playing; ongoing playback continues after the task is removed.
- Do not block the main thread waiting for the player thread, except for the existing session creation in `PlaybackService.onCreate`.

Detailed playback, queue and session behavior belongs in `PLAYBACK.md`.

### Package structure

Main source root:

`app/src/main/java/com/nezhlabs/nezh/`

Recorded package organization:

- `library/`: folders, scanning, metadata and `MusicLibrary`.
- `library/db/`: Room database.
- `library/artwork/`: artwork handling and cache.
- `library/playlist/`: playlist store and covers.
- `library/playlist/imports/`: playlist import.
- `library/playlist/exports/`: playlist export and backup restore.
- `library/favorites/`: favorite songs.
- `playback/`: service, connection, queue, session and technical information.
- `playback/alac/`: ALAC integration.
- `playback/cast/` and `playback/cast/alac/`: Nezh's own Cast-related code. It is in the `main` source set, so it is part of the Release sources, unlike the Google Cast SDK.
- `ui/`: application screens.
- `ui/theme/`: visual theme.
- `update/`: updates from GitHub Releases, checked and downloaded only when asked.

The Debug-only Cast gateway and lab live in `castgateway/` and `castlab/`, under `app/src/debug/java/com/nezhlabs/nezh/`.

Consult the relevant specialized document before modifying a subsystem.

### Backup and Activity lifecycle

- `android:allowBackup="false"` is an established decision. Do not change it without approval.
- The manifest does not use `configChanges` to prevent Activity recreation.
- Rotation and other configuration changes recreate `MainActivity`; preserve state correctly instead of suppressing recreation.
- Do not add `configChanges` merely to avoid handling lifecycle changes.

## 5. Engineering principles

- Prefer simple, readable and maintainable Kotlin.
- Follow official Android and Kotlin conventions.
- Prefer immutable data where practical.
- Keep UI separate from business logic. Do not put database, file-scanning or playback logic in composables.
- Do not duplicate logic. Reuse existing components and mechanisms instead of creating parallel implementations.
- Handle errors explicitly; never swallow exceptions silently.
- Never block the main thread. Use coroutines for asynchronous work.
- Respect lifecycle and Android background execution limits.
- Request only the permissions a feature needs.
- Preserve user data and avoid destructive operations.
- Keep API 23 compatibility. Lint must not report `NewApi`. For example, use Kotlin's `compareBy`/`thenBy` instead of `Comparator.thenComparing`, which needs API 24.
- Apply KISS: make the smallest change that correctly solves the problem.
- Avoid speculative abstractions.

### Android platform guidelines

- Jetpack Compose is the UI toolkit.
- Storage access uses the Storage Access Framework (SAF).
- Never scan the entire device storage without product approval.
- Do not assume filesystem paths are accessible.
- Playback behavior must remain independent of screen lifecycle.
- UI changes must not cause unintended playback changes.
- Preserve Android media controls and Bluetooth integration.

## 6. Language and localization

- English is the default application language (`app/src/main/res/values/strings.xml`).
- Spanish is provided in `app/src/main/res/values-es/strings.xml`.
- Spanish resources cover every Spanish region.
- The language follows the system. There is no in-app language selector; adding one requires approval.
- Other system languages use English, according to the configured locale filters.

### User-visible strings

- Every user-visible string belongs in both English and Spanish resource files, with matching resource names and format arguments.
- `StringResourcesTest` enforces resource parity.
- Spanish plurals use `one`, `many` and `other`; English plurals use `one` and `other`.
- `app_name` is `translatable="false"`.
- Never hardcode user-visible text in Kotlin or Compose, including content descriptions.
- Non-UI code receives text through resources (for example, `StringLookup` in `playback/TechnicalInfo.kt`).
- Use format arguments and plurals instead of string concatenation.
- Instrumented tests locate text through resources with `uiText(R.string.…)`, never hardcoded literals. `LocalizationTest` checks language selection.

Not translated by design: license texts and notices, codec/container/unit names, technical error codes, user content and music metadata.

Code, comments, identifiers, logs and technical documentation are written in English.

---

## 7. Specialized documentation

This document describes project-wide architecture and engineering constraints. Consult the specialized documents for subsystem details:

- `PLAYBACK.md`: Media3, playback service, audio behavior, queue, shuffle and session persistence.
- `LIBRARY.md`: SAF, scanning, metadata, artwork, Room and format compatibility.
- `PLAYLISTS.md`: playlist data model, operations, covers, import and matching.
- `UI.md`: navigation, adaptive layouts, lists, search, Now Playing and lifecycle.
- `TESTING.md`: test commands, coverage, emulators, known limitations and device-specific rules.
- `THIRD_PARTY.md`: licensing, provenance, protected files and ALAC decoder.

`CLAUDE.md` remains the operational entry point for agents and contributors. This document does not replace its workflow, approval or Git rules.