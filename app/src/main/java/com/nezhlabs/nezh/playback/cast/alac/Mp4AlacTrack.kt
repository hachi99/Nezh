package com.nezhlabs.nezh.playback.cast.alac

import com.beatofthedrum.alacdecoder.AlacPacketDecoder
import java.io.EOFException
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/*
 * ALAC → FLAC VERBATIM (2026-12-23), an isolated component: not used by CastDelivery, the server
 * or local playback until the owner validates verbatim FLAC on real receivers.
 *
 * The MP4 sample tables of an ALAC track, read exactly: packet offsets and sizes (stsz, stsc,
 * stco/co64), each packet's duration in PCM frames (stts, in a media timescale that must equal the
 * sample rate) and the part of the media an edit list keeps. Only structures that map to whole
 * samples are accepted; anything else is refused with a reason, never approximated. Every field
 * read lies inside its own box, and every packet inside one top-level mdat box.
 */

/** Random access to a file's bytes; [readFully] may be called from several threads at once. */
internal interface RandomAccessSource {
    val length: Long

    /** Reads exactly [count] bytes at [position], or throws ([EOFException] past the end). */
    fun readFully(position: Long, dst: ByteArray, offset: Int, count: Int)
}

/** A [RandomAccessSource] over a file channel; positional reads are safe from several threads. */
internal class FileChannelSource(private val channel: FileChannel) : RandomAccessSource {
    override val length: Long = channel.size()

    override fun readFully(position: Long, dst: ByteArray, offset: Int, count: Int) {
        val buffer = ByteBuffer.wrap(dst, offset, count)
        var at = position
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n < 0) throw EOFException("end of file at $at")
            at += n
        }
    }
}

/** The file is not an ALAC track Nezh can map exactly to samples. */
internal class Mp4AlacException(message: String) : IOException(message)

/**
 * One ALAC track. Packets are MP4 samples, indexed from 0. The output (what a converter delivers)
 * is media frames [firstFrame] until [firstFrame] + [frameCount]; [frameCount] > 0.
 */
internal class Mp4AlacTrack(
    /** The 24-byte ALACSpecificConfig, as [AlacPacketDecoder] takes it. */
    val cookie: ByteArray,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val frameLength: Int,
    private val offsets: LongArray,
    private val sizes: IntArray,
    /** stts runs: the first packet of each run, the media frame it starts at, and its packets' duration. */
    private val runPacket: IntArray,
    private val runFrame: LongArray,
    private val runDelta: IntArray,
    val mediaFrames: Long,
    val firstFrame: Long,
    val frameCount: Long,
) {
    val packetCount: Int get() = sizes.size
    val maxPacketSize: Int = sizes.maxOrNull() ?: 0

    fun offset(packet: Int): Long = offsets[packet]
    fun size(packet: Int): Int = sizes[packet]

    /** The run holding [packet]. */
    private fun runOf(packet: Int): Int {
        var lo = 0
        var hi = runPacket.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (runPacket[mid] <= packet) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** The media frame [packet] starts at. */
    fun firstFrameOf(packet: Int): Long {
        val r = runOf(packet)
        return runFrame[r] + (packet - runPacket[r]).toLong() * runDelta[r]
    }

    /** [packet]'s duration in PCM frames (stts). */
    fun framesOf(packet: Int): Int = runDelta[runOf(packet)]

    /** The packet holding media frame [frame] (0 ≤ [frame] < [mediaFrames]). */
    fun packetAt(frame: Long): Int {
        require(frame in 0 until mediaFrames) { "frame $frame outside 0..$mediaFrames" }
        var lo = 0
        var hi = runFrame.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (runFrame[mid] <= frame) lo = mid else hi = mid - 1
        }
        return runPacket[lo] + ((frame - runFrame[lo]) / runDelta[lo]).toInt()
    }
}

/** Reads the ALAC track of an MP4 file, or throws [Mp4AlacException] saying why it cannot. */
internal fun parseMp4Alac(source: RandomAccessSource): Mp4AlacTrack = try {
    Mp4AlacParser(source).parse()
} catch (e: IndexOutOfBoundsException) {
    // A box shorter than its fields: every read is inside the moov bytes, so this is the only way.
    throw Mp4AlacException("a box is shorter than its fields")
}

private class Mp4AlacParser(private val source: RandomAccessSource) {

    private fun fail(reason: String): Nothing = throw Mp4AlacException(reason)

