package com.nezhlabs.nezh.playback.cast.alac

import com.nezhlabs.nezh.playback.alac.AlacTestFiles
import com.nezhlabs.nezh.playback.alac.AlacTestFiles.sha256
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.lang.management.ManagementFactory
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * ALAC → verbatim FLAC, read back by the test's own FLAC reader. Reference: the SHA-256 of each
 * fixture's source PCM (AlacPacketDecoderTest), so a match is bit-exact end to end.
 */
class AlacFlacConverterTest {

    private fun converter(path: String): Pair<AlacFlacConverter, MemorySource> {
        val source = MemorySource(AlacTestFiles.asset(path).readBytes())
        return AlacFlacConverter(parseMp4Alac(source), source) to source
    }

    private fun AlacFlacConverter.all(start: Long = 0): ByteArray = open(start).use { it.readBytes() }

    private fun assertBitExact(path: String, rate: Int, channels: Int, bits: Int, frames: Long, pcmSha256: String) {
        val (c, _) = converter(path)
        val flac = c.all()
        assertEquals("$path: the declared length is the length served", c.length, flac.size.toLong())
        val r = FlacTestReader(flac).read()
        assertEquals(listOf(rate, channels, bits), listOf(r.sampleRate, r.channels, r.bits))
        assertEquals(frames, r.totalSamples)
        assertEquals(4096 to 4096, r.minBlock to r.maxBlock)
        assertEquals(r.frameSizes.min() to r.frameSizes.max(), r.minFrame to r.maxFrame)
        assertArrayEquals("MD5 not known", ByteArray(16), r.md5)
        assertEquals(path, pcmSha256, sha256(r.pcm))
    }

    @Test
    fun sixteenBitStereoIsBitExact() = assertBitExact(
        "formats/alac_16_44k_stereo.m4a", 44100, 2, 16, 176_400,
        "01d15ed90a8d2c85c3abff095512a75e244e5f684be7ef81a8cb9c2885fa2fb8",
    )

    @Test
    fun sixteenBitMonoIsBitExact() = assertBitExact(
        "formats/alac_16_48k_mono.m4a", 48000, 1, 16, 144_000,
        "83025d3dadef1109be73550de9b41ea950e1ef8fc710e30cdef79812618e146e",
    )

    @Test
    fun twentyFourBitStereoIsBitExact() = assertBitExact(
        "formats/alac_24_96k_stereo.m4a", 96000, 2, 24, 288_000,
        "5054927135f6f4850db9f317e456e80813047466c1638413a5e533a65173eaf7",
    )

    /** Every kind of start: header, header end, frame boundaries, inside frames, the last bytes, the end. */
    @Test
    fun aReadFromAnyByteGivesExactlyTheRestOfTheFile() {
        for (path in listOf("formats/alac_24_96k_stereo.m4a", "formats/alac_16_48k_mono.m4a", "formats/alac_16_44k_stereo.m4a")) {
            val (c, _) = converter(path)
            val full = c.all()
            val l = c.layout
            val last = l.frameCount - 1
            val starts = sortedSetOf(
                0L, 1L, 4L, 41L, 42L, 43L,
                l.frameOffset(1) - 1, l.frameOffset(1), l.frameOffset(1) + 1,
                l.frameOffset(5) + l.frameSize(5) / 2, l.frameOffset(5) + 1 + 4096L * l.bytesPerSample, // mid frame, second channel
                l.frameOffset(last) - 1, l.frameOffset(last), l.frameOffset(last) + 7,
                c.length - 2, c.length - 1, c.length,
            )
            for (s in starts) assertArrayEquals("$path from $s", full.copyOfRange(s.toInt(), full.size), c.all(s))
        }
    }

    /** MP4-04: the start's contract at and past both ends of the file. */
    @Test
    fun openStartsInsideTheFileOrAtItsEndAndRefusesAnythingElseAsAnIOException() {
        val (c, _) = converter("formats/alac_16_48k_mono.m4a")
        val full = c.all()
        assertArrayEquals(full, c.all(0))
        assertArrayEquals(byteArrayOf(full.last()), c.all(c.length - 1))
        c.open(c.length).use { s ->
            assertEquals("start = length: end of file at once", -1, s.read())
            assertEquals(-1, s.read(ByteArray(8)))
        }
        for (start in listOf(-1L, c.length + 1, Long.MIN_VALUE, Long.MAX_VALUE)) {
            try {
                c.open(start).close()
                fail("opened at $start")
            } catch (e: FlacRangeException) {
                assertEquals(start to c.length, e.start to e.length)
                assertTrue("an IOException, the path a server already handles", (e as Any) is IOException)
            }
        }
    }

    @Test
    fun seeksForwardAndBackAreIndependentOfWhatWasReadBefore() {
        val (c, _) = converter("formats/alac_24_96k_stereo.m4a")
        val full = c.all()
        val random = Random(11)
        var previous = c.length / 2
        repeat(40) {
            // Alternate far forward and far back, as a receiver's seeks would.
            val start = if (it % 2 == 0) random.nextLong(previous, c.length) else random.nextLong(0, previous + 1)
            val n = minOf(50_000L, c.length - start).toInt()
            val got = c.open(start).use { s -> ByteArray(n).also { buf -> var o = 0; while (o < n) o += s.read(buf, o, n - o) } }
            assertArrayEquals("from $start", full.copyOfRange(start.toInt(), start.toInt() + n), got)
            previous = start
        }
    }

