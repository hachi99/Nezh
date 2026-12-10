package com.nezhlabs.nezh.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class UpdateManagerTest {

    @get:Rule val folder = TemporaryFolder()

    private val hour = 60 * 60 * 1000L
    private var now = 100 * CHECK_INTERVAL_MS

    // --- Releases on "GitHub" ---

    private fun apkBytes(version: Version) = ByteArray(50_000) { (it + version.minor).toByte() }

    private fun release(version: Version, notes: String = "Notes of $version") = GithubRelease(
        tagName = "v$version",
        draft = false,
        prerelease = false,
        publishedAt = "2026-12-10T12:00:00Z",
        body = notes,
        assets = listOf(
            GithubAsset("nezh-$version.apk", "https://github.com/r/nezh-$version.apk", apkBytes(version).size.toLong()),
            GithubAsset("nezh-$version.apk.sha256", "https://github.com/r/nezh-$version.apk.sha256", 81),
        ),
    )

    private var answer: () -> LatestRelease = { LatestRelease.Found(release(Version(1, 1, 0))) }
    private val calls = AtomicInteger()
    private var gate: CountDownLatch? = null
    private val source = ReleaseSource {
        calls.incrementAndGet()
        gate?.await(5, TimeUnit.SECONDS)
        answer()
    }

    private val http = HttpGet { url, _ ->
        val version = Version.parse(url.substringAfterLast("nezh-").removeSuffix(".sha256").removeSuffix(".apk"))!!
        val bytes = apkBytes(version)
        val body = if (url.endsWith(".sha256")) "${sha256Hex(bytes)}  nezh-$version.apk".toByteArray() else bytes
        HttpResponse(200, body.size.toLong(), ByteArrayInputStream(body))
    }
    private var certificate = RELEASE_CERTIFICATE_SHA256

    /** Android's reading of the downloaded file: the version is taken from its name. */
    private val inspector = ApkInspector { file ->
        val version = Version.parse(file.name.removePrefix("nezh-").removeSuffix(".apk"))!!
        ApkFacts(UPDATE_PACKAGE, 100L + version.minor, version.toString(), listOf(certificate))
    }

    private val store = MemoryStore()
    private val sessions = FakeSessions()
    private val updatesDir by lazy { folder.newFolder("updates") }

    private fun CoroutineScope.manager(installed: String = "1.0.0", installedCode: Long = 100) = UpdateManager(
        scope = this,
        store = store,
        source = source,
        downloader = ApkDownloader(http, inspector, updatesDir),
        sessions = sessions,
        installed = InstalledApp(installed, installedCode),
        clock = { now },
        io = Dispatchers.IO,
    )

    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking {
        try {
            withTimeout(10_000) { body() }
        } finally {
            coroutineContext.cancelChildren()
        }
    }

    private suspend fun UpdateManager.until(condition: (UpdateState) -> Boolean): UpdateState = state.first(condition)
    private suspend fun UpdateManager.checked(): UpdateState = until { it.loaded && !it.checking && it.lastCheck != null }

    // --- Automatic check ---

    @Test
    fun theFirstOpeningChecksRecordsTheSuccessAndOffersTheUpdate() = test {
        val manager = manager()
        manager.onAppOpened()
        val state = manager.checked()
        assertEquals(Version(1, 1, 0), state.available?.version)
        assertEquals("Notes of 1.1.0", state.available?.notes)
        assertEquals(CheckResult.UpdateFound, state.lastCheck)
        assertTrue(state.showPrompt)
        assertEquals(now, store.data.lastSuccessfulCheck)
        assertEquals(state.available, store.data.available)
        assertEquals(1, calls.get())
    }

    @Test
    fun anOpeningWithin24HoursOfASuccessDoesNotAskGitHub() = test {
        store.data = StoredUpdates(lastSuccessfulCheck = now - 23 * hour)
        val manager = manager()
        manager.onAppOpened()
        manager.until { it.loaded }
        manager.onAppOpened()
        manager.until { it.loaded }
        assertEquals(0, calls.get())
        now += hour
        manager.onAppOpened()
        manager.checked()
        assertEquals(1, calls.get())
    }

    @Test
    fun noUpdateIsASuccessfulCheck() = test {
        answer = { LatestRelease.Found(release(Version(1, 0, 0))) }
        val manager = manager()
        manager.onAppOpened()
        val state = manager.checked()
        assertEquals(CheckResult.UpToDate, state.lastCheck)
        assertNull(state.available)
        assertFalse(state.showPrompt)
        assertEquals(now, store.data.lastSuccessfulCheck)
    }

    @Test
    fun aRepositoryWithoutReleasesIsUpToDate() = test {
        answer = { LatestRelease.None }
        val manager = manager()
        manager.checkNow()
        assertEquals(CheckResult.UpToDate, manager.checked().lastCheck)
        assertEquals(now, store.data.lastSuccessfulCheck)
    }

    @Test
    fun failuresAndInvalidAnswersKeepTheTimestampAndTheKnownUpdate() = test {
        val known = (evaluateRelease(release(Version(1, 1, 0)), Version(1, 0, 0)) as ReleaseCheck.Newer).update
        val before = now - 2 * CHECK_INTERVAL_MS
        for ((reply, problem) in listOf(
            LatestRelease.Failed(UpdateProblem.OFFLINE) to UpdateProblem.OFFLINE,
            LatestRelease.Failed(UpdateProblem.TIMEOUT) to UpdateProblem.TIMEOUT,
            LatestRelease.Failed(UpdateProblem.RATE_LIMITED) to UpdateProblem.RATE_LIMITED,
            LatestRelease.Found(release(Version(1, 2, 0)).copy(assets = emptyList())) to UpdateProblem.MISSING_ASSETS,
            LatestRelease.Found(release(Version(1, 2, 0)).copy(prerelease = true)) to UpdateProblem.INVALID_RELEASE,
        )) {
            store.data = StoredUpdates(lastSuccessfulCheck = before, available = known)
            answer = { reply }
            val manager = manager()
            manager.onAppOpened()
            val state = manager.checked()
            assertEquals(CheckResult.Failed(problem), state.lastCheck)
            assertEquals(known, state.available)
            assertEquals(before, store.data.lastSuccessfulCheck)
        }
    }

    // --- Manual check ---

    @Test
    fun aManualCheckIgnoresTheIntervalAndDoesNotPopTheDialog() = test {
        store.data = StoredUpdates(lastSuccessfulCheck = now - hour)
        val manager = manager()
        manager.checkNow()
        val state = manager.checked()
        assertEquals(1, calls.get())
        assertEquals(Version(1, 1, 0), state.available?.version)
        assertFalse("the page shows it", state.showPrompt)
        assertEquals(now, store.data.lastSuccessfulCheck)
    }

    @Test
    fun simultaneousRequestsMakeOneCall() = test {
        gate = CountDownLatch(1)
        val manager = manager()
        manager.onAppOpened()
        manager.checkNow()
        manager.until { it.checking }
        manager.checkNow()
        manager.checkNow()
        gate!!.countDown()
        manager.checked()
        assertEquals(1, calls.get())
    }

    // --- Later, and what survives ---

    @Test
    fun laterHidesTheDialogUntilTheNextOpeningWhichNeedsNoNewRequest() = test {
        val manager = manager()
        manager.onAppOpened()
        manager.checked()
        manager.dismissPrompt()
        assertFalse(manager.state.value.showPrompt)
        // Same opening: a rotation recreates the screen, not the opening; nothing brings it back.
        assertFalse(manager.state.value.showPrompt)
        manager.onAppOpened()
        assertTrue(manager.until { it.loaded }.showPrompt)
        assertEquals(1, calls.get())
    }

    @Test
    fun aKnownUpdateIsRestoredAfterTheProcessDiesWithoutANewRequest() = test {
        manager().apply { onAppOpened(); checked() }
        now += hour
        val restarted = manager()
        restarted.onAppOpened()
        val state = restarted.until { it.loaded }
        assertEquals(Version(1, 1, 0), state.available?.version)
        assertTrue(state.showPrompt)
        assertEquals(1, calls.get())
    }

    @Test
    fun aNewerReleaseSupersedesTheKnownUpdateAndItsDownload() = test {
        val manager = manager()
        manager.onAppOpened()
        manager.checked()
        manager.download()
        manager.until { it.download == DownloadState.Verified }
        answer = { LatestRelease.Found(release(Version(1, 2, 0), notes = "Newer")) }
        manager.checkNow()
        val state = manager.until { it.available?.version == Version(1, 2, 0) && !it.checking }
        assertEquals("Newer", state.available?.notes)
        assertEquals(DownloadState.Idle, state.download)
        assertNull(store.data.verified)
        assertEquals(emptyList<File>(), File(updatesDir, "verified").listFiles()?.toList().orEmpty())
    }

    @Test
    fun anUpdateAlreadyInstalledIsForgotten() = test {
        manager().apply { onAppOpened(); checked(); download(); until { it.download == DownloadState.Verified } }
        val updated = manager(installed = "1.1.0", installedCode = 101)
        val state = updated.until { it.loaded }
        assertNull(state.available)
        assertEquals(DownloadState.Idle, state.download)
        assertEquals(StoredUpdates(lastSuccessfulCheck = now), store.data)
        assertEquals(emptyList<File>(), File(updatesDir, "verified").listFiles()?.toList().orEmpty())
    }

    // --- Download, verification, installation ---

    @Test
    fun downloadingVerifiesAndKeepsTheApkForLater() = test {
        val manager = manager()
        manager.onAppOpened()
        manager.checked()
        manager.download()
        manager.until { it.download is DownloadState.Downloading }
        manager.until { it.download == DownloadState.Verified }
        assertEquals(Version(1, 1, 0), store.data.verified?.version)
        // Postponed, then the app reopened: still verified, and installable.
        val restarted = manager()
        assertEquals(DownloadState.Verified, restarted.until { it.loaded }.download)
        val apk = restarted.verifiedApkForInstall()
        assertEquals("nezh-1.1.0.apk", apk?.file?.name)
        assertEquals(store.data.verified?.sha256, apk?.sha256)
    }

    @Test
    fun aRejectedApkIsNeverOfferedAndCanBeRetried() = test {
        certificate = "ab".repeat(32)
        val manager = manager()
        manager.onAppOpened()
        manager.checked()
        manager.download()
        assertEquals(DownloadState.Failed(UpdateProblem.WRONG_CERTIFICATE), manager.until { it.download is DownloadState.Failed }.download)
        assertNull(store.data.verified)
        assertNull(manager.verifiedApkForInstall())
        certificate = RELEASE_CERTIFICATE_SHA256
        manager.download()
        manager.until { it.download == DownloadState.Verified }
    }

    @Test
    fun aKeptApkThatChangedIsRejectedBeforeInstalling() = test {
        val manager = manager()
        manager.onAppOpened()
        manager.checked()
        manager.download()
        manager.until { it.download == DownloadState.Verified }
        File(updatesDir, "verified/nezh-1.1.0.apk").appendBytes(byteArrayOf(0))
        assertNull(manager.verifiedApkForInstall())
        assertEquals(DownloadState.Failed(UpdateProblem.CHECKSUM_MISMATCH), manager.state.value.download)
        assertNull(store.data.verified)
    }

    @Test
    fun cancellingADownloadReturnsToTheAvailableUpdate() = test {
        val slow = HttpGet { url, accept ->
            val response = http.get(url, accept)
            if (url.endsWith(".apk")) HttpResponse(200, response.contentLength, SlowStream(response.body)) else response
        }
        val manager = UpdateManager(this, store, source, ApkDownloader(slow, inspector, updatesDir), sessions, InstalledApp("1.0.0", 100), { now }, Dispatchers.IO)
        manager.onAppOpened()
        manager.checked()
        manager.download()
        manager.until { (it.download as? DownloadState.Downloading)?.downloaded?.let { d -> d > 0 } == true }
        manager.cancelDownload()
        val state = manager.until { it.download == DownloadState.Idle }
        assertEquals(Version(1, 1, 0), state.available?.version)
        // The partial file goes with the cancelled transfer (on the IO thread, right after).
        withTimeout(5_000) {
            while (File(updatesDir, "partial").listFiles()?.isNotEmpty() == true) kotlinx.coroutines.delay(10)
        }
        assertNull(store.data.verified)
    }

    @Test
    fun anInstalledVersionThatCannotBeReadOffersNothing() = test {
        val manager = manager(installed = "1.0")
        manager.checkNow()
        assertEquals(CheckResult.Failed(UpdateProblem.INSTALLED_VERSION_UNKNOWN), manager.checked().lastCheck)
        assertEquals(0, calls.get())
    }

    // --- Installation through PackageInstaller sessions ---

    private suspend fun CoroutineScope.verifiedManager(): UpdateManager {
        val manager = manager()
        manager.onAppOpened()
        manager.checked()
        manager.download()
        manager.until { it.download == DownloadState.Verified }
        return manager
    }

    private suspend fun UpdateManager.installVerified() {
        install(verifiedApkForInstall()!!)
    }

    private suspend fun UpdateManager.awaiting(): InstallState.AwaitingConfirmation =
        until { it.install is InstallState.AwaitingConfirmation }.install as InstallState.AwaitingConfirmation

    @Test
    fun installingCommitsASessionThenOpensAndroidsConfirmationWhileNezhIsVisible() = test {
        val manager = verifiedManager()
        val events = mutableListOf<Int>()
        // A visible screen collects the confirmations (MainActivity does it while resumed).
        val screen = launch(start = CoroutineStart.UNDISPATCHED) { manager.confirmations.collect { events += it } }
        manager.installVerified()
        assertEquals(InstallState.AwaitingConfirmation(1, canShow = false), manager.awaiting())
        assertEquals(listOf("install nezh-1.1.0.apk"), sessions.log)
        manager.onInstallResult(1, InstallResult.PENDING_USER_ACTION, confirmationAvailable = true)
        manager.until { it.install == InstallState.AwaitingConfirmation(1, canShow = true) }
        yield()
        assertEquals(listOf(1), events)
        screen.cancel()
    }

    @Test
    fun aConfirmationThatCouldNotOpenWaitsForAnExplicitAction() = test {
        val manager = verifiedManager()
        manager.installVerified()
        manager.awaiting()
        // Nezh not visible: nobody collects, and the event is not kept to fire later by itself.
        manager.onInstallResult(1, InstallResult.PENDING_USER_ACTION, confirmationAvailable = true)
        manager.until { it.install == InstallState.AwaitingConfirmation(1, canShow = true) }
        val events = mutableListOf<Int>()
        val screen = launch(start = CoroutineStart.UNDISPATCHED) { manager.confirmations.collect { events += it } }
        yield()
        assertEquals(emptyList<Int>(), events)
        // The screen offers «Continuar instalación» (canShow) for the user to tap.
        assertEquals(InstallState.AwaitingConfirmation(1, canShow = true), manager.state.value.install)
        screen.cancel()
    }

    @Test
    fun cancellingOrFailingKeepsTheVerifiedApk() = test {
        val manager = verifiedManager()
        for ((result, problem) in listOf(
            InstallResult.ABORTED to null,
            InstallResult.BLOCKED to UpdateProblem.INSTALL_BLOCKED,
            InstallResult.CONFLICT to UpdateProblem.INSTALL_CONFLICT,
            InstallResult.INCOMPATIBLE to UpdateProblem.INSTALL_INCOMPATIBLE,
            InstallResult.STORAGE to UpdateProblem.STORAGE,
            InstallResult.INVALID to UpdateProblem.INSTALL_FAILED,
            InstallResult.FAILED to UpdateProblem.INSTALL_FAILED,
        )) {
            manager.installVerified()
            val id = manager.awaiting().sessionId
            manager.onInstallResult(id, result, confirmationAvailable = false)
            val state = manager.until { it.install == InstallState.Idle }
            assertEquals(problem, state.installProblem)
            assertEquals(DownloadState.Verified, state.download)
            assertTrue(id in sessions.forgotten)
            assertTrue(File(updatesDir, "verified/nezh-1.1.0.apk").isFile)
        }
        assertEquals(emptyList<Int>(), sessions.abandoned)
    }

    @Test
    fun resultsOfOtherSessionsAreIgnored() = test {
        val manager = verifiedManager()
        manager.installVerified()
        manager.awaiting()
        manager.onInstallResult(99, InstallResult.FAILED, confirmationAvailable = false)
        manager.until { it.loaded }
        yield()
        assertEquals(InstallState.AwaitingConfirmation(1, canShow = false), manager.state.value.install)
        assertNull(manager.state.value.installProblem)
    }

    @Test
    fun aResultArrivingBeforeTheCommitReturnsIsNotLost() = test {
        val manager = verifiedManager()
        // Android answers while install() is still returning from the commit: the result is
        // handled on the manager's thread (here the test's) before the commit returns.
        val scope = this
        sessions.onCommitted = { id ->
            manager.onInstallResult(id, InstallResult.PENDING_USER_ACTION, confirmationAvailable = true)
            val handled = CountDownLatch(1)
            scope.launch { handled.countDown() } // queued after the result: runs once it was handled
            handled.await(5, TimeUnit.SECONDS)
        }
        manager.installVerified()
        manager.until { it.install == InstallState.AwaitingConfirmation(1, canShow = true) }
    }

    @Test
    fun installingAgainFromAWaitingStateAbandonsThatSessionOnTheUsersRequest() = test {
        val manager = verifiedManager()
        manager.installVerified()
        manager.until { it.install == InstallState.AwaitingConfirmation(1, false) }
        manager.installVerified()
        manager.until { it.install == InstallState.AwaitingConfirmation(2, false) }
        assertEquals(listOf(1), sessions.abandoned)
    }

    @Test
    fun aPendingSessionSurvivesTheProcessAndIsNotAbandonedAtOpening() = test {
        verifiedManager().apply {
            installVerified()
            awaiting()
        }
        val restarted = manager()
        restarted.onAppOpened()
        val state = restarted.until { it.loaded }
        assertEquals(InstallState.AwaitingConfirmation(1, canShow = false), state.install)
        assertEquals(emptyList<Int>(), sessions.abandoned)
        assertTrue(sessions.cleanUps >= 2)
    }

    @Test
    fun aSessionThatEndedWithoutAResultDoesNotLeaveTheScreenWaiting() = test {
        val manager = verifiedManager()
        manager.installVerified()
        manager.awaiting()
        manager.refreshInstall()
        yield()
        assertTrue(manager.state.value.install is InstallState.AwaitingConfirmation)
        sessions.live.clear() // expired, or ended while Nezh was not running
        manager.refreshInstall()
        manager.until { it.install == InstallState.Idle }
        assertEquals(DownloadState.Verified, manager.state.value.download)
        assertTrue(1 in sessions.forgotten)
    }

    @Test
    fun bytesThatChangedWhileWritingTheSessionAreRejected() = test {
        sessions.failWith = UpdateProblem.CHECKSUM_MISMATCH
        val manager = verifiedManager()
        manager.installVerified()
        val state = manager.until { it.download is DownloadState.Failed }
        assertEquals(DownloadState.Failed(UpdateProblem.CHECKSUM_MISMATCH), state.download)
        assertEquals(InstallState.Idle, state.install)
        assertNull(store.data.verified)
    }

    @Test
    fun aSessionThatCouldNotBeCreatedIsReportedAndTheApkKept() = test {
        sessions.failWith = UpdateProblem.INSTALLER_UNAVAILABLE
        val manager = verifiedManager()
        manager.installVerified()
        val state = manager.until { it.installProblem != null }
        assertEquals(UpdateProblem.INSTALLER_UNAVAILABLE, state.installProblem)
        assertEquals(InstallState.Idle, state.install)
        assertEquals(DownloadState.Verified, state.download)
    }

    @Test
    fun androidsResultCodesAreClassified() {
        assertEquals(InstallResult.PENDING_USER_ACTION, installResultOf(-1))
        assertEquals(InstallResult.SUCCESS, installResultOf(0))
        assertEquals(InstallResult.FAILED, installResultOf(1))
        assertEquals(InstallResult.BLOCKED, installResultOf(2))
        assertEquals(InstallResult.ABORTED, installResultOf(3))
        assertEquals(InstallResult.INVALID, installResultOf(4))
        assertEquals(InstallResult.CONFLICT, installResultOf(5))
        assertEquals(InstallResult.STORAGE, installResultOf(6))
        assertEquals(InstallResult.INCOMPATIBLE, installResultOf(7))
        assertEquals(InstallResult.FAILED, installResultOf(8)) // STATUS_FAILURE_TIMEOUT (API 34)
        assertEquals(InstallResult.FAILED, installResultOf(1234))
    }

    /** Sessions as the manager sees them; ids count from 1. Called on the IO thread. */
    private class FakeSessions : InstallSessions {
        val log = mutableListOf<String>()
        val abandoned = mutableListOf<Int>()
        val forgotten = mutableListOf<Int>()
        val live = mutableSetOf<Int>()
        @Volatile var pending: Int? = null
        @Volatile var cleanUps = 0
        @Volatile var failWith: UpdateProblem? = null
        @Volatile var onCommitted: ((Int) -> Unit)? = null
        private var next = 1

        override fun cleanUp(): Int? {
            cleanUps++
            return pending?.takeIf { it in live }
        }

        override fun install(apk: InstallableApk): SessionStart {
            log += "install ${apk.file.name}"
            failWith?.let { return SessionStart.Failed(it) }
            val id = next++
            live += id
            pending = id
            onCommitted?.invoke(id)
            return SessionStart.Committed(id)
        }

        override fun exists(sessionId: Int) = sessionId in live

        override fun abandon(sessionId: Int) {
            abandoned += sessionId
            live -= sessionId
            if (pending == sessionId) pending = null
        }

        override fun forget(sessionId: Int) {
            forgotten += sessionId
            if (pending == sessionId) pending = null
        }
    }

    private class SlowStream(private val inner: java.io.InputStream) : java.io.InputStream() {
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            Thread.sleep(20)
            return inner.read(b, off, minOf(len, 500))
        }
    }

    private class MemoryStore : UpdateStore {
        @Volatile var data = StoredUpdates()
        override fun load() = data
        override fun saveLastSuccessfulCheck(time: Long) { data = data.copy(lastSuccessfulCheck = time) }
        override fun saveAvailable(update: AvailableUpdate?) { data = data.copy(available = update) }
        override fun saveVerified(apk: VerifiedApk?) { data = data.copy(verified = apk) }
    }
}
