package com.nezhlabs.nezh.playback

import android.os.Bundle

/**
 * The sleep timer: playback pauses by itself at a chosen moment. Owned by [PlaybackService] (one
 * at most, on the player thread) and shown by Nezh's UI. Never saved: playback is always restored
 * paused, so an old timer would mean nothing after the process dies.
 */
sealed interface SleepTimer {
    /**
     * Pauses at [deadline], in [android.os.SystemClock.elapsedRealtime] time, which keeps counting
     * while the device sleeps and while playback is paused.
     */
    data class At(val deadline: Long) : SleepTimer {
        fun isDue(now: Long): Boolean = now >= deadline
        fun remainingMs(now: Long): Long = (deadline - now).coerceAtLeast(0)
    }

    /** Pauses when the song playing now ends, before the next one starts. */
    data object EndOfSong : SleepTimer
}

/** A timer the user chose; the service turns it into a [SleepTimer] when it receives it. */
sealed interface SleepTimerChoice {
    data class After(val durationMs: Long) : SleepTimerChoice
    data object EndOfSong : SleepTimerChoice

    fun startAt(now: Long): SleepTimer = when (this) {
        is After -> SleepTimer.At(now + durationMs)
        EndOfSong -> SleepTimer.EndOfSong
    }

    companion object {
        /** From a request's values; null (no timer) for neither, or for a duration that is not positive. */
        fun read(duration: Long?, endOfSong: Boolean): SleepTimerChoice? = when {
            endOfSong -> EndOfSong
            duration != null && duration > 0 -> After(duration)
            else -> null
        }
    }
}

/** [ms] as minutes and seconds ("14:59"), rounded up to the second: "0:00" only once it is due. */
internal fun remainingText(ms: Long): String {
    val seconds = (ms + 999) / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

private const val EXTRA_SLEEP_DEADLINE = "sleepDeadline"
private const val EXTRA_SLEEP_END_OF_SONG = "sleepEndOfSong"
private const val EXTRA_SLEEP_DURATION = "sleepDurationMs"

/** The timer as the service sends it to Nezh's UI; an empty bundle when there is none. */
internal fun SleepTimer?.toBundle(): Bundle = Bundle().apply {
    when (val timer = this@toBundle) {
        is SleepTimer.At -> putLong(EXTRA_SLEEP_DEADLINE, timer.deadline)
        SleepTimer.EndOfSong -> putBoolean(EXTRA_SLEEP_END_OF_SONG, true)
        null -> Unit
    }
}

internal fun sleepTimerOf(bundle: Bundle): SleepTimer? = when {
    bundle.getBoolean(EXTRA_SLEEP_END_OF_SONG) -> SleepTimer.EndOfSong
    bundle.containsKey(EXTRA_SLEEP_DEADLINE) -> SleepTimer.At(bundle.getLong(EXTRA_SLEEP_DEADLINE))
    else -> null
}

/** The UI's request: a choice, or null to switch the timer off. */
internal fun SleepTimerChoice?.toBundle(): Bundle = Bundle().apply {
    when (val choice = this@toBundle) {
        is SleepTimerChoice.After -> putLong(EXTRA_SLEEP_DURATION, choice.durationMs)
        SleepTimerChoice.EndOfSong -> putBoolean(EXTRA_SLEEP_END_OF_SONG, true)
        null -> Unit
    }
}

internal fun sleepTimerChoiceOf(bundle: Bundle): SleepTimerChoice? = SleepTimerChoice.read(
    duration = if (bundle.containsKey(EXTRA_SLEEP_DURATION)) bundle.getLong(EXTRA_SLEEP_DURATION) else null,
    endOfSong = bundle.getBoolean(EXTRA_SLEEP_END_OF_SONG),
)
