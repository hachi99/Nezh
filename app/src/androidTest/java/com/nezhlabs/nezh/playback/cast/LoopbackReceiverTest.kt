package com.nezhlabs.nezh.playback.cast

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.TestTreeProvider
import com.nezhlabs.nezh.playback.buildNezhPlayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Cast delivery (debug builds run it: plain HTTP to 127.0.0.1 is allowed there only): the server as a receiver would use it, with Nezh's own
 * player (Media3, [buildNezhPlayer]) standing in for the receiver over loopback. Files come through
 * SAF (the test provider), as a library's do.
 *
 * What this proves: the server hands out the file the way an HTTP player needs (whole, ranges,
 * seeks, clients that leave, stopping) and Android's decoders play the bytes it serves. What it does
 * not: that a Cast receiver plays a format. That is [castFormat]'s verdict, from Google's list, and
 * only a receiver test can confirm it. `adb logcat -s NezhCastLoopback` shows the three per file.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class LoopbackReceiverTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "c")
    private val logs = ArrayList<String>()
    // IPv4 as the lab's (getLoopbackAddress() is ::1 on API 37, which a URL needs in brackets).
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val server = CastMediaServer(loopback) { line -> synchronized(logs) { logs += line } }
    private val opened = AtomicInteger()
    private val closed = AtomicInteger()
    private val players = ArrayList<ExoPlayer>()

    private fun uri(path: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, path)

    @Before
    fun setUp() {
        val tree = FIXTURES.map { "c/$it|-|1|formats/$it" } + "c/$TONE|-|1|codecs/$TONE"
        resolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, tree.joinToString("\n"), null)
        server.start()
    }

    @After
    fun tearDown() {
        onMain { players.forEach { it.release() } }
        server.stop()
        resolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    // --- Each format: served whole and played to the end -----------------------------------------

    @Test
    fun eachFormatIsServedAndPlayedToTheEndByNezhsDecoders() {
        val failures = ArrayList<String>()
        for (fixture in FIXTURES) {
            val format = formatOf(fixture)
            val expected = VERDICTS.getValue(fixture)
            if (format.mimeType != expected.first || format.receiver != expected.second) failures += "$fixture: policy ${format.mimeType}/${format.receiver}, expected $expected"
            val mime = format.mimeType ?: "application/octet-stream"
            val first = synchronized(logs) { logs.size }
            var decoder = "-"
            val player = player(server.register(served(fixture, mime))) { decoder = it }
            val ready = await(10_000) { player.playbackState == Player.STATE_READY || player.playerError != null }
            // Without a renderer for its track the player still runs to the end, silently: playing
            // means an audio renderer took the track.
            val audible = onMain { player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) }
            onMain { player.playbackParameters = PlaybackParameters(8f); player.play() }
            val ended = ready && await(15_000) { player.playbackState == Player.STATE_ENDED || player.playerError != null }
            val error = onMain { player.playerError }
            val plays = ended && error == null && audible
            onMain { player.release() }
            val requests = awaitRequestsDone(first)
            val serverOk = requests.isNotEmpty() && requests.all { "status=200" in it || "status=206" in it } && requests.any { "type=$mime" in it }
            Log.i(TAG, "| $fixture | api ${Build.VERSION.SDK_INT} | server ${if (serverOk) "ok" else "FAIL"} (${requests.size} requests) | " +
                "android ${if (plays) "plays" else "no: ${error?.errorCodeName ?: if (audible) "timeout" else "no audio renderer"}"} decoder=$decoder | cast ${format.logText()} |")
            if (!serverOk) failures += "$fixture: server ${requests.joinToString(" / ")}"
            // FLAC has an Android decoder from API 27 (as FormatCompatibilityTest); below, recorded only.
            val androidMustPlay = fixture.endsWith(".flac").not() || Build.VERSION.SDK_INT >= 27
            if (androidMustPlay && !plays) failures += "$fixture: Nezh's player did not play it over HTTP (${error?.errorCodeName ?: if (audible) "timeout" else "no audio renderer"})"
        }
        assertEquals("every opened file closed", opened.get(), closed.get())
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // --- Seek: a range from the server, playback from there ---------------------------------------

    @Test
    fun aSeekBeyondWhatIsLoadedAsksForARangeAndPlaysFromThere() {
        // Slow delivery: the seek target is not loaded yet, so the player must ask for a range.
        val fixtures = listOf("mp3_cbr_tagged.mp3", "alac_16_44k_stereo.m4a") + if (Build.VERSION.SDK_INT >= 27) listOf("flac_tagged.flac") else emptyList()
        for (fixture in fixtures) {
            val first = synchronized(logs) { logs.size }
            val player = player(server.register(served(fixture, formatOf(fixture).mimeType!!, slowChunk = 4 * 1024)))
            assertTrue(fixture, await(10_000) { player.playbackState == Player.STATE_READY })
            val target = onMain { player.duration } * 3 / 4
            onMain { player.seekTo(target) }
            assertTrue("$fixture ready after the seek", await(10_000) { player.playbackState == Player.STATE_READY || player.playerError != null })
            assertEquals(fixture, null, onMain { player.playerError })
            val position = onMain { player.currentPosition }
            assertTrue("$fixture at $position, sought $target", abs(position - target) < 1_000)
            onMain { player.playbackParameters = PlaybackParameters(4f); player.play() }
            assertTrue("$fixture plays to the end after the seek", await(15_000) { player.playbackState == Player.STATE_ENDED || player.playerError != null } && onMain { player.playerError } == null)
            onMain { player.release() }
            val requests = awaitRequestsDone(first)
            Log.i(TAG, "seek $fixture api ${Build.VERSION.SDK_INT}: ${requests.joinToString(" / ") { it.substringBefore(" concurrent=") }}")
            // The only FLAC fixture is 4.5 KB (near silence): the player has the whole file before it is
            // ready, so its seek needs no range (measured on API 37). Position and playback still count.
            if (fixture.endsWith(".flac")) continue
            assertTrue("$fixture: a range from beyond the start: $requests", requests.any { Regex("range=bytes=([1-9][0-9]*)-").containsMatchIn(it) && "status=206" in it })
        }
        assertEquals("every opened file closed", opened.get(), closed.get())
    }

    // --- A client that goes away, a server that stops ---------------------------------------------

    @Test
    fun aPlayerThatLeavesMidwayLeavesNoFileOpen() {
        val player = player(server.register(served("mp3_cbr_tagged.mp3", "audio/mpeg", slowChunk = 4 * 1024)))
        assertTrue(await(10_000) { player.playbackState == Player.STATE_READY })
        onMain { player.release() }
        val requests = awaitRequestsDone(0)
        assertTrue(requests.toString(), requests.any { "complete=false" in it && "client disconnected" in it })
        assertEquals("every opened file closed", opened.get(), closed.get())
        assertTrue(opened.get() > 0)
    }

    @Test
    fun stoppingTheServerMidTransferEndsTheTransferItsThreadsAndItsPort() {
        val port = server.port
        val player = player(server.register(served("mp3_cbr_tagged.mp3", "audio/mpeg", slowChunk = 4 * 1024)))
        assertTrue(await(10_000) { player.playbackState == Player.STATE_READY })
        server.stop()
        assertTrue("every opened file closed", await(5_000) { opened.get() == closed.get() })
        val left = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name.startsWith("NezhCast") }
        assertTrue("server threads left: ${left.map { it.name }}", left.isEmpty())
        assertTrue("the port no longer answers", try {
            Socket(loopback, port).close()
            false
        } catch (e: ConnectException) {
            true
        })
        synchronized(logs) { assertTrue(logs.toString(), logs.any { it.startsWith("http server stopped") && "workersStopped=true" in it }) }
    }

    @Test
    fun aRevokedTrackIsAnErrorForThePlayer() {
        val path = server.register(served("mp3_cbr_tagged.mp3", "audio/mpeg"))
        server.revokeAll()
        val player = player(path)
        assertTrue(await(10_000) { player.playerError != null })
        assertEquals(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, onMain { player.playerError!!.errorCode })
        synchronized(logs) { assertTrue(logs.toString(), logs.any { "status=404" in it && "unknown resource" in it }) }
        assertEquals("nothing was opened", 0, opened.get())
    }

    // --- Helpers ----------------------------------------------------------------------------------

    /** The policy's verdict for [fixture], from its first bytes and Android's extractor, as the lab judges it. */
    private fun formatOf(fixture: String): CastFormat {
        val head = SafOpenedMedia.open(resolver, uri("c/$fixture")).use { readHead(it.input) }
        return castFormat(head, audioStreams(context, uri("c/$fixture")).first)
    }

    // --- D4 diagnostics: a WAV under stress (stage7-incident-investigation.md, "D4 investigation") --
    // On `cine` the stalled WAV loads had the whole file in one complete request; these check the
    // delivery side under slow, interrupted, abandoned and unread transfers, and recovery after them.

    @Test
    fun d4_aWavServedSlowerThanItPlaysBuffersThenPlaysToTheEnd() {
        // 4 KB every 50 ms (about 80 KB/s) is under PCM 16-bit stereo's 176 KB/s: the player must wait.
        val first = synchronized(logs) { logs.size }
        val player = player(server.register(served(WAV, "audio/wav", slowChunk = 4 * 1024)))
        assertTrue("ready", await(20_000) { player.playbackState == Player.STATE_READY || player.playerError != null })
        onMain { player.play() }
        var buffered = false
        val ended = await(40_000) {
            if (player.playbackState == Player.STATE_BUFFERING) buffered = true
            player.playbackState == Player.STATE_ENDED || player.playerError != null
        }
        val error = onMain { player.playerError }
        onMain { player.release() }
        val requests = awaitRequestsDone(first)
        Log.i(TAG, "d4 slow wav: ended=$ended buffered=$buffered error=${error?.errorCodeName} requests=$requests")
        assertTrue("plays to the end: ${error?.errorCodeName}", ended && error == null)
        assertTrue("every request complete: $requests", requests.isNotEmpty() && requests.all { "complete=true" in it })
        assertEquals("every opened file closed", opened.get(), closed.get())
    }

    @Test
    fun d4_theWavThatStalledOnCineIsServedWholeAndPlaysToTheEndFiveTimes() {
        // tone_pcm.wav (PCM 16-bit stereo 44.1 kHz, 705,644 bytes): the very file `cine` stalled on.
        val results = ArrayList<String>()
        repeat(5) { round ->
            val first = synchronized(logs) { logs.size }
            val player = player(server.register(served(TONE, "audio/wav")))
            val ready = await(10_000) { player.playbackState == Player.STATE_READY || player.playerError != null }
            onMain { player.playbackParameters = PlaybackParameters(4f); player.play() }
            val ended = ready && await(15_000) { player.playbackState == Player.STATE_ENDED || player.playerError != null }
            val error = onMain { player.playerError }
            onMain { player.release() }
            val requests = awaitRequestsDone(first)
            results += "round $round: ended=$ended error=${error?.errorCodeName} $requests"
            assertTrue("round $round plays to the end: ${error?.errorCodeName}", ended && error == null)
            assertTrue("round $round served whole: $requests", requests.any { "bytes=705644" in it && "complete=true" in it })
        }
        Log.i(TAG, "d4 tone_pcm x5: ${results.joinToString(" | ")}")
        assertEquals("every opened file closed", opened.get(), closed.get())
    }

    @Test
    fun d4_aWavCancelledMidTransferLeavesNoFileOpen() {
        val first = synchronized(logs) { logs.size }
        // A raw client (the slow transfer takes about 2.8 s): it reads the first bytes, then closes.
        // Not ExoPlayer: on API 23 its HTTP stack drains the rest of the response on close instead
        // of disconnecting, which says nothing about the server.
        val path = server.register(served(WAV, "audio/wav", slowChunk = 4 * 1024))
        Socket(loopback, server.port).use { socket ->
            socket.getOutputStream().write("GET $path HTTP/1.1\r\nHost: test\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            assertTrue("some bytes", socket.getInputStream().read(ByteArray(4096)) > 0)
        }
        val requests = awaitRequestsDone(first)
        assertTrue(requests.toString(), requests.any { "complete=false" in it && "client disconnected" in it })
        assertEquals("every opened file closed", opened.get(), closed.get())
    }

    @Test
    fun d4_aWavWhoseServerStopsMidTransferEndsInAnErrorAndANewServerPlaysIt() {
        val player = player(server.register(served(WAV, "audio/wav", slowChunk = 4 * 1024)))
        assertTrue(await(20_000) { player.playbackState == Player.STATE_READY })
        val stoppedAt = SystemClock.elapsedRealtime()
        server.stop()
        // The player must not wait forever: it plays what it has, then reports an error.
        onMain { player.play() }
        val failed = await(60_000) { player.playerError != null || player.playbackState == Player.STATE_ENDED }
        val outcome = onMain { player.playerError?.errorCodeName ?: "state=${player.playbackState}" }
        Log.i(TAG, "d4 interrupted wav: outcome=$outcome afterMs=${SystemClock.elapsedRealtime() - stoppedAt}")
        assertTrue("the player is not left waiting: $outcome", failed)
        assertTrue("every opened file closed", await(5_000) { opened.get() == closed.get() })
        // A new load on a new server (as a new casting session) plays the same file.
        val again = CastMediaServer(loopback) { line -> synchronized(logs) { logs += line } }
        again.start()
        try {
            val second = onMain {
                buildNezhPlayer(context).apply {
                    setMediaItem(MediaItem.fromUri("http://${again.hostAddress}:${again.port}${again.register(served(WAV, "audio/wav"))}"))
                    prepare()
                    playbackParameters = PlaybackParameters(8f)
                    play()
                }.also { players += it }
            }
            assertTrue("the new load plays to the end", await(20_000) { second.playbackState == Player.STATE_ENDED || second.playerError != null } && onMain { second.playerError } == null)
        } finally {
            onMain { players.forEach { it.release() } }
            again.stop()
        }
    }

    @Test
    fun d4_aClientThatStopsReadingHoldsItsRequestUntilItLeaves() {
        // The WAV (220 KB) and the largest fixture (1.2 MB): whether the unread bytes fit in the sockets.
        for ((fixture, mime) in listOf(WAV to "audio/wav", "alac_24_96k_stereo.m4a" to "audio/mp4")) {
            val first = synchronized(logs) { logs.size }
            val path = server.register(served(fixture, mime))
            val socket = Socket(loopback, server.port)
            try {
                socket.getOutputStream().write("GET $path HTTP/1.1\r\nHost: test\r\nRange: bytes=0-\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                val head = ByteArray(4096)
                assertTrue("some bytes", socket.getInputStream().read(head) > 0)
                // The client keeps the connection and reads nothing more.
                val doneWhileUnread = await(5_000) { synchronized(logs) { logs.drop(first).any { it.startsWith("http #") } } }
                Log.i(TAG, "d4 unread $fixture: request ended while unread=$doneWhileUnread threads=${httpThreads()}")
            } finally {
                socket.close()
            }
            // Once the client leaves, the request ends and the file is closed.
            val requests = awaitRequestsDone(first)
            Log.i(TAG, "d4 unread $fixture after close: $requests")
            assertEquals(requests.toString(), 1, requests.size)
            assertEquals("every opened file closed", opened.get(), closed.get())
        }
    }

    // --- D8 diagnostics: the phone's side of a network loss (simulated transport failures) ---------
    // Not a real network loss: the server is stopped, or its accept made to fail, as the phone
    // losing Wi-Fi does to it (S7.3: "http accept error SocketException" 278 ms before the SDK's 2155).

    @Test
    fun d8_aReceiverThatHasTheWholeFilePlaysOnAfterTheServerIsGone() {
        val player = player(server.register(served("mp3_cbr_tagged.mp3", "audio/mpeg")))
        assertTrue("fully buffered", await(15_000) { player.playbackState == Player.STATE_READY && player.bufferedPercentage == 100 })
        server.stop()
        onMain { player.playbackParameters = PlaybackParameters(8f); player.play() }
        val ended = await(15_000) { player.playbackState == Player.STATE_ENDED || player.playerError != null }
        assertTrue("plays its buffer to the end with the server gone: ${onMain { player.playerError?.errorCodeName }}", ended && onMain { player.playerError } == null)
        assertTrue("no server threads", await(5_000) { httpThreads().isEmpty() && Thread.getAllStackTraces().keys.none { it.isAlive && it.name == "NezhCastAccept" } })
        assertEquals("every opened file closed", opened.get(), closed.get())
    }

    @Test
    fun d8_afterAnAcceptFailureTheServerStopsSayingItRunsAndANewOneServes() {
        // P-D8-1 (owner decision 2026-12-21). Fault injection, not a real network loss: the next
        // accept times out, an IOException with the socket open, as a lost interface (S7.3).
        val path = server.register(served(WAV, "audio/wav"))
        val port = server.port
        failNextAccept(server)
        Socket(loopback, port).use { s ->
            s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: test\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            assertTrue(s.getInputStream().read(ByteArray(4096)) > 0)
        }
        assertTrue("accept failed", await(5_000) { synchronized(logs) { logs.any { it.startsWith("http accept error") } } })
        assertTrue("the server no longer says it runs", await(5_000) { !server.isRunning })
        assertTrue("no accept thread", await(5_000) { Thread.getAllStackTraces().keys.none { it.isAlive && it.name == "NezhCastAccept" } })
        // Its port answers nothing any more: refused, not a connection left hanging.
        val refused = try {
            Socket(loopback, port).close()
            false
        } catch (e: ConnectException) {
            true
        }
        assertTrue("the old port refuses", refused)
        // A new server serves the file again.
        val again = CastMediaServer(loopback) { line -> synchronized(logs) { logs += line } }
        again.start()
        try {
            val (status, bytes) = httpGet("http://${again.hostAddress}:${again.port}${again.register(served(WAV, "audio/wav"))}")
            assertEquals(200, status)
            assertEquals(220_544L, bytes)
        } finally {
            again.stop()
        }
        assertTrue("every opened file closed", await(5_000) { opened.get() == closed.get() })
    }

    @Test
    fun d8_theDeliveryDoesNotReuseAServerThatStoppedAcceptingAndTheNextLoadIsServed() {
        val delivery = CastDelivery(context) { loopback }
        val entry = MediaItem.fromUri(uri("c/mp3_cbr_tagged.mp3"))
        try {
            val first = prepare(delivery, 1, entry)
            val firstServer = deliveryServer(delivery)
            failNextAccept(firstServer)
            assertEquals("the first load is served", 321_481L, httpGet(first.url).second)
            assertTrue("the first server stopped accepting", await(5_000) { !firstServer.isRunning })
            // The next load (the user's, or D4's reload) gets a new, working server.
            val second = prepare(delivery, 2, entry)
            val secondServer = deliveryServer(delivery)
            assertTrue("not the failed server", secondServer !== firstServer)
            assertTrue(secondServer.isRunning)
            val (status, bytes) = httpGet(second.url)
            assertEquals(200, status)
            assertEquals("the whole file", 321_481L, bytes)
        } finally {
            delivery.stopAll()
        }
    }

    /**
     * Makes the next accept of [target] fail with its socket open (it times out after 1 ms).
     *
     * Skipped below API 24 (owner decision 2026-12-21): there `ServerSocket` (Harmony) holds its
     * monitor while blocked in `accept`, and `setSoTimeout` is synchronized, so this injection
     * deadlocks the test thread (seen on API 23: the test thread in futex_wait, both accept threads in
     * the kernel's accept, no request made). A test-only limit: Nezh never calls `setSoTimeout` on
     * its server socket. The two tests that use it run on API 29 and 37.
     */
    private fun failNextAccept(target: CastMediaServer) {
        Assume.assumeTrue("accept-failure injection deadlocks below API 24 (Harmony ServerSocket)", Build.VERSION.SDK_INT >= 24)
        val field = CastMediaServer::class.java.getDeclaredField("socket").apply { isAccessible = true }
        (field.get(target) as java.net.ServerSocket).soTimeout = 1
    }

    private fun deliveryServer(delivery: CastDelivery): CastMediaServer {
        val field = CastDelivery::class.java.getDeclaredField("server").apply { isAccessible = true }
        return checkNotNull(field.get(delivery) as CastMediaServer?)
    }

    private fun prepare(delivery: CastDelivery, seq: Long, entry: MediaItem): DeliveryResult.Ready {
        val result = java.util.concurrent.LinkedBlockingQueue<DeliveryResult>()
        delivery.prepare(1, seq, entry) { result += it }
        val ready = result.poll(10, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue("ready: $ready", ready is DeliveryResult.Ready)
        return ready as DeliveryResult.Ready
    }

    /** A plain GET: the status code and the number of body bytes read. */
    private fun httpGet(url: String): Pair<Int, Long> {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        return try {
            val status = connection.responseCode
            var total = 0L
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                }
            }
            status to total
        } finally {
            connection.disconnect()
        }
    }

    private fun httpThreads(): List<String> = Thread.getAllStackTraces().keys.filter { it.isAlive && it.name == "NezhCastHttp" }.map { it.state.name }

    /** [fixture] through SAF, counted when opened and closed; [slowChunk]: that many bytes every 50 ms. */
    private fun served(fixture: String, mime: String, slowChunk: Int? = null) = ServedMedia("t-$fixture", mime) {
        val media = SafOpenedMedia.open(resolver, uri("c/$fixture"))
        opened.incrementAndGet()
        object : OpenedMedia by media {
            override val input: InputStream = if (slowChunk != null) Slow(media.input, slowChunk) else media.input
            override fun close() {
                media.close()
                closed.incrementAndGet()
            }
        }
    }

    private class Slow(private val inner: InputStream, private val chunk: Int) : InputStream() {
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            SystemClock.sleep(50)
            return inner.read(b, off, minOf(len, chunk))
        }
    }

    private fun player(path: String, onDecoder: (String) -> Unit = {}): ExoPlayer = onMain {
        buildNezhPlayer(context).apply {
            addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
                    onDecoder(decoderName)
            })
            setMediaItem(MediaItem.fromUri("http://${server.hostAddress}:${server.port}$path"))
            prepare()
        }.also { players += it }
    }

    /** The server's request lines from [first] on, once every connection has ended (each logs one line when done). */
    private fun awaitRequestsDone(first: Int): List<String> {
        await(5_000) { opened.get() == closed.get() }
        SystemClock.sleep(200)
        return synchronized(logs) { logs.drop(first).filter { it.startsWith("http #") } }
    }

    private fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onMain(condition)) return true
            SystemClock.sleep(20)
        }
        return false
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private companion object {
        const val TAG = "NezhCastLoopback"
        const val WAV = "wav_pcm16.wav"
        /** The WAV `cine` stalled on in S7.1 (tools/fixtures/make_codec_fixtures.py). */
        const val TONE = "tone_pcm.wav"
        val FIXTURES = listOf(
            "mp3_cbr_tagged.mp3", "mp3_vbr_xing.mp3", "flac_tagged.flac", "wav_pcm16.wav",
            "alac_16_44k_stereo.m4a", "alac_24_96k_stereo.m4a",
        )
        /** The declared type and what Google's list says (CastFormatPolicy), per fixture: never what a receiver does. */
        val VERDICTS = mapOf(
            "mp3_cbr_tagged.mp3" to ("audio/mpeg" to ReceiverSupport.DOCUMENTED),
            "mp3_vbr_xing.mp3" to ("audio/mpeg" to ReceiverSupport.DOCUMENTED),
            "flac_tagged.flac" to ("audio/flac" to ReceiverSupport.CODEC_DOCUMENTED),
            "wav_pcm16.wav" to ("audio/wav" to ReceiverSupport.DOCUMENTED),
            "alac_16_44k_stereo.m4a" to ("audio/mp4" to ReceiverSupport.NOT_DOCUMENTED),
            "alac_24_96k_stereo.m4a" to ("audio/mp4" to ReceiverSupport.NOT_DOCUMENTED),
        )
    }
}
