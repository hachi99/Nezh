package com.nezhlabs.nezh.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.nezhlabs.nezh.ui.CoverPlaceholder
import com.nezhlabs.nezh.ui.MusicPlaceholder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Más › Tema: the settings' defaults, the custom color's text, and the colors each choice gives. */
class ThemeColorsTest {

    private val amoled = ThemeSettings(appearance = Appearance.AMOLED)
    private val light = ThemeSettings(appearance = Appearance.LIGHT)

    // A stand-in for the system's dynamic scheme: colors no rule of Nezh produces.
    private val systemDark = darkColorScheme(primary = Color(0xFF123456), secondaryContainer = Color(0xFF223344), background = Color(0xFF101010))
    private val systemLight = lightColorScheme(primary = Color(0xFF654321), background = Color(0xFFFAFAFA))

    /** Exact colors: black and white and their neighbours, grays, saturated primaries. */
    private val extremes = listOf(0x000000, 0xFFFFFF, 0x010101, 0xFEFEFE, 0x808080, 0x777777, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0x00FFFF, 0xFF00FF, 0x123456)
        .map(AccentHex::of)
    private val everyAccent = AccentPreset.entries.map { it.hex } + extremes

    private fun schemes(hex: AccentHex) = listOf(
        nezhColorScheme(amoled.copy(accentMode = AccentMode.CUSTOM, custom = hex), null),
        nezhColorScheme(light.copy(accentMode = AccentMode.CUSTOM, custom = hex), null),
    )

    @Test
    fun aNewInstallationIsAmoledWithTheDefaultAccent() {
        val settings = ThemeSettings()
        assertEquals(Appearance.AMOLED, settings.appearance)
        assertEquals(AccentMode.DEFAULT, settings.accentMode)
        assertEquals("purple is the palette's first and saved choice", AccentPreset.PURPLE, settings.preset)
        assertEquals(AccentHex.of(0xB69CFF), AccentPreset.PURPLE.hex)
    }

    @Test
    fun thePaletteIsTheApprovedOne() {
        assertEquals(
            listOf("#B69CFF", "#80B7FF", "#65CFE0", "#65C9B0", "#8BCB85", "#B5CB72", "#E9C66B", "#EBA36D", "#E98983", "#E99AC0", "#C5A9E8", "#E47783"),
            AccentPreset.entries.map { it.hex.toString() },
        )
        assertEquals("stored keys are unique", AccentPreset.entries.size, AccentPreset.entries.map { it.key }.toSet().size)
    }

    @Test
    fun aHexIsReadExactlyOrNotAtAll() {
        assertEquals(0xB69CFF, AccentHex.parse("#B69CFF")!!.rgb)
        assertEquals(0xB69CFF, AccentHex.parse("b69cff")!!.rgb)
        assertEquals("#B69CFF", AccentHex.parse("#b69cFF").toString())
        assertEquals("#000000", AccentHex.parse("000000").toString())
        for (bad in listOf("", "#", "#B69CF", "B69C", "#B69CFF0", "#FFB69CFF", "#FFF", "#GGGGGG", "#B69CF-", " #B69CFF", "#B69CFF ", "##B69CF", "#B6 9CF", "0xB69CFF", "#B69CFＦ")) {
            assertNull("«$bad»", AccentHex.parse(bad))
        }
        assertEquals("alpha bits are not a color", 0x123456, AccentHex.of(0x7F123456).rgb)
        assertEquals(Color(0xFFB69CFF), AccentHex.of(0xB69CFF).color)
    }

    @Test
    fun aCustomOrPaletteAccentIsExactlyThePrimaryInBothAppearances() {
        for (hex in everyAccent) {
            for (scheme in schemes(hex)) assertEquals(hex.toString(), hex.color, scheme.primary)
        }
        for (preset in AccentPreset.entries) {
            for (appearance in Appearance.entries) {
                val scheme = nezhColorScheme(ThemeSettings(appearance = appearance, accentMode = AccentMode.PRESET, preset = preset), null)
                assertEquals("$preset $appearance", preset.hex.color, scheme.primary)
            }
        }
    }

    @Test
    fun whatIsDerivedFromTheAccentReads() {
        for (hex in everyAccent) {
            for (s in schemes(hex)) {
                val name = "$hex on ${if (s.background == Color.Black) "AMOLED" else "Light"}"
                assertTrue("$name onPrimary", contrast(s.onPrimary, s.primary) >= TEXT_CONTRAST)
                assertTrue("$name onPrimaryContainer", contrast(s.onPrimaryContainer, s.primaryContainer) >= TEXT_CONTRAST)
                assertTrue("$name onSecondaryContainer", contrast(s.onSecondaryContainer, s.secondaryContainer) >= TEXT_CONTRAST)
                assertTrue("$name onTertiaryContainer", contrast(s.onTertiaryContainer, s.tertiaryContainer) >= TEXT_CONTRAST)
                assertTrue("$name inversePrimary", contrast(s.inversePrimary, s.inverseSurface) >= LARGE_CONTRAST)
                // Material writes text in the secondary (the bar's selected label): the readable accent.
                assertEquals(name, s.accentForeground(), s.secondary)
                assertTrue("$name onSecondary", contrast(s.onSecondary, s.secondary) >= TEXT_CONTRAST)
            }
        }
    }

