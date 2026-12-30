package com.nezhlabs.nezh.playback.cast

import android.content.ComponentName
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.NezhApplication
import com.nezhlabs.nezh.castspike.SpikeSupport
import com.nezhlabs.nezh.playback.PlaybackService
import com.nezhlabs.nezh.playback.PlaybackSessionStore
import com.nezhlabs.nezh.playback.entryId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The real PlaybackService, a trusted MediaController (as Nezh's UI) and the cast mode hub. Every
 * test watches the no-simultaneous-audio invariant: the local player must never play while the
 * controller is in remote mode.
 */
internal abstract class RemoteModeHarness {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val context = instrumentation.targetContext
    protected val app = context.applicationContext as NezhApplication
    protected val hub: CastModeHub get() = app.castMode
    protected lateinit var c: MediaController
    protected val violations = CopyOnWriteArrayList<String>()

    /** The custom actions the service sent to this (Nezh-trusted) controller, in order (D8 notice). */
    protected val sessionEvents = CopyOnWriteArrayList<String>()

    /**
     * Returns once the service answered a request sent now: whatever it sent this controller before
     * (on its player thread) has arrived by then. For "nothing was sent" checks, without sleeping.
     */
    protected fun sessionBarrier() {
        onMain { c.sendCustomCommand(PlaybackService.GET_ERROR_COMMAND, Bundle.EMPTY) }.get(10, TimeUnit.SECONDS)
    }
    private var watch: Player.Listener? = null

    @Before
    fun connectController() {
        val future = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java)))
                .setListener(object : MediaController.Listener {
                    override fun onCustomCommand(controller: MediaController, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                        sessionEvents += command.customAction
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                })
                .buildAsync()
        }
        c = future.get(10, TimeUnit.SECONDS)
        onMain {
            c.stop()
            c.clearMediaItems()
        }
        val controller = onPlayer { it }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                // On the player thread, where the controller lives: both are read at the same moment.
                if ((player.isPlaying || player.playWhenReady) && controller.isRemote) violations += "local player playing in ${controller.state}"
            }
        }
        watch = listener
        onPlayer { it.localPlayer.addListener(listener) }
    }

    @After
    fun releaseController() {
        if (onPlayer { it.isRemote }) {
            hub.stopCasting()
            await("back to local after the test", 10_000) { onPlayer { it.state } == CastModeState.LOCAL }
        }
        watch?.let { listener -> onPlayer { it.localPlayer.removeListener(listener) } }
        onMain {
            c.stop()
            c.clearMediaItems()
            c.release()
        }
        assertEquals("the local player played in remote mode", emptyList<String>(), violations.toList())
    }

    protected fun <T> onMain(block: () -> T): T = SpikeSupport.onMain(block)

    /**
     * Returns once everything the controller's thread had scheduled within [delayMs] from now has run
     * (a delayed barrier on its own looper: delayed messages run in time order). For "this window did
     * not fire" checks without sleeping blindly.
     */
    protected fun afterControllerDelay(delayMs: Long) {
        val looper = onPlayer { checkNotNull(android.os.Looper.myLooper()) }
        val done = CountDownLatch(1)
        android.os.Handler(looper).postDelayed({ done.countDown() }, delayMs)
        assertTrue("the controller's thread", done.await(delayMs + 10_000, TimeUnit.MILLISECONDS))
    }

    /** Runs [block] on the playback thread with the controller and returns its result. */
    protected fun <T> onPlayer(block: (CastModeController) -> T): T {
        val result = AtomicReference<Result<T>>()
        val done = CountDownLatch(1)
        check(hub.post { result.set(runCatching { block(it) }); done.countDown() }) { "no playback service" }
        check(done.await(10, TimeUnit.SECONDS)) { "the playback thread did not answer" }
        return result.get().getOrThrow()
    }

    protected fun await(what: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(20)
        }
        assertTrue("timed out: $what", condition())
    }

    protected fun awaitState(state: CastModeState, timeoutMs: Long = 5_000) =
        await("cast state $state (is ${onPlayer { it.state }})", timeoutMs) { onPlayer { it.state } == state }

    protected fun entry(name: String): MediaItem = SpikeSupport.entry(name)

    protected val names = listOf("mp3_cbr_tagged.mp3", "mp3_cbr_untagged.mp3", "mp3_vbr_xing.mp3", "mp3_partial_tags.mp3")

    /** A queue of [count] entries, playing locally from [index] at [positionMs]. */
    protected fun playLocally(count: Int = 3, index: Int = 0, positionMs: Long = 0, play: Boolean = true) {
        onMain {
            c.setMediaItems(names.take(count).map(::entry), index, positionMs)
            c.prepare()
            c.playWhenReady = play
        }
        await("local playback") { onMain { c.playbackState == Player.STATE_READY && c.isPlaying == play } }
    }

    /** The entry id the session shows at [index]. */
    protected fun entryAt(index: Int): String = onMain { checkNotNull(c.getMediaItemAt(index).entryId()) }

    protected fun currentEntry(): String? = onMain { c.currentMediaItem?.entryId() }

    /** The model (local player) as the controller sees it. */
    protected data class Local(val index: Int, val positionMs: Long, val playWhenReady: Boolean, val state: Int)

    protected fun local(): Local = onPlayer {
        val p = it.localPlayer
        Local(p.currentMediaItemIndex, p.currentPosition, p.playWhenReady, p.playbackState)
    }

    /** What the store has saved, read after every save asked for before. */
    protected fun saved(): PlaybackSessionStore.Restored? {
        val result = AtomicReference<PlaybackSessionStore.Restored?>()
        val done = CountDownLatch(1)
        app.playbackSession.load { result.set(it); done.countDown() }
        check(done.await(10, TimeUnit.SECONDS))
        return result.get()
    }
}
