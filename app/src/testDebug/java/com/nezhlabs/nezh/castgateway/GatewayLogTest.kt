package com.nezhlabs.nezh.castgateway

import androidx.media3.common.MediaItem
import com.google.android.gms.cast.MediaStatus
import com.nezhlabs.nezh.playback.cast.CastLink
import com.nezhlabs.nezh.playback.cast.CastSessionConfig
import com.nezhlabs.nezh.playback.cast.DeliveryPort
import com.nezhlabs.nezh.playback.cast.DeliveryResult
import com.nezhlabs.nezh.playback.cast.HttpOutcome
import com.nezhlabs.nezh.playback.cast.Load
import com.nezhlabs.nezh.playback.cast.RemoteContentId
import com.nezhlabs.nezh.playback.cast.RemoteError
import com.nezhlabs.nezh.playback.cast.RemoteEvent
import com.nezhlabs.nezh.playback.cast.RemoteMeta
import com.nezhlabs.nezh.playback.cast.Seek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S7.0 (stage7-hardware-plan.md §3): the gateway's diagnostic lines, read through an injected
 * logger (no Logcat). Receiver statuses keep the SDK's raw values apart from what Nezh derives.
 */
class GatewayLogTest {
    private val lines = ArrayList<String>()
    private var now = 1_000L
    private var serviceAttached = true

    private val hub = object : RemoteHub {
        override fun connect(config: CastSessionConfig) = serviceAttached
        override fun deliver(event: RemoteEvent) = serviceAttached
        override fun stopCasting() = serviceAttached
    }

    private val noDelivery = object : DeliveryPort {
        override fun prepare(gen: Long, seq: Long, entry: MediaItem, onResult: (DeliveryResult) -> Unit) = Unit
        override fun httpOutcome(seq: Long) = HttpOutcome.NO_REQUEST
        override fun stopAll() = Unit
    }

    private val core = GatewayCore(
        hub = hub,
        configFor = { link: CastLink -> CastSessionConfig(link, noDelivery, 20_000, 5_000, 300, clock = { 0L }) },
        // Every reading of the clock moves it on, as the monotonic clock does.
        clock = { now.also { now += 10 } },
        post = { it.run() },
        logger = { lines += it },
    )

    private var loadResult: Triple<Boolean, Int, RemoteError?> = Triple(true, 0, null)

    /** The media commands' answer (success, status code); null: the SDK has not answered (no line). */
    private var commandAnswer: Pair<Boolean, Int>? = null

    private fun answer(onResult: (Boolean, Int) -> Unit) {
        commandAnswer?.let { (success, code) -> onResult(success, code) }
    }

    private val sdk = object : CastSdk {
        override fun endIfCurrent(): Boolean = false
        override fun setVolume(level: Double) = Unit
        override fun setMuted(muted: Boolean) = Unit
        override fun load(contentId: String, url: String, mime: String, meta: RemoteMeta, startMs: Long, autoplay: Boolean, onResult: (Boolean, Int, RemoteError?) -> Unit) =
            onResult(loadResult.first, loadResult.second, loadResult.third)
        override fun play(onResult: (Boolean, Int) -> Unit) = answer(onResult)
        override fun pause(onResult: (Boolean, Int) -> Unit) = answer(onResult)
        override fun seek(positionMs: Long, onResult: (Boolean, Int) -> Unit) = answer(onResult)
        override fun requestStatus(onResult: (Boolean, Int) -> Unit) = answer(onResult)
        override fun stop() = Unit
        override fun endSession(stopReceiverApp: Boolean) = Unit
    }

    private val entryId = "8d0c51e2-entry-7f3a"
    private val contentId = RemoteContentId(entryId, 3).value

    private fun started(): Long {
        core.onSessionStarting()
        core.onSessionStarted(sdk)
        return checkNotNull(core.liveGen)
    }

    private fun statusLines() = lines.filter { it.startsWith("status ") }

