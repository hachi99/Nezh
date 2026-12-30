package com.nezhlabs.nezh.playback.cast.alac

import com.beatofthedrum.alacdecoder.AlacPacketDecoder
import com.nezhlabs.nezh.playback.alac.AlacTestFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.math.BigInteger
import kotlin.random.Random

/**
 * The MP4 sample-table parser: the project's ALAC fixtures, and the same packets muxed again with
 * every variation the parser accepts or must refuse. A rebuilt file is accepted only if converting
 * it gives exactly the PCM the decoder gives for those packets.
 */
class Mp4AlacTrackTest {

    private val base = AlacTestFiles.track("formats/alac_16_44k_stereo.m4a")

    /** The decoder's PCM for [track], packet after packet (bit-exact: AlacPacketDecoderTest). */
    private fun decoded(track: AlacTestFiles.Track): ByteArray {
        val decoder = AlacPacketDecoder(track.cookie)
        val out = ByteArray(decoder.config().maxOutputBytes())
        val pcm = ByteArrayOutputStream()
        val frameBytes = decoder.config().channels * decoder.config().bitDepth / 8
        for (p in track.packets) pcm.write(out, 0, decoder.decode(p, 0, p.size, out) * frameBytes)
        return pcm.toByteArray()
    }

    private val basePcm by lazy { decoded(base) }

    private fun spec(
        edits: List<Triple<Long, Long, Int>>? = null,
        movieTimescale: Int = 1000,
        transform: (Mp4Spec) -> Mp4Spec = { it },
    ) = transform(Mp4Spec(base.cookie, base.packets, base.durations, 44100, movieTimescale = movieTimescale, edits = edits))

    private fun pcmOf(file: Mp4File): ByteArray {
        val source = file.source()
        val converter = AlacFlacConverter(parseMp4Alac(source), source)
        return FlacTestReader(converter.open().use { it.readBytes() }).read().pcm
    }

    private fun refused(file: Mp4File, reason: String) {
        try {
            parseMp4Alac(file.source())
            fail("accepted, expected: $reason")
        } catch (e: Mp4AlacException) {
            assertTrue("«${e.message}» should mention «$reason»", e.message!!.contains(reason))
        }
    }

    private fun Mp4Spec.copy(
        chunkPattern: List<Int> = this.chunkPattern,
        co64: Boolean = this.co64,
        moovAtEnd: Boolean = this.moovAtEnd,
        elstVersion: Int = this.elstVersion,
        mdhdVersion: Int = this.mdhdVersion,
        soundVersion: Int = this.soundVersion,
        fixedPacketSize: Boolean = this.fixedPacketSize,
        alacTracks: Int = this.alacTracks,
        gap: Long = this.gap,
        durations: List<Int> = this.durations,
        timescale: Int = this.timescale,
        mvhd: ByteArray? = this.mvhd,
        mdhd: ByteArray? = this.mdhd,
        mdatSplit: Int = this.mdatSplit,
        chunkOffsets: ((List<Long>, Long) -> List<Long>)? = this.chunkOffsets,
    ) = Mp4Spec(
        cookie, packets, durations, timescale, movieTimescale, chunkPattern, co64, moovAtEnd, edits,
        elstVersion, mdhdVersion, soundVersion, fixedPacketSize, alacTracks, gap, mvhd, mdhd, mdatSplit, chunkOffsets,
    )