    private fun check(condition: Boolean, reason: () -> String) {
        if (!condition) fail(reason())
    }

    fun parse(): Mp4AlacTrack {
        val moov = readMoov()
        val mvhd = Box.child(moov, 0, moov.size, "mvhd") ?: fail("no mvhd")
        val movieTimescale = timescale(moov, mvhd, "mvhd")
        check(movieTimescale > 0) { "movie timescale 0" }
        check(Box.child(moov, 0, moov.size, "mvex") == null) { "fragmented MP4 (mvex)" }
        val alacTraks = Box.children(moov, 0, moov.size, "trak").filter { isAlac(moov, it) }
        check(alacTraks.isNotEmpty()) { "no ALAC track" }
        check(alacTraks.size == 1) { "${alacTraks.size} ALAC tracks" }
        return track(moov, alacTraks[0], movieTimescale)
    }

    /** Top-level mdat boxes in file order: where each body starts, and where the box ends. */
    private val mdatBody = ArrayList<Long>()
    private val mdatEnd = ArrayList<Long>()

    /**
     * The one top-level moov box, from anywhere in the file (before or after mdat). Also records
     * the top-level mdat boxes: the only places a packet may be.
     */
    private fun readMoov(): ByteArray {
        val header = ByteArray(16)
        var pos = 0L
        var moov: ByteArray? = null
        while (pos < source.length) {
            check(source.length - pos >= 8) { "trailing ${source.length - pos} bytes after the last box" }
            source.readFully(pos, header, 0, 8)
            var size = u32(header, 0)
            var headerSize = 8
            if (size == 1L) {
                check(source.length - pos >= 16) { "truncated box header at $pos" }
                source.readFully(pos + 8, header, 8, 8)
                size = u64(header, 8)
                headerSize = 16
            } else if (size == 0L) {
                size = source.length - pos
            }
            check(size >= headerSize) { "box size $size at $pos" }
            check(size <= source.length - pos) { "box at $pos runs past the end of the file (truncated)" }
            val type = type(header, 4)
            check(type != "moof") { "fragmented MP4 (moof)" }
            if (type == "mdat") {
                mdatBody += pos + headerSize
                mdatEnd += pos + size
            }
            if (type == "moov") {
                check(moov == null) { "two moov boxes" }
                val body = size - headerSize
                check(body <= MAX_MOOV) { "moov of $body bytes" }
                moov = ByteArray(body.toInt()).also { source.readFully(pos + headerSize, it, 0, it.size) }
            }
            pos += size
        }
        return moov ?: fail("no moov")
    }

    private fun isAlac(b: ByteArray, trak: Box): Boolean {
        val mdia = Box.child(b, trak.body, trak.end, "mdia") ?: return false
        val hdlr = Box.child(b, mdia.body, mdia.end, "hdlr") ?: return false
        if (hdlr.end - hdlr.body < 12 || type(b, hdlr.body + 8) != "soun") return false
        val stsd = Box.path(b, mdia, "minf", "stbl", "stsd") ?: return false
        return stsd.end - stsd.body >= 16 && type(b, stsd.body + 12) == "alac"
    }

