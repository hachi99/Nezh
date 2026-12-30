package com.nezhlabs.nezh.playback.cast

import java.security.SecureRandom

/**
 * Identity of one remote load (stage6r-b1-design.md §3.3): this process's [run], the queue entry's
 * UUID and the load's sequence number. Never a track id, title or URI. Duplicated tracks are separate
 * entries, so their loads never share an id.
 *
 * [run] (D3, stage7-d1-d2-fix-design.md): `seq` restarts in every process, and a receiver can still
 * hold a load of a process that died; without the run, that old load's status was taken as the new
 * process's (measured). The run is a random technical token, made once per process and kept nowhere:
 * the queue, its entry ids and the tracks' identities are unchanged.
 */
internal data class RemoteContentId(val entryId: String, val seq: Long, val run: String = PROCESS_RUN) {
    init {
        require(entryId.isNotEmpty() && SEPARATOR !in entryId) { "entry id must be non-empty, without '$SEPARATOR'" }
        require(seq >= 0) { "seq must not be negative" }
        require(RUN.matches(run)) { "run must be $RUN_BITS bits of lowercase hex" }
    }

    /** The receiver's `contentId`: `nezh:<run>:<entryUuid>:<seq>`. */
    val value: String get() = "$PREFIX$SEPARATOR$run$SEPARATOR$entryId$SEPARATOR$seq"

    companion object {
        private const val PREFIX = "nezh"
        private const val SEPARATOR = ':'
        private const val RUN_BITS = 64
        private val RUN = Regex("[0-9a-f]{${RUN_BITS / 4}}")

        /** This process's run: 64 random bits, lowercase hex. */
        val PROCESS_RUN: String = "%016x".format(SecureRandom().nextLong())

        /**
         * Parses a receiver's `contentId`; null when the media is not one of this process's loads
         * ([run]): another app's media, the format before D3, or a load of an earlier process.
         */
        fun parse(contentId: String?, run: String = PROCESS_RUN): RemoteContentId? {
            val parts = contentId?.split(SEPARATOR) ?: return null
            if (parts.size != 4 || parts[0] != PREFIX || parts[1] != run || parts[2].isEmpty()) return null
            val seq = parts[3].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            return RemoteContentId(parts[2], seq, run)
        }
    }
}

/** Whether an event belongs to what the controller is doing now (§3.3). */
internal enum class EventMatch { CURRENT, OTHER_SESSION, OTHER_LOAD }

/**
 * A session event (suspended, resumed, ended) for [gen]. [activeGen] is null when there is no live
 * session; every event is stale then.
 */
internal fun matchSession(activeGen: Long?, gen: Long): EventMatch =
    if (activeGen != null && gen == activeGen) EventMatch.CURRENT else EventMatch.OTHER_SESSION

/**
 * A load event (load result, receiver status, delivery result) for [gen] and [seq]. A null [seq]
 * means the receiver plays media that is not Nezh's, which is never current.
 */
internal fun matchLoad(activeGen: Long?, currentSeq: Long?, gen: Long, seq: Long?): EventMatch = when {
    matchSession(activeGen, gen) != EventMatch.CURRENT -> EventMatch.OTHER_SESSION
    seq == null || seq != currentSeq -> EventMatch.OTHER_LOAD
    else -> EventMatch.CURRENT
}

/**
 * Whether a session start or resume with [gen] is adopted as the live session. The gateway increments
 * `gen` on each start and resume, so only a gen newer than every gen seen ([highestGen], -1 before
 * the first) is adopted: a late start overlapping a resume is dropped.
 */
internal fun adoptsSession(highestGen: Long, gen: Long): Boolean = gen > highestGen
