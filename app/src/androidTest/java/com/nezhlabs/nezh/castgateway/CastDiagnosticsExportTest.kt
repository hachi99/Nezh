package com.nezhlabs.nezh.castgateway

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.castspike.SpikeSupport
import com.nezhlabs.nezh.playback.cast.CastLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * H3 (2026-12-23): «Export Cast diagnostics» and «Mark a Cast incident». The export goes to a file
 * the user picked (here a file URI), after every line already queued; a failed write says so; a
 * cancelled picker closes the screen; both work with no cast session.
 */
@RunWith(AndroidJUnit4::class)
class CastDiagnosticsExportTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.filesDir, CastDiagnosticsLog.DIRECTORY)

    private fun kept(): List<String> = listOf(CastDiagnosticsLog.PREVIOUS, CastDiagnosticsLog.CURRENT)
        .flatMap { File(dir, it).takeIf(File::exists)?.readLines().orEmpty() }

    @Test
    fun theExportHasTheHeaderAndEveryKeptLineUpToTheLastOneLoggedInOrder() {
        CastGateway.ensureDiagnostics(context)
        val probe = "export-probe-${SystemClock.elapsedRealtime()}"
        CastLog.i("$probe a")
        CastLog.i("$probe b")
        val target = File(context.cacheDir, "export-test.txt")
        // Longer than the export: "wt" must leave none of it.
        target.writeText("x".repeat(2_000_000))
        val lines = CastDiagnosticsExport.export(context, Uri.fromFile(target))
        assertNotNull(lines)
        val text = target.readLines()
        assertTrue(text.first(), text.first().startsWith("# Nezh Cast diagnostics, exported "))
        assertEquals(lines!! + 1, text.size)
        assertTrue(text.none { it.startsWith("xxxx") })
        val a = text.indexOfFirst { it.endsWith("$probe a") }
        val b = text.indexOfFirst { it.endsWith("$probe b") }
        assertTrue("both lines, in order: $a $b", a in 1 until b)
        // The export reads; it never changes what is kept.
        assertTrue(kept().any { it.endsWith("$probe b") })
        target.delete()
    }

    @Test
    fun aFailedWriteReturnsNullAndIsLoggedWithoutTheUri() {
        CastGateway.ensureDiagnostics(context)
        val uri = Uri.parse("content://com.nezhlabs.nezh.debug.no-such-provider/secret-name.txt")
        assertNull(CastDiagnosticsExport.export(context, uri))
        assertTrue(
            SpikeSupport.await(5_000) { kept().any { it.contains("diagnostics export failed: ") } },
        )
        assertTrue(kept().none { it.contains("secret-name") })
    }

    @Test
    fun anIncidentMarkIsOneLineWithTheGatewaysStateEvenWithNoSession() {
        CastGateway.ensureDiagnostics(context)
        val before = kept().count { it.contains("incident marked by the user:") }
        CastDiagnosticsExport.markIncident()
        assertTrue(SpikeSupport.await(5_000) { kept().count { it.contains("incident marked by the user:") } == before + 1 })
        val line = kept().last { it.contains("incident marked by the user:") }
        assertTrue(line, line.contains("gen=none"))
    }

    @Test
    fun theMarkShortcutWritesTheLineAndClosesTheScreen() {
        val monitor = instrumentation.addMonitor(NezhCastDiagnosticsActivity::class.java.name, null, false)
        val before = kept().count { it.contains("incident marked by the user:") }
        context.startActivity(
            Intent(NezhCastDiagnosticsActivity.ACTION_MARK)
                .setClassName(context, NezhCastDiagnosticsActivity::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val activity: Activity = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10_000)) { "not started" }
        assertTrue("it closes itself", SpikeSupport.await(10_000) { activity.isFinishing || activity.isDestroyed })
        assertTrue(SpikeSupport.await(5_000) { kept().count { it.contains("incident marked by the user:") } == before + 1 })
        instrumentation.removeMonitor(monitor)
    }

    @Test
    fun aCancelledPickerClosesTheScreenAndWritesNothing() {
        val monitor: Instrumentation.ActivityMonitor = instrumentation.addMonitor(NezhCastDiagnosticsActivity::class.java.name, null, false)
        context.startActivity(
            Intent(NezhCastDiagnosticsActivity.ACTION_EXPORT)
                .setClassName(context, NezhCastDiagnosticsActivity::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val activity: Activity = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10_000)) { "not started" }
        // The system's document picker is in front; Back cancels it.
        assertTrue(
            "the picker opened",
            SpikeSupport.await(15_000) { SpikeSupport.shell("dumpsys activity activities").contains("documentsui") },
        )
        SystemClock.sleep(1_500)
        // Back until the picker is gone, as a user would: on API 23 the first one closes its drawer.
        var backs = 0
        while (backs < 4 && !(activity.isFinishing || activity.isDestroyed)) {
            instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            backs++
            SpikeSupport.await(3_000) { activity.isFinishing || activity.isDestroyed }
        }
        assertTrue("it closes itself (after $backs Back)", SpikeSupport.await(5_000) { activity.isFinishing || activity.isDestroyed })
        instrumentation.removeMonitor(monitor)
    }
}
