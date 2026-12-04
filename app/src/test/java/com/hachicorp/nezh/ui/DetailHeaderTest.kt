package com.hachicorp.nezh.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** The cover of an album's or a playlist's page: 35 % of the width, from 112 to 160 dp. */
class DetailHeaderTest {

    @Test
    fun theCoverIsAThirdOfTheWidthWithinItsBounds() {
        assertEquals(126.dp, detailCoverSide(360.dp))
        assertEquals(143.85.dp.value, detailCoverSide(411.dp).value, 0.01f)
        assertEquals("narrow screens keep a usable cover", 112.dp, detailCoverSide(280.dp))
        assertEquals("landscape and tablets do not get a huge one", 160.dp, detailCoverSide(900.dp))
    }
}
