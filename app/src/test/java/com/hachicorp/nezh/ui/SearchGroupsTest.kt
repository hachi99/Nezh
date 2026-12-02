package com.hachicorp.nezh.ui

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TitleOrder
import com.hachicorp.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** Buscar's results by artist: the order shown is the order the queue plays. */
class SearchGroupsTest {

    private val folder = FolderKey("p", "Music")

    private fun track(title: String, artist: String?) = Track(
        id = "id-$title-$artist", documentUri = "content://p/$title", title = title, relativePath = "Music/$title.mp3",
        folder = folder, fileTitle = title, artist = artist,
    )

    /** The library in its own order (by title), as LibraryState.tracks. */
    private val library = TitleOrder.sort(
        listOf(
            track("Yesterday", "The Beatles"),
            track("Hyperballad", "Björk"),
            track("Abbey Road Medley", "The Beatles"),
            track("Bachelorette", "Björk"),
            track("Demo sin nombre", null),
            track("Zafiro", "abba"),
            track("Another demo", "  "),
            track("Come Together", "the beatles"),
            track("Ébano", "Álvaro"),
            track("Mamma Mia", "ABBA"),
        ),
        Locale.ROOT,
    ).first

    private fun groups(positions: List<Int> = library.indices.toList()) =
        searchGroups(library, positions, Locale.ROOT).map { g -> g.artist to g.tracks.map { it.title } }

    @Test
    fun artistsAreAlphabeticalAndTheirSongsToo() {
        assertEquals(
            listOf(
                "ABBA" to listOf("Mamma Mia", "Zafiro"),
                "Álvaro" to listOf("Ébano"),
                "Björk" to listOf("Bachelorette", "Hyperballad"),
                "The Beatles" to listOf("Abbey Road Medley", "Come Together", "Yesterday"),
                null to listOf("Another demo", "Demo sin nombre"),
            ),
            groups(),
        )
    }

    @Test
    fun artistsDifferingOnlyInCaseAreOneGroupUnderItsFirstSpelling() {
        val beatles = groups().single { it.first == "The Beatles" }
        assertEquals(listOf("Abbey Road Medley", "Come Together", "Yesterday"), beatles.second)
        assertEquals("one group per artist", 1, groups().count { it.first.equals("the beatles", ignoreCase = true) })
    }

    @Test
    fun songsWithoutArtistGoLast() {
        assertEquals(null, groups().last().first)
        assertEquals("a blank artist is no artist", listOf("Another demo", "Demo sin nombre"), groups().last().second)
    }

    @Test
    fun onlyTheMatchesAreGrouped() {
        val positions = library.indices.filter { library[it].title.contains("o", ignoreCase = true) }
        assertEquals(
            listOf(
                // The header is the spelling of the group's first song shown.
                "abba" to listOf("Zafiro"),
                "Álvaro" to listOf("Ébano"),
                "Björk" to listOf("Bachelorette"),
                "The Beatles" to listOf("Abbey Road Medley", "Come Together"),
                null to listOf("Another demo", "Demo sin nombre"),
            ),
            groups(positions),
        )
    }

    @Test
    fun noMatchesNoGroups() {
        assertEquals(emptyList<Any>(), groups(emptyList()))
    }

    @Test
    fun theQueueIsTheGroupsInTheOrderShown() {
        val groups = searchGroups(library, library.indices.toList(), Locale.ROOT)
        assertEquals(
            listOf("Mamma Mia", "Zafiro", "Ébano", "Bachelorette", "Hyperballad", "Abbey Road Medley", "Come Together", "Yesterday", "Another demo", "Demo sin nombre"),
            groups.flatMap { it.tracks }.map { it.title },
        )
    }
}
