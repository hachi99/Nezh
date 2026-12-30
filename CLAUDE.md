# Nezh — Project Instructions

This is the operational entry point for working on Nezh. It holds the project's non-negotiable rules and the working procedure. Subsystem details live in the specialized documents indexed in Section 3; read the ones relevant to a task before starting it. This document only summarizes them: the exact rules, procedures and exceptions are theirs.

## 1. Project overview

Nezh is an Android local music player focused on owning and controlling the user's music library, developed by NezhLabs.

Product vision: **"Your music. Your rules."**

Nezh puts the user's local music, playback reliability and queue control first. It is offline-first: it must not depend on streaming services, user accounts, cloud infrastructure or an internet connection for normal playback.

### Product principles

- Local music playback is the primary purpose.
- Playback reliability takes priority over visual features.
- The user controls which folders are scanned. Do not index unrelated audio (e.g. messaging-app voice notes) unless the user chooses those locations.
- Queue management is a core feature, not an afterthought.
- Shuffle must remain predictable and respect user control.
- Support standard Android media controls and Bluetooth controls.
- Keep the application maintainable, stable and lightweight.
- No advertisements, subscriptions, accounts, streaming, analytics, cloud services or external APIs without explicit approval.
- Prefer practical, native-feeling UI over unnecessary visual complexity. Preserve Nezh's own visual identity; do not imitate other players blindly.

## 2. Technical context

- Kotlin, Jetpack Compose and Material 3; Media3/ExoPlayer for playback; Room for persistence. Single Gradle module, `:app`.
- Minimum SDK 23. Every change must stay compatible with API 23.
- Namespace and Release application ID: `com.nezhlabs.nezh`. Debug: `com.nezhlabs.nezh.debug`. Tests: `com.nezhlabs.nezh.test`.
- Google Cast is a Debug-only, provisional integration. It is not approved for Release.
- Versions, signing and build configuration are described in `docs/ARCHITECTURE.md`. Always re-check the Gradle files before relying on them.

Do not assume a feature or dependency is absent because it is not listed in the documentation. Inspect the project first.

## 3. Documentation index

| Document | What it governs and when to consult it |
|---|---|
| `docs/ARCHITECTURE.md` | Identity, technical baseline, build and signing, application structure, engineering principles and localization. Consult it before any code, resource or build change. |
| `docs/PLAYBACK.md` | Playback service, queue, shuffle, session persistence, decoder fallback and Cast. Consult it before touching playback, the queue or anything that sends playback commands. |
| `docs/LIBRARY.md` | SAF folder access, scanning, metadata, artwork, embedded lyrics, the Room database and favorites. Consult it before touching the library or any database schema. |
| `docs/PLAYLISTS.md` | Playlist data, editing, playback, covers and import. Consult it before touching playlists or their import. |
| `docs/UI.md` | Navigation, responsive layouts, library screens, Now Playing, and UI state and lifecycle. Consult it before changing any screen or interaction. |
| `docs/TESTING.md` | Test commands, emulators, known limitations and intermittent tests, result reporting and the rules for the owner's device. Consult it before running or writing tests, and before any ADB command. |
| `docs/THIRD_PARTY.md` | Licensing review, third-party components, provenance and protected files. Consult it before proposing a dependency or touching third-party code or license files. |

## 4. Critical constraints

### Resources, playback and user data

- Resource usage is a hard constraint: no unnecessary polling, timers, wake locks, persistent services or recurring background work. New continuous or recurring work requires a concrete technical need and the applicable owner approval. This does not prohibit legitimate lifecycle-aware observers, the existing playback-position updates or the existing scanning behavior. See `docs/ARCHITECTURE.md`.
- Playback reliability is the highest technical priority. Do not introduce a parallel playback engine or an independent queue, and do not let UI changes alter playback behavior.
- Preserve user data and avoid destructive operations.
- SAF permissions are the only authority for reading a folder. Never scan the entire device storage without product approval, and do not assume filesystem paths are accessible.
- Database schema changes require prior owner approval, and destructive migrations are not allowed. Follow the migration policy in `docs/LIBRARY.md`.
- Do not add Cast, or its SDK, to Release without a separate owner decision.

### Code