    /** Text and icons in the accent read on every surface they sit on; fills keep the exact accent. */
    @Test
    fun theAccentAsTextReadsInBothAppearancesWhileThePrimaryStaysExact() {
        for (hex in everyAccent) {
            for (s in schemes(hex)) {
                val name = "$hex on ${if (s.background == Color.Black) "AMOLED" else "Light"}"
                val text = s.accentForeground()
                for (background in listOf(s.background, s.surface, s.surfaceContainerHigh, s.surfaceContainerHighest, s.secondaryContainer)) {
                    assertTrue("$name: ${contrast(text, background)}", contrast(text, background) >= TEXT_CONTRAST)
                }
                assertEquals(name, hex.color, s.primary)
            }
        }
    }

    @Test
    fun anAccentThatAlreadyReadsIsItsOwnTextColor() {
        for (preset in AccentPreset.entries) {
            val s = nezhColorScheme(amoled.copy(accentMode = AccentMode.PRESET, preset = preset), null)
            // Itself, or (red, on the current row's red tint) at most a step lighter.
            val text = s.accentForeground()
            for ((a, b) in listOf(text.red to s.primary.red, text.green to s.primary.green, text.blue to s.primary.blue)) {
                assertEquals("$preset on black: $text", b, a, 0.06f)
            }
        }
        assertEquals(nezhColorScheme(amoled.copy(accentMode = AccentMode.PRESET), null).primary, nezhColorScheme(amoled.copy(accentMode = AccentMode.PRESET), null).accentForeground())
        assertEquals(DefaultBlueOnLight.color, nezhColorScheme(light, null).accentForeground())
        assertEquals(DefaultBlueOnBlack.color, nezhColorScheme(amoled, null).accentForeground())
        // A pale accent in Light: its text is darker, of the same family (not plain black).
        val purple = nezhColorScheme(light.copy(accentMode = AccentMode.PRESET), null)
        val text = purple.accentForeground()
        assertTrue(text != purple.primary && text != Color.Black && text.luminance() < purple.primary.luminance())
        assertTrue("still purple: blue over green", text.blue > text.green)
    }

    @Test
    fun thePalettesAccentReadsOnBlack() {
        for (preset in AccentPreset.entries) {
            val s = nezhColorScheme(amoled.copy(accentMode = AccentMode.PRESET, preset = preset), null)
            assertTrue("$preset on black", contrast(s.primary, s.background) >= 7f)
        }
    }

    @Test
    fun amoledIsPureBlackWithGraysOneStepPerElevation() {
        for (s in schemes(AccentPreset.PURPLE.hex).take(1) + nezhColorScheme(amoled, null) + nezhColorScheme(amoled, systemDark)) {
            assertEquals(Color.Black, s.background)
            assertEquals(Color.Black, s.surface)
            assertEquals(Color.Black, s.surfaceContainerLowest)
            val levels = listOf(s.surface, s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest, s.surfaceBright)
            levels.zipWithNext().forEach { (lower, higher) -> assertTrue("$lower < $higher", lower.luminance() < higher.luminance()) }
            // Every level is still dark, and text reads on each.
            levels.forEach { level ->
                assertTrue(level.luminance() < 0.03f)
                assertTrue(contrast(s.onSurface, level) >= 7f)
                assertTrue(contrast(s.onSurfaceVariant, level) >= TEXT_CONTRAST)
            }
            assertEquals("no accent tint over black surfaces", Color.Transparent, s.surfaceTint)
        }
    }

    @Test
    fun theDefaultAccentIsTheSystemsDynamicColorWhereThereIsOne() {
        assertSame("Light: the system's scheme as it is", systemLight, nezhColorScheme(light, systemLight))
        val dark = nezhColorScheme(amoled, systemDark)
        assertEquals(systemDark.primary, dark.primary)
        assertEquals(systemDark.secondaryContainer, dark.secondaryContainer)
        assertEquals("with AMOLED's black", Color.Black, dark.background)
    }

