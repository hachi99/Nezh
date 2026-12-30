package com.nezhlabs.nezh.playback.cast

import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Point 4: what the receiver is told about a track, from the library index (never from the file). */
class RemoteMetadataTest {

    private fun track(id: String, artist: String? = null, albumArtist: String? = null, album: String? = null) =
        Track(id = id, documentUri = "content://t/$id", title = "T $id", relativePath = "f/$id.mp3", folder = FolderKey("t", "f"), artist = artist, albumArtist = albumArtist, album = album)

    @Test
    fun theArtistIsThePerformerAndTheAlbumArtistStaysAsTagged() {
        assertEquals(RemoteTags("Artist", "Album", "Album Artist"), remoteTagsOf(track("a", "Artist", "Album Artist", "Album")))
        // No track artist: the album artist is who performs it (Nezh's own rule), and stays the album artist.
        assertEquals(RemoteTags("Album Artist", "Album", "Album Artist"), remoteTagsOf(track("b", null, "Album Artist", "Album")))
        // Only an artist: no album artist is made up.
        assertEquals(RemoteTags("Artist", null, null), remoteTagsOf(track("c", "Artist")))
        assertEquals(RemoteTags(null, null, null), remoteTagsOf(track("d")))
    }

    @Test
    fun theTagsComeFromTheIndexOnlyOnceItIsLoaded() {
        val tracks = listOf(track("a", "Artist", album = "Album"), track("b", "Other"))
        assertNull("not loaded yet", remoteTagsFor(LibraryState(loaded = false, tracks = tracks), "a"))
        val loaded = LibraryState(loaded = true, tracks = tracks)
        assertEquals(RemoteTags("Artist", "Album", null), remoteTagsFor(loaded, "a"))
        assertEquals("the track asked for, not another", RemoteTags("Other", null, null), remoteTagsFor(loaded, "b"))
        assertNull("not in the library", remoteTagsFor(loaded, "gone"))
    }

    @Test
    fun theMetaCarriesTheLoadsOwnTitleTagsAndCoverAndOmitsWhatIsMissing() {
        assertEquals(
            RemoteMeta("Song", "Artist", "Album", "Album Artist", "http://h:1/m/x"),
            remoteMeta("Song", RemoteTags("Artist", "Album", "Album Artist"), "http://h:1/m/x"),
        )
        assertEquals(RemoteMeta("Song", null, null, null, null), remoteMeta("Song", null, null))
    }

    @Test
    fun aCachedCoverIsServedAsJpegOrPngByItsNameAndNothingElseIsOffered() {
        assertEquals("image/jpeg", coverMimeType("0a1b2c.jpg"))
        assertEquals("image/jpeg", coverMimeType("0a1b2c.JPEG"))
        assertEquals("image/png", coverMimeType("0a1b2c.png"))
        assertNull(coverMimeType("0a1b2c.webp"))
        assertNull(coverMimeType("0a1b2c"))
        assertNull(coverMimeType("nezh-library.db"))
    }
}
