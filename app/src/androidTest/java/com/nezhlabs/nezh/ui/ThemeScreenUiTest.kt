package com.nezhlabs.nezh.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.ui.theme.AccentHex
import com.nezhlabs.nezh.ui.theme.AccentMode
import com.nezhlabs.nezh.ui.theme.AccentPreset
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Más › Tema: each choice changes only itself, saved choices come back, and only a valid HEX applies. */
@RunWith(AndroidJUnit4::class)
class ThemeScreenUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var settings by mutableStateOf(ThemeSettings())
    private val changes = mutableListOf<ThemeSettings>()

    private fun show(dynamic: Boolean = false) {
        compose.setContent {
            NezhTheme(settings) {
                ThemeScreen(settings, onChange = { changes += it; settings = it }, dynamicColorAvailable = dynamic)
            }
        }
        compose.waitForIdle()
    }

    private val isRadio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
    private fun choice(label: Int) = compose.onNode(hasText(uiText(label)) and isRadio)
    private fun swatch(preset: AccentPreset) = compose.onNode(hasContentDescription(uiText(preset.label)) and isRadio)
    private fun hexField() = compose.onNode(hasSetTextAction())
    private fun apply() = compose.onNode(hasText(uiText(R.string.action_apply)) and hasClickAction())
    private fun hueBar() = compose.onNode(hasContentDescription(uiText(R.string.custom_color_hue)))
    private fun panel() = compose.onNode(hasContentDescription(uiText(R.string.custom_color_saturation_value)))

    @Test
    fun startsAtAmoledAndTheDefaultAccentAndTheAppearanceChangesAlone() {
        show()
        choice(R.string.theme_amoled).assertIsSelected()
        choice(R.string.accent_default).assertIsSelected()
        // Without dynamic color the default accent is blue, and says so.
        compose.onNode(hasText(uiText(R.string.accent_blue))).assertExists()

        choice(R.string.theme_light).performClick()
        compose.waitForIdle()
        assertEquals(listOf(ThemeSettings(appearance = Appearance.LIGHT)), changes)
        choice(R.string.theme_light).assertIsSelected()
    }

    @Test
    fun withDynamicColorTheDefaultIsTheSystemsColors() {
        show(dynamic = true)
        compose.onNode(hasText(uiText(R.string.accent_default_dynamic))).assertExists()
    }

    @Test
    fun thePaletteChoiceIsKeptAcrossModesAndAppearances() {
        show()
        choice(R.string.accent_palette).performClick()
        compose.waitForIdle()
        assertEquals(AccentPreset.entries.size, compose.onAllNodes(isRadio and SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)).fetchSemanticsNodes().size)
        swatch(AccentPreset.PURPLE).assertIsSelected()
        swatch(AccentPreset.CORAL).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(ThemeSettings(accentMode = AccentMode.PRESET, preset = AccentPreset.CORAL), settings)

        choice(R.string.accent_default).performScrollTo().performClick()
        choice(R.string.theme_light).performScrollTo().performClick()
        choice(R.string.accent_palette).performScrollTo().performClick()
        compose.waitForIdle()
        swatch(AccentPreset.CORAL).assertIsSelected()
        assertEquals(ThemeSettings(Appearance.LIGHT, AccentMode.PRESET, AccentPreset.CORAL), settings)
    }

    @Test
    fun anExactHexAppliesAndStaysExactlyThatColor() {
        show()
        choice(R.string.accent_custom).performClick()
        compose.waitForIdle()
        assertEquals(AccentMode.CUSTOM, settings.accentMode)
        hexField().performScrollTo().assertTextContains("#B69CFF")
        apply().assertIsNotEnabled() // already the color in use

        hexField().performTextReplacement("3a7d45")
        compose.waitForIdle()
        apply().performScrollTo().assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(AccentHex.of(0x3A7D45), settings.custom)
        compose.onNode(hasText("#3A7D45") and isRadio.not()).assertExists()

        // Another appearance and another mode, then back: the same color, exactly.
        choice(R.string.theme_light).performScrollTo().performClick()
        choice(R.string.accent_default).performScrollTo().performClick()
        choice(R.string.accent_custom).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(ThemeSettings(Appearance.LIGHT, AccentMode.CUSTOM, AccentPreset.PURPLE, AccentHex.of(0x3A7D45)), settings)
    }

    @Test
    fun anInvalidOrIncompleteHexCannotBeApplied() {
        settings = ThemeSettings(accentMode = AccentMode.CUSTOM)
        show()
        for (bad in listOf("", "#", "#12", "#12345", "zz")) {
            hexField().performScrollTo().performTextReplacement(bad)
            compose.waitForIdle()
            apply().assertIsNotEnabled()
            compose.onNode(hasText(uiText(R.string.custom_color_invalid))).assertExists()
        }
        // Letters beyond F and anything after seven characters never get in.
        hexField().performTextReplacement("#12G45Z678")
        compose.waitForIdle()
        hexField().assertTextContains("#124567")
        assertEquals("nothing applied", emptyList<ThemeSettings>(), changes)
        assertEquals(AccentPreset.PURPLE.hex, settings.custom)
    }

    @Test
    fun thePickerMakesANewColorToApply() {
        settings = ThemeSettings(accentMode = AccentMode.CUSTOM)
        show()
        panel().performScrollTo().performTouchInput { swipe(Offset(width * 0.9f, height * 0.1f), Offset(width * 0.3f, height * 0.6f), 300) }
        compose.waitForIdle()
        val dragged = hexField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertNotEquals("#B69CFF", dragged)
        assertTrue(dragged, AccentHex.parse(dragged) != null)

        // The hue, as TalkBack sets it: 120° with the same saturation and brightness is green.
        hueBar().performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
        compose.waitForIdle()
        val green = AccentHex.parse(hexField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)!!
        assertTrue(green.toString(), (green.rgb shr 8 and 0xFF) > (green.rgb shr 16 and 0xFF) && (green.rgb shr 8 and 0xFF) > (green.rgb and 0xFF))
        apply().performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(green, settings.custom)
        assertEquals(ThemeSettings().appearance, settings.appearance)
    }

    /** Ten names, the current one selected, a tap changes only the placeholder; no pictures at all. */
    @Test
    fun theCoverPlaceholderIsChosenByNameAmongTen() {
        // A custom accent saved but not in use (Default: no swatches, no picker on the page).
        settings = ThemeSettings(appearance = Appearance.LIGHT, custom = AccentHex.of(0x3A7D45))
        show()
        for (placeholder in CoverPlaceholder.entries) choice(placeholder.label).performScrollTo().assertExists()
        choice(R.string.cover_placeholder_note).assertIsSelected()
        // The radio buttons of this page: two appearances, three accent modes, ten placeholders.
        assertEquals(2 + 3 + 10, compose.onAllNodes(isRadio).fetchSemanticsNodes().size)

        choice(R.string.cover_placeholder_vinyl_record).performScrollTo().performClick()
        compose.waitForIdle()
        choice(R.string.cover_placeholder_vinyl_record).assertIsSelected()
        assertEquals(listOf(settings.copy(coverPlaceholder = CoverPlaceholder.VINYL_RECORD)), changes.takeLast(1))
        assertEquals(ThemeSettings(Appearance.LIGHT, AccentMode.DEFAULT, AccentPreset.PURPLE, AccentHex.of(0x3A7D45), CoverPlaceholder.VINYL_RECORD), settings)
        // Nothing on the page is a picture: no node describes an image (only the palette's swatches
        // and the custom colour picker have descriptions, and neither is shown with Default).
        assertEquals(0, compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)).fetchSemanticsNodes().size)
    }

    @Test
    fun masOpensTheme() {
        compose.setContent {
            NezhTheme { PlayerScreen(playback = com.nezhlabs.nezh.playback.PlaybackUiState(), library = com.nezhlabs.nezh.library.LibraryState(loaded = true), actions = PlayerActions(onThemeChange = { changes += it }), sections = SectionSettings(SectionLayout.Default, lastVisited = Section.MORE)) }
        }
        compose.waitForIdle()
        compose.onNode(hasText(uiText(R.string.more_theme)) and hasClickAction()).performClick()
        compose.waitForIdle()
        choice(R.string.theme_light).performClick()
        compose.waitForIdle()
        assertEquals(listOf(ThemeSettings(appearance = Appearance.LIGHT)), changes)
    }
}
