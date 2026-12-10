package com.nezhlabs.nezh.update

import java.security.MessageDigest

// The rules of Nezh's updates, without Android or network: which release is an update, when the
// automatic check is due, and which downloaded APK may be offered for installation.

/**
 * SHA-256 of the certificate that signs every Nezh release (the same value the release workflow
 * pins in .github/scripts/release-checks.sh). The trust anchor: a downloaded APK signed with any
 * other certificate is never offered, whatever its checksum.
 */
const val RELEASE_CERTIFICATE_SHA256 = "091f57dd6cacf087c4a0e1ca9954c8404611c5c3e0fa91a1c446716552107014"

/** Nezh's application ID: the only package an update may be. */
const val UPDATE_PACKAGE = "com.nezhlabs.nezh"

/** Minimum time between two automatic checks (after a successful one). */
const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

/** Largest APK accepted (the release APK is a few MB). */
const val MAX_APK_BYTES = 200L * 1024 * 1024

/** Largest checksum file accepted (one line: 64 hex digits, two characters and the APK's name). */
const val MAX_CHECKSUM_BYTES = 1024L

/** A stable Semantic Version, MAJOR.MINOR.PATCH, as Nezh's versionName and release tags use it. */
data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {

    override fun compareTo(other: Version): Int = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        private val STABLE = Regex("""(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")

        /** "1.2.3", nothing else (no prerelease or build suffix, no leading zeros). */
        fun parse(text: String): Version? = STABLE.matchEntire(text)?.destructured?.let { (a, b, c) ->
            Version(a.toInt(), b.toInt(), c.toInt())
        }

        /** A release tag "v1.2.3". */
        fun ofTag(tag: String): Version? = if (tag.startsWith("v")) parse(tag.substring(1)) else null
    }
}

/** A downloadable file of a GitHub Release. */
data class GithubAsset(val name: String, val url: String, val size: Long)

/** A release as the GitHub API describes it, not yet checked. */
data class GithubRelease(
    val tagName: String?,
    val draft: Boolean,
    val prerelease: Boolean,
    val publishedAt: String?,
    val body: String?,
    val assets: List<GithubAsset>,
)

/** A newer stable release with the assets the release workflow publishes for it. */
data class AvailableUpdate(
    val version: Version,
    val tag: String,
    /** ISO 8601 (UTC), as GitHub gives it. */
    val publishedAt: String,
    /** The release's complete description (Markdown), shown as its notes. */
    val notes: String,
    val apk: GithubAsset,
    val checksum: GithubAsset,
)

/** What went wrong, for the user. */
enum class UpdateProblem {
    OFFLINE,
    TIMEOUT,
    RATE_LIMITED,
    SERVER_ERROR,
    NETWORK_ERROR,
    INVALID_RELEASE,
    MISSING_ASSETS,
    DOWNLOAD_FAILED,
    CHECKSUM_MISMATCH,
    WRONG_PACKAGE,
    WRONG_VERSION,
    WRONG_CERTIFICATE,
    INVALID_APK,
    STORAGE,
    INSTALLED_VERSION_UNKNOWN,
    /** Android does not (yet) let Nezh ask to install apps: the user allows it in the settings. */
    INSTALL_NOT_ALLOWED,
    INSTALLER_UNAVAILABLE,
    /** Android's installer refused it (a policy or a restriction of the device). */
    INSTALL_BLOCKED,
    /** It conflicts with the installed app (another signature, a lower version...). */
    INSTALL_CONFLICT,
    INSTALL_INCOMPATIBLE,
    INSTALL_FAILED,
}

sealed interface ReleaseCheck {
    data object UpToDate : ReleaseCheck
    data class Newer(val update: AvailableUpdate) : ReleaseCheck
    data class Invalid(val problem: UpdateProblem) : ReleaseCheck
}

/**
 * Whether [release] (GitHub's latest published release) is an update for the [installed] version.
 * Only a stable release newer than it is, with exactly one `nezh-X.Y.Z.apk` and one
 * `nezh-X.Y.Z.apk.sha256` (the names release.yml gives them) downloadable over HTTPS from GitHub.
 */
fun evaluateRelease(release: GithubRelease, installed: Version): ReleaseCheck {
    if (release.draft || release.prerelease) return ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
    val tag = release.tagName ?: return ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
    val version = Version.ofTag(tag) ?: return ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
    if (version <= installed) return ReleaseCheck.UpToDate
    return describeUpdate(release, tag, version)
}

/** [release], of [version] (its [tag]), as an update: its date, notes and the two assets it must have. */
internal fun describeUpdate(release: GithubRelease, tag: String, version: Version): ReleaseCheck {
    val publishedAt = release.publishedAt ?: return ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
    val apkName = "nezh-$version.apk"
    val apks = release.assets.filter { it.name == apkName }
    val sums = release.assets.filter { it.name == "$apkName.sha256" }
    if (apks.isEmpty() || sums.isEmpty()) {
        // Assets of another version mean the release itself is inconsistent.
        val otherVersion = release.assets.any { it.name != apkName && it.name.startsWith("nezh-") && it.name.endsWith(".apk") }
        return ReleaseCheck.Invalid(if (otherVersion) UpdateProblem.INVALID_RELEASE else UpdateProblem.MISSING_ASSETS)
    }
    val apk = apks.singleOrNull() ?: return ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
    val checksum = sums.singleOrNull() ?: return ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
    if (!apk.isFromGithub() || apk.size !in 1..MAX_APK_BYTES) return ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
    if (!checksum.isFromGithub() || checksum.size !in 1..MAX_CHECKSUM_BYTES) return ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
    return ReleaseCheck.Newer(AvailableUpdate(version, tag, publishedAt, release.body.orEmpty(), apk, checksum))
}

private fun GithubAsset.isFromGithub(): Boolean = url.startsWith("https://github.com/")

/**
 * Whether the automatic check (at app opening) should ask GitHub: never checked successfully, the
 * last success at least [CHECK_INTERVAL_MS] ago, or recorded in the future (a clock set back).
 */
fun isCheckDue(now: Long, lastSuccess: Long?): Boolean =
    lastSuccess == null || now < lastSuccess || now - lastSuccess >= CHECK_INTERVAL_MS

private val CHECKSUM_LINE = Regex("""([0-9a-fA-F]{64}) [ *](.+)""")

/**
 * The SHA-256 (lowercase hex) that the checksum file (`sha256sum` output: one line, "HASH  NAME")
 * gives for [apkName]; null if the file is anything else.
 */
fun parseChecksum(text: String, apkName: String): String? {
    val lines = text.lines().map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
    val match = CHECKSUM_LINE.matchEntire(lines.singleOrNull() ?: return null) ?: return null
    val (hash, name) = match.destructured
    return if (name == apkName) hash.lowercase() else null
}

/** What Android reads from a downloaded APK. */
data class ApkFacts(
    val packageName: String,
    val versionCode: Long,
    val versionName: String?,
    /** SHA-256 (lowercase hex) of each certificate that signs it. */
    val signerSha256: List<String>,
)

/**
 * Why a downloaded APK must not be installed as the update to [expected], or null if it may:
 * it must be Nezh, signed only by the release certificate, of exactly that version, and with a
 * versionCode above the installed one (Android refuses anything else as an update).
 */
fun checkApk(facts: ApkFacts, expected: Version, installedVersionCode: Long): UpdateProblem? = when {
    facts.packageName != UPDATE_PACKAGE -> UpdateProblem.WRONG_PACKAGE
    facts.signerSha256 != listOf(RELEASE_CERTIFICATE_SHA256) -> UpdateProblem.WRONG_CERTIFICATE
    facts.versionName?.let(Version::parse) != expected -> UpdateProblem.WRONG_VERSION
    facts.versionCode <= installedVersionCode -> UpdateProblem.WRONG_VERSION
    else -> null
}

fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
