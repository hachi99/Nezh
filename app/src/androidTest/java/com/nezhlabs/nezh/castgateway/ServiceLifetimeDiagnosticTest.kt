package com.nezhlabs.nezh.castgateway

import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.NezhApplication
import com.nezhlabs.nezh.castspike.SpikeSupport
import com.nezhlabs.nezh.playback.PlaybackService
import com.nezhlabs.nezh.playback.PlaybackServiceControl
import com.nezhlabs.nezh.playback.cast.CastModeState
import com.nezhlabs.nezh.playback.cast.CastSessionConfig
import com.nezhlabs.nezh.playback.cast.FakeDelivery
import com.nezhlabs.nezh.playback.cast.RemoteError
import com.nezhlabs.nezh.playback.cast.RemoteEvent
import com.nezhlabs.nezh.playback.cast.RemoteMeta
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Diagnostic (S7, 2026-12-20, service lifetime): after the last controller is released and
 * `stopService` is called, does PlaybackService stop? Compared after local playback only, and after
 * a remote session that ends involuntarily, stopped at once or after the notification settles.
 * Each case logs "NezhServiceDiag" with what it measured.
 */
@RunWith(AndroidJUnit4::class)
@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)
class ServiceLifetimeDiagnosticTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = context.applicationContext as NezhApplication

    private fun connectController(): MediaController {
        val future = SpikeSupport.onMain { MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        return future.get(10, TimeUnit.SECONDS)
    }

    private fun playLocally(c: MediaController) {
        SpikeSupport.onMain {
            c.setMediaItems(listOf(SpikeSupport.entry("mp3_cbr_tagged.mp3"), SpikeSupport.entry("mp3_cbr_untagged.mp3")))
            c.prepare()
            c.play()
        }
        assertTrue("local playback", SpikeSupport.await(10_000) { SpikeSupport.onMain { c.isPlaying } })
    }

    private fun castState(): CastModeState? {
        val result = AtomicReference<CastModeState>()
        val done = CountDownLatch(1)
        if (!app.castMode.post { result.set(it.state); done.countDown() }) return null
        check(done.await(10, TimeUnit.SECONDS))
        return result.get()
    }

    private class SilentSdk : CastSdk {
        override fun endIfCurrent(): Boolean = false
        override fun setVolume(level: Double) = Unit
        override fun setMuted(muted: Boolean) = Unit
        override fun load(contentId: String, url: String, mime: String, meta: RemoteMeta, startMs: Long, autoplay: Boolean, onResult: (Boolean, Int, RemoteError?) -> Unit) = Unit
        override fun play(onResult: (Boolean, Int) -> Unit) = Unit
        override fun pause(onResult: (Boolean, Int) -> Unit) = Unit
        override fun seek(positionMs: Long, onResult: (Boolean, Int) -> Unit) = Unit
        override fun requestStatus(onResult: (Boolean, Int) -> Unit) = Unit
        override fun stop() = Unit
        override fun endSession(stopReceiverApp: Boolean) = Unit
    }

    /** Releases [c], asks the service to stop, and reports whether it stopped within 10 s. */
    private fun releaseAndStop(case: String, c: MediaController) {
        SpikeSupport.onMain { c.release() }
        val start = SystemClock.elapsedRealtime()
        val stopped = PlaybackServiceControl.stop(context)
        SpikeSupport.log("NezhServiceDiag $case stopped=$stopped afterMs=${SystemClock.elapsedRealtime() - start}")
        assertTrue("$case: PlaybackService still running 10 s after release + stopService", stopped)
    }

    @Test
    fun a_localPlaybackPausedThenStopped() {
        val c = connectController()
        playLocally(c)
        SpikeSupport.onMain { c.pause() }
        assertTrue(SpikeSupport.await(5_000) { !SpikeSupport.onMain { c.isPlaying } })
        releaseAndStop("local-paused", c)
    }

    private fun remoteEndedInvoluntarily(settleMs: Long, case: String) {
        val main = Handler(Looper.getMainLooper())
        val core = SpikeSupport.onMain {
            GatewayCore(
                hub = object : RemoteHub {
                    override fun connect(config: CastSessionConfig) = app.castMode.connect(config)
                    override fun deliver(event: RemoteEvent) = app.castMode.deliver(event)
                    override fun stopCasting() = app.castMode.stopCasting()
                },
                configFor = { link -> CastSessionConfig(link, FakeDelivery(), 20_000, 5_000, 300, SystemClock::elapsedRealtime) },
                clock = SystemClock::elapsedRealtime,
                post = { main.post(it) },
            )
        }
        val c = connectController()
        playLocally(c)
        val attempt = Any()
        SpikeSupport.onMain { core.onSessionStarting(attempt) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
        SpikeSupport.onMain { core.onSessionStarted(SilentSdk(), attempt) }
        assertTrue(SpikeSupport.await(5_000) { castState()?.let { it != CastModeState.CONNECTING && it != CastModeState.LOCAL } == true })
        SpikeSupport.onMain { core.onSessionEnded(2161, attempt) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.LOCAL })
        if (settleMs > 0) SystemClock.sleep(settleMs)
        releaseAndStop(case, c)
    }

    @Test
    fun b_remoteEndedInvoluntarilyThenStoppedAtOnce() = remoteEndedInvoluntarily(0, "remote-ended-at-once")

    @Test
    fun c_remoteEndedInvoluntarilyThenStoppedAfterTheNotificationSettles() = remoteEndedInvoluntarily(2_000, "remote-ended-settled")

    /**
     * Opt-in only (`-e nezhDiag crash`): it may crash the process on purpose. Media3 calls
     * startForegroundService and then startForeground on the main thread; a stopService from another
     * thread (as PlaybackSessionIsolation does) may land between them. Toggles play/pause on the main
     * thread (each change asks for a foreground notification while playing) while this thread stops
     * the service, for at most 20 s. A crash ("did not then call Service.startForeground()") shows the
     * window; no crash shows nothing.
     */
    @Test
    fun d_stopServiceFromAnotherThreadWhileTheNotificationGoesForeground() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("nezhDiag") == "crash")
        val c = connectController()
        playLocally(c)
        val end = SystemClock.elapsedRealtime() + 20_000
        var rounds = 0
        while (SystemClock.elapsedRealtime() < end) {
            SpikeSupport.onMain { if (c.isConnected) { if (c.isPlaying) c.pause() else c.play() } }
            context.stopService(android.content.Intent(context, PlaybackService::class.java))
            rounds++
        }
        SpikeSupport.log("NezhServiceDiag crash-window rounds=$rounds no crash")
        SpikeSupport.onMain { c.release() }
    }

    /**
     * Opt-in pair (`-e nezhDiag leak`): [e_leaveAControllerBound] keeps a controller bound on purpose, so
     * PlaybackSessionIsolation cannot stop the service before [f_runsAfterTheLeakedController]: the run
     * must report "PlaybackService not isolated" there (a test-mechanism failure), not pass silently.
     */
    @Test
    fun e_leaveAControllerBound() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("nezhDiag") == "leak")
        leaked = connectController()
        SpikeSupport.log("NezhServiceDiag leak: controller left bound")
    }

    @Test
    fun f_runsAfterTheLeakedController() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("nezhDiag") == "leak")
        SpikeSupport.log("NezhServiceDiag leak: next test ran; running=${PlaybackServiceControl.isRunning(context)}")
        SpikeSupport.onMain { leaked?.release() }
        leaked = null
    }

    private companion object {
        /** The controller [e_leaveAControllerBound] leaves bound (opt-in diagnostic only). */
        var leaked: MediaController? = null
    }
}
