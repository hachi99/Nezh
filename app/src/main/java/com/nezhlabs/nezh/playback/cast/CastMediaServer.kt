package com.nezhlabs.nezh.playback.cast

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Cast delivery (stage6r-b1-design.md §7.1). One opened audio file: its bytes from the current
 * position, its total length when the provider knows it, and a way to start at another position
 * ([seekTo] false: not possible, the response is then the whole file).
 */
internal interface OpenedMedia : Closeable {
    val input: InputStream
    val length: Long?
    /** Whether [seekTo] can start [input] at another position (a regular file, not a pipe). */
    val canSeek: Boolean
    fun seekTo(position: Long): Boolean
}

/**
 * A file the server may hand out: only these exist for it. [anonId] is what logs show; [open]
 * opens the file for one request (each request opens its own). [onOutcome] hears how each request
 * for it ended (stage6r-b1-design.md §7.1), on the server's worker thread.
 */
internal class ServedMedia(
    val anonId: String,
    val mimeType: String,
    val onOutcome: (HttpOutcome) -> Unit = {},
    val open: () -> OpenedMedia,
)

/**
 * Cast delivery (stage6r-b1-design.md §7.1). A minimal HTTP/1.1 server for the Cast receiver, alive only while the
 * lab needs it: GET and HEAD of `/m/<token>`, nothing else. Each token is 128 random bits, made
 * for one registered file and forgotten on [revokeAll] or [stop]; no paths, no listing. One request
 * per connection (Connection: close). Range: one byte range when the length is known and the file
 * can start at a position (206), otherwise the whole file (200). Tokens, URLs and file details are
 * never logged.
 *
 * [address]: the interface to listen on (the Wi-Fi LAN address, not every interface).
 */
internal class CastMediaServer(private val address: InetAddress, private val log: (String) -> Unit) {

    private val media = ConcurrentHashMap<String, ServedMedia>()
    private val random = SecureRandom()
    private val requests = AtomicInteger()
    private val active = AtomicInteger()
    private val bytesTotal = AtomicLong()
    private val connections: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var workers: ExecutorService? = null
    @Volatile var firstResponseMs: Long? = null
        private set
    private var startedAt = 0L

    val port: Int get() = socket?.localPort ?: -1

    /** The address listened on, for the URL given to the receiver (never logged). */
    val hostAddress: String get() = address.hostAddress ?: ""
    val isRunning: Boolean get() = socket?.isClosed == false

    @Synchronized
    fun start() {
        if (isRunning) return
        val began = System.nanoTime()
        val server = ServerSocket(0, BACKLOG, address)
        socket = server
        startedAt = System.nanoTime()
        val pool = Executors.newCachedThreadPool { r -> Thread(r, "NezhCastHttp").apply { isDaemon = true } }
        workers = pool
        acceptThread = Thread({ acceptLoop(server, pool) }, "NezhCastAccept").apply { isDaemon = true; start() }
        log("http server started port=${server.localPort} bindKind=${addressKind(address)} startupMs=${(System.nanoTime() - began) / 1_000_000}")
    }

