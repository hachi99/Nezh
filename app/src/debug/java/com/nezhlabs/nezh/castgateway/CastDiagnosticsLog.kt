package com.nezhlabs.nezh.castgateway

import android.os.Process
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Point 8 (stage7-incident-investigation.md, 2026-12-22), Debug builds only: a persistent copy of the
 * `NezhCast` lines, so a disconnection can be studied after Logcat has recycled its buffers.
 *
 * - **Files:** [dir] (the app's private `files/cast-diagnostics/`): [CURRENT] is written;
 *   [PREVIOUS] holds the part before it. When a line would take [CURRENT] past [maxBytes], it
 *   becomes [PREVIOUS] (the older one is dropped) and a new [CURRENT] starts: at most
 *   2 × [maxBytes] on disk. Read [PREVIOUS], then [CURRENT].
 * - **Order:** each line gets its sequence number (`#n`) when it is logged, under the same lock
 *   that queues it, and one writer writes the queue in order: `#n` increases through the two files.
 *   `#n` restarts with each process; every line carries its process id (`p=`), so lines of
 *   different processes stay apart even when a process's first line has rotated away.
 * - **Interrupted writes:** a process killed in the middle of a write can leave a last line without
 *   its end; the next process ends it (` [cut]`) before writing, so no two lines merge. A rotation is
 *   one delete and one rename: interrupted, it leaves one part, never a broken one. Lines still in
 *   the queue when the process is killed are lost (the queue is drained within milliseconds).
 * - **Writing:** only when a line is logged. The writer is one thread that exists while lines are
 *   pending and ends [IDLE_MS] after the last ([idleEndingWriter]): no timer, no permanent worker,
 *   no wake lock; callers (the main thread included) never touch the disk. If the queue is full
 *   (the disk stalls), lines are dropped: their numbers are skipped and the next line queued says
 *   which ones (`dropped #a-#b`). A message longer than [MAX_MESSAGE_CHARS] is cut.
 * - **Privacy:** the lines are already free of names, titles, URLs, tokens and addresses
 *   ([GatewayLog]); [scrub] removes any URL, IPv4 or IPv6 address, storage path, SAF document id,
 *   media token or content id anyway.
 */
internal class CastDiagnosticsLog(
    private val dir: File,
    private val maxBytes: Long = MAX_BYTES,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long,
    private val writer: Executor = idleEndingWriter(),
    private val pid: Int = runCatching { Process.myPid() }.getOrDefault(0),
) {
    private val lock = Any()
    private var nextSeq = 0L

    /** The first and last numbers dropped since the last line queued (lock held); null: none. */
    private var droppedFrom: Long? = null
    private var droppedTo = 0L

    /** Writer thread only: whether this instance checked the end of the file it found. */
    private var tailChecked = false

    /** Queues one line; any thread, never blocks on the disk. */
    fun append(priority: Int, message: String) {
        val thread = Thread.currentThread().name
        val wall = wallClock()
        val at = elapsed()
        synchronized(lock) {
            val seq = ++nextSeq
            val note = droppedFrom?.let { from -> " [diagnostics: dropped #$from-#$droppedTo, queue full]" }.orEmpty()
            try {
                writer.execute { write(seq, wall, at, priority, thread, message, note) }
                droppedFrom = null
            } catch (e: RuntimeException) {
                // Rejected (the queue is full): its number is skipped and the next line queued says so.
                if (droppedFrom == null) droppedFrom = seq
                droppedTo = seq
            }
        }
    }

    private fun write(seq: Long, wall: Long, at: Long, priority: Int, thread: String, message: String, note: String) {
        val text = scrub(message.take(MAX_MESSAGE_CHARS)) + note
        val bytes = line(seq, wall, at, priority, thread, text).toByteArray(Charsets.UTF_8)
        try {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no directory")
            val current = File(dir, CURRENT)
            endCutLine(current)
            if (current.length() > 0 && current.length() + bytes.size > maxBytes) rotate(current)
            FileOutputStream(current, true).use { it.write(bytes) }
        } catch (e: Exception) {
            // Not through CastLog: that would come back here.
            runCatching { Log.w(OWN_TAG, "diagnostics file not written: ${e.javaClass.simpleName}") }
        }
    }

    /** Once per instance: a last line left without its end (a process killed mid-write) is ended. */
    private fun endCutLine(current: File) {
        if (tailChecked) return
        tailChecked = true
        if (current.length() == 0L) return
        val last = RandomAccessFile(current, "r").use { it.seek(it.length() - 1); it.read() }
        if (last != '\n'.code) FileOutputStream(current, true).use { it.write(" [cut]\n".toByteArray(Charsets.UTF_8)) }
    }

    private fun rotate(current: File) {
        val previous = File(dir, PREVIOUS)
        if (previous.exists() && !previous.delete()) throw IOException("previous part not deleted")
        if (!current.renameTo(previous)) throw IOException("current part not rotated")
    }

    private fun line(seq: Long, wall: Long, at: Long, priority: Int, thread: String, message: String): String {
        val time = SimpleDateFormat(WALL_FORMAT, Locale.US).format(Date(wall))
        return "$time e=$at p=$pid #$seq ${level(priority)} [$thread] $message\n"
    }

    private fun level(priority: Int) = when (priority) {
        Log.ERROR -> "E"
        Log.WARN -> "W"
        else -> "I"
    }

    /**
     * H3 (2026-12-23): runs [block] on the writer after every line queued so far is written, so an
     * export sees them all and in order. The block runs off the caller's thread.
     */
    fun afterPending(block: () -> Unit) {
        synchronized(lock) {
            try {
                writer.execute(block)
            } catch (e: RuntimeException) {
                // The queue is full: the export still runs, without the lines still queued.
                Thread(block, "NezhCastDiagExport").start()
            }
        }
    }

    /** The lines on disk, oldest first (for tests and checks). */
    fun readAll(): List<String> = listOf(PREVIOUS, CURRENT).flatMap { name ->
        File(dir, name).takeIf { it.exists() }?.readLines(Charsets.UTF_8).orEmpty()
    }

    companion object {
        /**
         * H3 (2026-12-23): writes [header] and the kept lines of [dir] (previous part, then current) to
         * [out], unchanged and in order; returns how many lines were written. Missing parts are skipped.
         */
        fun exportTo(dir: File, out: java.io.OutputStream, header: String): Int {
            var lines = 0
            out.bufferedWriter(Charsets.UTF_8).let { w ->
                w.write(header)
                w.write("\n")
                for (name in listOf(PREVIOUS, CURRENT)) {
                    val part = File(dir, name)
                    if (!part.exists()) continue
                    part.bufferedReader(Charsets.UTF_8).useLines { seq ->
                        seq.forEach { line ->
                            w.write(line)
                            w.write("\n")
                            lines++
                        }
                    }
                }
                w.flush()
            }
            return lines
        }

        const val DIRECTORY = "cast-diagnostics"
        const val CURRENT = "nezhcast-0.log"
        const val PREVIOUS = "nezhcast-1.log"
        const val MAX_BYTES = 256L * 1024
        const val IDLE_MS = 1_000L
        const val QUEUE_LINES = 2_000
        const val MAX_MESSAGE_CHARS = 2_000
        private const val OWN_TAG = "NezhCastDiag"
        private const val WALL_FORMAT = "yyyy-MM-dd'T'HH:mm:ss.SSSZ"

        private val URL = Regex("""\b[a-zA-Z][a-zA-Z0-9+.-]*://\S+""")
        private val IPV4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
        /** Full eight-group IPv6, or compressed (`fe80::1`, `::1`), with an optional zone. */
        private val IPV6 = Regex("""(?<![\w:])(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}(?:%\w+)?|(?<![\w:])(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4})*)?::(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4})*)?(?:%\w+)?""")
        private val STORAGE_PATH = Regex("""(?:/storage|/sdcard|/mnt|/data)/\S+""")
        /** SAF document ids: `primary:Music/...` or a volume id such as `1A2B-3C4D:...`. */
        private val DOCUMENT_ID = Regex("""\b(?:primary|[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}):\S+""")
        private val TOKEN_PATH = Regex("""/m/[A-Za-z0-9_-]+""")
        private val CONTENT_ID = Regex("""\bnezh:[^\s,)\]]+""")

        /** The message without URLs (content:// included), IPv4 addresses, media tokens or content ids. */
        fun scrub(message: String): String = message
            .replace(URL, "<uri>")
            .replace(STORAGE_PATH, "<path>")
            .replace(DOCUMENT_ID, "<doc>")
            .replace(IPV4, "<ip>")
            .replace(IPV6, "<ip>")
            .replace(TOKEN_PATH, "/m/<token>")
            .replace(CONTENT_ID, "nezh:<id>")

        /** One background thread while lines are pending; it ends [IDLE_MS] after the last one. */
        fun idleEndingWriter(queueLines: Int = QUEUE_LINES): ThreadPoolExecutor =
            ThreadPoolExecutor(1, 1, IDLE_MS, TimeUnit.MILLISECONDS, LinkedBlockingQueue(queueLines)) { r ->
                Thread({
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                    r.run()
                }, "NezhCastDiag").apply { isDaemon = true }
            }.apply { allowCoreThreadTimeOut(true) }
    }
}
