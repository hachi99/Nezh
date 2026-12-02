package com.hachicorp.nezh.playback

import androidx.media3.common.Player
import com.hachicorp.nezh.library.db.PlaybackQueueEntryEntity
import com.hachicorp.nezh.library.db.PlaybackSessionEntity

// The playback session as it is saved and restored (see PlaybackSessionStore and PlaybackService).
// Everything here is plain data and pure functions; the player is read and changed elsewhere, on
// the player thread.

/** One queue entry as saved: its own identity, its track, and the file it plays. */
data class SavedEntry(val entryId: String, val trackId: String, val documentUri: String)

/**
 * The playback session as saved. [entries] in queue order; an empty list is a queue the user
 * emptied (a valid session), not a missing one.
 */
data class SavedSession(
    val entries: List<SavedEntry>,
    val currentEntryId: String?,
    val positionMs: Long,
    /** Diagnostics only: a restored session is always paused. */
    val wasPlaying: Boolean,
    val shuffleEnabled: Boolean,
    /** Queue indices in the order shuffle plays them (NezhShuffleOrder); null when shuffle is off. */
    val shuffleOrder: List<Int>?,
    val repeatMode: Int,
    /** Entry ids of the "play next" block, in its order. */
    val playNextBlock: List<String>,
)

/** What a [SavedSession] puts back in the player, checked and made consistent. */
data class RestorePlan(
    val entries: List<SavedEntry>,
    /** Index of the current entry in [entries]; -1 when there are none. */
    val currentIndex: Int,
    val positionMs: Long,
    val shuffleEnabled: Boolean,
    /** The exact saved order, when it is a valid order of [entries]; null: the player makes its own. */
    val shuffleOrder: List<Int>?,
    val repeatMode: Int,
    val playNextBlock: List<String>,
)

/**
 * The plan to restore [saved]. Every saved entry is restored, in its place and with its own id:
 * none is dropped because its track is not available right now (see PlaybackSessionStore).
 * - A shuffle order that is not an order of exactly these entries is not used (the player then
 *   makes a new one starting at the current entry).
 * - If the current entry is unknown, the first entry in the order that plays becomes current, from
 *   its start.
 * - The "play next" block keeps only entries that are in the queue, in its order.
 */
internal fun restorePlan(saved: SavedSession): RestorePlan {
    val entries = saved.entries
    val order = saved.shuffleOrder?.takeIf { saved.shuffleEnabled && it.isOrderOf(entries.size) }
    val saidCurrent = entries.indexOfFirst { it.entryId == saved.currentEntryId }
    val current = when {
        entries.isEmpty() -> -1
        saidCurrent >= 0 -> saidCurrent
        order != null -> order.first()
        else -> 0
    }
    val ids = entries.mapTo(HashSet()) { it.entryId }
    return RestorePlan(
        entries = entries,
        currentIndex = current,
        positionMs = if (saidCurrent >= 0) saved.positionMs.coerceAtLeast(0) else 0,
        shuffleEnabled = saved.shuffleEnabled,
        shuffleOrder = order,
        repeatMode = saved.repeatMode.takeIf { it in REPEAT_MODES } ?: Player.REPEAT_MODE_OFF,
        playNextBlock = saved.playNextBlock.filter { it in ids }.distinct(),
    )
}

private val REPEAT_MODES = setOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL)

/** True if this is every index of a list of [size] items exactly once. */
internal fun List<Int>.isOrderOf(size: Int): Boolean =
    this.size == size && all { it in 0 until size } && toSet().size == size

/**
 * The position to save: a finished entry ([ended], or at its end) is saved at its start, so the
 * restored session plays it again from the beginning instead of sitting at its end.
 */
internal fun savedPosition(positionMs: Long, durationMs: Long, ended: Boolean): Long = when {
    ended -> 0
    durationMs > 0 && positionMs >= durationMs -> 0
    else -> positionMs.coerceAtLeast(0)
}

// --- Writes -------------------------------------------------------------------------------------

/** A change to save: the whole session, or only where playback is in it. */
sealed interface SessionWrite {
    data class Full(val session: SavedSession) : SessionWrite
    data class Position(val currentEntryId: String?, val positionMs: Long, val wasPlaying: Boolean) : SessionWrite
}

/**
 * This write (still waiting) followed by [next], as one write: the latest state wins. A position
 * after a whole session updates that session, so a pending queue change is never lost.
 */
