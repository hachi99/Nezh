package com.nezhlabs.nezh.playback.cast

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Cast delivery's HTTP server over real sockets on loopback, with files in memory. */
class CastMediaServerTest {

    private val logs: MutableList<String> = Collections.synchronizedList(ArrayList())
    private lateinit var server: CastMediaServer
    private val opened = AtomicInteger()
    private val closed = AtomicInteger()
    private val audio = ByteArray(300_000) { (it * 31 + 7).toByte() }

    @Before
    fun start() {
        server = CastMediaServer(InetAddress.getLoopbackAddress()) { logs += it }
        server.start()
    }

    @After
    fun stop() {
        server.stop()
    }

    private inner class Memory(private val bytes: ByteArray, override val length: Long?, override val canSeek: Boolean) : OpenedMedia {
        private var stream = ByteArrayInputStream(bytes)
        override val input: InputStream get() = stream
        override fun seekTo(position: Long): Boolean {
            if (!canSeek) return false
            stream = ByteArrayInputStream(bytes, position.toInt(), bytes.size - position.toInt())
            return true
        }
        override fun close() { closed.incrementAndGet() }
    }

    private fun media(bytes: ByteArray = audio, length: Long? = bytes.size.toLong(), canSeek: Boolean = true, mime: String = "audio/flac") =
        ServedMedia("a1b2c3", mime) { opened.incrementAndGet(); Memory(bytes, length, canSeek) }

