package com.nezhlabs.nezh.castlab

import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * EXPERIMENTAL Cast lab (debug builds): the lab opened and closed without any receiver, as on a
 * phone with no Chromecast around, or with Google Play services missing or too old. It must start
 * (or say Cast is unavailable) without failing, find nothing, and leave nothing of its own running.
 * `adb logcat -s NezhCastLifecycle` shows what stays in the process afterwards (the Cast SDK's own).
 */
@RunWith(AndroidJUnit4::class)
class CastLabLifecycleTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun theLabOpensAndClosesWithoutAReceiverAndLeavesNothingOfItsOwn() {
        val before = threadNames()
        val began = SystemClock.elapsedRealtime()
        val scenario = ActivityScenario.launch(CastLabActivity::class.java)
        val controller = onMain { CastLab.controller }
        assertNotNull(controller)
        // Cast ready, or the reason it is not (Play services missing or too old): never neither.
        assertTrue("Cast neither ready nor failed", await(30_000) { controller!!.states.value.let { it.castReady || it.lastError != null } })
        val state = controller!!.states.value
        Log.i(TAG, "api ${android.os.Build.VERSION.SDK_INT} gms=${gms()} castReady=${state.castReady} error=${state.lastError ?: "-"} " +
            "afterMs=${SystemClock.elapsedRealtime() - began} routes=${state.routes.size} session=${state.session}")
        assertFalse("no server without a session", state.serverRunning)
        assertEquals("no session without a receiver", "none", state.session)
        val open = threadNames()
        Log.i(TAG, "threads while open, new: ${grouped(open - before)}")
        Log.i(TAG, "wake locks while open: ${wakeLocks().ifEmpty { listOf("none") }}")

        scenario.close()
        assertTrue("the lab ends with its screen", await(5_000) { CastLab.controller == null })
        assertTrue("no thread of the lab left", await(5_000) { threadNames().none { it.startsWith("NezhCast") } })
        SystemClock.sleep(2_000)
        val after = threadNames()
        Log.i(TAG, "threads after closing, left over from before opening: ${grouped(after - before)}")
        assertEquals("no wake lock held by Nezh after closing", emptyList<String>(), wakeLocks())
        Log.i(TAG, "scheduled jobs of the app after closing: ${shell("dumpsys jobscheduler").lines().filter { context.packageName in it && "JOB #" in it }.map { it.trim() }.ifEmpty { listOf("none") }}")
        Log.i(TAG, "alarms of the app after closing: ${shell("dumpsys alarm").lines().filter { context.packageName in it && ("RTC" in it || "ELAPSED" in it) }.map { it.trim() }.ifEmpty { listOf("none") }}")
    }

    @Test
    fun aRotationKeepsTheLabAndClosingEndsIt() {
        val scenario = ActivityScenario.launch(CastLabActivity::class.java)
        val first = onMain { CastLab.controller }
        assertNotNull(first)
        scenario.recreate()
        assertSame("a recreation keeps the lab", first, onMain { CastLab.controller })
        scenario.close()
        assertTrue(await(5_000) { CastLab.controller == null })
        // A new screen is a new lab.
        ActivityScenario.launch(CastLabActivity::class.java).use {
            val second = onMain { CastLab.controller }
            assertNotNull(second)
            assertTrue(second !== first)
        }
        assertTrue(await(5_000) { CastLab.controller == null })
        assertNull(onMain { CastLab.controller })
    }

    // --- Helpers ----------------------------------------------------------------------------------

    private fun threadNames(): List<String> = Thread.getAllStackTraces().keys.filter { it.isAlive }.map { it.name }

    /** Names without numbers ("pool-3-thread-1" → "pool-#-thread-#"), counted. */
    private fun grouped(names: List<String>): String =
        names.groupingBy { it.replace(Regex("[0-9]+"), "#") }.eachCount().entries.sortedBy { it.key }.joinToString { "${it.key}×${it.value}" }.ifEmpty { "none" }

    private operator fun List<String>.minus(other: List<String>): List<String> {
        val left = other.toMutableList()
        return filter { !left.remove(it) }
    }

    private fun wakeLocks(): List<String> = shell("dumpsys power").lines()
        .filter { "WAKE_LOCK" in it && "uid=${Process.myUid()}" in it }.map { it.trim() }

    private fun gms(): String = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo("com.google.android.gms", 0).let { "${it.versionName}${if (it.applicationInfo?.enabled == false) " (disabled)" else ""}" }
    } catch (e: Exception) {
        "absent"
    }

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onMain(condition)) return true
            SystemClock.sleep(50)
        }
        return false
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private companion object {
        const val TAG = "NezhCastLifecycle"
    }
}