    @Test(timeout = 60_000)
    fun concurrentRequestsEachGetTheirOwnExactBytes() {
        val (c, _) = converter("formats/alac_24_96k_stereo.m4a")
        val full = c.all()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val jobs = (0 until 64).map { i ->
                Callable {
                    val start = Random(i).nextLong(0, c.length)
                    val got = c.all(start)
                    full.copyOfRange(start.toInt(), full.size).contentEquals(got)
                }
            }
            val results = pool.invokeAll(jobs).map { it.get() }
            assertTrue("every request exact: $results", results.all { it })
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun aClosedStreamReadsNothingMoreAndTheOthersGoOn() {
        val (c, source) = converter("formats/alac_16_44k_stereo.m4a")
        val full = c.all()
        val a = c.open(1000)
        val b = c.open(1000)
        a.read(ByteArray(20_000))
        a.close()
        val readsAfterClose = source.reads
        try {
            a.read(ByteArray(10))
            fail("a closed stream was read")
        } catch (expected: IOException) {
            // closed
        }
        assertEquals("a closed stream reads no more of the file", readsAfterClose, source.reads)
        assertArrayEquals(full.copyOfRange(1000, full.size), b.use { it.readBytes() })
    }

    /** A bad packet fails the request that reaches it, as an IOException; the bytes before it were exact. */
    @Test
    fun aPacketThatDoesNotDecodeFailsTheReadThatReachesItOnly() {
        val (c, _) = converter("formats/alac_bad_prediction.m4a")
        val (good, _) = converter("formats/alac_16_44k_stereo.m4a")
        val reference = good.all()
        val stream = c.open()
        val buf = ByteArray(c.length.toInt())
        var read = 0
        try {
            while (true) {
                val n = stream.read(buf, read, buf.size - read)
                if (n < 0) break
                read += n
            }
            fail("the bad packet was served")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("ALAC packet 5"))
        }
        // Packets are 4096 frames and the edit is the identity: FLAC frame 5 holds packet 5.
        assertEquals(c.layout.frameOffset(5), read.toLong())
        assertArrayEquals(reference.copyOf(read), buf.copyOf(read))
        // A request starting after the bad packet is served (packets decode independently).
        val after = c.layout.frameOffset(6)
        val tail = c.all(after)
        assertEquals(c.length - after, tail.size.toLong())
    }

    @Test
    fun aPacketShorterThanItsTableEntryIsAnError() {
        val random = Random(3)
        val pcm = AlacTestFiles.randomPcm(100, 2, 16, random)
        val packet = AlacTestFiles.escapeFrame(pcm, 16, hasSize = true)
        val file = buildMp4(Mp4Spec(AlacTestFiles.cookie(4096, 16, 2), listOf(packet), listOf(4096), 44100))
        val source = file.source()
        val c = AlacFlacConverter(parseMp4Alac(source), source)
        try {
            c.all()
            fail("served")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("decoded to 100 frames, the sample table says 4096"))
        }
    }

    /**
     * Measurements (printed; the asserted bounds are loose): bytes allocated to open a request and
     * per packet while streaming, conversion speed against real time, and the cost of a seek.
     * JVM on the build machine: not a phone. The instrumented test measures on emulators.
     */
    @Test
    fun costPerRequestPerPacketAndPerSeek() {
        val (c, _) = converter("formats/alac_24_96k_stereo.m4a")
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val me = Thread.currentThread().id
        val buffer = ByteArray(64 * 1024)
        fun drain(s: java.io.InputStream) { while (s.read(buffer) >= 0) Unit }
        repeat(3) { c.open().use(::drain) } // warm up
        val beforeOpen = mx.getThreadAllocatedBytes(me)
        val stream = c.open()
        val opened = mx.getThreadAllocatedBytes(me)
        drain(stream)
        val streamed = mx.getThreadAllocatedBytes(me)
        stream.close()
        val perRequest = opened - beforeOpen
        val perPacket = (streamed - opened) / c.track.packetCount
        // The decoder alone, on the same packets: what the conversion adds is the difference.
        val packets = AlacTestFiles.track("formats/alac_24_96k_stereo.m4a").packets
        val decoder = com.beatofthedrum.alacdecoder.AlacPacketDecoder(c.track.cookie)
        val pcm = ByteArray(decoder.config().maxOutputBytes())
        repeat(3) { for (p in packets) decoder.decode(p, 0, p.size, pcm) }
        val beforeDecode = mx.getThreadAllocatedBytes(me)
        for (p in packets) decoder.decode(p, 0, p.size, pcm)
        val decoderPerPacket = (mx.getThreadAllocatedBytes(me) - beforeDecode) / packets.size
        val runs = 5
        val t0 = System.nanoTime()
        repeat(runs) { c.open().use(::drain) }
        val ms = (System.nanoTime() - t0) / 1e6 / runs
        val audioMs = c.track.frameCount * 1000.0 / c.track.sampleRate
        val random = Random(5)
        val s0 = System.nanoTime()
        repeat(200) { c.open(random.nextLong(42, c.length)).use { it.read() } }
        val seekMs = (System.nanoTime() - s0) / 1e6 / 200
        println(
            "ALAC→FLAC 24/96 stereo (JVM): open allocates $perRequest B; streaming allocates $perPacket B per packet " +
                "(the decoder alone: $decoderPerPacket B); " +
                "%.1f ms for %.0f ms of audio (%.0fx real time); a seek to a random byte and its first byte: %.2f ms"
                    .format(ms, audioMs, audioMs / ms, seekMs),
        )
        assertTrue("open allocates $perRequest", perRequest < 1_000_000)
        // No buffer is allocated per packet: one would be at least a packet's PCM (24 KB at 24/96).
        // What remains (some hundred bytes, measured 2026-12-23) has no identified source.
        assertTrue("streaming adds ${perPacket - decoderPerPacket} B per packet to the decoder's", perPacket - decoderPerPacket < 4096)
    }
}
