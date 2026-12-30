package com.nezhlabs.nezh.playback.cast

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.castspike.SpikeSupport
import com.nezhlabs.nezh.playback.PlaybackService
import com.nezhlabs.nezh.playback.SleepTimerChoice
import com.nezhlabs.nezh.playback.displayTitle
import com.nezhlabs.nezh.playback.preparedForQueue
import com.nezhlabs.nezh.playback.queueItem
import com.nezhlabs.nezh.library.resolveTitle
import com.nezhlabs.nezh.playback.requestInsert
import com.nezhlabs.nezh.playback.requestRemove
import com.nezhlabs.nezh.playback.requestShuffle
import com.nezhlabs.nezh.playback.sleepTimerOf
import com.nezhlabs.nezh.playback.toBundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Remote mode end to end on the real PlaybackService with [FakeCastLink], [FakeDelivery] and a
 * [FakeClock] (stage6r-b1-design.md S5, §9). The receiver's events are injected; the commands the
 * controller sends, the session's state and the local player are checked.
 */
@RunWith(AndroidJUnit4::class)
internal class CastRemoteModeTest : RemoteModeHarness() {
    private val clock = FakeClock()
    private val link by lazy { FakeCastLink(hub, clock) }
    private val delivery = FakeDelivery()

    /** D4's window for this test: long unless a D4 test sets it. */
    private var stallWindowMs = 60_000L

    /** The reconnection window for this test: short unless a test needs time while suspended. */
    private var reconnectWindowMs = 1_500L

    private fun connect() {
        val config = CastSessionConfig(link, delivery, reconnectWindowMs = reconnectWindowMs, stopConfirmationWindowMs = 800, seekSettleMs = 300, clock = clock::now, stallWindowMs = stallWindowMs)
        assertTrue(hub.connect(config))
        awaitState(CastModeState.CONNECTING)
        link.startSession()
    }

    /** Remote and playing load [index]'s entry at [positionMs]; returns its Load. */
    private fun castPlaying(positionMs: Long = 6_000): Load {
        if (onMain { c.mediaItemCount } == 0) playLocally()
        connect()
        val load = link.await<Load>()
        link.loaded(load)
        link.status(load.seq, ReceiverState.PLAYING, positionMs)
        awaitState(CastModeState.REMOTE_PLAYING)
        return load
    }

    /** Inserts and waits until the controller's timeline shows [count] entries. */
    private fun insertAndAwait(name: String, playNext: Boolean, count: Int) {
        onMain { c.requestInsert(entry(name), playNext) }.get(5, TimeUnit.SECONDS)
        await("$count entries") { onMain { c.mediaItemCount } == count }
    }

    private fun Load.entryId(): String = checkNotNull(RemoteContentId.parse(contentId)).entryId

    private fun near(expected: Long, actual: Long, tolerance: Long = 400) =
        assertTrue("expected about $expected ms, was $actual", abs(expected - actual) <= tolerance)

    // --- Entering and the first load --------------------------------------------------------------

    @Test
    fun enteringStopsLocalFirstThenLoadsTheCurrentEntryWhereItWas() {
        playLocally(positionMs = 5_000)
        connect()
        val load = link.await<Load>()
        val local = local()
        assertFalse("local intent", local.playWhenReady)
        assertEquals("local player idle (queue model)", Player.STATE_IDLE, local.state)
        assertEquals(entryAt(0), load.entryId())
        assertTrue("autoplay: it was playing", load.autoplay)
        assertTrue("start where local was: ${load.startMs}", load.startMs in 5_000..8_000)
        await("no audio focus kept locally: ${SpikeSupport.audioFocusEntries()}") { SpikeSupport.audioFocusEntries().isEmpty() }
        link.loaded(load)
        link.status(load.seq, ReceiverState.PLAYING, load.startMs)
        awaitState(CastModeState.REMOTE_PLAYING)
        await("the session shows the remote player playing") {
            onMain { c.isPlaying && c.deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE }
        }
    }

    @Test
    fun aFailedConnectionLeavesLocalPlaybackUntouched() {
        playLocally(positionMs = 3_000)
        val config = CastSessionConfig(link, delivery, 1_500, 800, 300, clock::now)
        assertTrue(hub.connect(config))
        awaitState(CastModeState.CONNECTING)
        link.failStart()
        awaitState(CastModeState.LOCAL)
        assertTrue("still playing locally", onMain { c.isPlaying })
        assertTrue(link.commands.isEmpty())
    }

    // --- Transport --------------------------------------------------------------------------------

    @Test
    fun playPauseAndSeekGoToTheReceiver() {
        val load = castPlaying()
        onMain { c.pause() }
        link.await<Pause>()
        awaitState(CastModeState.REMOTE_PAUSED)
        assertFalse(onMain { c.isPlaying })
        // A PLAYING status from before the pause does not undo it.
        link.status(load.seq, ReceiverState.PLAYING, 6_100)
        assertEquals(CastModeState.REMOTE_PAUSED, onPlayer { it.state })
        link.status(load.seq, ReceiverState.PAUSED, 6_200)
        onMain { c.play() }
        link.await<Play>()
        awaitState(CastModeState.REMOTE_PLAYING)
        // Rapid seeks: one in flight, the latest target follows after the next status.
        onMain {
            c.seekTo(9_000)
            c.seekTo(10_000)
            c.seekTo(11_000)
        }
        link.await<Seek> { it.positionMs == 9_000L }
        assertEquals(1, link.sent<Seek>().size)
        link.status(load.seq, ReceiverState.PLAYING, 9_000)
        link.await<Seek> { it.positionMs == 11_000L }
        assertEquals(listOf(9_000L, 11_000L), link.sent<Seek>().map { it.positionMs })
        assertTrue(local().state == Player.STATE_IDLE)
    }

