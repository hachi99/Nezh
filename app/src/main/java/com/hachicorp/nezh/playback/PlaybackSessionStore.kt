package com.hachicorp.nezh.playback

import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.db.QueuedTrackInfo
import com.hachicorp.nezh.library.titleFromDisplayName
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Saves and reads the playback session (NezhDatabase, tables playback_session and
 * playback_queue_entries).
 *
 * One writer: every write and every read runs on [writer], one after another, so a later save can
 * never be overtaken by an earlier one, and a read sees every save asked for before it. Saves still
 * waiting are merged into one ([then]): only the latest state is written. Callers never wait.
 */
internal class PlaybackSessionStore(private val db: NezhDatabase, private val artworkDirectory: File) {

    private val dao = db.playbackSessionDao()
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "NezhSession").apply { isDaemon = true } }
    private val lock = Any()
    private var waiting: SessionWrite? = null

    /** Saves [write] in the background, merged with any save still waiting. */
    fun save(write: SessionWrite) {
        val schedule = synchronized(lock) {
            val idle = waiting == null
            waiting = waiting.then(write)
            idle
        }
        if (schedule) writer.execute(::writeWaiting)
    }

    private fun writeWaiting() {
        val write = synchronized(lock) { waiting.also { waiting = null } } ?: return
        try {
            when (write) {
                is SessionWrite.Full -> {
                    val (session, entries) = write.session.toRows(savedAt = System.currentTimeMillis())
                    // One transaction: the stored session is the old one or the new one, never a mix.
                    db.runInTransaction {
                        dao.deleteEntries()
                        dao.upsertSession(session)
                        dao.insertEntries(entries)
                    }
                }
                is SessionWrite.Position ->
                    dao.updatePosition(write.currentEntryId, write.positionMs, write.wasPlaying, System.currentTimeMillis())
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not save the playback session", e)
        }
    }

    /**
     * The playback service's live queue, while there is one. A relocation of the saved session
     * reaches it too, so the session in memory and the saved one never disagree.
     */
    fun interface LiveSession {
        /**
         * Moves the live queue's entries of [folder] whose track is in [locations] to those files,
         * saves, and then calls [applied] (from any thread). Called on the writer thread.
         */
        fun relocate(folder: FolderKey, locations: Map<String, String>, applied: () -> Unit)
    }

    /** Only read and written on the writer thread, in order with the reads and writes of the session. */
    private var live: LiveSession? = null

    /** [session] holds the live queue from now on (PlaybackService.onCreate, before it reads the session). */
    fun attach(session: LiveSession) {
        writer.execute { live = session }
    }

    /** There is no live queue any more (PlaybackService.onDestroy). */
    fun detach() {
        writer.execute { live = null }
    }

    /**
     * Before [folder] is removed: the saved entries of [folder] whose track is in [locations] (track
     * id → its file through another folder) move to those files, in one transaction, and so do those
     * of the live queue, if the service has one. Its own save after that is written before the
     * relocation finishes. Runs on the writer thread, in order with every save and read: a service
     * starting meanwhile either reads the moved entries, or gets them moved once it has restored
     * them (both go through its thread in order).
     */
    fun relocate(folder: FolderKey, locations: Map<String, String>): SessionRelocation {
        val relocation = SessionRelocation()
        writer.execute {
            if (!relocation.start()) return@execute
            try {
                db.runInTransaction {
                    dao.entries().forEach { entry ->
                        val uri = locations[entry.trackId] ?: return@forEach
                        if (FolderKey.of(entry.documentUri.toUri()) == folder) dao.updateDocumentUri(entry.entryId, uri)
                    }
                }
            } catch (e: RuntimeException) {
                Log.e(TAG, "Could not move the saved session to other folders", e)
                relocation.finish(false)
                return@execute
            }
            val session = live
            if (session == null) {
                relocation.finish(true)
            } else {
                // The service's save after moving its queue is queued here before this: it is written first.
                session.relocate(folder, locations) { writer.execute { relocation.finish(true) } }
            }
        }
        return relocation
    }

    /** A saved session ready for the player: what to restore and the queue items, in queue order. */
    class Restored(val plan: RestorePlan, val items: List<MediaItem>)

    /**
     * Reads the saved session after every save asked for before, and gives it to [onRead] on the
     * writer thread: null if no session was ever saved (or it could not be read).
     */
    fun load(onRead: (Restored?) -> Unit) {
        writer.execute { onRead(read()) }
    }

    private fun read(): Restored? = try {
        dao.session()?.let { session ->
            val plan = restorePlan(savedSessionOf(session, dao.entries()))
            // What the index knows about each track (title tag, file name, cover). A track it no
            // longer knows keeps its entry: it is rebuilt from its saved file alone.
            val known = plan.entries.map { it.trackId }.distinct().chunked(MAX_QUERY_ARGS).flatMap(dao::trackInfo).associateBy { it.trackId }
            Restored(plan, plan.entries.map { it.toQueueItem(known[it.trackId]) })
        }
    } catch (e: RuntimeException) {
        Log.e(TAG, "Could not read the saved playback session", e)
        null
    }

    /** The queue item of this entry, with its own entry id; [info] null: the index does not know its track. */
    private fun SavedEntry.toQueueItem(info: QueuedTrackInfo?): MediaItem {
        val uri = documentUri.toUri()
        val artwork = info?.artworkFile?.let { Uri.fromFile(File(artworkDirectory, it)).toString() }
        val fileTitle = titleFromDisplayName(info?.displayName ?: fileNameOf(uri))
        return checkNotNull(queueItem(trackId, uri, info?.title, fileTitle, artwork).preparedForQueue(entryId))
    }

    /** The file name in a document URI ("…/document/primary%3AMusic%2Fsong.mp3" → "song.mp3"). */
    private fun fileNameOf(uri: Uri): String {
        val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        return documentId.substringAfterLast('/').substringAfterLast(':')
    }

    /** Waits until every save asked for so far is written. For tests. */
    @VisibleForTesting
    fun awaitWrites() {
        writer.submit {}.get(WAIT_S, TimeUnit.SECONDS)
    }

    /** Deletes the saved session, after every save asked for before: none was ever saved. For tests. */
    @VisibleForTesting
    fun clear() {
        writer.submit {
            db.runInTransaction {
                dao.deleteEntries()
                dao.deleteSession()
            }
        }.get(WAIT_S, TimeUnit.SECONDS)
    }

    /**
     * Holds the writer (and so every save and read queued after this) until the returned latch is
     * counted down. For tests that need the saved session to be read only after something else.
     */
    @VisibleForTesting
    fun holdForTest(): CountDownLatch {
        val release = CountDownLatch(1)
        writer.execute { release.await(WAIT_S * 3, TimeUnit.SECONDS) }
        return release
    }

    private companion object {
        const val TAG = "PlaybackSessionStore"
        /** Below SQLite's oldest limit of 999 arguments per statement (API 23). */
        const val MAX_QUERY_ARGS = 500
        const val WAIT_S = 10L
    }
}
