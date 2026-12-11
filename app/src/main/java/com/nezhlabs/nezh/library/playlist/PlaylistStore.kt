package com.nezhlabs.nezh.library.playlist

import android.util.Log
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.artwork.ArtworkStore
import com.nezhlabs.nezh.library.db.NezhDatabase
import com.nezhlabs.nezh.library.db.PlaylistEntity
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import com.nezhlabs.nezh.library.db.PlaylistSummary
import com.nezhlabs.nezh.library.db.PositionedRow
import com.nezhlabs.nezh.library.playlist.exports.PlaylistBackupContent
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExportData
import com.nezhlabs.nezh.library.playlist.exports.StoredFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Callable

/** What a playlist operation did. */
sealed interface PlaylistResult {
    /** A playlist was created, with [added] songs. */
    data class Created(val id: String, val added: Int = 0) : PlaylistResult
    /** A backup was restored as playlist [id]; [asCopy]: with new ids, because its own were in use. */
    data class Restored(val id: String, val asCopy: Boolean) : PlaylistResult
    /** [count] rows were changed. */
    data class Done(val count: Int) : PlaylistResult
    /** Nothing to do: it already was that way. */
    data object Unchanged : PlaylistResult
    /** An id no longer exists (or is not in that playlist): nothing was changed. */
    data object Stale : PlaylistResult
    data object InvalidName : PlaylistResult
    /** A description longer than [MAX_DESCRIPTION_LENGTH]: nothing was changed. */
    data object TooLong : PlaylistResult
    /** The database refused it (logged): nothing was changed. */
    data object Failed : PlaylistResult
}

/**
 * The user's playlists (NezhDatabase, tables playlists and playlist_entries). The only writer: every
 * operation takes [mutex], so they never interleave, and runs as one transaction on Dispatchers.IO
 * with the blocking DAO (the project's DAO convention), so it is applied whole or not at all. Every
 * operation names rows by id; an id that no longer exists changes nothing ([PlaylistResult.Stale]).
 *
 * Callers should run operations in a scope that outlives the screen (the application's), so closing
 * a screen does not cancel them; if the process dies meanwhile, the transaction is simply not applied.
 *
 * It also owns the playlists' own covers: the files in [coverFiles] (written atomically, named by
 * their content), kept in step with `coverFile` under the same lock (see [setCover], [sweepCovers]).
 */
