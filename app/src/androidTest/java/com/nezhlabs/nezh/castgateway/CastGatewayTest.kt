package com.nezhlabs.nezh.castgateway

import android.content.ComponentName
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.fragment.app.DialogFragment
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.mediarouter.app.MediaRouteButton
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.nezhlabs.nezh.MainActivity
import com.nezhlabs.nezh.NezhApplication
import com.nezhlabs.nezh.castspike.SpikeSupport
import com.nezhlabs.nezh.playback.PlaybackService
import com.nezhlabs.nezh.playback.cast.CastModeState
import com.nezhlabs.nezh.playback.cast.CastSessionConfig
import com.nezhlabs.nezh.playback.cast.FakeDelivery
import com.nezhlabs.nezh.playback.cast.RemoteError
import com.nezhlabs.nezh.playback.cast.RemoteEvent
import com.nezhlabs.nezh.playback.cast.RemoteMeta
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The real gateway on the device, without a receiver (stage6r-b1-design.md S6): Cast is created only
 * when asked, missing Play services leave local playback alone, the native Cast button opens the
 * chooser that bounds discovery, the screen leaves nothing behind, a recreation duplicates nothing,
 * and the gateway follows the playback service being destroyed and created again.
 */
@RunWith(AndroidJUnit4::class)
class CastGatewayTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app = context.applicationContext as NezhApplication
    private val controllers = ArrayList<MediaController>()

    @Before
    fun clean() {
        SpikeSupport.log("CastGatewayTest start")
    }

    @After
    fun releaseControllers() {
        SpikeSupport.onMain {
            controllers.forEach {
                it.stop()
                it.clearMediaItems()
                it.release()
            }
        }
    }

    private fun connectController(): MediaController {
        val future = SpikeSupport.onMain { MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        return future.get(10, TimeUnit.SECONDS).also { controllers += it }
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

    private fun threads(): List<String> = Thread.getAllStackTraces().keys.filter { it.isAlive }.map { it.name }

    @Test
    fun usingNezhCreatesNothingOfCast() {
        val before = CastGateway.existing()?.contextRequested
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val c = connectController()
            playLocally(c)
            SystemClock.sleep(1_000)
            assertEquals(CastModeState.LOCAL, castState())
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        }
        assertEquals("opening Nezh and playing does not ask for Cast", before, CastGateway.existing()?.contextRequested)
        if (before == null) assertNull("no gateway made", CastGateway.existing())
        assertTrue("no Cast work threads: ${threads().filter { it.startsWith("NezhCast") }}", threads().none { it == "NezhCastInit" || it == "NezhCastIo" })
    }

    @Test
    fun withoutPlayServicesCastSaysSoAndLocalKeepsPlaying() {
        val c = connectController()
        playLocally(c)
        listOf<(android.content.Context, java.util.concurrent.Executor) -> com.google.android.gms.tasks.Task<com.google.android.gms.cast.framework.CastContext>>(
            { _, _ -> Tasks.forException(IllegalStateException("Google Play services missing")) },
            { _, _ -> throw IllegalStateException("Google Play services missing") },
        ).forEach { failing ->
            val gateway = SpikeSupport.onMain { CastGateway(context, app.castMode, failing) }
            var ran = false
            SpikeSupport.onMain { gateway.whenReady { ran = true } }
            assertTrue(SpikeSupport.await(5_000) { gateway.states.value.availability == CastGatewayState.Availability.UNAVAILABLE })
            assertFalse("nothing runs without Cast", ran)
            assertTrue(gateway.states.value.problem is GatewayProblem.Unavailable)
        }
        assertTrue("local still playing", SpikeSupport.onMain { c.isPlaying })
        assertEquals(CastModeState.LOCAL, castState())
    }

    @Test
    fun thisDeviceEitherHasCastOrSaysSo() {
        val gateway = SpikeSupport.onMain { CastGateway.of(context) }
        SpikeSupport.onMain { gateway.whenReady {} }
        assertTrue(
            "Cast neither ready nor unavailable",
            SpikeSupport.await(30_000) { gateway.states.value.availability.let { it == CastGatewayState.Availability.READY || it == CastGatewayState.Availability.UNAVAILABLE } },
        )
        val state = gateway.states.value
        Log.i("NezhCastS6", "this device: Cast ${state.availability} problem=${state.problem}")
        if (state.availability == CastGatewayState.Availability.UNAVAILABLE) assertTrue(state.problem is GatewayProblem.Unavailable)
        assertTrue("the init thread is gone", SpikeSupport.await(5_000) { threads().none { it == "NezhCastInit" } })
    }

    /** Opens «Nezh Cast» and waits for Cast; skips the test where the device has no Cast. */
    private fun openNezhCast(): Pair<ActivityScenario<NezhCastActivity>, NezhCastActivity> {
        val scenario = ActivityScenario.launch(NezhCastActivity::class.java)
        val gateway = SpikeSupport.onMain { CastGateway.of(context) }
        SpikeSupport.await(30_000) { gateway.states.value.availability.let { it == CastGatewayState.Availability.READY || it == CastGatewayState.Availability.UNAVAILABLE } }
        if (gateway.states.value.availability != CastGatewayState.Availability.READY) scenario.close()
        assumeTrue("Cast is not available on this device", gateway.states.value.availability == CastGatewayState.Availability.READY)
        return scenario to current(scenario)
    }

    private fun current(scenario: ActivityScenario<NezhCastActivity>): NezhCastActivity {
        val activity = AtomicReference<NezhCastActivity>()
        scenario.onActivity { activity.set(it) }
        return activity.get()
    }

    private fun castButton(activity: NezhCastActivity): MediaRouteButton? =
        SpikeSupport.onMain { activity.window.decorView.findViewWithTag(NezhCastActivity.CAST_BUTTON_TAG) }

    private fun chooser(activity: NezhCastActivity): DialogFragment? =
        SpikeSupport.onMain { activity.supportFragmentManager.fragments.filterIsInstance<CastGateway.VisibleChooser>().firstOrNull() }

    /** Taps the native Cast button and waits for its chooser. */
    private fun openChooser(activity: NezhCastActivity, gateway: CastGateway) {
        assertTrue("the Cast button is shown", SpikeSupport.await(5_000) { castButton(activity) != null })
        castButton(activity)!!.let { button -> SpikeSupport.onMain { button.performClick() } }
        assertTrue("chooser shown", SpikeSupport.await(5_000) { gateway.states.value.chooserVisible })
    }

    private fun closeChooser(activity: NezhCastActivity, gateway: CastGateway) {
        chooser(activity)!!.let { dialog -> SpikeSupport.onMain { dialog.dismiss() } }
        assertTrue("chooser gone", SpikeSupport.await(5_000) { !gateway.states.value.chooserVisible })
    }

    /** This app's scheduled jobs and alarms (`dumpsys`), counted. */
    private fun jobsAndAlarms(): Pair<Int, Int> {
        val jobs = SpikeSupport.shell("dumpsys jobscheduler").lines().count { context.packageName in it && "JOB #" in it }
        val alarms = SpikeSupport.shell("dumpsys alarm").lines().count { context.packageName in it && ("RTC" in it || "ELAPSED" in it) }
        return jobs to alarms
    }

    @Test
    fun theCastButtonOpensTheNativeChooserAndDiscoveryLastsOnlyWhileItIsShown() {
        val (scenario, activity) = openNezhCast()
        val gateway = CastGateway.of(context)
        scenario.use {
            assertFalse(gateway.states.value.chooserVisible)
            openChooser(activity, gateway)
            closeChooser(activity, gateway)
        }
        assertFalse(gateway.states.value.chooserVisible)
    }

    @Test
    fun closingNezhCastLeavesNoWakeLockJobAlarmOrThread() {
        val before = jobsAndAlarms()
        val (scenario, activity) = openNezhCast()
        val gateway = CastGateway.of(context)
        scenario.use {
            openChooser(activity, gateway)
            closeChooser(activity, gateway)
        }
        SystemClock.sleep(2_000)
        assertEquals("no wake lock held by Nezh", emptyList<String>(), SpikeSupport.wakeLocks())
        val after = jobsAndAlarms()
        assertTrue("no new job: before=${before.first} after=${after.first}", after.first <= before.first)
        assertTrue("no new alarm: before=${before.second} after=${after.second}", after.second <= before.second)
        assertTrue("no Cast thread of Nezh's: ${threads().filter { it.startsWith("NezhCast") }}", threads().none { it.startsWith("NezhCast") })
        assertEquals(CastModeState.LOCAL, castState() ?: CastModeState.LOCAL)
    }

    @Test
    fun recreatingNezhCastKeepsOneGatewayAndTheChooser() {
        val (scenario, first) = openNezhCast()
        val gateway = CastGateway.of(context)
        scenario.use {
            openChooser(first, gateway)
            scenario.recreate()
            val second = current(scenario)
            assertTrue("a new screen", second !== first)
            assertTrue("the same gateway", CastGateway.existing() === gateway)
            assertEquals(CastGatewayState.Availability.READY, gateway.states.value.availability)
            // The chooser comes back with the screen, once, and is still the observed one.
            assertTrue("chooser restored", SpikeSupport.await(5_000) { chooser(second) != null && gateway.states.value.chooserVisible })
            assertEquals(1, SpikeSupport.onMain { second.supportFragmentManager.fragments.count { it is DialogFragment } })
            closeChooser(second, gateway)
            assertTrue("the Cast button is back", castButton(second) != null)
        }
        assertFalse(gateway.states.value.chooserVisible)
    }

    @Test
    fun askingForCastAgainStartsItOnce() {
        val loads = AtomicInteger()
        val pending = TaskCompletionSource<com.google.android.gms.cast.framework.CastContext>()
        val gateway = SpikeSupport.onMain {
            CastGateway(context, app.castMode) { _, _ -> loads.incrementAndGet(); pending.task }
        }
        // Every «Nezh Cast» screen created (rotations included) asks again.
        SpikeSupport.onMain {
            repeat(3) { gateway.requestCast() }
            gateway.whenReady {}
        }
        assertEquals(1, loads.get())
        assertEquals(CastGatewayState.Availability.STARTING, gateway.states.value.availability)
        SpikeSupport.onMain { pending.setException(IllegalStateException("test")) }
        assertTrue(SpikeSupport.await(5_000) { gateway.states.value.availability == CastGatewayState.Availability.UNAVAILABLE })
        SpikeSupport.onMain { gateway.requestCast() }
        assertEquals("unavailable stays so in this process", 1, loads.get())
    }

    @Test
    fun theSharedCastOptionsSuitNezhCast() {
        val gateway = SpikeSupport.onMain { CastGateway.of(context) }
        SpikeSupport.onMain { gateway.requestCast() }
        SpikeSupport.await(30_000) { gateway.states.value.availability.let { it == CastGatewayState.Availability.READY || it == CastGatewayState.Availability.UNAVAILABLE } }
        val problem = gateway.states.value.problem
        assertFalse("options: $problem", problem is GatewayProblem.IncompatibleOptions)
    }

    /** The SDK side, recorded. */
    private class RecordingSdk : CastSdk {
        override fun endIfCurrent(): Boolean = false
        override fun setVolume(level: Double) = Unit
        override fun setMuted(muted: Boolean) = Unit
        val calls = CopyOnWriteArrayList<String>()
        override fun load(contentId: String, url: String, mime: String, meta: RemoteMeta, startMs: Long, autoplay: Boolean, onResult: (Boolean, Int, RemoteError?) -> Unit) {
            calls += "load"
        }
        override fun play(onResult: (Boolean, Int) -> Unit) { calls += "play" }
        override fun pause(onResult: (Boolean, Int) -> Unit) { calls += "pause" }
        override fun seek(positionMs: Long, onResult: (Boolean, Int) -> Unit) { calls += "seek" }
        override fun requestStatus(onResult: (Boolean, Int) -> Unit) { calls += "requestStatus" }
        override fun stop() { calls += "stop" }
        override fun endSession(stopReceiverApp: Boolean) { calls += "end $stopReceiverApp" }
    }

    @Test
    fun theGatewayFollowsTheServiceBeingDestroyedAndCreatedAgain() {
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
        val sdk = RecordingSdk()
        val c = connectController()
        SpikeSupport.onMain { c.clearMediaItems() }
        // A session with the service alive: the controller enters remote mode (empty queue: idle).
        SpikeSupport.onMain { core.onSessionStarting() }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
        SpikeSupport.onMain { core.onSessionStarted(sdk) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.REMOTE_IDLE })
        // The service is destroyed: its controller ends the session through the gateway.
        SpikeSupport.onMain {
            controllers.forEach { it.release() }
            controllers.clear()
            context.stopService(Intent(context, PlaybackService::class.java))
        }
        assertTrue("service gone", SpikeSupport.await(10_000) { castState() == null })
        assertTrue("the session was ended: ${sdk.calls}", SpikeSupport.await(5_000) { "end true" in sdk.calls })
        SpikeSupport.onMain { core.onSessionEnded(0) }
        // Without a service, a new session is refused and reported.
        SpikeSupport.onMain { core.onSessionStarting() }
        assertEquals(GatewayProblem.PlayerNotRunning, core.problem)
        // A new service: sessions reach it again.
        connectController()
        assertTrue(SpikeSupport.await(10_000) { castState() == CastModeState.LOCAL })
        SpikeSupport.onMain { core.onSessionStarting() }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
        SpikeSupport.onMain { core.onSessionStartFailed(2005) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.LOCAL })
        assertEquals(Player.STATE_IDLE, SpikeSupport.onMain { controllers.last().playbackState })
    }

    @Test
    fun aConnectionCancelledBeforeItStartsGoesBackToLocalAndTheNextOneWorks() {
        // D6 (S7.1 A9): the SDK ends a session that never started (2154, no onSessionStarted).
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
        SpikeSupport.onMain { c.clearMediaItems() }
        SpikeSupport.onMain { core.onSessionStarting() }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
        SpikeSupport.onMain { core.onSessionEnded(2154) }
        assertTrue("back to local: ${castState()}", SpikeSupport.await(5_000) { castState() == CastModeState.LOCAL })
        // The next connection starts from a clean state and reaches remote mode.
        val sdk = RecordingSdk()
        SpikeSupport.onMain { core.onSessionStarting() }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
        SpikeSupport.onMain { core.onSessionStarted(sdk) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.REMOTE_IDLE })
        SpikeSupport.onMain { core.onSessionEnded(2161) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.LOCAL })
        assertEquals(Player.STATE_IDLE, SpikeSupport.onMain { c.playbackState })
    }

    @Test
    fun aStopWhileTheSessionStartsGoesBackToLocalAndALateStartIsEndedNotLoaded() {
        // D7 (S7.1): «Stop casting» while CONNECTING, then the SDK still completes that start.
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
        val attemptA = Any()
        SpikeSupport.onMain { core.onSessionStarting(attemptA) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
        assertTrue("the gateway ends the SDK session", SpikeSupport.onMain { core.stopCasting() })
        assertTrue("back to local: ${castState()}", SpikeSupport.await(5_000) { castState() == CastModeState.LOCAL })
        assertTrue("local was never stopped", SpikeSupport.onMain { c.isPlaying })
        // The SDK completes the cancelled start: ended, never a session (castState() runs after the delivery).
        val sdkA = RecordingSdk()
        SpikeSupport.onMain { core.onSessionStarted(sdkA, attemptA) }
        assertEquals(CastModeState.LOCAL, castState())
        assertEquals("ended, nothing loaded or played", listOf("end true"), sdkA.calls.toList())
        assertTrue("local still the only playback", SpikeSupport.onMain { c.isPlaying })
        // The next connection: A's late end does not touch it, and it enters remote mode normally.
        val attemptB = Any()
        val sdkB = RecordingSdk()
        SpikeSupport.onMain { core.onSessionStarting(attemptB) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
        SpikeSupport.onMain { core.onSessionEnded(2154, attemptA) }
        assertEquals(CastModeState.CONNECTING, castState())
        SpikeSupport.onMain { core.onSessionStarted(sdkB, attemptB) }
        assertTrue("B loads: ${sdkB.calls}", SpikeSupport.await(10_000) { "load" in sdkB.calls })
        assertFalse("local stopped for B", SpikeSupport.onMain { c.isPlaying })
        assertEquals(listOf("end true"), sdkA.calls.toList())
        SpikeSupport.onMain { core.onSessionEnded(2161, attemptB) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.LOCAL })
    }

    @Test
    fun lateCallbacksOfTwoStoppedSessionsNeverReachTheNextConnection() {
        // D7 audit: A and B stopped while starting; A's start arrives while C is CONNECTING.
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
        val attemptA = Any()
        val attemptB = Any()
        listOf(attemptA, attemptB).forEach { attempt ->
            SpikeSupport.onMain { core.onSessionStarting(attempt) }
            assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
            assertTrue(SpikeSupport.onMain { core.stopCasting() })
            assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.LOCAL })
        }
        val attemptC = Any()
        SpikeSupport.onMain { core.onSessionStarting(attemptC) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.CONNECTING })
        // A's late start while C connects: ended, not adopted (castState() runs after the delivery).
        val sdkA = RecordingSdk()
        SpikeSupport.onMain { core.onSessionStarted(sdkA, attemptA) }
        assertEquals(CastModeState.CONNECTING, castState())
        assertEquals("A ended, nothing loaded on it", listOf("end true"), sdkA.calls.toList())
        assertTrue("local untouched while C connects", SpikeSupport.onMain { c.isPlaying })
        // C starts and loads on its own session; then B's and A's late ends do not end it.
        val sdkC = RecordingSdk()
        SpikeSupport.onMain { core.onSessionStarted(sdkC, attemptC) }
        assertTrue("C loads: ${sdkC.calls}", SpikeSupport.await(10_000) { "load" in sdkC.calls })
        val remote = castState()
        SpikeSupport.onMain {
            core.onSessionEnded(2161, attemptB)
            core.onSessionEnded(2161, attemptA)
        }
        assertEquals("C still remote", remote, castState())
        assertFalse("no local playback beside C", SpikeSupport.onMain { c.isPlaying })
        assertEquals(listOf("end true"), sdkA.calls.toList())
        SpikeSupport.onMain { core.onSessionEnded(2161, attemptC) }
        assertTrue(SpikeSupport.await(5_000) { castState() == CastModeState.LOCAL })
    }
}
