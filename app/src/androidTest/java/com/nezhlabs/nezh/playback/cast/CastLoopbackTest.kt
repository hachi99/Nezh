package com.nezhlabs.nezh.playback.cast

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Remote mode with [LoopbackCastLink]: the real [CastDelivery] serves the files over 127.0.0.1 to a
 * second ExoPlayer standing in for the receiver (stage6r-b1-design.md S5, §9). Checks the real
 * server, tokens and timing, and that the two players never sound at the same time.
 */
@RunWith(AndroidJUnit4::class)
internal class CastLoopbackTest : RemoteModeHarness() {
    private val receiver by lazy { LoopbackCastLink(context, hub) }
    private val localPlaying = AtomicBoolean(false)
    private val overlaps = CopyOnWriteArrayList<String>()
    private val localWatch = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            localPlaying.set(isPlaying)
            if (isPlaying && receiver.playing.get()) overlaps += "local started while the receiver played"
        }
    }

    private fun startCasting(stallWindowMs: Long = 30_000) {
        onPlayer { it.localPlayer.addListener(localWatch) }
        localPlaying.set(onPlayer { it.localPlayer.isPlaying })
        receiver.onPlayingChanged = { playing -> if (playing && localPlaying.get()) overlaps += "receiver started while local played" }
        val config = CastSessionConfig(
            link = receiver,
            delivery = CastDelivery(context) { InetAddress.getByName("127.0.0.1") },
            reconnectWindowMs = 5_000,
            stopConfirmationWindowMs = 3_000,
            seekSettleMs = 300,
            clock = SystemClock::elapsedRealtime,
            stallWindowMs = stallWindowMs,
        )
        assertTrue(hub.connect(config))
        awaitState(CastModeState.CONNECTING)
        receiver.startSession()
    }

    @After
    fun releaseReceiver() {
        onPlayer { it.localPlayer.removeListener(localWatch) }
        receiver.release()
        assertEquals(emptyList<String>(), overlaps.toList())
    }

    @Test
    fun theReceiverPlaysTheQueueAdvancesAndLocalComesBackPausedAfterAConfirmedStop() {
        playLocally(positionMs = 2_000)
        startCasting()
        awaitState(CastModeState.REMOTE_PLAYING, timeoutMs = 10_000)
        await("the receiver plays") { receiver.playing.get() }
        assertFalse(localPlaying.get())
        val first = receiver.commands.filterIsInstance<Load>().single()
        assertEquals(entryAt(0), RemoteContentId.parse(first.contentId)?.entryId)
        assertTrue("served from loopback: ${first.url}", first.url.startsWith("http://127.0.0.1:"))
        // Near the end: the receiver finishes, the next entry gets a new load and a new token.
        onMain { c.seekTo(c.duration.coerceAtLeast(3_000) - 1_500) }
        await("next entry loaded", 15_000) { receiver.commands.filterIsInstance<Load>().size == 2 }
        val second = receiver.commands.filterIsInstance<Load>()[1]
        assertEquals(entryAt(1), RemoteContentId.parse(second.contentId)?.entryId)
        assertTrue("a new token", second.url != first.url)
        awaitState(CastModeState.REMOTE_PLAYING, timeoutMs = 10_000)
        assertEquals(entryAt(1), currentEntry())
        // The user stops casting: the receiver confirms; local comes back where the receiver stopped,
        // paused (D2, owner decision A, 2026-12-19: «Dejar de enviar» never starts local playback).
        SystemClock.sleep(1_000)
        hub.stopCasting()
        awaitState(CastModeState.LOCAL, timeoutMs = 10_000)
        assertFalse("the receiver stopped", receiver.playing.get())
        val local = local()
        assertEquals(1, local.index)
        assertFalse("local stays paused", local.playWhenReady)
        assertTrue("from where the receiver stopped: ${local.positionMs}", local.positionMs in 500..6_000)
        SystemClock.sleep(1_000)
        assertFalse("local stays silent", localPlaying.get())
    }

    @Test
    fun d4_aStalledTransferIsLoadedAgainOnceFromTheFrozenPositionOverARangeAndPlaysAgain() {
        // T1: a real stall. The receiver's first transfer gives 64 KB (about 4 s of this 128 kb/s MP3)
        // and then blocks, so the receiver runs out of data and reports BUFFERING; D4's window
        // (1.5 s here, through the session config; 30 s in builds) reloads the same entry once.
        receiver.stallFirstLoadAfterBytes = 64 * 1024
        playLocally(index = 1)
        startCasting(stallWindowMs = 1_500)
        awaitState(CastModeState.REMOTE_PLAYING, timeoutMs = 10_000)
        await("the receiver plays") { receiver.playing.get() }
        val first = loads().single()
        assertEquals(entryAt(1), entryOf(first))
        await("the receiver stalls", 20_000) { receiver.sent.any { it.seq == first.seq && it.state == ReceiverState.BUFFERING && (it.positionMs ?: 0) > 0 } }
        val frozen = checkNotNull(receiver.sent.first { it.seq == first.seq && it.state == ReceiverState.BUFFERING && (it.positionMs ?: 0) > 0 }.positionMs)
        assertFalse("local silent while the receiver stalls", localPlaying.get())
        await("one reload", 10_000) { loads().size == 2 }
        val reload = loads()[1]
        assertEquals("the same entry", entryOf(first), entryOf(reload))
        assertEquals("from the frozen position", frozen, reload.startMs)
        assertTrue("still wanted playing", reload.autoplay)
        assertTrue("a new token", reload.url != first.url)
        await("plays again", 15_000) { receiver.playing.get() && receiver.sent.any { it.seq == reload.seq && it.state == ReceiverState.PLAYING } }
        // The reload started inside the file: the real server answered a Range from there.
        val reloadPath = java.net.URI(reload.url).path
        assertTrue("a Range for the reload: ${receiver.opened}", receiver.opened.any { it.first == reloadPath && it.second > 0 })
        // Past another window: no duplicate load, no late callback taken, no error, local silent.
        afterControllerDelay(2_000)
        assertEquals("no other load", 2, loads().size)
        assertEquals(CastModeState.REMOTE_PLAYING, onPlayer { it.state })
        assertTrue("no error", onMain { c.playerError } == null)
        assertFalse("local silent", localPlaying.get())
    }

    /**
     * The 2026-12-27 incident end to end: the receiver plays the load to its end while nothing it
     * sends reaches Nezh, then the connection is back with nothing resent. Nezh still shows the load
     * playing; the user's seek asks for the receiver's status, which brings the lost FINISHED, and
     * the entry is loaded again from the seek target.
     */
    @Test
    fun r_aFinishedLostToASilentDropIsRecoveredWhenTheUserSeeks() {
        // 4 s before the end of a 20 s MP3: the receiver finishes soon.
        playLocally(positionMs = 16_000)
        startCasting()
        awaitState(CastModeState.REMOTE_PLAYING, timeoutMs = 10_000)
        await("the receiver plays") { receiver.playing.get() }
        val first = loads().single()
        await("Nezh heard it playing") { receiver.sent.any { it.seq == first.seq && it.state == ReceiverState.PLAYING } }
        receiver.silent = true
        await("the receiver finished, unheard", 15_000) {
            receiver.sent.any { it.seq == first.seq && it.state == ReceiverState.IDLE && it.idleReason == IdleReason.FINISHED }
        }
        receiver.silent = false
        afterControllerDelay(300)
        assertEquals("Nezh still believes it plays", CastModeState.REMOTE_PLAYING, onPlayer { it.state })
        assertEquals(1, loads().size)
        onMain { c.seekTo(2_000) }
        await("the entry loaded again", 10_000) { loads().size == 2 }
        val reload = loads()[1]
        assertEquals("the same entry", entryOf(first), entryOf(reload))
        assertEquals("from the user's target", 2_000L, reload.startMs)
        assertTrue("playing, as wanted", reload.autoplay)
        assertEquals("one status request", 1, receiver.commands.filterIsInstance<RequestStatus>().size)
        await("plays again", 15_000) { receiver.playing.get() && receiver.sent.any { it.seq == reload.seq && it.state == ReceiverState.PLAYING } }
        assertEquals(CastModeState.REMOTE_PLAYING, onPlayer { it.state })
        assertEquals(entryAt(0), currentEntry())
        assertFalse("local silent", localPlaying.get())
    }

    private fun loads(): List<Load> = receiver.commands.filterIsInstance<Load>()

    private fun entryOf(load: Load): String? = RemoteContentId.parse(load.contentId)?.entryId
}
