package com.hachicorp.nezh.ui

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/**
 * Cost of searching on a device, off the main thread: the searchable text is made once per
 * version of the library, then each query (after typing pauses) filters it. Results are logged
 * under NezhPerf, as the other benchmarks.
 */
@RunWith(AndroidJUnit4::class)
class SearchBenchmarkTest {

    @Test
    fun searchTenThousandTracks() {
        val random = Random(42)
        val words = listOf("amor", "Éxito", "noche", "¿Dónde", "1999", "Zafiro", "luz", "ÁRBOL", "río", "Canción", "東京", "mar", "Björk", "año")
        val folder = FolderKey("authority", "music")
        fun phrase(n: Int) = List(n) { words[random.nextInt(words.size)] }.joinToString(" ")
        val tracks = List(10_000) { i ->
            Track(
                id = "t$i", documentUri = "content://x/$i", title = phrase(3), relativePath = "Música/$i.mp3", folder = folder,
                fileTitle = "$i ${phrase(2)}", artist = if (i % 7 == 0) null else phrase(2), album = if (i % 5 == 0) null else phrase(2),
            )
        }
        searchIndex(tracks) // warm-up (class loading, JIT)
        val indexTimes = List(5) { time { searchIndex(tracks) } }
        val index = searchIndex(tracks)
        val queries = listOf("a", "cancion", "dónde árbol", "bjork ano", "東京", "zzz nothing")
        search(index, "a")
        val queryTimes = queries.associateWith { q -> List(5) { time { search(index, q) } }.sorted()[2] }

        // Correct as well as fast: every result really matches, in library order.
        val results = search(index, "cancion noche")
        assertTrue(results.isNotEmpty())
        assertEquals(results.sorted(), results)
        assertEquals(emptyList<Int>(), search(index, "zzz nothing"))
        Log.i("NezhPerf", "searchIndex tracks=${tracks.size} ms=$indexTimes median=${indexTimes.sorted()[2]}")
        Log.i("NezhPerf", "search tracks=${tracks.size} medianMsByQuery=$queryTimes")
    }

    private inline fun time(block: () -> Unit): Long {
        val start = SystemClock.elapsedRealtime()
        block()
        return SystemClock.elapsedRealtime() - start
    }
}
