package com.nezhlabs.nezh.playback

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.NezhApplication
import org.junit.runner.Description
import org.junit.runner.notification.RunListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Every instrumented test starts with no playback session: the playback service is stopped (so it
 * cannot save anything more) and the saved session is deleted. Without this, a session saved by one
 * test would be restored into the next one. Registered for all tests in build.gradle.kts
 * (testInstrumentationRunnerArguments "listener"); it runs before each test's rules and @Before, on
 * the test thread.
 *
 * A service that cannot be stopped, or that starts again right after the stop, is reported as a
 * failure (JUnit records a listener's exception as a "test mechanism" failure; the run goes on), not
 * only logged: the test would otherwise run on the earlier test's service and state. In the second
 * case the service is stopped once more first, so the test does not inherit it.
 */
class PlaybackSessionIsolation : RunListener() {
    override fun testStarted(description: Description) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val problem = stopService(context)
        (context.applicationContext as NezhApplication).playbackSession.clear()
        if (problem != null) {
            Log.e(TAG, "PlaybackService not isolated before ${description.displayName}: $problem")
            throw IllegalStateException("PlaybackService not isolated before ${description.displayName}: $problem")
        }
    }

    /** Null when the service is stopped and stays stopped; else what went wrong. */
    private fun stopService(context: Context): String? {
        if (!PlaybackServiceControl.stop(context)) {
            return "still running 10 s after the stop (a client is still bound, or it was started again)"
        }
        // An update already queued on the main thread (a late cover, say) may start it again.
        if (PlaybackServiceControl.stoppedAfterPendingWork(context)) return null
        val stoppedAgain = PlaybackServiceControl.stop(context)
        return "started again after the stop; " + if (stoppedAgain) "stopped again" else "still running"
    }

    private companion object {
        const val TAG = "PlaybackSessionIsolation"
    }
}

/** Starting and stopping the real playback service from tests. Call it from the test thread. */
object PlaybackServiceControl {
    /**
     * Stops PlaybackService and waits until it is destroyed; false if it is still running after [timeoutMs].
     *
     * Order: the main thread first runs what is already queued there (controller releases, Media3's
     * notification updates, which may start the service again); then the stop is sent from the main
     * thread, where Media3 calls startForegroundService and startForeground together, so it can never
     * land between them.
     */
    fun stop(context: Context, timeoutMs: Long = 10_000): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper()) { "PlaybackServiceControl.stop runs on the test thread" }
        settle()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { context.stopService(Intent(context, PlaybackService::class.java)) }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (isRunning(context)) {
            if (SystemClock.elapsedRealtime() > deadline) return false
            SystemClock.sleep(50)
        }
        return true
    }

    /**
     * After [stop]: lets the main thread run what reached it meanwhile, then tells whether the service
     * is still stopped. Work that arrives later still is not covered (one barrier, not a guarantee).
     */
    fun stoppedAfterPendingWork(context: Context): Boolean {
        settle()
        return !isRunning(context)
    }

    /**
     * Lets queued work run out, from the test thread: the main thread, then the player thread
     * ("NezhPlayback", whose events make Media3 post notification updates to the main thread), then
     * the main thread again; twice, for what the first round queued. Work that is not queued yet
     * (a cover still loading) is not covered: this orders the stop, it guarantees nothing more.
     */
    private fun settle() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        repeat(2) {
            instrumentation.waitForIdleSync()
            playerThreadBarrier()
            instrumentation.waitForIdleSync()
        }
    }

    /** Waits (at most 5 s) until the player thread has run what was queued before; nothing without that thread. */
    private fun playerThreadBarrier() {
        val thread = Thread.getAllStackTraces().keys.firstOrNull { it.name == "NezhPlayback" && it.isAlive } as? HandlerThread ?: return
        val looper = thread.looper ?: return
        val done = CountDownLatch(1)
        if (!Handler(looper).post { done.countDown() }) return // The thread is quitting.
        if (!done.await(5, TimeUnit.SECONDS)) Log.w("PlaybackSessionIsolation", "player thread barrier not reached in 5 s")
    }

    @Suppress("DEPRECATION") // Still returns the caller's own services, which is all this needs.
    fun isRunning(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java)
        return manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == PlaybackService::class.java.name }
    }
}