    @Test
    fun aPauseFromTheReceiverIsShown() {
        val load = castPlaying()
        link.status(load.seq, ReceiverState.PAUSED, 7_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        await("controller paused") { onMain { !c.playWhenReady && !c.isPlaying } }
    }

    @Test
    fun thePositionFollowsTheReceiverClockWithinTheDuration() {
        val load = castPlaying(positionMs = 6_000)
        clock.advance(4_000)
        assertEquals(10_000L, onPlayer { it.positionMs })
        clock.advance(60_000)
        // Never past the receiver's duration (R3).
        assertEquals(20_000L, onPlayer { it.positionMs })
        link.status(load.seq, ReceiverState.PAUSED, 12_000)
        clock.advance(5_000)
        assertEquals(12_000L, onPlayer { it.positionMs })
    }

    // --- Queue: advance, shuffle, repeat, play next --------------------------------------------

    @Test
    fun theEndOfATrackLoadsTheNextOneInShuffleOrder() {
        playLocally(count = 4)
        onMain { c.requestShuffle(true) }.get(5, TimeUnit.SECONDS)
        val load = castPlaying()
        val expected = onMain { c.currentTimeline.getNextWindowIndex(c.currentMediaItemIndex, Player.REPEAT_MODE_OFF, true) }
        link.status(load.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        val next = link.await<Load> { it.seq > load.seq }
        assertEquals(entryAt(expected), next.entryId())
        assertEquals(0L, next.startMs)
        assertEquals(entryAt(expected), currentEntry())
    }

    @Test
    fun repeatOneLoadsTheSameEntryAgain() {
        playLocally()
        onMain { c.repeatMode = Player.REPEAT_MODE_ONE }
        val load = castPlaying()
        link.status(load.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        val again = link.await<Load> { it.seq > load.seq }
        assertEquals(load.entryId(), again.entryId())
    }

    @Test
    fun repeatAllWrapsAndRepeatOffEndsTheQueue() {
        playLocally(count = 2, index = 1)
        onMain { c.repeatMode = Player.REPEAT_MODE_ALL }
        val last = castPlaying()
        link.status(last.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        val first = link.await<Load> { it.seq > last.seq }
        assertEquals(entryAt(0), first.entryId())
        link.loaded(first)
        link.status(first.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        onMain { c.repeatMode = Player.REPEAT_MODE_OFF; c.seekTo(1, 0) }
        val again = link.await<Load> { it.seq > first.seq }
        link.loaded(again)
        link.status(again.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        link.status(again.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        awaitState(CastModeState.REMOTE_ENDED)
        assertEquals(Player.STATE_ENDED, onMain { c.playbackState })
        // Adding to a finished queue plays the new entry (the logical end, through Transport).
        insertAndAwait(names[2], playNext = false, count = 3)
        val added = link.await<Load> { it.seq > again.seq }
        assertEquals(entryAt(2), added.entryId())
        assertTrue(added.autoplay)
    }

    @Test
    fun playNextEntriesPlayInTheirOrderAndTheBlockFollowsTheRemoteAdvance() {
        val first = castPlaying()
        insertAndAwait(names[3], playNext = true, count = 4)
        val x = entryAt(1)
        insertAndAwait(names[2], playNext = true, count = 5)
        val y = entryAt(2)
        link.status(first.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        val loadX = link.await<Load> { it.seq > first.seq }
        assertEquals(x, loadX.entryId())
        link.loaded(loadX)
        link.status(loadX.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        // X left the block when the remote advance made it current; a new "play next" goes after Y,
        // the block's last upcoming member: queue A, X, Y, Z, B, C.
        insertAndAwait(names[0], playNext = true, count = 6)
        assertEquals(listOf(first.entryId(), x, y), (0..2).map(::entryAt))
        val z = entryAt(3)
        assertFalse(z in setOf(first.entryId(), x, y))
        link.status(loadX.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        val loadY = link.await<Load> { it.seq > loadX.seq }
        assertEquals(y, loadY.entryId())
        link.loaded(loadY)
        link.status(loadY.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        link.status(loadY.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        val loadZ = link.await<Load> { it.seq > loadY.seq }
        assertEquals(z, loadZ.entryId())
    }

    @Test
    fun emptyingTheQueueEndsCastingAndComesBackPaused() {
        // R2, owner decision (2026-12-19): an empty remote queue ends the session, as «Dejar de enviar».
        val load = castPlaying()
        onMain { c.clearMediaItems() }
        link.await<StopMedia> { it.seq == load.seq }
        awaitState(CastModeState.STOPPING_REMOTE)
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.CANCELED)
        link.await<EndSession>()
        awaitState(CastModeState.LOCAL)
        assertFalse("no local audio, although the receiver was playing", local().playWhenReady)
        assertTrue(delivery.stopped)
    }

    // --- Stale events -----------------------------------------------------------------------------

    @Test
    fun staleEventsAreDropped() {
        val first = castPlaying()
        onMain { c.seekTo(1, 0) }
        val second = link.await<Load> { it.seq > first.seq }
        awaitState(CastModeState.REMOTE_LOADING)
        // The old load's status and result, and another session's, change nothing.
        link.status(first.seq, ReceiverState.PLAYING, 3_000)
        link.loaded(first)
        link.status(second.seq, ReceiverState.PLAYING, 0, gen = link.gen - 1)
        link.deliver(SessionStarted(link.gen - 1))
        assertEquals(CastModeState.REMOTE_LOADING, onPlayer { it.state })
        assertEquals(entryAt(1), currentEntry())
        link.loaded(second)
        awaitState(CastModeState.REMOTE_PLAYING)
        // A status for media that is not Nezh's (no seq) is not this load.
        link.status(null, ReceiverState.IDLE, 0, IdleReason.FINISHED)
        assertEquals(CastModeState.REMOTE_PLAYING, onPlayer { it.state })
        assertEquals(2, link.sent<Load>().size)
    }

    @Test
    fun aDeliveryResultAfterItsLoadWasReplacedIsDropped() {
        playLocally()
        delivery.hold = true
        connect()
        await("first prepared") { delivery.prepared.size == 1 }
        onMain { c.seekTo(1, 0) }
        await("second prepared") { delivery.prepared.size == 2 }
        delivery.hold = false
        delivery.releaseHeld()
        val load = link.await<Load>()
        assertEquals(entryAt(1), load.entryId())
        assertEquals(1, link.sent<Load>().size)
    }

    // --- Errors -----------------------------------------------------------------------------------

    @Test
    fun aFormatTheReceiverCannotPlaySkipsToTheNextEntry() {
        val first = castPlaying()
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED)
        val next = link.await<Load> { it.seq > first.seq }
        assertEquals(entryAt(1), next.entryId())
    }

    @Test
    fun aFailureWhilePausedStopsAndIsReported() {
        val load = castPlaying()
        onMain { c.pause() }
        link.status(load.seq, ReceiverState.PAUSED, 6_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.mediaFailed(load.seq, CastMediaErrors.MEDIA_DECODE)
        awaitState(CastModeState.REMOTE_STOPPED)
        await("the error reaches the controller") { onMain { c.playerError != null } }
        assertEquals(1, link.sent<Load>().size)
    }

    // --- D5: a receiver that gives up without a MediaError (stage7-incident-investigation.md §1) ---

    @Test
    fun anUndocumentedFormatTheReceiverGivesUpOnWhilePlayingIsSkipped() {
        delivery.support = ReceiverSupport.NOT_DOCUMENTED
        val first = castPlaying()
        // Measured on `cine` (ALAC): the load is accepted, then IDLE/ERROR with no MediaError.
        link.status(first.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        val next = link.await<Load> { it.seq > first.seq }
        assertEquals(entryAt(1), next.entryId())
        // The next load works.
        link.loaded(next)
        link.status(next.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertTrue(link.sent<EndSession>().isEmpty())
    }

    @Test
    fun anUndocumentedFormatTheReceiverGivesUpOnWhilePausedStopsAndIsReported() {
        delivery.support = ReceiverSupport.NOT_DOCUMENTED
        val load = castPlaying()
        onMain { c.pause() }
        link.status(load.seq, ReceiverState.PAUSED, 6_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        awaitState(CastModeState.REMOTE_STOPPED)
        await("the error reaches the controller") { onMain { c.playerError != null } }
        assertEquals("no skip while paused", 1, link.sent<Load>().size)
        // The user moves on: a later load works.
        onMain {
            c.seekTo(1, 0)
            c.play()
        }
        val next = link.await<Load> { it.seq > load.seq }
        assertEquals(entryAt(1), next.entryId())
        link.loaded(next)
        link.status(next.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertTrue(link.sent<EndSession>().isEmpty())
    }

    @Test
    fun aLateMediaErrorAfterTheReceiverGaveUpIsTheSameFailure() {
        delivery.support = ReceiverSupport.NOT_DOCUMENTED
        val first = castPlaying()
        link.status(first.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        val next = link.await<Load> { it.seq > first.seq }
        // The same failure reported again: dropped, no second skip.
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE)
        link.loaded(next)
        link.status(next.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertEquals(2, link.sent<Load>().size)
        assertEquals(entryAt(1), currentEntry())
    }

    @Test
    fun aLateMediaErrorWhilePausedKeepsOneStop() {
        delivery.support = ReceiverSupport.NOT_DOCUMENTED
        val load = castPlaying()
        onMain { c.pause() }
        link.status(load.seq, ReceiverState.PAUSED, 6_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        awaitState(CastModeState.REMOTE_STOPPED)
        link.mediaFailed(load.seq, CastMediaErrors.MEDIA_DECODE)
        // A later status of the same load, to know the MediaError was handled before checking.
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        assertEquals(CastModeState.REMOTE_STOPPED, onPlayer { it.state })
        assertEquals(1, link.sent<Load>().size)
    }

    @Test
    fun aDocumentedFormatTheReceiverGivesUpOnStopsWithoutSkipping() {
        delivery.support = ReceiverSupport.DOCUMENTED
        val load = castPlaying()
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        awaitState(CastModeState.REMOTE_STOPPED)
        await("the error reaches the controller") { onMain { c.playerError != null } }
        assertEquals("nothing proves the file is at fault: no skip", 1, link.sent<Load>().size)
        // Not the session's first load failing: casting goes on.
        assertTrue(link.sent<EndSession>().isEmpty())
    }

    @Test
    fun aGivenUpLoadReportedBeforeItsResultIsStillAFailure() {
        delivery.support = ReceiverSupport.NOT_DOCUMENTED
        playLocally()
        connect()
        val first = link.await<Load>()
        link.status(first.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        link.loaded(first)
        val next = link.await<Load> { it.seq > first.seq }
        assertEquals(entryAt(1), next.entryId())
        assertTrue(link.sent<EndSession>().isEmpty())
    }

    @Test
    fun aGenericLoadFailureOfAnUndocumentedFirstLoadSkipsWithoutEndingCasting() {
        delivery.support = ReceiverSupport.NOT_DOCUMENTED
        playLocally()
        connect()
        val first = link.await<Load>()
        // LOAD_FAILED 2100 without a MediaError (the ALAC on both receivers, S7.1/S7.4).
        link.loaded(first, ok = false)
        val next = link.await<Load> { it.seq > first.seq }
        assertEquals(entryAt(1), next.entryId())
        link.loaded(next)
        link.status(next.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertTrue("not a transfer failure", link.sent<EndSession>().isEmpty())
    }

    // --- MediaError duplicates and order (S7 session 3: MediaError twice, then IDLE/ERROR) ----------

    @Test
    fun aMediaErrorThenIdleErrorWhilePlayingIsOneSkip() {
        // The order measured on `traidor`: MediaError, then IDLE/ERROR of the same load a few ms later.
        val first = castPlaying()
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE)
        link.status(first.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        val next = link.await<Load> { it.seq > first.seq }
        assertEquals(entryAt(1), next.entryId())
        link.loaded(next)
        link.status(next.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertEquals("one skip only", 2, link.sent<Load>().size)
        assertEquals(entryAt(1), currentEntry())
    }

    @Test
    fun aMediaErrorThenIdleErrorWhilePausedIsOneStop() {
        val load = castPlaying()
        onMain { c.pause() }
        link.status(load.seq, ReceiverState.PAUSED, 6_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.mediaFailed(load.seq, CastMediaErrors.MEDIA_DECODE)
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        awaitState(CastModeState.REMOTE_STOPPED)
        // Read on the player thread after both events: the second one changed nothing.
        assertEquals(CastModeState.REMOTE_STOPPED, onPlayer { it.state })
        assertEquals(1, link.sent<Load>().size)
        await("the error reaches the controller") { onMain { c.playerError != null } }
    }

    @Test
    fun aDuplicatedMediaErrorIsOneSkip() {
        val first = castPlaying()
        // The SDK delivered every MediaError twice, 2–15 ms apart.
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE)
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE)
        val next = link.await<Load> { it.seq > first.seq }
        link.loaded(next)
        link.status(next.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertEquals(2, link.sent<Load>().size)
        assertEquals(entryAt(1), currentEntry())
    }

    @Test
    fun aDuplicatedMediaErrorWhilePausedIsOneStop() {
        val load = castPlaying()
        onMain { c.pause() }
        link.status(load.seq, ReceiverState.PAUSED, 6_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.mediaFailed(load.seq, CastMediaErrors.MEDIA_DECODE)
        link.mediaFailed(load.seq, CastMediaErrors.MEDIA_DECODE)
        awaitState(CastModeState.REMOTE_STOPPED)
        assertEquals(CastModeState.REMOTE_STOPPED, onPlayer { it.state })
        assertEquals(1, link.sent<Load>().size)
    }

    @Test
    fun anOldErrorArrivingAfterTheNextLoadWasRequestedIsDropped() {
        val first = castPlaying()
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE)
        val next = link.await<Load> { it.seq > first.seq }
        // The next load is on its way (no result yet): a late copy of the old error is not its failure.
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE)
        link.status(first.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        assertEquals(CastModeState.REMOTE_LOADING, onPlayer { it.state })
        link.loaded(next)
        link.status(next.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertEquals(2, link.sent<Load>().size)
        assertEquals(entryAt(1), currentEntry())
    }

    @Test
    fun aRealErrorOfTheNextLoadStillCountsAfterAnOldDuplicateWasDropped() {
        val first = castPlaying()
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE)
        val second = link.await<Load> { it.seq > first.seq }
        link.loaded(second)
        link.status(second.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE) // the old duplicate: dropped
        link.mediaFailed(second.seq, CastMediaErrors.MEDIA_DECODE) // the new load's own error: counts
        val third = link.await<Load> { it.seq > second.seq }
        assertEquals(entryAt(2), third.entryId())
        assertEquals(3, link.sent<Load>().size)
    }

    @Test
    fun lateEventsOfAReplacedLoadChangeNothing() {
        val first = castPlaying()
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_DECODE)
        val second = link.await<Load> { it.seq > first.seq }
        link.loaded(second)
        link.status(second.seq, ReceiverState.PLAYING, 1_000)
        awaitState(CastModeState.REMOTE_PLAYING)
        // Everything the old load could still report: an end, an error, a result, a pause.
        link.status(first.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.FINISHED)
        link.status(first.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.ERROR)
        link.loaded(first, ok = false)
        link.status(first.seq, ReceiverState.PAUSED, 9_000)
        assertEquals(CastModeState.REMOTE_PLAYING, onPlayer { it.state })
        assertEquals(2, link.sent<Load>().size)
        assertEquals(entryAt(1), currentEntry())
    }

    // --- Sleep timer ------------------------------------------------------------------------------

    private fun setSleepTimer(choice: SleepTimerChoice?) {
        onMain { c.sendCustomCommand(PlaybackService.SET_SLEEP_TIMER_COMMAND, choice.toBundle()) }.get(5, TimeUnit.SECONDS)
    }

    private fun sleepTimer() =
        sleepTimerOf(onMain { c.sendCustomCommand(PlaybackService.GET_SLEEP_TIMER_COMMAND, Bundle.EMPTY) }.get(5, TimeUnit.SECONDS).extras)

    @Test
    fun endOfSongStopsAfterTheRemoteTrackAndClearsTheTimer() {
        val load = castPlaying()
        setSleepTimer(SleepTimerChoice.EndOfSong)
        link.status(load.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        awaitState(CastModeState.REMOTE_PAUSED)
        assertNull("timer cleared", sleepTimer())
        assertEquals(1, link.sent<Load>().size)
        assertFalse(onMain { c.playWhenReady })
        // Play goes on with the next entry, as locally after pausing at the end of an item.
        onMain { c.play() }
        val next = link.await<Load> { it.seq > load.seq }
        assertEquals(entryAt(1), next.entryId())
    }

    @Test
    fun aTimedSleepTimerPausesTheReceiver() {
        castPlaying()
        setSleepTimer(SleepTimerChoice.After(1_000))
        link.await<Pause>(timeoutMs = 5_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        assertNull(sleepTimer())
    }

    // --- Persistence ------------------------------------------------------------------------------

    @Test
    fun theSavedSessionFollowsTheReceiverNotTheIdleLocalPlayer() {
        val load = castPlaying(positionMs = 11_000)
        onMain { c.pause() }
        link.await<Pause>()
        val saved = checkNotNull(saved())
        assertEquals(load.entryId(), saved.plan.entries[saved.plan.currentIndex].entryId)
        near(11_000, saved.plan.positionMs)
        // The local player sits idle; its own position was never what was saved.
        link.status(load.seq, ReceiverState.PAUSED, 11_000)
        onMain { c.play() }
        link.status(load.seq, ReceiverState.PLAYING, 11_000)
        link.status(load.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        val next = link.await<Load> { it.seq > load.seq }
        await("saved entry follows the advance") {
            saved()?.let { it.plan.entries[it.plan.currentIndex].entryId } == next.entryId()
        }
    }

    // --- Returning to local (§6.3) ----------------------------------------------------------------

    @Test
    fun aConfirmedStopWithAPositionComesBackPausedThere() {
        // D2, owner decision A (2026-12-19): «Dejar de enviar» never starts local playback.
        val load = castPlaying()
        hub.stopCasting()
        link.await<StopMedia> { it.seq == load.seq }
        awaitState(CastModeState.STOPPING_REMOTE)
        link.status(load.seq, ReceiverState.PAUSED, 12_000)
        link.await<EndSession>()
        awaitState(CastModeState.LOCAL)
        val local = local()
        assertEquals(0, local.index)
        near(12_000, local.positionMs, 1_500)
        assertFalse("never plays after «Dejar de enviar», although it was playing", local.playWhenReady)
        assertTrue(delivery.stopped)
    }

    @Test
    fun aStopWhilePausedComesBackWhereTheReceiverPaused() {
        // Measured (stage7-results.md, A7b): PAUSED 6 862, then the confirming IDLE without a position.
        val load = castPlaying()
        link.status(load.seq, ReceiverState.PAUSED, 6_862)
        awaitState(CastModeState.REMOTE_PAUSED)
        clock.advance(10_000)
        hub.stopCasting()
        link.await<StopMedia> { it.seq == load.seq }
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.CANCELED)
        link.await<EndSession>()
        awaitState(CastModeState.LOCAL)
        val local = local()
        near(6_862, local.positionMs)
        assertFalse(local.playWhenReady)
    }

    @Test
    fun aStopNotConfirmedComesBackPausedAtTheEstimate() {
        castPlaying(positionMs = 6_000)
        clock.advance(3_000)
        hub.stopCasting()
        link.await<StopMedia>()
        // No status: the window elapses; that proves nothing.
        link.await<EndSession>(timeoutMs = 5_000)
        awaitState(CastModeState.LOCAL)
        val local = local()
        assertFalse(local.playWhenReady)
        near(9_000, local.positionMs)
    }

    @Test
    fun aConfirmedStopWithoutAPositionComesBackPausedAtTheEstimate() {
        // Measured (A7a): PLAYING, then the confirming IDLE without a position. Before D2 local came
        // back at the load's start; now at the PLAYING position extrapolated up to the confirmation.
        val load = castPlaying(positionMs = 6_000)
        clock.advance(3_000)
        hub.stopCasting()
        link.await<StopMedia>()
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.CANCELED)
        awaitState(CastModeState.LOCAL)
        val local = local()
        assertFalse(local.playWhenReady)
        near(9_000, local.positionMs)
    }

    @Test
    fun aSuspendedSessionThatResumesKeepsPlayingRemotely() {
        val load = castPlaying()
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        onMain { c.pause() }
        link.resume()
        link.status(load.seq, ReceiverState.PLAYING, 8_000, gen = link.gen)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertTrue("no transport while suspended", link.sent<Pause>().isEmpty())
        assertFalse(local().playWhenReady)
    }

    // --- D4: a receiver stuck in BUFFERING (policy A, owner decision 2026-12-21) -------------------
    // One window per load, armed by a BUFFERING of the current load while playing is wanted. When it
    // elapses the same entry is loaded once more from the frozen position; a stall of that reload
    // fails it (stop and report, never a skip). Timing: a short window where it must fire (awaited by
    // its command); where it must not, a longer one and a delayed barrier on the controller's own
    // looper, which runs after the window would have (delayed messages run in time order).

    /** Casting, playing, with the D4 window set to [windowMs]; the receiver then stalls in BUFFERING at [frozenMs]. */
    private fun stalled(windowMs: Long, frozenMs: Long = 4_200): Load {
        stallWindowMs = windowMs
        val load = castPlaying(positionMs = 4_000)
        link.status(load.seq, ReceiverState.BUFFERING, frozenMs)
        await("buffering shown") { onMain { c.playbackState } == Player.STATE_BUFFERING }
        return load
    }

    private fun loadsAfter(load: Load): List<Load> = link.sent<Load>().filter { it.seq > load.seq }

    @Test
    fun d4_aLoadStuckInBufferingIsLoadedAgainOnceFromItsFrozenPosition() {
        val load = stalled(windowMs = 300)
        // The position is not extrapolated while buffering (fake clock far ahead).
        clock.advance(60_000)
        near(4_200, onMain { c.currentPosition }, tolerance = 0)
        val retry = link.await<Load> { it.seq > load.seq }
        assertEquals("the same entry", load.entryId(), retry.entryId())
        assertEquals("from the frozen position", 4_200L, retry.startMs)
        assertTrue("playing is still wanted", retry.autoplay)
        assertEquals(listOf(retry), loadsAfter(load))
        assertTrue("no stop, no end", link.sent<StopMedia>().isEmpty() && link.sent<EndSession>().isEmpty())
    }

    @Test
    fun d4_playingAgainBeforeTheWindowCancelsIt() {
        stallWindowMs = 1_500
        val load = castPlaying(positionMs = 4_000)
        // Both queued in one go: the BUFFERING arms the window, the PLAYING right after clears it.
        onPlayer {
            link.status(load.seq, ReceiverState.BUFFERING, 4_200)
            link.status(load.seq, ReceiverState.PLAYING, 4_300)
        }
        afterControllerDelay(1_700)
        assertTrue("no reload", loadsAfter(load).isEmpty())
        assertEquals(CastModeState.REMOTE_PLAYING, onPlayer { it.state })
    }

    @Test
    fun d4_aPauseBeforeTheWindowCancelsIt() {
        val load = stalled(windowMs = 1_500)
        onMain { c.pause() }
        link.await<Pause>()
        afterControllerDelay(1_700)
        assertTrue("no reload", loadsAfter(load).isEmpty())
    }

    @Test
    fun d4_aStopBeforeTheWindowCancelsIt() {
        val load = stalled(windowMs = 1_500)
        onMain { c.stop() }
        link.await<StopMedia> { it.seq == load.seq }
        afterControllerDelay(1_700)
        assertTrue("no reload", loadsAfter(load).isEmpty())
    }

    @Test
    fun d4_anotherSongBeforeTheWindowIsNotReloadedByTheOldWindow() {
        val load = stalled(windowMs = 1_500)
        onMain { c.seekToNextMediaItem() }
        val next = link.await<Load> { it.seq > load.seq }
        assertEquals(entryAt(1), next.entryId())
        afterControllerDelay(1_700)
        assertEquals("only the user's load: the old window reloaded nothing", listOf(next), loadsAfter(load))
    }

    @Test
    fun d4_aSuspensionBeforeTheWindowCancelsIt() {
        val load = stalled(windowMs = 1_500)
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        afterControllerDelay(1_700)
        assertTrue("no reload", loadsAfter(load).isEmpty())
    }

    @Test
    fun d4_theSessionEndingBeforeTheWindowCancelsIt() {
        val load = stalled(windowMs = 1_500)
        link.end()
        awaitState(CastModeState.LOCAL)
        afterControllerDelay(1_700)
        assertTrue("no reload", loadsAfter(load).isEmpty())
        assertFalse("local paused", local().playWhenReady)
    }

    @Test
    fun d4_repeatedBufferingStatusesReloadOnce() {
        stallWindowMs = 300
        val load = castPlaying(positionMs = 4_000)
        onPlayer { repeat(3) { link.status(load.seq, ReceiverState.BUFFERING, 4_200) } }
        val retry = link.await<Load> { it.seq > load.seq }
        // More BUFFERING of the old load after the reload: a late status of another load, dropped.
        link.status(load.seq, ReceiverState.BUFFERING, 4_200)
        afterControllerDelay(900)
        assertEquals("one reload", listOf(retry), loadsAfter(load))
    }

    @Test
    fun d4_theReloadThatPlaysEndsTheRecoveryAndLateStatusesOfTheOldLoadChangeNothing() {
        val load = stalled(windowMs = 300)
        val retry = link.await<Load> { it.seq > load.seq }
        link.loaded(retry)
        link.status(retry.seq, ReceiverState.PLAYING, 4_200)
        // A late BUFFERING of the stalled load: it is not the current load, so it arms nothing.
        link.status(load.seq, ReceiverState.BUFFERING, 4_200)
        afterControllerDelay(900)
        assertEquals(CastModeState.REMOTE_PLAYING, onPlayer { it.state })
        assertNull(onMain { c.playerError })
        assertEquals("one reload", listOf(retry), loadsAfter(load))
    }

    @Test
    fun d4_aReloadThatStallsAgainFailsWithoutSkippingAndIsNotRetried() {
        val load = stalled(windowMs = 300)
        val retry = link.await<Load> { it.seq > load.seq }
        assertEquals(4_200L, retry.startMs)
        link.loaded(retry)
        link.status(retry.seq, ReceiverState.PLAYING, 4_200)
        // The reload stalls too; a late PLAYING of the old load does not clear the reload's window.
        onPlayer {
            link.status(retry.seq, ReceiverState.BUFFERING, 4_300)
            link.status(load.seq, ReceiverState.PLAYING, 4_250)
        }
        // Stop and report (the existing failure path: LOAD_FAILED, then REMOTE_STOPPED with the error kept).
        link.await<StopMedia> { it.seq == retry.seq }
        awaitState(CastModeState.REMOTE_STOPPED)
        assertTrue("reported: ${onMain { c.playerError?.message }}", onMain { c.playerError?.message }?.contains("CAST_RECEIVER_STALLED") == true)
        assertEquals("no skip: the same entry is current", load.entryId(), currentEntry())
        // No more retries, whatever else the receiver sends.
        link.status(retry.seq, ReceiverState.BUFFERING, 4_300)
        afterControllerDelay(900)
        assertEquals("one reload only", listOf(retry), loadsAfter(load))
        assertFalse("no local audio", local().playWhenReady)
    }

    // --- D8: a phone-side network loss (S7.3: the SDK ends the session at once, code 2155) ---------

    @Test
    fun d8_lateEventsOfASessionLostToTheNetworkChangeNothingOnceLocalIsBack() {
        val load = castPlaying(positionMs = 6_000)
        clock.advance(2_000)
        // The SDK ends the session (2155 on hardware); Nezh comes back local, paused, at the estimate.
        link.end()
        awaitState(CastModeState.LOCAL)
        near(8_000, local().positionMs)
        val sentBefore = link.commands.size
        // When the network returns, late events of that session arrive: all of them are dropped.
        link.status(load.seq, ReceiverState.PLAYING, 60_000)
        link.status(load.seq, ReceiverState.BUFFERING, 61_000)
        link.loaded(load)
        link.mediaFailed(load.seq, CastMediaErrors.MEDIA_NETWORK)
        link.deliver(SessionSuspended(link.gen, 1))
        link.deliver(SessionResumed(link.gen))
        afterControllerDelay(300)
        assertEquals(CastModeState.LOCAL, onPlayer { it.state })
        val local = local()
        assertFalse("never plays locally by itself", local.playWhenReady)
        near(8_000, local.positionMs)
        assertEquals("nothing sent to a session that is gone", sentBefore, link.commands.size)
        assertNull(onMain { c.playerError })
    }

    // --- D8 (P-D8-2): «the receiver may continue playing», told to Nezh's UI ---------------------

    private fun notices(): Int = sessionEvents.count { it == PlaybackService.ACTION_CAST_RECEIVER_MAY_PLAY_ON }

    @Test
    fun d8_aSessionThatEndsByItselfWhileTheReceiverPlaysIsToldOnce() {
        val load = castPlaying()
        sessionBarrier()
        assertEquals("casting alone tells nothing", 0, notices())
        link.end()
        awaitState(CastModeState.LOCAL)
        await("told") { notices() == 1 }
        // A repeated end and late events of the same session tell nothing more.
        link.end()
        link.status(load.seq, ReceiverState.PLAYING, 9_000)
        sessionBarrier()
        assertEquals("once", 1, notices())
        assertFalse("local stays paused", local().playWhenReady)
    }

    @Test
    fun d8_aVoluntaryStopIsNotTold() {
        val load = castPlaying()
        hub.stopCasting()
        link.await<StopMedia> { it.seq == load.seq }
        awaitState(CastModeState.STOPPING_REMOTE)
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.CANCELED)
        link.await<EndSession>()
        awaitState(CastModeState.LOCAL)
        // The SDK's own end after Nezh's EndSession.
        link.end()
        sessionBarrier()
        assertEquals(0, notices())
    }

    @Test
    fun d8_anEndWhileTheReceiverIsPausedIsNotTold() {
        val load = castPlaying()
        link.status(load.seq, ReceiverState.PAUSED, 7_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.end()
        awaitState(CastModeState.LOCAL)
        sessionBarrier()
        assertEquals(0, notices())
    }

    @Test
    fun d8_anEndAfterASuspensionIsNotTold() {
        // A suspension then an end (S7.3 N3: the receiver itself was lost): no evidence it plays on.
        castPlaying()
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        link.end()
        awaitState(CastModeState.LOCAL)
        sessionBarrier()
        assertEquals(0, notices())
    }

    // --- T2 (D8, P-D8-1): a real Wi-Fi loss inside the emulator -----------------------------------
    // Real: the interface loss (the emulator's own Wi-Fi turned off; the host is not touched), Nezh's
    // server on that interface's address, and the controller. The receiver is the fake link, and its
    // HTTP fetch a raw socket: the loopback ExoPlayer receiver cannot fetch a non-loopback address in
    // Debug (its network security config allows cleartext to 127.0.0.1 only), and a raw socket is not
    // subject to that. The fake link keeps the session through the loss: the case P-D8-1 is for.

    @Test
    fun d8_aRealWifiLossClosesTheServerAndTheNextLoadIsServedOnTheCurrentAddress() {
        val wlan = wlanAddress()
        org.junit.Assume.assumeTrue("no Wi-Fi interface with an IPv4 address on this emulator", wlan != null)
        val real = CastDelivery(context) { wlanAddress() }
        try {
            playLocally()
            val config = CastSessionConfig(link, real, reconnectWindowMs = 1_500, stopConfirmationWindowMs = 800, seekSettleMs = 300, clock = clock::now)
            assertTrue(hub.connect(config))
            awaitState(CastModeState.CONNECTING)
            link.startSession()
            val first = link.await<Load>(10_000)
            assertTrue("served on the Wi-Fi address: ${first.url}", first.url.startsWith("http://${wlan!!.hostAddress}:"))
            assertEquals("the receiver's fetch", 200, rawGet(first.url).first)
            link.loaded(first)
            link.status(first.seq, ReceiverState.PLAYING, 1_000)
            awaitState(CastModeState.REMOTE_PLAYING)
            val firstServer = deliveryServer(real)
            val lostAt = SystemClock.elapsedRealtime()
            setWifi(enabled = false)
            // Observed, not asserted: whether the system breaks the listening socket (P-D8-1's trigger).
            val acceptFailed = awaitQuietly(20_000) { !firstServer.isRunning }
            Log.i(TAG, "d8 wifi off: acceptFailed=$acceptFailed afterMs=${SystemClock.elapsedRealtime() - lostAt} state=${onPlayer { it.state }}")
            assertFalse("no local audio during the loss", local().playWhenReady)
            setWifi(enabled = true)
            await("Wi-Fi back", 30_000) { wlanAddress() != null }
            val current = checkNotNull(wlanAddress())
            // The user's next: a new load, served on the address Wi-Fi has now.
            onMain { c.seekToNextMediaItem() }
            val next = link.await<Load>(10_000) { it.seq > first.seq }
            assertTrue("on the current address ${current.hostAddress}: ${next.url}", next.url.startsWith("http://${current.hostAddress}:"))
            val (status, bytes) = rawGet(next.url)
            Log.i(TAG, "d8 wifi back: status=$status bytes=$bytes newServer=${deliveryServer(real) !== firstServer} sameAddress=${current == wlan}")
            assertEquals("the next load is served", 200, status)
            assertTrue("a whole body", bytes > 0)
            if (acceptFailed) assertTrue("a server that stopped accepting is replaced (P-D8-1)", deliveryServer(real) !== firstServer)
            link.loaded(next)
            link.status(next.seq, ReceiverState.PLAYING, 0)
            awaitState(CastModeState.REMOTE_PLAYING)
            assertFalse("no local audio", local().playWhenReady)
        } finally {
            setWifi(enabled = true)
        }
    }

    private companion object {
        const val TAG = "NezhCastT2"
    }

    /** The emulator's Wi-Fi IPv4 address (wlan0), or null: the address Nezh serves on. */
    private fun wlanAddress(): java.net.InetAddress? =
        java.net.NetworkInterface.getByName("wlan0")?.inetAddresses?.toList()?.firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }

    private fun setWifi(enabled: Boolean) {
        val command = if (android.os.Build.VERSION.SDK_INT >= 30) "cmd wifi set-wifi-enabled ${if (enabled) "enabled" else "disabled"}" else "svc wifi ${if (enabled) "enable" else "disable"}"
        instrumentation.uiAutomation.executeShellCommand(command).close()
    }

    private fun deliveryServer(delivery: CastDelivery): CastMediaServer {
        val field = CastDelivery::class.java.getDeclaredField("server").apply { isAccessible = true }
        return checkNotNull(field.get(delivery) as CastMediaServer?)
    }

    private fun awaitQuietly(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(50)
        }
        return condition()
    }

    /** A receiver's plain GET over a raw socket: the status code and the body bytes read. */
    private fun rawGet(url: String): Pair<Int, Long> {
        val uri = java.net.URI(url)
        java.net.Socket(uri.host, uri.port).use { socket ->
            socket.soTimeout = 10_000
            socket.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\nHost: receiver\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            val input = java.io.BufferedInputStream(socket.getInputStream())
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) break
                head.append(b.toChar())
            }
            val status = head.lineSequence().first().split(' ').getOrNull(1)?.toIntOrNull() ?: -1
            var total = 0L
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
            }
            return status to total
        }
    }

    // --- R2 while suspended: the queue changes while no transport is accepted ---------------------
    // While suspended the session's own player offers no queue commands (§4.2), but Nezh's custom
    // queue commands edit the model directly: pruning a removed folder (REMOVE_ENTRY, keepCurrent =
    // false) can empty the queue, or change its current entry, while the session is suspended.

    /** Removes every entry the way folder pruning does; waits until the queue is empty. */
    private fun pruneEverything() {
        val ids = (0 until onMain { c.mediaItemCount }).map { entryAt(it) }
        onMain { c.requestRemove(ids, keepCurrent = false) }.get(5, TimeUnit.SECONDS)
        await("empty queue") { onMain { c.mediaItemCount } == 0 }
    }

    @Test
    fun aQueueEmptiedWhileSuspendedEndsCastingOnceTheSessionResumes() {
        val load = castPlaying()
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        pruneEverything()
        assertTrue("nothing sent while suspended", link.sent<StopMedia>().isEmpty() && link.sent<EndSession>().isEmpty())
        link.resume()
        link.status(load.seq, ReceiverState.PLAYING, 8_000, gen = link.gen)
        // On the resume the empty queue is reconciled: «Dejar de enviar»'s path, as when connected.
        link.await<StopMedia> { it.seq == load.seq }
        awaitState(CastModeState.STOPPING_REMOTE)
        // A duplicated status of the resume asks for nothing more.
        link.status(load.seq, ReceiverState.PLAYING, 8_100, gen = link.gen)
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.CANCELED, gen = link.gen)
        link.await<EndSession>()
        awaitState(CastModeState.LOCAL)
        assertEquals("one stop", 1, link.sent<StopMedia>().size)
        assertEquals("one end", 1, link.sent<EndSession>().size)
        assertFalse("back to local paused, never playing", local().playWhenReady)
        assertEquals(0, onMain { c.mediaItemCount })
        assertTrue(delivery.stopped)
    }

    @Test
    fun aQueueEmptiedWhileSuspendedThatNeverResumesComesBackPaused() {
        // Without a resume the reconnection window ends the session (as before): no reconcile needed.
        castPlaying()
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        pruneEverything()
        awaitState(CastModeState.LOCAL)
        assertEquals(1, link.sent<EndSession>().size)
        assertFalse(local().playWhenReady)
        assertEquals(0, onMain { c.mediaItemCount })
    }

    @Test
    fun aQueueRefilledWhileSuspendedLoadsItsCurrentEntryOnResumeAndKeepsCasting() {
        val load = castPlaying()
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        pruneEverything()
        onMain { c.requestInsert(entry("mp3_cbr_untagged.mp3"), playNext = false) }.get(5, TimeUnit.SECONDS)
        await("refilled") { onMain { c.mediaItemCount } == 1 }
        val newCurrent = checkNotNull(currentEntry())
        assertTrue("no load while suspended", link.sent<Load>().none { it.seq > load.seq })
        link.resume()
        link.status(load.seq, ReceiverState.PLAYING, 8_000, gen = link.gen)
        // The receiver still plays the removed entry: the new current one is loaded, as when connected.
        val next = link.await<Load> { it.seq > load.seq }
        assertEquals(newCurrent, next.entryId())
        assertTrue("the session is kept", link.sent<EndSession>().isEmpty() && link.sent<StopMedia>().isEmpty())
        assertTrue("still remote: ${onPlayer { it.state }}", onPlayer { it.isRemote })
        assertFalse("no local audio", local().playWhenReady)
    }

    @Test
    fun aCurrentEntryRemovedWhileSuspendedIsReplacedOnResume() {
        val load = castPlaying()
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        onMain { c.requestRemove(listOf(load.entryId()), keepCurrent = false) }.get(5, TimeUnit.SECONDS)
        await("current removed") { currentEntry() != load.entryId() }
        val newCurrent = checkNotNull(currentEntry())
        link.resume()
        link.status(load.seq, ReceiverState.PLAYING, 8_000, gen = link.gen)
        val next = link.await<Load> { it.seq > load.seq }
        assertEquals(newCurrent, next.entryId())
        assertTrue("the session is kept", link.sent<EndSession>().isEmpty())
        assertFalse("no local audio", local().playWhenReady)
    }

    @Test
    fun aSessionThatDoesNotResumeComesBackPausedAtTheEstimate() {
        castPlaying(positionMs = 6_000)
        clock.advance(2_000)
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        awaitState(CastModeState.LOCAL, timeoutMs = 5_000)
        val local = local()
        assertFalse("contact lost while playing: never resumes playing", local.playWhenReady)
        near(8_000, local.positionMs)
    }

    @Test
    fun aSessionEndedAfterAPausedStatusComesBackThere() {
        val load = castPlaying()
        link.status(load.seq, ReceiverState.PAUSED, 7_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.end()
        awaitState(CastModeState.LOCAL)
        val local = local()
        near(7_000, local.positionMs)
        assertFalse(local.playWhenReady)
    }

    @Test
    fun aSessionEndedWhilePlayingComesBackPaused() {
        castPlaying(positionMs = 6_000)
        clock.advance(1_000)
        link.end()
        awaitState(CastModeState.LOCAL)
        val local = local()
        assertFalse(local.playWhenReady)
        near(7_000, local.positionMs)
    }

    @Test
    fun aSessionEndedDuringALoadComesBackPausedOnTheLoadingEntryAtItsStart() {
        val first = castPlaying()
        onMain { c.seekTo(2, 4_000) }
        link.await<Load> { it.seq > first.seq }
        awaitState(CastModeState.REMOTE_LOADING)
        link.end()
        awaitState(CastModeState.LOCAL)
        val local = local()
        assertEquals(2, local.index)
        near(4_000, local.positionMs)
        assertFalse("not confirmed: paused", local.playWhenReady)
    }

    @Test
    fun aMediaKeyFromTheSystemReachesTheReceiver() {
        castPlaying()
        SpikeSupport.dispatchMediaKey("pause")
        link.await<Pause>()
        awaitState(CastModeState.REMOTE_PAUSED)
        assertEquals(Player.STATE_IDLE, local().state)
    }

    @Test
    fun aServerThatDoesNotStartComesBackPausedAtTheCapturedPosition() {
        playLocally(positionMs = 5_000)
        delivery.nextFailure = RemoteFailureSignal.Delivery.SERVER_UNAVAILABLE
        connect()
        awaitState(CastModeState.LOCAL, timeoutMs = 5_000)
        assertTrue("nothing loaded", link.sent<Load>().isEmpty())
        val local = local()
        assertFalse("no confirmed stop: paused", local.playWhenReady)
        assertTrue("captured position kept: ${local.positionMs}", local.positionMs in 5_000..8_000)
    }

    @Test
    fun aFirstLoadThatFailedMayHaveStartedSoLocalComesBackPaused() {
        playLocally(positionMs = 5_000)
        connect()
        val load = link.await<Load>()
        // The receiver may have started; its PLAYING never reached the phone.
        link.status(load.seq, ReceiverState.BUFFERING, 5_000)
        link.loaded(load, ok = false, error = RemoteError("LOAD_FAILED", null, CastMediaErrors.LOAD_FAILED))
        link.await<StopMedia>()
        awaitState(CastModeState.LOCAL, timeoutMs = 5_000)
        assertFalse(local().playWhenReady)
        assertNotNull(link.commands.firstOrNull { it is EndSession })
    }

    // --- Physical findings of 2026-12-21 (investigation; docs/cast/stage7-incident-investigation.md) ---

    /** A queue entry with no title tag and no cover, as WAV files are (Android reads no WAV tags). */
    private fun untagged(fileTitle: String): androidx.media3.common.MediaItem {
        val uri = checkNotNull(entry("wav_pcm16.wav").requestMetadata.mediaUri)
        return checkNotNull(queueItem("track:$fileTitle", uri, null, fileTitle, null).preparedForQueue())
    }

    /** The title Nezh's UI resolves for the current entry (PlayerConnection's rule). */
    private fun shownTitle(): String? = onMain {
        resolveTitle(c.mediaMetadata.title?.toString(), c.currentMediaItem?.displayTitle())
    }

    /**
     * Finding 7: two failed entries with no title tag, then one that plays. The title must be the
     * entry really loaded, not the last one skipped.
     */
    @Test
    fun f7_afterSkippingUntaggedEntriesTheTitleIsTheEntryThatPlays() {
        val items = listOf(untagged("Uno"), untagged("Dos"), untagged("Tres"), untagged("Cuatro"))
        onMain {
            c.setMediaItems(items, 0, 0)
            c.prepare()
            c.playWhenReady = true
        }
        await("local playback") { onMain { c.isPlaying } }
        connect()
        val first = link.await<Load>()
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED)
        val second = link.await<Load> { it.seq > first.seq }
        link.mediaFailed(second.seq, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED)
        val third = link.await<Load> { it.seq > second.seq }
        assertEquals("the receiver gets «Tres»", "Tres", third.meta.title)
        link.loaded(third)
        link.status(third.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        sessionBarrier()
        Log.i(TAG, "f7 shown=${shownTitle()} sessionTitle=${onMain { c.mediaMetadata.title }} current=${onMain { c.currentMediaItemIndex }}")
        assertEquals("the current entry is «Tres»", 2, onMain { c.currentMediaItemIndex })
        assertEquals("the title shown is the entry that plays", "Tres", shownTitle())
        // Late callbacks of the skipped loads change nothing.
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED)
        link.status(second.seq, ReceiverState.IDLE, null, IdleReason.ERROR)
        afterControllerDelay(300)
        sessionBarrier()
        assertEquals(2, onMain { c.currentMediaItemIndex })
        assertEquals("Tres", shownTitle())
        // A normal transition afterwards (tagged or not) still shows the new entry.
        onMain { c.seekToNextMediaItem() }
        val fourth = link.await<Load> { it.seq > third.seq }
        assertEquals("Cuatro", fourth.meta.title)
        sessionBarrier()
        assertEquals("Cuatro", shownTitle())
    }

    /** Finding 2B: while the session is suspended (receiver unplugged), the position does not run on. */
    @Test
    fun f2b_whileSuspendedTheShownPositionStops() {
        reconnectWindowMs = 30_000
        castPlaying(positionMs = 6_000)
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        sessionBarrier()
        // What the session's player reports (the UI reads it through the controller).
        val atSuspension = onPlayer { it.positionMs }
        clock.advance(5_000)
        val later = onPlayer { it.positionMs }
        Log.i(TAG, "f2b suspended: at=$atSuspension later=$later playWhenReady=${onMain { c.playWhenReady }} state=${onMain { c.playbackState }}")
        near(6_000, atSuspension, tolerance = 200)
        near(atSuspension, later, tolerance = 200)
        assertFalse("shown paused while suspended", onMain { c.playWhenReady })
        assertFalse("never plays locally", local().playWhenReady)
        // The resume is as before: the receiver's status decides, and it plays on from there.
        link.resume()
        link.status(link.sent<Load>().last().seq, ReceiverState.PLAYING, 9_000)
        awaitState(CastModeState.REMOTE_PLAYING)
        sessionBarrier()
        assertTrue("playing again once resumed", onMain { c.playWhenReady })
        near(9_000, onPlayer { it.positionMs }, tolerance = 200)
    }

    /**
     * Finding 2A (current behaviour, recorded): a receiver that disappears suspends the session; when
     * the reconnection window elapses Nezh returns local, paused, and tells no «may continue playing».
     */
    @Test
    fun f2a_aReceiverGoneForTheWholeWindowReturnsLocalWithoutTheNotice() {
        castPlaying(positionMs = 6_000)
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        awaitState(CastModeState.LOCAL, timeoutMs = 5_000)
        sessionBarrier()
        Log.i(TAG, "f2a window elapsed: notices=${notices()} local=${local()} endSession=${link.sent<EndSession>().size}")
        assertFalse("never plays locally by itself", local().playWhenReady)
        assertEquals("no notice on this path today", 0, notices())
    }

    /**
     * Finding 2C: after an involuntary end, a manual new session loads from where local came back,
     * and Nezh shows that position (not 0:00) once the user presses Play.
     */
    @Test
    fun f2c_aNewSessionAfterAnEndShowsThePositionItLoadedFrom() {
        castPlaying(positionMs = 6_000)
        clock.advance(2_000)
        link.end()
        awaitState(CastModeState.LOCAL)
        val back = local().positionMs
        near(8_000, back)
        connect()
        val load = link.await<Load> { it.seq > 0 }
        Log.i(TAG, "f2c new load startMs=${load.startMs} autoplay=${load.autoplay} back=$back")
        near(back, load.startMs)
        link.loaded(load)
        awaitState(CastModeState.REMOTE_PAUSED)
        sessionBarrier()
        val beforePlay = onMain { c.currentPosition }
        onMain { c.play() }
        link.status(load.seq, ReceiverState.PLAYING, load.startMs)
        awaitState(CastModeState.REMOTE_PLAYING)
        sessionBarrier()
        val afterPlay = onMain { c.currentPosition }
        Log.i(TAG, "f2c shown: beforePlay=$beforePlay afterPlay=$afterPlay")
        near(load.startMs, beforePlay)
        near(load.startMs, afterPlay)
    }

    // --- Diagnostics of 2026-12-22 (current behaviour recorded; nothing here is a fix) --------------

    /** 2C fix: an involuntary end while the receiver still reports its early 0 brings local back at X, not 0. */
    @Test
    fun c2_anEndDuringTheEarlyZeroBringsLocalBackAtTheStartPosition() {
        playLocally(play = false, positionMs = 9_000)
        connect()
        val load = link.await<Load>()
        near(9_000, load.startMs)
        link.status(load.seq, ReceiverState.LOADING, 0, durationMs = null)
        link.loaded(load)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.status(load.seq, ReceiverState.BUFFERING, 0, durationMs = null)
        afterControllerDelay(100)
        link.end(RemoteSnapshot(load.seq, ReceiverState.BUFFERING, IdleReason.NONE, 0, clock.now(), 1.0, null))
        awaitState(CastModeState.LOCAL)
        near(load.startMs, local().positionMs)
        assertFalse(local().playWhenReady)
    }

    /** 2C fix and D4: a BUFFERING at the early 0 of a load from X freezes X, so the one reload starts at X. */
    @Test
    fun c2_aStallOfALoadFromAPositionReloadsFromThatPositionNotZero() {
        stallWindowMs = 1_500
        playLocally(positionMs = 7_000)
        connect()
        val load = link.await<Load>()
        assertTrue(load.autoplay)
        near(7_000, load.startMs)
        link.loaded(load)
        awaitState(CastModeState.REMOTE_PLAYING)
        link.status(load.seq, ReceiverState.BUFFERING, 0, durationMs = null)
        val reload = link.await<Load>(timeoutMs = 5_000) { it.seq > load.seq }
        assertEquals("the same entry", load.entryId(), reload.entryId())
        near(load.startMs, reload.startMs)
        assertFalse("never local", local().playWhenReady)
    }

    /**
     * 2C: a receiver reports a load that starts at X first as LOADING and BUFFERING at position 0
     * (measured on `cine`, S7 logs of 2026-12-20), then PAUSED at X. Nezh shows each status as it
     * comes, so 0 is shown in between. A receiver that then sends one PLAYING at 0 and no more
     * statuses (the Nest Mini sends none while playing; whether it reports 0 here is not measured)
     * would be shown counting up from 0.
     */
    @Test
    fun d2c_theReceiversFirstStatusesAtZeroAreShownUntilOneCarriesThePosition() {
        castPlaying(positionMs = 6_000)
        clock.advance(2_000)
        link.end()
        awaitState(CastModeState.LOCAL)
        connect()
        val load = link.await<Load> { it.seq > 0 }
        link.status(load.seq, ReceiverState.LOADING, 0, durationMs = null)
        link.loaded(load)
        awaitState(CastModeState.REMOTE_PAUSED)
        link.status(load.seq, ReceiverState.BUFFERING, 0, durationMs = null)
        afterControllerDelay(100)
        val transient = onPlayer { it.positionMs }
        link.status(load.seq, ReceiverState.PAUSED, load.startMs, durationMs = 443_226)
        afterControllerDelay(100)
        val corrected = onPlayer { it.positionMs }
        // The hypothesis for a receiver that reports PLAYING at 0 once and then nothing.
        onMain { c.play() }
        link.status(load.seq, ReceiverState.PLAYING, 0, durationMs = 443_226)
        awaitState(CastModeState.REMOTE_PLAYING)
        clock.advance(10_000)
        val countingFromZero = onPlayer { it.positionMs }
        Log.i(TAG, "d2c startMs=${load.startMs} transient=$transient corrected=$corrected playingAtZero+10s=$countingFromZero")
        // Since the 2C fix: the early 0 (LOADING/BUFFERING before the first PLAYING/PAUSED) reads as the start.
        near(load.startMs, transient)
        near(load.startMs, corrected)
        near(10_000, countingFromZero)
        assertFalse("never local", local().playWhenReady)
    }

    /**
     * 2A: after the reconnection window Nezh is local; if the SDK then resumes that session (the
     * receiver came back), the controller does not adopt it and nothing ends it.
     */
    @Test
    fun d2a_aSessionResumedAfterTheWindowIsNeitherAdoptedNorEnded() {
        val load = castPlaying(positionMs = 6_000)
        link.suspend()
        awaitState(CastModeState.LOCAL, timeoutMs = 5_000)
        val before = link.commands.size
        link.resume()
        link.status(load.seq, ReceiverState.PLAYING, 30_000)
        afterControllerDelay(300)
        val after = link.commands.drop(before)
        Log.i(TAG, "d2a resumed gen=${link.gen} state=${onPlayer { it.state }} commandsAfter=$after local=${local()}")
        assertEquals(CastModeState.LOCAL, onPlayer { it.state })
        assertFalse("never local", local().playWhenReady)
        // The controller sends nothing: since the 2A fix the gateway (not part of this test) ends a session Nezh abandoned (GatewayCoreTest).
        assertTrue("the controller ends nothing itself", after.none { it is EndSession && it.gen == link.gen })
    }

    // --- Point 8: diagnostics (recorded only; nothing changes what the controller does) ------------

    /** The lines CastLog hands to its copy while [block] runs (Logcat gets them as always). */
    private fun castLines(block: () -> Unit): List<String> {
        val lines = java.util.concurrent.CopyOnWriteArrayList<String>()
        val before = CastLog.copy
        CastLog.copy = { _, message -> lines += message; before?.invoke(android.util.Log.INFO, message) }
        try {
            block()
        } finally {
            CastLog.copy = before
        }
        return lines
    }

    @Test
    fun point8_aResumeAfterTheWindowIsRecordedAsADiscrepancyInOrder() {
        val lines = castLines {
            val load = castPlaying(positionMs = 6_000)
            link.suspend()
            awaitState(CastModeState.LOCAL, timeoutMs = 5_000)
            link.resume()
            link.status(load.seq, ReceiverState.PLAYING, 30_000)
            afterControllerDelay(300)
            assertEquals("unchanged: still local", CastModeState.LOCAL, onPlayer { it.state })
            assertFalse(local().playWhenReady)
        }
        fun at(prefix: String) = lines.indexOfFirst { it.startsWith(prefix) }.also { assertTrue("$prefix in $lines", it >= 0) }
        val suspended = at("suspended reason=")
        val window = at("reconnection window elapsed")
        val back = at("back to local:")
        val discrepancy = at("discrepancy: the SDK resumed session gen=${link.gen}; not adopted in LOCAL")
        assertTrue(lines.toString(), suspended < window && window < back && back < discrepancy)
    }

    // --- Session generations across sessions and out of order (2026-12-22; current guarantees) ------

    /** A: the previous session's late end, suspension and statuses change nothing in the new one. */
    @Test
    fun gen_eventsOfThePreviousSessionChangeNothingInTheNewOne() {
        val old = castPlaying(positionMs = 6_000)
        val oldGen = link.gen
        link.end()
        awaitState(CastModeState.LOCAL)
        // The new session's own load (castPlaying would answer the old session's last Load).
        connect()
        assertTrue(link.gen > oldGen)
        val current = link.await<Load> { it.gen == link.gen }
        link.loaded(current)
        link.status(current.seq, ReceiverState.PLAYING, 1_000)
        awaitState(CastModeState.REMOTE_PLAYING)
        val sentBefore = link.commands.size
        link.deliver(SessionSuspended(oldGen, 1))
        link.status(old.seq, ReceiverState.IDLE, null, IdleReason.ERROR, gen = oldGen)
        link.deliver(SessionEnded(oldGen, 2155, null))
        afterControllerDelay(300)
        assertEquals(CastModeState.REMOTE_PLAYING, onPlayer { it.state })
        assertEquals("nothing sent because of them", sentBefore, link.commands.size)
        assertFalse("never local", local().playWhenReady)
        assertEquals(current.entryId(), currentEntry())
    }

    /** B: a suspension of the session before a resume, arriving after it, is dropped. */
    @Test
    fun gen_aSuspensionOfTheEarlierGenerationAfterTheResumeIsDropped() {
        val load = castPlaying(positionMs = 6_000)
        val before = link.gen
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        link.resume()
        link.status(load.seq, ReceiverState.PLAYING, 7_000)
        awaitState(CastModeState.REMOTE_PLAYING)
        link.deliver(SessionSuspended(before, 2))
        afterControllerDelay(300)
        assertEquals(CastModeState.REMOTE_PLAYING, onPlayer { it.state })
        assertTrue(onMain { c.playWhenReady })
    }

    /** C: a session the SDK starts on its own while Nezh is local is not adopted (and recorded). */
    @Test
    fun gen_aSessionStartedWithoutARequestIsNotAdopted() {
        playLocally(play = false)
        val lines = castLines {
            link.startSession()
            link.status(0, ReceiverState.PLAYING, 1_000)
            afterControllerDelay(300)
        }
        assertEquals(CastModeState.LOCAL, onPlayer { it.state })
        assertTrue("nothing sent", link.commands.isEmpty())
        assertFalse(local().playWhenReady)
        assertTrue(lines.toString(), lines.any { it == "discrepancy: the SDK started session gen=${link.gen}; not adopted in LOCAL" })
    }

    /** D: a resume older than the session already seen is refused; the window still ends the suspension. */
    @Test
    fun gen_aResumeOfAnOlderGenerationIsRefusedAndTheWindowStillApplies() {
        castPlaying(positionMs = 6_000)
        val live = link.gen
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        link.deliver(SessionResumed(live - 1))
        afterControllerDelay(200)
        assertEquals(CastModeState.SUSPENDED, onPlayer { it.state })
        awaitState(CastModeState.LOCAL, timeoutMs = 5_000)
        assertFalse(local().playWhenReady)
        assertNotNull(link.sent<EndSession>().firstOrNull { it.gen == live })
    }

    // --- Defect A: a load not sent because of a suspension (2026-12-22) -----------------------------

    /** The song ends, the next load is being prepared, the session suspends (its result is dropped), then resumes. */
    private fun nextLoadLostToASuspension(): Load {
        val first = castPlaying(positionMs = 6_000)
        delivery.hold = true
        link.status(first.seq, ReceiverState.IDLE, null, IdleReason.FINISHED)
        await("next prepared") { delivery.prepared.size == 2 }
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        delivery.hold = false
        delivery.releaseHeld()
        afterControllerDelay(200)
        assertEquals("nothing sent while suspended", 1, link.sent<Load>().size)
        return first
    }

    @Test
    fun a_aLoadNotSentBecauseOfASuspensionIsSentOnceAfterTheResume() {
        val first = nextLoadLostToASuspension()
        link.resume()
        // The resume's cached status is still the previous load's (as on `traidor`).
        link.status(first.seq, ReceiverState.IDLE, null, IdleReason.FINISHED)
        val load = link.await<Load> { it.seq > first.seq }
        assertEquals("the entry that was due", entryAt(1), load.entryId())
        assertEquals(0L, load.startMs)
        assertTrue("playing was wanted", load.autoplay)
        afterControllerDelay(300)
        assertEquals("sent once", 2, link.sent<Load>().size)
        link.loaded(load)
        link.status(load.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        assertFalse("never local", local().playWhenReady)
        assertTrue("no EndSession: the session was kept", link.sent<EndSession>().isEmpty())
    }

    @Test
    fun a_aPausedIntentIsKeptWhenTheUnsentLoadIsSentAgain() {
        val first = castPlaying(positionMs = 6_000)
        onMain { c.pause() }
        link.await<Pause>()
        link.status(first.seq, ReceiverState.PAUSED, 6_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        delivery.hold = true
        onMain { c.seekToNextMediaItem() }
        await("next prepared") { delivery.prepared.size == 2 }
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        delivery.hold = false
        delivery.releaseHeld()
        link.resume()
        val load = link.await<Load> { it.seq > first.seq }
        assertEquals(entryAt(1), load.entryId())
        assertFalse("no unexpected autoplay", load.autoplay)
        afterControllerDelay(300)
        assertEquals(2, link.sent<Load>().size)
    }

    @Test
    fun a_aQueueMovedDuringTheSuspensionLoadsTheNewCurrentEntryNotTheOldOne() {
        nextLoadLostToASuspension()
        // A queue edit while suspended (as Nezh's queue commands do) moves the current entry.
        onPlayer { it.localPlayer.seekTo(2, 0) }
        link.resume()
        val load = link.await<Load> { it.seq > 0 }
        afterControllerDelay(300)
        val sent = link.sent<Load>().drop(1)
        assertEquals("one load after the resume", 1, sent.size)
        assertEquals("the current entry", entryAt(2), sent.single().entryId())
        assertEquals(load, sent.single())
    }

    @Test
    fun a_aLateDeliveryResultOfTheLostLoadSendsNothingMore() {
        val first = castPlaying(positionMs = 6_000)
        delivery.hold = true
        link.status(first.seq, ReceiverState.IDLE, null, IdleReason.FINISHED)
        await("next prepared") { delivery.prepared.size == 2 }
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        // The resume comes before the lost load's delivery result.
        delivery.hold = false
        link.resume()
        val load = link.await<Load> { it.seq > first.seq }
        delivery.releaseHeld()
        afterControllerDelay(300)
        assertEquals("only the reload", listOf(first, load), link.sent<Load>())
    }

    // --- Defect C: the live session ended by a start failure (2026-12-22) ----------------------------

    /** The gateway now ends the live session on such a failure (GatewayCoreTest); here the controller's side. */
    @Test
    fun c_aSessionEndedByAStartFailureWhilePausedReturnsLocalPausedAndStopsTheDelivery() {
        val load = castPlaying(positionMs = 6_000)
        onMain { c.pause() }
        link.await<Pause>()
        link.status(load.seq, ReceiverState.PAUSED, 6_000)
        awaitState(CastModeState.REMOTE_PAUSED)
        // A start failure alone is still ignored outside CONNECTING (unchanged).
        link.deliver(SessionStartFailed(link.gen, 2252))
        afterControllerDelay(200)
        assertEquals(CastModeState.REMOTE_PAUSED, onPlayer { it.state })
        link.deliver(SessionEnded(link.gen, 2252, RemoteSnapshot(load.seq, ReceiverState.PAUSED, IdleReason.NONE, 6_000, clock.now(), 1.0, 20_000)))
        awaitState(CastModeState.LOCAL)
        sessionBarrier()
        val local = local()
        assertFalse("local stays paused", local.playWhenReady)
        near(6_000, local.positionMs)
        assertTrue("the delivery is stopped", delivery.stopped)
        assertEquals("no notice for a paused receiver", 0, notices())
        assertEquals(DeviceInfoCheck.LOCAL, onMain { if (c.deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_LOCAL) DeviceInfoCheck.LOCAL else DeviceInfoCheck.REMOTE })
    }

    private enum class DeviceInfoCheck { LOCAL, REMOTE }

    // --- 2026-12-29 (the 2026-12-27 incident): command answers and on-demand recovery --------------

    /** The SDK's answer to a command, as the gateway delivers it. */
    private fun answer(seq: Long?, kind: CommandKind, outcome: CommandOutcome, code: Int = if (outcome == CommandOutcome.ACCEPTED) 0 else 2100) =
        link.deliver(CommandResult(link.gen, seq, kind, outcome, code))

    private fun state() = onPlayer { it.state }

    @Test
    fun r_acceptedOrReplacedAnswersAskNothingAndChangeNothing() {
        val load = castPlaying()
        onMain { c.pause() }
        assertEquals("a command names its load", load.seq, link.await<Pause>().seq)
        awaitState(CastModeState.REMOTE_PAUSED)
        answer(load.seq, CommandKind.PAUSE, CommandOutcome.ACCEPTED)
        onMain { c.seekTo(9_000) }
        link.await<Seek>()
        answer(load.seq, CommandKind.SEEK, CommandOutcome.SUPERSEDED, 2103)
        answer(load.seq, CommandKind.SEEK, CommandOutcome.ACCEPTED)
        afterControllerDelay(300)
        assertTrue("no status asked: ${link.commands}", link.sent<RequestStatus>().isEmpty())
        assertEquals(CastModeState.REMOTE_PAUSED, state())
        assertEquals("no playback invented from an answer", listOf(load), link.sent<Load>())
    }

    @Test
    fun r_aFailedSeekAsksForTheStatusOnceAndAReceiverThatPlaysKeepsEverything() {
        val load = castPlaying()
        onMain { c.seekTo(9_000) }
        link.await<Seek>()
        answer(load.seq, CommandKind.SEEK, CommandOutcome.FAILED)
        assertEquals(load.seq, link.await<RequestStatus>().seq)
        // Another bad answer while the request is out: no second request.
        answer(load.seq, CommandKind.SEEK, CommandOutcome.INDETERMINATE, 15)
        afterControllerDelay(200)
        assertEquals(1, link.sent<RequestStatus>().size)
        // The receiver still plays the load: nothing to recover.
        link.status(load.seq, ReceiverState.PLAYING, 9_100)
        answer(load.seq, CommandKind.REQUEST_STATUS, CommandOutcome.ACCEPTED)
        afterControllerDelay(200)
        assertEquals(CastModeState.REMOTE_PLAYING, state())
        assertEquals(listOf(load), link.sent<Load>())
        near(9_100, onPlayer { it.positionMs })
    }

    @Test
    fun r_aStatusRequestWithoutAnAnswerKeepsTheStateAndALaterFailureMayAskAgain() {
        val load = castPlaying()
        onMain { c.pause() }
        link.await<Pause>()
        answer(load.seq, CommandKind.PAUSE, CommandOutcome.FAILED)
        link.await<RequestStatus>()
        answer(load.seq, CommandKind.REQUEST_STATUS, CommandOutcome.INDETERMINATE, 15)
        afterControllerDelay(200)
        assertEquals("nothing known: nothing changed", CastModeState.REMOTE_PAUSED, state())
        assertEquals(listOf(load), link.sent<Load>())
        onMain { c.play() }
        link.await<Play>()
        answer(load.seq, CommandKind.PLAY, CommandOutcome.FAILED)
        await("asked again") { link.sent<RequestStatus>().size == 2 }
    }

    @Test
    fun r_anUnknownPauseAndAReceiverWithoutTheLoadReloadItPausedWhereNezhShowedIt() {
        val load = castPlaying(positionMs = 6_000)
        clock.advance(2_000)
        onMain { c.pause() }
        link.await<Pause>()
        awaitState(CastModeState.REMOTE_PAUSED)
        answer(load.seq, CommandKind.PAUSE, CommandOutcome.INDETERMINATE, 15)
        link.await<RequestStatus>()
        // Answered with no status of the load: the receiver holds none of it.
        answer(load.seq, CommandKind.REQUEST_STATUS, CommandOutcome.ACCEPTED)
        val reload = link.await<Load> { it.seq > load.seq }
        assertEquals("the same entry", load.entryId(), reload.entryId())
        near(8_000, reload.startMs)
        assertFalse("the user's pause is kept", reload.autoplay)
        assertEquals(entryAt(0), currentEntry())
    }

    @Test
    fun r_aStaleAnswerOfAnOlderLoadAsksNothing() {
        val first = castPlaying()
        link.status(first.seq, ReceiverState.IDLE, 20_000, IdleReason.FINISHED)
        val second = link.await<Load> { it.seq > first.seq }
        link.loaded(second)
        link.status(second.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        answer(first.seq, CommandKind.SEEK, CommandOutcome.FAILED)
        afterControllerDelay(200)
        assertTrue(link.sent<RequestStatus>().isEmpty())
    }

    /** The incident: the load played past its end with no FINISHED; the connection came back without a status. */
    @Test
    fun r_silentLoss_aSeekAsksAtOnceAndAFinishedLoadIsLoadedAgainFromTheTarget() {
        val load = castPlaying(positionMs = 6_000)
        clock.advance(30_000)
        assertEquals("shown at its end", 20_000L, onPlayer { it.positionMs })
        assertEquals("still believed playing", CastModeState.REMOTE_PLAYING, state())
        onMain { c.seekTo(5_000) }
        assertEquals(5_000L, link.await<Seek>().positionMs)
        // Asked with the user's command, before any answer.
        assertEquals(load.seq, link.await<RequestStatus>().seq)
        answer(load.seq, CommandKind.SEEK, CommandOutcome.FAILED)
        // The lost FINISHED, brought back by the request, then the request's answer.
        link.status(load.seq, ReceiverState.IDLE, null, IdleReason.FINISHED)
        answer(load.seq, CommandKind.REQUEST_STATUS, CommandOutcome.ACCEPTED)
        val reload = link.await<Load> { it.seq > load.seq }
        assertEquals("the same entry", load.entryId(), reload.entryId())
        assertEquals("from the user's target", 5_000L, reload.startMs)
        assertTrue("playing, as wanted", reload.autoplay)
        afterControllerDelay(300)
        assertEquals("one request", 1, link.sent<RequestStatus>().size)
        assertEquals("one reload", 1, loadsAfter(load).size)
        assertEquals(entryAt(0), currentEntry())
    }

    @Test
    fun r_silentLoss_theIncidentsSeekPastTheEndWithNothingOnTheReceiverMovesTheQueueOn() {
        val load = castPlaying(positionMs = 6_000)
        clock.advance(30_000)
        // 250 720 ms asked of a 20 000 ms load (the incident's notification seek): the end.
        onPlayer { it.seekInCurrent(250_720) }
        assertEquals("within the duration", 20_000L, link.await<Seek>().positionMs)
        link.await<RequestStatus>()
        answer(load.seq, CommandKind.SEEK, CommandOutcome.FAILED)
        answer(load.seq, CommandKind.REQUEST_STATUS, CommandOutcome.ACCEPTED)
        val next = link.await<Load> { it.seq > load.seq }
        assertEquals("the next entry, by the queue's rules", entryAt(1), next.entryId())
        assertEquals(0L, next.startMs)
        assertEquals(entryAt(1), currentEntry())
    }

    @Test
    fun r_silentLoss_aPauseAtTheEndStaysThereAndTheNextPlayMovesOn() {
        val load = castPlaying(positionMs = 6_000)
        clock.advance(30_000)
        onMain { c.pause() }
        link.await<Pause>()
        link.await<RequestStatus>()
        answer(load.seq, CommandKind.PAUSE, CommandOutcome.FAILED)
        answer(load.seq, CommandKind.REQUEST_STATUS, CommandOutcome.ACCEPTED)
        afterControllerDelay(300)
        assertEquals("nothing loaded while paused", listOf(load), link.sent<Load>())
        assertEquals(CastModeState.REMOTE_PAUSED, state())
        assertEquals(entryAt(0), currentEntry())
        onMain { c.play() }
        val next = link.await<Load> { it.seq > load.seq }
        assertEquals(entryAt(1), next.entryId())
        assertTrue(next.autoplay)
    }

    @Test
    fun r_aLoadThatHasNotPassedItsEndAsksNothingOnASeek() {
        val load = castPlaying(positionMs = 6_000)
        clock.advance(5_000)
        onMain { c.seekTo(2_000) }
        link.await<Seek>()
        link.status(load.seq, ReceiverState.PLAYING, 2_000)
        afterControllerDelay(200)
        assertTrue(link.sent<RequestStatus>().isEmpty())
    }

    // --- D (2026-12-29): seek targets ---------------------------------------------------------------

    @Test
    fun d_seeksStayWithinTheReceiversDurationAndNeverNegativeAndLeaveTheQueueAlone() {
        val load = castPlaying(positionMs = 6_000)
        onPlayer { it.seekInCurrent(250_720) }
        link.await<Seek> { it.positionMs == 20_000L }
        link.status(load.seq, ReceiverState.PLAYING, 19_000)
        onPlayer { it.seekInCurrent(-500) }
        link.await<Seek> { it.positionMs == 0L }
        assertEquals(listOf(20_000L, 0L), link.sent<Seek>().map { it.positionMs })
        val local = local()
        assertEquals("the queue model stays where it was", 0, local.index)
        assertEquals(Player.STATE_IDLE, local.state)
        assertEquals(entryAt(0), currentEntry())
    }

    // --- D8 (2026-12-29): the SDK's reading of the end -----------------------------------------------

    @Test
    fun d8_anEndWhereTheSdkSaysTheReceiverAppIsNotRunningIsNotTold() {
        castPlaying()
        sessionBarrier()
        link.deliver(SessionEnded(link.gen, 2055, null, SessionEndReason.RECEIVER_APP_NOT_RUNNING))
        awaitState(CastModeState.LOCAL)
        sessionBarrier()
        assertEquals(0, notices())
        assertFalse("local stays paused", local().playWhenReady)
    }

    @Test
    fun d8_anEndWhereCastingWasStoppedIsNotTold() {
        castPlaying()
        link.deliver(SessionEnded(link.gen, 2054, null, SessionEndReason.CASTING_STOPPED))
        awaitState(CastModeState.LOCAL)
        sessionBarrier()
        assertEquals(0, notices())
    }

    @Test
    fun d8_anEndWhereTheSdkSaysTheConnectionWasLostIsStillTold() {
        castPlaying()
        link.deliver(SessionEnded(link.gen, 2271, null, SessionEndReason.CONNECTION_LOST))
        awaitState(CastModeState.LOCAL)
        await("told") { notices() == 1 }
    }
}
