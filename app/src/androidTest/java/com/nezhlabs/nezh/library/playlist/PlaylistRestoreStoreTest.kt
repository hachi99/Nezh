package com.nezhlabs.nezh.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.artwork.ArtworkStore
import com.nezhlabs.nezh.library.db.NezhDatabase
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import com.nezhlabs.nezh.library.playlist.exports.BackupEntry
import com.nezhlabs.nezh.library.playlist.exports.BackupPlaylist
import com.nezhlabs.nezh.library.playlist.exports.PlaylistBackupContent
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** PlaylistStore.restore: a checked backup becomes a new playlist, whole or not at all, never over another. */
@RunWith(AndroidJUnit4::class)
class PlaylistRestoreStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = File(context.filesDir, "restore-store-test-${UUID.randomUUID()}")
    private val coverDir = File(base, "playlist-covers")
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private val dao get() = db.playlistDao()

    private val playlistId = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private fun uuid(n: Int) = "00000000-0000-4000-8000-%012d".format(n)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 4, 5, 6, 0xFF.toByte(), 0xD9.toByte())
    private val a = "com.android.externalstorage.documents::primary:Music/a.mp3"
    private val entries = listOf(
        BackupEntry(uuid(1), a, 11, "Alfa", "Ar", "Al", "Ow", null),
        BackupEntry(uuid(2), null, 12, "Importada", null, null, null, "x.flac"),
        BackupEntry(uuid(3), a, 13, "Alfa", "Ar", "Al", "Ow", null), // the same song again
        BackupEntry(uuid(4), "cloud::gone", 14, "Perdida", "Otro", null, null, null), // not in any library
    )

    private fun backup(entries: List<BackupEntry> = this.entries, cover: ByteArray? = jpeg) =
        PlaylistBackupContent(BackupPlaylist(playlistId, "Restaurada", "Desc", 555), entries, cover)

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        store = PlaylistStore(db, ArtworkStore(coverDir))
    }

    @After
    fun close() {
        db.close()
        base.deleteRecursively()
    }

    private fun restore(content: PlaylistBackupContent, into: PlaylistStore = store) = runBlocking { into.restore(content) }
    private fun covers() = coverDir.listFiles { f -> f.isFile }.orEmpty().map { it.name }.sorted()
    private fun allEntries(): List<PlaylistEntryEntity> = dao.playlistPositions().flatMap { dao.entries(it.id) }

    @Test
    fun aBackupComesBackWithItsIdsOrderSnapshotsAndCoverLastInTheList() {
        val other = runBlocking { (store.create("Antes") as PlaylistResult.Created).id }
        assertEquals(PlaylistResult.Restored(playlistId, asCopy = false), restore(backup()))

        val playlist = dao.playlist(playlistId)!!
        assertEquals("Restaurada", playlist.name)
        assertEquals("Desc", playlist.description)
        assertEquals(555, playlist.createdAt)
        assertEquals("last", listOf(other, playlistId), dao.playlistPositions().map { it.id })
        assertEquals(coverFileName(jpeg), playlist.coverFile)
        assertArrayEquals("the JPEG as it was", jpeg, File(coverDir, playlist.coverFile!!).readBytes())

        val restored = dao.entries(playlistId)
        assertEquals(entries, restored.map { BackupEntry(it.entryId, it.trackId, it.addedAt, it.titleSnapshot, it.artistSnapshot, it.albumSnapshot, it.albumOwnerSnapshot, it.sourceFileName) })
        assertEquals("positions in order", restored.map { it.position }.sorted(), restored.map { it.position })
    }

    @Test
    fun withoutCoverAndEmpty() {
        assertEquals(PlaylistResult.Restored(playlistId, asCopy = false), restore(backup(entries = emptyList(), cover = null)))
        assertEquals(null, dao.playlist(playlistId)!!.coverFile)
        assertEquals(emptyList<PlaylistEntryEntity>(), dao.entries(playlistId))
        assertEquals(emptyList<String>(), covers())
    }

    @Test
    fun itsPlaylistIdInUseMakesACopyWithNewIdsAndLeavesTheOtherAlone() {
        restore(backup())
        val before = allEntries()
        val copy = restore(backup()) as PlaylistResult.Restored
        assertTrue(copy.asCopy)
        assertNotEquals(playlistId, copy.id)
        val copied = dao.entries(copy.id)
        assertEquals(entries.map { it.titleSnapshot }, copied.map { it.titleSnapshot })
        assertTrue("every entry id is new", copied.none { e -> entries.any { it.entryId == e.entryId } })
        assertEquals(copied.size, copied.map { it.entryId }.toSet().size)
        assertEquals("the first one is untouched", before, dao.entries(playlistId))
        assertEquals("one file for both", listOf(coverFileName(jpeg)), covers())
    }

    @Test
    fun oneEntryIdInUseMakesACopyOfTheWholePlaylist() {
        val other = runBlocking { (store.create("Otra") as PlaylistResult.Created).id }
        dao.insertEntries(listOf(PlaylistEntryEntity(uuid(3), other, 0, null, "Ya estaba", null, null, null, 1)))
        val copy = restore(backup()) as PlaylistResult.Restored
        assertTrue(copy.asCopy)
        assertNotEquals("its playlist id is new too", playlistId, copy.id)
        assertEquals(null, dao.playlist(playlistId))
        assertTrue(dao.entries(copy.id).none { e -> entries.any { it.entryId == e.entryId } })
        assertEquals(listOf("Ya estaba"), dao.entries(other).map { it.titleSnapshot })
    }

    @Test
    fun aDatabaseFailureLeavesNoPlaylistNoEntryAndNoCoverFile() {
        runBlocking { store.create("Antes") }
        val before = dao.playlistPositions()
        // The third entry is refused by the database, after the playlist and two entries were inserted.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER boom BEFORE INSERT ON playlist_entries WHEN NEW.entryId = '${uuid(3)}' BEGIN SELECT RAISE(ABORT, 'boom'); END",
        )
        assertEquals(PlaylistResult.Failed, restore(backup()))
        assertEquals(before, dao.playlistPositions())
        assertEquals(emptyList<PlaylistEntryEntity>(), allEntries())
        assertEquals("no orphan cover", emptyList<String>(), covers())
    }

    @Test
    fun aCoverThatCannotBeStoredChangesNothing() {
        base.mkdirs()
        val notADirectory = File(base, "file").apply { writeText("x") }
        val failing = PlaylistStore(db, ArtworkStore(notADirectory))
        assertEquals(PlaylistResult.Failed, restore(backup(), into = failing))
        assertEquals(emptyList<Any>(), dao.playlistPositions())
        assertEquals(emptyList<PlaylistEntryEntity>(), allEntries())
    }

    @Test
    fun aFailedRestoreKeepsACoverFileAnotherPlaylistUses() {
        val other = runBlocking { (store.create("Con portada") as PlaylistResult.Created).id }
        runBlocking { store.setCover(other, PlaylistCover(jpeg)) }
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER boom BEFORE INSERT ON playlist_entries BEGIN SELECT RAISE(ABORT, 'boom'); END")
        assertEquals(PlaylistResult.Failed, restore(backup()))
        assertEquals(listOf(coverFileName(jpeg)), covers())
        assertEquals(coverFileName(jpeg), dao.playlist(other)!!.coverFile)
    }
}
