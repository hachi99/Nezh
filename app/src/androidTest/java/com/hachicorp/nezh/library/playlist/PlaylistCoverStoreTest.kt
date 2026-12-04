package com.hachicorp.nezh.library.playlist

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.NezhApplication
import com.hachicorp.nezh.library.artwork.ArtworkCacheManager
import com.hachicorp.nezh.library.artwork.ArtworkStore
import com.hachicorp.nezh.library.db.NezhDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Playlist covers in PlaylistStore: coverFile in Room and the files in their own directory, kept in step. */
@RunWith(AndroidJUnit4::class)
class PlaylistCoverStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = File(context.filesDir, "cover-store-test-${UUID.randomUUID()}")
    private val directory = File(base, "playlist-covers")
    private lateinit var db: NezhDatabase
    private lateinit var files: ArtworkStore
    private lateinit var store: PlaylistStore
    private val dao get() = db.playlistDao()

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        files = ArtworkStore(directory)
        store = PlaylistStore(db, files)
    }

    @After
    fun close() {
        db.close()
        base.deleteRecursively()
    }

    private val one = PlaylistCover("one".toByteArray())
    private val two = PlaylistCover("two".toByteArray())

    private fun create(name: String) = runBlocking { (store.create(name) as PlaylistResult.Created).id }
    private fun set(id: String, cover: PlaylistCover?) = runBlocking { store.setCover(id, cover) }
    private fun coverOf(id: String) = dao.playlist(id)!!.coverFile
    private fun onDisk() = files.listFileNames().sorted()
    private fun temporaries() = File(directory, "tmp").list().orEmpty().toList()

    @Test
    fun aCoverIsAssignedReplacedAndRemoved() {
        val id = create("Mix")
        assertEquals(PlaylistResult.Done(1), set(id, one))
        assertEquals(one.fileName, coverOf(id))
        assertArrayEquals(one.bytes, store.coverFile(one.fileName).readBytes())
        assertEquals("already that one", PlaylistResult.Unchanged, set(id, one))

        assertEquals(PlaylistResult.Done(1), set(id, two))
        assertEquals(two.fileName, coverOf(id))
        assertEquals("the replaced one's file is gone", listOf(two.fileName), onDisk())

        assertEquals(PlaylistResult.Done(1), set(id, null))
        assertNull(coverOf(id))
        assertEquals(emptyList<String>(), onDisk())
        assertEquals("already none", PlaylistResult.Unchanged, set(id, null))
        assertEquals("written atomically: no temporaries", emptyList<String>(), temporaries())
        // The rest of the playlist is untouched.
        assertEquals("Mix", dao.playlist(id)!!.name)
    }

    @Test
    fun theSameCoverIsOneFileReusedNotWrittenAgain() {
        val a = create("A")
        val b = create("B")
        set(a, one)
        // Marks the stored file: if B's cover were written again, the mark would be gone.
        store.coverFile(one.fileName).writeBytes("mark".toByteArray())
        set(b, PlaylistCover("one".toByteArray()))
        assertEquals(listOf(one.fileName), onDisk())
        assertEquals("mark", store.coverFile(one.fileName).readText())
        assertEquals(one.fileName, coverOf(b))
    }

    @Test
    fun aSharedFileIsDeletedOnlyWhenNoPlaylistUsesIt() {
        val a = create("A")
        val b = create("B")
        val c = create("C")
        set(a, one)
        set(b, one)
        set(c, one)
        set(a, null)
        assertEquals("B and C still use it", listOf(one.fileName), onDisk())
        set(b, two)
        assertEquals("C still uses it", listOf(one.fileName, two.fileName).sorted(), onDisk())
        runBlocking { store.delete(c) }
        assertEquals("deleting its last playlist deletes it", listOf(two.fileName), onDisk())
        runBlocking { store.delete(b) }
        assertEquals(emptyList<String>(), onDisk())
    }

    @Test
    fun aMissingPlaylistGetsNoCoverAndLeavesNoFile() {
        val a = create("A")
        set(a, one)
        assertEquals(PlaylistResult.Stale, set("missing", two))
        assertEquals("the new file is not left orphaned", listOf(one.fileName), onDisk())
        assertEquals(PlaylistResult.Stale, set("missing", one))
        assertEquals("a file another playlist uses is kept", listOf(one.fileName), onDisk())
        assertEquals(one.fileName, coverOf(a))
    }

    @Test
    fun whenTheNewCoverCannotBeStoredThePreviousOneStays() {
        val id = create("Mix")
        set(id, one)
        // The temporary directory replaced by a file: the next write fails.
        File(directory, "tmp").deleteRecursively()
        File(directory, "tmp").writeText("in the way")
        assertEquals(PlaylistResult.Failed, set(id, two))
        assertEquals(one.fileName, coverOf(id))
        assertArrayEquals(one.bytes, store.coverFile(one.fileName).readBytes())
        assertTrue("no file of the new one", two.fileName !in onDisk())
    }

    /** From now on Room refuses every change of a cover (after the new file is stored). */
    private fun refuseCoverChanges() = db.openHelper.writableDatabase.execSQL(
        "CREATE TRIGGER refuse_cover BEFORE UPDATE OF coverFile ON playlists BEGIN SELECT RAISE(ABORT, 'refused by the test'); END"
    )

    private fun allowCoverChanges() = db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_cover")

    @Test
    fun whenRoomRefusesTheChangeThePreviousCoverStaysAndTheNewFileIsRemoved() {
        val id = create("Mix")
        set(id, one)
        refuseCoverChanges()
        assertEquals(PlaylistResult.Failed, set(id, two))
        assertEquals(one.fileName, coverOf(id))
        assertArrayEquals(one.bytes, store.coverFile(one.fileName).readBytes())
        assertEquals("the new file, stored but not taken, is gone", listOf(one.fileName), onDisk())
        assertEquals(emptyList<String>(), temporaries())
        // Removing it fails the same way: it stays.
        assertEquals(PlaylistResult.Failed, set(id, null))
        assertEquals(one.fileName, coverOf(id))
        assertEquals(listOf(one.fileName), onDisk())
        // Nothing left for a later cleanup to recover, and it all works again afterwards.
        allowCoverChanges()
        assertEquals(0, runBlocking { store.sweepCovers() })
        assertEquals(PlaylistResult.Done(1), set(id, two))
        assertEquals(listOf(two.fileName), onDisk())
    }

    @Test
    fun whenRoomRefusesTheChangeAFileOtherPlaylistsUseIsKept() {
        val a = create("A")
        val b = create("B")
        set(a, one)
        set(b, two)
        refuseCoverChanges()
        // A would take B's cover: the file already exists and B still uses it.
        assertEquals(PlaylistResult.Failed, set(a, two))
        assertEquals(one.fileName, coverOf(a))
        assertEquals(two.fileName, coverOf(b))
        assertEquals(listOf(one.fileName, two.fileName).sorted(), onDisk())
        allowCoverChanges()
        assertEquals(0, runBlocking { store.sweepCovers() })
    }

    @Test
    fun theSweepRemovesTemporariesAndFilesNoPlaylistUses() {
        val id = create("Mix")
        set(id, one)
        File(directory, "tmp/${two.fileName}.tmp").writeText("interrupted write")
        files.fileFor(two.fileName).writeText("orphan: its playlist update never happened")
        assertEquals(2, runBlocking { store.sweepCovers() })
        assertEquals(listOf(one.fileName), onDisk())
        assertEquals(emptyList<String>(), temporaries())
        assertEquals(one.fileName, coverOf(id))
    }

    @Test
    fun coversLiveApartFromTheMusicArtworkAndItsCleanup() {
        val app = context.applicationContext as NezhApplication
        assertEquals(File(context.filesDir, "playlist-covers"), app.playlists.coverFile("x.jpg").parentFile)

        // The music artwork's cleanup (orphans, temporaries, budget) only sees its own directory.
        val artwork = ArtworkCacheManager(ArtworkStore(File(base, "artwork")), db.artworkDao(), db.trackDao())
        set(create("Mix"), one)
        files.fileFor(two.fileName).writeText("an orphan of the covers, not of the artwork")
        artwork.cleanup()
        assertEquals(listOf(one.fileName, two.fileName).sorted(), onDisk())
    }
}
