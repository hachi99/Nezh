package com.nezhlabs.nezh.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.artwork.ArtworkStore
import com.nezhlabs.nezh.library.db.NezhDatabase
import com.nezhlabs.nezh.library.playlist.exports.StoredFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** PlaylistStore.exportData: the playlist whole, as Room and the cover directory have it. */
@RunWith(AndroidJUnit4::class)
class PlaylistExportStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = File(context.filesDir, "export-store-test-${UUID.randomUUID()}")
    private lateinit var db: NezhDatabase
    private lateinit var files: ArtworkStore
    private lateinit var store: PlaylistStore

    private val ext = "com.android.externalstorage.documents"
    private fun track(path: String) = Track(
        id = "$ext::primary:Music/$path", documentUri = "content://$ext/tree/primary%3AMusic/document/x",
        title = path.substringBefore('.'), relativePath = "Music/$path", folder = FolderKey(ext, "primary:Music"), artist = "Ar",
    )

    private val a = track("a.mp3")
    private val b = track("b.flac")

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        files = ArtworkStore(File(base, "playlist-covers"))
        store = PlaylistStore(db, files)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("INSERT INTO folders (id, authority, treeDocumentId, uri, name, position, lastScanStatus) VALUES ('$ext::primary:Music', '$ext', 'primary:Music', 'content://x', 'Music', 0, 'NO_PERMISSION')")
        for ((t, duration) in listOf(a to 215_000L, b to null)) {
            sql.execSQL(
                "INSERT INTO tracks (id, authority, documentId, displayName, durationMs, metadataState) VALUES (?, ?, ?, ?, ?, 1)",
                arrayOf(t.id, ext, t.id.substringAfter("::"), t.relativePath.substringAfter('/'), duration),
            )
            sql.execSQL("INSERT INTO folder_tracks VALUES ('$ext::primary:Music', ?, ?, ?, X'01')", arrayOf(t.id, t.innerPath, t.documentUri))
        }
    }

    @After
    fun close() {
        db.close()
        base.deleteRecursively()
    }

    @Test
    fun thePlaylistIsReadWholeInItsOrderWithWhatRoomKeepsAndItsCover() = runBlocking {
        val id = (store.create("Mía") as PlaylistResult.Created).id
        val gone = track("gone.mp3") // its folder was removed: no tracks row
        store.addTracks(id, listOf(b, a, gone, b))
        val cover = PlaylistCover(byteArrayOf(1, 2, 3))
        store.setCover(id, cover)
        val entries = store.entries(id)
        // The last entry moved to the start: the export follows the saved order, not the order of addition.
        store.moveEntry(entries.last().entryId, null)

        val data = store.exportData(id)!!
        assertEquals("Mía", data.playlist.name)
        assertEquals(listOf("b", "b", "a", "gone"), data.entries.map { it.titleSnapshot })
        assertEquals(store.entries(id), data.entries)
        // Its folder has no permission now: Room still knows its files.
        assertEquals(mapOf(a.id to StoredFile("a.mp3", 215_000), b.id to StoredFile("b.flac", null)), data.files)
        assertArrayEquals(cover.bytes, data.cover)
        assertEquals("only read", entries.map { it.entryId }.toSet(), store.entries(id).map { it.entryId }.toSet())
    }

    @Test
    fun aMissingCoverFileIsLeftOutAndAGonePlaylistIsNull() = runBlocking {
        val id = (store.create("Sin portada") as PlaylistResult.Created).id
        val cover = PlaylistCover(byteArrayOf(9))
        store.setCover(id, cover)
        File(File(base, "playlist-covers"), cover.fileName).delete()
        val data = store.exportData(id)!!
        assertNull(data.cover)
        assertEquals(emptyList<Any>(), data.entries)
        assertNull(store.exportData("no-such-playlist"))
    }
}
