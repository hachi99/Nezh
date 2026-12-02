package com.hachicorp.nezh.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * The app's language follows the system's through Android's own resource selection: Spanish for
 * Spanish in any region, English for English, and English for every other language. There is no
 * language setting in the app.
 */
@RunWith(AndroidJUnit4::class)
class LocalizationTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    /** The app's resources as Android picks them for a system set to [languageTag]. */
    private fun contextFor(languageTag: String): Context {
        val configuration = Configuration(app.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(languageTag))
        return app.createConfigurationContext(configuration)
    }

    private fun Context.music() = getString(R.string.section_music)

    @Test
    fun spanishInAnyRegionShowsSpanish() {
        for (tag in listOf("es", "es-MX", "es-ES", "es-AR", "es-US", "es-419")) {
            val context = contextFor(tag)
            assertEquals(tag, "Música", context.music())
            assertEquals(tag, "Géneros", context.getString(R.string.section_genres))
            assertEquals(tag, "1 canción", context.resources.getQuantityString(R.plurals.library_track_count, 1, 1))
            assertEquals(tag, "3 canciones", context.resources.getQuantityString(R.plurals.library_track_count, 3, 3))
            // "many" in newer plural rules (Android 12+), "other" before: the same text either way.
            assertEquals(tag, "1000000 canciones", context.resources.getQuantityString(R.plurals.library_track_count, 1_000_000, 1_000_000))
        }
    }

    @Test
    fun englishShowsEnglish() {
        for (tag in listOf("en", "en-US", "en-GB", "en-AU")) {
            val context = contextFor(tag)
            assertEquals(tag, "Music", context.music())
            assertEquals(tag, "Genres", context.getString(R.string.section_genres))
            assertEquals(tag, "1 song", context.resources.getQuantityString(R.plurals.library_track_count, 1, 1))
            assertEquals(tag, "3 songs", context.resources.getQuantityString(R.plurals.library_track_count, 3, 3))
        }
    }

    @Test
    fun anyOtherLanguageShowsEnglish() {
        for (tag in listOf("fr-FR", "de-DE", "pt-BR", "it-IT", "ja-JP", "zh-CN", "ar-EG", "ca-ES")) {
            assertEquals(tag, "Music", contextFor(tag).music())
        }
    }

    @Test
    fun textsWithValuesAreFormattedForTheLanguage() {
        // Numbers follow the region's own convention: a comma in Spain, a period in Mexico.
        assertEquals("44,1 kHz", contextFor("es-ES").getString(R.string.tech_khz, 44.1))
        assertEquals("44.1 kHz", contextFor("es-MX").getString(R.string.tech_khz, 44.1))
        assertEquals("44.1 kHz", contextFor("en-US").getString(R.string.tech_khz, 44.1))
        assertEquals("¿Quitar «Rock» de la biblioteca?", contextFor("es").getString(R.string.remove_folder_title, "Rock"))
        assertEquals("Remove “Rock” from the library?", contextFor("fr").getString(R.string.remove_folder_title, "Rock"))
    }

    private var languageTag by mutableStateOf("es-MX")

    private fun showApp() {
        compose.setContent {
            val context = contextFor(languageTag)
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
                NezhTheme {
                    PlayerScreen(
                        playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED),
                        library = LibraryState(loaded = true),
                        actions = PlayerActions(),
                    )
                }
            }
        }
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    @Test
    fun theScreensFollowTheLanguageAndMoreHasNoLanguageSetting() {
        showApp()
        listOf("Música", "Artistas", "Álbumes", "Playlists", "Buscar", "Más").forEach { compose.onNode(hasText(it) and isTab).assertIsDisplayed() }
        compose.onNode(hasText("Más") and isTab).performClick()
        listOf("Editar secciones", "Carpetas de música", "Aviso de licencias").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        for (setting in listOf("Idioma", "Language", "Lengua", "Español", "English")) {
            compose.onAllNodesWithText(setting, substring = true, ignoreCase = true).assertCountEquals(0)
        }

        // The system language changes to one Nezh does not have: English, on the same screen.
        languageTag = "fr-FR"
        compose.waitForIdle()
        listOf("Music", "Artists", "Albums", "Playlists", "Search", "More").forEach { compose.onNode(hasText(it) and isTab).assertIsDisplayed() }
        listOf("Edit sections", "Music folders", "License notice").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        for (setting in listOf("Language", "Langue", "Idioma", "English", "Español")) {
            compose.onAllNodesWithText(setting, substring = true, ignoreCase = true).assertCountEquals(0)
        }
    }

    /** The bar's labels, in Spanish (longer words than English), stay whole on narrow screens with large text. */
    @Test
    fun spanishBarLabelsStayWholeOnNarrowScreens() {
        var width by mutableStateOf(320.dp)
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val context = contextFor("es-MX")
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides context.resources.configuration,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                NezhTheme { Box(Modifier.width(width)) { SectionBar(sections = Section.entries, selected = Section.MUSIC, onSelect = {}) } }
            }
        }
        for (w in listOf(320.dp, 360.dp, 411.dp)) {
            for (scale in listOf(1f, 1.3f, 2f)) {
                width = w
                fontScale = scale
                compose.waitForIdle()
                for (label in listOf("Música", "Artistas", "Álbumes", "Géneros", "Playlists", "Buscar", "Más")) {
                    val results = mutableListOf<TextLayoutResult>()
                    compose.onNode(hasText(label) and hasAnyAncestor(isTab), useUnmergedTree = true).fetchSemanticsNode()
                        .config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                    val layout = results.single()
                    assertEquals("${w.value}dp x$scale $label: one line", 1, layout.lineCount)
                    assertFalse("${w.value}dp x$scale $label: not cut", layout.hasVisualOverflow)
                }
            }
        }
    }
}
