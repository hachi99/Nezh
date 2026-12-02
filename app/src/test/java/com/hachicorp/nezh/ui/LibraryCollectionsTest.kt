package com.hachicorp.nezh.ui

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TitleOrder
import com.hachicorp.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale

/** Artistas, Álbumes and Géneros derived from the library. */
class LibraryCollectionsTest {

    private val folder = FolderKey("p", "Music")
    private var n = 0

    private fun track(
        title: String,
        artist: String? = null,
        album: String? = null,
        albumArtist: String? = null,
        genre: String? = null,
        year: Int? = null,
        trackNumber: Int? = null,
    ) = Track(
        id = "id-${n++}", documentUri = "content://p/$n", title = title, relativePath = "Music/$title.mp3", folder = folder,
        fileTitle = title, artist = artist, album = album, albumArtist = albumArtist, genre = genre, year = year,
        trackNumber = trackNumber,
    )

    /** In library order (by title), as LibraryState.tracks. */
    private fun library(vararg tracks: Track) = TitleOrder.sort(tracks.toList(), Locale.ROOT).first
    private fun collections(vararg tracks: Track) = libraryCollections(library(*tracks), Locale.ROOT)

    private fun Album.titles() = tracks.map { it.title }

    @Test
    fun homonymousAlbumsOfDifferentArtistsAreDifferentAlbums() {
        val c = collections(
            track("Bohemian Rhapsody", "Queen", "Greatest Hits"),
            track("Dancing Queen", "ABBA", "Greatest Hits"),
            track("Don't Stop Me Now", "Queen", "Greatest Hits"),
        )
        assertEquals(listOf("Greatest Hits" to "ABBA", "Greatest Hits" to "Queen"), c.albums.map { it.title to it.artist })
        assertEquals(listOf("Bohemian Rhapsody", "Don't Stop Me Now"), c.album("Greatest Hits", "Queen")!!.titles())
    }

    @Test
    fun theAlbumArtistOwnsTheAlbumElseTheArtist() {
        val c = collections(
            track("Hips Don't Lie", "Shakira", "Now 50", albumArtist = "Various Artists"),
            track("Under Pressure", "Queen", "Now 50", albumArtist = "Various Artists"),
            track("Innuendo", "Queen", "Innuendo"),
        )
        assertEquals(listOf("Innuendo" to "Queen", "Now 50" to "Various Artists"), c.albums.map { it.title to it.artist })
        assertEquals("one album, both artists", listOf("Hips Don't Lie", "Under Pressure"), c.album("Now 50", "Various Artists")!!.titles())
    }

    /** Artists are the tracks' performers; an album artist alone (Various Artists) is not one. */
    @Test
    fun anArtistsAlbumsShowOnlyThatArtistsSongs() {
        val c = collections(
            track("Hips Don't Lie", "Shakira", "Now 50", albumArtist = "Various Artists"),
            track("Under Pressure", "Queen", "Now 50", albumArtist = "Various Artists"),
            track("Innuendo", "Queen", "Innuendo", year = 1991),
        )
        assertEquals(listOf("Queen", "Shakira"), c.artists.map { it.name })
        val queen = c.artist("Queen")!!
        assertEquals(listOf("Innuendo", "Now 50"), queen.albums.map { it.album.title })
        assertEquals("only Queen's songs of the compilation", listOf("Under Pressure"), queen.albums[1].tracks.map { it.title })
        assertSame("the whole album is the same one", c.album("Now 50", "Various Artists"), queen.albums[1].album)
    }

    @Test
    fun songsWithoutAlbumAreAnUnknownAlbumOfTheirArtist() {
        val c = collections(
            track("Demo 1", "Queen"),
            track("Demo 2", "Queen"),
            track("Sketch", null),
            track("A Night", "Queen", "A Night at the Opera"),
        )
        assertEquals(
            "named albums first, then the unknown ones",
            listOf("A Night at the Opera" to "Queen", null to "Queen", null to null),
            c.albums.map { it.title to it.artist },
        )
        assertEquals(listOf("Demo 1", "Demo 2"), c.album(null, "Queen")!!.titles())
        assertEquals(listOf("A Night at the Opera", null), c.artist("Queen")!!.albums.map { it.album.title })
    }

    @Test
    fun songsWithoutArtistAreAnUnknownArtistListedLast() {
        val c = collections(track("Untitled", null, "Tapes"), track("Zebra", "ABBA"), track("Alpha", "Zeta"))
        assertEquals(listOf("ABBA", "Zeta", null), c.artists.map { it.name })
        assertEquals(listOf("Tapes"), c.artist(null)!!.albums.map { it.album.title })
        assertEquals("an album without any artist", null, c.album("Tapes", null)!!.artist)
    }

    @Test
    fun genresAreWholeFieldsAndUnknownGoesLast() {
        val c = collections(
            track("A", "Queen", genre = "Rock; Pop/Indie"),
            track("B", "ABBA", genre = "Rock"),
            track("C", "Björk", genre = null),
            track("D", "Air", genre = "rock"),
        )
        assertEquals("never split; case does not make another genre", listOf("Rock", "Rock; Pop/Indie", null), c.genres.map { it.name })
        assertEquals(listOf("ABBA", "Air"), c.genre("Rock")!!.artists.map { it.name })
        assertEquals(listOf("Queen"), c.genre("Rock; Pop/Indie")!!.artists.map { it.name })
        assertEquals(listOf("Björk"), c.genre(null)!!.artists.map { it.name })
    }

