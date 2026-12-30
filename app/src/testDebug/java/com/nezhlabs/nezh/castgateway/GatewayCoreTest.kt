package com.nezhlabs.nezh.castgateway

import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaStatus
import com.nezhlabs.nezh.playback.cast.CastLink
import com.nezhlabs.nezh.playback.cast.CommandKind
import com.nezhlabs.nezh.playback.cast.CommandOutcome
import com.nezhlabs.nezh.playback.cast.CommandResult
import com.nezhlabs.nezh.playback.cast.RequestStatus
import com.nezhlabs.nezh.playback.cast.SessionEndReason
import com.nezhlabs.nezh.playback.cast.CastSessionConfig
import com.nezhlabs.nezh.playback.cast.DeliveryPort
import com.nezhlabs.nezh.playback.cast.DeliveryResult
import com.nezhlabs.nezh.playback.cast.EndSession
import com.nezhlabs.nezh.playback.cast.HttpOutcome
import com.nezhlabs.nezh.playback.cast.Load
import com.nezhlabs.nezh.playback.cast.LoadResult
import com.nezhlabs.nezh.playback.cast.MediaFailed
import com.nezhlabs.nezh.playback.cast.Pause
import com.nezhlabs.nezh.playback.cast.Play
import com.nezhlabs.nezh.playback.cast.VolumeChanged
import com.nezhlabs.nezh.playback.cast.SetVolume
import com.nezhlabs.nezh.playback.cast.SetMuted
import com.nezhlabs.nezh.playback.cast.RemoteVolume
import com.nezhlabs.nezh.playback.cast.ReceiverState
import com.nezhlabs.nezh.playback.cast.RemoteContentId
import com.nezhlabs.nezh.playback.cast.RemoteError
import com.nezhlabs.nezh.playback.cast.RemoteEvent
import com.nezhlabs.nezh.playback.cast.RemoteMeta
import com.nezhlabs.nezh.playback.cast.Seek
import com.nezhlabs.nezh.playback.cast.SessionEnded
import com.nezhlabs.nezh.playback.cast.SessionResumed
import com.nezhlabs.nezh.playback.cast.SessionStartFailed
import com.nezhlabs.nezh.playback.cast.SessionStarted
import com.nezhlabs.nezh.playback.cast.SessionSuspended
import com.nezhlabs.nezh.playback.cast.Status
import com.nezhlabs.nezh.playback.cast.StopMedia
import androidx.media3.common.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gateway's translation and session numbering, with the SDK and the service replaced (S6). */
class GatewayCoreTest {
    private val events = ArrayList<RemoteEvent>()
    private var serviceAttached = true
    private var connects = 0
    private var stops = 0

    private val hub = object : RemoteHub {
        override fun connect(config: CastSessionConfig): Boolean {
            connects++
            return serviceAttached
        }
        override fun deliver(event: RemoteEvent): Boolean {
            if (serviceAttached) events += event
            return serviceAttached
        }
        override fun stopCasting(): Boolean {
            stops++
            return serviceAttached
        }
    }

    private val noDelivery = object : DeliveryPort {
        override fun prepare(gen: Long, seq: Long, entry: MediaItem, onResult: (DeliveryResult) -> Unit) = Unit
        override fun httpOutcome(seq: Long) = HttpOutcome.NO_REQUEST
        override fun stopAll() = Unit
    }

    private val core = GatewayCore(
        hub = hub,
        configFor = { link: CastLink -> CastSessionConfig(link, noDelivery, 20_000, 5_000, 300, clock = { 0L }) },
        clock = { 1_234L },
        post = { it.run() },
    )

    private class FakeSdk : CastSdk {
        val calls = ArrayList<String>()
        val metas = ArrayList<RemoteMeta>()
        var loadResult: Triple<Boolean, Int, RemoteError?> = Triple(true, 0, null)
        override fun load(contentId: String, url: String, mime: String, meta: RemoteMeta, startMs: Long, autoplay: Boolean, onResult: (Boolean, Int, RemoteError?) -> Unit) {
            calls += "load $contentId $url $mime $startMs $autoplay"
            metas += meta
            onResult(loadResult.first, loadResult.second, loadResult.third)
        }
        /** The media commands' answers, held until a test gives them (in the order sent). */
        val answers = ArrayList<(Boolean, Int) -> Unit>()
        override fun play(onResult: (Boolean, Int) -> Unit) { calls += "play"; answers += onResult }
        override fun pause(onResult: (Boolean, Int) -> Unit) { calls += "pause"; answers += onResult }
        override fun seek(positionMs: Long, onResult: (Boolean, Int) -> Unit) { calls += "seek $positionMs"; answers += onResult }
        override fun requestStatus(onResult: (Boolean, Int) -> Unit) { calls += "requestStatus"; answers += onResult }
        override fun stop() { calls += "stop" }
        override fun endSession(stopReceiverApp: Boolean) { calls += "end $stopReceiverApp" }
        /** 2A: whether the SDK still holds this session as current (the real one asks the SessionManager). */
        var current = true
        override fun endIfCurrent(): Boolean { calls += "endIfCurrent $current"; return current }
        override fun setVolume(level: Double) { calls += "volume $level" }
        override fun setMuted(muted: Boolean) { calls += "muted $muted" }
    }

