package com.hachicorp.nezh.library

import org.junit.Assert.assertEquals
import org.junit.Test

/** Track / disc numbers and years as tags store them (values measured in TagFormatMatrixTest). */
class TagValuesTest {

    @Test
    fun numbers() {
        assertEquals(3, tagNumber("3"))
        assertEquals(3, tagNumber("03"))
        assertEquals("ID3 TRCK, MP4 trkn as Android reports it", 3, tagNumber("3/12"))
        assertEquals(1, tagNumber(" 1 / 2 "))
        assertEquals(null, tagNumber(null))
        assertEquals(null, tagNumber(""))
        assertEquals("no track 0", null, tagNumber("0"))
        assertEquals(null, tagNumber("A1"))
        assertEquals(null, tagNumber("/12"))
        assertEquals(null, tagNumber("99999999999"))
    }

    @Test
    fun years() {
        assertEquals(1999, tagYear("1999"))
        assertEquals("ID3v2.4 TDRC, Vorbis DATE", 2001, tagYear("2001-05-04"))
        assertEquals(2001, tagYear("2001-05-04T10:20:30"))
        assertEquals(2001, tagYear(" 2001 "))
        assertEquals(null, tagYear(null))
        assertEquals(null, tagYear(""))
        assertEquals(null, tagYear("0000"))
        assertEquals(null, tagYear("99"))
        assertEquals(null, tagYear("unknown"))
    }

    /** Android reports an MP4 file's creation time as DATE ("19040101T000000.000Z" when unset): not the album's year. */
    @Test
    fun containerTimestampsAreNotYears() {
        assertEquals(null, tagYear("19040101T000000.000Z"))
        assertEquals(null, tagYear("20150612T083000.000Z"))
        assertEquals(null, tagYear("20150612"))
    }
}