    @Test
    fun theFixturesTablesAreReadAsTheyAre() {
        for ((path, rate, channels, bits, frames) in listOf(
            Fixture("formats/alac_16_44k_stereo.m4a", 44100, 2, 16, 176_400),
            Fixture("formats/alac_16_48k_mono.m4a", 48000, 1, 16, 144_000),
            Fixture("formats/alac_24_96k_stereo.m4a", 96000, 2, 24, 288_000),
            Fixture("codecs/tone_alac.m4a", 44100, 2, 16, 43L * 4096),
        )) {
            val file = AlacTestFiles.asset(path)
            val reference = AlacTestFiles.track(path)
            val track = RandomAccessFile(file, "r").use { parseMp4Alac(FileChannelSource(it.channel)) }
            assertEquals(path, listOf(rate, channels, bits, 4096), listOf(track.sampleRate, track.channels, track.bitDepth, track.frameLength))
            assertEquals(path, frames, track.mediaFrames)
            // The FFmpeg files' edit is the identity; tone_alac has none.
            assertEquals(path, 0L to frames, track.firstFrame to track.frameCount)
            assertArrayEquals(reference.cookie.copyOf(24), track.cookie)
            val bytes = file.readBytes()
            assertEquals(reference.packets.size, track.packetCount)
            var first = 0L
            for (p in 0 until track.packetCount) {
                val packet = bytes.copyOfRange(track.offset(p).toInt(), track.offset(p).toInt() + track.size(p))
                assertArrayEquals("$path packet $p", reference.packets[p], packet)
                assertEquals(reference.durations[p], track.framesOf(p))
                assertEquals(first, track.firstFrameOf(p))
                assertEquals(p, track.packetAt(first))
                assertEquals(p, track.packetAt(first + track.framesOf(p) - 1))
                first += track.framesOf(p)
            }
        }
    }

    private data class Fixture(val path: String, val rate: Int, val channels: Int, val bits: Int, val frames: Long)

    @Test
    fun theMoovAfterTheMediaIsFound() = assertArrayEquals(basePcm, pcmOf(buildMp4(spec { it.copy(moovAtEnd = true) })))

    @Test
    fun manyChunkSizesGiveEveryPacketItsOffset() =
        assertArrayEquals(basePcm, pcmOf(buildMp4(spec { it.copy(chunkPattern = listOf(3, 1, 7, 1, 1, 13)) })))

    @Test
    fun sixtyFourBitChunkOffsetsPastFourGibibytesAreRead() {
        val file = buildMp4(spec { it.copy(co64 = true, gap = 5L shl 30, chunkPattern = listOf(5)) })
        val track = parseMp4Alac(file.source())
        assertTrue(track.offset(0) > 1L shl 32)
        assertArrayEquals(basePcm, pcmOf(file))
    }

    @Test
    fun versionOneBoxesAndQuickTimeSoundDescriptionsAreRead() {
        for (v in 1..2) assertArrayEquals(basePcm, pcmOf(buildMp4(spec { it.copy(mdhdVersion = 1, soundVersion = v) })))
        val identity = listOf(Triple(4000L, 0L, 0x10000))
        assertArrayEquals(basePcm, pcmOf(buildMp4(spec(identity) { it.copy(elstVersion = 1) })))
    }

    @Test
    fun aFixedPacketSizeIsRead() {
        val tone = AlacTestFiles.track("codecs/tone_alac.m4a")
        val file = buildMp4(Mp4Spec(tone.cookie, tone.packets, tone.durations, 44100, fixedPacketSize = true, chunkPattern = listOf(4)))
        assertArrayEquals(decoded(tone), pcmOf(file))
    }

    /** Packets of many durations: FLAC frames of 4096 samples cut across them anywhere. */
    @Test
    fun packetsOfDifferentDurationsAreJoinedExactly() {
        val random = Random(7)
        val lengths = listOf(4096, 100, 4096, 1, 300, 4096, 4095, 17, 2048, 4096, 9)
        val pcm = lengths.map { AlacTestFiles.randomPcm(it, 2, 16, random) }
        val packets = pcm.mapIndexed { i, p -> AlacTestFiles.escapeFrame(p, 16, hasSize = lengths[i] != 4096) }
        val file = buildMp4(Mp4Spec(AlacTestFiles.cookie(4096, 16, 2), packets, lengths, 44100, chunkPattern = listOf(2, 3)))
        val expected = pcm.fold(ByteArray(0)) { acc, p -> acc + AlacTestFiles.littleEndian(p, 16) }
        assertArrayEquals(expected, pcmOf(file))
    }

