package com.hachicorp.nezh.ui

import com.hachicorp.nezh.ui.Section.ALBUMS
import com.hachicorp.nezh.ui.Section.ARTISTS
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
    private val normal = listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH)

    @Test
    fun byDefaultAllSixSectionsAreInTheBarWithMoreLast() {
        assertEquals(listOf(MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH, MORE), default.bar)
        assertTrue(default.hiddenInOrder.isEmpty())
        assertEquals(SectionSettings(default, lastVisited = null), SectionSettings())
    }

    @Test
    fun eachNormalSectionCanBeHiddenAndShownAgain() {
        normal.forEach { section ->
            val hidden = default.withVisible(section, false)
            assertFalse(section in hidden.bar)
            assertEquals(listOf(section), hidden.hiddenInOrder)
            assertEquals(default, hidden.withVisible(section, true))
        }
    }

    @Test
    fun allFiveCanBeHiddenAtOnceLeavingOnlyMore() {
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
        val first = default.moved(from = 5, to = 0)
        assertEquals(listOf(MORE, MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH), first.bar)
        assertEquals(listOf(MUSIC, ARTISTS, MORE, ALBUMS, PLAYLISTS, SEARCH), default.moved(5, 2).order)
    }

    @Test
    fun theOtherFiveCanBeMoved() {
        assertEquals(listOf(ARTISTS, ALBUMS, MUSIC, PLAYLISTS, SEARCH, MORE), default.moved(0, 2).order)
        assertEquals(listOf(SEARCH, MUSIC, ARTISTS, ALBUMS, PLAYLISTS, MORE), default.moved(4, 0).order)
        assertEquals(default, default.moved(3, 3))
        assertEquals("positions outside the list change nothing", default, default.moved(0, 6))
    }

    @Test
    fun movingKeepsWhatIsHidden() {
        val layout = default.withVisible(ALBUMS, false).withVisible(SEARCH, false)
        val moved = layout.moved(2, 5) // Álbumes, hidden, to the end
        assertEquals(listOf(MUSIC, ARTISTS, PLAYLISTS, SEARCH, MORE, ALBUMS), moved.order)
        assertEquals(setOf(ALBUMS, SEARCH), moved.hidden)
        assertEquals(listOf(MUSIC, ARTISTS, PLAYLISTS, MORE), moved.bar)
        assertEquals("Más lists them in their new order", listOf(SEARCH, ALBUMS), moved.hiddenInOrder)
    }

    @Test
    fun theAppStartsAtTheLastSectionVisitedIfItIsStillInTheBar() {
        assertEquals(ALBUMS, default.startSection(ALBUMS))
        assertEquals(MORE, default.startSection(MORE))
        assertEquals("nothing visited yet", MUSIC, default.startSection(null))
    }

    @Test
    fun aHiddenLastSectionStartsAtMusicOrElseAtMore() {
        val albumsHidden = default.withVisible(ALBUMS, false)
        assertEquals(MUSIC, albumsHidden.startSection(ALBUMS))
        assertEquals(MORE, albumsHidden.withVisible(MUSIC, false).startSection(ALBUMS))
        assertEquals(MORE, albumsHidden.withVisible(MUSIC, false).startSection(null))
    }

    @Test
    fun anyOrderAndHiddenSetBecomeAValidLayout() {
        val layout = SectionLayout.of(listOf(SEARCH, SEARCH, MORE), setOf(MORE, MUSIC))
        assertEquals(listOf(SEARCH, MORE, MUSIC, ARTISTS, ALBUMS, PLAYLISTS), layout.order)
        assertEquals(setOf(MUSIC), layout.hidden)
    }

    // --- Stored form ----------------------------------------------------------------------------

    @Test
    fun theStoredFormReadsBackAsTheSameSettings() {
        val layout = default.moved(5, 1).withVisible(PLAYLISTS, false).withVisible(MUSIC, false)
        val (order, hidden) = encodeLayout(layout)
        assertEquals(SectionSettings(layout, ARTISTS), decodeSections(order, hidden, ARTISTS.key))
    }

    @Test
    fun theStoredKeysAreStable() {
        // Changing these would lose every user's configuration.
        assertEquals("music,artists,albums,playlists,search,more" to "", encodeLayout(default))
    }

    @Test
    fun nothingStoredIsTheDefault() {
        assertEquals(SectionSettings(), decodeSections(null, null, null))
    }

    @Test
    fun damagedValuesAreRepairedNotFatal() {
        val settings = decodeSections("more,,bogus,music", "more,search,???", "unknown")
        assertEquals(listOf(MORE, MUSIC, ARTISTS, ALBUMS, PLAYLISTS, SEARCH), settings.layout.order)
        assertEquals(setOf(SEARCH), settings.layout.hidden)
        assertEquals(null, settings.lastVisited)
    }
}