    private val sdk = FakeSdk()
    private val contentId = RemoteContentId("e1", 3).value

    private fun started(): Long {
        core.onSessionStarting()
        core.onSessionStarted(sdk)
        return checkNotNull(core.liveGen)
    }

    @Test
    fun aChosenRouteConnectsTheServiceAndAStartedSessionGetsANewGen() {
        val gen = started()
        assertEquals(1, connects)
        assertEquals(listOf(SessionStarted(gen)), events)
        core.onSessionEnded(0)
        val next = started()
        assertTrue("a new session, a newer gen", next > gen)
    }

    @Test
    fun withoutThePlaybackServiceTheSessionIsEnded() {
        serviceAttached = false
        core.onSessionStarting()
        assertEquals(GatewayProblem.PlayerNotRunning, core.problem)
        core.onSessionStarted(sdk)
        assertEquals(listOf("end true"), sdk.calls)
    }

    @Test
    fun aFailedStartIsReported() {
        core.onSessionStarting()
        core.onSessionStartFailed(2005)
        assertTrue(events.single() is SessionStartFailed)
        assertNull(core.liveGen)
        assertEquals(GatewayProblem.StartFailed(2005), core.problem)
    }

    @Test
    fun aSessionThatEndsBeforeItStartedIsReportedAsAFailedStart() {
        // D6 (S7.1 A9): a connection cancelled before it starts ends (2154) without onSessionStarted.
        core.onSessionStarting()
        core.onSessionEnded(2154)
        assertEquals(2154, (events.single() as SessionStartFailed).code)
        assertNull(core.liveGen)
    }

    @Test
    fun anEndWithoutAPendingStartReportsNothing() {
        // No route was chosen: nothing to tell the controller.
        core.onSessionEnded(2154)
        assertTrue(events.isEmpty())
        // A failed start is reported once; a later end of that attempt adds nothing.
        core.onSessionStarting()
        core.onSessionStartFailed(2005)
        core.onSessionEnded(2005)
        assertEquals(1, events.size)
    }

    @Test
    fun aStartedSessionThatEndsIsAnEndNotAFailedStart() {
        val gen = started()
        core.onSessionEnded(2161)
        assertEquals(SessionEnded(gen, 2161, null), events.last())
        assertTrue(events.none { it is SessionStartFailed })
    }

    // --- D7: «Stop casting» while a session starts (the attempts are the SDK's session objects) ---

    private val attemptA = Any()
    private val attemptB = Any()

    @Test
    fun aStopWhileStartingGoesBackToLocalAndTheGatewayEndsTheSession() {
        core.onSessionStarting(attemptA)
        assertTrue("the gateway ends the SDK session itself", core.stopCasting())
        assertEquals("not sent to the controller's stop, which ignores CONNECTING", 0, stops)
        // The controller leaves CONNECTING at once, without waiting for an SDK callback.
        assertTrue(events.single() is SessionStartFailed)
        assertNull(core.liveGen)
        assertTrue("nothing reached the receiver", sdk.calls.isEmpty())
    }

    @Test
    fun aStopWithoutAPendingStartIsTheControllersAsBefore() {
        started()
        assertTrue(events.none { it is SessionStartFailed })
        assertEquals(false, core.stopCasting())
        assertEquals(1, stops)
        assertTrue(events.none { it is SessionStartFailed })
    }

    @Test
    fun aCancelledStartThatTheSdkEndsBeforeItStartedReportsNothingMore() {
        core.onSessionStarting(attemptA)
        core.stopCasting()
        assertTrue("reported at the stop, not at the SDK's end", events.single() is SessionStartFailed)
        core.onSessionEnded(2154, attemptA)
        assertEquals("the cancel only", 1, events.size)
        assertNull(core.liveGen)
    }

