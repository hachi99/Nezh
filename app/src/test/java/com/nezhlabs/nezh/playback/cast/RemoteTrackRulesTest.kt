package com.nezhlabs.nezh.playback.cast

import androidx.media3.common.C
import androidx.media3.common.Player
import com.nezhlabs.nezh.playback.cast.EntryReaction.Then
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteTrackRulesTest {

    @Test
    fun theNextEntryFollowsTheModel() {
        // nextIndex is the model's nextMediaItemIndex: NezhShuffleOrder and REPEAT_ALL are already in it.
        assertEquals(Advance.LoadIndex(7), afterRemoteTrackEnded(false, Player.REPEAT_MODE_OFF, currentIndex = 2, nextIndex = 7))
        assertEquals(Advance.LoadIndex(0), afterRemoteTrackEnded(false, Player.REPEAT_MODE_ALL, currentIndex = 9, nextIndex = 0))
    }

    @Test
    fun repeatOneReloadsTheCurrentEntry() {
        // R5: nextMediaItemIndex with REPEAT_ONE behaves as with repeat off.
        assertEquals(Advance.LoadIndex(4), afterRemoteTrackEnded(false, Player.REPEAT_MODE_ONE, currentIndex = 4, nextIndex = 5))
        assertEquals(Advance.LoadIndex(9), afterRemoteTrackEnded(false, Player.REPEAT_MODE_ONE, currentIndex = 9, nextIndex = C.INDEX_UNSET))
    }

    @Test
    fun withoutANextEntryTheQueueEnds() {
        assertEquals(Advance.QueueEnded, afterRemoteTrackEnded(false, Player.REPEAT_MODE_OFF, currentIndex = 9, nextIndex = C.INDEX_UNSET))
    }

    @Test
    fun theSleepTimersEndOfSongStopsHereWhateverTheRepeatMode() {
        listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL).forEach { mode ->
            assertEquals(Advance.StopHere, afterRemoteTrackEnded(true, mode, currentIndex = 2, nextIndex = 3))
        }
    }

    @Test
    fun eachIdleReasonHasItsMeaning() {
        assertEquals(
            mapOf(
                IdleReason.FINISHED to IdleMeaning.TRACK_ENDED,
                IdleReason.INTERRUPTED to IdleMeaning.TAKEN_OVER,
                IdleReason.CANCELED to IdleMeaning.STOPPED_OUTSIDE,
                IdleReason.ERROR to IdleMeaning.FAILED,
                IdleReason.NONE to IdleMeaning.NONE,
            ),
            IdleReason.entries.associateWith { idleMeaning(it) },
        )
    }

    @Test
    fun aPauseOrPlayWhileLoadingIsAppliedOnceTheLoadSucceeds() {
        assertEquals(LoadFollowUp.PAUSE, followUpAfterLoad(autoplay = true, playWhenReady = false))
        assertEquals(LoadFollowUp.PLAY, followUpAfterLoad(autoplay = false, playWhenReady = true))
        assertEquals(LoadFollowUp.NONE, followUpAfterLoad(autoplay = true, playWhenReady = true))
        assertEquals(LoadFollowUp.NONE, followUpAfterLoad(autoplay = false, playWhenReady = false))
    }

    @Test
    fun previousGoesBackOnlyNearTheStart() {
        assertEquals(PreviousTarget.PREVIOUS_ENTRY, previousTarget(positionMs = 2_000, maxSeekToPreviousMs = 3_000, hasPrevious = true))
        assertEquals(PreviousTarget.PREVIOUS_ENTRY, previousTarget(positionMs = 3_000, maxSeekToPreviousMs = 3_000, hasPrevious = true))
        assertEquals(PreviousTarget.START_OF_CURRENT, previousTarget(positionMs = 3_001, maxSeekToPreviousMs = 3_000, hasPrevious = true))
        assertEquals(PreviousTarget.START_OF_CURRENT, previousTarget(positionMs = 0, maxSeekToPreviousMs = 3_000, hasPrevious = false))
    }

    @Test
    fun aChangeThatKeepsTheRemoteEntryDoesNothing() {
        assertEquals(EntryReaction(false, Then.NOTHING), reactToCurrentEntry(false, "a", "a", playWhenReady = true))
        assertEquals(EntryReaction(false, Then.NOTHING), reactToCurrentEntry(true, "a", "a", playWhenReady = true))
        assertEquals(EntryReaction(false, Then.NOTHING), reactToCurrentEntry(false, null, null, playWhenReady = true))
    }

    @Test
    fun aNewCurrentEntryIsLoadedWhenPlaybackIsWantedElseHeld() {
        assertEquals(EntryReaction(false, Then.LOAD), reactToCurrentEntry(false, "a", "b", playWhenReady = true))
        assertEquals(EntryReaction(false, Then.HOLD), reactToCurrentEntry(false, "a", "b", playWhenReady = false))
        assertEquals(EntryReaction(false, Then.LOAD), reactToCurrentEntry(false, null, "b", playWhenReady = true))
    }

    @Test
    fun removingTheLoadingEntryCancelsTheLoad() {
        assertEquals(EntryReaction(true, Then.LOAD), reactToCurrentEntry(true, "a", "b", playWhenReady = true))
        assertEquals(EntryReaction(true, Then.HOLD), reactToCurrentEntry(true, "a", "b", playWhenReady = false))
    }

    @Test
    fun anEmptiedQueueStopsTheRemoteMedia() {
        assertEquals(EntryReaction(false, Then.STOP_MEDIA), reactToCurrentEntry(false, "a", null, playWhenReady = true))
        assertEquals(EntryReaction(true, Then.STOP_MEDIA), reactToCurrentEntry(true, "a", null, playWhenReady = false))
    }
}
