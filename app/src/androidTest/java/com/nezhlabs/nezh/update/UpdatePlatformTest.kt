package com.nezhlabs.nezh.update

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The Android side of updates, on a real device: GitHub's JSON, what PackageManager reads from
 * real APKs (this app's own, debug-signed, and the test APK), and the stored state. Installation
 * sessions: SessionInstallerTest.
 */
@RunWith(AndroidJUnit4::class)
class UpdatePlatformTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val inspector = PlatformApkInspector(context.packageManager)
    private val scratch = File(context.cacheDir, "update-test").apply { mkdirs() }
    private val updatesDir = File(context.filesDir, "updates")

    @After
    fun cleanUp() {
        scratch.deleteRecursively()
        updatesDir.deleteRecursively()
        context.getSharedPreferences("updates-test", 0).edit().clear().commit()
    }

    // --- GitHub's JSON ---

    @Test
    fun aReleaseIsReadWithItsCompleteNotesAndAssets() {
        val notes = "## What's Changed\n* feat: «temporizador» 🎵 by @a in https://github.com/hachi99/Nezh/pull/1\n\n**Full Changelog**: x"
        val json = """
            {"url":"https://api.github.com/x","id":1,"tag_name":"v1.1.0","name":"Nezh 1.1.0","draft":false,"prerelease":false,
             "created_at":"2026-12-10T11:00:00Z","published_at":"2026-12-10T12:00:00Z",
             "author":{"login":"a","id":2},
             "assets":[
               {"name":"nezh-1.1.0.apk","size":4000000,"browser_download_url":"https://github.com/hachi99/Nezh/releases/download/v1.1.0/nezh-1.1.0.apk","uploader":{"login":"b"},"label":null},
               {"name":"nezh-1.1.0.apk.sha256","size":81,"browser_download_url":"https://github.com/hachi99/Nezh/releases/download/v1.1.0/nezh-1.1.0.apk.sha256"}
             ],
             "body":${quote(notes)}}
        """.trimIndent()
        val release = parseGithubRelease(json)!!
        assertEquals("v1.1.0", release.tagName)
        assertEquals("2026-12-10T12:00:00Z", release.publishedAt)
        assertEquals(notes, release.body)
        assertEquals(
            listOf(
                GithubAsset("nezh-1.1.0.apk", "https://github.com/hachi99/Nezh/releases/download/v1.1.0/nezh-1.1.0.apk", 4_000_000),
                GithubAsset("nezh-1.1.0.apk.sha256", "https://github.com/hachi99/Nezh/releases/download/v1.1.0/nezh-1.1.0.apk.sha256", 81),
            ),
            release.assets,
        )
        val update = (evaluateRelease(release, Version(1, 0, 0)) as ReleaseCheck.Newer).update
        assertEquals(notes, update.notes)
    }

    @Test
    fun malformedJsonIsNoRelease() {
        assertNull(parseGithubRelease("not json"))
        assertNull(parseGithubRelease("[]"))
        assertNull(parseGithubRelease("""{"tag_name":"v1.1.0","assets":[]}"""))
        assertNull(parseGithubRelease("""{"tag_name":"v1.1.0","draft":false,"prerelease":false,"assets":[{"name":"a","size":"big","browser_download_url":"u"}]}"""))
        val noBody = parseGithubRelease("""{"tag_name":"v1.1.0","draft":false,"prerelease":false,"published_at":null,"body":null,"assets":[]}""")!!
        assertNull(noBody.body)
        assertNull(noBody.publishedAt)
    }

    // --- APKs read by PackageManager ---

    @Test
    fun thisAppsOwnApkIsReadButItsDebugCertificateIsRefused() {
        val own = File(context.applicationInfo.sourceDir).copyTo(File(scratch, "own.apk"))
        val facts = inspector.facts(own)!!
        val installed = installedApp(context)
        assertEquals("com.nezhlabs.nezh.debug", facts.packageName)
        assertEquals(installed.versionName, facts.versionName)
        assertEquals(installed.versionCode, facts.versionCode)
        assertEquals(1, facts.signerSha256.size)
        assertTrue(facts.signerSha256.single().matches(Regex("[0-9a-f]{64}")))
        // Debug build: another app (the .debug suffix) and not the release certificate, so never an
        // update, for either reason.
        val version = Version.parse(facts.versionName!!)!!
        assertEquals(UpdateProblem.WRONG_PACKAGE, checkApk(facts, version, installedVersionCode = 0))
        assertNotEquals(RELEASE_CERTIFICATE_SHA256, facts.signerSha256.single())
        assertEquals(UpdateProblem.WRONG_CERTIFICATE, checkApk(facts.copy(packageName = UPDATE_PACKAGE), version, installedVersionCode = 0))
    }

    @Test
    fun theTestApkIsAnotherPackage() {
        val testApk = InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir
        val facts = inspector.facts(File(testApk).copyTo(File(scratch, "test.apk")))!!
        assertEquals(UpdateProblem.WRONG_PACKAGE, checkApk(facts, Version(1, 0, 0), 0))
    }

    @Test
    fun damagedFilesAreNotApks() {
        val garbage = File(scratch, "garbage.apk").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        assertNull(inspector.facts(garbage))
        val own = File(context.applicationInfo.sourceDir)
        val truncated = File(scratch, "truncated.apk").apply { writeBytes(own.readBytes().copyOf((own.length() / 2).toInt())) }
        assertNull(inspector.facts(truncated))
        assertNull(inspector.facts(File(scratch, "missing.apk")))
    }

    // --- Stored state ---

    @Test
    fun theStoredUpdateSurvivesAndDamagedEntriesReadAsAbsent() {
        val update = (evaluateRelease(release(), Version(1, 0, 0)) as ReleaseCheck.Newer).update
        val store = PreferencesUpdateStore(context, "updates-test")
        store.saveLastSuccessfulCheck(1234)
        store.saveAvailable(update)
        store.saveVerified(VerifiedApk(Version(1, 1, 0), "ab".repeat(32)))
        assertEquals(StoredUpdates(1234, update, VerifiedApk(Version(1, 1, 0), "ab".repeat(32))), PreferencesUpdateStore(context, "updates-test").load())

        context.getSharedPreferences("updates-test", 0).edit().putString("update_apk_url", "http://evil/x.apk").putString("verified_sha256", "zz").commit()
        assertEquals(StoredUpdates(1234, null, null), PreferencesUpdateStore(context, "updates-test").load())

        store.saveAvailable(null)
        store.saveVerified(null)
        assertEquals(StoredUpdates(1234), store.load())
    }

    private fun release() = GithubRelease(
        "v1.1.0", false, false, "2026-12-10T12:00:00Z", "Línea 1\n\n* punto",
        listOf(
            GithubAsset("nezh-1.1.0.apk", "https://github.com/hachi99/Nezh/releases/download/v1.1.0/nezh-1.1.0.apk", 4_000_000),
            GithubAsset("nezh-1.1.0.apk.sha256", "https://github.com/hachi99/Nezh/releases/download/v1.1.0/nezh-1.1.0.apk.sha256", 81),
        ),
    )

    private fun quote(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
}
