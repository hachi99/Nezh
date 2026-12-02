package com.hachicorp.nezh.playback

import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.db.TrackEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The saved session in a real database file: written whole, read back exactly, latest write wins. */
@RunWith(AndroidJUnit4::class)
class PlaybackSessionStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "session-store-test.db"
    private val artwork = File(context.cacheDir, "artwork-test")
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaybackSessionStore

    @Before
    fun open() {
        context.deleteDatabase(name)
        db = NezhDatabase.open(context, name)
        store = PlaybackSessionStore(db, artwork)
    }

    @After
    fun close() {
        store.awaitWrites()
        db.close()
        context.deleteDatabase(name)
    }

    private fun entry(id: String, file: String) =
        SavedEntry(id, "p::Music/$file", "content://p/tree/Music/document/Music%2F$file")

    private val queue = listOf(entry("e1", "a.mp3"), entry("e2", "b.mp3"), entry("e3", "a.mp3"), entry("e4", "c.mp3"))

    private fun session(entries: List<SavedEntry> = queue, current: String? = "e3") = SavedSession(
        entries = entries,
        currentEntryId = current,
        positionMs = 42_000,
        wasPlaying = true,
        shuffleEnabled = entries.isNotEmpty(),
        shuffleOrder = if (entries.isEmpty()) null else entries.indices.reversed().toList(),
        repeatMode = Player.REPEAT_MODE_ALL,
        playNextBlock = entries.take(2).map { it.entryId },
    )

    private fun load(): PlaybackSessionStore.Restored? {
        val result = AtomicReference<PlaybackSessionStore.Restored?>()
        val done = CountDownLatch(1)
        store.load { result.set(it); done.countDown() }
        check(done.await(10, TimeUnit.SECONDS))
        return result.get()
    }

    @Test
    fun nothingSavedReadsAsNoSession() {
        assertNull(load())
    }

    @Test
    fun aSavedSessionReadsBackExactly() {
        store.save(SessionWrite.Full(session()))
        val restored = load()!!
        assertEquals(restorePlan(session()), restored.plan)
        assertEquals(listOf("e1", "e2", "e3", "e4"), restored.items.map { it.entryId() })
        assertEquals(queue.map { it.trackId }, restored.items.map { it.mediaId })
        assertEquals(queue.map { it.documentUri }, restored.items.map { it.localConfiguration?.uri.toString() })
    }

    @Test
    fun anEmptiedQueueIsASessionWithoutEntriesNotAMissingOne() {
        store.save(SessionWrite.Full(session()))
        store.save(SessionWrite.Full(session(entries = emptyList(), current = null)))
        val restored = load()!!
        assertEquals(emptyList<SavedEntry>(), restored.plan.entries)
        assertEquals(-1, restored.plan.currentIndex)
        assertEquals(emptyList<Any>(), restored.items)
    }

    @Test
    fun aSmallerQueueReplacesTheWholeOldOne() {
        store.save(SessionWrite.Full(session()))
        store.awaitWrites()
        store.save(SessionWrite.Full(session(entries = queue.take(1), current = "e1")))
        store.awaitWrites()
        assertEquals("no entry of the old queue is left", 1, db.playbackSessionDao().entries().size)
        assertEquals(listOf("e1"), load()!!.items.map { it.entryId() })
    }

    @Test
    fun theLatestOfManySavesWins() {
        repeat(200) { n -> store.save(SessionWrite.Full(session(entries = queue.take(1 + n % 4), current = "e1"))) }
        store.save(SessionWrite.Position("e1", 7_000, wasPlaying = false))
        val last = session(entries = queue.take(3), current = "e2")
        store.save(SessionWrite.Full(last))
        store.save(SessionWrite.Position("e2", 9_000, wasPlaying = false))
        val restored = load()!!
        assertEquals(listOf("e1", "e2", "e3"), restored.items.map { it.entryId() })
        assertEquals(1, restored.plan.currentIndex)
        assertEquals(9_000, restored.plan.positionMs)
    }

    @Test
    fun aPositionUpdateChangesOnlyThePosition() {
        store.save(SessionWrite.Full(session()))
        store.awaitWrites()
        store.save(SessionWrite.Position("e4", 1_500, wasPlaying = false))
        store.awaitWrites()
        val row = db.playbackSessionDao().session()!!
        assertEquals("e4", row.currentEntryId)
        assertEquals(1_500, row.positionMs)
        assertEquals(false, row.wasPlaying)
        assertEquals(4, db.playbackSessionDao().entries().size)
    }

    @Test
    fun aPositionWithoutASavedSessionCreatesNothing() {
        store.save(SessionWrite.Position("e1", 1_000, wasPlaying = true))
        assertNull(load())
    }

    // --- Relocation before a folder is removed (nested folders Music and Music/Rock) -----------

    private val musicFolder = com.hachicorp.nezh.library.FolderKey("p", "Music")
    private fun viaMusic(file: String) = "content://p/tree/Music/document/Music%2F$file"
    private fun viaRock(file: String) = "content://p/tree/Music%2FRock/document/Music%2FRock%2F$file"
    private val shared = SavedEntry("s1", "p::Music/Rock/r.mp3", viaMusic("Rock%2Fr.mp3"))
    private val sharedAgain = SavedEntry("s2", "p::Music/Rock/r.mp3", viaMusic("Rock%2Fr.mp3"))
    private val onlyInMusic = SavedEntry("m1", "p::Music/m.mp3", viaMusic("m.mp3"))
    private val alreadyInRock = SavedEntry("k1", "p::Music/Rock/k.mp3", viaRock("k.mp3"))
    private val relocations = mapOf(shared.trackId to viaRock("r.mp3"), alreadyInRock.trackId to viaRock("k.mp3"))

    private fun storedUris() = db.playbackSessionDao().entries().associate { it.entryId to it.documentUri }

    @Test
    fun withoutALiveQueueOnlyTheSavedEntriesOfThatFolderMove() {
        store.save(SessionWrite.Full(session(entries = listOf(shared, onlyInMusic, sharedAgain, alreadyInRock), current = "s1")))
        assertEquals(true, store.relocate(musicFolder, relocations).await(5_000, 5_000))
        assertEquals(
            mapOf("s1" to viaRock("r.mp3"), "m1" to viaMusic("m.mp3"), "s2" to viaRock("r.mp3"), "k1" to viaRock("k.mp3")),
            storedUris(),
        )
        assertEquals("ids, order and the rest unchanged", listOf("s1", "m1", "s2", "k1"), load()!!.plan.entries.map { it.entryId })
    }

    @Test
    fun aRelocationThatCouldNotStartInTimeNeverRuns() {
        store.save(SessionWrite.Full(session(entries = listOf(shared), current = "s1")))
        store.awaitWrites()
        val hold = store.holdForTest() // the writer is busy (e.g. saving a very large queue)
        val relocation = store.relocate(musicFolder, relocations)
        assertEquals(false, relocation.await(startTimeoutMs = 200, runTimeoutMs = 1_000))
        hold.countDown()
        store.awaitWrites()
        assertEquals("cancelled: nothing written late", mapOf("s1" to viaMusic("Rock%2Fr.mp3")), storedUris())
    }

    @Test
    fun aLiveQueueIsMovedAfterTheSavedOneAndItsOwnSaveIsWrittenBeforeTheEnd() {
        store.save(SessionWrite.Full(session(entries = listOf(shared), current = "s1")))
        val seenByLive = AtomicReference<Map<String, String>>()
        store.attach { folder, locations, applied ->
            // On the writer thread: the saved session has already moved.
            seenByLive.set(storedUris())
            assertEquals(musicFolder, folder)
            assertEquals(relocations, locations)
            // The service moves its queue and saves (here: a later state), then says it is done.
            Thread {
                store.save(SessionWrite.Full(session(entries = listOf(shared.copy(documentUri = viaRock("r.mp3")), alreadyInRock), current = "k1")))
                applied()
            }.start()
        }
        try {
            assertEquals(true, store.relocate(musicFolder, relocations).await(5_000, 5_000))
            assertEquals(mapOf("s1" to viaRock("r.mp3")), seenByLive.get())
            // Its save is already written when the relocation ends.
            assertEquals(mapOf("s1" to viaRock("r.mp3"), "k1" to viaRock("k.mp3")), storedUris())
        } finally {
            store.detach()
        }
    }

    @Test
    fun itemsTakeTheIndexMetadataAndATrackTheIndexNoLongerKnowsKeepsItsEntry() {
        db.trackDao().upsertTracks(
            listOf(TrackEntity(id = "p::Music/a.mp3", authority = "p", documentId = "Music/a.mp3", displayName = "a.mp3", mimeType = null, sizeBytes = null, lastModified = null, title = "Canción A"))
        )
        store.save(SessionWrite.Full(session()))
        val items = load()!!.items
        assertEquals("the index's title tag", "Canción A", items[0].mediaMetadata.title)
        assertEquals("Canción A", items[2].mediaMetadata.title)
        // b.mp3 is not in the index: its entry is still there, titled from its file.
        assertEquals("e2", items[1].entryId())
        assertNull(items[1].mediaMetadata.title)
        assertEquals("b", items[1].fileTitle())
    }
}