    @Test
    fun aLeadingTrimAndAShorterEditAreCutAtTheirExactFrames() {
        // Movie timescale = sample rate: every edit is a whole number of frames.
        val track = parseMp4Alac(buildMp4(spec(listOf(Triple(170_000L, 1000L, 0x10000)), movieTimescale = 44100)).source())
        assertEquals(1000L to 170_000L, track.firstFrame to track.frameCount)
        val pcm = pcmOf(buildMp4(spec(listOf(Triple(170_000L, 1000L, 0x10000)), movieTimescale = 44100)))
        assertArrayEquals(basePcm.copyOfRange(1000 * 4, 171_000 * 4), pcm)
        // 2000 ms at 44.1 kHz is exactly 88 200 frames.
        val half = parseMp4Alac(buildMp4(spec(listOf(Triple(2000L, 0L, 0x10000)))).source())
        assertEquals(0L to 88_200L, half.firstFrame to half.frameCount)
    }

    @Test
    fun anEditThatEndsWithinOneMovieTickOfTheEndRunsToTheEnd() {
        // 175 400 frames after the trim are 3977.32 ms: a movie timescale of 1000 can only say 3977 or 3978.
        for (ms in listOf(3977L, 3978L)) {
            val track = parseMp4Alac(buildMp4(spec(listOf(Triple(ms, 1000L, 0x10000)))).source())
            assertEquals(1000L to 175_400L, track.firstFrame to track.frameCount)
        }
    }

    @Test
    fun editListsThatAreNotOneExactEditAreRefused() {
        refused(buildMp4(spec(listOf(Triple(1000L, -1L, 0x10000), Triple(4000L, 0L, 0x10000)))), "edit list of 2 entries")
        refused(buildMp4(spec(listOf(Triple(4000L, -1L, 0x10000)))), "empty edit")
        refused(buildMp4(spec(listOf(Triple(2000L, 0L, 0x20000)))), "rate")
        refused(buildMp4(spec(listOf(Triple(1000L, 176_400L, 0x10000)))), "after the media")
        refused(buildMp4(spec(listOf(Triple(1001L, 0L, 0x10000)), movieTimescale = 600)), "not a whole number of frames")
        refused(buildMp4(spec(listOf(Triple(5000L, 0L, 0x10000)))), "media has")
    }

    @Test
    fun truncatedFilesAreRefused() {
        val whole = buildMp4(spec()).bytes()
        refused(Mp4File(whole.copyOf(whole.size - 100), 0, ByteArray(0)), "truncated")
        val moovLast = buildMp4(spec { it.copy(moovAtEnd = true) }).bytes()
        refused(Mp4File(moovLast.copyOf(moovLast.size - 10), 0, ByteArray(0)), "truncated")
        refused(Mp4File(whole.copyOf(5), 0, ByteArray(0)), "trailing")
    }

    @Test
    fun tablesThatDisagreeOrFilesThatAreNotOneAlacTrackAreRefused() {
        refused(buildMp4(spec { it.copy(durations = base.durations.drop(1)) }), "stts has 43 packets, stsz 44")
        refused(buildMp4(spec { it.copy(alacTracks = 2) }), "2 ALAC tracks")
        refused(buildMp4(spec { it.copy(timescale = 1000) }), "is not the sample rate")
        refused(Mp4File(box("ftyp", ascii("M4A ") + int(0)), 0, ByteArray(0)), "no moov")
        val twenty = AlacTestFiles.asset("codecs/tone_alac_20bit.m4a")
        try {
            RandomAccessFile(twenty, "r").use { parseMp4Alac(FileChannelSource(it.channel)) }
            fail("a 20-bit cookie was accepted")
        } catch (e: Mp4AlacException) {
            assertTrue(e.message, e.message!!.contains("bit depth 20"))
        }
    }

