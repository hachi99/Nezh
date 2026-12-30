package com.nezhlabs.nezh.castgateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** Point 8: the Debug diagnostics file (CastDiagnosticsLog): content, rotation, order, bounds, privacy. */
class CastDiagnosticsLogTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val now = Executor { it.run() }
    private var tick = 0L

    private fun log(dir: File, maxBytes: Long = CastDiagnosticsLog.MAX_BYTES, writer: Executor = now, pid: Int = 4242) =
        CastDiagnosticsLog(dir, maxBytes, wallClock = { 1_766_400_000_000L }, elapsed = { ++tick }, writer = writer, pid = pid)

    private fun seqOf(line: String): Long = Regex(""" #(\d+) """).find(line)!!.groupValues[1].toLong()

    private fun files(dir: File) = dir.listFiles().orEmpty().map { it.name }.sorted()

    @Test
    fun aLineIsWrittenWithItsTimesNumberLevelAndThread() {
        val dir = temp.newFolder()
        val diag = log(dir)
        diag.append(android.util.Log.INFO, "session SessionView(phase=STARTED, code=null) gen=1")
        diag.append(android.util.Log.WARN, "no LAN address: SocketException")
        val lines = diag.readAll()
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}[+-]\d{4} e=1 p=4242 #1 I \[.+] session SessionView\(phase=STARTED, code=null\) gen=1""")))
        assertTrue(lines[1], lines[1].contains(" e=2 p=4242 #2 W ["))
        assertEquals(listOf(CastDiagnosticsLog.CURRENT), files(dir))
    }

    @Test
    fun atTheLimitTheCurrentPartBecomesThePreviousAndTheOldestIsDropped() {
        val dir = temp.newFolder()
        val diag = log(dir, maxBytes = 1_024)
        repeat(200) { diag.append(android.util.Log.INFO, "status line number $it with some text") }
        assertEquals(listOf(CastDiagnosticsLog.CURRENT, CastDiagnosticsLog.PREVIOUS), files(dir))
        dir.listFiles()!!.forEach { assertTrue("${it.name} ${it.length()}", it.length() <= 1_024) }
        val seqs = diag.readAll().map(::seqOf)
        assertEquals("oldest first, nothing out of order", seqs.sorted(), seqs)
        assertEquals("consecutive: nothing lost inside the kept parts", (seqs.first()..seqs.last()).toList(), seqs)
        assertEquals("the newest is kept", 200L, seqs.last())
        assertTrue("the oldest were dropped", seqs.first() > 1)
    }

    @Test
    fun itNeverGrowsPastTwoParts() {
        val dir = temp.newFolder()
        val diag = log(dir, maxBytes = 2_048)
        repeat(10_000) { diag.append(android.util.Log.INFO, "load seq=$it container=wav codec=lpcm receiverSupport=DOCUMENTED") }
        assertEquals(2, dir.listFiles()!!.size)
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 4_096)
    }

    @Test
    fun linesFromManyThreadsKeepOneOrderAndNoneIsLost() {
        val dir = temp.newFolder()
        val writer = CastDiagnosticsLog.idleEndingWriter()
        val diag = log(dir, maxBytes = 10L * 1024 * 1024, writer = writer)
        val threads = (0 until 8).map { t ->
            Thread { repeat(200) { i -> diag.append(android.util.Log.INFO, "thread=$t line=$i") } }
        }
        threads.forEach(Thread::start)
        threads.forEach(Thread::join)
        writer.shutdown()
        assertTrue(writer.awaitTermination(10, TimeUnit.SECONDS))
        val lines = diag.readAll()
        assertEquals(1_600, lines.size)
        assertEquals((1L..1_600L).toList(), lines.map(::seqOf))
        // Each thread's own lines in the order it wrote them.
        (0 until 8).forEach { t ->
            val mine = lines.filter { it.contains("thread=$t ") }.map { Regex("""line=(\d+)""").find(it)!!.groupValues[1].toInt() }
            assertEquals((0 until 200).toList(), mine)
        }
    }

    @Test
    fun theWriterThreadEndsWhenNoLineIsPending() {
        val writer = CastDiagnosticsLog.idleEndingWriter()
        val diag = log(temp.newFolder(), writer = writer)
        diag.append(android.util.Log.INFO, "one line")
        val deadline = System.currentTimeMillis() + CastDiagnosticsLog.IDLE_MS + 3_000
        while (writer.poolSize > 0 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals("no thread left", 0, writer.poolSize)
        assertEquals(1, diag.readAll().size)
    }

    @Test
    fun aFullQueueSkipsTheNumbersAndTheNextLineQueuedNamesThem() {
        var reject = 0
        val writer = Executor { if (reject-- > 0) throw RejectedExecutionException() else it.run() }
        val diag = log(temp.newFolder(), writer = writer)
        diag.append(android.util.Log.INFO, "line 1")
        reject = 3
        repeat(3) { diag.append(android.util.Log.INFO, "lost ${it + 2}") }
        diag.append(android.util.Log.INFO, "line 5")
        diag.append(android.util.Log.INFO, "line 6")
        val lines = diag.readAll()
        assertEquals(listOf(1L, 5L, 6L), lines.map(::seqOf))
        assertTrue(lines[1], lines[1].endsWith("line 5 [diagnostics: dropped #2-#4, queue full]"))
        assertFalse("told once", lines[2].contains("dropped"))
    }

    @Test
    fun aStalledWriterNeverBlocksTheCallerAndTheLossIsNamed() {
        val pool = CastDiagnosticsLog.idleEndingWriter(queueLines = 10)
        val release = java.util.concurrent.CountDownLatch(1)
        var first = true
        // The disk "stalls": the first line written waits until released.
        val writer = Executor { r ->
            val stall = first
            first = false
            pool.execute { if (stall) release.await(); r.run() }
        }
        val diag = log(temp.newFolder(), writer = writer)
        val began = System.nanoTime()
        repeat(100) { diag.append(android.util.Log.INFO, "burst $it") }
        val tookMs = (System.nanoTime() - began) / 1_000_000
        assertTrue("the caller was not held: $tookMs ms", tookMs < 500)
        release.countDown()
        // The queue drains; the next line queued carries the note.
        val deadline = System.currentTimeMillis() + 5_000
        while (pool.queue.isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        diag.append(android.util.Log.INFO, "after the stall")
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        val lines = diag.readAll()
        // One writing, ten queued, the rest dropped and named on the next line queued.
        assertEquals(12, lines.size)
        assertTrue(lines.last(), lines.last().endsWith("after the stall [diagnostics: dropped #12-#100, queue full]"))
    }

    @Test
    fun aLineCutByAKilledProcessIsEndedBeforeTheNextProcessWrites() {
        val dir = temp.newFolder()
        File(dir, CastDiagnosticsLog.CURRENT).writeText("2026-12-22T10:00:00.000-0600 e=5 p=100 #7 I [main] session Sess")
        val diag = log(dir, pid = 200)
        diag.append(android.util.Log.INFO, "diagnostics: persistent copy started pid=200")
        val lines = diag.readAll()
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].endsWith("session Sess [cut]"))
        assertTrue(lines[1], lines[1].contains(" p=200 #1 I ") && lines[1].endsWith("started pid=200"))
    }

    @Test
    fun aNewProcessKeepsTheEarlierLinesAndItsOwnAreToldApart() {
        val dir = temp.newFolder()
        val first = log(dir, pid = 100)
        repeat(3) { first.append(android.util.Log.INFO, "first process $it") }
        val second = log(dir, pid = 200)
        repeat(2) { second.append(android.util.Log.INFO, "second process $it") }
        val lines = second.readAll()
        assertEquals(5, lines.size)
        assertTrue(lines.take(3).all { " p=100 " in it } && lines.drop(3).all { " p=200 " in it })
        assertEquals(listOf(1L, 2L, 3L, 1L, 2L), lines.map(::seqOf))
    }

    @Test
    fun aRotationInterruptedAfterTheDeleteLeavesOnePartAndGoesOn() {
        val dir = temp.newFolder()
        // Killed between the delete and the rename: only a full current part.
        File(dir, CastDiagnosticsLog.CURRENT).writeText("x".repeat(1_020) + "\n")
        val diag = log(dir, maxBytes = 1_024)
        diag.append(android.util.Log.INFO, "after the interrupted rotation")
        assertEquals(listOf(CastDiagnosticsLog.CURRENT, CastDiagnosticsLog.PREVIOUS), files(dir))
        assertTrue(diag.readAll().last().endsWith("after the interrupted rotation"))
    }

    @Test
    fun aRotationInterruptedAfterTheRenameLeavesOnePartAndGoesOn() {
        val dir = temp.newFolder()
        // Killed after the rename, before the first write: only the previous part.
        File(dir, CastDiagnosticsLog.PREVIOUS).writeText("2026-12-22T10:00:00.000-0600 e=5 p=100 #9 I [main] old\n")
        val diag = log(dir, maxBytes = 1_024)
        diag.append(android.util.Log.INFO, "new")
        val lines = diag.readAll()
        assertEquals(2, lines.size)
        assertTrue(lines[0].endsWith(" old") && lines[1].endsWith(" new"))
    }

    @Test
    fun aVeryLongMessageIsCutSoOneLineNeverFillsAPart() {
        val diag = log(temp.newFolder(), maxBytes = 8_192)
        diag.append(android.util.Log.INFO, "y".repeat(100_000))
        val line = diag.readAll().single()
        assertTrue(line.length < CastDiagnosticsLog.MAX_MESSAGE_CHARS + 200)
    }

    @Test
    fun aPartlyWrittenFileIsStillReadable() {
        val dir = temp.newFolder()
        File(dir, CastDiagnosticsLog.PREVIOUS).writeText("2026-12-22T10:00:00.000-0600 e=1 p=1 #1 I [main] a\n")
        File(dir, CastDiagnosticsLog.CURRENT).writeText("2026-12-22T10:00:01.000-0600 e=2 p=1 #2 I [main] b\n2026-12-22T10:00:02.000-0600 e=3 p=1 #3 I [ma")
        val lines = log(dir).readAll()
        assertEquals(3, lines.size)
        assertTrue(lines[2].endsWith("[ma"))
    }

    @Test
    fun urlsAddressesTokensAndContentIdsNeverReachTheFile() {
        val diag = log(temp.newFolder())
        diag.append(
            android.util.Log.INFO,
            "Load url=http://192.168.1.20:41231/m/q7GZsx-Ab_9 uri=content://com.android.externalstorage.documents/tree/primary%3AMusic " +
                "id=nezh:6f1c-entry:12 host 10.0.2.16 path /m/AbCdEf0123",
        )
        val line = diag.readAll().single()
        listOf("192.168", "10.0.2.16", "q7GZsx", "content://", "primary", "6f1c", "AbCdEf0123").forEach {
            assertFalse("$it in: $line", line.contains(it))
        }
        assertTrue(line, line.contains("url=<uri>") && line.contains("uri=<uri>") && line.contains("id=nezh:<id>") && line.contains("host <ip>") && line.contains("/m/<token>"))
    }

    @Test
    fun ipv6AddressesStoragePathsAndDocumentIdsNeverReachTheFile() {
        val scrubbed = CastDiagnosticsLog.scrub(
            "bind fe80::a00:27ff:fe4e:66a1%wlan0 and ::1 and 2001:0db8:85a3:0000:0000:8a2e:0370:7334 " +
                "file /storage/emulated/0/Music/Song.flac doc primary:Music/Album/Song.flac vol 1A2B-3C4D:Music/x.mp3 data /data/user/0/x",
        )
        listOf("fe80", "a00:27ff", "::1", "2001", "8a2e", "emulated", "Song", "Album", "1A2B", "user/0").forEach {
            assertFalse("$it in: $scrubbed", scrubbed.contains(it))
        }
        assertTrue(scrubbed, scrubbed.contains("bind <ip> and <ip> and <ip>") && scrubbed.contains("file <path>") && scrubbed.contains("doc <doc>") && scrubbed.contains("vol <doc>"))
    }

    @Test
    fun ordinaryDiagnosticLinesAreKeptAsTheyAre() {
        val status = "status t=157952353 gen=4 source=sdk-update sdk[state=5 idle=0 pos=0 dur=-1 rate=1.0 media=present] nezh[seq=1 state=LOADING idle=NONE pos=0 dur=n/a rate=1.0]"
        assertEquals(status, CastDiagnosticsLog.scrub(status))
        val http = "http #3 GET range=bytes=65052- status=206 bytes=254370 ms=2 concurrent=1 type=audio/mpeg length=254370 complete=true track=seq1"
        assertEquals(http, CastDiagnosticsLog.scrub(http))
        listOf(
            "session SessionView(phase=STARTED, code=null) gen=1",
            "discrepancy t=25000 sdk-resumed after EndSession gen=4 sent t=20000 (5000 ms before); sdk gen now=5",
            "load seq=3 container=wav codec=lpcm sampleRate=44100 channels=2 bits=16 castMime=audio/wav receiverSupport=DOCUMENTED mime=audio/wav",
            "sent t=305923 Load gen=1 seq=0 startMs=117 autoplay=true",
        ).forEach { assertEquals(it, CastDiagnosticsLog.scrub(it)) }
    }
}
