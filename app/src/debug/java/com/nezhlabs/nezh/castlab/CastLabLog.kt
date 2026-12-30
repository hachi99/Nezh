package com.nezhlabs.nezh.castlab

import android.os.Looper
import android.util.Log
import com.google.android.gms.cast.MediaError
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * EXPERIMENTAL (Cast lab, debug builds only). Diagnostic log, tag `NezhCast`. Every line carries
 * the lab session id. Tracks appear only as [anon] ids (a salted hash, different in each lab
 * session): never URIs, paths, names, titles or tokens.
 */
internal object CastLabLog {
    const val TAG = "NezhCast"

    private val random = SecureRandom()
    private var salt = newSalt()

    /** Changes with each lab session (CastLabController), so ids cannot be linked across sessions. */
    var sessionId: String = newId()
        private set

    fun newSession() {
        sessionId = newId()
        salt = newSalt()
    }

    fun i(message: String) {
        Log.i(TAG, "[$sessionId] $message")
    }

    fun w(message: String, error: Throwable? = null) {
        // The class name only: messages of some exceptions include URIs.
        Log.w(TAG, "[$sessionId] $message${error?.let { " (${it.javaClass.simpleName})" } ?: ""}")
    }

    /** An anonymous id for a track id, stable within this lab session. */
    fun anon(trackId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest((salt + trackId).toByteArray())
        return digest.take(4).joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xFF) }
    }

    /**
     * A receiver's MediaError for the log: type, reason and detailed code (MediaError.DetailedErrorCode,
     * e.g. 102 MEDIA_DECODE, 104 MEDIA_SRC_NOT_SUPPORTED). Never its custom data.
     */
    fun mediaError(error: MediaError?): String =
        if (error == null) "mediaError=none"
        else "mediaError type=${error.type} reason=${error.reason ?: "-"} detailedCode=${error.detailedErrorCode ?: "-"}"

    /** Used Java heap, in KB, at a checkpoint. */
    fun memory(): String {
        val rt = Runtime.getRuntime()
        return "heapUsedKb=${(rt.totalMemory() - rt.freeMemory()) / 1024} heapMaxKb=${rt.maxMemory() / 1024}"
    }

    fun looperName(looper: Looper?): String = when {
        looper == null -> "none"
        looper == Looper.getMainLooper() -> "main"
        else -> looper.thread.name
    }

    private fun newId(): String = String.format(Locale.ROOT, "%06x", random.nextInt(0x1000000))
    private fun newSalt(): String = String.format(Locale.ROOT, "%016x", random.nextLong())
}
