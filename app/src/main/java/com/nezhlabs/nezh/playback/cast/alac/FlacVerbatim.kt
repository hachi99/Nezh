package com.nezhlabs.nezh.playback.cast.alac

/*
 * ALAC → FLAC VERBATIM (2026-12-23), an isolated component (see Mp4AlacTrack.kt).
 *
 * A FLAC stream (RFC 9639) whose every byte offset is known before encoding: "fLaC", one
 * STREAMINFO block, then frames of [FlacLayout.BLOCK] samples (fixed blocking strategy, the last
 * one partial), each channel in a VERBATIM subframe (samples stored as they are: no prediction, no
 * residual), so a frame's size depends only on its number and sample count. STREAMINFO holds the
 * exact total and frame sizes; its MD5 is zero ("not known"): it would need the whole decode first.
 */

/** Sizes and offsets of a verbatim FLAC stream of [totalSamples] samples per channel. */
internal class FlacLayout(val sampleRate: Int, val channels: Int, val bitsPerSample: Int, val totalSamples: Long) {

    init {
        require(sampleRate in 1..MAX_SAMPLE_RATE) { "sample rate $sampleRate" }
        require(channels in 1..2) { "$channels channels" }
        require(bitsPerSample == 16 || bitsPerSample == 24) { "$bitsPerSample bits" }
        require(totalSamples in 1 until (1L shl 36)) { "$totalSamples samples" }
    }

    val bytesPerSample: Int = bitsPerSample / 8
    val frameCount: Long = (totalSamples + BLOCK - 1) / BLOCK
    val lastFrameSamples: Int = (totalSamples - (frameCount - 1) * BLOCK).toInt()

    /** A full frame without its frame-number bytes. */
    private val fullFrameBase: Long = 4L + 1 + channels * (1L + BLOCK * bytesPerSample) + 2

    fun samplesIn(frame: Long): Int = if (frame == frameCount - 1) lastFrameSamples else BLOCK

    fun frameSize(frame: Long): Int {
        val n = samplesIn(frame)
        return (4 + utf8Length(frame) + blockSizeTail(n) + 1 + channels * (1 + n * bytesPerSample) + 2)
    }

    /** Where [frame] starts (0 ≤ [frame] ≤ [frameCount]; [frameCount] gives [length]). */
    fun frameOffset(frame: Long): Long {
        require(frame in 0..frameCount) { "frame $frame of $frameCount" }
        val full = minOf(frame, frameCount - 1)
        var offset = HEADER_SIZE + full * fullFrameBase + utf8LengthSum(full)
        if (frame == frameCount) offset += frameSize(frameCount - 1)
        return offset
    }

    val length: Long = frameOffset(frameCount)

    /** The frame holding byte [position] (≥ [HEADER_SIZE], < [length]). */
    fun frameAt(position: Long): Long {
        require(position in HEADER_SIZE until length) { "byte $position outside the frames" }
        var lo = 0L
        var hi = frameCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (frameOffset(mid) <= position) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** "fLaC" and STREAMINFO (the last metadata block). */
    fun header(): ByteArray {
        val out = ByteArray(HEADER_SIZE.toInt())
        "fLaC".forEachIndexed { i, c -> out[i] = c.code.toByte() }
        out[4] = 0x80.toByte() // last metadata block, type 0 (STREAMINFO)
        putBits(out, 5, 34, 3)
        putBits(out, 8, BLOCK.toLong(), 2)
        putBits(out, 10, BLOCK.toLong(), 2)
        putBits(out, 12, minFrameSize().toLong(), 3)
        putBits(out, 15, maxFrameSize().toLong(), 3)
        val packed = (sampleRate.toLong() shl 44) or ((channels - 1).toLong() shl 41) or
            ((bitsPerSample - 1).toLong() shl 36) or totalSamples
        putBits(out, 18, packed, 8)
        // Bytes 26..41: MD5 of the audio, zero = not known.
        return out
    }

    /** Frame sizes grow with the frame number's UTF-8 length; the last frame may be shorter. */
    private fun minFrameSize(): Int = minOf(frameSize(0), frameSize(frameCount - 1))

    private fun maxFrameSize(): Int =
        if (frameCount == 1L) frameSize(0) else maxOf(frameSize(frameCount - 2), frameSize(frameCount - 1))

    /** Bytes of the largest frame: what [FlacFrameWriter] needs as room. */
    val maxFrameBytes: Int get() = maxFrameSize()

    companion object {
        const val BLOCK = 4096
        const val HEADER_SIZE = 42L
        /**
         * STREAMINFO's sample rate field has 20 bits. Rates without a frame-header code are written
         * as 0b0000 ("from STREAMINFO"), so this is the writer's limit for every rate.
         */
        const val MAX_SAMPLE_RATE = (1 shl 20) - 1

        /** Bytes of FLAC's UTF-8-style coding of [n]. */
        fun utf8Length(n: Long): Int = when {
            n < 0x80 -> 1
            n < 0x800 -> 2
            n < 0x10000 -> 3
            n < 0x200000 -> 4
            n < 0x4000000 -> 5
            else -> 6
        }

        /** The sum of [utf8Length] over 0 until [n]. */
        fun utf8LengthSum(n: Long): Long {
            var sum = 0L
            var from = 0L
            for (i in UTF8_LIMITS.indices) {
                if (n <= from) break
                sum += (minOf(n, UTF8_LIMITS[i]) - from) * (i + 1)
                from = UTF8_LIMITS[i]
            }
            return sum
        }

        /** Below each limit, frame numbers take (index + 1) bytes. */
        private val UTF8_LIMITS = longArrayOf(0x80L, 0x800L, 0x10000L, 0x200000L, 0x4000000L, Long.MAX_VALUE)

        /** Bytes after the frame number that state the block size: none for [BLOCK]. */
        fun blockSizeTail(samples: Int): Int = when {
            samples == BLOCK -> 0
            samples <= 256 -> 1
            else -> 2
        }

        private fun putBits(out: ByteArray, at: Int, value: Long, bytes: Int) {
            for (i in 0 until bytes) out[at + i] = (value ushr (8 * (bytes - 1 - i))).toByte()
        }
    }
}

/** Encodes verbatim FLAC frames; one instance per thread (it keeps no state between frames). */
internal class FlacFrameWriter(private val layout: FlacLayout) {

