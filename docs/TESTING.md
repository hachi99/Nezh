# Nezh — Testing

## 1. Testing principles

Testing must verify behavior without hiding regressions or introducing unnecessary work.

- Prefer focused tests relevant to the change.
- Run the smallest useful test set first.
- Run full suites only when there is a concrete reason.
- Do not modify tests merely to make them pass.
- Never disable tests, reduce coverage, or add arbitrary delays or retries to hide intermittent failures.
- Distinguish application failures from emulator, host, framework, and test-infrastructure failures.
- Do not claim device behavior without testing on that device.
- Do not ask the owner to perform checks that automated tests or ADB can perform. Ask only for listening, visual inspection, or physical interaction.
- Preserve diagnostic evidence when investigating intermittent failures.

After implementing a change, run the most relevant unit tests, instrumented tests, lint when appropriate, and the required builds. Verify API compatibility and inspect the final diff.

Do not overstate test coverage.

## 2. Gradle commands

Run commands from the project root.

### JVM unit tests

```bash
./gradlew :app:testDebugUnitTest
```

### Debug builds

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

### Release build

```bash
./gradlew :app:assembleRelease
```

Run Release when changes could affect R8 or release-specific configuration.

### Lint

```bash
./gradlew :app:lintVitalRelease
./gradlew :app:lintDebug
```

Current known lint state:

- `:app:lintVitalRelease` passes.
- `:app:lintDebug` currently fails on 12 pre-existing `UnsafeOptInUsageError` reports in `PlaybackService.kt`, related to Media3 unstable APIs.
- Other known warnings concern dependency versions, unused template colors, and `AppBundleLocaleChanges` from the bilingual playlist import report.

New code must introduce no additional lint warnings and must never introduce `NewApi` compatibility errors.

Do not treat the existing lint failures as permission to add more.

## 3. Instrumented tests

### Installation

Install both the application and test APKs:

```bash
adb -s <serial> install -r -g <app-apk>
adb -s <serial> install -r -g <androidTest-apk>
```

Use an explicit device serial.

### Running tests

The instrumented runner is:

```text
com.nezhlabs.nezh.test/androidx.test.runner.AndroidJUnitRunner
```

Example:

```bash
adb -s <serial> shell am instrument -w -r \
  -e listener com.nezhlabs.nezh.playback.PlaybackSessionIsolation \
  -e class <Class[#method],…> \
  com.nezhlabs.nezh.test/androidx.test.runner.AndroidJUnitRunner
```

The `listener` is also configured in `build.gradle.kts` for Gradle-driven instrumented test runs.

### Playback session isolation

`PlaybackSessionIsolation`:

- Stops `PlaybackService`.
- Deletes the saved playback session before each test.

Every instrumented test must therefore start without a previously saved playback session.

Do not run these tests against the owner's active device without explicit authorization. The listener can interrupt playback and delete saved session data.

For the owner's Moto G7 Plus, the clean-session requirement does not authorize automatic execution of `PlaybackSessionIsolation`.
If an instrumented test is authorized without this listener, the existing playback session remains untouched. The agent must warn the owner that the test may not have a clean initial playback session and that its results may be affected.
If a clean session is essential for the test, request separate explicit authorization for `PlaybackSessionIsolation` before proceeding. See Section 8.

## 4. Emulator matrix

Use the emulator appropriate to the test package and API coverage.

| Emulator | API | Primary use |
|---|---:|---|
| `Nezh_API_23` | 23 | Minimum SDK compatibility |
| `Nezh_API_29` | 29 | Compose UI tests (`ui` package) |
| `Medium_Phone_API_37.0` | 37 | Playback tests (`playback` package) |

### Emulator-specific constraints

- Compose rule tests cannot run reliably on API 37 because Espresso 3.5.1 fails with `InputManager.getInstance`.
- Use `ActivityScenario` for API 37 tests requiring an Activity, as done by `NezhDynamicColorTest`, `WindowThemeTest`, and `ProvisionalStateLifecycleTest`.
- API 23 and API 29 emulators use `hw.keyboard=no`, allowing tests to exercise the actual software keyboard (`SearchKeyboardNowPlayingTest`, `DialogKeyboardTest`).

