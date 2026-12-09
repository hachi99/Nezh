package com.hachicorp.nezh.ui

import android.app.UiAutomation
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackSection
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.playback.QueueItem
import com.hachicorp.nezh.playback.QueueSnapshot
import com.hachicorp.nezh.ui.Section.ALBUMS
import com.hachicorp.nezh.ui.Section.ARTISTS
import com.hachicorp.nezh.ui.Section.GENRES
import com.hachicorp.nezh.ui.Section.MORE
import com.hachicorp.nezh.ui.Section.MUSIC
import com.hachicorp.nezh.ui.Section.PLAYLISTS
import com.hachicorp.nezh.ui.Section.SEARCH
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * The device actually turned to landscape: the sections in a rail at the left (same sections, order
 * and rules as the bar), the mini player and the scan ribbon at the bottom of the content; a narrow
 * window keeps the bar, a short one scrolls the rail.
 */
@RunWith(AndroidJUnit4::class)
class MainNavigationLandscapeTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    @Before
    fun turnToLandscape() {
        automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
    }

    @After
    fun turnBack() {
        automation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    private val labels = mapOf(MUSIC to R.string.section_music, ARTISTS to R.string.section_artists, ALBUMS to R.string.section_albums, GENRES to R.string.section_genres, PLAYLISTS to R.string.section_playlists, SEARCH to R.string.section_search, MORE to R.string.section_more).mapValues { uiText(it.value) }
    private val folder = LibraryFolder(key = FolderKey("t", "f"), uri = Uri.parse("content://t/tree/f"), name = "Mi música", status = FolderStatus.READY, trackCount = 20)
    private val tracks = (1..20).map { Track(id = "id-$it", documentUri = "content://t/$it", title = "Canción %02d".format(it), relativePath = "f/$it.mp3", folder = folder.key) }
    private var scanning by mutableStateOf(false)
    private val library get() = LibraryState(
        loaded = true,
        folders = listOf(folder.copy(status = if (scanning) FolderStatus.SCANNING else FolderStatus.READY)),
        tracks = tracks,
        sections = listOf(TrackSection("C", 0, 20)),
    )
    private val playing = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED,
        queue = QueueSnapshot.of(listOf(QueueItem("q1", "Tema en curso"))),
        currentIndex = 0, currentMediaId = "q1", currentTitle = "Tema en curso", showPlayButton = false,
    )
    private val calls = mutableListOf<String>()
    private var settings by mutableStateOf(SectionSettings())
    private val actions = PlayerActions(
        onPlayPause = { calls += "playPause" },
        onTrackClick = { calls += "track" },
        onSectionsChange = { settings = settings.copy(layout = it) },
    )

    @Composable
    private fun Screen(size: DpSize?) {
        NezhTheme {
            Box(if (size == null) Modifier.fillMaxSize() else Modifier.requiredSize(size)) {
                PlayerScreen(playback = playing, library = library, actions = actions, sections = settings)
            }
        }
    }

    private fun show(size: DpSize? = null) {
        compose.setContent { Screen(size) }
        compose.waitForIdle()
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun item(section: Section) = compose.onNode(hasText(labels.getValue(section)) and isTab)
    private fun itemBounds(section: Section): DpRect = item(section).getUnclippedBoundsInRoot()
    private fun shownSections() = Section.entries.filter { compose.onAllNodes(hasText(labels.getValue(it)) and isTab).fetchSemanticsNodes().isNotEmpty() }
    /** The mini player's tappable text area: as tall as the mini player itself. */
    private fun miniPlayerRow() = compose.onNode(hasText("Tema en curso") and androidx.compose.ui.test.hasClickAction())
    private fun miniPlayer() = compose.onNodeWithContentDescription(uiText(R.string.action_pause))
    private fun assertTitle(section: Section) = compose.onNode(isHeading() and hasText(labels.getValue(section))).assertIsDisplayed()
    private fun near(a: Float, b: Float) = abs(a - b) <= 1f

    @Test
    fun theSectionsGoInARailAtTheLeftInTheBarsOrderWithTheMiniPlayerBesideIt() {
        show()
        val bar = listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH, MORE)
        assertEquals("Géneros hidden by default", bar, shownSections().sortedBy { itemBounds(it).top.value })
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val first = itemBounds(MUSIC)
        for (section in bar) {
            val b = itemBounds(section)
            assertTrue("$section in one column at the left", near(b.left.value, first.left.value) && b.right <= root.left + 200.dp)
            assertTrue("$section tall enough to touch", b.bottom - b.top >= 48.dp)
        }
        item(MUSIC).assertIsSelected()
        val mini = miniPlayer().assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("the mini player is right of the rail", mini.left >= first.right)
        assertTrue("and at the bottom: nothing below it", near(mini.bottom.value, root.bottom.value) || mini.bottom >= root.bottom - 16.dp)
    }

    @Test
    fun eachSectionOpensFromTheRailAndNavigatingTouchesNoPlayback() {
        show()
        for (section in listOf(ARTISTS, ALBUMS, PLAYLISTS, SEARCH, MORE, MUSIC)) {
            item(section).performClick()
            item(section).assertIsSelected()
            assertTitle(section)
            miniPlayer().assertIsDisplayed()
        }
        assertEquals(emptyList<String>(), calls)
        miniPlayer().performClick()
        assertEquals(listOf("playPause"), calls)
    }

    @Test
    fun hiddenSectionsStayOutOfTheRailAndMoreStaysIn() {
        show(size = null)
        settings = SectionSettings(SectionLayout.Default.withVisible(ARTISTS, false).withVisible(GENRES, true))
        compose.waitForIdle()
        assertEquals(listOf(MUSIC, ALBUMS, GENRES, PLAYLISTS, SEARCH, MORE), shownSections().sortedBy { itemBounds(it).top.value })
        item(MORE).performClick()
        compose.onNode(hasText(labels.getValue(ARTISTS)) and isTab.not()).assertIsDisplayed()
    }

    @Test
    fun aSectionKeepsItsStateWhileAnotherIsShown() {
        show()
        item(SEARCH).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("canción 07")
        item(MUSIC).performClick()
        item(SEARCH).performClick()
        compose.onNode(hasSetTextAction()).assert(hasText("canción 07"))
    }

    /** A window wider than tall but too narrow to give the content a phone's width beside a rail. */
    @Test
    fun aNarrowWindowKeepsTheBar() {
        show(DpSize(420.dp, 320.dp))
        val tops = listOf(MUSIC, ARTISTS, MORE).map { itemBounds(it).top.value }
        assertTrue("one row: $tops", tops.all { near(it, tops[0]) })
        assertTrue("below the mini player", miniPlayer().getUnclippedBoundsInRoot().bottom <= itemBounds(MUSIC).top + 1.dp)
    }

    /** A short window: the rail scrolls, every section can be reached; the mini player stays. */
    @Test
    fun aShortWindowScrollsTheRailToEverySection() {
        show(DpSize(660.dp, 240.dp))
        item(MORE).performScrollTo().performClick()
        assertTitle(MORE)
        item(MORE).assertIsSelected()
        miniPlayer().assertIsDisplayed()
        item(MUSIC).performScrollTo().performClick()
        assertTitle(MUSIC)
    }

    @Test
    fun theScanRibbonGoesAboveTheMiniPlayerBesideTheRail() {
        scanning = true
        show()
        val ribbon = compose.onNodeWithText(uiText(R.string.library_scanning)).assertIsDisplayed().getUnclippedBoundsInRoot()
        val mini = miniPlayerRow().getUnclippedBoundsInRoot()
        assertTrue("right above the mini player", near(ribbon.bottom.value, mini.top.value))
        assertTrue("beside the rail, not over it", ribbon.left >= itemBounds(MUSIC).right)
        assertEquals(1, compose.onAllNodes(hasText(uiText(R.string.library_scanning))).fetchSemanticsNodes().size)
    }

    /**
     * Portrait to landscape during a scan: the screen comes back with the rail instead of the bar,
     * the section and its state kept, and the ribbon still there.
     */
    @Test
    fun turningDuringAScanKeepsTheSectionItsStateAndTheRibbon() {
        scanning = true
        var wide = false
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screen(if (wide) DpSize(660.dp, 300.dp) else DpSize(300.dp, 380.dp)) }
        item(SEARCH).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("canción")
        val narrowTops = listOf(MUSIC, MORE).map { itemBounds(it).top.value }
        assertTrue("a bar in portrait", near(narrowTops[0], narrowTops[1]))

        wide = true
        restoration.emulateSavedInstanceStateRestore()
        assertTrue("a rail now", itemBounds(MORE).top > itemBounds(MUSIC).top)
        item(SEARCH).assertIsSelected()
        compose.onNode(hasSetTextAction()).assert(hasText("canción"))
        assertEquals(1, compose.onAllNodes(hasText(uiText(R.string.library_scanning))).fetchSemanticsNodes().size)
    }
}