    private val sampleRateCode = when (layout.sampleRate) {
        88200 -> 0b0001
        176400 -> 0b0010
        192000 -> 0b0011
        8000 -> 0b0100
        16000 -> 0b0101
        22050 -> 0b0110
        24000 -> 0b0111
        32000 -> 0b1000
        44100 -> 0b1001
        48000 -> 0b1010
        96000 -> 0b1011
        else -> 0b0000 // read it from STREAMINFO
    }
    private val sampleSizeCode = if (layout.bitsPerSample == 16) 0b100 else 0b110
    private val channelCode = layout.channels - 1 // 0: mono; 1: left and right, independent

    /**
     * Writes frame [frame] into [out] from interleaved little-endian PCM ([pcm], [FlacLayout.samplesIn]
     * samples per channel from index 0) and returns its size, which is [FlacLayout.frameSize].
     */
    fun write(frame: Long, pcm: ByteArray, out: ByteArray): Int {
        val n = layout.samplesIn(frame)
        val bps = layout.bytesPerSample
        val channels = layout.channels
        var p = 0
        out[p++] = 0xFF.toByte()
        out[p++] = 0xF8.toByte() // sync, reserved 0, fixed blocking strategy
        val blockCode = when (FlacLayout.blockSizeTail(n)) {
            0 -> 0b1100 // 4096
            1 -> 0b0110 // 8-bit (n - 1) follows
            else -> 0b0111 // 16-bit (n - 1) follows
        }
        out[p++] = ((blockCode shl 4) or sampleRateCode).toByte()
        out[p++] = ((channelCode shl 4) or (sampleSizeCode shl 1)).toByte()
        p = writeUtf8(frame, out, p)
        when (blockCode) {
            0b0110 -> out[p++] = (n - 1).toByte()
            0b0111 -> {
                out[p++] = ((n - 1) ushr 8).toByte()
                out[p++] = (n - 1).toByte()
            }
        }
        out[p] = crc8(out, 0, p).toByte()
        p++
        val stride = channels * bps
        for (c in 0 until channels) {
            out[p++] = 0x02 // zero pad, VERBATIM (000001), no wasted bits
            var src = c * bps
            if (bps == 2) {
                for (i in 0 until n) {
                    out[p++] = pcm[src + 1]
                    out[p++] = pcm[src]
                    src += stride
                }
            } else {
                for (i in 0 until n) {
                    out[p++] = pcm[src + 2]
                    out[p++] = pcm[src + 1]
                    out[p++] = pcm[src]
                    src += stride
                }
            }
        }
        val crc = crc16(out, 0, p)
        out[p++] = (crc ushr 8).toByte()
        out[p++] = crc.toByte()
        return p
    }

    private fun writeUtf8(n: Long, out: ByteArray, at: Int): Int {
        val length = FlacLayout.utf8Length(n)
        if (length == 1) {
            out[at] = n.toByte()
            return at + 1
        }
        // Lead byte: length ones, a zero, then the top bits; continuation bytes 10xxxxxx.
        val lead = (0xFF00 ushr length) and 0xFF
        out[at] = (lead or (n ushr (6 * (length - 1))).toInt()).toByte()
        for (i in 1 until length) out[at + i] = (0x80 or ((n ushr (6 * (length - 1 - i))).toInt() and 0x3F)).toByte()
        return at + length
    }

    companion object {
        private val CRC8 = IntArray(256) { i ->
            var crc = i
            repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF }
            crc
        }
        private val CRC16 = IntArray(256) { i ->
            var crc = i shl 8
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x8005) and 0xFFFF else (crc shl 1) and 0xFFFF }
            crc
        }

        fun crc8(b: ByteArray, from: Int, to: Int): Int {
            var crc = 0
            for (i in from until to) crc = CRC8[crc xor (b[i].toInt() and 0xFF)]
            return crc
        }

        fun crc16(b: ByteArray, from: Int, to: Int): Int {
            var crc = 0
            for (i in from until to) crc = ((crc shl 8) and 0xFFFF) xor CRC16[(crc ushr 8) xor (b[i].toInt() and 0xFF)]
            return crc
        }
    }
}
