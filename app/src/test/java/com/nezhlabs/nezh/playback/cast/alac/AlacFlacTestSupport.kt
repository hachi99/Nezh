package com.nezhlabs.nezh.playback.cast.alac

import java.io.ByteArrayOutputStream
import java.io.EOFException

/** A source over bytes in memory, optionally followed by [gap] zero bytes and [tail] (files past 4 GiB). */
internal class MemorySource(
    private val head: ByteArray,
    private val gap: Long = 0,
    private val tail: ByteArray = ByteArray(0),
) : RandomAccessSource {
    override val length: Long = head.size + gap + tail.size
    @Volatile var reads = 0
        private set

    override fun readFully(position: Long, dst: ByteArray, offset: Int, count: Int) {
        if (position < 0 || position > length - count) throw EOFException("read of $count at $position, length $length")
        synchronized(this) { reads++ }
        for (i in 0 until count) {
            val p = position + i
            dst[offset + i] = when {
                p < head.size -> head[p.toInt()]
                p < head.size + gap -> 0
                else -> tail[(p - head.size - gap).toInt()]
            }
        }
    }
}

/** An MP4 file holding one ALAC track, built box by box, with the variations the parser must handle. */
internal class Mp4Spec(
    val cookie: ByteArray,
    val packets: List<ByteArray>,
    val durations: List<Int>,
    val timescale: Int,
    val movieTimescale: Int = 1000,
    /** Packets per chunk, repeated as needed; the last chunk takes what is left. */
    val chunkPattern: List<Int> = listOf(Int.MAX_VALUE),
    val co64: Boolean = false,
    val moovAtEnd: Boolean = false,
    /** (segment duration, media time, rate 16.16) entries; null: no edts box. */
    val edits: List<Triple<Long, Long, Int>>? = null,
    val elstVersion: Int = 0,
    val mdhdVersion: Int = 0,
    val soundVersion: Int = 0,
    val fixedPacketSize: Boolean = false,
    val alacTracks: Int = 1,
    /** Zero bytes between moov and mdat, in a 'free' box (file offsets past 4 GiB with co64). */
    val gap: Long = 0,
    /** These bytes in place of the mvhd box (a damaged or short box, maybe followed by others). */
    val mvhd: ByteArray? = null,
    /** These bytes in place of the mdhd box. */
    val mdhd: ByteArray? = null,
    /** > 0: packets from this index on go in a second mdat box, right after the first. */
    val mdatSplit: Int = 0,
    /** Rewrites the chunk offsets written to stco/co64: (offsets, moov box's file offset) → offsets. */
    val chunkOffsets: ((List<Long>, Long) -> List<Long>)? = null,
)

internal class Mp4File(val head: ByteArray, val gap: Long, val tail: ByteArray) {
    fun source() = MemorySource(head, gap, tail)
    fun bytes(): ByteArray {
        check(gap == 0L)
        return head + tail
    }
}

internal fun buildMp4(spec: Mp4Spec): Mp4File {
    val ftyp = box("ftyp", ascii("M4A ") + int(0) + ascii("M4A mp42isom"))
    val chunks = ArrayList<Int>()
    var left = spec.packets.size
    var k = 0
    while (left > 0) {
        val n = minOf(left, spec.chunkPattern[k % spec.chunkPattern.size])
        chunks += n
        left -= n
        k++
    }
    val split = if (spec.mdatSplit > 0) spec.mdatSplit else spec.packets.size
    fun data(from: Int, to: Int) = ByteArrayOutputStream().also { out -> for (i in from until to) out.write(spec.packets[i]) }.toByteArray()
    val mdat = box("mdat", data(0, split)) + (if (split < spec.packets.size) box("mdat", data(split, spec.packets.size)) else ByteArray(0))
    // Layout: ftyp, moov, [free gap], mdat (or ftyp, [free gap], mdat, moov). The moov's size does
    // not depend on the offsets it holds, so build it once to measure and once for real.
    fun moov(mdatData: Long, moovAt: Long) = moov(spec, chunks, mdatData, moovAt)
    val freeHeader = if (spec.gap > 0) 16 else 0
    val mdatHeader = 8
    return if (!spec.moovAtEnd) {
        val size = moov(0, 0).size
        val mdatData = ftyp.size + size + freeHeader + spec.gap + mdatHeader
        val head = ftyp + moov(mdatData, ftyp.size.toLong()) + freeBox(spec.gap)
        Mp4File(head, spec.gap, mdat)
    } else {
        val mdatData = ftyp.size + freeHeader + spec.gap + mdatHeader
        val head = ftyp + freeBox(spec.gap)
        Mp4File(head, spec.gap, mdat + moov(mdatData, mdatData - mdatHeader + mdat.size))
    }
}

