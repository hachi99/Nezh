package com.nezhlabs.nezh.ui

import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.TitleOrder
import com.nezhlabs.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale

/** Now Playing's «Ir al álbum» / «Ir al artista»: the page of the song playing, as the collections identify it. */
class GoToCollectionTest {

    private fun track(id: String, album: String?, artist: String?, albumArtist: String? = null) =
        Track(id = id, documentUri = "content://t/$id", title = "Song $id", relativePath = "f/$id.mp3", folder = FolderKey("t", "f"), artist = artist, album = album, albumArtist = albumArtist)

    private val queenHits = track("1", "Greatest Hits", "Queen")
    private val abbaHits = track("2", "Greatest Hits", "ABBA")
    private val compilation = track("3", "Now 80s", "Toto", albumArtist = "Various Artists")
    private val noAlbum = track("4", null, "Björk")
    private val blankAlbum = track("5", "  ", "Björk")
    private val nobody = track("6", "Demo", null)
    private val collections = libraryCollections(TitleOrder.sort(listOf(queenHits, abbaHits, compilation, noAlbum, blankAlbum, nobody)).first, Locale.ROOT)

    @Test
    fun theAlbumIsItsNameWithItsOwnerSoHomonymsAreNotConfused() {
        val queen = albumPageOf(queenHits)!!
        val abba = albumPageOf(abbaHits)!!
        assertEquals(CollectionPage.AlbumPage("Greatest Hits", "Queen"), queen)
        assertEquals(listOf(queenHits), collections.album(queen.title, queen.owner)!!.tracks)
        assertEquals(listOf(abbaHits), collections.album(abba.title, abba.owner)!!.tracks)
        // A compilation belongs to its album artist, as Álbumes groups it.
        val now = albumPageOf(compilation)!!
        assertEquals(CollectionPage.AlbumPage("Now 80s", "Various Artists"), now)
        assertSame(collections.albums.single { it.title == "Now 80s" }, collections.album(now.title, now.owner))
        // An album nobody is tagged for is still that album.
        assertEquals(listOf(nobody), collections.album("Demo", null)!!.tracks)
        assertEquals(CollectionPage.AlbumPage("Demo", null), albumPageOf(nobody))
    }

    @Test
    fun noAlbumNameOrNoSongMeansNoAlbumToGoTo() {
        assertNull(albumPageOf(noAlbum))
        assertNull(albumPageOf(blankAlbum))
        assertNull(albumPageOf(null))
    }

    @Test
    fun theArtistIsThePerformerAsArtistasGroupsThem() {
        assertEquals(CollectionPage.ArtistPage("Queen"), artistPageOf(queenHits))
        // The track's own artist, not the compilation's album artist (not an artist in Artistas).
        val toto = artistPageOf(compilation)!!
        assertEquals(CollectionPage.ArtistPage("Toto"), toto)
        assertEquals("Toto", collections.artist(toto.name)!!.name)
        assertNull(collections.artist("Various Artists"))
    }

    @Test
    fun noPerformerOrNoSongMeansNoArtistToGoTo() {
        assertNull(artistPageOf(nobody))
        assertNull(artistPageOf(track("7", "X", "   ")))
        assertNull(artistPageOf(null))
    }
}
