# Nezh Cast — S8 (Release enablement): preconditions review

Date: 2026-12-21. No hardware, no code change, no Git operation. Read-only inspection of the Gradle cache, the merged Debug manifest and the Cast SDK's bytecode.

## What S8 is

S8 is defined in `stage6r-b1-design.md` §10 and `stage6-b1-design.md` §10.

**Scope:**
- the Cast SDK as a Release `implementation` dependency;
- the options provider and manifest entries in `main`;
- the gateway out of the Debug source set;
- an R8 check;
- the UI entry point.

**Acceptance:** Release build, `lintVitalRelease`.

**Mandatory preconditions** (none met today):
1. A license review of `play-services-cast-framework` (proprietary). **Q2.**
2. An inspection of its telemetry (`datatransport`) against Nezh's privacy principles. **Q2.**
3. S7 validation judged sufficient by the owner. HB-10 (D4) and HB-11 (D8) are still pending hardware.
4. The UI entry point decided. **Q7**, product scope.

"Not started without explicit approval." Its scope is a proprietary dependency in the distributed APK, which `CLAUDE.md` §4 requires to be reviewed, presented and approved before integration. **S8 cannot be implemented now.** The work possible without hardware is the review below, which feeds Q2.

## 1. Dependencies brought in

Today's Debug variant: `debugImplementation(libs.play.services.cast.framework)`, version 22.3.1. Resolved transitively from `debugRuntimeClasspath`:

| Artifact | Version | Declared license (POM) |
|---|---|---|
| `com.google.android.gms:play-services-cast-framework` | 22.3.1 | Android Software Development Kit License (proprietary), https://developer.android.com/studio/terms.html |
| `com.google.android.gms:play-services-cast` | 22.3.1 | Same |
| `com.google.android.gms:play-services-base` | 18.7.2 | Same |
| `com.google.android.gms:play-services-basement` | 18.9.0 | Same |
| `com.google.android.gms:play-services-tasks` | 18.3.2 | Same |
| `com.google.android.gms:play-services-flags` | 18.1.0 | Same |
| `com.google.android.datatransport:transport-api` | 3.0.0 | Apache 2.0 |
| `com.google.android.datatransport:transport-runtime` | 3.1.3 | Apache 2.0 |
| `com.google.android.datatransport:transport-backend-cct` | 3.1.3 | Apache 2.0 |
| `com.google.firebase:firebase-encoders` | 17.0.0 | Apache 2.0 |
| `com.google.firebase:firebase-encoders-json` | 18.0.0 | Apache 2.0 |
| `com.google.firebase:firebase-encoders-proto` | 16.0.0 | Apache 2.0 |

