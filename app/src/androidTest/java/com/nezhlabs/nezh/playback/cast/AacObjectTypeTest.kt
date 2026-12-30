package com.nezhlabs.nezh.playback.cast

import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** F (2026-12-23): the AAC audio object type of the format fingerprint, from `csd-0`. */
@RunWith(AndroidJUnit4::class)
class AacObjectTypeTest {

    private fun aac(vararg csd: Int): MediaFormat = MediaFormat.createAudioFormat("audio/mp4a-latm", 44_100, 2).apply {
        setByteBuffer("csd-0", ByteBuffer.wrap(ByteArray(csd.size) { csd[it].toByte() }))
    }

    @Test
    fun theProfilesAreReadFromTheFirstBits() {
        assertEquals(2, aacObjectType(aac(0x12, 0x10))) // AAC LC, 44.1 kHz, stereo
        assertEquals(5, aacObjectType(aac(0x2B, 0x92, 0x08, 0x00))) // HE-AAC (SBR)
        assertEquals(29, aacObjectType(aac(0xEB, 0x8A, 0x08, 0x00))) // HE-AAC v2 (PS)
    }

    @Test
    fun theEscapeValueReadsTheNextSixBits() {
        // 11111 then 000010: type 32 + 2 = 34.
        assertEquals(34, aacObjectType(aac(0xF8, 0x40)))
    }

    @Test
    fun anythingElseHasNoObjectType() {
        assertNull(aacObjectType(MediaFormat.createAudioFormat("audio/mpeg", 44_100, 2)))
        assertNull(aacObjectType(MediaFormat.createAudioFormat("audio/mp4a-latm", 44_100, 2)))
        assertNull(aacObjectType(aac()))
    }
}