    /** Damaged moov bytes are only ever a refusal, or a file whose conversion fails as an IOException. */
    @Test(timeout = 120_000)
    fun damagedTablesOnlyEverFailAsRefusalsOrReadErrors() {
        val file = buildMp4(spec(listOf(Triple(4000L, 0L, 0x10000)))).bytes()
        val moovStart = String(file, Charsets.ISO_8859_1).indexOf("moov") - 4
        val moovEnd = moovStart + ((file[moovStart].toInt() and 0xFF) shl 24 or ((file[moovStart + 1].toInt() and 0xFF) shl 16) or
            ((file[moovStart + 2].toInt() and 0xFF) shl 8) or (file[moovStart + 3].toInt() and 0xFF))
        val random = Random(2026)
        var accepted = 0
        repeat(1500) {
            val damaged = file.copyOf()
            repeat(1 + random.nextInt(4)) { damaged[random.nextInt(moovStart, moovEnd)] = random.nextInt(256).toByte() }
            val source = MemorySource(damaged)
            val track = try {
                parseMp4Alac(source)
            } catch (e: Mp4AlacException) {
                return@repeat
            }
            accepted++
            try {
                AlacFlacConverter(track, source).open().use { s -> val buf = ByteArray(1 shl 16); while (s.read(buf) >= 0) Unit }
            } catch (e: IOException) {
                // A packet that does not decode, or decodes to another length than its table entry.
            }
        }
        assertTrue("some damage hits fields the parser does not read", accepted > 0)
    }

    // MP4-01: every field read from mvhd and mdhd lies inside the box.

    /**
     * An mvhd or mdhd body cut to [room] bytes: version and flags, creation and modification times
     * (32 or 64 bits by version), the timescale, then a duration and (mvhd) 80 more bytes.
     */
    private fun timeBox(type: String, version: Int, timescale: Int, room: Int): ByteArray {
        val times = if (version == 1) long(0) + long(0) else int(0) + int(0)
        val duration = if (version == 1) long(176_400) else int(176_400)
        val full = int(version shl 24) + times + int(timescale) + duration + ByteArray(if (type == "mvhd") 80 else 4)
        return box(type, full.copyOf(room))
    }

    @Test
    fun mvhdAndMdhdShorterThanTheirTimescaleAreRefusedAtEveryBoundary() {
        for (type in listOf("mvhd", "mdhd")) {
            val timescale = if (type == "mvhd") 1000 else 44100
            for (version in 0..1) {
                val needed = if (version == 1) 24 else 16
                fun file(room: Int) = buildMp4(
                    spec(listOf(Triple(4000L, 0L, 0x10000))) {
                        val b = timeBox(type, version, timescale, room)
                        if (type == "mvhd") it.copy(mvhd = b) else it.copy(mdhd = b)
                    },
                )
                for (room in listOf(0, 1, 3)) refused(file(room), "short $type: $room bytes")
                for (room in listOf(4, needed - 4, needed - 1)) refused(file(room), "short $type: $room bytes, version $version needs $needed")
                // Exactly the bytes read: accepted, and the conversion is exact.
                assertArrayEquals("$type v$version of $needed bytes", basePcm, pcmOf(file(needed)))
            }
        }
    }

    @Test
    fun mvhdAndMdhdVersionsOtherThanZeroAndOneAreRefused() {
        for (version in listOf(2, 255)) {
            val mvhd = box("mvhd", int(version shl 24) + ByteArray(120))
            refused(buildMp4(spec { it.copy(mvhd = mvhd) }), "mvhd version $version")
            val mdhd = box("mdhd", int(version shl 24) + ByteArray(40))
            refused(buildMp4(spec { it.copy(mdhd = mdhd) }), "mdhd version $version")
        }
    }

    /**
     * A short box followed by one whose size field is exactly the value the missing timescale
     * should have held: read past its end, the file would look valid (the mdhd one would even
     * match the sample rate). Refused, not read from the next box.
     */
    @Test
    fun theBoxAfterAShortMvhdOrMdhdDoesNotLendItsTimescale() {
        for (version in 0..1) {
            val cut = if (version == 1) 20 else 12
            val mdhd = timeBox("mdhd", version, 0, cut) + box("free", ByteArray(44100 - 8))
            refused(buildMp4(spec { it.copy(mdhd = mdhd) }), "short mdhd: $cut bytes")
            // A "timescale" of 1000 would make this 2000 ms edit keep 88 200 frames.
            val mvhd = timeBox("mvhd", version, 0, cut) + box("free", ByteArray(1000 - 8))
            refused(buildMp4(spec(listOf(Triple(2000L, 0L, 0x10000))) { it.copy(mvhd = mvhd) }), "short mvhd: $cut bytes")
        }
    }

