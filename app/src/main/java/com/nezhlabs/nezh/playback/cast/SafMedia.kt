package com.nezhlabs.nezh.playback.cast

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Cast delivery (stage6r-b1-design.md §7.1). A library track opened the way Nezh's player opens
 * it (Media3's ContentDataSource): `openAssetFileDescriptor(uri, "r")` through the persisted SAF
 * permission, read as a stream; a position is reached through the file's channel when the
 * provider gives a regular file, else not at all (a pipe). Nothing is copied.
 */
internal class SafOpenedMedia private constructor(
    private val descriptor: AssetFileDescriptor,
    private val stream: FileInputStream,
    override val length: Long?,
    override val canSeek: Boolean,
) : OpenedMedia {
    override val input: InputStream get() = stream

    override fun seekTo(position: Long): Boolean {
        if (!canSeek) return false
        return try {
            stream.channel.position(descriptor.startOffset + position)
            true
        } catch (e: IOException) {
            false
        }
    }

    override fun close() {
        try { stream.close() } catch (_: IOException) {}
        try { descriptor.close() } catch (_: IOException) {}
    }

    companion object {
        /** Throws SecurityException (permission gone) or FileNotFoundException (file gone). */
        fun open(resolver: ContentResolver, uri: Uri): SafOpenedMedia {
            val descriptor = resolver.openAssetFileDescriptor(uri, "r") ?: throw java.io.FileNotFoundException("no descriptor")
            // As Media3's ContentDataSource: a stream on the descriptor itself, positioned through its
            // channel (a stream from createInputStream() keeps its own count of bytes left).
            val stream = FileInputStream(descriptor.fileDescriptor)
            val declared = descriptor.length.takeIf { it != AssetFileDescriptor.UNKNOWN_LENGTH && it >= 0 }
            // A regular file has a channel with a size; a pipe reports 0 or fails.
            val channelSize = try { stream.channel.size() } catch (e: IOException) { 0L }
            val length = declared ?: channelSize.takeIf { it > 0 }?.minus(descriptor.startOffset)
            val opened = SafOpenedMedia(descriptor, stream, length, canSeek = channelSize > 0)
            if (descriptor.startOffset > 0 && !opened.seekTo(0)) stream.skip(descriptor.startOffset)
            return opened
        }

        /**
         * The type the provider reports for the document (getType, else its MIME column), else the
         * one of [fileName]'s extension (Android's own table), else application/octet-stream; with
         * where it came from, for the log.
         */
        fun mimeType(resolver: ContentResolver, uri: Uri, fileName: String): MimeChoice {
            try {
                resolver.getType(uri)
            } catch (e: Exception) {
                null
            }?.let { return MimeChoice(it, "provider") }
            try {
                resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            } catch (e: Exception) {
                null
            }?.let { return MimeChoice(it, "column") }
            extension(fileName)?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
                ?.let { return MimeChoice(it, "extension") }
            return MimeChoice("application/octet-stream", "fallback")
        }

        private fun extension(fileName: String): String? = fileName.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() }

        /** [fileName]'s extension for the log: only a short plain one ("m4a"), never part of a name; else "-". */
        fun logExtension(fileName: String): String =
            extension(fileName)?.takeIf { it.length <= 5 && it.all { c -> c in 'a'..'z' || c in '0'..'9' } } ?: "-"
    }
}

/** A MIME type and its source: provider, column, extension or fallback. */
internal data class MimeChoice(val type: String, val source: String)

/** The audio streams Android's extractor finds in a file: their count and the first one ([failure]: the extractor's exception). */
internal data class AudioStreams(val count: Int?, val first: AudioStream?, val failure: String? = null) {
    fun logText(): String = when {
        failure != null -> "audioTracks=? extractor=$failure"
        first == null -> "audioTracks=0"
        else -> "audioTracks=$count codec=${first.codec} sampleRate=${first.sampleRate ?: "?"} channels=${first.channels ?: "?"} bits=${first.bits ?: "?"}"
    }
}

/**
 * The audio streams the platform finds in the file itself (MediaExtractor, no dependency): their
 * count and the first one's codec, sample rate, channels and bits per sample when known.
 * Never throws; never holds the URI or the file's name.
 */
internal fun audioStreams(context: Context, uri: Uri): AudioStreams {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(context, uri, null)
        val audio = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            .filter { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        val first = audio.firstOrNull() ?: return AudioStreams(0, null)
        fun int(key: String) = if (first.containsKey(key)) first.getInteger(key) else null
        AudioStreams(
            audio.size,
            AudioStream(
                first.getString(MediaFormat.KEY_MIME),
                int(MediaFormat.KEY_SAMPLE_RATE),
                int(MediaFormat.KEY_CHANNEL_COUNT),
                int(BITS_PER_SAMPLE),
                aacObjectType(first),
            ),
        )
    } catch (e: Exception) {
        // The class name only: messages of some exceptions include URIs.
        AudioStreams(null, null, e.javaClass.simpleName)
    } finally {
        extractor.release()
    }
}

/**
 * F (2026-12-23), diagnostics only: the AAC audio object type (2 LC, 5 HE-AAC, 29 HE-AAC v2, ...) from
 * the stream's AudioSpecificConfig (`csd-0`); null when the stream is not AAC or does not carry it.
 */
internal fun aacObjectType(format: MediaFormat): Int? {
    if (format.getString(MediaFormat.KEY_MIME) != "audio/mp4a-latm" || !format.containsKey("csd-0")) return null
    val config = format.getByteBuffer("csd-0") ?: return null
    if (config.remaining() < 1) return null
    val first = config.get(config.position()).toInt() and 0xFF
    val type = first shr 3
    if (type != 31 || config.remaining() < 2) return type
    // Escape value: the type continues in the next 6 bits.
    val second = config.get(config.position() + 1).toInt() and 0xFF
    return 32 + (((first and 0x07) shl 3) or (second shr 5))
}

/**
 * The container named by a file's first bytes ([head], at least 12 when the file has them). Needed
 * beside [audioStreams]: Android's FLAC extractor reports its decoded output (audio/raw), not FLAC. "id3": an ID3v2 tag first (usually MP3; the container after it is not looked at).
 */
internal fun containerOf(head: ByteArray): String {
    fun ascii(at: Int, text: String) = head.size >= at + text.length && text.indices.all { head[at + it] == text[it].code.toByte() }
    return when {
        ascii(0, "fLaC") -> "flac"
        ascii(4, "ftyp") -> "mp4"
        ascii(0, "ID3") -> "id3"
        ascii(0, "RIFF") && ascii(8, "WAVE") -> "wav"
        ascii(0, "OggS") -> "ogg"
        head.size >= 2 && head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0 -> "mpeg-sync"
        else -> "unknown"
    }
}

/** First [HEAD_BYTES] of [input] for [castFormat] (fewer only at the end of the file). */
internal fun readHead(input: java.io.InputStream): ByteArray {
    val head = ByteArray(HEAD_BYTES)
    var n = 0
    while (n < head.size) {
        val r = input.read(head, n, head.size - n)
        if (r < 0) break
        n += r
    }
    return head.copyOf(n)
}

/** MediaFormat key for the bits per sample (AMEDIAFORMAT_KEY_BITS_PER_SAMPLE); no public Java constant. */
private const val BITS_PER_SAMPLE = "bits-per-sample"
