package com.nezhlabs.nezh.castgateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** H3 (2026-12-23): the export's content and its order after the lines still queued. */
class CastDiagnosticsExportFileTest {

    @get:Rule
    val temp = TemporaryFolder()

    private var tick = 0L

    @Test
    fun theExportIsTheHeaderThenThePreviousPartThenTheCurrentOneUnchanged() {
        val dir = temp.newFolder()
        File(dir, CastDiagnosticsLog.PREVIOUS).writeText("old 1\nold 2\n")
        File(dir, CastDiagnosticsLog.CURRENT).writeText("new 1\nnew 2 [cut]\n")
        val out = ByteArrayOutputStream()
        val lines = CastDiagnosticsLog.exportTo(dir, out, "# header")
        assertEquals(4, lines)
        assertEquals("# header\nold 1\nold 2\nnew 1\nnew 2 [cut]\n", out.toString("UTF-8"))
    }

    @Test
    fun missingPartsAreSkippedAndAnEmptyLogGivesTheHeaderAlone() {
        val dir = temp.newFolder()
        val out = ByteArrayOutputStream()
        assertEquals(0, CastDiagnosticsLog.exportTo(File(dir, "absent"), out, "# header"))
        assertEquals("# header\n", out.toString("UTF-8"))
        File(dir, CastDiagnosticsLog.CURRENT).writeText("only\n")
        val second = ByteArrayOutputStream()
        assertEquals(1, CastDiagnosticsLog.exportTo(dir, second, "# h"))
        assertEquals("# h\nonly\n", second.toString("UTF-8"))
    }

    @Test
    fun anExportQueuedAfterLinesSeesThemAllInOrder() {
        val dir = temp.newFolder()
        val writer = Executors.newSingleThreadExecutor()
        val gate = CountDownLatch(1)
        // The writer is busy: the lines below wait in its queue.
        writer.execute { gate.await(5, TimeUnit.SECONDS) }
        val log = CastDiagnosticsLog(dir, wallClock = { 1_766_400_000_000L }, elapsed = { ++tick }, writer = writer, pid = 7)
        log.append(android.util.Log.INFO, "first")
        log.append(android.util.Log.INFO, "second")
        log.append(android.util.Log.INFO, "incident marked by the user: gen=none")
        val seen = ArrayList<String>()
        val done = CountDownLatch(1)
        log.afterPending {
            val out = ByteArrayOutputStream()
            CastDiagnosticsLog.exportTo(dir, out, "# h")
            seen += out.toString("UTF-8").lines().filter { it.isNotEmpty() }
            done.countDown()
        }
        gate.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        writer.shutdown()
        assertEquals(4, seen.size)
        assertTrue(seen[1], seen[1].endsWith(" first"))
        assertTrue(seen[2], seen[2].endsWith(" second"))
        assertTrue(seen[3], seen[3].endsWith(" incident marked by the user: gen=none"))
    }

    @Test
    fun theExportFileNameIsDatedAndPlain() {
        val name = CastDiagnosticsExport.fileName(0L)
        assertTrue(name, name.matches(Regex("""nezh-cast-diagnostics-\d{8}-\d{6}\.txt""")))
    }
}
