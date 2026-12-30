package com.nezhlabs.nezh.playback.cast

import android.os.SystemClock
import androidx.media3.common.MediaItem
import com.nezhlabs.nezh.playback.entryId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** A clock the test moves by hand; statuses and estimates read it. */
internal class FakeClock(start: Long = 1_000) {
    private val now = AtomicLong(start)
    fun now(): Long = now.get()
    fun advance(ms: Long) {
        now.addAndGet(ms)
    }
}

/**
 * The receiver's side of a session, driven by the test (stage6r-b1-design.md §9, FakeCastLink): it
 * records every command the controller sends and injects the receiver's events through the hub,
 * as the gateway will. Nothing plays.
 */
internal class FakeCastLink(private val hub: CastModeHub, private val clock: FakeClock) : CastLink {
    val commands = CopyOnWriteArrayList<RemoteCommand>()
    var gen = 0L
        private set

    override fun send(command: RemoteCommand) {
        commands += command
    }

    companion object {
        /** Process-wide, as the gateway's: the playback service may outlive a test and remembers the highest. */
        private val generations = AtomicLong()
        fun nextGen(): Long = generations.incrementAndGet()
    }

    inline fun <reified T : RemoteCommand> sent(): List<T> = commands.filterIsInstance<T>()

    inline fun <reified T : RemoteCommand> await(timeoutMs: Long = 5_000, noinline condition: (T) -> Boolean = { true }): T {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            commands.filterIsInstance<T>().lastOrNull(condition)?.let { return it }
            SystemClock.sleep(20)
        }
        throw AssertionError("no ${T::class.simpleName} sent; sent: $commands")
    }

    fun deliver(event: RemoteEvent) {
        check(hub.deliver(event)) { "no playback service attached" }
    }

    fun startSession() {
        gen = nextGen()
        deliver(SessionStarted(gen))
    }

    fun failStart() = deliver(SessionStartFailed(gen, 2005))
    fun suspend() = deliver(SessionSuspended(gen, 1))

    /** A resume is a new session generation (§3.3). */
    fun resume() {
        gen = nextGen()
        deliver(SessionResumed(gen))
    }

    fun end(last: RemoteSnapshot? = null) = deliver(SessionEnded(gen, 0, last))

    fun loaded(load: Load, ok: Boolean = true, error: RemoteError? = null) =
        deliver(LoadResult(load.gen, load.seq, ok, if (ok) 0 else 2100, error))

    fun status(
        seq: Long?,
        state: ReceiverState,
        positionMs: Long? = 0,
        idleReason: IdleReason = IdleReason.NONE,
        durationMs: Long? = 20_000,
        gen: Long = this.gen,
    ) = deliver(Status(gen, RemoteSnapshot(seq, state, idleReason, positionMs, clock.now(), 1.0, durationMs)))

    fun mediaFailed(seq: Long, detailedCode: Int) = deliver(MediaFailed(gen, seq, RemoteError("ERROR", null, detailedCode)))
}

/**
 * The delivery without a server (§9, FakeDelivery): Ready with a fake URL, or the failure the test
 * sets for the next load; results can be held and released later (results after cancellation).
 */
internal class FakeDelivery : DeliveryPort {
    val prepared = CopyOnWriteArrayList<Pair<Long, MediaItem>>()
    @Volatile var nextFailure: RemoteFailureSignal.Delivery? = null
    /** The format verdict every load reports (D5): what CastFormatPolicy would say about the file. */
    @Volatile var support = ReceiverSupport.DOCUMENTED
    @Volatile var hold = false
    /** Point 4: an entry with a cover gets an image URL naming that entry (so a mixed-up meta shows). */
    @Volatile var covers = false
    @Volatile var stopped = false
    val outcomes = HashMap<Long, HttpOutcome>()
    private val held = CopyOnWriteArrayList<() -> Unit>()

    override fun prepare(gen: Long, seq: Long, entry: MediaItem, onResult: (DeliveryResult) -> Unit) {
        prepared += seq to entry
        val failure = nextFailure.also { nextFailure = null }
        val image = if (covers && entry.mediaMetadata.artworkUri != null) "http://fake/c/${entry.entryId()}" else null
        val result = if (failure != null) DeliveryResult.Failed(gen, seq, failure) else DeliveryResult.Ready(gen, seq, "http://fake/m/$seq", "audio/mpeg", support, image)
        if (hold) held += { onResult(result) } else onResult(result)
    }

    fun releaseHeld() {
        val pending = held.toList()
        held.clear()
        pending.forEach { it() }
    }

    override fun httpOutcome(seq: Long): HttpOutcome = synchronized(outcomes) { outcomes[seq] } ?: HttpOutcome.NO_REQUEST

    override fun stopAll() {
        stopped = true
    }
}
