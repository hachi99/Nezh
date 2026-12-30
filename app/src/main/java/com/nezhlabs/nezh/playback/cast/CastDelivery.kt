package com.nezhlabs.nezh.playback.cast

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import java.io.File
import java.io.FileNotFoundException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** The outcome of preparing one load's media. */
internal sealed interface DeliveryResult {
    val gen: Long
    val seq: Long

    /**
     * The receiver can fetch [url]; [mime] and [support] (what Google's list says about the format)
     * come from the file's content (`CastFormatPolicy`). [imageUrl]: the entry's cached cover, served
     * under its own token (point 4); null when it has none or it could not be offered.
     */
    data class Ready(
        override val gen: Long,
        override val seq: Long,
        val url: String,
        val mime: String,
        val support: ReceiverSupport,
        val imageUrl: String? = null,
    ) : DeliveryResult

    data class Failed(override val gen: Long, override val seq: Long, val reason: RemoteFailureSignal.Delivery) : DeliveryResult
}

/**
 * Serves the original files to the receiver (stage6r-b1-design.md §7.1, §9). Called on the
 * NezhPlayback thread; [prepare]'s result may arrive on any thread.
 */
internal interface DeliveryPort {
    /** Prepares [entry] for load [seq]: one temporary token, the previous load's revoked. */
    fun prepare(gen: Long, seq: Long, entry: MediaItem, onResult: (DeliveryResult) -> Unit)

    /** The last HTTP outcome of load [seq]'s token; [HttpOutcome.NO_REQUEST] when the receiver never asked. */
    fun httpOutcome(seq: Long): HttpOutcome

    /** Remote mode ended: every token revoked, the server and its connections closed. */
    fun stopAll()
}

/**
 * The real delivery: [CastMediaServer] on [address] (the Wi-Fi LAN address; loopback in tests),
 * started on the first load and stopped by [stopAll]. The file is opened through SAF, read-only;
 * nothing is copied or converted. Probing and starting run on one "NezhCastIo" thread.
 */
/** The type a cached cover is served with, from its name (the cover cache writes `.jpg` or `.png`); null: not offered. */
internal fun coverMimeType(fileName: String): String? = when (fileName.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    else -> null
}

/** Nezh's cover cache, under the app's private files (`NezhApplication`'s `ArtworkStore`). */
private const val COVER_DIRECTORY = "artwork"

internal class CastDelivery(
    private val context: Context,
    private val address: () -> InetAddress?,
) : DeliveryPort {
    private val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "NezhCastIo").apply { isDaemon = true } }
    private val outcomes = ConcurrentHashMap<Long, HttpOutcome>()
    @Volatile private var server: CastMediaServer? = null
    @Volatile private var stopped = false

    override fun prepare(gen: Long, seq: Long, entry: MediaItem, onResult: (DeliveryResult) -> Unit) {
        val uri = entry.requestMetadata.mediaUri ?: entry.localConfiguration?.uri
        val cover = entry.mediaMetadata.artworkUri
        io.execute { onResult(prepareNow(gen, seq, uri, cover)) }
    }

    private fun prepareNow(gen: Long, seq: Long, uri: Uri?, cover: Uri?): DeliveryResult {
        if (stopped) return DeliveryResult.Failed(gen, seq, RemoteFailureSignal.Delivery.SERVER_UNAVAILABLE)
        val http = runningServer() ?: return DeliveryResult.Failed(gen, seq, RemoteFailureSignal.Delivery.SERVER_UNAVAILABLE)
        if (uri == null) return DeliveryResult.Failed(gen, seq, RemoteFailureSignal.Delivery.FILE_GONE)
        val head = try {
            SafOpenedMedia.open(context.contentResolver, uri).use { readHead(it.input) }
        } catch (e: SecurityException) {
            return DeliveryResult.Failed(gen, seq, RemoteFailureSignal.Delivery.PERMISSION_REVOKED)
        } catch (e: FileNotFoundException) {
            return DeliveryResult.Failed(gen, seq, RemoteFailureSignal.Delivery.FILE_GONE)
        } catch (e: Exception) {
            // The class name only: some exception messages carry URIs.
            CastLog.w("load seq=$seq could not open the file: ${e.javaClass.simpleName}")
            return DeliveryResult.Failed(gen, seq, RemoteFailureSignal.Delivery.FILE_GONE)
        }
        val format = castFormat(head, audioStreams(context, uri).first)
        val mime = format.mimeType ?: SafOpenedMedia.mimeType(context.contentResolver, uri, "").type
        CastLog.i("load seq=$seq ${format.logText()} mime=$mime${formatFingerprint(head, format.stream)}")
        http.revokeAll()
        outcomes.remove(seq - 1)
        val served = ServedMedia(anonId = "seq$seq", mimeType = mime, onOutcome = { outcomes[seq] = it }) {
            SafOpenedMedia.open(context.contentResolver, uri)
        }
        val path = http.register(served)
        return DeliveryResult.Ready(gen, seq, "http://${http.hostAddress}:${http.port}$path", mime, format.receiver, offerCover(http, seq, cover))
    }

    /**
     * Point 4: the entry's cached cover, registered next to the audio under its own token (revoked
     * with it at the next load). Only a file of Nezh's own cover cache with a known type; it reports
     * no outcome, so the load's HTTP outcome stays the audio's (D4, D5, D8 read it). Any problem:
     * no image, the audio as before.
     */
    private fun offerCover(http: CastMediaServer, seq: Long, cover: Uri?): String? {
        if (cover == null || cover.scheme != "file") return null
        return try {
            val file = File(checkNotNull(cover.path)).canonicalFile
            val mime = coverMimeType(file.name) ?: return null
            val cache = File(context.filesDir, COVER_DIRECTORY).canonicalFile
            if (file.parentFile != cache || !file.isFile) return null
            val served = ServedMedia(anonId = "seq$seq-cover", mimeType = mime) { SafOpenedMedia.open(context.contentResolver, cover) }
            "http://${http.hostAddress}:${http.port}${http.register(served)}"
        } catch (e: Exception) {
            CastLog.w("load seq=$seq cover not offered: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * The server to serve this load: the current one only while it still accepts on the address the
     * delivery has now. One that stopped accepting (D8, P-D8-1), or is bound to an address Wi-Fi no
     * longer has, is stopped and replaced on the current address. On [io] only, as [stopAll]: the two
     * never race.
     */
    private fun runningServer(): CastMediaServer? {
        val bind = address()
        server?.let { current ->
            when {
                !current.isRunning -> CastLog.i("http server no longer accepting: starting a new one")
                // D8 (2026-12-22): its socket survived a Wi-Fi loss (API 37 emulator) but Wi-Fi came
                // back with another address: a URL on the old one would not reach the receiver.
                bind != null && bind.hostAddress != current.hostAddress -> CastLog.i("network address changed: starting a new http server")
                else -> return current
            }
            current.stop()
            server = null
        }
        return startServer(bind)
    }

    private fun startServer(address: InetAddress?): CastMediaServer? {
        val bind = address ?: return null.also { CastLog.w("no address to serve on") }
        return try {
            CastMediaServer(bind) { CastLog.i(it) }.also { it.start(); server = it }
        } catch (e: Exception) {
            CastLog.w("server could not start: ${e.javaClass.simpleName}")
            null
        }
    }

    override fun httpOutcome(seq: Long): HttpOutcome = outcomes[seq] ?: HttpOutcome.NO_REQUEST

    override fun stopAll() {
        stopped = true
        io.execute {
            server?.stop()
            server = null
            outcomes.clear()
        }
        io.shutdown()
    }

}