    @Test
    fun aCancelledStartThatTheSdkStillCompletesIsEndedAndNeverDelivered() {
        core.onSessionStarting(attemptA)
        core.stopCasting()
        core.onSessionStarted(sdk, attemptA)
        assertEquals("ended at once, nothing loaded or played", listOf("end true"), sdk.calls)
        assertTrue("not a session for the controller", events.none { it is SessionStarted })
        assertNull(core.liveGen)
        // Nothing of it reaches the controller: statuses, commands, its end.
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 0, 0, 1.0)
        core.send(Play(1))
        core.onSessionEnded(2161, attemptA)
        assertEquals(listOf("end true"), sdk.calls)
        assertEquals("the cancel only", 1, events.size)
    }

    @Test
    fun lateCallbacksOfACancelledStartDoNotTouchTheNextConnection() {
        core.onSessionStarting(attemptA)
        core.stopCasting()
        core.onSessionStarting(attemptB)
        // A's late callbacks while B starts: A is ended, B keeps waiting.
        val sdkA = FakeSdk()
        core.onSessionStarted(sdkA, attemptA)
        core.onSessionStartFailed(2005, attemptA)
        core.onSessionEnded(2154, attemptA)
        assertEquals(listOf("end true"), sdkA.calls)
        assertEquals("the cancel only: B is not failed", 1, events.size)
        assertNull(core.problem)
        // B starts and works normally.
        core.onSessionStarted(sdk, attemptB)
        val gen = checkNotNull(core.liveGen)
        assertEquals(SessionStarted(gen), events.last())
        // A's late end while B is live: B stays live and reachable.
        core.onSessionEnded(2161, attemptA)
        assertEquals(gen, core.liveGen)
        core.send(Play(gen))
        assertEquals(listOf("play"), sdk.calls)
        assertTrue(events.none { it is SessionEnded })
        // B's own end is reported.
        core.onSessionEnded(2161, attemptB)
        assertEquals(SessionEnded(gen, 2161, null), events.last())
    }

    // --- D7 audit: several stopped sessions with callbacks still due (no SDK ordering assumed) ---

    private val attemptC = Any()

    private fun startAndStop(attempt: Any) {
        core.onSessionStarting(attempt)
        assertTrue(core.stopCasting())
    }

    @Test
    fun aLateStartOfAnEarlierStoppedSessionIsEndedAfterAnotherStop() {
        startAndStop(attemptA)
        startAndStop(attemptB)
        val sdkA = FakeSdk()
        core.onSessionStarted(sdkA, attemptA)
        assertEquals("A is still a stopped session: ended", listOf("end true"), sdkA.calls)
        assertTrue("never a session for the controller", events.none { it is SessionStarted })
        assertNull(core.liveGen)
        core.onSessionStartFailed(2005, attemptA)
        core.onSessionEnded(2161, attemptA)
        core.onSessionEnded(2161, attemptB)
        assertEquals("the two stops only", 2, events.size)
        assertNull(core.problem)
    }

    @Test
    fun lateCallbacksOfTwoStoppedSessionsDoNotTouchAConnectionThatIsStarting() {
        startAndStop(attemptA)
        startAndStop(attemptB)
        core.onSessionStarting(attemptC)
        val sdkA = FakeSdk()
        val sdkB = FakeSdk()
        core.onSessionStarted(sdkA, attemptA)
        core.onSessionStarted(sdkB, attemptB)
        core.onSessionStartFailed(2005, attemptA)
        core.onSessionEnded(2154, attemptB)
        assertEquals(listOf("end true"), sdkA.calls)
        assertEquals(listOf("end true"), sdkB.calls)
        assertEquals("C is neither started nor failed", 2, events.size)
        // C still has its pending start: its own end before starting is reported (D6), once.
        core.onSessionEnded(2154, attemptC)
        assertEquals(SessionStartFailed(0, 2154), events.last())
        assertEquals(3, events.size)
    }

    @Test
    fun lateCallbacksOfTwoStoppedSessionsDoNotTouchAnEstablishedConnection() {
        startAndStop(attemptA)
        startAndStop(attemptB)
        core.onSessionStarting(attemptC)
        core.onSessionStarted(sdk, attemptC)
        val gen = checkNotNull(core.liveGen)
        val sdkA = FakeSdk()
        core.onSessionStarted(sdkA, attemptA)
        core.onSessionStartFailed(2005, attemptB)
        core.onSessionEnded(2161, attemptA)
        core.onSessionEnded(2161, attemptB)
        assertEquals(listOf("end true"), sdkA.calls)
        assertEquals("C stays live", gen, core.liveGen)
        assertTrue(events.none { it is SessionEnded })
        assertEquals(SessionStarted(gen), events.last())
        core.send(Play(gen))
        assertEquals("C keeps the receiver; nothing went to A's", listOf("play"), sdk.calls)
        core.onSessionEnded(2161, attemptC)
        assertEquals(SessionEnded(gen, 2161, null), events.last())
    }

    @Test
    fun aSuspensionUsesTheLiveGenAndAResumeIsANewOne() {
        val gen = started()
        core.onSessionSuspended(1)
        core.onSessionResumed(sdk)
        val resumed = checkNotNull(core.liveGen)
        assertTrue(resumed > gen)
        assertEquals(listOf(SessionStarted(gen), SessionSuspended(gen, 1), SessionResumed(resumed)), events)
    }

    @Test
    fun commandsReachTheSdkOnlyForTheLiveSession() {
        val gen = started()
        core.send(Play(gen))
        core.send(Pause(gen))
        core.send(Seek(gen, 3, 42_000))
        core.send(StopMedia(gen, 3))
        core.send(Play(gen - 1))
        core.send(EndSession(gen + 1, stopReceiverApp = true))
        assertEquals(listOf("play", "pause", "seek 42000", "stop"), sdk.calls)
        core.send(EndSession(gen, stopReceiverApp = true))
        assertEquals("end true", sdk.calls.last())
    }

    @Test
    fun aLoadKeepsItsContentIdAndItsResultIsReportedForItsSeq() {
        val gen = started()
        sdk.loadResult = Triple(false, 2100, RemoteError("ERROR", "LOAD_FAILED", 905))
        core.send(Load(gen, 3, contentId, "http://192.168.1.5:4000/m/abc", "audio/flac", RemoteMeta("t", null, null), 12_000, autoplay = true))
        assertEquals("load $contentId http://192.168.1.5:4000/m/abc audio/flac 12000 true", sdk.calls.single())
        assertEquals(LoadResult(gen, 3, false, 2100, RemoteError("ERROR", "LOAD_FAILED", 905)), events.last())
    }

    /** Point 4: the whole meta reaches the SDK call unchanged (the gateway reads nothing into it). */
    @Test
    fun aLoadsMetaReachesTheSdkCallUnchanged() {
        val gen = started()
        val meta = RemoteMeta("Song", "Artist", "Album", "Album Artist", "http://192.168.1.5:4000/m/cover")
        core.send(Load(gen, 4, contentId, "http://192.168.1.5:4000/m/audio", "audio/mpeg", meta, 0, autoplay = true))
        assertEquals(listOf(meta), sdk.metas)
        val bare = RemoteMeta("Song", null, null)
        core.send(Load(gen, 5, contentId, "http://192.168.1.5:4000/m/audio2", "audio/mpeg", bare, 0, autoplay = true))
        assertEquals(bare, sdk.metas.last())
    }

    @Test
    fun aStatusIsTranslatedAndStampedWithTheGatewayClock() {
        val gen = started()
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PAUSED, MediaStatus.IDLE_REASON_NONE, 31_000, 200_000, 1.0)
        val status = events.last() as Status
        assertEquals(gen, status.gen)
        assertEquals(3L, status.snapshot.seq)
        assertEquals(ReceiverState.PAUSED, status.snapshot.state)
        assertEquals(31_000L, status.snapshot.positionMs)
        assertEquals(1_234L, status.snapshot.atElapsedMs)
    }

    @Test
    fun aMediaErrorBelongsToTheLoadTheReceiverHas() {
        val gen = started()
        core.onMediaError(contentId, RemoteError("ERROR", null, 104))
        assertEquals(MediaFailed(gen, 3, RemoteError("ERROR", null, 104)), events.last())
        // Without the media's id, the last status's load.
        core.onStatus(RemoteContentId("e2", 4).value, MediaStatus.PLAYER_STATE_PLAYING, 0, 0, 0, 1.0)
        core.onMediaError(null, RemoteError("ERROR", null, 102))
        assertEquals(MediaFailed(gen, 4, RemoteError("ERROR", null, 102)), events.last())
    }

    @Test
    fun aDuplicatedMediaErrorIsDeliveredTwiceForTheSameLoad() {
        // The gateway does not filter: the controller drops the second (stale seq or state machine).
        val gen = started()
        core.onMediaError(contentId, RemoteError("ERROR", null, 102))
        core.onMediaError(contentId, RemoteError("ERROR", null, 102))
        assertEquals(listOf(MediaFailed(gen, 3, RemoteError("ERROR", null, 102)), MediaFailed(gen, 3, RemoteError("ERROR", null, 102))), events.takeLast(2))
    }

    @Test
    fun aMediaErrorNamesTheLoadOfItsMediaNotTheLatestStatus() {
        // A late error of the old media, after the receiver already reported the next load: still the old seq.
        val gen = started()
        core.onStatus(RemoteContentId("e2", 4).value, MediaStatus.PLAYER_STATE_PLAYING, 0, 0, 0, 1.0)
        core.onMediaError(contentId, RemoteError("ERROR", null, 102))
        assertEquals(MediaFailed(gen, 3, RemoteError("ERROR", null, 102)), events.last())
    }

    @Test
    fun anEndedSessionReportsTheLastStatusAndLaterCommandsAreDropped() {
        val gen = started()
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 5_000, 200_000, 1.0)
        core.onSessionEnded(15)
        val ended = events.last() as SessionEnded
        assertEquals(gen, ended.gen)
        assertEquals(15, ended.code)
        assertEquals(3L, ended.last?.seq)
        core.send(Play(gen))
        assertTrue(sdk.calls.none { it == "play" })
        // Statuses with no session are not reported.
        val count = events.size
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 0, 0, 1.0)
        assertEquals(count, events.size)
    }

    @Test
    fun aServiceThatWentAwayEndsTheSession() {
        started()
        serviceAttached = false
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 0, 0, 1.0)
        assertEquals("end true", sdk.calls.last())
    }

    // --- Point 8: diagnostics only (nothing here changes what the gateway does) ---------------------

    private val lines = ArrayList<String>()
    private val loggedCore = GatewayCore(
        hub = hub,
        configFor = { link: CastLink -> CastSessionConfig(link, noDelivery, 20_000, 5_000, 300, clock = { 0L }) },
        clock = { 5_000L },
        post = { it.run() },
        logger = { lines += it },
    )

    @Test
    fun aSessionTheSdkResumesAfterNezhEndedItIsRecordedAsADiscrepancy() {
        val sdk = FakeSdk()
        loggedCore.onSessionStarting()
        loggedCore.onSessionStarted(sdk)
        val gen = checkNotNull(loggedCore.liveGen)
        loggedCore.onSessionSuspended(1)
        // The reconnection window ended: the controller asked to end the session.
        loggedCore.execute(EndSession(gen, stopReceiverApp = true))
        assertEquals("end true", sdk.calls.last())
        loggedCore.onSessionSuspended(2)
        loggedCore.onSessionResumed(sdk)
        val discrepancies = lines.filter { it.startsWith("discrepancy ") }
        assertEquals(discrepancies.toString(), 2, discrepancies.size)
        assertTrue(discrepancies[0], discrepancies[0].contains("sdk-suspended after EndSession gen=$gen"))
        assertTrue(discrepancies[1], discrepancies[1].contains("sdk-resumed after EndSession gen=$gen") && discrepancies[1].contains("sdk gen now=${gen + 1}"))
        // Recorded only: the resume is still delivered as before.
        assertEquals(SessionResumed(gen + 1), events.last())
    }

    @Test
    fun anOrdinarySuspensionResumeOrEndRecordsNoDiscrepancy() {
        val sdk = FakeSdk()
        loggedCore.onSessionStarting()
        loggedCore.onSessionStarted(sdk)
        loggedCore.onSessionSuspended(1)
        loggedCore.onSessionResumed(sdk)
        val gen = checkNotNull(loggedCore.liveGen)
        loggedCore.execute(EndSession(gen, stopReceiverApp = true))
        loggedCore.onSessionEnded(0)
        loggedCore.onSessionStarting()
        loggedCore.onSessionStarted(sdk)
        loggedCore.onSessionSuspended(1)
        assertTrue(lines.toString(), lines.none { it.startsWith("discrepancy ") })
    }

    /**
     * E: with a session the SDK keeps after Nezh's `EndSession`, the gateway still delivers its
     * statuses under the live gen (the controller drops them) and logs each one; once the SDK ends
     * it, nothing more is delivered. Current behaviour, recorded.
     */
    @Test
    fun aSessionAliveAfterEndSessionStillReportsUntilTheSdkEndsIt() {
        val sdk = FakeSdk()
        loggedCore.onSessionStarting()
        loggedCore.onSessionStarted(sdk)
        val gen = checkNotNull(loggedCore.liveGen)
        loggedCore.execute(EndSession(gen, stopReceiverApp = true))
        events.clear()
        loggedCore.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 9_000, 20_000, 1.0)
        assertEquals(1, events.size)
        assertEquals(gen, (events.single() as Status).gen)
        loggedCore.onSessionEnded(2161)
        events.clear()
        loggedCore.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 9_500, 20_000, 1.0)
        assertTrue("nothing delivered once ended", events.isEmpty())
        assertTrue(lines.last(), lines.last().startsWith("status ") && lines.last().endsWith(" delivered=no"))
        assertEquals(null, loggedCore.liveGen)
    }

    // --- 2A: sessions Nezh abandoned (owner-approved fix, 2026-12-22) --------------------------------

    /** Session A started, suspended, and abandoned by Nezh when the reconnection window ended. */
    private fun abandoned(a: Any, sdkA: FakeSdk): Long {
        loggedCore.onSessionStarting(a)
        loggedCore.onSessionStarted(sdkA, a)
        val gen = checkNotNull(loggedCore.liveGen)
        loggedCore.onSessionSuspended(1, a)
        loggedCore.execute(EndSession(gen, stopReceiverApp = true))
        assertEquals("end true", sdkA.calls.last())
        return gen
    }

    @Test
    fun aLateResumeOfAnAbandonedSessionIsNotAdoptedAndIsEnded() {
        val a = Any()
        val sdkA = FakeSdk()
        val gen = abandoned(a, sdkA)
        events.clear()
        assertFalse("not adopted", loggedCore.onSessionResumed(sdkA, a))
        assertEquals("ended (it is the SDK's current one)", "endIfCurrent true", sdkA.calls.last())
        assertTrue("nothing delivered to the controller", events.isEmpty())
        assertEquals("no new gen", gen, loggedCore.liveGen)
        assertTrue(lines.toString(), lines.any { it.startsWith("abandoned session resumed by the SDK: not adopted; ended") })
        // Its own end afterwards: it is still the live one, so it ends as usual (the controller is already local).
        loggedCore.onSessionEnded(2161, a)
        assertEquals(SessionEnded(gen, 2161, null), events.last())
        assertNull(loggedCore.liveGen)
    }

    @Test
    fun aLateResumeOfAnAbandonedSessionNeverTouchesANewSession() {
        val a = Any()
        val sdkA = FakeSdk()
        abandoned(a, sdkA)
        loggedCore.onSessionEnded(2161, a)
        // The user starts B.
        val b = Any()
        val sdkB = FakeSdk()
        loggedCore.onSessionStarting(b)
        loggedCore.onSessionStarted(sdkB, b)
        val genB = checkNotNull(loggedCore.liveGen)
        events.clear()
        // A comes back late (out of order), while B is live and not A: A is not current, nothing is ended.
        sdkA.current = false
        assertFalse(loggedCore.onSessionResumed(sdkA, a))
        assertEquals("endIfCurrent false", sdkA.calls.last())
        loggedCore.onSessionSuspended(2, a)
        loggedCore.onSessionEnded(2155, a)
        assertTrue("A's late callbacks deliver nothing", events.isEmpty())
        assertEquals("B untouched", genB, loggedCore.liveGen)
        assertTrue("B never asked to end", sdkB.calls.none { it.startsWith("end") })
        // B still works: a command for it reaches its SDK session.
        loggedCore.execute(Play(genB))
        assertEquals("play", sdkB.calls.last())
        // And a stale command for A's gen does not reach anyone.
        loggedCore.execute(StopMedia(genB - 1, 0))
        assertEquals("play", sdkB.calls.last())
    }

    @Test
    fun repeatedLateResumesOfAnAbandonedSessionAreEndedEachTimeAndNeverAdopted() {
        val a = Any()
        val sdkA = FakeSdk()
        val gen = abandoned(a, sdkA)
        repeat(3) { assertFalse(loggedCore.onSessionResumed(sdkA, a)) }
        assertEquals(3, sdkA.calls.count { it == "endIfCurrent true" })
        assertEquals(gen, loggedCore.liveGen)
        assertTrue(events.none { it is SessionResumed && it.gen > gen })
    }

    @Test
    fun aLiveSessionsOwnSuspendAndResumeAreUnchanged() {
        val a = Any()
        val sdkA = FakeSdk()
        loggedCore.onSessionStarting(a)
        loggedCore.onSessionStarted(sdkA, a)
        val gen = checkNotNull(loggedCore.liveGen)
        loggedCore.onSessionSuspended(1, a)
        loggedCore.onSessionSuspended(1, a)
        assertTrue(loggedCore.onSessionResumed(sdkA, a))
        assertTrue(loggedCore.onSessionResumed(sdkA, a))
        assertEquals(listOf(SessionSuspended(gen, 1), SessionSuspended(gen, 1), SessionResumed(gen + 1), SessionResumed(gen + 2)), events.filter { it is SessionSuspended || it is SessionResumed })
        assertTrue("never ended", sdkA.calls.none { it.startsWith("end") })
    }

    @Test
    fun aSessionStoppedWhileConnectingStaysCancelledAndIsNotTreatedAsAbandoned() {
        val a = Any()
        val sdkA = FakeSdk()
        loggedCore.onSessionStarting(a)
        assertTrue(loggedCore.stopCasting())
        assertTrue(loggedCore.isCancelled(a))
        assertFalse(loggedCore.isStale(a))
        loggedCore.onSessionStarted(sdkA, a)
        assertEquals("D7 as before", "end true", sdkA.calls.last())
        assertNull(loggedCore.liveGen)
    }

    // --- Remote volume (owner-approved 2026-12-22) ---------------------------------------------------

    @Test
    fun volumeCommandsReachTheLiveSessionOnlyAndItsVolumeIsDeliveredUnderItsGen() {
        val a = Any()
        val sdkA = FakeSdk()
        loggedCore.onSessionStarting(a)
        loggedCore.onSessionStarted(sdkA, a)
        val gen = checkNotNull(loggedCore.liveGen)
        loggedCore.execute(SetVolume(gen, 0.4))
        loggedCore.execute(SetMuted(gen, true))
        assertEquals(listOf("volume 0.4", "muted true"), sdkA.calls.takeLast(2))
        // A command of an older session reaches nobody.
        loggedCore.execute(SetVolume(gen - 1, 1.0))
        assertEquals("muted true", sdkA.calls.last())
        val reported = RemoteVolume(0.25, muted = false, steps = 20, fixed = false)
        loggedCore.onVolume(reported, a)
        assertEquals(VolumeChanged(gen, reported), events.last())
        assertTrue(lines.last(), lines.last().startsWith("volume t=") && lines.last().contains("sdk[level=0.25 muted=false] steps=20 fixed=false"))
    }

    @Test
    fun theVolumeOfAnAbandonedOrEndedSessionIsNotDelivered() {
        val a = Any()
        val sdkA = FakeSdk()
        abandoned(a, sdkA)
        loggedCore.onSessionEnded(2161, a)
        val b = Any()
        loggedCore.onSessionStarting(b)
        loggedCore.onSessionStarted(FakeSdk(), b)
        events.clear()
        loggedCore.onVolume(RemoteVolume(0.9, muted = true, steps = 20, fixed = false), a)
        assertTrue("A's volume never reaches B's controller", events.isEmpty())
        loggedCore.onSessionEnded(0, b)
        events.clear()
        loggedCore.onVolume(RemoteVolume(0.9, muted = true, steps = 20, fixed = false), b)
        assertTrue("no session: nothing delivered", events.isEmpty())
    }

    @Test
    fun aReceiverWithFixedVolumeOrNoStepsIsNotAdjustable() {
        assertTrue(RemoteVolume(0.5, false, 20, fixed = false).adjustable)
        assertFalse(RemoteVolume(0.5, false, 20, fixed = true).adjustable)
        assertFalse(RemoteVolume(0.5, false, 0, fixed = false).adjustable)
    }

    // --- Defect C: a start failure while a session is live (2026-12-22) -----------------------------

    @Test
    fun aStartFailureWithNoStartPendingEndsTheLiveSessionAsAnInvoluntaryEnd() {
        val a = Any()
        val sdkA = FakeSdk()
        loggedCore.onSessionStarting(a)
        loggedCore.onSessionStarted(sdkA, a)
        val gen = checkNotNull(loggedCore.liveGen)
        loggedCore.onStatus(contentId, MediaStatus.PLAYER_STATE_PAUSED, 0, 325_426, 443_226, 1.0)
        events.clear()
        assertEquals(StartFailure.LIVE_SESSION_ENDED, loggedCore.onSessionStartFailed(2252, a))
        val ended = events.single() as SessionEnded
        assertEquals(gen, ended.gen)
        assertEquals(2252, ended.code)
        assertEquals("the last status goes with it", 325_426L, ended.last?.positionMs)
        assertNull(loggedCore.liveGen)
        // Nothing reaches the SDK any more under that gen (the controller is back to local anyway).
        loggedCore.execute(Play(gen))
        assertTrue(sdkA.calls.none { it == "play" })
        assertTrue(lines.toString(), lines.any { it.startsWith("start failed code=2252 with no start pending while gen=$gen was live") })
    }

    @Test
    fun aStartFailureOfAnotherSessionIsIgnoredWhileTheLiveOneIsStillCurrentAndConnected() {
        val a = Any()
        loggedCore.onSessionStarting(a)
        loggedCore.onSessionStarted(FakeSdk(), a)
        val gen = checkNotNull(loggedCore.liveGen)
        events.clear()
        assertEquals(StartFailure.IGNORED, loggedCore.onSessionStartFailed(2252, Any(), liveStillUsable = true))
        assertTrue(events.isEmpty())
        assertEquals(gen, loggedCore.liveGen)
    }

    @Test
    fun aStartFailureOfAnAbandonedSessionIsIgnored() {
        val a = Any()
        val sdkA = FakeSdk()
        abandoned(a, sdkA)
        loggedCore.onSessionEnded(2161, a)
        val b = Any()
        loggedCore.onSessionStarting(b)
        loggedCore.onSessionStarted(FakeSdk(), b)
        val genB = checkNotNull(loggedCore.liveGen)
        events.clear()
        assertEquals(StartFailure.IGNORED, loggedCore.onSessionStartFailed(2252, a))
        assertTrue(events.isEmpty())
        assertEquals(genB, loggedCore.liveGen)
    }

    @Test
    fun aStartFailureOfAPendingStartIsStillAFailedStart() {
        val a = Any()
        loggedCore.onSessionStarting(a)
        events.clear()
        assertEquals(StartFailure.START_FAILED, loggedCore.onSessionStartFailed(2252, a))
        assertTrue(events.single() is SessionStartFailed)
    }

    // --- 2026-12-29: media commands' answers, and the SDK's reading of an end ----------------------

    @Test
    fun everyMediaCommandsAnswerReachesTheControllerAsItIsWithItsLoad() {
        val gen = started()
        events.clear()
        core.send(Play(gen, 3))
        core.send(Pause(gen, 3))
        core.send(Seek(gen, 3, 42_000))
        core.send(RequestStatus(gen, 3))
        assertEquals(listOf("play", "pause", "seek 42000", "requestStatus"), sdk.calls)
        assertTrue("nothing reported before the SDK answers", events.isEmpty())
        sdk.answers[0](true, 0)
        sdk.answers[1](false, CastStatusCodes.INVALID_REQUEST)
        sdk.answers[2](false, CastStatusCodes.TIMEOUT)
        sdk.answers[3](false, CastStatusCodes.REPLACED)
        assertEquals(
            listOf(
                CommandResult(gen, 3, CommandKind.PLAY, CommandOutcome.ACCEPTED, 0),
                CommandResult(gen, 3, CommandKind.PAUSE, CommandOutcome.FAILED, CastStatusCodes.INVALID_REQUEST),
                CommandResult(gen, 3, CommandKind.SEEK, CommandOutcome.INDETERMINATE, CastStatusCodes.TIMEOUT),
                CommandResult(gen, 3, CommandKind.REQUEST_STATUS, CommandOutcome.SUPERSEDED, CastStatusCodes.REPLACED),
            ),
            events,
        )
    }

    @Test
    fun aCommandThatCouldNotBeSentFailsAndOneForAnOldSessionIsNeitherSentNorAnswered() {
        val gen = started()
        events.clear()
        core.send(Play(gen - 1, 3))
        core.send(RequestStatus(gen - 1, 3))
        assertTrue(sdk.calls.isEmpty())
        assertTrue(sdk.answers.isEmpty())
        // No media client: the real SDK session answers NOT_SENT at once.
        core.send(Pause(gen, null))
        sdk.answers.single()(false, NOT_SENT)
        assertEquals(CommandResult(gen, null, CommandKind.PAUSE, CommandOutcome.FAILED, NOT_SENT), events.single())
    }

    @Test
    fun anAnswerAfterTheSessionChangedStillCarriesItsOwnGen() {
        // The controller drops it by gen; the gateway does not decide.
        val gen = started()
        core.send(Seek(gen, 3, 1_000))
        core.onSessionSuspended(1)
        core.onSessionResumed(sdk)
        events.clear()
        sdk.answers.single()(false, CastStatusCodes.INVALID_REQUEST)
        assertEquals(gen, (events.single() as CommandResult).gen)
    }

    @Test
    fun theSdksReadingOfAnEndTravelsWithIt() {
        val gen = started()
        core.onSessionEnded(2055, sdkReason = 3)
        assertEquals(SessionEnded(gen, 2055, null, SessionEndReason.RECEIVER_APP_NOT_RUNNING), events.last())
        val next = started()
        core.onSessionEnded(2271, sdkReason = 6)
        assertEquals(SessionEnded(next, 2271, null, SessionEndReason.CONNECTION_LOST), events.last())
        val third = started()
        core.onSessionEnded(2252)
        assertEquals("no reading: as before", SessionEnded(third, 2252, null, SessionEndReason.UNKNOWN), events.last())
    }
}
