package com.hachicorp.nezh.ui

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.ui.theme.NezhTheme
import com.hachicorp.nezh.ui.theme.Purple40
import com.hachicorp.nezh.ui.theme.Purple80
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Where the seek bar's accent comes from: NezhTheme's color scheme, which is Nezh's own purple
 * scheme before Android 12 (or when dynamic color is off). The Android 12+ dynamic case is in
 * [NezhDynamicColorTest], which does not use the Compose test rule (Espresso 3.5.1 does not run on
 * API 37).
 */
@RunWith(AndroidJUnit4::class)
class NezhThemeColorTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** NezhTheme's light and dark schemes, as its content sees them. */
    private fun schemes(dynamicColor: Boolean = true): Pair<ColorScheme, ColorScheme> {
        var light: ColorScheme? = null
        var dark: ColorScheme? = null
        compose.setContent {
            Column {
                NezhTheme(darkTheme = false, dynamicColor = dynamicColor) { light = MaterialTheme.colorScheme }
                NezhTheme(darkTheme = true, dynamicColor = dynamicColor) { dark = MaterialTheme.colorScheme }
            }
        }
        compose.waitForIdle()
        return light!! to dark!!
    }

    @Test
    fun withoutDynamicColorTheAccentIsNezhsOwnPurple() {
        val (light, dark) = schemes(dynamicColor = false)
        assertEquals(Purple40, light.primary)
        assertEquals(Purple80, dark.primary)
    }

    @Test
    fun beforeAndroid12TheFallbackSchemeIsUsed() {
        assumeTrue("needs Android < 12", Build.VERSION.SDK_INT < Build.VERSION_CODES.S)
        val (light, dark) = schemes()
        assertEquals(Purple40, light.primary)
        assertEquals(Purple80, dark.primary)
    }

    @Test
    fun theSeekBarDrawsWithNezhThemesAccentOnThisDevice() {
        var scheme: ColorScheme? = null
        compose.setContent {
            NezhTheme(darkTheme = false) {
                scheme = MaterialTheme.colorScheme
                SegmentedSeekBar(fraction = 0.5f, enabled = true, description = "bar", onSeeking = {}, onSeekFinished = {}, onSeekCancelled = {})
            }
        }
        compose.waitForIdle()
        val (played, pending) = SeekBarPixels.segmentRuns(
            compose.onNodeWithContentDescription("bar").captureToImage(), scheme!!.primary, scheme!!.outlineVariant,
        )
        val width = compose.onNodeWithContentDescription("bar").fetchSemanticsNode().size.width.toFloat()
        val n = with(compose.density) { segmentCount(width, SeekBarSegments.width.toPx(), SeekBarSegments.gap.toPx()) }
        assertEquals(playedSegments(0.5f, n), played)
        assertEquals(n - playedSegments(0.5f, n), pending)
    }
}
