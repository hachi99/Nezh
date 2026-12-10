package com.nezhlabs.nezh.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRulesTest {

    private val installed = Version(1, 0, 0)
    private val apk = GithubAsset("nezh-1.1.0.apk", "https://github.com/hachi99/Nezh/releases/download/v1.1.0/nezh-1.1.0.apk", 4_000_000)
    private val sum = GithubAsset("nezh-1.1.0.apk.sha256", "https://github.com/hachi99/Nezh/releases/download/v1.1.0/nezh-1.1.0.apk.sha256", 81)
    private val notes = "## What's Changed\n* feat: sleep timer\n\n**Full Changelog**: https://github.com/hachi99/Nezh/compare/v1.0.0...v1.1.0"

    private fun release(
        tag: String? = "v1.1.0",
        draft: Boolean = false,
        prerelease: Boolean = false,
        publishedAt: String? = "2026-12-10T12:00:00Z",
        body: String? = notes,
        assets: List<GithubAsset> = listOf(apk, sum),
    ) = GithubRelease(tag, draft, prerelease, publishedAt, body, assets)

    // --- Versions ---

    @Test
    fun versionsParseOnlyStableSemanticVersions() {
        assertEquals(Version(1, 2, 3), Version.parse("1.2.3"))
        assertEquals(Version(10, 0, 20), Version.parse("10.0.20"))
        for (bad in listOf("1.2", "1.2.3.4", "01.2.3", "1.02.3", "1.2.3-beta", "1.2.3+5", "v1.2.3", "", " 1.2.3", "a.b.c", "99999999999.0.0")) {
            assertNull(bad, Version.parse(bad))
        }
        assertEquals(Version(1, 1, 0), Version.ofTag("v1.1.0"))
        assertNull(Version.ofTag("1.1.0"))
        assertNull(Version.ofTag("v1.1.0-rc1"))
    }

    @Test
    fun versionsCompareNumericallyComponentByComponent() {
        assertTrue(Version(1, 10, 0) > Version(1, 9, 9))
        assertTrue(Version(2, 0, 0) > Version(1, 99, 99))
        assertTrue(Version(1, 0, 1) > Version(1, 0, 0))
        assertEquals(0, Version(1, 2, 3).compareTo(Version(1, 2, 3)))
        assertEquals("1.10.0", Version(1, 10, 0).toString())
    }

    // --- Releases ---

    @Test
    fun aNewerStableReleaseWithItsAssetsIsAnUpdateWithItsCompleteNotes() {
        val check = evaluateRelease(release(), installed)
        val update = (check as ReleaseCheck.Newer).update
        assertEquals(Version(1, 1, 0), update.version)
        assertEquals("v1.1.0", update.tag)
        assertEquals("2026-12-10T12:00:00Z", update.publishedAt)
        assertEquals(notes, update.notes)
        assertEquals(apk, update.apk)
        assertEquals(sum, update.checksum)
    }

    @Test
    fun theSameOrAnOlderReleaseIsUpToDate() {
        assertEquals(ReleaseCheck.UpToDate, evaluateRelease(release(tag = "v1.0.0", assets = emptyList()), installed))
        assertEquals(ReleaseCheck.UpToDate, evaluateRelease(release(tag = "v0.9.9"), installed))
    }

    @Test
    fun draftsAndPrereleasesAreNeverUpdates() {
        assertEquals(ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE), evaluateRelease(release(draft = true), installed))
        assertEquals(ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE), evaluateRelease(release(prerelease = true), installed))
    }

    @Test
    fun malformedOrInconsistentMetadataIsInvalid() {
        val invalid = ReleaseCheck.Invalid(UpdateProblem.INVALID_RELEASE)
        assertEquals(invalid, evaluateRelease(release(tag = null), installed))
        assertEquals(invalid, evaluateRelease(release(tag = "v1.1"), installed))
        assertEquals(invalid, evaluateRelease(release(tag = "1.1.0"), installed))
        assertEquals(invalid, evaluateRelease(release(publishedAt = null), installed))
        // Assets of another version, or with an unexpected address or size.
        assertEquals(invalid, evaluateRelease(release(tag = "v1.2.0"), installed))
        assertEquals(invalid, evaluateRelease(release(assets = listOf(apk.copy(url = "http://github.com/x.apk"), sum)), installed))
        assertEquals(invalid, evaluateRelease(release(assets = listOf(apk.copy(url = "https://example.com/nezh-1.1.0.apk"), sum)), installed))
        assertEquals(invalid, evaluateRelease(release(assets = listOf(apk.copy(size = 0), sum)), installed))
        assertEquals(invalid, evaluateRelease(release(assets = listOf(apk.copy(size = MAX_APK_BYTES + 1), sum)), installed))
        assertEquals(invalid, evaluateRelease(release(assets = listOf(apk, sum.copy(size = MAX_CHECKSUM_BYTES + 1))), installed))
        // Two APKs of the same name: ambiguous.
        assertEquals(invalid, evaluateRelease(release(assets = listOf(apk, apk, sum)), installed))
    }

    @Test
    fun aMissingApkOrChecksumIsReportedAsMissingAssets() {
        val missing = ReleaseCheck.Invalid(UpdateProblem.MISSING_ASSETS)
        assertEquals(missing, evaluateRelease(release(assets = listOf(sum)), installed))
        assertEquals(missing, evaluateRelease(release(assets = listOf(apk)), installed))
        assertEquals(missing, evaluateRelease(release(assets = emptyList()), installed))
    }

    @Test
    fun releaseNotesMayBeEmpty() {
        val update = (evaluateRelease(release(body = null), installed) as ReleaseCheck.Newer).update
        assertEquals("", update.notes)
    }

    // --- Check interval ---

    @Test
    fun anAutomaticCheckIsDueOnlyAfter24HoursSinceTheLastSuccessfulOne() {
        val last = 1_000_000_000L
        assertTrue(isCheckDue(now = last, lastSuccess = null))
        assertFalse(isCheckDue(now = last + CHECK_INTERVAL_MS - 1, lastSuccess = last))
        assertTrue(isCheckDue(now = last + CHECK_INTERVAL_MS, lastSuccess = last))
        // A clock set back: the stored time is in the future, so it cannot be trusted.
        assertTrue(isCheckDue(now = last - 1, lastSuccess = last))
    }

    // --- Checksum file ---

    @Test
    fun theChecksumFileNamesTheApkWithItsSha256() {
        val hex = "a".repeat(64)
        assertEquals(hex, parseChecksum("$hex  nezh-1.1.0.apk\n", "nezh-1.1.0.apk"))
        assertEquals(hex, parseChecksum("$hex *nezh-1.1.0.apk", "nezh-1.1.0.apk"))
        assertEquals(hex, parseChecksum("${"A".repeat(64)}  nezh-1.1.0.apk\r\n", "nezh-1.1.0.apk"))
        assertNull(parseChecksum("$hex  other.apk", "nezh-1.1.0.apk"))
        assertNull(parseChecksum("${"a".repeat(63)}  nezh-1.1.0.apk", "nezh-1.1.0.apk"))
        assertNull(parseChecksum("${"g".repeat(64)}  nezh-1.1.0.apk", "nezh-1.1.0.apk"))
        assertNull(parseChecksum("$hex  nezh-1.1.0.apk\n$hex  nezh-1.1.0.apk", "nezh-1.1.0.apk"))
        assertNull(parseChecksum("", "nezh-1.1.0.apk"))
    }

    // --- Downloaded APK ---

    private fun facts(
        packageName: String = "com.nezhlabs.nezh",
        versionCode: Long = 2,
        versionName: String? = "1.1.0",
        signers: List<String> = listOf(RELEASE_CERTIFICATE_SHA256),
    ) = ApkFacts(packageName, versionCode, versionName, signers)

    @Test
    fun theApkMustBeNezhTheReleasedVersionNewerAndSignedWithTheReleaseCertificate() {
        val expected = Version(1, 1, 0)
        assertNull(checkApk(facts(), expected, installedVersionCode = 1))
        assertEquals(UpdateProblem.WRONG_PACKAGE, checkApk(facts(packageName = "com.nezhlabs.nezh.test"), expected, 1))
        assertEquals(UpdateProblem.WRONG_CERTIFICATE, checkApk(facts(signers = listOf("b".repeat(64))), expected, 1))
        assertEquals(UpdateProblem.WRONG_CERTIFICATE, checkApk(facts(signers = emptyList()), expected, 1))
        assertEquals(
            UpdateProblem.WRONG_CERTIFICATE,
            checkApk(facts(signers = listOf(RELEASE_CERTIFICATE_SHA256, "b".repeat(64))), expected, 1),
        )
        assertEquals(UpdateProblem.WRONG_VERSION, checkApk(facts(versionName = "1.2.0"), expected, 1))
        assertEquals(UpdateProblem.WRONG_VERSION, checkApk(facts(versionName = null), expected, 1))
        assertEquals(UpdateProblem.WRONG_VERSION, checkApk(facts(versionCode = 1), expected, installedVersionCode = 1))
        assertEquals(UpdateProblem.WRONG_VERSION, checkApk(facts(versionCode = 0), expected, installedVersionCode = 1))
    }

    @Test
    fun theTrustAnchorIsTheProductionCertificate() {
        assertEquals("091f57dd6cacf087c4a0e1ca9954c8404611c5c3e0fa91a1c446716552107014", RELEASE_CERTIFICATE_SHA256)
    }

    @Test
    fun sha256IsLowercaseHex() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Hex(ByteArray(0)))
    }
}
