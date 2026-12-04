package com.hachicorp.nezh.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.FolderEntity
import com.hachicorp.nezh.library.db.FolderTrackEntity
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.db.PlaylistEntity
import com.hachicorp.nezh.library.db.PlaylistEntryEntity
import com.hachicorp.nezh.library.db.TrackEntity
import com.hachicorp.nezh.library.playlist.PlaylistPositions.MAX_POS
import com.hachicorp.nezh.library.playlist.PlaylistPositions.MIN_POS
import com.hachicorp.nezh.library.playlist.PlaylistPositions.STEP
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** PlaylistStore on a real (in-memory) Room database: identity, order, transactions, unavailable tracks. */
@RunWith(AndroidJUnit4::class)
class PlaylistStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private val dao get() = db.playlistDao()

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        store = PlaylistStore(db, testCoverFiles())
    }

    @After
    fun close() = db.close()

    private val folder = FolderKey("p", "Music")
    private fun track(id: String, artist: String? = null, album: String? = null, albumArtist: String? = null) =
        Track(id = id, documentUri = "content://p/$id", title = "Title $id", relativePath = "Music/$id", folder = folder,
            artist = artist, album = album, albumArtist = albumArtist)

    private val a = track("a", artist = "Queen", album = "Now 50", albumArtist = "Various")
    private val b = track("b", album = "Solo")
    private val c = track("c")

    private fun created(result: PlaylistResult) = (result as PlaylistResult.Created).id
    private fun names() = dao.playlistPositions().map { row -> dao.playlist(row.id)!!.name }
    private fun tracksOf(id: String) = dao.entries(id).map { it.trackId }
    private fun entryIds(id: String) = dao.entries(id).map { it.entryId }

    // --- Playlists ---------------------------------------------------------------------------------

    @Test
    fun aNewPlaylistIsEmptyAndGoesLast() = runBlocking {
        val first = created(store.create("Rock"))
        val second = created(store.create("Rock")) // names may repeat
        assertEquals(listOf("Rock", "Rock"), names())
        assertEquals(listOf(first, second), dao.playlistPositions().map { it.id })
        assertEquals(emptyList<String>(), tracksOf(first))
    }

    @Test
    fun blankNamesAreRefusedAndNamesAreTrimmed() = runBlocking {
        assertEquals(PlaylistResult.InvalidName, store.create("   "))
        assertEquals(PlaylistResult.InvalidName, store.create(""))
        val id = created(store.create("  Mix  "))
        assertEquals("Mix", dao.playlist(id)!!.name)
        assertEquals(PlaylistResult.InvalidName, store.rename(id, " "))
        assertEquals("Mix", dao.playlist(id)!!.name)
    }

    @Test
    fun aDescriptionIsSavedTrimmedAndABlankOneIsNone() = runBlocking {
        val id = created(store.create("Mix"))
        assertEquals("a new playlist has none", null, dao.playlist(id)!!.description)
        assertEquals(PlaylistResult.Done(1), store.setDescription(id, "  Para el camino\n\nde noche  "))
        assertEquals("Para el camino\n\nde noche", dao.playlist(id)!!.description)
        assertEquals("the list reads it", "Para el camino\n\nde noche", store.observePlaylists().first().single().description)
        assertEquals(PlaylistResult.Done(1), store.setDescription(id, " \n "))
        assertEquals(null, dao.playlist(id)!!.description)
        // Name, position and the rest are untouched.
        assertEquals(PlaylistEntity(id, "Mix", dao.playlist(id)!!.position, dao.playlist(id)!!.createdAt), dao.playlist(id))
    }

    @Test
    fun aDescriptionOverTheLimitOrOfAMissingPlaylistChangesNothing() = runBlocking {
        val id = created(store.create("Mix"))
        store.setDescription(id, "Antes")
        assertEquals(PlaylistResult.TooLong, store.setDescription(id, "a".repeat(MAX_DESCRIPTION_LENGTH + 1)))
        assertEquals("Antes", dao.playlist(id)!!.description)
        assertEquals("the limit itself fits", PlaylistResult.Done(1), store.setDescription(id, "a".repeat(MAX_DESCRIPTION_LENGTH)))
        assertEquals(PlaylistResult.Stale, store.setDescription("missing", "X"))
    }

    @Test
    fun renamingKeepsThePosition() = runBlocking {
        val x = created(store.create("X"))
        val y = created(store.create("Y"))
        assertEquals(PlaylistResult.Done(1), store.rename(x, "Z"))
        assertEquals(listOf(x, y), dao.playlistPositions().map { it.id })
        assertEquals("Z", dao.playlist(x)!!.name)
        assertEquals(PlaylistResult.Stale, store.rename("missing", "W"))
    }

    @Test
    fun deletingAPlaylistTakesOnlyItsEntries() = runBlocking {
        val x = created(store.create("X"))
        val y = created(store.create("Y"))
        store.addTracks(x, listOf(a, b))
        store.addTracks(y, listOf(a))
        val before = dao.playlistPositions().first { it.id == y }.position
        assertEquals(PlaylistResult.Done(1), store.delete(x))
        assertEquals(null, dao.playlist(x))
        assertEquals(emptyList<String>(), tracksOf(x))
        assertEquals("the other playlist keeps its song", listOf("a"), tracksOf(y))
        assertEquals("and its position", before, dao.playlistPositions().single().position)
        assertEquals(PlaylistResult.Stale, store.delete(x))
    }

    @Test
    fun createWithTracksCreatesAndAddsInOneGo() = runBlocking {
        val result = store.createWithTracks("New", listOf(b, a, b)) as PlaylistResult.Created
        assertEquals(3, result.added)
        assertEquals(listOf("b", "a", "b"), tracksOf(result.id))
        assertEquals(PlaylistResult.InvalidName, store.createWithTracks(" ", listOf(a)))
        assertEquals(1, dao.playlistPositions().size)
    }

    // --- Entries ------------------------------------------------------------------------------------

    @Test
    fun addedSongsGoLastInTheirOrderWithDuplicatesAsSeparateEntries() = runBlocking {
        val id = created(store.create("X"))
        assertEquals(PlaylistResult.Done(2), store.addTracks(id, listOf(a, b)))
        assertEquals(PlaylistResult.Done(2), store.addTracks(id, listOf(a, c)))
        assertEquals(listOf("a", "b", "a", "c"), tracksOf(id))
        assertEquals("every appearance has its own id", 4, entryIds(id).toSet().size)
        assertEquals(PlaylistResult.Stale, store.addTracks("missing", listOf(a)))
        assertEquals(PlaylistResult.Unchanged, store.addTracks(id, emptyList()))
    }

    @Test
    fun theSnapshotsKeepWhatTheSongWasWithTheResolvedAlbumOwner() = runBlocking {
        val id = created(store.create("X"))
        store.addTracks(id, listOf(a, b))
        val (ea, eb) = dao.entries(id)
        assertEquals(listOf("Title a", "Queen", "Now 50", "Various"), listOf(ea.titleSnapshot, ea.artistSnapshot, ea.albumSnapshot, ea.albumOwnerSnapshot))
        // No album artist: the owner is the artist (null here, as the track has neither).
        assertEquals(listOf("Title b", null, "Solo", null), listOf(eb.titleSnapshot, eb.artistSnapshot, eb.albumSnapshot, eb.albumOwnerSnapshot))
        val onlyArtist = track("d", artist = "Björk", album = "Debut")
        store.addTracks(id, listOf(onlyArtist))
        assertEquals("Björk", dao.entries(id).last().albumOwnerSnapshot)
    }

    @Test
    fun removingEntriesTakesOnlyThoseAppearances() = runBlocking {
        val x = created(store.create("X"))
        val y = created(store.create("Y"))
        store.addTracks(x, listOf(a, b, a, c))
        store.addTracks(y, listOf(a))
        val ids = entryIds(x)
        assertEquals(PlaylistResult.Done(1), store.removeEntries(x, listOf(ids[2])))
        assertEquals("the other appearance of a stays", listOf("a", "b", "c"), tracksOf(x))
        assertEquals(listOf("a"), tracksOf(y))
        assertEquals("ids of another playlist are not removed", PlaylistResult.Done(0), store.removeEntries(y, listOf(ids[0])))
        assertEquals(PlaylistResult.Done(2), store.removeEntries(x, listOf(ids[0], ids[3], "missing")))
        assertEquals(listOf("b"), tracksOf(x))
    }

    @Test
    fun removingManyEntriesAtOnce() = runBlocking {
        val x = created(store.create("X"))
        store.addTracks(x, List(1_200) { track("t$it") })
        val ids = entryIds(x)
        assertEquals(PlaylistResult.Done(1_100), store.removeEntries(x, ids.take(1_100)))
        assertEquals(ids.drop(1_100), entryIds(x))
    }

    @Test
    fun entriesSurviveTheirSongLeavingTheLibrary() = runBlocking {
        db.folderDao().upsert(FolderEntity("p::Music", "p", "Music", "content://p/tree/Music", "Music", 0))
        db.trackDao().insertNewTracks(listOf(TrackEntity("a", "p", "a", "a.mp3", null, null, null)))
        db.trackDao().insertNewSources(listOf(FolderTrackEntity("p::Music", "a", "a.mp3", "content://p/a", byteArrayOf(1))))
        val x = created(store.create("X"))
        store.addTracks(x, listOf(a))
        // The folder leaves the library: its sources cascade and the orphan track goes.
        db.folderDao().delete("p::Music")
        assertEquals(1, db.trackDao().deleteOrphans())
        assertEquals("the entry stays, with its snapshot", listOf("a"), tracksOf(x))
        assertEquals("Title a", dao.entries(x).single().titleSnapshot)
    }

    // --- Moving entries -------------------------------------------------------------------------------

    private fun playlistWith(vararg positions: Long): Pair<String, List<String>> {
        val id = "pl-${positions.joinToString("_")}"
        dao.insertPlaylist(PlaylistEntity(id, "Seeded", position = dao.maxPlaylistPosition()?.plus(STEP) ?: 0, createdAt = 0))
        val ids = positions.mapIndexed { i, _ -> "$id-e$i" }
        dao.insertEntries(positions.mapIndexed { i, p -> PlaylistEntryEntity(ids[i], id, p, "t$i", "t$i", null, null, null, 0) })
        return id to ids
    }

    private fun positionsOf(id: String) = dao.entryPositions(id)
    private fun orderOf(id: String) = positionsOf(id).map { it.id }

    @Test
    fun movingBetweenTwoWritesOnlyTheMovedEntry() = runBlocking {
        val (id, e) = playlistWith(0, 1024, 2048, 3072)
        assertEquals(PlaylistResult.Done(1), store.moveEntry(e[3], afterEntryId = e[0]))
        assertEquals(listOf(e[0], e[3], e[1], e[2]), orderOf(id))
        assertEquals(listOf(0L, 512L, 1024L, 2048L), positionsOf(id).map { it.position })
    }

    @Test
    fun movingToTheStartAndToTheEnd() = runBlocking {
        val (id, e) = playlistWith(0, 1024, 2048)
        assertEquals(PlaylistResult.Done(1), store.moveEntry(e[2], afterEntryId = null))
        assertEquals(listOf(e[2], e[0], e[1]), orderOf(id))
        assertEquals(-1024L, positionsOf(id).first().position)
        assertEquals(PlaylistResult.Done(1), store.moveEntry(e[2], afterEntryId = e[1]))
        assertEquals(listOf(e[0], e[1], e[2]), orderOf(id))
        assertEquals(2048L, positionsOf(id).last().position)
    }

    @Test
    fun movingWhereItAlreadyIsChangesNothing() = runBlocking {
        val (id, e) = playlistWith(0, 1024, 2048)
        val before = positionsOf(id)
        assertEquals("after itself", PlaylistResult.Unchanged, store.moveEntry(e[1], afterEntryId = e[1]))
        assertEquals("after the one before it", PlaylistResult.Unchanged, store.moveEntry(e[1], afterEntryId = e[0]))
        assertEquals("the first to the start", PlaylistResult.Unchanged, store.moveEntry(e[0], afterEntryId = null))
        assertEquals("the last after the one before it", PlaylistResult.Unchanged, store.moveEntry(e[2], afterEntryId = e[1]))
        assertEquals(before, positionsOf(id))
        val (alone, f) = playlistWith(5)
        assertEquals("the only entry", PlaylistResult.Unchanged, store.moveEntry(f[0], afterEntryId = null))
        assertEquals(listOf(5L), positionsOf(alone).map { it.position })
    }

    @Test
    fun aMoveWithAStaleIdChangesNothing() = runBlocking {
        val (id, e) = playlistWith(0, 1024)
        val (_, other) = playlistWith(0, 2048)
        val before = positionsOf(id)
        assertEquals(PlaylistResult.Stale, store.moveEntry("missing", afterEntryId = e[0]))
        assertEquals(PlaylistResult.Stale, store.moveEntry(e[0], afterEntryId = "missing"))
        assertEquals("a neighbour from another playlist", PlaylistResult.Stale, store.moveEntry(e[0], afterEntryId = other[0]))
        assertEquals(before, positionsOf(id))
    }

    @Test
    fun withoutRoomBetweenNeighboursTheEntriesAreCompactedInOrder() = runBlocking {
        val (id, e) = playlistWith(0, 1, 2)
        assertEquals(PlaylistResult.Done(1), store.moveEntry(e[2], afterEntryId = e[0]))
        assertEquals(listOf(e[0], e[2], e[1]), orderOf(id))
        assertEquals(listOf(0L, 512L, 1024L), positionsOf(id).map { it.position })
    }

    /** Compacting -1, 0, 1 to 0, 1024, 2048 in one pass would put the first on the second's position. */
    @Test
    fun aCompactionNeverPutsTwoEntriesOnOnePosition() = runBlocking {
        val (id, e) = playlistWith(-1, 0, 1)
        assertEquals(PlaylistResult.Done(1), store.moveEntry(e[2], afterEntryId = e[0]))
        assertEquals(listOf(e[0], e[2], e[1]), orderOf(id))
        assertEquals(listOf(0L, 512L, 1024L), positionsOf(id).map { it.position })
    }

    @Test
    fun withoutRoomAtTheStartTheEntriesAreCompacted() = runBlocking {
        val (id, e) = playlistWith(MIN_POS, MIN_POS + 10, 0)
        assertEquals(PlaylistResult.Done(1), store.moveEntry(e[2], afterEntryId = null))
        assertEquals(listOf(e[2], e[0], e[1]), orderOf(id))
        assertEquals(listOf(-1024L, 0L, 1024L), positionsOf(id).map { it.position })
    }

    @Test
    fun withoutRoomAtTheEndTheEntriesAreCompacted() = runBlocking {
        val (id, e) = playlistWith(0, MAX_POS - 10, MAX_POS)
        assertEquals(PlaylistResult.Done(1), store.moveEntry(e[0], afterEntryId = e[2]))
        assertEquals(listOf(e[1], e[2], e[0]), orderOf(id))
        // Compacted to 0, 1024, 2048, then the moved one goes one step after the last.
        assertEquals(listOf(1024L, 2048L, 3072L), positionsOf(id).map { it.position })
    }

    @Test
    fun addingWithoutRoomAtTheEndCompactsFirst() = runBlocking {
        val (id, e) = playlistWith(-5, MAX_POS)
        assertEquals(PlaylistResult.Done(2), store.addTracks(id, listOf(a, b)))
        assertEquals(e + dao.entries(id).drop(2).map { it.entryId }, orderOf(id))
        assertEquals(listOf(0L, 1024L, 2048L, 3072L), positionsOf(id).map { it.position })
    }

    @Test
    fun aCorruptPositionFailsTheWholeOperationAndChangesNothing() = runBlocking {
        // No room between 0 and 1, and the compaction finds a position out of bounds.
        val (id, e) = playlistWith(0, 1, MAX_POS + 1)
        val before = positionsOf(id)
        assertEquals(PlaylistResult.Failed, store.moveEntry(e[2], afterEntryId = e[0]))
        assertEquals("rolled back", before, positionsOf(id))
    }

    @Test
    fun manyMovesInTheSameGapNeverRepeatAPosition() = runBlocking {
        val (id, e) = playlistWith(0, 1024, 2048, 3072, 4096)
        repeat(40) { i -> store.moveEntry(e[1 + i % 4], afterEntryId = e[0]) }
        val positions = positionsOf(id).map { it.position }
        assertEquals(positions.distinct(), positions)
        assertEquals(e.toSet(), orderOf(id).toSet())
        assertTrue(positions.all(PlaylistPositions::inBounds))
    }

    // --- Moving playlists ------------------------------------------------------------------------------

    @Test
    fun playlistsMoveLikeEntries() = runBlocking {
        val x = created(store.create("X"))
        val y = created(store.create("Y"))
        val z = created(store.create("Z"))
        assertEquals(PlaylistResult.Done(1), store.movePlaylist(z, afterId = null))
        assertEquals(listOf(z, x, y), dao.playlistPositions().map { it.id })
        assertEquals(PlaylistResult.Done(1), store.movePlaylist(z, afterId = x))
        assertEquals(listOf(x, z, y), dao.playlistPositions().map { it.id })
        assertEquals(PlaylistResult.Unchanged, store.movePlaylist(z, afterId = z))
        assertEquals(PlaylistResult.Stale, store.movePlaylist(z, afterId = "missing"))
        assertEquals(PlaylistResult.Stale, store.movePlaylist("missing", afterId = null))
    }

    @Test
    fun playlistsAreCompactedToo() = runBlocking {
        dao.insertPlaylist(PlaylistEntity("x", "X", 0, 0))
        dao.insertPlaylist(PlaylistEntity("y", "Y", 1, 0))
        dao.insertPlaylist(PlaylistEntity("z", "Z", MAX_POS, 0))
        assertEquals(PlaylistResult.Done(1), store.movePlaylist("z", afterId = "x"))
        assertEquals(listOf("x", "z", "y"), dao.playlistPositions().map { it.id })
        val created = created(store.create("W"))
        assertEquals(listOf("x", "z", "y", created), dao.playlistPositions().map { it.id })
        val positions = dao.playlistPositions().map { it.position }
        assertEquals(positions.distinct(), positions)
    }
}
