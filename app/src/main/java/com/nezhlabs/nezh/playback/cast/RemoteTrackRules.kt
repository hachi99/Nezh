package com.nezhlabs.nezh.playback.cast

import androidx.media3.common.C
import androidx.media3.common.Player

/** What follows the end of a remote track (stage6r-b1-design.md §5.5). */
internal sealed interface Advance {
    /** The sleep timer's "end of song": stay on the finished entry, paused. */
    data object StopHere : Advance

    /** No next entry: logical ENDED, the model stays on the last entry. */
    data object QueueEnded : Advance

    /** Load the model's entry at [index]. */
    data class LoadIndex(val index: Int) : Advance
}

/**
 * Called when the receiver reports the current load FINISHED. [nextIndex] is the model's
 * `nextMediaItemIndex`, which follows REPEAT_ALL and `NezhShuffleOrder` but ignores REPEAT_ONE
 * (S1 finding R5), so REPEAT_ONE reloads [currentIndex] explicitly.
 */
internal fun afterRemoteTrackEnded(sleepEndOfSong: Boolean, repeatMode: Int, currentIndex: Int, nextIndex: Int): Advance = when {
    sleepEndOfSong -> Advance.StopHere
    repeatMode == Player.REPEAT_MODE_ONE -> Advance.LoadIndex(currentIndex)
    nextIndex == C.INDEX_UNSET -> Advance.QueueEnded
    else -> Advance.LoadIndex(nextIndex)
}

/** What an IDLE status for the current load means (§5.5, §8). */
internal enum class IdleMeaning {
    /** FINISHED: the track ended; advance. */
    TRACK_ENDED,

    /** INTERRUPTED: another sender took over; logical pause, no advance. */
    TAKEN_OVER,

    /** CANCELED: stopped from outside; logical idle, no advance. */
    STOPPED_OUTSIDE,

    /** ERROR: a failure, classified from the `MediaError` (§8). */
    FAILED,

    /** No reason given: nothing to do. */
    NONE,
}

internal fun idleMeaning(reason: IdleReason): IdleMeaning = when (reason) {
    IdleReason.FINISHED -> IdleMeaning.TRACK_ENDED
    IdleReason.INTERRUPTED -> IdleMeaning.TAKEN_OVER
    IdleReason.CANCELED -> IdleMeaning.STOPPED_OUTSIDE
    IdleReason.ERROR -> IdleMeaning.FAILED
    IdleReason.NONE -> IdleMeaning.NONE
}

/** The command that makes the receiver match the user's intent once a load succeeded. */
internal enum class LoadFollowUp { NONE, PLAY, PAUSE }

/**
 * Play or pause pressed while loading are recorded as logical intent (§3.5): once the load succeeds,
 * the receiver (which started as [autoplay] said) is brought to [playWhenReady].
 */
internal fun followUpAfterLoad(autoplay: Boolean, playWhenReady: Boolean): LoadFollowUp = when {
    autoplay == playWhenReady -> LoadFollowUp.NONE
    playWhenReady -> LoadFollowUp.PLAY
    else -> LoadFollowUp.PAUSE
}

/** Where "previous" goes. */
internal enum class PreviousTarget { PREVIOUS_ENTRY, START_OF_CURRENT }

/**
 * "Previous" in remote mode (§4.1), with Media3's `seekToPrevious` rule applied to the remote
 * estimate: the previous entry when there is one and the position is within
 * [maxSeekToPreviousMs], else the start of the current entry.
 */
internal fun previousTarget(positionMs: Long, maxSeekToPreviousMs: Long, hasPrevious: Boolean): PreviousTarget =
    if (hasPrevious && positionMs <= maxSeekToPreviousMs) PreviousTarget.PREVIOUS_ENTRY else PreviousTarget.START_OF_CURRENT

/** What the controller does when the model's current entry may have changed under it (§5.4, §3.5). */
internal data class EntryReaction(val cancelLoad: Boolean, val then: Then) {
    enum class Then {
        /** The remote entry is still current. */
        NOTHING,

        /** Load the new current entry. */
        LOAD,

        /** Keep the new current entry, paused; playing loads it. */
        HOLD,

        /** The queue is empty: casting ends as «Dejar de enviar» does (R2, stage7-d1-d2-fix-design.md). */
        STOP_MEDIA,
    }
}

/**
 * After a queue change: [remoteEntryId] is the entry of the current (or loading) remote media, null
 * when none; [currentEntryId] is the model's current entry, null when the queue is empty. A load in
 * flight ([loading]) for an entry that is no longer current is cancelled.
 */
internal fun reactToCurrentEntry(
    loading: Boolean,
    remoteEntryId: String?,
    currentEntryId: String?,
    playWhenReady: Boolean,
): EntryReaction = when {
    currentEntryId == remoteEntryId -> EntryReaction(cancelLoad = false, EntryReaction.Then.NOTHING)
    currentEntryId == null -> EntryReaction(cancelLoad = loading, EntryReaction.Then.STOP_MEDIA)
    playWhenReady -> EntryReaction(cancelLoad = loading, EntryReaction.Then.LOAD)
    else -> EntryReaction(cancelLoad = loading, EntryReaction.Then.HOLD)
}
