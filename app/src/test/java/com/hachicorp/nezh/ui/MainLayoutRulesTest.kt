package com.hachicorp.nezh.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the sections go (rail or bar), and the scan ribbon's accent. */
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

    private val lightPrimary = Color(0xFF6650A4) // the light scheme's primary: white reads on it
    private val darkPrimary = Color(0xFFD0BCFF) // the dark scheme's primary: light, white does not read on it
    private val darkContainer = Color(0xFF4F378B)

    @Test
    fun theRibbonIsThePrimaryWhenWhiteReadsOnIt() {
        assertEquals(lightPrimary, scanRibbonColor(lightPrimary, Color(0xFFEADDFF)))
    }

    @Test
    fun onALightPrimaryTheRibbonTakesTheDarkerContainer() {
        assertEquals(darkContainer, scanRibbonColor(darkPrimary, darkContainer))
    }
}