    @Test
    fun aGenresArtistIsTheWholeArtist() {
        val c = collections(track("A", "Queen", "Innuendo", genre = "Rock"), track("B", "Queen", "Hot Space", genre = "Funk"))
        assertSame(c.artist("Queen"), c.genre("Rock")!!.artists.single())
        assertEquals("its whole discography", 2, c.genre("Rock")!!.artists.single().albums.size)
    }

    @Test
    fun aDiscographyIsChronologicalWithTiesAlphabeticalAndUnknownYearsLast() {
        val c = collections(
            track("1", "Queen", "Sheer Heart Attack", year = 1974),
            track("2", "Queen", "Queen", year = 1973),
            track("3", "Queen", "Live Killers"),
            track("4", "Queen", "A Night at the Opera", year = 1975),
            track("5", "Queen", "Greatest Hits", year = 1975),
            track("6", "Queen", "Bootleg"),
        )
        assertEquals(
            listOf("Queen", "Sheer Heart Attack", "A Night at the Opera", "Greatest Hits", "Bootleg", "Live Killers"),
            c.artist("Queen")!!.albums.map { it.album.title },
        )
    }

    @Test
    fun anAlbumsYearIsItsMostCommonYear() {
        val c = collections(
            track("a", "Queen", "Remasters", year = 2011),
            track("b", "Queen", "Remasters", year = 1975),
            track("c", "Queen", "Remasters", year = 2011),
            track("d", "Queen", "Remasters"),
            track("e", "ABBA", "Tie", year = 1980),
            track("f", "ABBA", "Tie", year = 1976),
        )
        assertEquals(2011, c.album("Remasters", "Queen")!!.year)
        assertEquals("a tie: the earliest", 1976, c.album("Tie", "ABBA")!!.year)
    }

    @Test
    fun anAlbumsSongsAreAlphabeticalWhateverTheirTrackNumbers() {
        val c = collections(
            track("Zebra", "Queen", "Album", trackNumber = 1),
            track("Apple", "Queen", "Album", trackNumber = 3),
            track("Mango", "Queen", "Album", trackNumber = 2),
        )
        assertEquals(listOf("Apple", "Mango", "Zebra"), c.album("Album", "Queen")!!.titles())
    }

    @Test
    fun namesDifferingOnlyInCaseAreOneEntryUnderTheFirstSpelling() {
        val c = collections(
            track("A", "Queen", "Innuendo"),
            track("B", "queen", "innuendo"),
        )
        assertEquals(listOf("Queen"), c.artists.map { it.name })
        assertEquals(listOf("Innuendo"), c.albums.map { it.title })
        assertEquals(2, c.album("INNUENDO", "QUEEN")!!.tracks.size)
    }

    @Test
    fun listsAreAlphabeticalWithLetterSections() {
        val c = collections(track("1", "Zeta"), track("2", "Éxito"), track("3", "ABBA"), track("4", "2Pac"), track("5", null))
        assertEquals(listOf("ABBA", "Éxito", "Zeta", "2Pac", null), c.artists.map { it.name })
        assertEquals(listOf("A", "E", "Z", "#"), c.artistSections.map { it.label })
        assertEquals("the unknown artist is in the last section", 2, c.artistSections.last().size)
    }

    /** «Todo aleatorio» of a genre: all its songs, whoever performs them. */
    @Test
    fun aGenresSongsAreAllOfItsSongsWhateverTheArtist() {
        val c = collections(
            track("A", "Queen", "Innuendo", genre = "Rock"),
            track("B", "Queen", "Hot Space", genre = "Funk"),
            track("C", "ABBA", "Arrival", genre = "Rock"),
            track("D", null, null, genre = "Rock; Pop"),
        )
        assertEquals(listOf("A", "C"), c.genre("Rock")!!.tracks.map { it.title })
        assertEquals("not the artist's other genres", listOf("B"), c.genre("Funk")!!.tracks.map { it.title })
        assertEquals(listOf("D"), c.genre("Rock; Pop")!!.tracks.map { it.title })
    }

    /** «Todo aleatorio» of an artist: all their songs, from all their albums. */
    @Test
    fun anArtistsSongsAreThoseOfAllTheirAlbums() {
        val c = collections(
            track("A", "Queen", "Now 50", albumArtist = "Various Artists", genre = "Pop"),
            track("B", "Shakira", "Now 50", albumArtist = "Various Artists", genre = "Pop"),
            track("C", "Queen", "Innuendo", genre = "Rock"),
            track("D", null, null),
            track("E", "queen", "innuendo", genre = "rock"),
        )
        assertEquals(listOf("A", "C", "E"), c.artist("Queen")!!.tracks().map { it.title }.sorted())
    }

    @Test
    fun anEmptyLibraryHasNoCollections() {
        val c = collections()
        assertEquals(emptyList<Any>(), c.artists)
        assertEquals(emptyList<Any>(), c.albums)
        assertEquals(emptyList<Any>(), c.genres)
        assertEquals(null, c.artist("Queen"))
    }
}
