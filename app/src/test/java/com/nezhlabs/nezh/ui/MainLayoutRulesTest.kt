package com.nezhlabs.nezh.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the sections go (rail or bar). */
class MainLayoutRulesTest {

    @Test
    fun aTallOrSquareAreaKeepsTheBar() {
        assertFalse(useNavigationRail(411.dp, 731.dp))
        assertFalse(useNavigationRail(500.dp, 500.dp))
    }

    @Test
    fun aPhoneInLandscapeGetsTheRail() {
        assertTrue(useNavigationRail(731.dp, 387.dp))
    }

    /** Beside the rail (80 dp) the content keeps a phone's width (360 dp); a narrower window keeps the bar. */
    @Test
    fun aWideButNarrowWindowKeepsTheBar() {
        assertTrue(useNavigationRail(440.dp, 300.dp))
        assertFalse(useNavigationRail(439.dp, 300.dp))
    }
}
