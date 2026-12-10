package com.nezhlabs.nezh.library.favorites

import android.util.Log
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.TitleOrder
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.db.FavoriteEntity
import com.nezhlabs.nezh.library.db.NezhDatabase
import com.nezhlabs.nezh.library.playlist.PlayableQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.Callable

/** What a favorites operation did. */
enum class FavoriteResult { ADDED, REMOVED, UNCHANGED, FAILED }

/**
 * The user's favorite songs (NezhDatabase, table favorites), independent of playlists. The only
 * writer: every operation takes [mutex] and runs as one transaction on Dispatchers.IO with the
 * blocking DAO, as PlaylistStore does. A song is a favorite at most once (its track id is the key).
 * Callers run operations in the application's scope, so closing a screen does not cancel them.
 */
class FavoritesStore(private val db: NezhDatabase, private val clock: () -> Long = System::currentTimeMillis) {
    private val dao = db.favoriteDao()
    private val mutex = Mutex()

    /** Every favorite, in no particular order ([favoriteRows] orders them); a new list on each change. */
    fun observe(): Flow<List<FavoriteEntity>> = dao.observeAll()

    /** Makes [track] a favorite, keeping what it is now as its snapshot; UNCHANGED if it already was. */
    suspend fun add(track: Track): FavoriteResult = write {
        val row = FavoriteEntity(track.id, track.title, track.performer, track.album, track.albumOwner, addedAt = clock())
        if (dao.insert(row) == -1L) FavoriteResult.UNCHANGED else FavoriteResult.ADDED
    }

    /** Makes the track [trackId] no longer a favorite; UNCHANGED if it was not one. */
    suspend fun remove(trackId: String): FavoriteResult = write {
        if (dao.delete(trackId) == 0) FavoriteResult.UNCHANGED else FavoriteResult.REMOVED
    }

    private suspend fun write(block: () -> FavoriteResult): FavoriteResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                db.runInTransaction(Callable { block() })
            } catch (e: RuntimeException) {
                Log.e(TAG, "Favorites not changed", e)
                FavoriteResult.FAILED
            }
        }
    }

    private companion object {
        const val TAG = "FavoritesStore"
    }
}

/** A favorite as shown: its track in the library now, or (not [available]) its snapshot. */
data class FavoriteRow(val track: Track, val available: Boolean)

/**
 * [favorites] as the Favorites page shows them, in library title order ([TitleOrder]): each one's
 * track from the library now ([tracksById]), else its snapshot, marked unavailable. The same track
 * coming back to the library (the same id) makes it available again.
 */
fun favoriteRows(favorites: List<FavoriteEntity>, tracksById: Map<String, Track>, locale: Locale = Locale.getDefault()): List<FavoriteRow> {
    val rows = favorites.map { favorite ->
        tracksById[favorite.trackId]?.let { FavoriteRow(it, available = true) } ?: FavoriteRow(favorite.snapshotTrack(), available = false)
    }
    return TitleOrder.sortByName(rows, locale, name = { it.track.title }, tieBreak = compareBy({ it.track.relativePath }, { it.track.id })).first
}

/**
 * What the favorites [rows] play: the available ones in the order shown, from [startTrackId] (0 if
 * it is not given or not available); the unavailable ones are left out and counted.
 */
internal fun playableFavorites(rows: List<FavoriteRow>, startTrackId: String?): PlayableQueue {
    val tracks = rows.filter { it.available }.map { it.track }
    val start = tracks.indexOfFirst { it.id == startTrackId }.coerceAtLeast(0)
    return PlayableQueue(tracks, start, skipped = rows.size - tracks.size)
}

/** What an unavailable favorite shows, shaped as a track for the song row. Display only: never played. */
private fun FavoriteEntity.snapshotTrack() = Track(
    id = trackId,
    documentUri = "",
    title = titleSnapshot,
    relativePath = "",
    folder = FolderKey("", ""),
    artist = artistSnapshot,
    album = albumSnapshot,
)