    @Test
    fun everyStatusUpdateIsLoggedWithTheSdkValuesApartFromNezhs() {
        val gen = started()
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PAUSED, MediaStatus.IDLE_REASON_NONE, 31_000, 200_000, 1.0)
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.IDLE_REASON_NONE, 32_000, 200_000, 1.0)
        val logged = statusLines()
        assertEquals(2, logged.size)
        assertEquals(
            "status t=1000 gen=$gen source=sdk-update " +
                "sdk[state=${MediaStatus.PLAYER_STATE_PAUSED} idle=${MediaStatus.IDLE_REASON_NONE} pos=31000 dur=200000 rate=1.0 media=present] " +
                "nezh[seq=3 state=PAUSED idle=NONE pos=31000 dur=200000 rate=1.0]",
            logged[0],
        )
        assertTrue(logged[1], logged[1].contains("nezh[seq=3 state=PLAYING"))
    }

    @Test
    fun theTimestampIsPresentAndMonotonic() {
        started()
        repeat(3) { core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, it * 1_000L, 200_000, 1.0) }
        val stamps = statusLines().map { Regex("""\bt=(\d+)\b""").find(it)!!.groupValues[1].toLong() }
        assertEquals(3, stamps.size)
        assertEquals(stamps.sorted(), stamps)
        assertEquals(stamps.distinct(), stamps)
    }

    @Test
    fun missingValuesAreMarkedNotInvented() {
        val gen = started()
        // An idle status with position 0 and no duration: Nezh does not treat 0 as a known position.
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_FINISHED, 0, -1, 0.0)
        // Media that is not Nezh's, and a status with no media at all.
        core.onStatus("https://example.org/other", MediaStatus.PLAYER_STATE_PLAYING, 0, 5_000, 60_000, 1.0)
        core.onStatus(null, MediaStatus.PLAYER_STATE_UNKNOWN, 0, 0, -1, 1.0)
        val (idle, foreign, none) = statusLines()
        assertTrue(idle, idle.contains("sdk[state=${MediaStatus.PLAYER_STATE_IDLE} idle=${MediaStatus.IDLE_REASON_FINISHED} pos=0 dur=-1 rate=0.0 media=present]"))
        assertTrue(idle, idle.contains("nezh[seq=3 state=IDLE idle=FINISHED pos=n/a dur=n/a rate=1.0]"))
        assertTrue(foreign, foreign.contains("media=present]") && foreign.contains("nezh[seq=n/a(not-nezh) state=PLAYING"))
        assertTrue(none, none.contains("media=absent]") && none.contains("nezh[seq=n/a(no-media) state=UNKNOWN"))
        // A status after the session ended is logged, and said not to be delivered.
        core.onSessionEnded(0)
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 0, 0, 1.0)
        assertTrue(statusLines().last(), statusLines().last().startsWith("status t=") && statusLines().last().contains("gen=none") && statusLines().last().endsWith(" delivered=no"))
        assertTrue(lines.none { "gen=$gen" in it && "delivered=no" in it })
    }

    @Test
    fun aStatusReadAgainOnResumeIsNotPresentedAsANewOne() {
        started()
        core.onSessionSuspended(1)
        core.onSessionResumed(sdk)
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 40_000, 200_000, 1.0, StatusSource.CACHED_ON_RESUME)
        assertTrue(statusLines().single(), statusLines().single().contains(" source=sdk-cached-on-resume "))
    }

    @Test
    fun everyLoadResultIsLoggedWithTheErrorFieldsTheSdkGave() {
        val gen = started()
        loadResult = Triple(true, 0, null)
        core.send(load(gen, 3))
        loadResult = Triple(false, 2100, RemoteError("ERROR", "LOAD_FAILED", 905))
        core.send(load(gen, 4))
        loadResult = Triple(false, 2100, RemoteError("ERROR", null, null))
        core.send(load(gen, 5))
        loadResult = Triple(false, -1, null)
        core.send(load(gen, 6))
        val results = lines.filter { it.startsWith("load-result ") }
        assertEquals(
            listOf(
                // Each load's "sent" line reads the clock first (t=1000, 1020, ...).
                "load-result t=1010 gen=$gen seq=3 sdk[success=true status=0 mediaError=none]",
                "load-result t=1030 gen=$gen seq=4 sdk[success=false status=2100 mediaError[type=ERROR reason=LOAD_FAILED detailed=905]]",
                "load-result t=1050 gen=$gen seq=5 sdk[success=false status=2100 mediaError[type=ERROR reason=n/a detailed=n/a]]",
                "load-result t=1070 gen=$gen seq=6 sdk[success=false status=-1 mediaError=none]",
            ),
            results,
        )
    }

    @Test
    fun aMediaErrorSaysWhereItsSeqCameFrom() {
        val gen = started()
        core.onMediaError(contentId, RemoteError("ERROR", "MEDIA_SRC_NOT_SUPPORTED", 104))
        core.onMediaError(null, RemoteError("ERROR", null, 102))
        val errors = lines.filter { it.startsWith("media-error ") }
        assertTrue(errors[0], errors[0].contains("gen=$gen seq=3 seqFrom=content sdk[mediaError[type=ERROR reason=MEDIA_SRC_NOT_SUPPORTED detailed=104]]"))
        // No content id and no status yet: no load to blame; logged, not delivered.
        assertTrue(errors[1], errors[1].contains("seq=n/a") && errors[1].endsWith(" delivered=no"))
    }

    @Test
    fun everyCommandSentToTheReceiverIsLoggedAndDroppedOnesAreNot() {
        val gen = started()
        core.send(load(gen, 3))
        core.send(com.nezhlabs.nezh.playback.cast.Play(gen))
        core.send(com.nezhlabs.nezh.playback.cast.Pause(gen))
        core.send(Seek(gen, 3, 42_000))
        core.send(com.nezhlabs.nezh.playback.cast.StopMedia(gen, 3))
        core.send(com.nezhlabs.nezh.playback.cast.EndSession(gen, stopReceiverApp = true))
        core.send(com.nezhlabs.nezh.playback.cast.Play(gen - 1))
        val sent = lines.filter { it.startsWith("sent ") }
        assertEquals(
            listOf(
                "sent t=1000 Load gen=$gen seq=3 startMs=0 autoplay=true",
                // t=1010 is the load's result (logged by the SDK callback, right after the load).
                "sent t=1020 Play gen=$gen",
                "sent t=1030 Pause gen=$gen",
                "sent t=1040 Seek gen=$gen seq=3 pos=42000",
                "sent t=1050 StopMedia gen=$gen seq=3",
                "sent t=1060 EndSession gen=$gen stopReceiverApp=true",
            ),
            sent,
        )
        assertTrue(lines.last(), lines.last().startsWith("dropped Play gen=${gen - 1}"))
    }

    @Test
    fun everyMediaCommandsAnswerIsLoggedWithTheSdksCodeApartFromNezhsReading() {
        val gen = started()
        commandAnswer = false to 2001
        core.send(Seek(gen, 3, 42_000))
        commandAnswer = true to 0
        core.send(com.nezhlabs.nezh.playback.cast.RequestStatus(gen, 3))
        commandAnswer = false to NOT_SENT
        core.send(com.nezhlabs.nezh.playback.cast.Play(gen))
        val results = lines.filter { it.startsWith("command-result ") }
        assertEquals(
            listOf(
                "command-result t=1010 gen=$gen seq=3 command=SEEK sdk[status=2001] nezh[outcome=FAILED]",
                "command-result t=1030 gen=$gen seq=3 command=REQUEST_STATUS sdk[status=0] nezh[outcome=ACCEPTED]",
                "command-result t=1050 gen=$gen seq=n/a command=PLAY sdk[status=-1] nezh[outcome=FAILED]",
            ),
            results,
        )
        assertTrue(lines.any { it == "sent t=1020 RequestStatus gen=$gen seq=3" })
    }

    @Test
    fun noLineCarriesTheUrlTokenAddressTitleOrEntry() {
        val gen = started()
        val token = "4f1c9a2b7e3d4c5a9b8e7f6a5d4c3b2a"
        val title = "Secret Song Title"
        loadResult = Triple(false, 2100, RemoteError("ERROR", "LOAD_FAILED", 905))
        core.send(Load(gen, 3, contentId, "http://192.168.1.37:45123/m/$token", "audio/flac", RemoteMeta(title, "Private Artist", "Private Album", "Private Album Artist", "http://192.168.1.37:45123/m/coverToken9z"), 0, autoplay = true))
        // A command for an old session is dropped and logged.
        core.send(Load(gen - 1, 2, contentId, "http://192.168.1.37:45123/m/$token", "audio/flac", RemoteMeta(title, "Private Artist", "Private Album", "Private Album Artist", "http://192.168.1.37:45123/m/coverToken9z"), 0, autoplay = true))
        core.send(Seek(gen - 1, 2, 9_000))
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 1_000, 200_000, 1.0)
        core.onMediaError(contentId, RemoteError("ERROR", null, 104))
        serviceAttached = false
        core.onStatus(contentId, MediaStatus.PLAYER_STATE_PLAYING, 0, 2_000, 200_000, 1.0)
        assertTrue("lines were written", lines.size >= 5)
        assertTrue(lines.joinToString("\n"), lines.any { it.startsWith("dropped Load gen=${gen - 1} seq=2") })
        val forbidden = listOf("http", "192.168", "45123", token, "/m/", title, "Private Artist", "Private Album", "Private Album Artist", "coverToken9z", entryId, contentId)
        lines.forEach { line -> forbidden.forEach { assertTrue("'$it' in: $line", it !in line) } }
    }

    private fun load(gen: Long, seq: Long) =
        Load(gen, seq, RemoteContentId(entryId, seq).value, "http://192.168.1.37:45123/m/abc", "audio/mpeg", RemoteMeta("t", "a", "b"), 0, autoplay = true)

    @Test
    fun theReceiverAppsOwnEndIsOneLineWithTheSdkCodeAndTheKnownPhase() {
        assertEquals(
            "receiver-app-disconnected t=42 gen=3 sdk[code=2005] sessionPhase=STARTED",
            GatewayLog.receiverAppDisconnected(42, 3, 2005, SessionPhase.STARTED),
        )
        assertEquals(
            "receiver-app-disconnected t=42 gen=none sdk[code=0] sessionPhase=SUSPENDED",
            GatewayLog.receiverAppDisconnected(42, null, 0, SessionPhase.SUSPENDED),
        )
    }

    @Test
    fun aSessionAliveAfterEndSessionIsOneLineWithBothGensAndTheDelay() {
        assertEquals(
            "discrepancy t=25000 sdk-resumed after EndSession gen=4 sent t=20000 (5000 ms before); sdk gen now=5",
            GatewayLog.endedSessionStillAlive(25_000, "resumed", 4, 20_000, 5),
        )
    }

    @Test
    fun volumeCommandsAndReportsAreOneLineEachWithNoOtherData() {
        assertEquals("sent t=7 SetVolume gen=2 level=0.55", GatewayLog.sent(7, com.nezhlabs.nezh.playback.cast.SetVolume(2, 0.55)))
        assertEquals("sent t=7 SetMuted gen=2 muted=true", GatewayLog.sent(7, com.nezhlabs.nezh.playback.cast.SetMuted(2, true)))
        assertEquals(
            "volume t=9 gen=2 sdk[level=0.10 muted=true] steps=20 fixed=false",
            GatewayLog.volume(9, 2, com.nezhlabs.nezh.playback.cast.RemoteVolume(0.1, muted = true, steps = 20, fixed = false)),
        )
    }
}
