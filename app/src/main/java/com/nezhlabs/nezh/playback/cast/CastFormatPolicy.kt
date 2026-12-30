package com.nezhlabs.nezh.playback.cast

/*
 * Cast delivery (docs/cast/stage6r-b1-design.md §7.1; the Debug Cast lab uses it). What a file is and what to declare to the receiver,
 * from the file itself (never from its name or the provider's type), and what Google's list of
 * supported media says about it.
 *
 * Source: "Supported Media for Google Cast", developers.google.com/cast/docs/media (read
 * 2026-12-18; the page carries no date). Audio codecs, listed for Chromecast Audio, Google Home and
 * Google Home Mini: FLAC (up to 96 kHz/24-bit), HE-AAC, LC-AAC, MP3, Opus, Vorbis, WAV (LPCM),
 * WebM. Containers: MP2T, MP3, MP4, OGG, WAV, WebM (FLAC is a codec there, not a container). ALAC
 * is not mentioned. The page gives no separate audio list for other Cast devices.
 *
 * Three separate questions, only the last one answered here, and only from that page:
 * the server can hand out any file; Android may or may not decode it (Nezh's own player); a Cast
 * receiver plays what Google documents, as far as that page says. A receiver test decides.
 */

/** An audio stream: its codec (a MIME type as MediaExtractor names it), sample rate, channels and bits when known. */
internal data class AudioStream(val codec: String?, val sampleRate: Int?, val channels: Int?, val bits: Int?, val aacObjectType: Int? = null)

/** What Google's list of supported media says about a file. */
internal enum class ReceiverSupport {
    /** The codec in a container the list names. */
    DOCUMENTED,
    /** The codec is listed; its container is not (FLAC in a .flac file, raw AAC). */
    CODEC_DOCUMENTED,
    /** The codec is listed with limits the file exceeds (FLAC above 96 kHz or 24 bits). */
    OUTSIDE_DOCUMENTED_LIMITS,
    /** Not on the list, or the file does not show what it holds. */
    NOT_DOCUMENTED,
}

/**
 * [container] as named by the first bytes ([containerOf]), [codec] Nezh's short name ("unknown"
 * when the file does not show it), [mimeType] the container's type to declare (null: the first bytes
 * do not tell), [stream] what the format was judged on.
 */
internal data class CastFormat(
    val container: String,
    val codec: String,
    val mimeType: String?,
    val receiver: ReceiverSupport,
    val stream: AudioStream?,
) {
    /** For the log: the file's format and the verdict, never its name. */
    fun logText(): String =
        "container=$container codec=$codec sampleRate=${stream?.sampleRate ?: "?"} channels=${stream?.channels ?: "?"} " +
            "bits=${stream?.bits ?: "?"} castMime=${mimeType ?: "-"} receiverSupport=$receiver"
}

/**
 * The format of a file from its first bytes ([head], at least [HEAD_BYTES] when the file has them)
 * and the first audio stream Android's extractor found in it ([extracted], null: none or failed).
 */
internal fun castFormat(head: ByteArray, extracted: AudioStream?): CastFormat {
    val container = containerOf(head)
    // Android's FLAC extractor reports its decoded output (audio/raw): FLAC's own header instead.
    val stream = if (container == "flac") flacStreamInfo(head) ?: extracted else extracted
    val codec = stream?.codec
    val (name, receiver) = when {
        container == "flac" ->
            "flac" to if ((stream?.sampleRate ?: 0) > FLAC_MAX_RATE || (stream?.bits ?: 0) > FLAC_MAX_BITS) ReceiverSupport.OUTSIDE_DOCUMENTED_LIMITS
            else ReceiverSupport.CODEC_DOCUMENTED
        container == "mp4" && codec == "audio/mp4a-latm" -> "aac" to ReceiverSupport.DOCUMENTED
        container == "mp4" && codec == "audio/mpeg" -> "mp3" to ReceiverSupport.DOCUMENTED
        container == "mp4" && codec == "audio/alac" -> "alac" to ReceiverSupport.NOT_DOCUMENTED
        (container == "id3" || container == "mpeg-sync") && codec == "audio/mpeg" -> "mp3" to ReceiverSupport.DOCUMENTED
        // ADTS frames also start with a sync word; Google lists the codec, not this container.
        (container == "id3" || container == "mpeg-sync") && codec == "audio/mp4a-latm" -> "aac" to ReceiverSupport.CODEC_DOCUMENTED
        container == "wav" && codec == "audio/raw" -> "lpcm" to ReceiverSupport.DOCUMENTED
        container == "ogg" && codec == "audio/vorbis" -> "vorbis" to ReceiverSupport.DOCUMENTED
        container == "ogg" && codec == "audio/opus" -> "opus" to ReceiverSupport.DOCUMENTED
        else -> "unknown" to ReceiverSupport.NOT_DOCUMENTED
    }
    // The type is the container's, known from the first bytes even when Android's extractor names no
    // stream (ALAC on API 23); a tag or a sync word alone does not tell, the stream does.
    val mime = when (container) {
        "flac" -> "audio/flac"
        "mp4" -> "audio/mp4"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "id3", "mpeg-sync" -> when (name) {
            "mp3" -> "audio/mpeg"
            "aac" -> "audio/aac"
            else -> null
        }
        else -> null
    }
    return CastFormat(container, name, mime, receiver, stream)
}

/**
 * F (2026-12-23), diagnostics only: what the format line adds to tell files of one codec apart: an MP4's
 * major brand (`ftyp`) and an AAC stream's audio object type. Empty when there is nothing to add.
 */
internal fun formatFingerprint(head: ByteArray, stream: AudioStream?): String = buildString {
    if (containerOf(head) == "mp4" && head.size >= 12) {
        val brand = String(head, 8, 4, Charsets.US_ASCII).trimEnd().filter { it.isLetterOrDigit() }
        if (brand.isNotEmpty()) append(" brand=").append(brand)
    }
    stream?.aacObjectType?.let { append(" aot=").append(it) }
}

/** A FLAC file's stream from its STREAMINFO block (right after "fLaC"); null when [head] is not that. */
internal fun flacStreamInfo(head: ByteArray): AudioStream? {
    if (head.size < HEAD_BYTES || containerOf(head) != "flac" || (head[4].toInt() and 0x7F) != 0) return null
    fun u(i: Int) = head[8 + i].toInt() and 0xFF
    val rate = (u(10) shl 12) or (u(11) shl 4) or (u(12) shr 4)
    val channels = ((u(12) shr 1) and 0x7) + 1
    val bits = (((u(12) and 0x1) shl 4) or (u(13) shr 4)) + 1
    return AudioStream("audio/flac", rate, channels, bits)
}

/** The first bytes [castFormat] needs: FLAC's marker, block header and STREAMINFO. */
internal const val HEAD_BYTES = 42

private const val FLAC_MAX_RATE = 96_000
private const val FLAC_MAX_BITS = 24
