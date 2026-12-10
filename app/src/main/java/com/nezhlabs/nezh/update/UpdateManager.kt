package com.nezhlabs.nezh.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A verified APK, checked again just now, with the SHA-256 it was verified with. */
data class InstallableApk(val file: File, val sha256: String)

/** The running app's version, as Android installed it. */
data class InstalledApp(val versionName: String?, val versionCode: Long)

sealed interface CheckResult {
    data object UpToDate : CheckResult
    data object UpdateFound : CheckResult
    data class Failed(val problem: UpdateProblem) : CheckResult
}

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val downloaded: Long, val total: Long) : DownloadState
    data object Verifying : DownloadState
    data class Failed(val problem: UpdateProblem) : DownloadState
    /** A verified APK of [UpdateState.available] is kept, ready to install. */
    data object Verified : DownloadState
}

/** Android's installation of the verified APK (a PackageInstaller session). */
sealed interface InstallState {
    data object Idle : InstallState
    /** The APK is being written into a session. */
    data object Preparing : InstallState
    /**
     * The session is committed and Android waits for the user's confirmation. [canShow]: Nezh holds
     * Android's confirmation screen and can open it again («Continuar instalación»); otherwise
     * (it was lost with the process) only installing again shows a new one.
     */
    data class AwaitingConfirmation(val sessionId: Int, val canShow: Boolean) : InstallState
}

/** What Android reported for a session (PackageInstaller.STATUS_*). */
enum class InstallResult { PENDING_USER_ACTION, SUCCESS, ABORTED, BLOCKED, CONFLICT, INVALID, STORAGE, INCOMPATIBLE, FAILED }

/** PackageInstaller's EXTRA_STATUS (its documented values; anything newer is a failure). */
fun installResultOf(status: Int): InstallResult = when (status) {
    -1 -> InstallResult.PENDING_USER_ACTION
    0 -> InstallResult.SUCCESS
    2 -> InstallResult.BLOCKED
    3 -> InstallResult.ABORTED
    4 -> InstallResult.INVALID
    5 -> InstallResult.CONFLICT
    6 -> InstallResult.STORAGE
    7 -> InstallResult.INCOMPATIBLE
    else -> InstallResult.FAILED
}

sealed interface SessionStart {
    data class Committed(val sessionId: Int) : SessionStart
    data class Failed(val problem: UpdateProblem) : SessionStart
}

/** Android's PackageInstaller sessions, as the updates need them. Blocking: call off the main thread. */
interface InstallSessions {
    /**
     * Abandons Nezh's sessions that never got committed (left by a process that died while writing
     * one), never a committed one. Returns the committed session that still waits for the user.
     */
    fun cleanUp(): Int?

    /** Writes [apk] into a new session, checking its SHA-256 on the bytes written, and commits it. */
    fun install(apk: InstallableApk): SessionStart

    fun exists(sessionId: Int): Boolean

    /** Ends [sessionId] (only on the user's explicit request to install again). */
    fun abandon(sessionId: Int)

    /** [sessionId] ended (Android gave its result): no longer tracked. */
    fun forget(sessionId: Int)
}

data class UpdateState(
    /** Null when the installed versionName is not MAJOR.MINOR.PATCH: no update can be judged. */
    val installed: Version?,
    /** False until the stored state has been read. */
    val loaded: Boolean = false,
    /** The newer stable release known (found now or by an earlier check). */
    val available: AvailableUpdate? = null,
    val checking: Boolean = false,
    /** The last check's result in this process, if any. */
    val lastCheck: CheckResult? = null,
    val download: DownloadState = DownloadState.Idle,
    val install: InstallState = InstallState.Idle,
    /** Why the last installation did not happen (not set when the user cancelled it). */
    val installProblem: UpdateProblem? = null,
    /** The user chose «Later» (or opened the update page) since the app was opened. */
    val promptDismissed: Boolean = false,
) {
    /** Whether the update dialog is due: an update known and not put off in this opening. */
    val showPrompt: Boolean get() = loaded && available != null && !promptDismissed
}

/**
 * Nezh's updates: checks GitHub's latest stable release, keeps what it found, downloads and
 * verifies the APK on request, and hands it out for installation once checked again.
 *
 * Nothing runs by itself: [onAppOpened] checks only when [isCheckDue] (24 h after the last
 * successful check), [checkNow] whenever asked, and nothing else (no service, timer or periodic
 * work). One check and one download at most at a time. State changes happen on [scope]'s thread
 * (the main thread in the app); disk and network on [io].
 */