    private fun track(b: ByteArray, trak: Box, movieTimescale: Long): Mp4AlacTrack {
        val mdia = Box.child(b, trak.body, trak.end, "mdia")!!
        val mdhd = Box.child(b, mdia.body, mdia.end, "mdhd") ?: fail("no mdhd")
        val mediaTimescale = timescale(b, mdhd, "mdhd")
        val stbl = Box.path(b, mdia, "minf", "stbl")!!
        val cookie = cookie(b, Box.child(b, stbl.body, stbl.end, "stsd")!!)
        val config = try {
            AlacPacketDecoder.parseCookie(cookie)
        } catch (e: AlacPacketDecoder.AlacDecodeException) {
            fail("magic cookie: ${e.message}")
        }
        // Refused here, as a format error, rather than by FlacLayout when a conversion starts.
        check(config.sampleRate <= FlacLayout.MAX_SAMPLE_RATE) {
            "sample rate ${config.sampleRate} Hz does not fit FLAC's 20-bit field (at most ${FlacLayout.MAX_SAMPLE_RATE})"
        }
        check(mediaTimescale == config.sampleRate.toLong()) {
            "media timescale $mediaTimescale is not the sample rate ${config.sampleRate}"
        }
        val sizes = sizes(b, Box.child(b, stbl.body, stbl.end, "stsz") ?: fail("no stsz (stz2 is not supported)"))
        val count = sizes.size
        check(count > 0) { "no packets" }
        val maxPacket = config.maxOutputBytes() + MAX_PACKET_OVERHEAD
        for (i in 0 until count) check(sizes[i] in 1..maxPacket) { "packet $i of ${sizes[i]} bytes" }

        // stts: runs of packets with one duration each.
        val stts = Box.child(b, stbl.body, stbl.end, "stts") ?: fail("no stts")
        val runs = entries(b, stts, 8, "stts")
        val runPacket = IntArray(runs)
        val runFrame = LongArray(runs)
        val runDelta = IntArray(runs)
        var packets = 0L
        var frames = 0L
        for (e in 0 until runs) {
            val n = u32(b, stts.body + 8 + 8 * e)
            val delta = u32(b, stts.body + 12 + 8 * e)
            check(n > 0) { "stts entry $e of 0 packets" }
            check(delta in 1..config.frameLength.toLong()) { "stts entry $e: $delta frames per packet, frame length ${config.frameLength}" }
            check(packets + n <= count) { "stts has more packets than stsz ($count)" }
            runPacket[e] = packets.toInt()
            runFrame[e] = frames
            runDelta[e] = delta.toInt()
            packets += n
            frames += n * delta
        }
        check(packets == count.toLong()) { "stts has $packets packets, stsz $count" }
        check(frames < 1L shl 36) { "$frames frames" }
        val offsets = offsets(b, stbl, sizes)
        for (i in 0 until count) {
            check(offsets[i] >= 0 && offsets[i] <= source.length - sizes[i]) { "packet $i runs past the end of the file (truncated)" }
            check(insideMdat(offsets[i], sizes[i])) { "packet $i (${sizes[i]} bytes at ${offsets[i]}) is not inside an mdat box" }
        }
        val (first, length) = editRange(b, trak, movieTimescale, mediaTimescale, frames)
        return Mp4AlacTrack(
            cookie, config.sampleRate, config.channels, config.bitDepth, config.frameLength,
            offsets, sizes, runPacket, runFrame, runDelta, frames, first, length,
        )
    }

    /**
     * The timescale of an mvhd or mdhd box (ISO/IEC 14496-12: version 0 has 32-bit times, version 1
     * 64-bit ones), once the body is known to hold it: version and flags (4 bytes), creation and
     * modification times, then the timescale (4 bytes), so 16 bytes in version 0 and 24 in version 1.
     * Without this check a short box would lend the timescale from the bytes of the box after it.
     */
    private fun timescale(b: ByteArray, box: Box, name: String): Long {
        val room = box.end - box.body
        check(room >= 4) { "short $name: $room bytes" }
        val version = b[box.body].toInt() and 0xff
        check(version == 0 || version == 1) { "$name version $version" }
        val needed = if (version == 1) 24 else 16
        check(room >= needed) { "short $name: $room bytes, version $version needs $needed" }
        return u32(b, box.body + needed - 4)
    }

    /** Whether [size] bytes at [offset] lie inside the body of one top-level mdat box. */
    private fun insideMdat(offset: Long, size: Int): Boolean {
        // The last mdat whose body starts at or before offset (boxes do not overlap; file order).
        var lo = 0
        var hi = mdatBody.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (mdatBody[mid] <= offset) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found >= 0 && offset + size <= mdatEnd[found]
    }

    /** The ALACSpecificConfig inside the first (only) sample description. */
    private fun cookie(b: ByteArray, stsd: Box): ByteArray {
        check(u32(b, stsd.body + 4) == 1L) { "stsd with ${u32(b, stsd.body + 4)} sample descriptions" }
        val entry = Box.at(b, stsd.body + 8, stsd.end) ?: fail("bad sample description")
        // SampleEntry (8 bytes) and AudioSampleEntry (20) after the box header; QuickTime sound
        // description version 1 adds 16 bytes, version 2 adds 36.
        check(entry.end - entry.body >= 28) { "short audio sample entry" }
        val extra = when (val version = u16(b, entry.body + 8)) {
            0 -> 0
            1 -> 16
            2 -> 36
            else -> fail("sound description version $version")
        }
        val inner = Box.child(b, entry.body + 28 + extra, entry.end, "alac") ?: fail("no alac configuration box")
        check(inner.end - inner.body >= 4 + 24) { "short alac configuration box" }
        return b.copyOfRange(inner.body + 4, inner.body + 28)
    }