private fun freeBox(gap: Long): ByteArray =
    if (gap == 0L) ByteArray(0) else int(1) + ascii("free") + long(16 + gap)

private fun moov(spec: Mp4Spec, chunks: List<Int>, mdatData: Long, moovAt: Long): ByteArray {
    val config = spec.cookie
    val channels = config[9].toInt()
    val bits = config[5].toInt()
    val totalFrames = spec.durations.sumOf { it.toLong() }
    val mvhd = spec.mvhd ?: box("mvhd", int(0) + int(0) + int(0) + int(spec.movieTimescale) + int(if (spec.timescale == 0) 0 else (totalFrames * spec.movieTimescale / spec.timescale).toInt()) + ByteArray(80))
    val mdhd = if (spec.mdhd != null) {
        spec.mdhd
    } else if (spec.mdhdVersion == 1) {
        box("mdhd", int(1 shl 24) + long(0) + long(0) + int(spec.timescale) + long(totalFrames) + int(0))
    } else {
        box("mdhd", int(0) + int(0) + int(0) + int(spec.timescale) + int(totalFrames.toInt()) + int(0))
    }
    val hdlr = box("hdlr", int(0) + int(0) + ascii("soun") + ByteArray(12) + byteArrayOf(0))
    val soundExtra = when (spec.soundVersion) {
        1 -> ByteArray(16)
        2 -> ByteArray(36)
        else -> ByteArray(0)
    }
    val entry = box(
        "alac",
        ByteArray(6) + short(1) + short(spec.soundVersion) + short(0) + int(0) + short(channels) + short(bits) +
            short(0) + short(0) + int((spec.timescale and 0xFFFF) shl 16) + soundExtra +
            box("alac", int(0) + config),
    )
    val stsd = box("stsd", int(0) + int(1) + entry)
    val runs = ArrayList<Pair<Int, Int>>()
    for (d in spec.durations) if (runs.isNotEmpty() && runs.last().second == d) runs[runs.size - 1] = runs.last().first + 1 to d else runs += 1 to d
    val stts = box("stts", int(0) + int(runs.size) + runs.fold(ByteArray(0)) { acc, (n, d) -> acc + int(n) + int(d) })
    val stscEntries = ArrayList<Pair<Int, Int>>() // first chunk (1-based), packets per chunk
    chunks.forEachIndexed { i, n -> if (stscEntries.isEmpty() || stscEntries.last().second != n) stscEntries += (i + 1) to n }
    val stsc = box("stsc", int(0) + int(stscEntries.size) + stscEntries.fold(ByteArray(0)) { acc, (c, n) -> acc + int(c) + int(n) + int(1) })
    val stsz = if (spec.fixedPacketSize) {
        check(spec.packets.all { it.size == spec.packets[0].size })
        box("stsz", int(0) + int(spec.packets[0].size) + int(spec.packets.size))
    } else {
        box("stsz", int(0) + int(0) + int(spec.packets.size) + spec.packets.fold(ByteArray(0)) { acc, p -> acc + int(p.size) })
    }
    // Each chunk starts at its first packet's place; a chunk across the second mdat's header
    // (a bad file, on purpose) runs its later packets into that header.
    val packetAt = LongArray(spec.packets.size)
    var at = mdatData
    for (p in spec.packets.indices) {
        if (p > 0 && p == spec.mdatSplit) at += 8
        packetAt[p] = at
        at += spec.packets[p].size
    }
    val written = ArrayList<Long>()
    var packet = 0
    for (n in chunks) {
        written += packetAt[packet]
        packet += n
    }
    val offsets = spec.chunkOffsets?.invoke(written, moovAt) ?: written
    val stco = if (spec.co64) {
        box("co64", int(0) + int(offsets.size) + offsets.fold(ByteArray(0)) { acc, o -> acc + long(o) })
    } else {
        box("stco", int(0) + int(offsets.size) + offsets.fold(ByteArray(0)) { acc, o -> acc + int(o.toInt()) })
    }
    val stbl = box("stbl", stsd + stts + stsc + stsz + stco)
    val minf = box("minf", box("smhd", int(0) + int(0)) + stbl)
    val mdia = box("mdia", mdhd + hdlr + minf)
    val edts = spec.edits?.let { edits ->
        val v1 = spec.elstVersion == 1
        val body = edits.fold(int(if (v1) 1 shl 24 else 0) + int(edits.size)) { acc, (d, m, r) ->
            acc + (if (v1) long(d) + long(m) else int(d.toInt()) + int(m.toInt())) + int(r)
        }
        box("edts", box("elst", body))
    } ?: ByteArray(0)
    val trak = box("trak", box("tkhd", ByteArray(84)) + edts + mdia)
    var traks = ByteArray(0)
    repeat(spec.alacTracks) { traks += trak }
    return box("moov", mvhd + traks)
}