class UpdateManager(
    private val scope: CoroutineScope,
    private val store: UpdateStore,
    private val source: ReleaseSource,
    private val downloader: ApkDownloader,
    private val sessions: InstallSessions,
    private val installed: InstalledApp,
    private val clock: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val current = MutableStateFlow(UpdateState(installed = installed.versionName?.let(Version::parse)))
    val state: StateFlow<UpdateState> = current.asStateFlow()

    private var lastSuccessfulCheck: Long? = null
    private var verified: VerifiedApk? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    /** Results that arrived for a session before [install] learned its id. */
    private val earlyResults = mutableMapOf<Int, Pair<InstallResult, Boolean>>()
    private val confirmationEvents = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    private val loading: Job = scope.launch { load() }

    /**
     * Sessions whose confirmation Android just made available. Not replayed: only a screen visible
     * at that moment opens it; later, the user does it from [InstallState.AwaitingConfirmation].
     */
    val confirmations: SharedFlow<Int> = confirmationEvents.asSharedFlow()

    /** The app was opened (not recreated): show a known update again, check if due. */
    fun onAppOpened() {
        current.update { it.copy(promptDismissed = false) }
        scope.launch {
            loading.join()
            if (isCheckDue(clock(), lastSuccessfulCheck)) check()
        }
    }

    /** «Check for updates»: now, whatever the interval. Its result is shown on the page, not in the dialog. */
    fun checkNow() {
        current.update { it.copy(promptDismissed = true) }
        scope.launch {
            loading.join()
            check()
        }
    }

    /** «Later»: not again until the app is opened again. */
    fun dismissPrompt() {
        current.update { it.copy(promptDismissed = true) }
    }

    fun download() {
        val update = current.value.available ?: return
        if (downloadJob?.isActive == true || current.value.download == DownloadState.Verified) return
        downloadJob = scope.launch {
            current.update { it.copy(download = DownloadState.Downloading(0, update.apk.size), installProblem = null) }
            try {
                val outcome = withContext(io) {
                    downloader.download(
                        update,
                        installed.versionCode,
                        onProgress = { downloaded, total -> current.update { it.withProgress(downloaded, total) } },
                        onVerifying = { current.update { it.copy(download = DownloadState.Verifying) } },
                    )
                }
                when (outcome) {
                    is DownloadOutcome.Verified -> {
                        val apk = VerifiedApk(update.version, outcome.sha256)
                        withContext(io) { store.saveVerified(apk) }
                        verified = apk
                        current.update { it.copy(download = DownloadState.Verified) }
                    }
                    is DownloadOutcome.Failed -> current.update { it.copy(download = DownloadState.Failed(outcome.problem)) }
                }
            } catch (e: CancellationException) {
                current.update { it.copy(download = DownloadState.Idle) }
                throw e
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    /**
     * The kept APK, checked again (unchanged since it was verified, still a valid update), ready
     * for the installer; null, and the APK deleted, if it no longer passes.
     */
    suspend fun verifiedApkForInstall(): InstallableApk? {
        loading.join()
        val update = current.value.available ?: return null
        val apk = verified?.takeIf { it.version == update.version } ?: return null
        val file = downloader.verifiedFile(update)
        val problem = withContext(io) { downloader.recheck(file, apk.sha256, update, installed.versionCode) }
        if (problem != null) {
            forgetVerified()
            current.update { it.copy(download = DownloadState.Failed(problem)) }
            return null
        }
        current.update { it.copy(installProblem = null) }
        return InstallableApk(file, apk.sha256)
    }

    /**
     * Hands [apk] (from [verifiedApkForInstall]) to Android's installer in a new session. From a
     * waiting state, this is the user asking again: the previous session is abandoned first.
     */
    fun install(apk: InstallableApk) {
        scope.launch {
            loading.join()
            val before = current.value.install
            if (before == InstallState.Preparing) return@launch
            current.update { it.copy(install = InstallState.Preparing, installProblem = null) }
            if (before is InstallState.AwaitingConfirmation) withContext(io) { sessions.abandon(before.sessionId) }
            when (val start = withContext(io) { sessions.install(apk) }) {
                is SessionStart.Committed -> {
                    current.update { it.copy(install = InstallState.AwaitingConfirmation(start.sessionId, canShow = false)) }
                    earlyResults.remove(start.sessionId)?.let { (result, canShow) -> applyResult(start.sessionId, result, canShow) }
                }
                is SessionStart.Failed -> if (start.problem == UpdateProblem.CHECKSUM_MISMATCH) {
                    // The kept APK changed after it was checked: it is no longer the verified one.
                    forgetVerified()
                    current.update { it.copy(install = InstallState.Idle, download = DownloadState.Failed(start.problem)) }
                } else {
                    current.update { it.copy(install = InstallState.Idle, installProblem = start.problem) }
                }
            }
        }
    }

    /** Android's result for [sessionId] (from the installer's broadcast). Other sessions are ignored. */
    fun onInstallResult(sessionId: Int, result: InstallResult, confirmationAvailable: Boolean) {
        scope.launch {
            loading.join()
            when (val install = current.value.install) {
                is InstallState.AwaitingConfirmation -> if (install.sessionId == sessionId) applyResult(sessionId, result, confirmationAvailable)
                InstallState.Preparing -> earlyResults[sessionId] = result to confirmationAvailable
                InstallState.Idle -> Unit
            }
        }
    }

    /**
     * Back in Nezh: a session that ended without a result reaching Nezh (expired, or finished while
     * Nezh was not running) no longer keeps the screen waiting.
     */
    fun refreshInstall() {
        scope.launch {
            loading.join()
            val install = current.value.install as? InstallState.AwaitingConfirmation ?: return@launch
            if (!withContext(io) { sessions.exists(install.sessionId) }) {
                withContext(io) { sessions.forget(install.sessionId) }
                current.update { if (it.install == install) it.copy(install = InstallState.Idle) else it }
            }
        }
    }

    private suspend fun applyResult(sessionId: Int, result: InstallResult, canShow: Boolean) {
        if (result == InstallResult.PENDING_USER_ACTION) {
            current.update { it.copy(install = InstallState.AwaitingConfirmation(sessionId, canShow)) }
            if (canShow) confirmationEvents.tryEmit(sessionId)
            return
        }
        withContext(io) { sessions.forget(sessionId) }
        // The verified APK stays in every case: after a success Android replaces this process,
        // and the next opening finds the update installed and deletes it.
        val problem = when (result) {
            InstallResult.SUCCESS, InstallResult.ABORTED, InstallResult.PENDING_USER_ACTION -> null
            InstallResult.BLOCKED -> UpdateProblem.INSTALL_BLOCKED
            InstallResult.CONFLICT -> UpdateProblem.INSTALL_CONFLICT
            InstallResult.INCOMPATIBLE -> UpdateProblem.INSTALL_INCOMPATIBLE
            InstallResult.STORAGE -> UpdateProblem.STORAGE
            InstallResult.INVALID, InstallResult.FAILED -> UpdateProblem.INSTALL_FAILED
        }
        current.update { it.copy(install = InstallState.Idle, installProblem = problem) }
    }

    /** Android's installer could not be reached, or may not be used yet. The verified APK stays. */
    fun reportInstallProblem(problem: UpdateProblem) {
        current.update { it.copy(installProblem = problem) }
    }

    private suspend fun load() {
        val stored = withContext(io) { store.load() }
        lastSuccessfulCheck = stored.lastSuccessfulCheck
        val installedVersion = current.value.installed
        // An update older than (or equal to) what is installed was installed meanwhile.
        val available = stored.available?.takeIf { installedVersion != null && it.version > installedVersion }
        val keep = stored.verified?.takeIf { available != null && it.version == available.version }
        val kept = withContext(io) {
            downloader.clearPartial() // no download runs before this: leftovers of an interrupted one
            if (available == null && stored.available != null) store.saveAvailable(null)
            val present = keep != null && available != null && downloader.verifiedFile(available).isFile
            if (!present) {
                downloader.deleteVerified()
                if (stored.verified != null) store.saveVerified(null)
            }
            present
        }
        verified = keep.takeIf { kept }
        // A committed session waiting for the user is kept (opening Nezh never cancels it).
        val pending = withContext(io) { sessions.cleanUp() }
        val install = if (kept && pending != null) InstallState.AwaitingConfirmation(pending, canShow = false) else InstallState.Idle
        current.update {
            it.copy(loaded = true, available = available, download = if (kept) DownloadState.Verified else DownloadState.Idle, install = install)
        }
    }

    private fun check() {
        if (checkJob?.isActive == true) return
        val installedVersion = current.value.installed
        if (installedVersion == null) {
            current.update { it.copy(lastCheck = CheckResult.Failed(UpdateProblem.INSTALLED_VERSION_UNKNOWN)) }
            return
        }
        checkJob = scope.launch {
            current.update { it.copy(checking = true) }
            try {
                val answer = withContext(io) { source.latest() }
                val check = when (answer) {
                    is LatestRelease.Found -> evaluateRelease(answer.release, installedVersion)
                    LatestRelease.None -> ReleaseCheck.UpToDate
                    is LatestRelease.Failed -> ReleaseCheck.Invalid(answer.problem)
                }
                when (check) {
                    is ReleaseCheck.Invalid -> current.update { it.copy(lastCheck = CheckResult.Failed(check.problem)) }
                    ReleaseCheck.UpToDate -> succeeded(null, CheckResult.UpToDate)
                    is ReleaseCheck.Newer -> succeeded(check.update, CheckResult.UpdateFound)
                }
            } finally {
                current.update { it.copy(checking = false) }
            }
        }
    }

    /** A valid answer: recorded, and [update] (or none) becomes the known update. */
    private suspend fun succeeded(update: AvailableUpdate?, result: CheckResult) {
        val time = clock()
        val previous = current.value.available
        if (update?.version != previous?.version) {
            // Another version (or none): its download, finished or not, is of no use any more.
            downloadJob?.cancel()
            forgetVerified()
            current.update { it.copy(download = DownloadState.Idle, install = InstallState.Idle, installProblem = null) }
        }
        withContext(io) {
            store.saveLastSuccessfulCheck(time)
            if (update != previous) store.saveAvailable(update)
        }
        lastSuccessfulCheck = time
        current.update { it.copy(available = update, lastCheck = result) }
    }

    private suspend fun forgetVerified() {
        verified = null
        withContext(io) {
            downloader.deleteVerified()
            store.saveVerified(null)
        }
    }

    private fun UpdateState.withProgress(downloaded: Long, total: Long): UpdateState =
        if (download is DownloadState.Downloading) copy(download = DownloadState.Downloading(downloaded, total)) else this
}