internal fun SessionWrite?.then(next: SessionWrite): SessionWrite = when {
    next is SessionWrite.Full -> next
    this is SessionWrite.Full && next is SessionWrite.Position ->
        SessionWrite.Full(session.copy(currentEntryId = next.currentEntryId, positionMs = next.positionMs, wasPlaying = next.wasPlaying))
    else -> next
}

// --- Stored form --------------------------------------------------------------------------------

internal const val SESSION_FORMAT_VERSION = 1
private const val BLOCK_SEPARATOR = "\n"

/** The rows that store this session. */
internal fun SavedSession.toRows(savedAt: Long): Pair<PlaybackSessionEntity, List<PlaybackQueueEntryEntity>> {
    val positions = shuffleOrder?.takeIf { it.isOrderOf(entries.size) }?.let { order -> IntArray(entries.size).also { p -> order.forEachIndexed { place, index -> p[index] = place } } }
    val session = PlaybackSessionEntity(
        formatVersion = SESSION_FORMAT_VERSION,
        savedAt = savedAt,
        currentEntryId = currentEntryId,
        positionMs = positionMs,
        wasPlaying = wasPlaying,
        shuffleEnabled = shuffleEnabled,
        repeatMode = repeatMode,
        playNextBlock = playNextBlock.joinToString(BLOCK_SEPARATOR),
    )
    val rows = entries.mapIndexed { i, e -> PlaybackQueueEntryEntity(i, e.entryId, e.trackId, e.documentUri, positions?.get(i)) }
    return session to rows
}

/** The session stored in [session] and its [entries] (in queue order). */
internal fun savedSessionOf(session: PlaybackSessionEntity, entries: List<PlaybackQueueEntryEntity>): SavedSession {
    val sorted = entries.sortedBy { it.queueIndex }
    // The order is rebuilt from each entry's place in it; any gap or missing place makes it unusable.
    val order = if (session.shuffleEnabled && sorted.all { it.shufflePosition != null }) {
        sorted.indices.sortedBy { sorted[it].shufflePosition }.takeIf { o -> o.map { sorted[it].shufflePosition } == sorted.indices.toList() }
    } else null
    return SavedSession(
        entries = sorted.map { SavedEntry(it.entryId, it.trackId, it.documentUri) },
        currentEntryId = session.currentEntryId,
        positionMs = session.positionMs,
        wasPlaying = session.wasPlaying,
        shuffleEnabled = session.shuffleEnabled,
        shuffleOrder = order,
        repeatMode = session.repeatMode,
        playNextBlock = session.playNextBlock.split(BLOCK_SEPARATOR).filter { it.isNotEmpty() },
    )
}

// --- Relocation before a folder is removed --------------------------------------------------------

/**
 * Moving the session's entries to other files of their tracks, asked for before a folder is
 * removed: it runs at most once, and the folder is removed only once it has finished. If it has not
 * started when the wait runs out, it is cancelled and never runs: nothing changes the session after
 * the folder's permission is released. Thread-safe.
 */
class SessionRelocation {
    private enum class State { WAITING, RUNNING, DONE, CANCELLED }

    private val lock = Any()
    private var state = State.WAITING
    private var succeeded = false
    private val finished = java.util.concurrent.CountDownLatch(1)

    /** It is about to run: false if it was cancelled meanwhile (then it must not run). */
    internal fun start(): Boolean = synchronized(lock) {
        if (state == State.WAITING) {
            state = State.RUNNING
            true
        } else false
    }

    /** It ran to the end ([ok]) or failed. */
    internal fun finish(ok: Boolean) {
        synchronized(lock) {
            state = State.DONE
            succeeded = ok
        }
        finished.countDown()
    }

    /**
     * Waits for it; true only if it ran to the end and succeeded. Not started within
     * [startTimeoutMs]: it is cancelled (it will never run) and the result is false. Started: it is
     * a transaction and one change on the player thread, waited for up to [runTimeoutMs] more.
     */
    fun await(startTimeoutMs: Long, runTimeoutMs: Long): Boolean {
        val unit = java.util.concurrent.TimeUnit.MILLISECONDS
        if (!finished.await(startTimeoutMs, unit)) {
            val cancelled = synchronized(lock) {
                if (state == State.WAITING) {
                    state = State.CANCELLED
                    true
                } else false
            }
            if (cancelled || !finished.await(runTimeoutMs, unit)) return false
        }
        return synchronized(lock) { succeeded }
    }
}
