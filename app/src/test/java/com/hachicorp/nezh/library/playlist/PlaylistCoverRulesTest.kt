package com.hachicorp.nezh.library.playlist

import com.hachicorp.nezh.library.artwork.ArtworkStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/** The pure rules of a playlist cover: its file name, how much is decoded, how much is read. */
class PlaylistCoverRulesTest {

    @Test
    fun theFileNameIsTheSha256OfTheProcessedImage() {
        // SHA-256("abc"), the FIPS 180-2 test vector.
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad.jpg", coverFileName("abc".toByteArray()))
        assertEquals("the same content, the same name", coverFileName(byteArrayOf(1, 2, 3)), coverFileName(byteArrayOf(1, 2, 3)))
        assertTrue("another content, another name", coverFileName(byteArrayOf(1, 2, 3)) != coverFileName(byteArrayOf(1, 2, 4)))
        assertTrue("a name the file store accepts", ArtworkStore.isValidName(coverFileName(byteArrayOf(9))))
    }

    @Test
    fun theImageIsDecodedAsSmallAsPossibleWithTheShorterSideStillCoveringTheCover() {
        assertEquals(8, coverSampleSize(8000, 6000)) // 1000 × 750
        assertEquals(4, coverSampleSize(4000, 3000)) // 1000 × 750; 8 would give 375 < 512
        assertEquals(4, coverSampleSize(2048, 4096)) // 512 × 1024
        assertEquals(1, coverSampleSize(1000, 800))
        assertEquals(1, coverSampleSize(300, 200))
    }

    @Test
    fun theSourceIsReadUpToTheLimitAndNoFurther() {
        val limit = 10
        assertArrayEquals(ByteArray(limit) { it.toByte() }, readAtMost(ByteArrayInputStream(ByteArray(limit) { it.toByte() }), limit))
        assertArrayEquals(ByteArray(0), readAtMost(ByteArrayInputStream(ByteArray(0)), limit))
        val endless = CountingStream()
        assertNull("over the limit", readAtMost(endless, limit))
        assertTrue("stops right after the limit (${endless.read})", endless.read <= limit + 8192)
    }

    @Test
    fun theLimitIsFiveMegabytes() {
        assertEquals(5 * 1024 * 1024, MAX_COVER_SOURCE_BYTES)
    }

    /** An endless stream of zeros that counts what was read. */
    private class CountingStream : InputStream() {
        var read = 0L
        override fun read(): Int = 0.also { read++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { b.fill(0, off, off + len); read += len }
    }
}
