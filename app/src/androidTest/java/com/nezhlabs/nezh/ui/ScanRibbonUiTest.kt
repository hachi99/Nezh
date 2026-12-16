package com.nezhlabs.nezh.ui

import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.FolderStatus
import com.nezhlabs.nezh.library.LibraryFolder
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.TrackSection
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.ui.theme.AccentHex
import com.nezhlabs.nezh.ui.theme.AccentMode
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.TEXT_CONTRAST
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import com.nezhlabs.nezh.ui.theme.contrast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * «Escaneando biblioteca…»: an accent ribbon with white text above the mini player and the bar,
 * in every section, only while the library is scanned; nothing else says it.
 */
@RunWith(AndroidJUnit4::class)
class ScanRibbonUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val folder = LibraryFolder(key = FolderKey("t", "f"), uri = Uri.parse("content://t/tree/f"), name = "Mi música", status = FolderStatus.READY, trackCount = 3)
    private val tracks = (1..3).map { Track(id = "id-$it", documentUri = "content://t/$it", title = "Canción $it", relativePath = "f/$it.mp3", folder = folder.key) }
    private var scanning by mutableStateOf(false)
    private val library get() = LibraryState(
        loaded = true,
        folders = listOf(folder.copy(status = if (scanning) FolderStatus.SCANNING else FolderStatus.READY)),
        tracks = tracks,
        sections = listOf(TrackSection("C", 0, 3)),
    )
    private val playing = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED,
        queue = QueueSnapshot.of(listOf(QueueItem("q1", "Tema en curso"))),
        currentIndex = 0, currentMediaId = "q1", currentTitle = "Tema en curso", showPlayButton = false,
    )
    private val calls = mutableListOf<String>()
    private val actions = PlayerActions(onPlayPause = { calls += "playPause" })
    private var scheme: androidx.compose.material3.ColorScheme? = null
    private var theme by mutableStateOf(ThemeSettings())

    private fun show() {
        compose.setContent {
            NezhTheme(theme) {
                scheme = MaterialTheme.colorScheme
                PlayerScreen(playback = playing, library = library, actions = actions)
            }
        }
        compose.waitForIdle()
    }

    private val text get() = uiText(R.string.library_scanning)
    private fun ribbons() = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size
    private fun ribbon() = compose.onNodeWithText(text)
    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(label: Int) = compose.onNode(hasText(uiText(label)) and isTab)
    /** The mini player's tappable text area: as tall as the mini player itself. */
    private fun miniPlayerRow() = compose.onNode(hasText("Tema en curso") and androidx.compose.ui.test.hasClickAction())
    private fun miniPlayer() = compose.onNodeWithContentDescription(uiText(R.string.action_pause))

    @Test
    fun withoutAScanThereIsNoRibbon() {
        show()
        assertEquals(0, ribbons())
    }

    /** The ribbon replaces Música's own scan indicator: one ribbon, no progress bar in the list. */
    @Test
    fun aScanShowsOneRibbonRightAboveTheMiniPlayerAndNothingInTheList() {
        show()
        scanning = true
        compose.waitForIdle()
        assertEquals(1, ribbons())
        val r = ribbon().assertIsDisplayed().getUnclippedBoundsInRoot()
        val mini = miniPlayerRow().getUnclippedBoundsInRoot()
        val bar = tab(R.string.section_music).getUnclippedBoundsInRoot()
        assertTrue("right above the mini player: ${r.bottom} / ${mini.top}", kotlin.math.abs((r.bottom - mini.top).value) <= 1f)
        assertTrue("above the bar", r.bottom <= bar.top)
        assertEquals("no progress bar in Música", 0, compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNodes().size)
        compose.onNodeWithText("Canción 1").assertIsDisplayed()
    }

    /** The accent background and its text in onPrimary, readable on it, in both appearances and on a pale custom accent. */
    @Test
    fun theRibbonIsTheAccentWithReadableText() {
        assumeTrue("captureToImage needs API 26", Build.VERSION.SDK_INT >= 26)
        scanning = true
        for (settings in listOf(
            ThemeSettings(),
            ThemeSettings(appearance = Appearance.LIGHT),
            ThemeSettings(appearance = Appearance.LIGHT, accentMode = AccentMode.CUSTOM, custom = AccentHex.of(0xE9C66B)),
        )) {
            theme = settings
            if (scheme == null) show() else compose.waitForIdle()
            val colors = scheme!!
            val image = ribbon().captureToImage().asAndroidBitmap()
            assertEquals("$settings: accent at the ribbon's edge", colors.primary.toArgb(), image.getPixel(2, image.height / 2))
            var text = 0
            for (x in 0 until image.width) for (y in 0 until image.height) if (image.getPixel(x, y) == colors.onPrimary.toArgb()) text++
            assertTrue("$settings: text in onPrimary: $text pixels", text > 20)
            assertTrue("$settings: readable", contrast(colors.onPrimary, colors.primary) >= TEXT_CONTRAST)
        }
    }

    @Test
    fun theRibbonStaysInEverySectionAndPagesOfMore() {
        scanning = true
        show()
        for (section in listOf(R.string.section_artists, R.string.section_albums, R.string.section_playlists, R.string.section_search, R.string.section_more, R.string.section_music)) {
            tab(section).performClick()
            ribbon().assertIsDisplayed()
            assertEquals(1, ribbons())
        }
        tab(R.string.section_more).performClick()
        compose.onNode(hasText(uiText(R.string.more_music_folders)) and isTab.not()).performClick()
        ribbon().assertIsDisplayed()
        assertEquals(1, ribbons())
    }

    /** It goes when the scan ends; a moment between two folders' scans does not make it blink. */
    @Test
    fun theRibbonGoesWhenTheScanEndsWithoutBlinkingBetweenFolders() {
        scanning = true
        show()
        compose.mainClock.autoAdvance = false
        scanning = false
        compose.mainClock.advanceTimeBy(200)
        ribbon().assertIsDisplayed()
        scanning = true // the next folder
        compose.mainClock.advanceTimeBy(800)
        ribbon().assertIsDisplayed()
        scanning = false
        compose.mainClock.advanceTimeBy(800)
        assertEquals(0, ribbons())
    }

    /** Nothing in it can be touched, and the mini player and the bar keep working under it. */
    @Test
    fun theRibbonBlocksNothing() {
        scanning = true
        show()
        assertEquals(0, compose.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes().size)
        miniPlayer().performClick()
        assertEquals(listOf("playPause"), calls)
        tab(R.string.section_search).performClick()
        compose.onNodeWithText(uiText(R.string.search_prompt)).assertIsDisplayed()
    }

    /** Recreated during a scan (a rotation): the ribbon is there at once, from the library's state. */
    @Test
    fun aRecreationDuringAScanKeepsTheRibbon() {
        scanning = true
        val restoration = StateRestorationTester(compose)
        restoration.setContent { NezhTheme { PlayerScreen(playback = playing, library = library, actions = actions) } }
        ribbon().assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        restoration.emulateSavedInstanceStateRestore()
        ribbon().assertIsDisplayed()
        assertEquals(1, ribbons())
    }
}