**Not done:**
- **The license text:** the proprietary terms were not read (only the POM's name and URL are in the cache). The review requires the actual terms at that URL, and any Google Play services terms they refer to. They must be read before a Release decision.
- **The Apache 2.0 obligations:** the artifacts' NOTICE files were not inspected. If they ship, their notices belong in `app/src/main/assets/licenses/` and in the in-app notice.

## 2. Telemetry found in the Cast SDK
- **It is used, not only declared.** `com.google.android.gms.internal.cast.zzj` (obfuscated) calls `datatransport` (`Transport.send`, `Event.ofData`, `Event.ofTelemetry`).
- **What it sends:**
  - its log source is `CAST_SENDER_SDK`;
  - its events are named `ClientCastAnalytics` / `client_cast_analytics_data`, logged as "analytics event: %s".
- **Server-side flags that steer it:**
  - `FLAG_CLIENT_ANALYTICS_ENABLED`;
  - `FLAG_CLIENT_SESSION_ANALYTICS_ENABLED`, `FLAG_CLIENT_SESSION_ANALYTICS_MODE`;
  - `FLAG_CLIENT_FEATURE_USAGE_ANALYTICS_ENABLED`;
  - `FLAG_FIRELOG_UPLOAD_MODE`;
  - `FLAG_ANALYTICS_LOGGING_BUCKET_SIZE`;
  - `FLAG_ANALYTICS_CONSENT_TIMEOUT_SECONDS`.
- **No public switch:** no public `CastOptions` setting to turn it off was found.
- **What it adds to the merged manifest:**
  - **from `transport-runtime`:** the service `TransportBackendDiscovery` (backend `CctBackendFactory`), the job service `JobInfoSchedulerService` (uploads scheduled with JobScheduler) and the receiver `AlarmManagerSchedulerBroadcastReceiver`;
  - **from `play-services-cast-framework`:** `MediaIntentReceiver`, `ReconnectionService` (declared although Nezh's options keep reconnection off), the options-provider metadata, and a `<queries>` entry for `com.google.android.gms.policy_cast_dynamite`;
  - **permissions** (merger report):
    - `INTERNET` is also declared by `transport-backend-cct`; the app already declares it for updates.
    - `ACCESS_NETWORK_STATE` is added by `play-services-cast-framework`; Media3 declares it too.
    - The `<queries>` entry is added by `play-services-cast-framework`.

**Conflict:** `CLAUDE.md` states "No advertisements, subscriptions, accounts, streaming, **analytics** or cloud services without explicit approval". The SDK's analytics needs an explicit owner decision.

**Already true today (disclosure):**
- **Debug builds include this SDK** (Nezh Cast and the lab), so the Debug app installed on the Moto during the S7 sessions contained it.
- **Whether it uploaded anything is unknown.** No network traffic was captured. The flags are server-controlled, and uploads go through Google Play services and JobScheduler.

## 3. Options for the owner (none implemented)
- **A. Accept** the SDK's analytics for Release, documented in the privacy notice. This contradicts "no analytics" unless explicitly approved.
- **B. Try to suppress the upload path:**
  - **How:** exclude `transport-backend-cct` from the dependency, or remove the `datatransport` components from the manifest (`tools:node="remove"`).
  - **Unproven effects:** events would be dropped, or the SDK could fail at runtime; Google's terms may also forbid modifying the SDK's behavior.
  - **Needs:** a separate investigation with network capture on an emulator, then on hardware.
- **C. Keep Cast Debug-only** (no S8). Release keeps no Cast, as today.
- **D. Defer S8** until the S7 hardware items (HB-10, HB-11) and Q7 are settled; decide on Q2 then.

## 4. What S8 would need on hardware
After Q2 and Q7 are decided:
- the Release build on the Moto with `cine` and `traidor`;
- the R8-minified Cast path (options provider kept, gateway reachable);
- the UI entry point;
- if option B were chosen, a network capture showing no upload.

## Owner decision (2026-12-21): Cast stays in Debug; S8 deferred

The owner chose option C, and with it option D's deferral.

| Item | Decision |
|---|---|
| **Q2, analytics** | **Not accepted for now.** The Cast SDK sends its own analytics to Google, and no public, documented option to turn them off was found. That conflicts with "no analytics without explicit approval" |
| **S8** | **Deferred. Not authorized for implementation** |
| **Release** | **The Cast SDK stays excluded.** Release keeps building without it (as today: `debugImplementation` only, no Cast SDK class in the Release APK) |
| **Debug** | **The current integration is kept, provisionally** (Nezh Cast and the lab, `app/src/debug`). Keeping it **does not mean its telemetry is accepted**: its presence and behavior in Debug stay under investigation |

**What is not known:**
- **The S7 sessions:** the Debug app on the Moto contained the SDK. That neither proves nor disproves that analytics were sent. No network traffic was captured, and the SDK's flags are server-controlled.

**What was not done:**
- **No attempt** was made to alter, intercept, block or suppress the SDK's internal mechanism.
- **Nothing was removed:** dependencies, backends, services, receivers and permissions are as they were.
- **No network capture** was made.

**Still unread:**
- **The proprietary terms:** the actual text of the Android SDK License and of any Google Play services terms it refers to.
- **The Apache 2.0 NOTICE files** of `datatransport` and the `firebase-encoders` artifacts.

### Pending decisions and work

| Id | What | Needs |
|---|---|---|
| **Q2** | Read the real license terms and the Apache NOTICE files. Find out whether Google provides an official, documented way to turn the Cast SDK's analytics off | Research; any change to Debug's integration or any network investigation needs its own authorization |
| **Q2 (Debug)** | Whether the Debug integration's telemetry is acceptable to keep, and how to establish what it sends | Owner decision; investigation approach to be authorized |
| **Q7** | The Cast entry point in the UI | Owner decision (product scope) |
| **HB-10, HB-11** | Physical validation of D4 and D8 | Hardware (`hardware-battery.md`) |
| **S8** | Release enablement | Re-opened only by an explicit owner decision after Q2 and Q7 |

## Status
- **S8:** deferred, not authorized (owner decision above).
- **Release:** without the Cast SDK.
- **Debug:** Cast kept provisionally; telemetry not accepted, under investigation.
- **D8, P1, CastLab, Release code:** untouched by this review and by this decision.