### Execution order and host load

- Run only one emulator at a time.
- Close an emulator before starting another.
- Do not run Gradle while instrumented tests are running.
- Host load has caused intermittent failures when builds and instrumented tests overlap.
- Run targeted tests first. Run complete suites only when justified.

## 5. UI and lifecycle test techniques

### Landscape

Landscape behavior is tested through actual device rotation using `UiAutomation.setRotation`, for example:

- `NowPlayingLandscapeTest`
- `MainNavigationLandscapeTest`

Sized boxes (`requiredSize`) are also used to test responsive layouts independently of physical orientation.

### Recreation and state restoration

Use the appropriate mechanism for the test:

- `ActivityScenario.recreate()` followed by setting content again.
- `StateRestorationTester`.

Examples:

- `RecreationStateUiTest`
- `PlaylistImportUiTest`

### Device-independent UI tests

Tests that launch `MainActivity` must not depend on the device's previous configuration.

- Find user-visible text through resources, not hardcoded strings.
- `MainNavigationPlayerTest` explicitly sets default sections and restores the device's original configuration.

### Compose clock and gestures

Compose UI tests use `compose.mainClock` for long-press and snackbar timeouts.

Advance that clock explicitly. `SystemClock.sleep` does not advance it.

For long-press drag gestures, send raw `MotionEvent`s, as done in `QueueTabReorderTest`.

### Performance comparisons

Emulator performance varies substantially between sessions.

When comparing implementations:

- Run both implementations in the same emulator session.
- Alternate the execution order.
- Do not compare results from unrelated sessions as if they were controlled measurements.

## 6. Known API-specific limitations

These limitations must be considered when interpreting test results.

### API 23

- `captureToImage` requires `PixelCopy` (API 26). Pixel-based checks fail with `NoClassDefFoundError` in:
  - `SegmentedSeekBarUiTest`
  - `NowPlayingControlsColorTest`
  - `NowPlayingGesturesUiTest.theDirectionIsShownOverTheCoverOnlyWhileHolding`
- `PlaylistCoverUiTest` and `ScanRibbonUiTest` skip their pixel checks on API 23.
- `SearchKeyboardNowPlayingTest` fails because the keyboard does not hide when Now Playing opens. This test is documented for API 29 only.
- A long `listOf()` in a test can behave as a null array, producing an NPE. Known examples:
  - `QueueDragUiTest`
  - `NezhDatabaseMigrationTest`

  The migration test constructs lists using `add()` for this reason. The underlying cause has not been proven.
- Immediately after its first boot, the API 23 framework once restarted and lost installed applications.
- An `AlertDialog` containing a text field requires two Back presses. The import preview works around this; `NameDialog` does not.

### API 29

- The emulator once had a 16 MB app heap. This was corrected with:

```bash
adb -s <serial> root
adb -s <serial> shell stop
adb -s <serial> shell start
```

- Host GPU errors were corrected by launching with:

```text
-gpu swiftshader_indirect
```

These are observed environment issues, not established application defects.

## 7. Known intermittent tests

The following tests have failed intermittently, but each passed when repeated in isolation. Their causes have not been proven.

| Test | Observed circumstances |
|---|---|
| `QueueDragUiTest` | First run after cold boot or full-package runs |
| `UnicodePlaybackTest` | Full playback-package runs |
| `FormatCompatibilityTest.formatMatrix` | Coincided with a host Gradle build |
| `loadingAQueueOfThousandsOfTracksDoesNotBlockTheMainThread` | Intermittent |
| `ArtworkImageTest.trackWithoutCoverShowsThePlaceholder` | API 29, full `ui` + `library` runs |
| `PlaylistImportUiTest` | Once reported `Detected multithreaded access to SnapshotStateObserver` on API 29; 0 of 15 reruns failed, likely Compose/test infrastructure |
| `PlaylistPlaybackTest.aPlaylistQueueIsRestoredAfterTheProcessDies` | Once reported that the service stopped during a long API 23 run; passed 9/9 twice in isolation |

When one of these tests fails:

1. Preserve the exact failure output.
2. Record the API level, emulator, and execution context.
3. Check whether a Gradle build was running concurrently.
4. Rerun the specific test in isolation.
5. Compare isolated and package-level results.
6. Do not add retries or delays to conceal the failure.
7. Report whether the cause is confirmed, suspected, or unknown.

A successful isolated rerun does not prove that the original failure was harmless.

## 8. Owner's physical device: Moto G7 Plus

**Explicit authorization required**

The owner's Moto G7 Plus runs Android 15.

It is a protected validation device. Do not treat it as an ordinary test target.

- Device access is limited to Nezh-related work.
- There is no standing authorization: ask the owner for explicit authorization before every device access or operation.
- Each authorization applies only to the specific operation and task described.

### A. Absolutely prohibited

No authorization, general or task-specific, permits these operations:

- Never use Gradle `connectedDebugAndroidTest` while the Moto is connected. It uninstalls the application and wipes the owner's data.
- Never run tests that reproduce audio on it, even when other instrumented tests have been authorized.
- Never restart the ADB server while it is connected.

### B. Requires explicit, task-specific authorization

Do not perform these operations unless the owner has explicitly authorized them for the current task:

- Starting or manipulating playback, including through ADB. Explicit authorization is required before each operation.
- Installing or updating Nezh.
- Running any instrumented test with `am instrument`, even if it only affects the Debug installation. This force-stops Nezh and can interrupt the owner's playback.
- Running the `PlaybackSessionIsolation` listener. This clears the owner's saved playback session.
- Reading logs, folders or device data. Folder access is limited to the folders explicitly named in the authorization.
- Changing device settings or data.

For `am instrument`:

- General authorization to perform testing does not authorize it on the Moto.
- Before asking for approval, explain which instrumented test will run and what it is expected to do.
- The owner must explicitly authorize the specific instrumented test operation on this device. Without that authorization, do not execute it.

For `PlaybackSessionIsolation`:

- Authorization to run `am instrument` does not authorize this listener. If the planned test includes it, obtain separate, explicit owner authorization covering this listener before starting the instrumented operation that uses it.
- The request must clearly explain that it will clear the saved playback session.
- Never silently include it as part of test setup or cleanup.

Authorization for `am instrument` or `PlaybackSessionIsolation` never extends to `connectedDebugAndroidTest` or any other operation in category A.

### Emulator isolation

When the Moto is connected, pin emulator commands explicitly. Set `ANDROID_SERIAL` on the same line as the command:

```bash
ANDROID_SERIAL=emulator-5554 ./gradlew ...
```

Or export it before the commands, in the same shell session:

```bash
export ANDROID_SERIAL=emulator-5554
./gradlew ...
```

An assignment on its own line without `export` does not reach ADB or Gradle.

For direct ADB commands, use:

```bash
adb -s emulator-5554 ...
```

Pinning the emulator does not lift the `connectedDebugAndroidTest` prohibition while the Moto is connected.

Physical validation must be explicitly authorized for each task and must respect the exact scope of that authorization.

## 9. Fixtures and diagnostic tools

### Audio fixtures

Instrumented audio fixtures are stored in:

```text
app/src/androidTest/assets/
```

They are generated by Python scripts in:

```text
tools/fixtures/
```

The scripts use the Python standard library and produce deterministic fixtures.

Rules:

- Regenerate fixtures through their scripts.
- Never edit generated fixtures by hand.
- Some fixtures are encoded on the device or outside the project, as documented in `tools/README.md`.
- Do not replace those fixtures without approval.

### Tools documentation

`tools/README.md` documents:

- Format compatibility matrix.
- Scan benchmarks.
- Relevant Logcat tags.

The library benchmark generator is:

```text
tools/library-bench/generate_library.sh
```

It creates files on the device and must only be used with emulators.

## 10. Reporting test results

Every implementation or investigation report must distinguish:

- Tests that passed.
- Tests that failed.
- Tests not run.
- Build and lint results.
- Emulator/API and execution environment.
- Physical device validation actually performed.
- Known limitations that affect interpretation.
- Unverified behavior and remaining risks.

Include exact test names and relevant failure output when applicable.

Do not report a test as passing merely because a build succeeded. Do not report physical behavior as verified based on emulator results.