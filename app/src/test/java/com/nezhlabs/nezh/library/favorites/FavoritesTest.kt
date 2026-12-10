package com.nezhlabs.nezh.library.favorites

import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.db.FavoriteEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class FavoritesTest {

    private fun track(id: String, title: String, artist: String? = null) =
        Track(id = id, documentUri = "content://t/$id", title = title, relativePath = "f/$id.mp3", folder = FolderKey("t", "f"), artist = artist)

    private fun favorite(id: String, title: String, addedAt: Long = 0, artist: String? = null) =
        FavoriteEntity(id, title, artist, "Album", "Owner", addedAt)

    private fun rows(favorites: List<FavoriteEntity>, library: List<Track>) =
        favoriteRows(favorites, library.associateBy { it.id }, Locale.ROOT)

    @Test
    fun favoritesAreInLibraryTitleOrderWhateverTheOrderTheyWereAdded() {
        val library = listOf(track("1", "beta"), track("2", "Álamo"), track("3", "10 años"), track("4", "Zeta"))
        val favorites = listOf(favorite("4", "Zeta", 1), favorite("3", "10 años", 2), favorite("1", "beta", 3), favorite("2", "Álamo", 4))
        assertEquals(listOf("Álamo", "beta", "Zeta", "10 años"), rows(favorites, library).map { it.track.title })
    }

    @Test
    fun aFavoriteInTheLibraryIsItsLiveTrackAndOneThatIsNotShowsItsSnapshot() {
        // The library has newer tags than the snapshot: the live track is shown and played.
        val live = track("1", "Título nuevo", artist = "Nuevo")
        val result = rows(listOf(favorite("1", "Old title"), favorite("gone", "Perdida", artist = "Alguien")), listOf(live))
        assertEquals(listOf("Perdida", "Título nuevo"), result.map { it.track.title })
        val (missing, present) = result
        assertEquals(live, present.track)
        assertEquals(true, present.available)
        assertEquals(false, missing.available)
        assertEquals("gone", missing.track.id)
        assertEquals("Alguien", missing.track.artist)
        assertEquals("Album", missing.track.album)
    }

    @Test
    fun theSameTrackReturningToTheLibraryIsAvailableAgain() {
        val favorites = listOf(favorite("1", "Canción"))
        assertEquals(listOf(false), rows(favorites, emptyList()).map { it.available })
        assertEquals(listOf(true), rows(favorites, listOf(track("1", "Canción"))).map { it.available })
    }

    @Test
    fun onlyAvailableFavoritesArePlayedInTheOrderShownFromTheOneTapped() {
        val library = listOf(track("a", "A"), track("c", "C"), track("d", "D"))
        val shown = rows(listOf(favorite("d", "D"), favorite("b", "B"), favorite("a", "A"), favorite("c", "C")), library)
        assertEquals(listOf("A", "B", "C", "D"), shown.map { it.track.title })

        val fromC = playableFavorites(shown, startTrackId = "c")
        assertEquals(listOf("a", "c", "d"), fromC.tracks.map { it.id })
        assertEquals(1, fromC.startIndex)
        assertEquals("B is not in the library", 1, fromC.skipped)
        assertEquals(0, playableFavorites(shown, startTrackId = null).startIndex)
    }
}