    @Test
    fun withoutDynamicColorTheDefaultAccentIsBlue() {
        assertEquals(DefaultBlueOnBlack.color, nezhColorScheme(amoled, null).primary)
        assertEquals(Color(0xFF80B7FF), nezhColorScheme(amoled, null).primary)
        val lightScheme = nezhColorScheme(light, null)
        assertEquals(DefaultBlueOnLight.color, lightScheme.primary)
        assertTrue("the light theme's blue reads as text", contrast(lightScheme.primary, lightScheme.background) >= TEXT_CONTRAST)
        assertTrue("blue: blue dominates", (DefaultBlueOnLight.rgb and 0xFF) > ((DefaultBlueOnLight.rgb shr 16) and 0xFF))
    }

    @Test
    fun thePaletteAndCustomAccentIgnoreDynamicColor() {
        val preset = nezhColorScheme(light.copy(accentMode = AccentMode.PRESET, preset = AccentPreset.GREEN), systemLight)
        assertEquals(AccentPreset.GREEN.hex.color, preset.primary)
    }

    @Test
    fun theLightThemeKeepsMaterialsLightNeutrals() {
        val base = lightColorScheme()
        for (s in schemes(AccentPreset.PURPLE.hex).drop(1) + nezhColorScheme(light, null)) {
            assertEquals(base.background, s.background)
            assertEquals(base.surface, s.surface)
            assertEquals(base.onSurface, s.onSurface)
            assertEquals(base.surfaceContainerHigh, s.surfaceContainerHigh)
            assertEquals(base.outlineVariant, s.outlineVariant)
        }
    }

    @Test
    fun appearanceAndAccentAreIndependent() {
        val custom = ThemeSettings(accentMode = AccentMode.CUSTOM, custom = AccentHex.of(0x3A7D44), preset = AccentPreset.CORAL)
        val switched = custom.copy(appearance = Appearance.LIGHT)
        assertEquals(custom.custom, switched.custom)
        assertEquals(nezhColorScheme(custom, null).primary, nezhColorScheme(switched, null).primary)
        // Another mode and back: both saved choices are still there.
        val back = custom.copy(accentMode = AccentMode.PRESET).copy(accentMode = AccentMode.CUSTOM)
        assertEquals(custom, back)
        assertEquals(AccentPreset.CORAL, back.preset)
    }

    @Test
    fun theCoverPlaceholderIsTheNoteByDefaultAndNeverChangesTheColours() {
        assertEquals(CoverPlaceholder.NOTE, ThemeSettings().coverPlaceholder)
        for (settings in listOf(amoled, light, light.copy(accentMode = AccentMode.CUSTOM, custom = AccentHex.of(0x3A7D45)))) {
            for (placeholder in CoverPlaceholder.entries) {
                assertEquals(nezhColorScheme(settings, null).toString(), nezhColorScheme(settings.copy(coverPlaceholder = placeholder), null).toString())
            }
        }
    }

    @Test
    fun theTenPlaceholdersAreTheNoteThenTheNineIllustrations() {
        assertEquals(10, CoverPlaceholder.entries.size)
        assertEquals(CoverPlaceholder.NOTE, CoverPlaceholder.entries.first())
        assertNull("the note is Nezh's own icon", CoverPlaceholder.NOTE.illustration)
        assertEquals(
            // The order the formats appeared.
            listOf(MusicPlaceholder.PHONOGRAPH_CYLINDER, MusicPlaceholder.VINYL_RECORD, MusicPlaceholder.EIGHT_TRACK, MusicPlaceholder.COMPACT_CASSETTE,
                MusicPlaceholder.COMPACT_DISC, MusicPlaceholder.MINIDISC, MusicPlaceholder.GENERIC_AUDIO, MusicPlaceholder.PORTABLE_MUSIC_PLAYER,
                MusicPlaceholder.USB_1000_HITS),
            CoverPlaceholder.entries.drop(1).map { it.illustration },
        )
        assertEquals("stored keys are unique", 10, CoverPlaceholder.entries.map { it.key }.toSet().size)
        assertEquals("every illustration is offered once", MusicPlaceholder.entries.toSet(), CoverPlaceholder.entries.mapNotNull { it.illustration }.toSet())
        assertEquals(CoverPlaceholder.VINYL_RECORD, CoverPlaceholder.of("vinyl_record"))
        assertEquals(CoverPlaceholder.GENERIC_AUDIO, CoverPlaceholder.of("generic_audio"))
        for (bad in listOf(null, "", "VINYL_RECORD", "3", "gramophone")) assertNull("«$bad»", CoverPlaceholder.of(bad))
    }

    @Test
    fun contrastIsWcags() {
        assertEquals(21f, contrast(Color.Black, Color.White), 0.01f)
        assertEquals(1f, contrast(Color.Red, Color.Red), 0.001f)
        // Any color has black or white at 4.5:1 or more.
        for (hex in extremes + AccentHex.of(0x777777) + AccentHex.of(0x767676)) {
            assertTrue(hex.toString(), contrast(readableOn(hex.color), hex.color) >= TEXT_CONTRAST)
        }
    }
}