    /** A URL path for [served], valid until [revokeAll] or [stop]. */
    fun register(served: ServedMedia): String {
        val bytes = ByteArray(TOKEN_BYTES).also(random::nextBytes)
        val token = bytes.joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 0xFF) }
        media[token] = served
        log("media registered track=${served.anonId} mime=${served.mimeType} registered=${media.size}")
        return "/m/$token"
    }

    fun revokeAll() {
        val n = media.size
        media.clear()
        if (n > 0) log("media tokens revoked count=$n")
    }

    /** Closes the listening socket and every open connection; waits briefly for the workers. */
    @Synchronized
    fun stop() {
        val server = socket ?: return
        revokeAll()
        try { server.close() } catch (e: IOException) { log("http close error ${e.javaClass.simpleName}") }
        connections.forEach { runCatching { it.close() } }
        workers?.shutdownNow()
        val clean = workers?.awaitTermination(2, TimeUnit.SECONDS) ?: true
        acceptThread?.join(2_000)
        log("http server stopped requests=${requests.get()} bytes=${bytesTotal.get()} openConnections=${connections.size} workersStopped=$clean upMs=${(System.nanoTime() - startedAt) / 1_000_000}")
        socket = null
        workers = null
        acceptThread = null
    }

    private fun acceptLoop(server: ServerSocket, pool: ExecutorService) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (e: IOException) {
                if (!server.isClosed) {
                    // D8 (P-D8-1): the socket can no longer accept (an interface lost, S7.3). Closed
                    // here, so the server stops saying it runs; the delivery starts a new one on the
                    // next load, and [stop] still releases the connections and workers.
                    log("http accept error ${e.javaClass.simpleName}: server closed")
                    runCatching { server.close() }
                }
                break
            }
            connections += client
            try {
                pool.execute { handle(client) }
            } catch (e: Exception) {
                connections -= client
                runCatching { client.close() }
            }
        }
    }

    private fun handle(client: Socket) {
        val id = requests.incrementAndGet()
        val concurrent = active.incrementAndGet()
        val began = System.nanoTime()
        var status = 0
        var sent = 0L
        var method = "?"
        var range: String? = null
        var note = ""
        // What the media response announced: its type, length and whether a body follows (not HEAD).
        var head: String? = null
        var announced: Long? = null
        var body = false
        var gone = false
        // The registered file this request reached, if any (an unknown or revoked token reaches none).
        var target: ServedMedia? = null
        try {
            client.soTimeout = READ_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            val out = client.getOutputStream()
            val request = readRequest(input)
            if (request == null) {
                status = 400
                respondEmpty(out, 400, "Bad Request")
                return
            }
            method = request.method
            range = request.headers["range"]
            val result = serve(request, out, { target = it }) { type, length, withBody ->
                head = type
                announced = length
                body = withBody
            }
            status = result.status
            sent = result.bytes
            note = result.note
        } catch (e: ClientGone) {
            sent = e.copied
            status = e.status
            gone = true
            note = "client disconnected after ${e.copied} bytes"
        } catch (e: SocketTimeoutException) {
            note = "timeout"
        } catch (e: SocketException) {
            gone = true
            note = "client disconnected (${e.javaClass.simpleName})"
        } catch (e: IOException) {
            note = "io ${e.javaClass.simpleName}"
        } finally {
            target?.let { reached -> runCatching { reached.onOutcome(outcomeOf(status, gone)) } }
            connections -= client
            runCatching { client.close() }
            active.decrementAndGet()
            bytesTotal.addAndGet(sent)
            val ms = (System.nanoTime() - began) / 1_000_000
            if (status in 200..299 && firstResponseMs == null) firstResponseMs = (System.nanoTime() - startedAt) / 1_000_000
            // complete: the whole announced body went out (a short file or a client that left: false).
            val media = head?.let { type ->
                " type=$type length=${announced ?: "?"}" + if (body) " complete=${!gone && status != 0 && (announced == null || sent == announced)}" else ""
            } ?: ""
            log("http #$id $method range=${range ?: "-"} status=$status bytes=$sent ms=$ms concurrent=$concurrent$media ${note}".trimEnd())
        }
    }

    private class Served(val status: Int, val bytes: Long, val note: String = "")

    /** How a request that reached a registered file ended. */
    private fun outcomeOf(status: Int, gone: Boolean): HttpOutcome = when {
        gone -> HttpOutcome.CLIENT_GONE
        status == 403 -> HttpOutcome.FORBIDDEN
        status == 404 -> HttpOutcome.NOT_FOUND
        status in 200..299 || status == 416 -> HttpOutcome.SERVED
        else -> HttpOutcome.SERVER_ERROR
    }

    /**
     * [onTarget]: the registered file the request names, once found. [onHead]: the media response's
     * Content-Type and Content-Length (null: unknown), and whether a body follows.
     */
    private fun serve(request: Request, out: OutputStream, onTarget: (ServedMedia) -> Unit, onHead: (String, Long?, Boolean) -> Unit): Served {
        if (request.method != "GET" && request.method != "HEAD") {
            respondEmpty(out, 405, "Method Not Allowed", "Allow: GET, HEAD")
            return Served(405, 0)
        }
        val token = request.path.removePrefix("/m/").takeIf { request.path.startsWith("/m/") && it.isNotEmpty() && '/' !in it }
        val served = token?.let(media::get)
        if (served == null) {
            respondEmpty(out, 404, "Not Found")
            return Served(404, 0, "unknown resource")
        }
        onTarget(served)
        val openBegan = System.nanoTime()
        val opened = try {
            served.open()
        } catch (e: SecurityException) {
            respondEmpty(out, 403, "Forbidden")
            return Served(403, 0, "track=${served.anonId} permission denied")
        } catch (e: FileNotFoundException) {
            respondEmpty(out, 404, "Not Found")
            return Served(404, 0, "track=${served.anonId} file gone")
        } catch (e: Exception) {
            respondEmpty(out, 500, "Internal Server Error")
            return Served(500, 0, "track=${served.anonId} open failed ${e.javaClass.simpleName}")
        }
        val openMs = (System.nanoTime() - openBegan) / 1_000_000
        opened.use { file ->
            val size = file.length
            val seekable = size != null && file.canSeek
            var part = RangeRequest.parse(request.headers["range"], size)
            if (part is RangeRequest.Unsatisfiable) {
                respondEmpty(out, 416, "Range Not Satisfiable", "Content-Range: bytes */$size")
                return Served(416, 0, "track=${served.anonId} openMs=$openMs")
            }
            // A range of a file that cannot start elsewhere (a pipe): the whole file instead.
            if (part is RangeRequest.Part && !(seekable && file.seekTo(part.first))) part = RangeRequest.Whole
            val headers = StringBuilder()
            val status: Int
            val length: Long?
            when (part) {
                is RangeRequest.Part -> {
                    status = 206
                    length = part.length
                    headers.append("Content-Range: bytes ${part.first}-${part.last}/$size\r\n")
                }
                else -> {
                    status = 200
                    length = size
                }
            }
            if (seekable) headers.append("Accept-Ranges: bytes\r\n")
            if (length != null) headers.append("Content-Length: $length\r\n")
            headers.append("Content-Type: ${served.mimeType}\r\n")
            onHead(served.mimeType, length, request.method != "HEAD")
            writeHead(out, status, if (status == 206) "Partial Content" else "OK", headers.toString())
            if (request.method == "HEAD") return Served(status, 0, "track=${served.anonId} openMs=$openMs size=${size ?: "?"}")
            val copied = copy(file.input, out, length, status)
            return Served(status, copied, "track=${served.anonId} openMs=$openMs size=${size ?: "?"}")
        }
    }

    /** Copies up to [limit] bytes (null: to the end); a client that goes away ends it with an exception. */
    private fun copy(input: InputStream, out: OutputStream, limit: Long?, status: Int): Long {
        val buffer = ByteArray(BUFFER_BYTES)
        var copied = 0L
        while (limit == null || copied < limit) {
            val want = if (limit == null) buffer.size else minOf(buffer.size.toLong(), limit - copied).toInt()
            val n = input.read(buffer, 0, want)
            if (n < 0) break
            try {
                out.write(buffer, 0, n)
            } catch (e: SocketException) {
                throw ClientGone(copied, status, e)
            }
            copied += n
        }
        out.flush()
        return copied
    }

    private class ClientGone(val copied: Long, val status: Int, cause: Throwable) : SocketException("client gone after $copied bytes") {
        init { initCause(cause) }
    }

    private class Request(val method: String, val path: String, val headers: Map<String, String>)

    /** The request line and headers (lower-case names), within [MAX_HEADER_BYTES]; null if malformed. */
    private fun readRequest(input: InputStream): Request? {
        val lines = ArrayList<String>()
        val line = StringBuilder()
        var total = 0
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (++total > MAX_HEADER_BYTES) return null
            if (c == '\n'.code) {
                val text = line.toString().trimEnd('\r')
                if (text.isEmpty()) break
                lines += text
                line.setLength(0)
            } else {
                line.append(c.toChar())
            }
        }
        val parts = lines.firstOrNull()?.split(' ') ?: return null
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) return null
        val headers = HashMap<String, String>()
        for (header in lines.drop(1)) {
            val colon = header.indexOf(':')
            if (colon > 0) headers[header.substring(0, colon).trim().lowercase()] = header.substring(colon + 1).trim()
        }
        return Request(parts[0], parts[1].substringBefore('?'), headers)
    }

    private fun writeHead(out: OutputStream, status: Int, reason: String, headers: String) {
        val head = "HTTP/1.1 $status $reason\r\n$headers" +
            "Cache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
    }

    private fun respondEmpty(out: OutputStream, status: Int, reason: String, extra: String? = null) {
        writeHead(out, status, reason, (extra?.let { "$it\r\n" } ?: "") + "Content-Length: 0\r\n")
        out.flush()
    }

    companion object {
        private const val TOKEN_BYTES = 16
        private const val BACKLOG = 8
        private const val READ_TIMEOUT_MS = 15_000
        private const val BUFFER_BYTES = 64 * 1024
        private const val MAX_HEADER_BYTES = 8 * 1024

        /** "site-local IPv4" or similar, never the address itself. */
        fun addressKind(address: InetAddress): String = when {
            address.isLoopbackAddress -> "loopback"
            address.isSiteLocalAddress -> "siteLocal-${if (address.address.size == 4) "IPv4" else "IPv6"}"
            address.isLinkLocalAddress -> "linkLocal"
            else -> "other"
        }
    }
}
