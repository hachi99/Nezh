package com.nezhlabs.nezh.playback.cast

/**
 * Remote seek coalescing (stage6r-b1-design.md §3.5): at most one seek in flight; later targets
 * replace the pending one. The seek in flight is settled by the next status for the current load,
 * or by the controller's single delayed task. A new load starts from [IDLE].
 */
internal data class SeekGate(val inFlight: Boolean = false, val pendingMs: Long? = null) {

    /** The user asked for [positionMs]. */
    fun request(positionMs: Long): SeekStep =
        if (inFlight) SeekStep(copy(pendingMs = positionMs), sendMs = null) else SeekStep(SeekGate(inFlight = true), sendMs = positionMs)

    /** The seek in flight is settled: the pending target, if any, goes now. */
    fun settled(): SeekStep =
        if (pendingMs != null) SeekStep(SeekGate(inFlight = true), sendMs = pendingMs) else SeekStep(IDLE, sendMs = null)

    companion object {
        val IDLE = SeekGate()
    }
}

/** The gate after a step, and the position to send now (null: send nothing). */
internal data class SeekStep(val gate: SeekGate, val sendMs: Long?)