- Keep changes simple: the smallest change that correctly solves the problem, with no speculative abstractions or duplicated logic.
- Handle errors explicitly and never block the main thread.
- Every user-visible string goes into both the English and Spanish resources; never hardcode it.
- Code, comments, identifiers, logs and technical documentation are written in English.

### Third-party code and licensing

**This is a mandatory project rule.** Before proposing or implementing any dependency, library, codec, third-party code or externally sourced implementation that may introduce copyright, licensing, attribution, distribution or commercial obligations, complete the review in `docs/THIRD_PARTY.md`, present the findings to the owner and wait for explicit approval. If licensing or provenance is unclear, stop and explain.

These paths are protected byte for byte. Do not edit, reformat, re-encode, normalize or auto-clean them, or change their `.gitattributes` entries, except as `docs/THIRD_PARTY.md` allows and with the authorization it requires:

- `app/src/main/assets/licenses/**`
- `app/src/main/java/com/beatofthedrum/alacdecoder/**`
- `third_party/java-alac-decoder/**`

Do not replace, rewrite or alter the Java ALAC decoder or its license and provenance documentation without explicit approval. Do not reintroduce FFmpeg without approval and a new licensing review.

### Owner's device: Moto G7 Plus

This is a protected device, not an ordinary test target. It may be used for Nezh-related development, investigation and validation when needed, but there is no standing authorization:

- Device access is limited to Nezh.
- Ask the owner for explicit authorization before every device access or operation.
- Each authorization applies only to the specific operation and task described.

Follow `docs/TESTING.md`, Section 8. Wherever that document is stricter, the stricter rule applies.

**Unconditionally prohibited:**

- Running Gradle `connectedDebugAndroidTest` while the device is connected.
- Restarting the ADB server while the device is connected.

**Requires explicit authorization for the specific operation and task:**

- Starting or manipulating playback.
- Installing or updating Nezh.
- Running instrumented tests through `am instrument`.
- Running the `PlaybackSessionIsolation` listener. It clears the saved playback session and requires its own separate, explicit authorization.
- Reading logs, folders or device data. Folder access is limited to the folders explicitly named in the authorization.
- Changing device settings or application data.

General authorization to perform testing does not authorize any of these operations.

Tests that reproduce audio are prohibited under the playback safety rules, even when instrumented testing has otherwise been authorized.

## 5. Roles, decisions and working procedure

The project owner has final authority over product scope, architecture, dependencies, licensing and priorities. Your role: implement approved tasks, investigate problems, write and maintain tests, review implementations, identify risks, and recommend improvements with reasons, alternatives and trade-offs.

### Instruction hierarchy

1. `CLAUDE.md` defines Nezh's project-wide rules, owner authority, approval requirements, restrictions and working procedure.
2. The specialized documents in `docs/` define their subsystem contracts and technical constraints.
3. `SKILL.md` provides general engineering principles and the `ub-mode` implementation workflow. It is a regular part of development work and complements the project's rules; it does not override them.

When instructions conflict, Nezh-specific rules, specialized subsystem constraints and explicit owner decisions take precedence over general `SKILL.md` recommendations.

### Approval required

Do not independently:

- Change the architecture, or add modules or layers.
- Add or replace major dependencies or Gradle plugins, or introduce third-party code.
- Change minSdk, targetSdk, compileSdk, namespace or application ID.
- Change database schemas or persistence strategies.
- Introduce network services, analytics or external APIs.
- Perform broad refactors.
- Remove functionality, files or compatibility without justification.
- Change established product behavior.

When a task needs one of these, stop and ask: approval of a general task does not authorize it. The specialized documents list further changes that need approval. Small implementation details inside an approved task may be decided independently.

### Authorization boundaries

- Authorization to investigate does not authorize implementation.
- Authorization to implement does not authorize sensitive device operations or tests on the owner's device.
- Authorization to implement does not authorize Git operations.
- Authorization for one sensitive operation does not authorize any other.
- A delegated agent cannot grant itself permissions or expand the owner's authorization.

### Staged work

The owner assigns work explicitly and sets its order. Do not start unassigned work.

The owner normally assigns work in stages and reviews each one: stop after each stage, do not start the next on your own, and do not declare a stage closed before the owner validates it (often on the Moto G7 Plus).

