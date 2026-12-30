package com.nezhlabs.nezh.playback.cast

import com.nezhlabs.nezh.playback.cast.ReceiverSupport.CODEC_DOCUMENTED
import com.nezhlabs.nezh.playback.cast.ReceiverSupport.DOCUMENTED
import com.nezhlabs.nezh.playback.cast.ReceiverSupport.NOT_DOCUMENTED
import com.nezhlabs.nezh.playback.cast.ReceiverSupport.OUTSIDE_DOCUMENTED_LIMITS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Cast delivery's format policy: from a file's first bytes and the stream Android's extractor finds,
 * what the file is, the MIME type to declare to the receiver, and what Google's list of supported
 * media says about it. Only Google's documentation: nothing here says a receiver plays it.
 */
class CastFormatPolicyTest {

    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    /** "fLaC" and a STREAMINFO block with [rate] Hz, [channels] and [bits] per sample. */
    private fun flacHead(rate: Int, channels: Int, bits: Int): ByteArray {
        val info = ByteArray(34)
        info[10] = (rate shr 12).toByte()
        info[11] = (rate shr 4).toByte()
        info[12] = (((rate and 0xF) shl 4) or ((channels - 1) shl 1) or ((bits - 1) shr 4)).toByte()
        info[13] = (((bits - 1) and 0xF) shl 4).toByte()
        return ascii("fLaC") + byteArrayOf(0, 0, 0, 34) + info
    }

    private val mp4Head = byteArrayOf(0, 0, 0, 32) + ascii("ftypM4A ") + ByteArray(4)
    private val id3Head = ascii("ID3") + ByteArray(9)
    private val wavHead = ascii("RIFF") + ByteArray(4) + ascii("WAVE")
    private val oggHead = ascii("OggS") + ByteArray(8)

    private fun stream(codec: String, rate: Int? = 44_100, bits: Int? = null) = AudioStream(codec, rate, 2, bits)

    @Test
    fun theFlacHeaderGivesTheStreamWhateverTheExtractorReports() {
        // Android's FLAC extractor reports its decoded output (audio/raw): the header is the truth.
        assertEquals(AudioStream("audio/flac", 96_000, 2, 24), flacStreamInfo(flacHead(96_000, 2, 24)))
        assertEquals(AudioStream("audio/flac", 44_100, 1, 16), flacStreamInfo(flacHead(44_100, 1, 16)))
        assertNull("too short", flacStreamInfo(flacHead(44_100, 1, 16).copyOf(20)))
        assertNull("not FLAC", flacStreamInfo(mp4Head))
    }

    @Test
    fun flacUpTo96kHzAnd24BitsIsADocumentedCodecInAContainerGoogleDoesNotList() {
        val format = castFormat(flacHead(96_000, 2, 24), stream("audio/raw"))
        assertEquals(CastFormat("flac", "flac", "audio/flac", CODEC_DOCUMENTED, AudioStream("audio/flac", 96_000, 2, 24)), format)
        assertEquals(CODEC_DOCUMENTED, castFormat(flacHead(44_100, 1, 16), null).receiver)
    }

    @Test
    fun flacAboveGooglesLimitsIsOutsideThem() {
        assertEquals(OUTSIDE_DOCUMENTED_LIMITS, castFormat(flacHead(192_000, 2, 24), stream("audio/raw")).receiver)
        assertEquals(OUTSIDE_DOCUMENTED_LIMITS, castFormat(flacHead(88_200, 2, 32), stream("audio/raw")).receiver)
        assertEquals("audio/flac", castFormat(flacHead(192_000, 2, 24), null).mimeType)
    }

    @Test
    fun anM4aIsDeclaredAsMp4WhateverTheProviderSaid() {
        // ExternalStorageProvider reports .m4a as audio/mpeg (measured on API 37): the policy does not ask it.
        val aac = castFormat(mp4Head, stream("audio/mp4a-latm"))
        assertEquals("audio/mp4", aac.mimeType)
        assertEquals("aac", aac.codec)
        assertEquals(DOCUMENTED, aac.receiver)
    }

    @Test
    fun alacIsNotInGooglesList() {
        val alac = castFormat(mp4Head, stream("audio/alac", 96_000, 24))
        assertEquals(CastFormat("mp4", "alac", "audio/mp4", NOT_DOCUMENTED, stream("audio/alac", 96_000, 24)), alac)
    }

    @Test
    fun mp3WavAndOggAreDocumented() {
        assertEquals(CastFormat("id3", "mp3", "audio/mpeg", DOCUMENTED, stream("audio/mpeg")), castFormat(id3Head, stream("audio/mpeg")))
        assertEquals(DOCUMENTED, castFormat(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64), stream("audio/mpeg")).receiver)
        assertEquals(CastFormat("wav", "lpcm", "audio/wav", DOCUMENTED, stream("audio/raw")), castFormat(wavHead, stream("audio/raw")))
        assertEquals(CastFormat("ogg", "vorbis", "audio/ogg", DOCUMENTED, stream("audio/vorbis")), castFormat(oggHead, stream("audio/vorbis")))
        assertEquals(CastFormat("ogg", "opus", "audio/ogg", DOCUMENTED, stream("audio/opus")), castFormat(oggHead, stream("audio/opus")))
    }

    @Test
    fun rawAacIsADocumentedCodecInAContainerGoogleDoesNotList() {
        // An ADTS frame header also starts with an MPEG sync word.
        val adts = castFormat(byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte()), stream("audio/mp4a-latm"))
        assertEquals("aac", adts.codec)
        assertEquals("audio/aac", adts.mimeType)
        assertEquals(CODEC_DOCUMENTED, adts.receiver)
    }

    @Test
    fun aKnownContainerGivesTheTypeEvenWhenItsCodecIsUnknown() {
        // Android's extractor finds no stream in an ALAC M4A on API 23 (measured): still MP4, never
        // the provider's audio/mpeg; but nothing on Google's list.
        assertEquals(CastFormat("mp4", "unknown", "audio/mp4", NOT_DOCUMENTED, null), castFormat(mp4Head, null))
        assertEquals(CastFormat("ogg", "unknown", "audio/ogg", NOT_DOCUMENTED, stream("audio/flac")), castFormat(oggHead, stream("audio/flac")))
        assertEquals(CastFormat("wav", "unknown", "audio/wav", NOT_DOCUMENTED, null), castFormat(wavHead, null))
    }

    @Test
    fun whatTheFileDoesNotShowIsNeitherNamedNorDeclared() {
        // An unknown container, or a tag or sync word whose stream the extractor does not name.
        for (format in listOf(
            castFormat(ascii("MThd") + ByteArray(8), stream("audio/midi")),
            castFormat(ByteArray(0), null),
            castFormat(id3Head, stream("audio/raw")),
            castFormat(id3Head, null),
        )) {
            assertEquals(format.toString(), "unknown", format.codec)
            assertNull(format.toString(), format.mimeType)
            assertEquals(format.toString(), NOT_DOCUMENTED, format.receiver)
        }
    }

    @Test
    fun theLogLineNamesTheVerdictNeverTheFile() {
        assertEquals(
            "container=flac codec=flac sampleRate=96000 channels=2 bits=24 castMime=audio/flac receiverSupport=CODEC_DOCUMENTED",
            castFormat(flacHead(96_000, 2, 24), stream("audio/raw")).logText(),
        )
        assertEquals(
            "container=unknown codec=unknown sampleRate=? channels=? bits=? castMime=- receiverSupport=NOT_DOCUMENTED",
            castFormat(ByteArray(0), null).logText(),
        )
    }
}
