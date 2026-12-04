package com.hachicorp.nezh.library.playlist

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.db.PlaylistEntity
import com.hachicorp.nezh.library.db.PlaylistEntryEntity
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Times of the playlist operations on a real database file, median of 5 runs, logged under NezhPerf
 * (counts and durations only). Targets (proposed, not guaranteed): add or remove 1,000 entries
 * ≤ 300 ms, a move without compaction ≤ 20 ms, compacting 10,000 entries ≤ 500 ms, reading a playlist
 * of 10,000 entries ≤ 500 ms. It reports; it does not fail on time (emulators vary too much).
 */
@RunWith(AndroidJUnit4::class)
class PlaylistBenchmarkTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "playlist-bench.db"
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore

    @Before
    fun open() {
        context.deleteDatabase(name)
        db = NezhDatabase.open(context, name)
        store = PlaylistStore(db, testCoverFiles())
    }

    @After
    fun close() {
        db.close()
        context.deleteDatabase(name)
    }

    private val folder = FolderKey("p", "Music")
    private fun tracks(n: Int, from: Int = 0) = List(n) { i ->
        Track(id = "t${from + i}", documentUri = "content://p/${from + i}", title = "Song ${from + i}", relativePath = "Music/${from + i}", folder = folder, artist = "Artist ${i % 50}", album = "Album ${i % 200}")
    }

    private fun median(runs: Int = 5, prepare: () -> Unit = {}, block: () -> Unit): Long {
        val times = (1..runs).map {
            prepare()
            val start = SystemClock.elapsedRealtimeNanos()
            block()
            (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
        }
        return times.sorted()[runs / 2]
    }

    private fun report(what: String, ms: Long, target: Long) =
        Log.i("NezhPerf", "playlist $what ms=$ms target=$target ${if (ms <= target) "ok" else "OVER"}")

    /**
     * A compaction of 10,000 entries, launched on the main thread as the app does: the main thread
     * keeps running (heartbeat), a read is served meanwhile (WAL), and another write waits for the
     * transaction to end (SQLite has one writer). Reported under NezhPerf.
     */
    @Test
    fun aCompactionDoesNotBlockTheMainThreadAndOnlyOtherWritesWait() {
        val packed = "packed"
        db.playlistDao().insertPlaylist(PlaylistEntity(packed, "Packed", position = -1, createdAt = 0))
        db.playlistDao().insertEntries(List(10_000) { i -> PlaylistEntryEntity("e$i", packed, i.toLong(), "t$i", "Song $i", null, null, null, 0) })
        val journal = db.openHelper.readableDatabase.query("PRAGMA journal_mode").use { it.moveToFirst(); it.getString(0) }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var last = 0L
        var longestGap = 0L
        var beating = true
        val beat = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                longestGap = maxOf(longestGap, now - last)
                last = now
                if (beating) handler.postDelayed(this, 16)
            }
        }
        instrumentation.runOnMainSync {
            last = SystemClock.uptimeMillis()
            handler.post(beat)
        }
        val done = java.util.concurrent.CountDownLatch(1)
        var result: PlaylistResult? = null
        val started = SystemClock.elapsedRealtime()
        instrumentation.runOnMainSync {
            kotlinx.coroutines.MainScope().launch {
                result = store.moveEntry("e9999", afterEntryId = "e0") // no room between 0 and 1: compacts
                done.countDown()
            }
        }
        SystemClock.sleep(100) // let the compaction start
        val readStart = SystemClock.elapsedRealtime()
        db.playlistDao().playlist(packed)
        val readMs = SystemClock.elapsedRealtime() - readStart
        val writeStart = SystemClock.elapsedRealtime()
        db.playlistDao().rename(packed, "Renamed") // outside PlaylistStore on purpose: just another writer
        val writeMs = SystemClock.elapsedRealtime() - writeStart
        done.await(30, java.util.concurrent.TimeUnit.SECONDS)
        val compactionMs = SystemClock.elapsedRealtime() - started
        instrumentation.runOnMainSync { beating = false }

        Log.i("NezhPerf", "playlist compaction journal=$journal totalMs=$compactionMs mainLongestGapMs=$longestGap readDuringMs=$readMs otherWriteWaitedMs=$writeMs")
        assertEquals(PlaylistResult.Done(1), result)
        assertEquals("moved right after the first", "e9999", db.playlistDao().entryPositions(packed)[1].id)
        org.junit.Assert.assertTrue("main thread blocked for $longestGap ms", longestGap < 300)
    }

    @Test
    fun operationTimes() = runBlocking {
        val id = (store.create("Bench") as PlaylistResult.Created).id
        store.addTracks(id, tracks(10_000))

        report("read10000", median { runBlocking { assertEquals(10_000, store.entries(id).size) } }, 500)

        var added = 0
        report("add1000", median { runBlocking { store.addTracks(id, tracks(1_000, from = 20_000 + 1_000 * added++)) } }, 300)

        var batch: List<String> = emptyList()
        report(
            "remove1000",
            median(prepare = { batch = db.playlistDao().entryPositions(id).take(1_000).map { it.id } }) {
                runBlocking { store.removeEntries(id, batch) }
            },
            300,
        )

        var move = 0
        var rows = db.playlistDao().entryPositions(id)
        report(
            "move",
            median(prepare = { rows = db.playlistDao().entryPositions(id) }) {
                runBlocking { store.moveEntry(rows[rows.size - 1 - move].id, afterEntryId = rows[move++].id) }
            },
            20,
        )

        // 10,000 entries on consecutive positions: the first move between two of them compacts them all.
        val packed = "packed"
        db.playlistDao().insertPlaylist(PlaylistEntity(packed, "Packed", position = -1, createdAt = 0))
        var round = 0
        report(
            "compact10000",
            median(prepare = {
                db.playlistDao().deleteAllEntries(packed)
                db.playlistDao().insertEntries(List(10_000) { i -> PlaylistEntryEntity("r${round}e$i", packed, i.toLong(), "t$i", "Song $i", null, null, null, 0) })
            }) {
                runBlocking { store.moveEntry("r${round}e9999", afterEntryId = "r${round}e0") }
                round++
            },
            500,
        )
        // Compacted (0, 1024, ...) and the moved entry right after the first one.
        val positions = db.playlistDao().entryPositions(packed)
        assertEquals(listOf(0L, 512L, 1024L), positions.take(3).map { it.position })
        assertEquals("r${round - 1}e9999", positions[1].id)
        assertEquals(10_000, positions.map { it.position }.distinct().size)
    }
}