    private fun sizes(b: ByteArray, stsz: Box): IntArray {
        check(stsz.end - stsz.body >= 12) { "short stsz" }
        val fixed = u32(b, stsz.body + 4)
        val count = u32(b, stsz.body + 8)
        check(count <= MAX_PACKETS) { "$count packets" }
        if (fixed != 0L) {
            check(fixed <= Int.MAX_VALUE) { "packet size $fixed" }
            return IntArray(count.toInt()) { fixed.toInt() }
        }
        check(count * 4 <= stsz.end - stsz.body - 12L) { "stsz table runs past its box" }
        return IntArray(count.toInt()) {
            val size = u32(b, stsz.body + 12 + 4 * it)
            check(size <= Int.MAX_VALUE) { "packet size $size" }
            size.toInt()
        }
    }

    /** Each packet's file offset from stsc (chunks of packets) and stco or co64 (chunk offsets). */
    private fun offsets(b: ByteArray, stbl: Box, sizes: IntArray): LongArray {
        val stco = Box.child(b, stbl.body, stbl.end, "stco")
        val co64 = Box.child(b, stbl.body, stbl.end, "co64")
        check((stco == null) != (co64 == null)) { if (stco == null) "no stco or co64" else "both stco and co64" }
        val chunkBox = stco ?: co64!!
        val wide = co64 != null
        val chunks = entries(b, chunkBox, if (wide) 8 else 4, if (wide) "co64" else "stco")
        val chunkOffset = { c: Int -> if (wide) u64(b, chunkBox.body + 8 + 8 * c) else u32(b, chunkBox.body + 8 + 4 * c) }
        val stsc = Box.child(b, stbl.body, stbl.end, "stsc") ?: fail("no stsc")
        val entries = entries(b, stsc, 12, "stsc")
        check(entries > 0) { "empty stsc" }
        val offsets = LongArray(sizes.size)
        var packet = 0
        for (e in 0 until entries) {
            val firstChunk = u32(b, stsc.body + 8 + 12 * e)
            val perChunk = u32(b, stsc.body + 12 + 12 * e)
            val description = u32(b, stsc.body + 16 + 12 * e)
            val nextChunk = if (e + 1 < entries) u32(b, stsc.body + 20 + 12 * e) else chunks + 1L
            check(e > 0 || firstChunk == 1L) { "stsc starts at chunk $firstChunk" }
            check(nextChunk > firstChunk && nextChunk <= chunks + 1L) { "stsc entry $e: chunks $firstChunk until $nextChunk of $chunks" }
            check(perChunk > 0) { "stsc entry $e: 0 packets per chunk" }
            check(description == 1L) { "stsc entry $e: sample description $description" }
            for (chunk in firstChunk until nextChunk) {
                var at = chunkOffset((chunk - 1).toInt())
                check(at >= 0) { "chunk $chunk offset $at" }
                for (k in 0 until perChunk) {
                    check(packet < sizes.size) { "stsc and the chunk table hold more packets than stsz (${sizes.size})" }
                    offsets[packet] = at
                    at += sizes[packet]
                    packet++
                }
            }
        }
        check(packet == sizes.size) { "stsc and the chunk table hold $packet packets, stsz ${sizes.size}" }
        return offsets
    }