    // MP4-02: the edit's end check in exact arithmetic.

    /** [packets] packets of 1 byte and [frames] frames each, with one edit: for parsing only (the bytes are not ALAC). */
    private fun longTrack(
        packets: Int,
        frames: Int,
        movieTimescale: Int,
        edit: Triple<Long, Long, Int>,
        elstVersion: Int = 0,
        rate: Int = 44100,
    ): Mp4File {
        val one = ByteArray(1)
        return buildMp4(
            Mp4Spec(
                AlacTestFiles.cookie(16384, 16, 2, sampleRate = rate), List(packets) { one }, List(packets) { frames }, rate,
                movieTimescale = movieTimescale, edits = listOf(edit), elstVersion = elstVersion, fixedPacketSize = true,
            ),
        )
    }

    /**
     * 2^33 frames (2^19 packets of 16 384, the cookie's largest frame length: 54 hours at 44.1 kHz)
     * and a movie timescale of 2^31 + 1: rest × timescale is 2^64 + 2^33, which a Long wraps to
     * 2^33. An edit of 194 783 ticks (about 4 frames) is 8 589 930 300 in frames × timescale, 4 292
     * from the wrapped value: in Long arithmetic it passed as "runs to the end" and kept 2^33 frames.
     */
    @Test
    fun anEditComparedWithAProductPastSixtyFourBitsIsNotMistakenForTheEnd() {
        val movieTimescale = Int.MIN_VALUE + 1 // 2^31 + 1 as an unsigned 32-bit field
        refused(longTrack(1 shl 19, 16384, movieTimescale, Triple(194_783L, 0L, 0x10000)), "not a whole number of frames")
    }

    @Test
    fun extremeTimescalesKeepTheExactFrames() {
        // Movie timescale 1: 4 s are exactly the 176 400 frames.
        val one = parseMp4Alac(buildMp4(spec(listOf(Triple(4L, 0L, 0x10000)), movieTimescale = 1)).source())
        assertEquals(0L to 176_400L, one.firstFrame to one.frameCount)
        // Movie timescale 2^32 - 1: 4 × (2^32 - 1) ticks are the 4 s, 2 × (2^32 - 1) exactly half.
        val max = -1 // 0xFFFFFFFF as an unsigned 32-bit field
        val whole = parseMp4Alac(buildMp4(spec(listOf(Triple(4 * 0xFFFF_FFFFL, 0L, 0x10000)), movieTimescale = max) { it.copy(elstVersion = 1) }).source())
        assertEquals(0L to 176_400L, whole.firstFrame to whole.frameCount)
        val half = parseMp4Alac(buildMp4(spec(listOf(Triple(2 * 0xFFFF_FFFFL, 0L, 0x10000)), movieTimescale = max) { it.copy(elstVersion = 1) }).source())
        assertEquals(0L to 88_200L, half.firstFrame to half.frameCount)
        // The largest media timescale (= sample rate) FLAC can carry, 2^20 - 1, with the largest
        // movie timescale: a duration rounded down to whole ticks still reaches the end within one tick.
        val rate = FlacLayout.MAX_SAMPLE_RATE
        val rest = 2_000L * 16384
        val ticks = BigInteger.valueOf(rest).multiply(BigInteger.valueOf(0xFFFF_FFFFL)).divide(BigInteger.valueOf(rate.toLong())).toLong()
        val wide = parseMp4Alac(longTrack(2_000, 16384, max, Triple(ticks, 0L, 0x10000), elstVersion = 1, rate = rate).source())
        assertEquals(0L to rest, wide.firstFrame to wide.frameCount)
        // A duration whose product with the media timescale does not fit in a Long is refused.
        refused(buildMp4(spec(listOf(Triple(Long.MAX_VALUE / 44100 + 1, 0L, 0x10000))) { it.copy(elstVersion = 1) }), "edit duration")
        refused(buildMp4(spec(movieTimescale = 0)), "movie timescale 0")
    }