class PlaylistStore(
    private val db: NezhDatabase,
    private val coverFiles: ArtworkStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.playlistDao()
    private val mutex = Mutex()

    fun observePlaylists(): Flow<List<PlaylistSummary>> = dao.observePlaylists()

    fun observeEntries(playlistId: String): Flow<List<PlaylistEntryEntity>> = dao.observeEntries(playlistId)

    /** A playlist's entries now, in order. */
    suspend fun entries(playlistId: String): List<PlaylistEntryEntity> = withContext(Dispatchers.IO) { dao.entries(playlistId) }

    /**
     * Playlist [id] whole, for an export: the playlist, its entries in order, what Room still has about
     * their tracks' files (also for folders that cannot be read now), and its own cover's bytes as
     * stored. Read under the lock, in one transaction, so no edit or cover change lands in the middle.
     * Null: no such playlist. A cover whose file cannot be read is left out (logged).
     */
    suspend fun exportData(id: String): PlaylistExportData? = locked {
        val read = db.runInTransaction(Callable {
            dao.playlist(id)?.let { playlist ->
                val entries = dao.entries(id)
                val trackIds = entries.mapNotNullTo(LinkedHashSet()) { it.trackId }.toList()
                val files = HashMap<String, StoredFile>(trackIds.size * 2)
                val tracks = db.trackDao()
                trackIds.chunked(MAX_QUERY_ARGS).forEach { chunk ->
                    tracks.getTracks(chunk).forEach { files[it.id] = StoredFile(it.displayName, it.durationMs) }
                }
                Triple(playlist, entries, files)
            }
        }) ?: return@locked null
        val (playlist, entries, files) = read
        val cover = playlist.coverFile?.let { name ->
            try {
                coverFiles.read(name) { it.readBytes() } ?: null.also { Log.w(TAG, "The playlist's cover file is missing; exported without it") }
            } catch (e: IOException) {
                Log.w(TAG, "The playlist's cover could not be read; exported without it", e)
                null
            }
        }
        PlaylistExportData(playlist, entries, files, cover)
    }

    /**
     * Restores a checked backup (readBackup) as a new playlist, last; never over another one.
     * - Its own ids are kept when none is in use: neither its playlist id nor any of its entry ids. If
     *   any is, every id is new ([PlaylistResult.Restored.asCopy]).
     * - Entries keep their order, repeats, track ids (null too: unavailable ones stay), snapshots,
     *   `addedAt` and `sourceFileName`; their positions are made anew (PlaylistPositions).
     * - Its cover file (the JPEG as it came, named by its content) is stored first, then Room takes
     *   everything in one transaction. If that fails, nothing is in Room, and the file goes unless
     *   another playlist uses it.
     */
    suspend fun restore(backup: PlaylistBackupContent): PlaylistResult = locked {
        val cover = backup.cover
        val coverName = cover?.let(::coverFileName)
        if (cover != null && coverName != null && !coverFiles.exists(coverName)) {
            try {
                coverFiles.write(coverName, cover)
            } catch (e: IOException) {
                Log.e(TAG, "The backup's cover could not be stored; nothing was restored", e)
                return@locked PlaylistResult.Failed
            }
        }
        val result = transaction {
            val inUse = dao.playlist(backup.playlist.id) != null ||
                backup.entries.asSequence().map { it.entryId }.chunked(MAX_QUERY_ARGS).any { dao.existingEntryIds(it).isNotEmpty() }
            val id = if (inUse) UUID.randomUUID().toString() else backup.playlist.id
            val position = append(playlists, 1).single()
            dao.insertPlaylist(PlaylistEntity(id, backup.playlist.name, position, backup.playlist.createdAt, backup.playlist.description, coverName))
            if (backup.entries.isNotEmpty()) {
                insertEntries(id, backup.entries) { playlistId, entry, entryPosition, _ ->
                    PlaylistEntryEntity(
                        entryId = if (inUse) UUID.randomUUID().toString() else entry.entryId,
                        playlistId = playlistId,
                        position = entryPosition,
                        trackId = entry.trackId,
                        titleSnapshot = entry.titleSnapshot,
                        artistSnapshot = entry.artistSnapshot,
                        albumSnapshot = entry.albumSnapshot,
                        albumOwnerSnapshot = entry.albumOwnerSnapshot,
                        addedAt = entry.addedAt,
                        sourceFileName = entry.sourceFileName,
                    )
                }
            }
            PlaylistResult.Restored(id, asCopy = inUse)
        }
        if (result !is PlaylistResult.Restored) coverName?.let(::deleteIfUnused)
        result
    }

    /** An empty playlist named [name], last. */
    suspend fun create(name: String): PlaylistResult = createWithTracks(name, emptyList())

    /** A playlist named [name], last, with [tracks] in that order. */
    suspend fun createWithTracks(name: String, tracks: List<Track>): PlaylistResult =
        createWith(name, tracks) { playlistId, track, position, now -> entryOf(playlistId, track, position, now) }

    /**
     * A playlist imported from a file: named [name], last, with [entries] (the songs found) in the file's
     * order (repeats are separate entries). Created whole or not at all, like any other.
     */
    suspend fun createImported(name: String, entries: List<PlaylistImportEntry>): PlaylistResult =
        createWith(name, entries) { playlistId, entry, position, now -> entry.toRow(playlistId, position, now) }

    /** A playlist named [name], last, with one entry per item ([row]), in one transaction. */
    private suspend fun <T> createWith(name: String, items: List<T>, row: (String, T, Long, Long) -> PlaylistEntryEntity): PlaylistResult {
        val clean = name.trim().ifEmpty { return PlaylistResult.InvalidName }
        return write {
            val id = UUID.randomUUID().toString()
            val position = append(playlists, 1).single()
            dao.insertPlaylist(PlaylistEntity(id, clean, position, createdAt = clock()))
            if (items.isNotEmpty()) insertEntries(id, items, row)
            PlaylistResult.Created(id, added = items.size)
        }
    }

    suspend fun rename(id: String, name: String): PlaylistResult {
        val clean = name.trim().ifEmpty { return PlaylistResult.InvalidName }
        return write { if (dao.rename(id, clean) == 0) PlaylistResult.Stale else PlaylistResult.Done(1) }
    }

    /** Sets the playlist's description, as [playlistDescription] makes it (blank: none). */
    suspend fun setDescription(id: String, description: String): PlaylistResult {
        val clean = playlistDescription(description)
        if (clean != null && clean.length > MAX_DESCRIPTION_LENGTH) return PlaylistResult.TooLong
        return write { if (dao.setDescription(id, clean) == 0) PlaylistResult.Stale else PlaylistResult.Done(1) }
    }

    /** Deletes a playlist and its entries, and its cover's file if no other playlist uses it; never the songs' files. */
    suspend fun delete(id: String): PlaylistResult = locked {
        var cover: String? = null
        val result = transaction {
            cover = dao.playlist(id)?.coverFile
            dao.deleteAllEntries(id)
            if (dao.deletePlaylist(id) == 0) PlaylistResult.Stale else PlaylistResult.Done(1)
        }
        if (result is PlaylistResult.Done) cover?.let(::deleteIfUnused)
        result
    }

    /** Where the cover file [fileName] (a playlist's `coverFile`) is. */
    fun coverFile(fileName: String): File = coverFiles.fileFor(fileName)

    /**
     * Sets playlist [id]'s own cover ([PlaylistCoverProcessor] made it), or removes it (null).
     * - The new file is stored first (or reused: the same content has the same name), then Room points
     *   at it: until then, and if anything fails, the previous cover stays.
     * - Then the previous file is deleted if no playlist uses it any more; so is the new one if Room
     *   did not take it (failed, or the playlist is gone).
     */
    suspend fun setCover(id: String, cover: PlaylistCover?): PlaylistResult = locked {
        val name = cover?.fileName
        if (cover != null && !coverFiles.exists(cover.fileName)) {
            try {
                coverFiles.write(cover.fileName, cover.bytes)
            } catch (e: IOException) {
                Log.e(TAG, "Playlist cover could not be stored; nothing was changed", e)
                return@locked PlaylistResult.Failed
            }
        }
        var previous: String? = null
        val result = transaction {
            val playlist = dao.playlist(id) ?: return@transaction PlaylistResult.Stale
            previous = playlist.coverFile
            if (previous == name) return@transaction PlaylistResult.Unchanged
            dao.setCover(id, name)
            PlaylistResult.Done(1)
        }
        if (result is PlaylistResult.Done) previous?.let(::deleteIfUnused) else name?.let(::deleteIfUnused)
        result
    }

    /**
     * Removes what an interrupted cover change may have left: temporary files, and files no playlist
     * uses (written, but the process died before Room took them). Returns how many were removed.
     */
    suspend fun sweepCovers(): Int = locked {
        try {
            val used = dao.coverFiles().toSet()
            coverFiles.deleteTemporaryFiles() + coverFiles.listFileNames().count { it !in used && coverFiles.delete(it) }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Playlist covers could not be checked", e)
            0
        }
    }

    /** Deletes cover file [name] unless a playlist uses it. Inside [locked]; a failure leaves it to [sweepCovers]. */
    private fun deleteIfUnused(name: String) {
        try {
            if (dao.coverUses(name) == 0) coverFiles.delete(name)
        } catch (e: RuntimeException) {
            Log.e(TAG, "Unused playlist cover not deleted yet", e)
        }
    }

    /** Moves playlist [id] right after [afterId]; null: to the start. */
    suspend fun movePlaylist(id: String, afterId: String?): PlaylistResult = write { move(playlists, id, afterId) }

    /** Adds [tracks] at the end of the playlist, in that order (duplicates are new appearances). */
    suspend fun addTracks(playlistId: String, tracks: List<Track>): PlaylistResult {
        if (tracks.isEmpty()) return PlaylistResult.Unchanged
        return write {
            if (dao.playlist(playlistId) == null) return@write PlaylistResult.Stale
            insertEntries(playlistId, tracks) { id, track, position, now -> entryOf(id, track, position, now) }
            PlaylistResult.Done(tracks.size)
        }
    }

    /** Removes these appearances from the playlist (ids not in it are ignored); never the songs' files. */
    suspend fun removeEntries(playlistId: String, entryIds: Collection<String>): PlaylistResult = write {
        PlaylistResult.Done(entryIds.distinct().chunked(MAX_QUERY_ARGS).sumOf { dao.deleteEntries(playlistId, it) })
    }

    /** Moves entry [entryId] right after [afterEntryId] of the same playlist; null: to the start. */
    suspend fun moveEntry(entryId: String, afterEntryId: String?): PlaylistResult = write {
        val entry = dao.entry(entryId) ?: return@write PlaylistResult.Stale
        move(EntriesOf(entry.playlistId), entryId, afterEntryId)
    }

    /** One entry per item ([row]: playlist id, item, position, now) at the end of the playlist, in their order. */
    private fun <T> insertEntries(playlistId: String, items: List<T>, row: (String, T, Long, Long) -> PlaylistEntryEntity) {
        val positions = append(EntriesOf(playlistId), items.size)
        val now = clock()
        items.zip(positions).chunked(MAX_QUERY_ARGS).forEach { chunk ->
            dao.insertEntries(chunk.map { (item, position) -> row(playlistId, item, position, now) })
        }
    }

    /** One operation: serialized, off the main thread, in one transaction; refused by the database = nothing changed. */
    private suspend fun write(block: () -> PlaylistResult): PlaylistResult = locked { transaction(block) }

    /** Serialized with every other operation, off the main thread. */
    private suspend fun <T> locked(block: () -> T): T = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    /** [block] in one transaction; refused by the database = nothing changed. */
    private fun transaction(block: () -> PlaylistResult): PlaylistResult = try {
        db.runInTransaction(Callable { block() })
    } catch (e: RuntimeException) {
        Log.e(TAG, "Playlist operation failed; nothing was changed", e)
        PlaylistResult.Failed
    }

    // --- Positions (see PlaylistPositions); inside the operation's transaction ---------------------------

    /** The ordered set positions are computed in: all playlists, or the entries of one. */
    private interface Ordered {
        /** Position of [id], or null if it is not in this set. */
        fun positionOf(id: String): Long?
        fun after(position: Long, excluding: String): Long?
        fun first(excluding: String): Long?
        fun max(): Long?
        fun all(): List<PositionedRow>
        fun set(id: String, position: Long)
        /** UPDATE setting the position (1st argument) of one row by id (2nd), for compacting. */
        val setPositionSql: String
    }

    private val playlists = object : Ordered {
        override fun positionOf(id: String) = dao.playlist(id)?.position
        override fun after(position: Long, excluding: String) = dao.playlistPositionAfter(position, excluding)
        override fun first(excluding: String) = dao.firstPlaylistPosition(excluding)
        override fun max() = dao.maxPlaylistPosition()
        override fun all() = dao.playlistPositions()
        override fun set(id: String, position: Long) = dao.setPlaylistPosition(id, position)
        override val setPositionSql = "UPDATE playlists SET position = ? WHERE id = ?"
    }

    private inner class EntriesOf(private val playlistId: String) : Ordered {
        override fun positionOf(id: String) = dao.entry(id)?.takeIf { it.playlistId == playlistId }?.position
        override fun after(position: Long, excluding: String) = dao.entryPositionAfter(playlistId, position, excluding)
        override fun first(excluding: String) = dao.firstEntryPosition(playlistId, excluding)
        override fun max() = dao.maxEntryPosition(playlistId)
        override fun all() = dao.entryPositions(playlistId)
        override fun set(id: String, position: Long) = dao.setEntryPosition(id, position)
        override val setPositionSql = "UPDATE playlist_entries SET position = ? WHERE entryId = ?"
    }

    /** Positions for [count] rows at the end of [set], compacting it first if there is no room. */
    private fun append(set: Ordered, count: Int): List<Long> =
        PlaylistPositions.appended(set.max(), count)
            ?: run { compact(set); PlaylistPositions.appended(set.max(), count) }
            ?: error("No room to append after a compaction")

    /**
     * Moves [id] right after [afterId] (null: to the start). Neighbours are found without [id] itself;
     * only [id] is written, unless there is no room there: then the set is compacted and the move
     * computed again (after a compaction there is always room).
     */
    private fun move(set: Ordered, id: String, afterId: String?): PlaylistResult {
        if (set.positionOf(id) == null) return PlaylistResult.Stale
        if (afterId == id) return PlaylistResult.Unchanged
        if (afterId != null && set.positionOf(afterId) == null) return PlaylistResult.Stale
        repeat(2) { attempt ->
            val current = set.positionOf(id)!!
            val prev = afterId?.let { set.positionOf(it)!! }
            val next = if (prev == null) set.first(excluding = id) else set.after(prev, excluding = id)
            if (prev == null && next == null) return PlaylistResult.Unchanged // alone
            val inPlace = (prev == null || current > prev) && (next == null || current < next)
            if (inPlace) return PlaylistResult.Unchanged
            val target = PlaylistPositions.between(prev, next)
            if (target != null) {
                set.set(id, target)
                return PlaylistResult.Done(1)
            }
            if (attempt == 0) compact(set)
        }
        error("No room to move after a compaction")
    }

    /**
     * Rewrites every position of [set] as 0, STEP, 2·STEP... in its current order, in two phases so the
     * unique index never sees two rows on one position: first to temporary positions below every valid
     * one, then to the final ones. A position out of bounds means corrupt data: the transaction fails.
     */
    private fun compact(set: Ordered) {
        val rows = set.all()
        check(rows.all { PlaylistPositions.inBounds(it.position) }) { "A position is out of bounds" }
        // One compiled statement for every row: calling the DAO once per row cost about 0.2 ms each
        // (10,000 entries: about 4 s on the emulators).
        db.compileStatement(set.setPositionSql).use { update ->
            fun write(id: String, position: Long) {
                update.bindLong(1, position)
                update.bindString(2, id)
                update.executeUpdateDelete()
            }
            rows.forEachIndexed { i, row -> write(row.id, PlaylistPositions.temporary(i)) }
            PlaylistPositions.compacted(rows.size).forEachIndexed { i, position -> write(rows[i].id, position) }
        }
    }

    private companion object {
        const val TAG = "PlaylistStore"
        /** Below SQLite's oldest limit of 999 arguments per statement (API 23), as in MusicLibrary. */
        const val MAX_QUERY_ARGS = 500
    }
}

/**
 * One entry of a playlist being imported ([PlaylistStore.createImported]): a song found in the library,
 * with the name of the file the source named ([sourceFileName], extension included). Songs the library
 * does not have are never entries: they are only reported.
 */
data class PlaylistImportEntry(val track: Track, val sourceFileName: String) {
    fun toRow(playlistId: String, position: Long, addedAt: Long): PlaylistEntryEntity =
        entryOf(playlistId, track, position, addedAt).copy(sourceFileName = sourceFileName)
}

/** A new appearance of [track] at [position], with what the track is now as its snapshot. */
internal fun entryOf(playlistId: String, track: Track, position: Long, addedAt: Long) = PlaylistEntryEntity(
    entryId = UUID.randomUUID().toString(),
    playlistId = playlistId,
    position = position,
    trackId = track.id,
    titleSnapshot = track.title,
    artistSnapshot = track.performer,
    albumSnapshot = track.album,
    albumOwnerSnapshot = track.albumOwner,
    addedAt = addedAt,
)
