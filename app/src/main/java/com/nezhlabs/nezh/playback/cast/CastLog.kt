package com.nezhlabs.nezh.playback.cast

import android.util.Log

/**
 * Nezh Cast's diagnostic lines (tag `NezhCast`), from any thread. Each line goes to Logcat exactly as
 * before. A Debug build also hands it to [copy] (the Debug Cast gateway sets it: a persistent
 * diagnostics file, stage7-incident-investigation.md point 8); Release never sets it, so there
 * nothing else happens. A failing copy never reaches the caller.
 */
internal object CastLog {
    const val TAG = "NezhCast"

    /** A copy of every line, with its `android.util.Log` priority; null: Logcat only. */
    @Volatile
    var copy: ((priority: Int, message: String) -> Unit)? = null

    fun i(message: String) = line(Log.INFO, message)

    fun w(message: String) = line(Log.WARN, message)

    fun e(message: String) = line(Log.ERROR, message)

    private fun line(priority: Int, message: String) {
        // JVM tests have no Logcat (android.jar stubs throw).
        runCatching { Log.println(priority, TAG, message) }
        copy?.let { target -> runCatching { target(priority, message) } }
    }
}