    // Sample rates the FLAC writer cannot carry are refused by the parser.

    /** The base track with [rate] in its cookie and as its media timescale. */
    private fun atRate(rate: Int): Mp4File {
        val cookie = base.cookie.copyOf(24)
        for (k in 0..3) cookie[20 + k] = (rate ushr (24 - 8 * k)).toByte()
        return buildMp4(Mp4Spec(cookie, base.packets, base.durations, rate))
    }

    @Test
    fun theLargestSampleRateFlacCarriesIsAcceptedAndConvertedExactly() {
        assertEquals(1_048_575, FlacLayout.MAX_SAMPLE_RATE)
        for (rate in listOf(1, FlacLayout.MAX_SAMPLE_RATE)) {
            val file = atRate(rate)
            val source = file.source()
            val c = AlacFlacConverter(parseMp4Alac(source), source)
            val r = FlacTestReader(c.open().use { it.readBytes() }).read()
            assertEquals(rate, r.sampleRate)
            assertArrayEquals("$rate Hz", basePcm, r.pcm)
        }
    }

    @Test
    fun sampleRatesPastFlacsTwentyBitsAreRefusedByTheParser() {
        for (rate in listOf(FlacLayout.MAX_SAMPLE_RATE + 1, 2_000_000, Int.MAX_VALUE)) {
            refused(atRate(rate), "sample rate $rate Hz does not fit FLAC's 20-bit field (at most 1048575)")
        }
        // 0 and the negative values of a signed reading: already refused by the cookie's own check.
        for (rate in listOf(0, Int.MIN_VALUE, -1)) refused(atRate(rate), "magic cookie: sample rate $rate")
    }

    // MP4-03: every packet inside one top-level mdat box.

    @Test
    fun packetsInTwoMdatBoxesAreRead() =
        assertArrayEquals(basePcm, pcmOf(buildMp4(spec { it.copy(mdatSplit = 20, chunkPattern = listOf(10)) })))

    @Test
    fun packetsOutsideTheMdatBoxesAreRefused() {
        val notInMdat = "is not inside an mdat box"
        // Onto the moov's header, into its body, into ftyp, onto the mdat's own header.
        refused(buildMp4(spec { it.copy(chunkOffsets = { o, moov -> o.map { moov } }) }), notInMdat)
        refused(buildMp4(spec { it.copy(chunkOffsets = { o, moov -> o.map { moov + 8 } }) }), notInMdat)
        refused(buildMp4(spec { it.copy(chunkOffsets = { o, _ -> o.map { 0L } }) }), notInMdat)
        refused(buildMp4(spec { it.copy(chunkOffsets = { o, _ -> o.map { it - 8 } }) }), notInMdat)
        refused(buildMp4(spec { it.copy(chunkOffsets = { o, _ -> o.map { it - 1 } }) }), notInMdat)
        // The last packet running from the mdat into the moov after it.
        refused(buildMp4(spec { it.copy(moovAtEnd = true, chunkOffsets = { o, _ -> o.map { it + 1 } }) }), notInMdat)
        // A chunk across the header of a second mdat: its packets after the first mdat's end land on that header.
        refused(buildMp4(spec { it.copy(mdatSplit = 21, chunkPattern = listOf(10)) }), notInMdat)
        // Into the 'free' gap between moov and mdat (co64, past 4 GiB).
        refused(buildMp4(spec { it.copy(co64 = true, gap = 5L shl 30, chunkOffsets = { o, _ -> o.map { 3L shl 30 } }) }), notInMdat)
        // Past the end of the file.
        refused(buildMp4(spec { it.copy(chunkOffsets = { o, _ -> o.map { it + 1_000_000 } }) }), "runs past the end of the file")
    }
}