    /**
     * The media frames the edit list keeps, as (first, count). Accepted: no edit list, or one edit
     * at rate 1 from media time ≥ 0. Its duration (movie timescale) must convert to a whole number
     * of frames, or reach the media's end within one movie tick (the duration's own rounding).
     */
    private fun editRange(b: ByteArray, trak: Box, movieTimescale: Long, mediaTimescale: Long, mediaFrames: Long): Pair<Long, Long> {
        val edts = Box.child(b, trak.body, trak.end, "edts") ?: return 0L to mediaFrames
        val elst = Box.child(b, edts.body, edts.end, "elst") ?: return 0L to mediaFrames
        val v1 = b[elst.body].toInt() == 1
        val count = entries(b, elst, if (v1) 20 else 12, "elst")
        check(count == 1) { "edit list of $count entries" }
        val at = elst.body + 8
        val duration = if (v1) u64(b, at) else u32(b, at)
        val mediaTime = if (v1) (u32(b, at + 8) shl 32) or u32(b, at + 12) else s32(b, at + 4).toLong()
        val rate = s32(b, at + if (v1) 16 else 8)
        check(rate == 0x10000) { "edit at rate ${rate / 65536.0}" }
        check(mediaTime >= 0) { "empty edit (media time $mediaTime)" }
        check(mediaTime < mediaFrames) { "edit starts at $mediaTime, after the media's $mediaFrames frames" }
        check(duration > 0) { "edit of duration 0" }
        check(duration <= Long.MAX_VALUE / mediaTimescale) { "edit duration $duration" }
        val scaled = duration * mediaTimescale
        val rest = mediaFrames - mediaTime
        // Within one movie tick of the media's end: the edit runs to the end. Both sides are in
        // frames × movie timescale, where one movie tick is mediaTimescale. rest × movieTimescale
        // reaches 2^66 (rest < 2^34, timescales < 2^32): exact arithmetic, not Long, which would wrap.
        val diff = BigInteger.valueOf(scaled).subtract(BigInteger.valueOf(rest).multiply(BigInteger.valueOf(movieTimescale)))
        if (diff.abs() < BigInteger.valueOf(mediaTimescale)) return mediaTime to rest
        check(scaled % movieTimescale == 0L) { "edit duration $duration/$movieTimescale is not a whole number of frames" }
        val frames = scaled / movieTimescale
        check(frames in 1..rest) { "edit of $frames frames from $mediaTime, media has $mediaFrames" }
        return mediaTime to frames
    }

    /** A full box's entry count, checked against the box's room for [entrySize]-byte entries. */
    private fun entries(b: ByteArray, box: Box, entrySize: Int, name: String): Int {
        check(box.end - box.body >= 8) { "short $name" }
        val n = u32(b, box.body + 4)
        check(n <= (box.end - box.body - 8L) / entrySize) { "$name table of $n entries runs past its box" }
        return n.toInt()
    }

    /** A box inside the moov bytes: type, body start, end. */
    private class Box(val type: String, val body: Int, val end: Int) {
        companion object {
            /** The box at [pos], if it fits before [limit]. */
            fun at(b: ByteArray, pos: Int, limit: Int): Box? {
                if (limit - pos < 8) return null
                var size = u32(b, pos)
                var header = 8
                if (size == 1L) {
                    if (limit - pos < 16) return null
                    size = u64(b, pos + 8)
                    header = 16
                } else if (size == 0L) {
                    size = (limit - pos).toLong()
                }
                if (size < header || size > limit - pos) throw Mp4AlacException("box at $pos runs past its parent")
                return Box(type(b, pos + 4), pos + header, pos + size.toInt())
            }

            fun children(b: ByteArray, from: Int, to: Int, type: String): List<Box> {
                val out = ArrayList<Box>()
                var pos = from
                while (true) {
                    val box = at(b, pos, to) ?: break
                    if (box.type == type) out += box
                    pos = box.end
                }
                return out
            }

            fun child(b: ByteArray, from: Int, to: Int, type: String): Box? {
                val found = children(b, from, to, type)
                if (found.size > 1) throw Mp4AlacException("${found.size} $type boxes")
                return found.firstOrNull()
            }

            fun path(b: ByteArray, from: Box, vararg types: String): Box? {
                var box = from
                for (t in types) box = child(b, box.body, box.end, t) ?: return null
                return box
            }
        }
    }

    companion object {
        /** Same bound as the lyrics reader's moov. */
        const val MAX_MOOV = 32L * 1024 * 1024
        /** About 27 hours at 44.1 kHz in packets of 4096 frames. */
        const val MAX_PACKETS = 1L shl 20
        /** An ALAC packet is at most its PCM plus headers (escape mode stores samples verbatim). */
        const val MAX_PACKET_OVERHEAD = 64
    }
}

private fun u16(b: ByteArray, at: Int): Int = ((b[at].toInt() and 0xff) shl 8) or (b[at + 1].toInt() and 0xff)

private fun s32(b: ByteArray, at: Int): Int =
    ((b[at].toInt() and 0xff) shl 24) or ((b[at + 1].toInt() and 0xff) shl 16) or ((b[at + 2].toInt() and 0xff) shl 8) or (b[at + 3].toInt() and 0xff)

private fun u32(b: ByteArray, at: Int): Long = s32(b, at).toLong() and 0xffffffffL

private fun u64(b: ByteArray, at: Int): Long {
    val v = (u32(b, at) shl 32) or u32(b, at + 4)
    if (v < 0) throw Mp4AlacException("64-bit value out of range at $at")
    return v
}

private fun type(b: ByteArray, at: Int): String = String(b, at, 4, Charsets.ISO_8859_1)
