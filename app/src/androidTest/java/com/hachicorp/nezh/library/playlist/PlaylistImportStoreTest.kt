package com.hachicorp.nezh.library.playlist

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.db.PlaylistEntryEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import android.os.SystemClock

/**
 * PlaylistStore.createImported on a real (in-memory) Room database: an imported playlist is created
 * whole or not at all, with its entries (the songs found) in the file's order (repeats included), each
 * with its library track, its source file name and its snapshots.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistImportStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private val dao get() = db.playlistDao()

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        store = PlaylistStore(db, testCoverFiles(), clock = { 777 })
    }

    @After
    fun close() = db.close()

    private val folder = FolderKey("p", "Music")
    private fun track(id: String, artist: String? = null, album: String? = null, albumArtist: String? = null) =
        Track(id = id, documentUri = "content://p/$id", title = "Title $id", relativePath = "Music/$id.mp3", folder = folder,
            artist = artist, album = album, albumArtist = albumArtist)

    private val a = track("a", artist = "Queen", album = "Now 50", albumArtist = "Various")
    private val b = track("b", album = "Solo")

    private fun created(result: PlaylistResult) = (result as PlaylistResult.Created).id
    private fun rows() = dao.playlistPositions().map { dao.playlist(it.id)!! }

    /** An entry as compared: everything but its random id. */
    private fun PlaylistEntryEntity.shape() = listOf(trackId, titleSnapshot, artistSnapshot, albumSnapshot, albumOwnerSnapshot, addedAt, sourceFileName)

    @Test
    fun everySongAvailableIsStoredWithItsLibraryTrackAndLocalSnapshots() = runBlocking {
        val id = created(store.createImported("Viaje", listOf(PlaylistImportEntry(a, "01 a.mp3"), PlaylistImportEntry(b, "b.mp3"))))
        assertEquals("Viaje", dao.playlist(id)!!.name)
        assertEquals(
            listOf(
                listOf("a", "Title a", "Queen", "Now 50", "Various", 777L, "01 a.mp3"),
                listOf("b", "Title b", null, "Solo", null, 777L, "b.mp3"),
            ),
            dao.entries(id).map { it.shape() },
        )
    }

    @Test
    fun noImportedEntryIsWithoutATrack() = runBlocking {
        val result = store.createImported("Mix", listOf(PlaylistImportEntry(a, "01 a.mp3"), PlaylistImportEntry(b, "b.mp3")))
        assertEquals(2, (result as PlaylistResult.Created).added)
        assertEquals(0, db.rows("SELECT * FROM playlist_entries WHERE trackId IS NULL"))
    }

    @Test
    fun theFilesOrderAndRepeatsAreKeptEachAsItsOwnEntry() = runBlocking {
        val id = created(store.createImported("Mix", listOf(PlaylistImportEntry(b, "b.mp3"), PlaylistImportEntry(a, "a.mp3"), PlaylistImportEntry(b, "b.mp3"))))
        val entries = dao.entries(id)
        assertEquals(listOf("b", "a", "b"), entries.map { it.trackId })
        assertEquals(listOf("b.mp3", "a.mp3", "b.mp3"), entries.map { it.sourceFileName })
        assertEquals("one id per appearance", 3, entries.map { it.entryId }.toSet().size)
        assertEquals("ascending, unique positions", entries.map { it.position }.sorted().distinct(), entries.map { it.position })
    }

    @Test
    fun anEmptyImportIsAnEmptyPlaylist() = runBlocking {
        val result = store.createImported("Empty", emptyList())
        assertEquals(0, (result as PlaylistResult.Created).added)
        assertEquals(emptyList<PlaylistEntryEntity>(), dao.entries(result.id))
        assertEquals(listOf("Empty"), rows().map { it.name })
    }

    @Test
    fun theNameIsTrimmedAndABlankOneCreatesNothing() = runBlocking {
        assertEquals(PlaylistResult.InvalidName, store.createImported("   ", listOf(PlaylistImportEntry(a, "a.mp3"))))
        assertEquals(emptyList<Any>(), rows())
        assertEquals(0, db.rows("SELECT * FROM playlist_entries"))
        val id = created(store.createImported("  Mix  ", emptyList()))
        assertEquals("Mix", dao.playlist(id)!!.name)
    }

    @Test
    fun anImportedPlaylistGoesLastAfterTheExistingOnesWhichAreUnchanged() = runBlocking {
        val existing = created(store.createWithTracks("Rock", listOf(a, b)))
        val before = dao.entries(existing)
        val imported = created(store.createImported("Imported", listOf(PlaylistImportEntry(a, "a.mp3"))))
        assertEquals(listOf(existing, imported), dao.playlistPositions().map { it.id })
        assertEquals(before, dao.entries(existing))
        assertEquals("a normal playlist's entries have no source file name", listOf(null, null), before.map { it.sourceFileName })
    }

    @Test
    fun anImportedPlaylistIsEditedLikeAnyOther() = runBlocking {
        val id = created(store.createImported("Mix", listOf(PlaylistImportEntry(b, "b.mp3"), PlaylistImportEntry(a, "a.mp3"))))
        store.addTracks(id, listOf(b))
        val entries = dao.entries(id)
        assertEquals(listOf("b", "a", "b"), entries.map { it.trackId })
        assertEquals(PlaylistResult.Done(1), store.moveEntry(entries[0].entryId, entries[2].entryId))
        assertEquals(listOf("a", "b", "b"), dao.entries(id).map { it.trackId })
        store.removeEntries(id, listOf(entries[0].entryId))
        assertEquals(listOf("a", "b"), dao.entries(id).map { it.trackId })
    }

    @Test
    fun twentyThousandEntriesAreCreatedInOneGoInTheirOrder() = runBlocking {
        val entries = List(20_000) { i -> PlaylistImportEntry(if (i % 2 == 0) a else b, "$i.mp3") }
        val start = SystemClock.elapsedRealtime()
        val id = created(store.createImported("Big", entries))
        Log.i("NezhImportBench", "createImported entries=20000 ms=${SystemClock.elapsedRealtime() - start}")
        val stored = dao.entries(id)
        assertEquals(20_000, stored.size)
        assertEquals(List(20_000) { "$it.mp3" }, stored.map { it.sourceFileName })
        assertEquals(entries.map { it.track.id }, stored.map { it.trackId })
    }

    /** Room refuses one entry well past the first insert batch: nothing of the import may stay. */
    @Test
    fun aFailureLeavesNoPlaylistAndNoEntryBehind() = runBlocking {
        val existing = created(store.createWithTracks("Rock", listOf(a)))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_entry BEFORE INSERT ON playlist_entries WHEN NEW.titleSnapshot = 'boom' BEGIN SELECT RAISE(ABORT, 'refused by the test'); END"
        )
        val boom = track("boom").copy(title = "boom")
        val entries = List(1_500) { i -> if (i == 1_234) PlaylistImportEntry(boom, "boom.mp3") else PlaylistImportEntry(a, "a.mp3") }
        assertEquals(PlaylistResult.Failed, store.createImported("Imported", entries))
        assertEquals(listOf(existing), dao.playlistPositions().map { it.id })
        assertEquals(1, db.rows("SELECT * FROM playlist_entries"))
        assertNull(rows().firstOrNull { it.name == "Imported" })

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_entry")
        val retried = created(store.createImported("Imported", entries))
        assertTrue("the store still works afterwards", dao.entries(retried).size == 1_500)
    }

    private fun NezhDatabase.rows(sql: String): Int = openHelper.readableDatabase.query(sql).use { it.count }
}
