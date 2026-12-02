package com.hachicorp.nezh.playback

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.NezhApplication
import org.junit.runner.Description
import org.junit.runner.notification.RunListener

/**
 * Every instrumented test starts with no playback session: the playback service is stopped (so it
 * cannot save anything more) and the saved session is deleted. Without this, a session saved by one
 * test would be restored into the next one. Registered for all tests in build.gradle.kts
 * (testInstrumentationRunnerArguments "listener"); it runs before each test's rules and @Before.
 */
class PlaybackSessionIsolation : RunListener() {
    override fun testStarted(description: Description) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        if (!PlaybackServiceControl.stop(context)) {
            Log.w(TAG, "PlaybackService still running before ${description.displayName}: a controller is still connected")
        }
        (context.applicationContext as NezhApplication).playbackSession.clear()
    }

    private companion object {
        const val TAG = "PlaybackSessionIsolation"
    }
}

/** Starting and stopping the real playback service from tests. */
object PlaybackServiceControl {
    /** Stops PlaybackService and waits until it is destroyed; false if it is still running after [timeoutMs]. */
    fun stop(context: Context, timeoutMs: Long = 10_000): Boolean {
        context.stopService(Intent(context, PlaybackService::class.java))
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (isRunning(context)) {
            if (SystemClock.elapsedRealtime() > deadline) return false
            SystemClock.sleep(50)
        }
        return true
    }

    @Suppress("DEPRECATION") // Still returns the caller's own services, which is all this needs.
    fun isRunning(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java)
        return manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == PlaybackService::class.java.name }
    }
}
