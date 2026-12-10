package com.nezhlabs.nezh.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * [SessionInstaller] against the device's real PackageInstaller. Sessions are written and
 * committed, but Android's confirmation is never opened: nothing is installed (checked through
 * the app's last update time), and every session is abandoned afterwards.
 *
 * Results go to a receiver registered here (the production one would hand them to the app's
 * UpdateManager); its PendingIntent is built exactly like the production one.
 */
@RunWith(AndroidJUnit4::class)
class SessionInstallerTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val installer = context.packageManager.packageInstaller
    private val prefsName = "update-install-test"
    private val results = LinkedBlockingQueue<Intent>()
    private val action = "com.nezhlabs.nezh.test.INSTALL_RESULT"
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            results += intent
        }
    }
    private val scratch = File(context.cacheDir, "session-test").apply { mkdirs() }
    private val apk = File(context.applicationInfo.sourceDir).copyTo(File(scratch, "nezh.apk"), overwrite = true)
    private val apkSha = sha256Of(apk)
    private val lastUpdate = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime

    // The APK written is this debug build itself (com.nezhlabs.nezh.debug), so the session names it.
    private fun sessions() = SessionInstaller(context, prefsName, appPackage = context.packageName) { Intent(action).setPackage(it.packageName) }

    @Before
    fun setUp() {
        abandonAll()
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    @After
    fun tearDown() {
        context.unregisterReceiver(receiver)
        abandonAll()
        context.getSharedPreferences(prefsName, 0).edit().clear().commit()
        scratch.deleteRecursively()
        assertEquals("nothing was installed", lastUpdate, context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime)
    }

    private fun abandonAll() {
        for (info in installer.mySessions) installer.abandonSession(info.sessionId)
    }

    private fun mine() = installer.mySessions.map { it.sessionId }.toSet()

    /**
     * Nezh's sessions once those abandoned have gone: abandoning is asynchronous (on API 37 an
     * abandoned session is still listed for some ms), so this waits for [expected], at most 5 s.
     */
    private fun settled(expected: Set<Int>): Set<Int> {
        val deadline = System.currentTimeMillis() + 5_000
        while (mine() != expected && System.currentTimeMillis() < deadline) Thread.sleep(20)
        return mine()
    }

    @Test
    fun theVerifiedBytesAreWrittenSyncedAndCommittedThenAndroidAsksTheUser() {
        val start = sessions().install(InstallableApk(apk, apkSha))
        val id = (start as SessionStart.Committed).sessionId
        val info = installer.getSessionInfo(id)!!
        if (Build.VERSION.SDK_INT >= 29) assertTrue("committed", info.isCommitted)
        if (Build.VERSION.SDK_INT >= 26) assertTrue("sealed", info.isSealed)
        assertEquals(context.packageName, info.appPackageName)

        // Android's answer, with the confirmation screen it wants shown: the PendingIntent was
        // explicit (delivered) and mutable (status and screen were added to it).
        val result = readInstallResult(results.poll(20, TimeUnit.SECONDS)!!)!!
        assertEquals(id, result.sessionId)
        assertEquals(InstallResult.PENDING_USER_ACTION, result.result)
        assertNotNull(result.confirmation)
        assertTrue(id in mine())
    }

    @Test
    fun bytesWithAnotherHashAreNeverCommitted() {
        val start = sessions().install(InstallableApk(apk, "0".repeat(64)))
        assertEquals(SessionStart.Failed(UpdateProblem.CHECKSUM_MISMATCH), start)
        assertEquals(emptySet<Int>(), settled(emptySet()))
        assertNull(results.poll(2, TimeUnit.SECONDS))
        assertNull("nothing recorded", sessions().cleanUp())
    }

    @Test
    fun aMissingFileFailsWithoutLeavingASession() {
        val start = sessions().install(InstallableApk(File(scratch, "missing.apk"), apkSha))
        assertTrue(start is SessionStart.Failed)
        assertEquals(emptySet<Int>(), settled(emptySet()))
    }

    @Test
    fun openingNezhKeepsACommittedSessionAndAbandonsOrphans() {
        val committed = (sessions().install(InstallableApk(apk, apkSha)) as SessionStart.Committed).sessionId
        results.poll(20, TimeUnit.SECONDS)
        // A session left behind by a process that died while creating it (never recorded).
        val orphan = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        assertEquals(setOf(committed, orphan), mine())

        // Another process: a new SessionInstaller on the same record.
        assertEquals(committed, sessions().cleanUp())
        assertEquals(setOf(committed), settled(setOf(committed)))
        assertEquals("again: still kept", committed, sessions().cleanUp())

        // Only an explicit abandon (the user installing again) ends it.
        sessions().abandon(committed)
        assertEquals(emptySet<Int>(), settled(emptySet()))
        assertNull(sessions().cleanUp())
    }

    @Test
    fun aSessionInterruptedWhileWritingIsAbandoned() {
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        record(id, "WRITING")
        assertNull(sessions().cleanUp())
        assertEquals(emptySet<Int>(), settled(emptySet()))
    }

    @Test
    fun aSessionRecordedJustBeforeItsCommitIsAbandonedOnlyIfAndroidSaysItWasNotCommitted() {
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        record(id, "COMMITTING")
        if (Build.VERSION.SDK_INT >= 26) {
            // Not sealed / not committed: the commit never happened.
            assertNull(sessions().cleanUp())
            assertEquals(emptySet<Int>(), settled(emptySet()))
        } else {
            // API 23-25 cannot tell: kept, never cancelled behind the user's back.
            assertEquals(id, sessions().cleanUp())
            assertEquals(setOf(id), mine())
        }
    }

    @Test
    fun aRecordOfASessionThatNoLongerExistsIsCleared() {
        record(123456, "COMMITTED")
        assertNull(sessions().cleanUp())
        assertTrue(context.getSharedPreferences(prefsName, 0).all.isEmpty())
    }

    @Test
    fun theProductionResultPendingIntentIsAMutableExplicitBroadcast() {
        // Built with Nezh's own receiver; Android 14+ would throw for a mutable implicit one.
        val pending = SessionInstaller(context, prefsName).resultPendingIntent(4242)
        if (Build.VERSION.SDK_INT >= 31) {
            assertFalse("mutable: Android adds the status", pending.isImmutable)
            assertTrue(pending.isBroadcast)
        }
        assertEquals(context.packageName, pending.creatorPackage)
        pending.cancel()
    }

    @Test
    fun resultsAreReadFromAndroidsBroadcast() {
        fun status(code: Int, extra: Intent? = null) = Intent()
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, 7)
            .putExtra(PackageInstaller.EXTRA_STATUS, code)
            .apply { extra?.let { putExtra(Intent.EXTRA_INTENT, it) } }
        val screen = Intent("confirm")
        assertEquals(ReceivedInstallResult(7, InstallResult.PENDING_USER_ACTION, null), readInstallResult(status(-1)))
        assertEquals("confirm", readInstallResult(status(PackageInstaller.STATUS_PENDING_USER_ACTION, screen))!!.confirmation!!.action)
        assertEquals(InstallResult.ABORTED, readInstallResult(status(PackageInstaller.STATUS_FAILURE_ABORTED, screen))!!.result)
        assertNull("a screen only comes with PENDING_USER_ACTION", readInstallResult(status(PackageInstaller.STATUS_FAILURE_ABORTED, screen))!!.confirmation)
        assertEquals(InstallResult.CONFLICT, readInstallResult(status(PackageInstaller.STATUS_FAILURE_CONFLICT))!!.result)
        assertEquals(InstallResult.SUCCESS, readInstallResult(status(PackageInstaller.STATUS_SUCCESS))!!.result)
        assertNull(readInstallResult(Intent().putExtra(PackageInstaller.EXTRA_STATUS, 0)))
    }

    private fun record(sessionId: Int, phase: String) {
        context.getSharedPreferences(prefsName, 0).edit().putInt("session_id", sessionId).putString("phase", phase).commit()
    }
}
