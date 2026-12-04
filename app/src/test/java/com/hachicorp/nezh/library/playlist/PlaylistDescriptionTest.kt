package com.hachicorp.nezh.library.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A playlist's description: what is stored, and how much can be typed. */
class PlaylistDescriptionTest {

    @Test
    fun outerSpacesAreTrimmedAndInnerLineBreaksKept() {
        assertEquals("Uno\n\nDos  tres", playlistDescription("  \n Uno\n\nDos  tres \t\n"))
    }

    @Test
    fun anEmptyOrBlankDescriptionIsNone() {
        assertNull(playlistDescription(""))
        assertNull(playlistDescription("   "))
        assertNull(playlistDescription(" \n\t \n"))
    }

    @Test
    fun typingStopsAtTheLimit() {
        val full = "a".repeat(MAX_DESCRIPTION_LENGTH)
        assertEquals(full, limitDescription(full))
        assertEquals(full, limitDescription(full + "bcd"))
        assertEquals("short", limitDescription("short"))
    }

    @Test
    fun theLimitNeverSplitsACharacterInTwo() {
        val almost = "a".repeat(MAX_DESCRIPTION_LENGTH - 1)
        // 😀 is two UTF-16 units: it does not fit whole, so it is left out, not cut in half.
        assertEquals(almost, limitDescription(almost + "😀"))
    }
}