internal fun box(type: String, body: ByteArray): ByteArray = int(8 + body.size) + ascii(type) + body
internal fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)
internal fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
internal fun short(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
internal fun long(v: Long) = int((v ushr 32).toInt()) + int(v.toInt())

/**
 * A verbatim FLAC reader written for the tests, apart from the production writer: CRCs computed bit
 * by bit from the polynomials, frame headers parsed field by field. It refuses anything that is not
 * the verbatim layout and returns the audio as interleaved little-endian PCM.
 */
internal class FlacTestReader(private val d: ByteArray) {
    var sampleRate = 0
    var channels = 0
    var bits = 0
    var totalSamples = 0L
    var minBlock = 0
    var maxBlock = 0
    var minFrame = 0
    var maxFrame = 0
    var md5 = ByteArray(16)
    val frameOffsets = ArrayList<Long>()
    val frameSizes = ArrayList<Int>()
    lateinit var pcm: ByteArray

    fun read(): FlacTestReader {
        check(String(d, 0, 4, Charsets.ISO_8859_1) == "fLaC") { "no fLaC" }
        var p = 4
        while (true) {
            val last = d[p].toInt() and 0x80 != 0
            val type = d[p].toInt() and 0x7F
            val size = u(p + 1, 3).toInt()
            if (type == 0) {
                val s = p + 4
                minBlock = u(s, 2).toInt()
                maxBlock = u(s + 2, 2).toInt()
                minFrame = u(s + 4, 3).toInt()
                maxFrame = u(s + 7, 3).toInt()
                val packed = u(s + 10, 8)
                sampleRate = (packed ushr 44).toInt()
                channels = ((packed ushr 41) and 7).toInt() + 1
                bits = ((packed ushr 36) and 31).toInt() + 1
                totalSamples = packed and ((1L shl 36) - 1)
                md5 = d.copyOfRange(s + 18, s + 34)
            }
            p += 4 + size
            if (last) break
        }
        val bps = bits / 8
        val out = ByteArrayOutputStream()
        var number = 0L
        var samples = 0L
        while (p < d.size) {
            val start = p
            check(u(p, 2) == 0xFFF8L) { "frame $number: sync or blocking strategy at $p" }
            val bsCode = (d[p + 2].toInt() ushr 4) and 15
            val chCode = (d[p + 3].toInt() ushr 4) and 15
            val ssCode = (d[p + 3].toInt() ushr 1) and 7
            check(d[p + 3].toInt() and 1 == 0) { "frame $number: reserved bit" }
            check(chCode == channels - 1) { "frame $number: channel assignment $chCode" }
            check(ssCode == (if (bits == 16) 4 else 6)) { "frame $number: sample size code $ssCode" }
            p += 4
            // UTF-8 coded frame number.
            val lead = d[p].toInt() and 0xFF
            val extra = when {
                lead < 0x80 -> 0
                lead >= 0xFC -> 5
                lead >= 0xF8 -> 4
                lead >= 0xF0 -> 3
                lead >= 0xE0 -> 2
                lead >= 0xC0 -> 1
                else -> error("frame $number: bad UTF-8 lead byte")
            }
            var value = if (extra == 0) lead.toLong() else (lead and (0x3F ushr extra)).toLong()
            for (i in 1..extra) {
                val c = d[p + i].toInt() and 0xFF
                check(c and 0xC0 == 0x80) { "frame $number: bad UTF-8 continuation" }
                value = (value shl 6) or (c and 0x3F).toLong()
            }
            check(value == number) { "frame number $value, expected $number" }
            p += 1 + extra
            val block = when (bsCode) {
                0b1100 -> 4096
                0b0110 -> (d[p++].toInt() and 0xFF) + 1
                0b0111 -> (u(p, 2).toInt() + 1).also { p += 2 }
                else -> error("frame $number: block size code $bsCode")
            }
            check(crc(start, p, 8, 0x07) == (d[p].toInt() and 0xFF)) { "frame $number: CRC-8" }
            p++
            val planes = Array(channels) { IntArray(block) }
            for (c in 0 until channels) {
                check(d[p].toInt() and 0xFF == 0x02) { "frame $number channel $c: subframe ${d[p]} is not VERBATIM" }
                p++
                for (i in 0 until block) {
                    var v = 0
                    for (k in 0 until bps) v = (v shl 8) or (d[p++].toInt() and 0xFF)
                    planes[c][i] = (v shl (32 - bits)) shr (32 - bits)
                }
            }
            check(crc(start, p, 16, 0x8005) == u(p, 2).toInt()) { "frame $number: CRC-16" }
            p += 2
            for (i in 0 until block) for (c in 0 until channels) for (k in 0 until bps) out.write(planes[c][i] ushr (8 * k))
            frameOffsets += start.toLong()
            frameSizes += p - start
            samples += block
            number++
        }
        check(samples == totalSamples) { "$samples samples in frames, STREAMINFO says $totalSamples" }
        pcm = out.toByteArray()
        return this
    }

    private fun u(at: Int, n: Int): Long {
        var v = 0L
        for (i in 0 until n) v = (v shl 8) or (d[at + i].toLong() and 0xFF)
        return v
    }

    private fun crc(from: Int, to: Int, width: Int, poly: Int) = bitCrc(d, from, to, width, poly)
}

/** CRC bit by bit, MSB first, initial value 0, no final XOR (FLAC's CRC-8 and CRC-16). */
internal fun bitCrc(d: ByteArray, from: Int, to: Int, width: Int, poly: Int): Int {
    val top = 1 shl (width - 1)
    val mask = (1 shl width) - 1
    var r = 0
    for (i in from until to) {
        val byte = d[i].toInt() and 0xFF
        for (b in 7 downTo 0) {
            val feedback = (r and top != 0) != ((byte ushr b) and 1 == 1)
            r = (r shl 1) and mask
            if (feedback) r = r xor poly
        }
    }
    return r
}
