package com.hachicorp.nezh.ui

import com.hachicorp.nezh.ui.Section.ALBUMS
import com.hachicorp.nezh.ui.Section.ARTISTS
import com.hachicorp.nezh.ui.Section.GENRES
import com.hachicorp.nezh.ui.Section.MORE
import com.hachicorp.nezh.ui.Section.MUSIC
import com.hachicorp.nezh.ui.Section.PLAYLISTS
import com.hachicorp.nezh.ui.Section.SEARCH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SectionLayoutTest {

    private val default = SectionLayout.Default
    private val normal = listOf(MUSIC, ARTISTS, ALBUMS, GENRES, PLAYLISTS, SEARCH)

    /** [default] with every section in the bar. */
    private val allShown = default.withVisible(GENRES, true)

    @Test
    fun byDefaultSixSectionsAreInTheBarWithMoreLastAndGenresHiddenAfterAlbums() {
        assertEquals(listOf(MUSIC, ARTISTS, ALBUMS, GENRES, PLAYLISTS, SEARCH, MORE), default.order)
        assertEquals(listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH, MORE), default.bar)
        assertEquals(listOf(GENRES), default.hiddenInOrder)
        assertEquals(SectionSettings(default, lastVisited = null), SectionSettings())
    }

    @Test
    fun eachNormalSectionCanBeHiddenAndShownAgain() {
        normal.forEach { section ->
            val hidden = allShown.withVisible(section, false)
            assertFalse(section in hidden.bar)
            assertEquals(listOf(section), hidden.hiddenInOrder)
            assertEquals(allShown, hidden.withVisible(section, true))
        }
    }

    @Test
    fun genresCanBeShownInItsPlace() {
        assertEquals(listOf(MUSIC, ARTISTS, ALBUMS, GENRES, PLAYLISTS, SEARCH, MORE), allShown.bar)
        assertTrue(allShown.hiddenInOrder.isEmpty())
    }

    @Test
    fun allNormalSectionsCanBeHiddenAtOnceLeavingOnlyMore() {
        val layout = normal.fold(default) { l, s -> l.withVisible(s, false) }
        assertEquals(listOf(MORE), layout.bar)
        assertEquals(normal, layout.hiddenInOrder)
    }

    @Test
    fun moreCanNeverBeHidden() {
        assertEquals(default, default.withVisible(MORE, false))
        assertEquals(listOf(MORE), SectionLayout.of(Section.entries, Section.entries.toSet()).bar)
    }

    @Test
    fun moreCanBeMovedLikeAnyOtherSection() {
        assertEquals(listOf(MORE, MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH), default.moved(from = 6, to = 0).bar)
        assertEquals(listOf(MUSIC, ARTISTS, MORE, ALBUMS, GENRES, PLAYLISTS, SEARCH), default.moved(6, 2).order)
    }

    @Test
    fun theOtherSectionsCanBeMoved() {
        assertEquals(listOf(ARTISTS, ALBUMS, MUSIC, GENRES, PLAYLISTS, SEARCH, MORE), default.moved(0, 2).order)
        assertEquals(listOf(SEARCH, MUSIC, ARTISTS, ALBUMS, GENRES, PLAYLISTS, MORE), default.moved(5, 0).order)
        assertEquals(default, default.moved(3, 3))
        assertEquals("positions outside the list change nothing", default, default.moved(0, 7))
    }

    @Test
    fun genresCanBeMovedWhetherShownOrHidden() {
        val hiddenFirst = default.moved(3, 0)
        assertEquals(listOf(GENRES, MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH, MORE), hiddenFirst.order)
        assertEquals("still hidden", setOf(GENRES), hiddenFirst.hidden)
        assertEquals(listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH, MORE, GENRES), allShown.moved(3, 6).bar)
    }

    @Test
    fun movingKeepsWhatIsHidden() {
        val layout = allShown.withVisible(ALBUMS, false).withVisible(SEARCH, false)
        val moved = layout.moved(2, 6) // Álbumes, hidden, to the end
        assertEquals(listOf(MUSIC, ARTISTS, GENRES, PLAYLISTS, SEARCH, MORE, ALBUMS), moved.order)
        assertEquals(setOf(ALBUMS, SEARCH), moved.hidden)
        assertEquals(listOf(MUSIC, ARTISTS, GENRES, PLAYLISTS, MORE), moved.bar)
        assertEquals("Más lists them in their new order", listOf(SEARCH, ALBUMS), moved.hiddenInOrder)
    }

    @Test
    fun theAppStartsAtTheLastSectionVisitedIfItIsStillInTheBar() {
        assertEquals(ALBUMS, default.startSection(ALBUMS))
        assertEquals(MORE, default.startSection(MORE))
        assertEquals(GENRES, allShown.startSection(GENRES))
        assertEquals("nothing visited yet", MUSIC, default.startSection(null))
    }

    @Test
    fun aHiddenLastSectionStartsAtMusicOrElseAtMore() {
        assertEquals("Géneros opened from Más, still hidden", MUSIC, default.startSection(GENRES))
        val albumsHidden = default.withVisible(ALBUMS, false)
        assertEquals(MUSIC, albumsHidden.startSection(ALBUMS))
        assertEquals(MORE, albumsHidden.withVisible(MUSIC, false).startSection(ALBUMS))
        assertEquals(MORE, albumsHidden.withVisible(MUSIC, false).startSection(null))
    }

    @Test
    fun anyOrderAndHiddenSetBecomeAValidLayout() {
        val layout = SectionLayout.of(listOf(SEARCH, SEARCH, MORE, GENRES), setOf(MORE, MUSIC))
        assertEquals(listOf(SEARCH, MORE, GENRES, MUSIC, ARTISTS, ALBUMS, PLAYLISTS), layout.order)
        assertEquals("Géneros was in the order: its visibility is the one given", setOf(MUSIC), layout.hidden)
    }

    // --- Stored form ----------------------------------------------------------------------------

    @Test
    fun theStoredFormReadsBackAsTheSameSettings() {
        val layout = allShown.moved(6, 1).withVisible(PLAYLISTS, false).withVisible(MUSIC, false)
        val (order, hidden) = encodeLayout(layout)
        assertEquals(SectionSettings(layout, GENRES), decodeSections(order, hidden, GENRES.key))
        // Géneros hidden is stored as such too.
        val (defaultOrder, defaultHidden) = encodeLayout(default)
        assertEquals(SectionSettings(default), decodeSections(defaultOrder, defaultHidden, null))
    }

    @Test
    fun theStoredKeysAreStable() {
        // Changing these would lose every user's configuration.
        assertEquals("music,artists,albums,genres,playlists,search,more" to "genres", encodeLayout(default))
    }

    @Test
    fun nothingStoredIsTheDefault() {
        assertEquals(SectionSettings(), decodeSections(null, null, null))
    }

    /** A configuration saved before Géneros existed: it comes last, hidden, and nothing else changes. */
    @Test
    fun aConfigurationSavedBeforeGenresExistedKeepsItsBarAndGetsGenresHiddenAtTheEnd() {
        val settings = decodeSections("search,music,artists,albums,playlists,more", "artists", "albums")
        assertEquals(listOf(SEARCH, MUSIC, ARTISTS, ALBUMS, PLAYLISTS, MORE, GENRES), settings.layout.order)
        assertEquals(setOf(ARTISTS, GENRES), settings.layout.hidden)
        assertEquals(listOf(SEARCH, MUSIC, ALBUMS, PLAYLISTS, MORE), settings.layout.bar)
        assertEquals(listOf(ARTISTS, GENRES), settings.layout.hiddenInOrder)
        assertEquals(ALBUMS, settings.lastVisited)
    }

    @Test
    fun damagedValuesAreRepairedNotFatal() {
        val settings = decodeSections("more,,bogus,music", "more,search,???", "unknown")
        assertEquals(listOf(MORE, MUSIC, ARTISTS, ALBUMS, GENRES, PLAYLISTS, SEARCH), settings.layout.order)
        assertEquals(setOf(SEARCH, GENRES), settings.layout.hidden)
        assertEquals(null, settings.lastVisited)
    }
}