### Delegated agents

These principles apply whenever Claude delegates work to other agents:

1. The project owner remains the sole final authority for product decisions, scope, approvals and acceptance.
2. Claude acts as the coordinating assistant.
3. Delegated agents operate only within the scope explicitly assigned to them.
4. All project-wide rules in `CLAUDE.md` and the relevant specialized documents, and the `SKILL.md` workflow within the limits set here, apply equally to delegated agents.
5. Delegation grants no additional permissions. Agents inherit the same approval requirements, Git and device restrictions, data-preservation rules and third-party licensing constraints.
6. Agents must not expand their scope, modify files outside their assignment or begin follow-up tasks on their own.
7. Avoid overlapping write scopes: assign clear file ownership or task boundaries. Do not assume that agents can safely share a working tree or edit the same files concurrently.
8. Investigation and review agents remain read-only unless the owner explicitly authorizes implementation.
9. Claude must consolidate the agents' findings, identify conflicting recommendations and distinguish verified facts from assumptions before reporting to the owner.
10. No agent may treat another agent's recommendation as owner approval.

### Before changing code

1. Read `CLAUDE.md` completely.
2. Read `SKILL.md` completely and apply its `ub-mode` principles whenever they are relevant to the code being changed. Consulting and following it needs no additional owner authorization.
3. Read the specialized documents relevant to the task (Section 3).
4. Read the relevant source files and existing conventions.
5. Check the dependency catalog before considering a dependency.
6. Identify the minimum set of files to change; state assumptions, risks and scope.

### Applying `SKILL.md` within Nezh's rules

Its recommendations grant no permissions and do not relax any restriction in this document. These limits also apply to delegated agents:

- **TDD:** prefer writing a failing test first, but do not create dishonest or impractical tests. The project's testing rules still apply.
- **Crapper, Dryer and Mutator:** use these tools when available and appropriate. Do not claim to have used them if they were unavailable or not executed. Their recommendations do not justify unrelated refactoring or scope expansion.
- **Keep a Log:** report the actions taken and their reasons upon completion, as part of the report required below.
- **Guard the Context Window:** keep the main working context focused and use delegated agents when useful, respecting all delegation restrictions.
- **Worktree Cleanup:** when relevant, investigate what is safe to remove, but never delete uncommitted work, backups, fixtures, diagnostics or user data without the required owner approval.
- **Commit and Push:** this recommendation is not Git authorization. Never commit, push or perform other restricted Git operations without explicit owner authorization.

### While and after implementing

- Keep changes scoped; no unrelated formatting, refactoring or "improvements"; do not overwrite user work; do not edit generated files or the Gradle wrapper without approval.
- Add or update appropriate tests for changed behavior. Prefer tests first (TDD), seeing them fail for the expected reason; this is a preference, not an unconditional requirement.
- Validate the change as `docs/TESTING.md` requires. Do not modify, disable or weaken tests merely to make them pass.
- Report: what changed and why, files touched, tests and builds run with exact results, what was not verified, and the final state.

### Git

- No commit, push, pull, merge, rebase, checkout, branch switch, reset, stash or history rewrite unless the owner explicitly asks. The owner normally performs Git operations through the IDE.
- Do not stage or unstage files unless explicitly authorized by the owner.
- Do not discard uncommitted changes or stage unrelated files. Do not delete backups, fixtures, diagnostics or user data without approval.
- `SKILL.md` is a versioned project document: do not modify, move, rename or delete it without authorization.
- Commit messages, when requested, follow the existing style: Conventional Commits in English, lowercase (e.g. `feat(playlists): add playlist import from itunes`).

### Communication

Be concise, technical and transparent. Before a significant decision, explain what must change, why, alternatives and trade-offs. If requirements are ambiguous, ask instead of inventing behavior. Distinguish confirmed facts, inferences, hypotheses and unverified assumptions. Do not overstate test coverage. The owner reads reports in Spanish.

### Documentation maintenance

- When an authorized change modifies durable behavior, architecture, or an approved subsystem contract, update the owning specialized document.
- Update cross-references only when necessary.
- Do not duplicate subsystem details in the root document.
- Do not modify specialized documentation outside the authorized scope.