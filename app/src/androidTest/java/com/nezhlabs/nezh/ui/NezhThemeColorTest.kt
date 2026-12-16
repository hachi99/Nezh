package com.nezhlabs.nezh.ui

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.ui.theme.AccentHex
import com.nezhlabs.nezh.ui.theme.AccentMode
import com.nezhlabs.nezh.ui.theme.AccentPreset
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import org.junit.Assert.assertEquals
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nezhlabs.nezh.ui.theme.TEXT_CONTRAST
import com.nezhlabs.nezh.ui.theme.accentForeground
import com.nezhlabs.nezh.ui.theme.accentTextButtonColors
import com.nezhlabs.nezh.ui.theme.contrast
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * NezhTheme on this device: AMOLED's black, the blue default accent before Android 12, the palette
 * and custom colors exactly, and a change applied at once. The Android 12+ dynamic case is in
 * [NezhDynamicColorTest], which does not use the Compose test rule (Espresso 3.5.1 does not run on
 * API 37).
 */
@RunWith(AndroidJUnit4::class)
class NezhThemeColorTest {

    @get:Rule
    val compose = createComposeRule()

    private var shown by mutableStateOf<ThemeSettings?>(null)
    private var amoled: ColorScheme? = null
    private var light: ColorScheme? = null

    /** NezhTheme's scheme in AMOLED and Light for [settings], as its content sees them. */
    private fun schemes(settings: ThemeSettings): Pair<ColorScheme, ColorScheme> {
        if (shown == null) {
            compose.setContent {
                shown?.let { current ->
                    Column {
                        NezhTheme(current.copy(appearance = Appearance.AMOLED)) { amoled = MaterialTheme.colorScheme }
                        NezhTheme(current.copy(appearance = Appearance.LIGHT)) { light = MaterialTheme.colorScheme }
                    }
                }
            }
        }
        shown = settings
        compose.waitForIdle()
        return amoled!! to light!!
    }

    @Test
    fun theDefaultThemeIsAmoledBlack() {
        var scheme: ColorScheme? = null
        compose.setContent { NezhTheme { scheme = MaterialTheme.colorScheme } }
        compose.waitForIdle()
        assertEquals(Color.Black, scheme!!.background)
        assertEquals(Color.Black, scheme!!.surface)
    }

    @Test
    fun beforeAndroid12TheDefaultAccentIsBlue() {
        assumeTrue("needs Android < 12", Build.VERSION.SDK_INT < Build.VERSION_CODES.S)
        val (amoled, light) = schemes(ThemeSettings())
        assertEquals(Color(0xFF80B7FF), amoled.primary)
        assertEquals(Color(0xFF2A62A4), light.primary)
    }

    @Test
    fun aPaletteOrCustomColorIsExactlyTheAccentInBothAppearances() {
        val (amoled, light) = schemes(ThemeSettings(accentMode = AccentMode.CUSTOM, custom = AccentHex.of(0xB69CFF)))
        assertEquals(Color(0xFFB69CFF), amoled.primary)
        assertEquals(Color(0xFFB69CFF), light.primary)
        val (green, lightGreen) = schemes(ThemeSettings(accentMode = AccentMode.PRESET, preset = AccentPreset.GREEN))
        assertEquals(Color(0xFF8BCB85), green.primary)
        assertEquals(Color(0xFF8BCB85), lightGreen.primary)
    }

    @Test
    fun aChangeAppliesAtOnce() {
        var settings by mutableStateOf(ThemeSettings(accentMode = AccentMode.PRESET, preset = AccentPreset.RED))
        var scheme: ColorScheme? = null
        compose.setContent { NezhTheme(settings) { scheme = MaterialTheme.colorScheme } }
        compose.waitForIdle()
        assertEquals(Color.Black, scheme!!.background)
        settings = settings.copy(appearance = Appearance.LIGHT)
        compose.waitForIdle()
        assertEquals("the accent stays", Color(0xFFE47783), scheme!!.primary)
        assertEquals(androidx.compose.material3.lightColorScheme().background, scheme!!.background)
    }

    /**
     * A pale accent in Light: the exact accent fills the seek bar, while a text button (Material
     * draws it in the primary) is drawn in the readable tone of the accent instead.
     */
    @Test
    fun aPaleAccentInLightFillsExactlyAndItsTextReads() {
        assumeTrue("captureToImage needs API 26", Build.VERSION.SDK_INT >= 26)
        var scheme: ColorScheme? = null
        var text: Color? = null
        compose.setContent {
            NezhTheme(ThemeSettings(appearance = Appearance.LIGHT, accentMode = AccentMode.PRESET, preset = AccentPreset.YELLOW)) {
                scheme = MaterialTheme.colorScheme
                text = accentForeground
                Column {
                    androidx.compose.material3.TextButton(colors = accentTextButtonColors(), onClick = {}, modifier = Modifier.testTag("button")) {
                        Text("MMMMMMMM", fontSize = 28.sp, fontWeight = FontWeight.Black)
                    }
                    SegmentedSeekBar(fraction = 1f, enabled = true, description = "bar", onSeeking = {}, onSeekFinished = {}, onSeekCancelled = {})
                }
            }
        }
        compose.waitForIdle()
        assertEquals(Color(0xFFE9C66B), scheme!!.primary)
        assertTrue("the text tone reads: ${contrast(text!!, scheme!!.surface)}", contrast(text!!, scheme!!.surface) >= TEXT_CONTRAST)
        val button = compose.onNodeWithTag("button").captureToImage().asAndroidBitmap()
        fun count(image: android.graphics.Bitmap, color: Color): Int {
            var n = 0
            for (x in 0 until image.width) for (y in 0 until image.height) if (image.getPixel(x, y) == color.toArgb()) n++
            return n
        }
        assertTrue("text in the readable tone", count(button, text!!) > 50)
        assertEquals("no text in the pale accent itself", 0, count(button, scheme!!.primary))
        val bar = compose.onNodeWithContentDescription("bar").captureToImage().asAndroidBitmap()
        assertTrue("the seek bar is the exact accent", count(bar, scheme!!.primary) > 50)
    }

    @Test
    fun theSeekBarDrawsWithNezhThemesAccentOnThisDevice() {
        var scheme: ColorScheme? = null
        compose.setContent {
            NezhTheme(ThemeSettings(appearance = Appearance.LIGHT)) {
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
