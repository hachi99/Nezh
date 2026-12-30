package com.nezhlabs.nezh.castspike

import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.castspike.SpikeSupport.await
import com.nezhlabs.nezh.castspike.SpikeSupport.entry
import com.nezhlabs.nezh.castspike.SpikeSupport.log
import com.nezhlabs.nezh.castspike.SpikeSupport.on
import com.nezhlabs.nezh.castspike.SpikeSupport.onMain
import com.nezhlabs.nezh.playback.NezhShuffleOrder
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.playback.buildNezhPlayer
import com.nezhlabs.nezh.playback.entryId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Cast S1 spike (Stage 6-R §10, checks 1, 2 and 5–9), on an isolated harness that reproduces
 * Nezh's arrangement: an ExoPlayer from [buildNezhPlayer] on its own HandlerThread (as
 * NezhPlayback), NezhShuffleOrder, a MediaSession on that thread and a MediaController on the main
 * thread (as PlayerConnection). [SpyRemotePlayer] stands in for the designed RemoteSessionPlayer.
 * Evidence: `adb logcat -s NezhCastS1`.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class SessionSwapSpikeTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val thread = HandlerThread("NezhPlaybackS1").apply { start() }
    private val handler = Handler(thread.looper)
    private val transitions = CopyOnWriteArrayList<String>()
    private val disconnects = AtomicInteger()
    private lateinit var exo: ExoPlayer
    private lateinit var local: Player
    private lateinit var session: MediaSession
    private var controller: MediaController? = null

    private fun harness(items: List<MediaItem>, startIndex: Int = 0, shuffle: Boolean = false) {
        on(handler) {
            exo = buildNezhPlayer(context, thread.looper)
            exo.addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    transitions += "entry=${mediaItem?.entryId()?.take(8)} reason=$reason state=${exo.playbackState} playWhenReady=${exo.playWhenReady}"
                }
            })
            // As SessionPlayer (PlaybackService.kt), which only refuses standard moves.
            local = object : ForwardingPlayer(exo) {}
            session = MediaSession.Builder(context, local).setId("nezh-cast-s1-${System.nanoTime()}").build()
            exo.setMediaItems(items, startIndex, 0)
            exo.shuffleModeEnabled = shuffle
        }
        // Check 1: a controller connects (main thread, as PlayerConnection).
        controller = MediaController.Builder(context, session.token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    disconnects.incrementAndGet()
                }
            })
            .buildAsync().get(10, TimeUnit.SECONDS)
        assertTrue("check 1: controller connected", onMain { controller!!.isConnected })
    }

    @After
    fun tearDown() {
        controller?.let { c -> onMain { c.release() } }
        if (::session.isInitialized) on(handler) { session.release(); exo.release() }
        thread.quitSafely()
    }

    private fun queue() = listOf(
        entry("mp3_cbr_tagged.mp3"), entry("mp3_cbr_untagged.mp3"), entry("mp3_cbr_tagged.mp3"), // same track twice
        entry("mp3_vbr_xing.mp3"), entry("wav_pcm16.wav"), entry("mp3_partial_tags.mp3"),
    )

    /** The model as the designed remote mode leaves it: paused and stopped (STATE_IDLE). */
    private fun enterRemote(spy: SpyRemotePlayer) = on(handler) {
        exo.playWhenReady = false
        exo.stop()
        session.setPlayer(spy)
    }

    private fun assertModelIdle(step: String) = on(handler) {
        assertEquals("$step: model state", Player.STATE_IDLE, exo.playbackState)
        assertFalse("$step: model playWhenReady", exo.playWhenReady)
    }

    private fun modelOrder(): IntArray = on(handler) { (exo.shuffleOrder as NezhShuffleOrder).playOrderArray() }

    private fun controllerOrder(): IntArray = onMain { QueueSnapshot.of(controller!!.currentTimeline, controller!!.shuffleModeEnabled).shownOrder() }

    // --- Checks 1, 2 and 8 ------------------------------------------------------------------------

    @Test
    fun theControllerStaysConnectedThroughBothSwapsAndSeesEachPlayersState() {
        harness(queue(), startIndex = 1)
        on(handler) { exo.prepare(); exo.play() }
        assertTrue("local plays first", await(10_000) { onMain { controller!!.isPlaying } })

        // As the designed flow: swapped while the receiver loads (paused at the start position), then
        // the receiver reports PLAYING. Positions stay within the 20 s track: a controller clamps the
        // position to the item's duration (measured: 42 000 ms showed as 19 963 ms).
        val spy = on(handler) { SpyRemotePlayer(exo).also { it.setRemote(false, 12_000) } }
        enterRemote(spy)
        fun seenState() = onMain {
            "playing=${controller!!.isPlaying} playWhenReady=${controller!!.playWhenReady} suppression=${controller!!.playbackSuppressionReason} " +
                "state=${controller!!.playbackState} position=${controller!!.currentPosition} connected=${controller!!.isConnected}"
        } + on(handler) { " | spy listeners=${spy.listenerCount} spy.isPlaying=${spy.isPlaying} session.player===spy=${session.player === spy}" }
        val pausedSeen = await(5_000) {
            onMain { !controller!!.isPlaying && controller!!.playbackState == Player.STATE_READY && controller!!.currentPosition in 11_500..12_500 }
        }
        assertTrue("check 2: controller sees the swapped player's paused state: ${seenState()}", pausedSeen)
        log("check 2: right after the swap ${seenState()}")
        on(handler) { spy.setRemote(true, 12_000) }
        val playingSeen = await(5_000) { onMain { controller!!.isPlaying && controller!!.currentPosition >= 12_000 } }
        // Evaluated after waiting (an assertion message is built before its condition).
        assertTrue("check 2: controller sees the remote PLAYING: ${seenState()}", playingSeen)
        val seen = onMain { Triple(controller!!.isConnected, controller!!.currentTimeline.windowCount, controller!!.currentMediaItem?.entryId()) }
        val modelEntry = on(handler) { exo.currentMediaItem?.entryId() }
        log("check 2: connected=${seen.first} windows=${seen.second} entrySame=${seen.third == modelEntry} disconnects=${disconnects.get()} position=${onMain { controller!!.currentPosition }}")
        assertTrue("check 2: still connected", seen.first)
        assertEquals("check 2: no disconnection", 0, disconnects.get())
        assertEquals("check 2: timeline", 6, seen.second)
        assertEquals("check 2: current entry", modelEntry, seen.third)
        assertModelIdle("after swap")

        // Transport from the controller reaches the spy, never the model.
        onMain { controller!!.pause() }
        assertTrue(await(5_000) { onMain { !controller!!.isPlaying } })
        onMain { controller!!.seekToNext() }
        assertTrue("controller commands reach the spy: ${spy.calls}", await(5_000) { spy.calls.any { it.startsWith("seekToNext") } })
        log("check 2: spy calls from the controller ${spy.calls}")
        assertModelIdle("after controller commands")

        // Check 8: back to the local player.
        on(handler) { session.setPlayer(local) }
        assertTrue("check 8: controller sees local state", await(5_000) { onMain { !controller!!.isPlaying && controller!!.playbackState == Player.STATE_IDLE } })
        onMain { controller!!.prepare(); controller!!.play() }
        assertTrue("check 8: local plays again", await(10_000) { onMain { controller!!.isPlaying } && on(handler) { exo.isPlaying } })
        assertTrue("check 8: still connected", onMain { controller!!.isConnected })
        assertEquals("check 8: no disconnection", 0, disconnects.get())
        log("check 8: local playing again at ${on(handler) { exo.currentPosition }} ms, disconnects=${disconnects.get()}")
    }

    // --- Checks 5 and 6 ---------------------------------------------------------------------------

    @Test
    fun theIdleModelKeepsTheQueueAndNezhShuffleOrder() {
        val items = queue()
        harness(items, startIndex = 2, shuffle = true)
        on(handler) { exo.prepare() }
        assertTrue(await(10_000) { on(handler) { exo.playbackState == Player.STATE_READY } })
        val spy = on(handler) { SpyRemotePlayer(exo) }
        enterRemote(spy)
        transitions.clear()
        assertModelIdle("entering")
        fun checkOrders(step: String, expected: IntArray) {
            assertModelIdle(step)
            assertTrue("$step: shuffle order is Nezh's", on(handler) { exo.shuffleOrder is NezhShuffleOrder })
            assertEquals("$step: model order", expected.toList(), modelOrder().toList())
            assertTrue("$step: controller order (QueueSnapshot) ${controllerOrder().toList()} vs ${expected.toList()}", await(5_000) { controllerOrder().contentEquals(expected) })
            log("check 5/6 $step: order=${expected.toList()} current=${on(handler) { exo.currentMediaItemIndex }} transitions=$transitions")
        }
        var order = modelOrder()
        assertEquals("ShuffleFromCurrentTrack: current first", 2, order[0])
        checkOrders("initial", order)
        val ids = on(handler) { (0 until exo.mediaItemCount).map { exo.getMediaItemAt(it).entryId() } }
        assertEquals("entry ids unique, duplicates included", ids.size, ids.toSet().size)

        // seekTo(index, 0): as the controller moves the model to the remote track.
        val target = order[3]
        on(handler) { exo.seekTo(target, 0) }
        assertEquals(target, on(handler) { exo.currentMediaItemIndex })
        checkOrders("seekTo", order)

        // A move in the shuffle order (MOVE_ENTRY with shuffle): positions 4 → 5.
        val moved = on(handler) { (exo.shuffleOrder as NezhShuffleOrder).withMoved(4, 5) }
        on(handler) { exo.setShuffleOrder(moved) }
        order = moved.playOrderArray()
        checkOrders("setShuffleOrder(move)", order)

        // "Play next": insertion at queue index 1, playing right after position 3 (the current one).
        val inserted = entry("mp3_cbr_untagged.mp3")
        val insertAt = 1
        val after = order.indexOf(on(handler) { exo.currentMediaItemIndex })
        on(handler) {
            val shuffle = exo.shuffleOrder as NezhShuffleOrder
            shuffle.placeNextInsertionAfter(after)
            try { exo.addMediaItem(insertAt, inserted) } finally { shuffle.clearNextInsertion() }
        }
        val shifted = order.map { if (it >= insertAt) it + 1 else it }.toMutableList().apply { add(after + 1, insertAt) }
        order = shifted.toIntArray()
        checkOrders("addMediaItem(play next)", order)

        // Removal of a non-current entry.
        val current = on(handler) { exo.currentMediaItemIndex }
        val currentEntry = on(handler) { exo.currentMediaItem?.entryId() }
        val removed = (0 until on(handler) { exo.mediaItemCount }).first { it != current && it != insertAt }
        on(handler) { exo.removeMediaItems(removed, removed + 1) }
        order = order.filter { it != removed }.map { if (it > removed) it - 1 else it }.toIntArray()
        checkOrders("removeMediaItems", order)
        assertEquals("the current entry is kept", currentEntry, on(handler) { exo.currentMediaItem?.entryId() })

        // Shuffle off and on in IDLE: ShuffleFromCurrentTrack makes a new order from the current entry.
        on(handler) { exo.shuffleModeEnabled = false; exo.shuffleModeEnabled = true }
        order = modelOrder()
        assertEquals("new order starts at the current entry", on(handler) { exo.currentMediaItemIndex }, order[0])
        checkOrders("shuffle off/on", order)

        // nextMediaItemIndex in each repeat mode, from the middle and from the end of the play order.
        for (position in listOf(1, order.size - 1)) {
            on(handler) { exo.seekTo(order[position], 0) }
            for (mode in listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL)) {
                val next = on(handler) { exo.repeatMode = mode; exo.nextMediaItemIndex }
                val atEnd = position == order.size - 1
                val expected = when {
                    !atEnd -> order[position + 1]
                    mode == Player.REPEAT_MODE_ALL -> order[0]
                    else -> C.INDEX_UNSET
                }
                log("check 6 next: position=$position repeat=$mode next=$next expected=$expected")
                assertEquals("next at play position $position repeat $mode", expected, next)
            }
        }
        on(handler) { exo.repeatMode = Player.REPEAT_MODE_OFF }
        assertModelIdle("end")
        log("check 5: transitions while idle: $transitions")
        assertTrue("check 5: transitions recorded for seeks and removal", transitions.isNotEmpty())
    }

    // --- Check 7 ------------------------------------------------------------------------------------

    @Test
    fun theSwappedPositionReachesControllersWithoutTimersOfOurOwn() {
        harness(queue())
        // A remote clock running at half speed: a controller extrapolating at 1x drifts unless the
        // session sends it the player's position again on its own (Media3's periodic updates).
        val spy = on(handler) { SpyRemotePlayer(exo).also { it.setRemote(false, 10_000) } }
        enterRemote(spy)
        on(handler) { spy.setRemote(true, 10_000, clockRate = 0.5) }
        assertTrue(await(5_000) { onMain { controller!!.isPlaying } })
        var worst = 0L
        repeat(12) {
            Thread.sleep(1_000)
            val remote = on(handler) { spy.currentPosition }
            val seen = onMain { controller!!.currentPosition }
            worst = maxOf(worst, abs(seen - remote))
            log("check 7: t=${it + 1}s remote=$remote controller=$seen diff=${seen - remote}")
        }
        // Without updates the gap would reach about 6 s after 12 s at half speed.
        assertTrue("check 7: controller follows the overridden position (worst gap $worst ms)", worst < 2_500)
        // A seek asked by a controller (the designed path: the session player runs it on the receiver).
        onMain { controller!!.seekTo(4_000) }
        assertTrue("check 7: the seek reaches the swapped player: ${spy.calls}", await(3_000) { spy.calls.contains("seekTo(4000)") })
        Thread.sleep(4_000)
        val afterSeek = onMain { controller!!.currentPosition }
        val remoteAfterSeek = on(handler) { spy.currentPosition }
        log("check 7: controller seek to 4000 -> controller=$afterSeek remote=$remoteAfterSeek")
        assertTrue("check 7: controller follows after its seek ($afterSeek vs $remoteAfterSeek)", abs(afterSeek - remoteAfterSeek) < 2_500)
        // Finding, not a criterion: a backward jump the receiver reports on its own (another sender).
        on(handler) { spy.setRemote(true, 2_000, clockRate = 0.5) }
        for (second in 1..8) {
            Thread.sleep(1_000)
            log("check 7 receiver-side jump to 2000: t=${second}s controller=${onMain { controller!!.currentPosition }} remote=${on(handler) { spy.currentPosition }}")
        }
    }

    // --- Check 9 ------------------------------------------------------------------------------------

    @Test
    fun theIdleModelHoldsNeitherAudioFocusNorAWakeLock() {
        harness(queue())
        on(handler) { exo.prepare(); exo.play() }
        assertTrue(await(10_000) { on(handler) { exo.isPlaying } })
        SpikeSupport.on(handler) { } // let the player settle
        Thread.sleep(1_000)
        val focusPlaying = SpikeSupport.audioFocusEntries()
        val locksPlaying = SpikeSupport.wakeLocks()
        log("check 9 positive control while playing locally: focus=$focusPlaying wakeLocks=$locksPlaying")
        assertTrue("positive control: focus visible while playing", focusPlaying.isNotEmpty())
        assertTrue("positive control: wake lock visible while playing", locksPlaying.isNotEmpty())

        enterRemote(on(handler) { SpyRemotePlayer(exo).also { it.setRemote(true, 0) } })
        assertModelIdle("remote")
        assertTrue("check 9: focus released", await(5_000) { SpikeSupport.audioFocusEntries().isEmpty() })
        assertTrue("check 9: wake lock released", await(5_000) { SpikeSupport.wakeLocks().isEmpty() })
        log("check 9 idle model with the swapped player playing: focus=${SpikeSupport.audioFocusEntries()} wakeLocks=${SpikeSupport.wakeLocks()}")
    }
}
