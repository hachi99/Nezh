package com.nezhlabs.nezh.castgateway

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.castspike.SpikeSupport
import com.nezhlabs.nezh.playback.cast.CastLog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Point 8 (Debug): once the gateway exists (the user's first request for Cast), every `NezhCast`
 * line also lands in the app's private `files/cast-diagnostics/`, scrubbed, written off the caller's
 * thread, with no writer thread left once idle.
 */
@RunWith(AndroidJUnit4::class)
class CastDiagnosticsFileTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.filesDir, CastDiagnosticsLog.DIRECTORY)

    private fun kept(): List<String> = listOf(CastDiagnosticsLog.PREVIOUS, CastDiagnosticsLog.CURRENT)
        .flatMap { File(dir, it).takeIf(File::exists)?.readLines().orEmpty() }

    @Test
    fun aNezhCastLineIsKeptInThePrivateFileScrubbed() {
        SpikeSupport.onMain { CastGateway.of(context) }
        assertNotNull("the gateway keeps a copy", CastLog.copy)
        val probe = "probe-${SystemClock.elapsedRealtime()}"
        // From the main thread, as the gateway's own lines come: it must not write there.
        SpikeSupport.onMain { CastLog.i("$probe url=http://10.0.2.16:41231/m/q7GZsxAb id=nezh:e1:3") }
        assertTrue("written", SpikeSupport.await(5_000) { kept().any { probe in it } })
        val line = kept().last { probe in it }
        assertTrue(line, line.contains("url=<uri> id=nezh:<id>") && line.contains(" I [main] "))
        assertFalse(line, line.contains("10.0.2.16") || line.contains("q7GZsx"))
        // Bounded: never more than the two parts.
        assertTrue(dir.listFiles()!!.all { it.name == CastDiagnosticsLog.CURRENT || it.name == CastDiagnosticsLog.PREVIOUS })
        assertTrue(dir.listFiles()!!.all { it.length() <= CastDiagnosticsLog.MAX_BYTES })
        // No writer thread once idle.
        assertTrue(
            "the writer thread ends",
            SpikeSupport.await(CastDiagnosticsLog.IDLE_MS + 3_000) { Thread.getAllStackTraces().keys.none { it.name == "NezhCastDiag" } },
        )
    }
}
