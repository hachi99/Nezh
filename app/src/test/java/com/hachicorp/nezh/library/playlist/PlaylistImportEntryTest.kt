package com.hachicorp.nezh.library.playlist

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Test

/** The row an imported entry (a song found in the library) is stored as. */
class PlaylistImportEntryTest {

    private val track = Track(
        id = "p::a", documentUri = "content://p/a", title = "Local title", relativePath = "Music/a.mp3", folder = FolderKey("p", "Music"),
        artist = "Local artist", album = "Local album", albumArtist = "Album artist",
    )

    @Test
    fun anEntryIsItsTrackWithTheTracksSnapshotsAndTheSourceFileName() {
        val row = PlaylistImportEntry(track, "01 a.mp3").toRow("pl", 1024, 5)
        val normal = entryOf("pl", track, 1024, 5)
        assertEquals("the same as adding the track, plus the source file name", normal.copy(entryId = row.entryId, sourceFileName = "01 a.mp3"), row)
        assertEquals("Album artist", row.albumOwnerSnapshot)
    }

    @Test
    fun everyRowIsItsOwnAppearance() {
        val entry = PlaylistImportEntry(track, "a.mp3")
        assertEquals(2, setOf(entry.toRow("pl", 0, 5).entryId, entry.toRow("pl", 1024, 5).entryId).size)
    }
}
