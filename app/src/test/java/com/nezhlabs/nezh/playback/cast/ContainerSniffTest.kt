package com.nezhlabs.nezh.playback.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/** Cast delivery's container detection from a file's first bytes. */
class ContainerSniffTest {

    private fun bytes(vararg parts: Any): ByteArray = parts.flatMap { part ->
        when (part) {
            is String -> part.toByteArray(Charsets.ISO_8859_1).toList()
            is Int -> listOf(part.toByte())
            else -> error("unsupported")
        }
    }.toByteArray()

    @Test
    fun eachSignatureNamesItsContainer() {
        assertEquals("flac", containerOf(bytes("fLaC", 0, 0, 0, 34, 0, 0, 0, 0)))
        assertEquals("mp4", containerOf(bytes(0, 0, 0, 32, "ftypM4A ", 0, 0)))
        assertEquals("id3", containerOf(bytes("ID3", 4, 0, 0, 0, 0, 0, 0, 0, 0)))
        assertEquals("wav", containerOf(bytes("RIFF", 0, 0, 0, 0, "WAVE")))
        assertEquals("ogg", containerOf(bytes("OggS", 0, 2, 0, 0, 0, 0, 0, 0)))
        assertEquals("mpeg-sync", containerOf(bytes(0xFF, 0xFB, 0x90, 0x64)))
    }

    @Test
    fun shortOrUnknownHeadsAreUnknown() {
        assertEquals("unknown", containerOf(ByteArray(0)))
        assertEquals("unknown", containerOf(bytes("fLa")))
        assertEquals("unknown", containerOf(bytes("RIFF", 0, 0, 0, 0, "AVI ")))
        assertEquals("unknown", containerOf(bytes("MThd", 0, 0, 0, 6)))
    }

    @Test
    fun theHeadIsReadAcrossShortReadsAndStopsAtTheEnd() {
        val data = bytes(0, 0, 0, 32, "ftypM4A ") + ByteArray(50) { it.toByte() }
        // A stream that hands out one byte per read.
        val trickle = object : InputStream() {
            val inner = ByteArrayInputStream(data)
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, 1))
        }
        assertArrayEquals(data.copyOf(HEAD_BYTES), readHead(trickle))
        assertArrayEquals(bytes("ID3"), readHead(ByteArrayInputStream(bytes("ID3"))))
    }
}
