package com.nezhlabs.nezh.library.favorites

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.db.FavoriteEntity
import com.nezhlabs.nezh.library.db.NezhDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** [FavoritesStore] on a real database file. */
@RunWith(AndroidJUnit4::class)
class FavoritesStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "favorites-test.db"
    private lateinit var db: NezhDatabase
    private lateinit var store: FavoritesStore
    private var now = 1_000L

    private val song = Track(
        id = "p::Music/a.mp3", documentUri = "content://p/tree/Music/document/Music%2Fa.mp3", title = "Canción A",
        relativePath = "Music/a.mp3", folder = FolderKey("p", "Music"), artist = null, album = "Álbum", albumArtist = "Varios",
    )

    @Before
    fun setUp() {
        context.deleteDatabase(name)
        open()
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(name)
    }

    private fun open() {
        db = NezhDatabase.open(context, name)
        store = FavoritesStore(db) { now++ }
    }

    private fun favorites(): List<FavoriteEntity> = runBlocking { store.observe().first() }

    @Test
    fun aSongIsAddedOnceWithItsSnapshotAndRemoved() = runBlocking {
        assertEquals(FavoriteResult.ADDED, store.add(song))
        assertEquals(listOf(FavoriteEntity(song.id, "Canción A", "Varios", "Álbum", "Varios", 1_000)), favorites())

        // Again (another screen, a double tap): still one favorite, the first one.
        assertEquals(FavoriteResult.UNCHANGED, store.add(song.copy(title = "Otro título")))
        assertEquals(listOf("Canción A"), favorites().map { it.titleSnapshot })

        assertEquals(FavoriteResult.REMOVED, store.remove(song.id))
        assertEquals(emptyList<FavoriteEntity>(), favorites())
        assertEquals(FavoriteResult.UNCHANGED, store.remove(song.id))
    }

    @Test
    fun favoritesAreKeptWhenTheAppStartsAgain() = runBlocking {
        store.add(song)
        db.close()
        open()
        assertEquals(listOf(song.id), favorites().map { it.trackId })
    }

    @Test
    fun theFavoritesFlowShowsEachChange() = runBlocking {
        val seen = mutableListOf<List<String>>()
        val updates = store.observe()
        assertEquals(emptyList<String>(), updates.first().map { it.trackId })
        store.add(song)
        seen += withTimeout(5_000) { updates.first { it.isNotEmpty() } }.map { it.trackId }
        store.remove(song.id)
        seen += withTimeout(5_000) { updates.first { it.isEmpty() } }.map { it.trackId }
        assertEquals(listOf(listOf(song.id), emptyList()), seen)
    }

    /**
     * Removing the song's folder deletes its folder_tracks rows (cascade) and then its tracks row
     * (deleteOrphans), as MusicLibrary does: the favorite stays, shown from its snapshot, and works
     * again once the same track is back in the library.
     */
    @Test
    fun aFavoriteSurvivesItsFolderBeingRemovedAndComesBackWithTheTrack() = runBlocking {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("INSERT INTO folders VALUES ('p::Music', 'p', 'Music', 'content://p/tree/Music', 'Music', 0, 'READY', 1000, 2000)")
        sql.execSQL(
            "INSERT INTO tracks (id, authority, documentId, displayName, metadataState) VALUES ('${song.id}', 'p', 'Music/a.mp3', 'a.mp3', 1)"
        )
        sql.execSQL("INSERT INTO folder_tracks VALUES ('p::Music', '${song.id}', 'a.mp3', '${song.documentUri}', X'01')")
        store.add(song)

        sql.execSQL("DELETE FROM folders WHERE id = 'p::Music'")
        assertEquals("orphan deleted", 1, db.trackDao().deleteOrphans())
        assertEquals(listOf(song.id), favorites().map { it.trackId })

        val gone = favoriteRows(favorites(), tracksById = emptyMap()).single()
        assertEquals(false, gone.available)
        assertEquals("Canción A", gone.track.title)
        assertEquals(true, favoriteRows(favorites(), mapOf(song.id to song)).single().available)
    }
}