    private class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    /** One raw HTTP request; the whole response. */
    private fun request(path: String, method: String = "GET", vararg headers: String): Response {
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.soTimeout = 10_000
            val head = buildString {
                append("$method $path HTTP/1.1\r\nHost: test\r\n")
                headers.forEach { append(it).append("\r\n") }
                append("\r\n")
            }
            socket.getOutputStream().write(head.toByteArray())
            val raw = socket.getInputStream().readBytes()
            val split = (0 until raw.size - 3).first { raw[it] == '\r'.code.toByte() && raw[it + 1] == '\n'.code.toByte() && raw[it + 2] == '\r'.code.toByte() && raw[it + 3] == '\n'.code.toByte() }
            val lines = String(raw, 0, split, Charsets.ISO_8859_1).split("\r\n")
            val status = lines[0].split(' ')[1].toInt()
            val map = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            return Response(status, map, raw.copyOfRange(split + 4, raw.size))
        }
    }

    @Test
    fun theWholeFileWithItsTypeAndLength() {
        val path = server.register(media())
        val r = request(path)
        assertEquals(200, r.status)
        assertEquals("audio/flac", r.headers["content-type"])
        assertEquals("300000", r.headers["content-length"])
        assertEquals("bytes", r.headers["accept-ranges"])
        assertArrayEquals(audio, r.body)
    }

    @Test
    fun aRangeIsServedAsPartialContent() {
        val path = server.register(media())
        val r = request(path, "GET", "Range: bytes=1000-1999")
        assertEquals(206, r.status)
        assertEquals("bytes 1000-1999/300000", r.headers["content-range"])
        assertEquals("1000", r.headers["content-length"])
        assertArrayEquals(audio.copyOfRange(1000, 2000), r.body)

        val open = request(path, "GET", "Range: bytes=299000-")
        assertEquals(206, open.status)
        assertArrayEquals(audio.copyOfRange(299000, 300000), open.body)

        val suffix = request(path, "GET", "Range: bytes=-500")
        assertEquals("bytes 299500-299999/300000", suffix.headers["content-range"])
        assertArrayEquals(audio.copyOfRange(299500, 300000), suffix.body)
    }

    @Test
    fun aRangePastTheEndIsUnsatisfiable() {
        val path = server.register(media())
        val r = request(path, "GET", "Range: bytes=300000-")
        assertEquals(416, r.status)
        assertEquals("bytes */300000", r.headers["content-range"])
        assertEquals(0, r.body.size)
    }

    @Test
    fun withoutALengthOrPositioningTheWholeFileIsServedWithoutRanges() {
        val unknown = server.register(media(length = null))
        val r = request(unknown, "GET", "Range: bytes=10-20")
        assertEquals(200, r.status)
        assertNull(r.headers["content-length"])
        assertNull(r.headers["accept-ranges"])
        assertArrayEquals(audio, r.body)

        val pipe = server.register(media(canSeek = false))
        val p = request(pipe, "GET", "Range: bytes=10-20")
        assertEquals("a pipe cannot start elsewhere: the whole file", 200, p.status)
        assertNull(p.headers["accept-ranges"])
        assertEquals(audio.size, p.body.size)
    }

    @Test
    fun headGivesTheHeadersOnly() {
        val r = request(server.register(media()), "HEAD")
        assertEquals(200, r.status)
        assertEquals("300000", r.headers["content-length"])
        assertEquals(0, r.body.size)
    }

    @Test
    fun onlyRegisteredTokensAndGetOrHeadAreServed() {
        val path = server.register(media())
        assertEquals(404, request("/m/" + "0".repeat(32)).status)
        assertEquals(404, request("/").status)
        assertEquals(404, request("/m/").status)
        assertEquals(404, request("$path/../x").status)
        assertEquals(405, request(path, "POST").status)
        assertEquals(405, request(path, "DELETE").status)
        assertTrue("128 random bits, hex", Regex("/m/[0-9a-f]{32}").matches(path))
        assertFalse("tokens differ", path == server.register(media()))
    }

    @Test
    fun aMalformedRequestIsRefused() {
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.getOutputStream().write("NONSENSE\r\n\r\n".toByteArray())
            val text = String(socket.getInputStream().readBytes(), Charsets.ISO_8859_1)
            assertTrue(text, text.startsWith("HTTP/1.1 400"))
        }
    }

    @Test
    fun openFailuresBecomeStatusCodes() {
        val denied = server.register(ServedMedia("x1", "audio/mpeg") { throw SecurityException("revoked") })
        val gone = server.register(ServedMedia("x2", "audio/mpeg") { throw FileNotFoundException("gone") })
        val broken = server.register(ServedMedia("x3", "audio/mpeg") { throw IOException("provider") })
        assertEquals(403, request(denied).status)
        assertEquals(404, request(gone).status)
        assertEquals(500, request(broken).status)
        assertTrue("the server keeps working", request(server.register(media())).status == 200)
    }

    @Test
    fun revokedTokensAreGone() {
        val path = server.register(media())
        assertEquals(200, request(path, "HEAD").status)
        server.revokeAll()
        assertEquals(404, request(path, "HEAD").status)
    }

    @Test
    fun aLateRequestForARevokedTokenOpensNoFile() {
        // A receiver asking for the previous track's range after the track changed (B1: one live token).
        val path = server.register(media())
        server.revokeAll()
        server.register(media())
        assertEquals(404, request(path, "GET", "Range: bytes=1000-1999").status)
        assertEquals("the revoked track is never opened", 0, opened.get())
        assertTrue(logs.toString(), logs.any { "status=404" in it && "unknown resource" in it })
    }

    @Test
    fun aTransferUnderWayWhenItsTokenIsRevokedFinishes() {
        // Revoking refuses new requests only; a transfer already sending is not cut (Stage 6-R §7.1).
        val big = ByteArray(2_000_000) { (it % 251).toByte() }
        val path = server.register(media(big))
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.soTimeout = 10_000
            socket.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray())
            val input = socket.getInputStream()
            val first = ByteArray(16 * 1024)
            var got = input.read(first)
            assertTrue("the transfer started", got > 0)
            server.revokeAll()
            assertEquals("new requests for it are refused", 404, request(path, "HEAD").status)
            val rest = input.readBytes()
            got += rest.size
            val headEnd = String(first, Charsets.ISO_8859_1).indexOf("\r\n\r\n") + 4
            assertEquals("the whole body arrived", big.size, got - headEnd)
        }
        val deadline = System.currentTimeMillis() + 5_000
        while (logs.none { "status=200" in it && "complete=true" in it } && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(logs.toString(), logs.any { "status=200" in it && "complete=true" in it })
        assertEquals("its file was closed", opened.get(), closed.get())
    }

    @Test
    fun aClientThatLeavesMidTransferIsCleanedUpAndTheServerGoesOn() {
        val big = ByteArray(8_000_000)
        val path = server.register(media(big))
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray())
            socket.getInputStream().read(ByteArray(1024))
        }
        // The server notices on a later write and closes the file.
        val deadline = System.currentTimeMillis() + 10_000
        while (closed.get() < opened.get() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals("every opened file closed", opened.get(), closed.get())
        assertTrue(logs.toString(), logs.any { "client disconnected" in it })
        assertEquals(200, request(server.register(media())).status)
    }

    @Test
    fun repeatedAndConcurrentRequestsEachOpenTheirOwnFile() {
        val path = server.register(media())
        val pool = Executors.newFixedThreadPool(4)
        val results = (1..8).map { i -> pool.submit(Callable { request(path, "GET", "Range: bytes=${i * 1000}-${i * 1000 + 99}") }) }
        results.forEachIndexed { i, f ->
            val r = f.get(20, TimeUnit.SECONDS)
            assertEquals(206, r.status)
            assertArrayEquals(audio.copyOfRange((i + 1) * 1000, (i + 1) * 1000 + 100), r.body)
        }
        pool.shutdown()
        assertEquals(8, opened.get())
        val deadline = System.currentTimeMillis() + 5_000
        while (closed.get() < 8 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(8, closed.get())
    }

    @Test
    fun stoppingClosesTheSocketAndForgetsTheTokens() {
        val path = server.register(media())
        val port = server.port
        server.stop()
        assertFalse(server.isRunning)
        try {
            Socket(InetAddress.getLoopbackAddress(), port).close()
            throw AssertionError("still listening")
        } catch (expected: ConnectException) {
        }
        // Started again (a new Cast session): the old token is unknown.
        server.start()
        assertEquals(404, request(path).status)
    }

    @Test
    fun logsNeverContainATokenOrPath() {
        val path = server.register(media())
        request(path)
        request(path, "GET", "Range: bytes=0-9")
        val token = path.removePrefix("/m/")
        assertTrue(logs.isNotEmpty())
        assertTrue(logs.toString(), logs.none { token in it || "/m/" in it })
    }

    /** The server logs a request after closing its connection: waits for that line. */
    private fun awaitLog(predicate: (String) -> Boolean): String {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            synchronized(logs) { logs.firstOrNull(predicate) }?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("no such log line in $logs")
    }

    @Test
    fun aRequestLogsTheTypeAndLengthSentAndWhetherTheBodyWasComplete() {
        request(server.register(media()))
        assertTrue(awaitLog { it.startsWith("http #") }.contains("type=audio/flac length=300000 complete=true"))

        logs.clear()
        request(server.register(media()), "GET", "Range: bytes=1000-1999")
        val part = awaitLog { it.startsWith("http #") }
        assertTrue(part, part.contains("status=206 bytes=1000 ") && part.contains("type=audio/flac length=1000 complete=true"))
    }

    @Test
    fun aFileShorterThanItsDeclaredLengthIsLoggedAsIncomplete() {
        // The provider declares 300000 bytes, the stream ends after 1000 (early end of file).
        val r = request(server.register(media(bytes = audio.copyOf(1000), length = 300_000L)), "GET")
        assertEquals(1000, r.body.size)
        val line = awaitLog { it.startsWith("http #") }
        assertTrue(line, line.contains("bytes=1000 ") && line.contains("length=300000 complete=false"))
    }

    @Test
    fun aClientThatLeavesIsLoggedAsIncompleteAndHeadHasNoBodyToComplete() {
        val path = server.register(media(ByteArray(8_000_000)))
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.getOutputStream().write("GET $path HTTP/1.1\r\n\r\n".toByteArray())
            socket.getInputStream().read(ByteArray(1024))
        }
        val gone = awaitLog { "client disconnected" in it }
        assertTrue(gone, gone.contains("type=audio/flac length=8000000 complete=false"))

        logs.clear()
        request(server.register(media()), "HEAD")
        val head = awaitLog { it.startsWith("http #") }
        assertTrue(head, head.contains("type=audio/flac length=300000") && "complete=" !in head)
    }

    @Test
    fun rangeParsing() {
        assertEquals(RangeRequest.Whole, RangeRequest.parse(null, 100))
        assertEquals(RangeRequest.Whole, RangeRequest.parse("bytes=0-9", null))
        assertEquals(RangeRequest.Part(0, 9), RangeRequest.parse("bytes=0-9", 100))
        assertEquals(RangeRequest.Part(10, 99), RangeRequest.parse("bytes=10-", 100))
        assertEquals(RangeRequest.Part(90, 99), RangeRequest.parse("bytes=-10", 100))
        assertEquals(RangeRequest.Part(0, 99), RangeRequest.parse("bytes=-500", 100))
        assertEquals(RangeRequest.Part(50, 99), RangeRequest.parse("bytes=50-1000", 100))
        assertEquals(RangeRequest.Unsatisfiable, RangeRequest.parse("bytes=100-", 100))
        for (other in listOf("items=0-9", "bytes=0-9,20-29", "bytes=9-0", "bytes=a-b", "bytes=", "bytes=-0")) {
            assertEquals(other, RangeRequest.Whole, RangeRequest.parse(other, 100))
        }
    }
}
