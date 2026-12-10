package com.nezhlabs.nezh.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.PendingIntentCompat
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import com.nezhlabs.nezh.NezhApplication
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Installs the verified APK through a [PackageInstaller] session, on every API level Nezh runs on.
 *
 * The APK is copied into the session while its SHA-256 is computed on the very bytes written;
 * only if it equals the verified one is the session committed, so Android installs exactly what
 * was verified. Android always asks the user to confirm: Nezh is not a privileged installer, and
 * from API 31 the session also requires user action explicitly. Android's results arrive at
 * [InstallResultReceiver] through a mutable, explicit [PendingIntent].
 *
 * Each session's progress is recorded (WRITING, COMMITTING, COMMITTED) before the step it names,
 * so that after the process dies [cleanUp] abandons only sessions that were never committed and
 * keeps one that waits for the user.
 */
class SessionInstaller(
    context: Context,
    prefsName: String = PREFS_NAME,
    /** The package every session installs: Nezh's (tests install their own debug build). */
    private val appPackage: String = UPDATE_PACKAGE,
    /** Where Android sends a session's results: Nezh's receiver (tests use their own). */
    private val resultIntent: (Context) -> Intent = { Intent(it, InstallResultReceiver::class.java) },
) : InstallSessions {

    private val appContext = context.applicationContext
    private val installer: PackageInstaller get() = appContext.packageManager.packageInstaller
    private val prefs: SharedPreferences by lazy { appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE) }

    /** Android's confirmation screens, by session; in memory only (an Intent from the system). */
    private val confirmations = ConcurrentHashMap<Int, Intent>()

    private enum class Phase { WRITING, COMMITTING, COMMITTED }

    private data class Record(val sessionId: Int, val phase: Phase)

    override fun cleanUp(): Int? {
        val record = read()
        var pending: Int? = null
        for (info in installer.mySessions) {
            val keep = record != null && record.sessionId == info.sessionId && when (record.phase) {
                Phase.WRITING -> false
                Phase.COMMITTING -> mayBeCommitted(info)
                Phase.COMMITTED -> true
            }
            // Abandoning is asynchronous (measured on API 37: the session is listed some ms
            // longer), so the result comes from this decision, not from asking Android again.
            if (keep) pending = info.sessionId else abandonQuietly(info.sessionId)
        }
        if (record != null && pending == null) clear()
        return pending
    }

    /**
     * Whether a session recorded just before its commit was committed. Android says so from API 26
     * (sealed) and 29 (committed); before, it cannot tell, and the session is kept: never cancel
     * what may be waiting for the user.
     */
    private fun mayBeCommitted(info: PackageInstaller.SessionInfo): Boolean = when {
        Build.VERSION.SDK_INT >= 29 -> info.isCommitted
        Build.VERSION.SDK_INT >= 26 -> info.isSealed
        else -> true
    }

    override fun install(apk: InstallableApk): SessionStart {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            // Android refuses the session if the APK is another package.
            setAppPackageName(appPackage)
            setSize(apk.file.length())
            if (Build.VERSION.SDK_INT >= 26) setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Never without the user's confirmation, whatever the default.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val sessionId = try {
            installer.createSession(params)
        } catch (e: IOException) {
            return SessionStart.Failed(UpdateProblem.STORAGE)
        } catch (e: RuntimeException) {
            // SecurityException, or IllegalStateException with too many open sessions.
            return SessionStart.Failed(UpdateProblem.INSTALLER_UNAVAILABLE)
        }
        write(Record(sessionId, Phase.WRITING))
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                if (writeApk(session, apk.file) != apk.sha256) return SessionStart.Failed(UpdateProblem.CHECKSUM_MISMATCH)
                write(Record(sessionId, Phase.COMMITTING))
                session.commit(resultSender(sessionId))
                committed = true
                write(Record(sessionId, Phase.COMMITTED))
                return SessionStart.Committed(sessionId)
            }
        } catch (e: IOException) {
            return SessionStart.Failed(UpdateProblem.STORAGE)
        } catch (e: RuntimeException) {
            return SessionStart.Failed(UpdateProblem.INSTALLER_UNAVAILABLE)
        } finally {
            if (!committed) {
                abandonQuietly(sessionId)
                clear()
            }
        }
    }

    /** Copies [file] into the session and syncs it; the SHA-256 of the bytes written. */
    private fun writeApk(session: PackageInstaller.Session, file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            session.openWrite("base.apk", 0, file.length()).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                }
                session.fsync(output)
            }
        }
        return digest.digest().toHex()
    }

    /**
     * Mutable (Android adds the status to it), explicit (a component: required for a mutable
     * PendingIntent from API 34), one per session. A broadcast: it starts no activity, so the
     * background-activity-start modes of ActivityOptions do not apply to it.
     */
    internal fun resultPendingIntent(sessionId: Int): PendingIntent =
        PendingIntentCompat.getBroadcast(appContext, sessionId, resultIntent(appContext), PendingIntent.FLAG_UPDATE_CURRENT, true)!!

    private fun resultSender(sessionId: Int): IntentSender = resultPendingIntent(sessionId).intentSender

    override fun exists(sessionId: Int): Boolean = installer.getSessionInfo(sessionId) != null

    override fun abandon(sessionId: Int) {
        abandonQuietly(sessionId)
        forget(sessionId)
    }

    override fun forget(sessionId: Int) {
        confirmations.remove(sessionId)
        if (read()?.sessionId == sessionId) clear()
    }

    fun rememberConfirmation(sessionId: Int, confirmation: Intent) {
        confirmations[sessionId] = confirmation
    }

    /** Android's confirmation screen for [sessionId], if this process received it. */
    fun confirmation(sessionId: Int): Intent? = confirmations[sessionId]

    private fun abandonQuietly(sessionId: Int) {
        try {
            installer.abandonSession(sessionId)
        } catch (e: SecurityException) {
            // Already finished, or not Nezh's: nothing to abandon.
        }
    }

    private fun read(): Record? {
        val id = prefs.getInt(KEY_SESSION, -1).takeIf { it >= 0 } ?: return null
        val phase = prefs.getString(KEY_PHASE, null)?.let { name -> Phase.entries.firstOrNull { it.name == name } } ?: return null
        return Record(id, phase)
    }

    // Synchronous: the record must be on disk before the step it describes.
    private fun write(record: Record) {
        prefs.edit(commit = true) {
            putInt(KEY_SESSION, record.sessionId)
            putString(KEY_PHASE, record.phase.name)
        }
    }

    private fun clear() {
        prefs.edit(commit = true) { clear() }
    }

    private companion object {
        const val PREFS_NAME = "update-install"
        const val KEY_SESSION = "session_id"
        const val KEY_PHASE = "phase"
    }
}

/** A session's result as Android broadcasts it. */
data class ReceivedInstallResult(val sessionId: Int, val result: InstallResult, val confirmation: Intent?)

/** Reads PackageInstaller's status broadcast; null if it carries no session. */
fun readInstallResult(intent: Intent): ReceivedInstallResult? {
    val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1).takeIf { it >= 0 } ?: return null
    val result = installResultOf(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
    val confirmation = if (result == InstallResult.PENDING_USER_ACTION) {
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
    } else {
        null
    }
    return ReceivedInstallResult(sessionId, result, confirmation)
}

/**
 * Receives Android's results for Nezh's sessions. Not exported: only the PendingIntent Nezh gave
 * to PackageInstaller reaches it. It starts nothing itself (a receiver may not start activities
 * while Nezh is in the background): the confirmation screen is kept and opened by a visible
 * Nezh (MainActivity), at once or when the user asks.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val received = readInstallResult(intent) ?: return
        val app = context.applicationContext as NezhApplication
        received.confirmation?.let { app.sessionInstaller.rememberConfirmation(received.sessionId, it) }
        app.updates.onInstallResult(received.sessionId, received.result, confirmationAvailable = received.confirmation != null)
    }
}
