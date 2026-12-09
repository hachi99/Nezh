package com.hachicorp.nezh.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where Now Playing puts its cover: above the details, or beside them when the area allows it. */
class NowPlayingArrangementTest {

    @Test
    fun aTallOrSquareAreaKeepsTheCoverAboveTheDetails() {
        assertNull(coverBesideDetails(411.dp, 700.dp))
        assertNull(coverBesideDetails(400.dp, 400.dp))
    }

    @Test
    fun aPhoneInLandscapeGetsTheCoverBesideTheDetailsAsTallAsTheArea() {
        assertEquals(330.dp, coverBesideDetails(800.dp, 330.dp))
    }

    /** A narrow split-screen window, wider than tall, has no room for both side by side. */
    @Test
    fun aWideButNarrowAreaKeepsTheCoverAboveTheDetails() {
        assertNull(coverBesideDetails(500.dp, 300.dp))
    }

    /** Beside them only while the details keep their 320 dp: the transport row and its margins. */
    @Test
    fun theDetailsKeepTheirMinimumWidth() {
        assertEquals(300.dp, coverBesideDetails(620.dp, 300.dp))
        assertNull(coverBesideDetails(619.dp, 300.dp))
    }

    /** A large window: the cover takes at most half the width. */
    @Test
    fun theCoverNeverTakesMoreThanHalfTheWidth() {
        assertEquals(640.dp, coverBesideDetails(1280.dp, 744.dp))
    }
}
