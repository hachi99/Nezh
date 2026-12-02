package com.hachicorp.nezh.ui

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TitleOrder
import com.hachicorp.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/**
 * Cost of grouping a library into artists, albums and genres (libraryCollections), off the main
 * thread, once per library version. Logged under NezhPerf, as the other benchmarks.
 */
@RunWith(AndroidJUnit4::class)
class CollectionsBenchmarkTest {

    private fun library(size: Int): List<Track> {
        val random = Random(size)
        val folder = FolderKey("authority", "music")
        val artists = size / 12 + 1 // ~12 songs per artist, ~2 albums each
        return TitleOrder.sort(
            List(size) { i ->
                val artist = random.nextInt(artists)
                val album = artist * 2 + random.nextInt(2)
                Track(
                    id = "t$i", documentUri = "content://x/$i", title = "Canción ${random.nextInt(size)} Ñandú", relativePath = "M/$i.mp3",
                    folder = folder, fileTitle = "$i",
                    artist = if (i % 50 == 0) null else "Artista $artist",
                    album = if (i % 40 == 0) null else "Álbum $album",
                    albumArtist = if (i % 9 == 0) "Varios" else null,
                    genre = if (i % 30 == 0) null else "Género ${artist % 25}",
                    year = if (i % 7 == 0) null else 1960 + album % 60,
                )
            }
        ).first
    }

    @Test
    fun groupOneTenAndFiftyThousandTracks() {
        libraryCollections(library(1_000)) // warm-up (class loading, JIT)
        for (size in listOf(1_000, 10_000, 50_000)) {
            val tracks = library(size)
            val times = List(5) {
                val start = SystemClock.elapsedRealtime()
                libraryCollections(tracks)
                SystemClock.elapsedRealtime() - start
            }
            val c = libraryCollections(tracks)
            assertEquals("every song in exactly one album", size, c.albums.sumOf { it.tracks.size })
            assertEquals("every song under exactly one artist", size, c.artists.sumOf { a -> a.albums.sumOf { it.tracks.size } })
            Log.i("NezhPerf", "libraryCollections tracks=$size artists=${c.artists.size} albums=${c.albums.size} genres=${c.genres.size} ms=$times median=${times.sorted()[2]}")
        }
    }
}
