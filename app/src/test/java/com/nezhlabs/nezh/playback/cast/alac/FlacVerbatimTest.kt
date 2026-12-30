package com.nezhlabs.nezh.playback.cast.alac

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** The verbatim FLAC layout and frame writer, checked against arithmetic and an independent reader. */
class FlacVerbatimTest {

    @Test
    fun theCrcsGiveTheirStandardCheckValues() {
        val nine = "123456789".toByteArray()
        assertEquals(0xF4, FlacFrameWriter.crc8(nine, 0, 9)) // CRC-8, polynomial 0x07
        assertEquals(0xFEE8, FlacFrameWriter.crc16(nine, 0, 9)) // CRC-16/UMTS, polynomial 0x8005
        assertEquals(bitCrc(nine, 0, 9, 8, 0x07), FlacFrameWriter.crc8(nine, 0, 9))
        assertEquals(bitCrc(nine, 0, 9, 16, 0x8005), FlacFrameWriter.crc16(nine, 0, 9))
    }

    @Test
    fun theFrameNumberLengthsAddUpLikeCountingThemOneByOne() {
        var sum = 0L
        for (n in 0L..70_000L) {
            assertEquals("sum before $n", sum, FlacLayout.utf8LengthSum(n))
            sum += FlacLayout.utf8Length(n)
        }
        // Each boundary of the coding: 1 byte below 2^7, 2 below 2^11, 3 below 2^16, 4 below 2^21.
        assertEquals(listOf(1, 2, 2, 3, 3, 4, 4, 5), listOf(127L, 128L, 2047L, 2048L, 65535L, 65536L, 0x1FFFFFL, 0x200000L).map { FlacLayout.utf8Length(it) })
    }

    @Test
    fun theOffsetsAreTheSumOfTheFrameSizesAndEveryByteFindsItsFrame() {
        for ((channels, bits) in listOf(1 to 16, 2 to 16, 2 to 24)) {
            // 3000 frames: frame numbers of one, two and three bytes, and a short last frame.
            val layout = FlacLayout(48000, channels, bits, 3000L * 4096 - 1234)
            var offset = FlacLayout.HEADER_SIZE
            for (f in 0 until layout.frameCount) {
                assertEquals("frame $f", offset, layout.frameOffset(f))
                assertEquals(f, layout.frameAt(offset))
                assertEquals(f, layout.frameAt(offset + layout.frameSize(f) - 1))
                offset += layout.frameSize(f)
            }
            assertEquals(offset, layout.length)
            assertEquals(4096 - 1234, layout.samplesIn(layout.frameCount - 1))
        }
    }

    /**
     * The same layout as the Python generator's fixtures (2026-12-23), which VLC's libFLAC decoded to
     * PCM identical to their WAV twins: same file sizes and frame sizes, from this code's arithmetic.
     */
    @Test
    fun theLengthsMatchTheFixturesAnIndependentDecoderAccepted() {
        val a = FlacLayout(44100, 2, 16, 5_292_000)
        assertEquals(21_182_128L, a.length)
        assertEquals(16269 to 16395, readStreamInfoFrameSizes(a.header()))
        val b = FlacLayout(96000, 2, 24, 11_520_000)
        assertEquals(69_151_624L, b.length)
        assertEquals(12302 to 24588, readStreamInfoFrameSizes(b.header()))
    }

    private fun readStreamInfoFrameSizes(h: ByteArray): Pair<Int, Int> {
        fun u24(at: Int) = ((h[at].toInt() and 0xFF) shl 16) or ((h[at + 1].toInt() and 0xFF) shl 8) or (h[at + 2].toInt() and 0xFF)
        return u24(12) to u24(15)
    }

    @Test
    fun aFrameFarIntoAStreamHasItsNumberSizeAndCrcs() {
        val layout = FlacLayout(96000, 2, 24, 1L shl 34) // 2^22 frames: numbers up to 4 bytes
        val writer = FlacFrameWriter(layout)
        val pcm = ByteArray(4096 * 6) { (it * 31).toByte() }
        val out = ByteArray(layout.maxFrameBytes)
        for (f in listOf(0L, 127L, 128L, 2047L, 2048L, 65535L, 65536L, 0x1FFFFFL, 0x200000L)) {
            val size = writer.write(f, pcm, out)
            assertEquals("frame $f size", layout.frameSize(f), size)
            val numberBytes = FlacLayout.utf8Length(f)
            assertEquals("frame $f number", f, utf8(out, 4, numberBytes))
            val headerEnd = 4 + numberBytes
            assertEquals(bitCrc(out, 0, headerEnd, 8, 0x07), out[headerEnd].toInt() and 0xFF)
            val crc = ((out[size - 2].toInt() and 0xFF) shl 8) or (out[size - 1].toInt() and 0xFF)
            assertEquals(bitCrc(out, 0, size - 2, 16, 0x8005), crc)
        }
    }

    private fun utf8(b: ByteArray, at: Int, length: Int): Long {
        if (length == 1) return b[at].toLong()
        var v = (b[at].toInt() and (0xFF ushr (length + 1))).toLong()
        for (i in 1 until length) v = (v shl 6) or (b[at + i].toInt() and 0x3F).toLong()
        return v
    }

    @Test
    fun aShortStreamIsOneFrameReadBackExactlyWhateverItsLength() {
        for (samples in listOf(1, 255, 256, 257, 4095, 4096, 4097, 8192)) {
            for ((channels, bits) in listOf(1 to 16, 2 to 16, 1 to 24, 2 to 24)) {
                val layout = FlacLayout(44100, channels, bits, samples.toLong())
                val writer = FlacFrameWriter(layout)
                val frameBytes = channels * bits / 8
                val pcm = ByteArray(samples * frameBytes) { (it * 7 + samples).toByte() }
                val file = java.io.ByteArrayOutputStream()
                file.write(layout.header())
                val out = ByteArray(layout.maxFrameBytes)
                for (f in 0 until layout.frameCount) {
                    val from = (f * 4096 * frameBytes).toInt()
                    val n = layout.samplesIn(f) * frameBytes
                    file.write(out, 0, writer.write(f, pcm.copyOfRange(from, from + n), out))
                }
                val flac = file.toByteArray()
                assertEquals("$samples $channels $bits", layout.length, flac.size.toLong())
                val read = FlacTestReader(flac).read()
                assertEquals(samples.toLong(), read.totalSamples)
                assertArrayEquals("$samples $channels $bits", pcm, read.pcm)
                assertEquals(read.frameSizes.min(), read.minFrame)
                assertEquals(read.frameSizes.max(), read.maxFrame)
            }
        }
    }
}
