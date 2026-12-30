# Nezh — Third-Party Code and Licensing

## 1. Purpose and mandatory policy

This document defines how Nezh evaluates, integrates, modifies, attributes, and distributes third-party dependencies and source code.

This is a mandatory project rule.

Before proposing or implementing any dependency, library, codec, third-party code, or externally sourced implementation that may introduce copyright, licensing, attribution, distribution, or commercial obligations:

1. Identify its origin and exact version or commit.
2. Inspect the actual license and relevant source-file notices.
3. Identify attribution, redistribution, source-disclosure, modification, and other obligations.
4. Explain the implications for Nezh, including APK distribution and the public repository.
5. Present the findings to the project owner.
6. Wait for explicit approval before integration.

Do not assume a library is safe because it is popular, open source, or used by other projects.

Downstream projects' integration practices do not establish permission for Nezh.

If licensing or provenance is unclear, stop and explain the uncertainty. Do not integrate the component until the owner has reviewed and approved it.

## 2. Existing third-party components

### Java Apple Lossless Decoder

Nezh includes a Java implementation of the Apple Lossless Audio Codec decoder as a fallback for devices without native ALAC decoding.

The upstream source is identified by commit:

```text
afd5bf30
```

Its provenance and modification history are documented in:

```text
third_party/java-alac-decoder/SOURCE.md
third_party/java-alac-decoder/NEZH-CHANGES.md
third_party/java-alac-decoder/nezh-changes.diff
```

The decoder is an established project component.

Do not replace, rewrite, or alter it without explicit owner approval.

Do not reintroduce FFmpeg without approval and a new licensing review.

### Other dependencies

The project has an established dependency catalog:

```text
gradle/libs.versions.toml
```

Before proposing a new dependency or changing an existing one, inspect the actual catalog and Gradle configuration.

Do not assume a dependency is absent because it is not listed in this document.

The project also maintains license notices for distributed AndroidX and Media3 libraries. Their inventory files are:

```text
app/src/main/assets/licenses/androidx-libraries.txt
app/src/main/assets/licenses/media3-libraries.txt
```

`ThirdPartyNoticesTest` checks their format.

## 3. Byte-for-byte protected files

`.gitattributes` marks the following paths with `-text`, preventing Git line-ending conversion:

```gitattributes
app/src/main/assets/licenses/**
app/src/main/java/com/beatofthedrum/alacdecoder/**
third_party/java-alac-decoder/**
```

These files must retain their exact contents where required.

Never:

- Reformat them.
- Normalize line endings.
- Re-encode them.
- Apply automatic cleanup.
- Change their `.gitattributes` entries.
- Remove or simplify copyright notices.
- Merge or rewrite upstream license texts.

### Group 1 — Upstream license texts

These files must remain verbatim:

| File | Relationship |
|---|---|
| `app/src/main/assets/licenses/Apache-2.0.txt` | Upstream Apache 2.0 license text |
| `app/src/main/assets/licenses/BSD-java-alac-decoder.txt` | Identical to `third_party/java-alac-decoder/license.txt` |
| `app/src/main/assets/licenses/Hammerton-ALAC-decoder.txt` | Identical to `third_party/java-alac-decoder/LICENSE-Hammerton.txt` |
| `app/src/main/assets/licenses/MIT-checker-qual.txt` | Upstream MIT license text |

`ThirdPartyNoticesTest` (`app/src/test/java/com/nezhlabs/nezh/ui/ThirdPartyNoticesTest.kt`) verifies their SHA-256 hashes.

Changes to this group require explicit owner approval and must update the provenance documentation.

### Group 2 — Upstream decoder source

The following files originate from the Java Apple Lossless Decoder at upstream commit `afd5bf30`:

| File | Status |
|---|---|
| `AlacFile.java` | Unmodified upstream source |
| `LeadingZeros.java` | Unmodified upstream source |
| `Defines.java` | Unmodified upstream source |
| `AlacDecodeUtils.java` | Third-party source modified by Nezh; changes documented |
| `license.txt` | Unmodified upstream license |
| `README` | Unmodified upstream file |

Their upstream Git blob IDs are recorded in:

```text
third_party/java-alac-decoder/SOURCE.md
```

There is no automated test for these source blob IDs.

To verify an unmodified file:

```bash
git hash-object <file>
```

The result must match the corresponding upstream blob ID recorded in `SOURCE.md`.

`AlacDecodeUtils.java` is modified by Nezh. Its changes must remain documented in `NEZH-CHANGES.md` and `nezh-changes.diff`.

Changes to this group require explicit owner approval and updates to the provenance documentation.

### Group 3 — Nezh-authored files and documentation

The following files belong to Nezh:

| File | Purpose |
|---|---|
| `AlacPacketDecoder.java` | Nezh-authored adapter in the third-party package |
| `SOURCE.md` | Upstream source provenance and blob IDs |
| `NEZH-CHANGES.md` | Description of Nezh modifications |
| `nezh-changes.diff` | Documented upstream-to-Nezh changes |
| `androidx-libraries.txt` | Distributed AndroidX library notices |
| `media3-libraries.txt` | Distributed Media3 library notices |

Group 3 changes are allowed only within an approved task and must accurately reflect what the APK ships.

## 4. License and provenance verification

For every proposed third-party component, the review must establish:

### Origin

- Original project or author.
- Official source repository or distribution.
- Exact version, release, or commit.
- Whether the source has already been modified.

### License

- Actual license text.
- Relevant notices in individual source files.
- Attribution requirements.
- Redistribution conditions.
- Source-disclosure obligations, if any.
- Requirements for modified versions.
- Other obligations that could affect distribution.

### Nezh distribution impact

Evaluate both:

1. The public source repository.
2. The distributed APK and its included assets.

A component being usable in a development environment does not automatically establish that it can be included in Nezh's distributed application.

### Approval

Present the findings and wait for explicit approval.

Do not treat silence, previous use by another project, or an apparently permissive license as approval.

## 5. Cast SDK licensing status

Google Cast integration has an unresolved licensing and telemetry review.

The SDK includes Google analytics, and there is no publicly documented way to disable it in the integration under evaluation.

The project decision is:

- Cast remains Debug-only for now.
- Release must not include the Cast SDK.
- Release must not include MediaRouter or Cast gateway resources.
- Do not promote the current integration to Release until the owner explicitly approves the licensing and telemetry implications.

This restriction is independent of whether the Debug implementation works correctly.

Do not change the Release exclusion as part of unrelated playback or UI work.

## 6. Change constraints

Before changing third-party code or dependency configuration:

1. Identify the exact component and its provenance.
2. Inspect the license and source notices.
3. Determine the implications for the repository and APK.
4. Explain the proposed change and alternatives.
5. Wait for explicit owner approval when required.
6. Preserve existing attribution and license files.
7. Update provenance documentation when an approved modification requires it.
8. Verify that distributed notices accurately match the APK.

Never:

- Reintroduce FFmpeg without a new review and approval.
- Replace or rewrite the established ALAC decoder without approval.
- Modify protected upstream files as incidental cleanup.
- Remove license files because they appear redundant.
- Assume that an open-source dependency has no redistribution obligations.
- Claim licensing compatibility without reviewing the actual license and relevant notices.

When uncertain, stop and report the uncertainty instead of proceeding.