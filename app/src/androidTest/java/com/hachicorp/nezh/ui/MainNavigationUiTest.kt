package com.hachicorp.nezh.ui

import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import com.hachicorp.nezh.ui.Section.MORE
import com.hachicorp.nezh.ui.Section.MUSIC
import com.hachicorp.nezh.ui.Section.PLAYLISTS
import com.hachicorp.nezh.ui.Section.SEARCH
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The main navigation: the bar with its six sections, Más (hidden sections, Editar secciones,
 * Carpetas, Licencias), where the app starts, and that none of it touches playback.
 */
@RunWith(AndroidJUnit4::class)
class MainNavigationUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val labels = mapOf(MUSIC to "Música", ARTISTS to "Artistas", ALBUMS to "Álbumes", PLAYLISTS to "Playlists", SEARCH to "Buscar", MORE to "Más")
    private val placeholders = mapOf(
        ARTISTS to "Aquí podrás explorar tu música por artista. Esta sección aún no está disponible.",
        ALBUMS to "Aquí podrás explorar tu música por álbum. Esta sección aún no está disponible.",
        PLAYLISTS to "Aquí estarán tus playlists. Esta sección aún no está disponible.",
        SEARCH to "Aquí podrás buscar en tu biblioteca. Esta sección aún no está disponible.",
    )

    private val folder = LibraryFolder(key = FolderKey("t", "f"), uri = Uri.parse("content://t/tree/f"), name = "Mi música", status = FolderStatus.READY, trackCount = 80)
    private val lockedFolder = LibraryFolder(key = FolderKey("t", "g"), uri = Uri.parse("content://t/tree/g"), name = "Antigua", status = FolderStatus.NO_PERMISSION)
    private val tracks = (1..80).map { n ->
        val title = "Canción %02d".format(n)
        Track(id = "id-$n", documentUri = "content://t/$n", title = title, relativePath = "f/$n.mp3", folder = folder.key)
    }
    private val library = LibraryState(loaded = true, folders = listOf(folder, lockedFolder), tracks = tracks, sections = listOf(TrackSection("C", 0, 80)))
    private val playing = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED,
        queue = QueueSnapshot.of(listOf(QueueItem("q1", "Tema en curso"), QueueItem("q2", "Siguiente tema"))),
        currentIndex = 0,
        currentMediaId = "q1",
        currentTitle = "Tema en curso",
        currentArtist = "Artista",
        showPlayButton = false,
        canSkipToNext = true,
    )

    private var settings by mutableStateOf(SectionSettings())
    private val visited = mutableListOf<Section>()
    private val calls = mutableListOf<String>()

    /** Every action records its name: navigating must never reach playback, queue or library. */
    private val actions = PlayerActions(
        onPlayPause = { calls += "playPause" },
        onNext = { calls += "next" },
        onPrevious = { calls += "previous" },
        onNextTrack = { calls += "nextTrack" },
        onPreviousTrack = { calls += "previousTrack" },
        onToggleShuffle = { calls += "shuffle" },
        onCycleRepeat = { calls += "repeat" },
        onQueueItemClick = { calls += "queueItem" },
        onTrackClick = { calls += "track $it" },
        onShuffleAll = { calls += "shuffleAll" },
        onPlayNext = { calls += "playNext" },
        onAddToQueue = { calls += "addToQueue" },
        onRemoveFromQueue = { _, _ -> calls += "removeFromQueue" },
        onMoveInQueue = { _, _, _ -> calls += "moveInQueue" },
        onClearUpcoming = { calls += "clearUpcoming" },
        onAddFolder = { calls += "addFolder" },
        onReauthorizeFolder = { calls += "reauthorize ${it.name}" },
        onRemoveFolder = { calls += "remove ${it.name}" },
        onRefreshLibrary = { calls += "refresh" },
        onRetryConnection = { calls += "retry" },
        onSectionsChange = { settings = settings.copy(layout = it) },
        onSectionVisited = { visited += it },
    )

    private fun show(start: SectionSettings = SectionSettings(), playback: PlaybackUiState = playing) {
        settings = start
        compose.setContent { NezhTheme { PlayerScreen(playback = playback, library = library, actions = actions, sections = settings) } }
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun barItem(section: Section) = compose.onNode(hasText(labels.getValue(section)) and isTab)
    private fun barSections(): List<Section> =
        Section.entries.filter { compose.onAllNodes(hasText(labels.getValue(it)) and isTab).fetchSemanticsNodes().isNotEmpty() }
            .sortedBy { barItem(it).getUnclippedBoundsInRoot().left }
    private fun assertTitle(label: String) = compose.onNode(isHeading() and hasText(label)).assertIsDisplayed()
    private fun miniPlayer() = compose.onNodeWithContentDescription("Pausar")
    private fun open(section: Section) = barItem(section).performClick()
    private fun openFromMore(label: String) {
        open(MORE)
        compose.onNode(hasText(label) and isTab.not()).performClick()
    }

    private val switchRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
    private fun editRow(section: Section) = compose.onNode(hasText(labels.getValue(section)) and hasAnyAncestor(isTab).not() and isTab.not() and (switchRole or hasText("Siempre visible")))

    // --- The bar --------------------------------------------------------------------------------

    @Test
    fun theBarShowsTheSixSectionsInOrderEachWithItsLabelAndARoomyTouchArea() {
        show()
        assertEquals(listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH, MORE), barSections())
        Section.entries.forEach { section ->
            val bounds = barItem(section).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$section is tall enough to touch", bounds.height >= 48.dp)
        }
        barItem(MUSIC).assertIsSelected()
    }

    @Test
    fun eachSectionOpensFromTheBarWithTheMiniPlayerJustAboveTheBar() {
        show()
        Section.entries.forEach { section ->
            open(section)
            barItem(section).assertIsSelected()
            assertTitle(labels.getValue(section))
            placeholders[section]?.let { compose.onNodeWithText(it).assertIsDisplayed() }
            val mini = miniPlayer().assertIsDisplayed().getUnclippedBoundsInRoot()
            val bar = barItem(section).getUnclippedBoundsInRoot()
            assertTrue("$section: the mini player ends where the bar begins", mini.bottom <= bar.top + 1.dp && mini.bottom >= bar.top - 16.dp)
        }
        compose.onNodeWithText("Canción 01").assertDoesNotExist() // Música is not shown behind the others
        open(MUSIC)
        compose.onNodeWithText("Canción 01").assertIsDisplayed()
        assertEquals("navigating plays, queues and edits nothing", emptyList<String>(), calls)
        assertEquals(listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH, MORE, MUSIC), visited)
    }

    @Test
    fun theMiniPlayerStillWorksInEverySection() {
        show()
        Section.entries.forEach { section ->
            open(section)
            miniPlayer().performClick()
        }
        openFromMore("Editar secciones")
        miniPlayer().performClick()
        assertEquals(List(7) { "playPause" }, calls)
    }

    @Test
    fun withoutAQueueThereIsNoMiniPlayerAndNothingOverlapsTheBar() {
        show(playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED))
        miniPlayer().assertDoesNotExist()
        open(MORE)
        val last = compose.onNodeWithText("Aviso de licencias").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(last.bottom <= barItem(MORE).getUnclippedBoundsInRoot().top)
    }

    @Test
    fun theContentEndsAboveTheMiniPlayer() {
        show()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(tracks.size) // the last row
        val last = compose.onNodeWithText("Canción 80").assertIsDisplayed().getUnclippedBoundsInRoot()
        val mini = miniPlayer().getUnclippedBoundsInRoot()
        assertTrue("the last song is not under the mini player", last.bottom <= mini.top + 1.dp)
        assertTrue(compose.onRoot().getUnclippedBoundsInRoot().bottom >= barItem(MORE).getUnclippedBoundsInRoot().bottom)
    }

    private var barWidth by mutableStateOf(411.dp)
    private var fontScale by mutableStateOf(1f)
    private var barSelected by mutableStateOf(MUSIC)

    private fun showBarAlone() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                NezhTheme {
                    Box(Modifier.width(barWidth)) { SectionBar(sections = Section.entries, selected = barSelected, onSelect = { barSelected = it }) }
                }
            }
        }
    }

    /** Each label: one line, nothing cut, inside its item, and the item at least 48 dp each way. */
    private fun assertWholeLabels(config: String) {
        Section.entries.forEach { section ->
            val item = barItem(section).getUnclippedBoundsInRoot()
            val labelNode = compose.onNode(hasText(labels.getValue(section)) and hasAnyAncestor(isTab), useUnmergedTree = true)
            val label = labelNode.getUnclippedBoundsInRoot()
            val results = mutableListOf<TextLayoutResult>()
            labelNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            val layout = results.single()
            assertEquals("$config $section: one line", 1, layout.lineCount)
            assertFalse("$config $section: not cut (${layout.size} in ${layout.layoutInput.constraints})", layout.hasVisualOverflow)
            assertTrue("$config $section: inside its item ($label in $item)", label.left >= item.left && label.right <= item.right)
            assertTrue("$config $section: touch area ($item)", item.width >= 48.dp && item.height >= 48.dp)
        }
    }

    @Test
    fun wholeLabelsOnCommonAndNarrowScreensWithAnyTextSize() {
        showBarAlone()
        for (width in listOf(320.dp, 360.dp, 411.dp, 600.dp)) {
            for (scale in listOf(1f, 1.3f, 2f)) {
                barWidth = width
                fontScale = scale
                compose.waitForIdle()
                assertWholeLabels("${width.value}dp x$scale")
            }
        }
    }

    @Test
    fun onACommonPhoneTheSixSectionsFitWithoutScrolling() {
        showBarAlone()
        barWidth = 360.dp
        compose.waitForIdle()
        compose.onNode(hasScrollAction()).assertDoesNotExist()
        Section.entries.forEach { barItem(it).assertIsDisplayed() }
    }

    @Test
    fun whenTheLabelsDoNotFitTheBarScrollsAndEverySectionCanBeReached() {
        showBarAlone()
        barWidth = 320.dp
        fontScale = 2f
        compose.waitForIdle()
        compose.onNode(hasScrollAction()).assertExists()
        barItem(MORE).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(MORE, barSelected)
        barItem(MUSIC).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(MUSIC, barSelected)
    }

    @Test
    fun eachSectionKeepsItsStateWhileAnotherOneIsShown() {
        show()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(60)
        compose.onNodeWithText("Canción 60").assertIsDisplayed()
        open(ARTISTS)
        open(MORE)
        open(MUSIC)
        compose.onNodeWithText("Canción 60").assertIsDisplayed()
        compose.onNodeWithText("Canción 01").assertDoesNotExist()
    }

    // --- Más ------------------------------------------------------------------------------------

    @Test
    fun moreListsItsOptionsInOrderAndNoHiddenGroupWhenNothingIsHidden() {
        show()
        open(MORE)
        compose.onNodeWithText("Secciones ocultas").assertDoesNotExist()
        val rows = listOf("Editar secciones", "Carpetas de música", "Aviso de licencias")
            .map { compose.onNodeWithText(it).assertIsDisplayed().getUnclippedBoundsInRoot().top }
        assertEquals(rows.sorted(), rows)
    }

    @Test
    fun hiddenSectionsAreListedFirstInMoreInTheirOrder() {
        show(SectionSettings(SectionLayout.Default.withVisible(SEARCH, false).withVisible(ARTISTS, false)))
        assertEquals(listOf(MUSIC, ALBUMS, PLAYLISTS, MORE), barSections())
        open(MORE)
        val tops = listOf("Secciones ocultas", "Artistas", "Buscar", "Editar secciones", "Carpetas de música", "Aviso de licencias")
            .map { compose.onNode(hasText(it) and isTab.not()).assertIsDisplayed().getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
    }

    @Test
    fun aHiddenSectionOpensFromMoreAndStaysHidden() {
        val start = SectionSettings(SectionLayout.Default.withVisible(ALBUMS, false))
        show(start)
        openFromMore("Álbumes")
        compose.onNodeWithText(placeholders.getValue(ALBUMS)).assertIsDisplayed()
        assertTitle("Álbumes")
        barItem(MORE).assertIsSelected()
        compose.onAllNodes(hasText("Álbumes") and isTab).assertCountEquals(0)
        assertEquals("nothing saved changed", start, settings)
        assertEquals(ALBUMS, visited.last())

        // Back: to Más, which still lists it.
        Espresso.pressBack()
        compose.onNodeWithText("Secciones ocultas").assertIsDisplayed()
        compose.onNode(hasText("Álbumes") and isTab.not()).assertIsDisplayed()
        // And from the title bar.
        compose.onNode(hasText("Álbumes") and isTab.not()).performClick()
        compose.onNodeWithContentDescription("Volver").performClick()
        compose.onNodeWithText("Secciones ocultas").assertIsDisplayed()
        // Más in the bar also goes back from one of its pages.
        compose.onNode(hasText("Álbumes") and isTab.not()).performClick()
        open(MORE)
        compose.onNodeWithText("Secciones ocultas").assertIsDisplayed()
        assertEquals(start, settings)
    }

    @Test
    fun hiddenMusicOpenedFromMoreIsTheRealLibrary() {
        show(SectionSettings(SectionLayout.Default.withVisible(MUSIC, false)))
        openFromMore("Música")
        compose.onNodeWithText("Canción 01").performClick()
        assertEquals(listOf("track 0"), calls)
    }

    @Test
    fun foldersOpenFromMoreWithAllTheirOperations() {
        show()
        openFromMore("Carpetas de música")
        assertTitle("Carpetas de música")
        compose.onNodeWithText("Mi música").assertIsDisplayed()
        compose.onNodeWithText("Añadir carpeta").performClick()
        compose.onNodeWithText("Actualizar biblioteca").performClick()
        compose.onNodeWithText("Volver a autorizar").performClick()
        compose.onAllNodesWithText("Quitar")[0].performClick()
        compose.onNodeWithText("¿Quitar «Mi música» de la biblioteca?").assertIsDisplayed()
        compose.onAllNodesWithText("Quitar").fetchSemanticsNodes().size.let { assertTrue(it >= 1) }
        compose.onNode(hasText("Quitar") and hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.IsDialog))).performClick()
        assertEquals(listOf("addFolder", "refresh", "reauthorize Antigua", "remove Mi música"), calls)
        compose.onNodeWithText("Aviso de licencias").assertDoesNotExist() // it moved to Más
    }

    // --- Editar secciones -----------------------------------------------------------------------

    @Test
    fun hidingAndShowingEachSectionUpdatesTheBarAtOnce() {
        show()
        openFromMore("Editar secciones")
        listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH).forEach { section ->
            editRow(section).assertIsOn().performClick()
            editRow(section).assertIsOff()
            compose.onAllNodes(hasText(labels.getValue(section)) and isTab).assertCountEquals(0)
            assertFalse(settings.layout.isVisible(section))
            editRow(section).performClick()
            editRow(section).assertIsOn()
            barItem(section).assertIsDisplayed()
        }
        assertEquals(SectionLayout.Default, settings.layout)
    }

    @Test
    fun allFiveCanBeHiddenAndMoreCannot() {
        show()
        openFromMore("Editar secciones")
        editRow(MORE).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
        compose.onNodeWithText("Siempre visible").assertIsDisplayed()
        listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH).forEach { editRow(it).performClick() }
        assertEquals(listOf(MORE), barSections())
        barItem(MORE).assertIsSelected()
        open(MORE)
        listOf("Música", "Artistas", "Álbumes", "Playlists", "Buscar").forEach { compose.onNode(hasText(it) and isTab.not()).assertIsDisplayed() }
    }

    @Test
    fun moreCanBeDraggedToTheTopAndHiddenSectionsStayHidden() {
        show(SectionSettings(SectionLayout.Default.withVisible(ALBUMS, false)))
        openFromMore("Editar secciones")
        dragRow(editRow(MORE), rows = -5f)
        assertEquals(listOf(MORE, MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH), settings.layout.order)
        assertEquals(setOf(ALBUMS), settings.layout.hidden)
        assertEquals(listOf(MORE, MUSIC, ARTISTS, PLAYLISTS, SEARCH), barSections())
        editRow(ALBUMS).assertIsOff()
        assertTrue("dragging switches nothing", calls.isEmpty())
    }

    @Test
    fun aNormalSectionCanBeDraggedDown() {
        show()
        openFromMore("Editar secciones")
        dragRow(editRow(MUSIC), rows = 3f)
        assertEquals(listOf(ARTISTS, ALBUMS, PLAYLISTS, MUSIC, SEARCH, MORE), settings.layout.order)
        assertEquals("a drag does not switch the row it started on", emptySet<Section>(), settings.layout.hidden)
        assertEquals(listOf(ARTISTS, ALBUMS, PLAYLISTS, MUSIC, SEARCH, MORE), barSections())
    }

    @Test
    fun moveUpAndDownAreOfferedToAccessibilityServices() {
        show()
        openFromMore("Editar secciones")
        customAction(editRow(MORE), "Subir")
        assertEquals(listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, MORE, SEARCH), settings.layout.order)
        customAction(editRow(MUSIC), "Bajar")
        assertEquals(listOf(ARTISTS, MUSIC, ALBUMS, PLAYLISTS, MORE, SEARCH), settings.layout.order)
        // The first cannot go up, the last cannot go down.
        assertFalse(hasCustomAction(editRow(ARTISTS), "Subir"))
        assertFalse(hasCustomAction(editRow(SEARCH), "Bajar"))
    }

    /**
     * A finger's long press on [row], moved by [rows] rows of its own height (negative: up), as
     * QueueTabReorderTest does it: MotionEvents to the window, with Compose's clock (which times the
     * long press) advanced along with them.
     */
    private fun dragRow(row: SemanticsNodeInteraction, rows: Float) {
        val node = row.fetchSemanticsNode()
        val start = node.boundsInWindow.center
        val rowPx = node.boundsInWindow.height
        val decor = compose.activity.window.decorView
        val downTime = SystemClock.uptimeMillis()
        fun event(action: Int, y: Float) {
            val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, start.x, y, 0)
            decor.dispatchTouchEvent(e)
            e.recycle()
        }
        compose.runOnUiThread { event(MotionEvent.ACTION_DOWN, start.y) }
        compose.mainClock.advanceTimeBy(ViewConfiguration.getLongPressTimeout() + 200L)
        for (i in 1..10) {
            compose.runOnUiThread { event(MotionEvent.ACTION_MOVE, start.y + rows * rowPx * i / 10) }
            compose.mainClock.advanceTimeBy(16)
        }
        compose.runOnUiThread { event(MotionEvent.ACTION_UP, start.y + rows * rowPx) }
        compose.waitForIdle()
    }

    private fun hasCustomAction(row: SemanticsNodeInteraction, label: String): Boolean =
        row.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == label }

    private fun customAction(row: SemanticsNodeInteraction, label: String) {
        val action = row.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().single { it.label == label }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
    }

    // --- Where the app starts -------------------------------------------------------------------

    @Test
    fun startsAtTheLastSectionVisited() {
        show(SectionSettings(lastVisited = PLAYLISTS))
        barItem(PLAYLISTS).assertIsSelected()
        compose.onNodeWithText(placeholders.getValue(PLAYLISTS)).assertIsDisplayed()
    }

    @Test
    fun startsAtMusicWhenTheLastSectionVisitedIsHidden() {
        show(SectionSettings(SectionLayout.Default.withVisible(SEARCH, false), lastVisited = SEARCH))
        barItem(MUSIC).assertIsSelected()
        compose.onNodeWithText("Canción 01").assertIsDisplayed()
    }

    @Test
    fun startsAtMoreWhenMusicIsHiddenToo() {
        val allHidden = listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH).fold(SectionLayout.Default) { l, s -> l.withVisible(s, false) }
        show(SectionSettings(allHidden, lastVisited = SEARCH))
        barItem(MORE).assertIsSelected()
        compose.onNodeWithText("Secciones ocultas").assertIsDisplayed()
    }

    @Test
    fun anOrderWithMoreFirstIsTheBarsOrder() {
        show(SectionSettings(SectionLayout.Default.moved(5, 0).moved(1, 4)))
        assertEquals(listOf(MORE, ARTISTS, ALBUMS, PLAYLISTS, MUSIC, SEARCH), barSections())
        barItem(MUSIC).assertIsSelected()
    }

    @Test
    fun nowPlayingStillOpensFromEverySectionAndBackClosesItFirst() {
        show()
        openFromMore("Aviso de licencias")
        miniPlayer().assertIsDisplayed()
        compose.onNodeWithText("Tema en curso").performClick() // the mini player's text
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Mostrar letra").assertIsDisplayed()
        Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Mostrar letra").assertDoesNotExist()
        // Still in the license notice: Back closed Now Playing only.
        compose.onNode(isHeading() and hasText("Aviso de licencias")).assertIsDisplayed()
        open(SEARCH)
        compose.onNodeWithText("Ahora suena").performClick()
        compose.onNodeWithContentDescription("Mostrar letra").assertIsDisplayed()
        assertTrue(calls.isEmpty())
    }
}
