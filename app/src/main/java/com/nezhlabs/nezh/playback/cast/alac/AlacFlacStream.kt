package com.nezhlabs.nezh.playback.cast.alac

import com.beatofthedrum.alacdecoder.AlacPacketDecoder
import java.io.IOException
import java.io.InputStream

/*
 * ALAC → FLAC VERBATIM (2026-12-23), an isolated component (see Mp4AlacTrack.kt).
 *
 * An ALAC track served as a verbatim FLAC file that exists only as arithmetic: its length is known
 * before the first byte, and a read can start at any byte. Starting inside a frame encodes that
 * whole frame (its CRC covers all of it) and drops the bytes before the start; starting inside the
 * header serves the rest of the header first. Nothing is written to storage.
 *
 * Byte ↔ sample mapping, exact and in whole samples (no time units):
 *   byte b ≥ 42 → FLAC frame f = layout.frameAt(b) → output samples [f·4096, f·4096 + n)
 *   output sample s → media frame track.firstFrame + s → ALAC packet track.packetAt(…)
 * so a request costs at most one FLAC frame's worth of packets before its first byte.
 */
internal class AlacFlacConverter(val track: Mp4AlacTrack, private val source: RandomAccessSource) {

    val layout = FlacLayout(track.sampleRate, track.channels, track.bitDepth, track.frameCount)

    /** The FLAC file's size: what a server declares as Content-Length before converting anything. */
    val length: Long get() = layout.length

    /**
     * The FLAC bytes from [start] to the end. Each stream has its own decoder: open one per request.
     *
     * [start] in 0 until [length]: the bytes [start]..[length] − 1, as a server serves the range
     * "bytes=start-". [start] = [length]: an empty stream (end of file at once); a server never asks
     * for it, since RFC 9110 makes a range starting at the length unsatisfiable (RangeRequest
     * answers 416 before opening anything). Any other [start] (negative, or past [length]) throws
     * [FlacRangeException], an IOException: the same path as a read error, never a crash.
     */
    fun open(start: Long = 0): InputStream {
        if (start < 0 || start > length) throw FlacRangeException(start, length)
        return FlacStream(start)
    }

    private inner class FlacStream(private var position: Long) : InputStream() {
        private val header = layout.header()
        private val decoder = try {
            AlacPacketDecoder(track.cookie)
        } catch (e: AlacPacketDecoder.AlacDecodeException) {
            throw IOException("magic cookie: ${e.message}", e)
        }
        private val writer = FlacFrameWriter(layout)
        private val frameBytes = layout.channels * layout.bytesPerSample
        private val packetBytes = ByteArray(track.maxPacketSize)
        private val packetPcm = ByteArray(decoder.config().maxOutputBytes())
        private val blockPcm = ByteArray(FlacLayout.BLOCK * frameBytes)
        private val frame = ByteArray(layout.maxFrameBytes)

        /** The decoded packet in [packetPcm], or -1. */
        private var decodedPacket = -1
        private var decodedFirstFrame = 0L
        private var decodedFrames = 0

        /** The FLAC frame in [frame], or -1, and its first byte's offset in the file. */
        private var encodedFrame = -1L
        private var encodedOffset = 0L
        private var encodedSize = 0
        private var closed = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed) throw IOException("stream closed")
            if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
            if (len == 0) return 0
            if (position >= length) return -1
            if (position < FlacLayout.HEADER_SIZE) {
                val n = minOf(len.toLong(), FlacLayout.HEADER_SIZE - position).toInt()
                System.arraycopy(header, position.toInt(), b, off, n)
                position += n
                return n
            }
            if (encodedFrame < 0 || position >= encodedOffset + encodedSize) encode(layout.frameAt(position))
            val inFrame = (position - encodedOffset).toInt()
            val n = minOf(len, encodedSize - inFrame)
            System.arraycopy(frame, inFrame, b, off, n)
            position += n
            return n
        }

        override fun available(): Int =
            if (closed || encodedFrame < 0) 0 else maxOf(0L, encodedOffset + encodedSize - position).toInt()

        override fun close() {
            closed = true
        }

        private fun encode(f: Long) {
            val samples = layout.samplesIn(f)
            var filled = 0
            var mediaFrame = track.firstFrame + f * FlacLayout.BLOCK
            while (filled < samples) {
                val packet = track.packetAt(mediaFrame)
                if (packet != decodedPacket) decode(packet)
                val from = (mediaFrame - decodedFirstFrame).toInt()
                val n = minOf(samples - filled, decodedFrames - from)
                System.arraycopy(packetPcm, from * frameBytes, blockPcm, filled * frameBytes, n * frameBytes)
                filled += n
                mediaFrame += n
            }
            encodedSize = writer.write(f, blockPcm, frame)
            encodedFrame = f
            encodedOffset = layout.frameOffset(f)
        }

        private fun decode(packet: Int) {
            val size = track.size(packet)
            source.readFully(track.offset(packet), packetBytes, 0, size)
            val frames = try {
                decoder.decode(packetBytes, 0, size, packetPcm)
            } catch (e: AlacPacketDecoder.AlacDecodeException) {
                decodedPacket = -1
                throw IOException("ALAC packet $packet: ${e.message}", e)
            }
            val expected = track.framesOf(packet)
            if (frames != expected) {
                decodedPacket = -1
                throw IOException("ALAC packet $packet decoded to $frames frames, the sample table says $expected")
            }
            decodedPacket = packet
            decodedFirstFrame = track.firstFrameOf(packet)
            decodedFrames = frames
        }
    }
}

/** [AlacFlacConverter.open] was asked to start outside the file: a 416, had a server asked it. */
internal class FlacRangeException(val start: Long, val length: Long) : IOException("start $start outside 0..$length")
