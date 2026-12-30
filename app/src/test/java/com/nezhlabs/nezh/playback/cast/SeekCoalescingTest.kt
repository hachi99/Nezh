package com.nezhlabs.nezh.playback.cast

import org.junit.Assert.assertEquals
import org.junit.Test

class SeekCoalescingTest {

    @Test
    fun aSeekWithNothingInFlightGoesNow() {
        assertEquals(SeekStep(SeekGate(inFlight = true), sendMs = 5_000), SeekGate.IDLE.request(5_000))
    }

    @Test
    fun rapidSeeksKeepOnlyTheLatestTarget() {
        // TrackScan seeks every 200 ms: one in flight, later targets replace the pending one.
        var step = SeekGate.IDLE.request(1_000)
        val sent = mutableListOf(step.sendMs)
        for (target in listOf(2_000L, 3_000L, 4_000L)) {
            step = step.gate.request(target)
            sent += step.sendMs
        }
        assertEquals(listOf(1_000L, null, null, null), sent)
        assertEquals(SeekGate(inFlight = true, pendingMs = 4_000), step.gate)

        step = step.gate.settled()
        assertEquals(SeekStep(SeekGate(inFlight = true), sendMs = 4_000), step)
        step = step.gate.settled()
        assertEquals(SeekStep(SeekGate.IDLE, sendMs = null), step)
    }

    @Test
    fun settlingWithNothingInFlightSendsNothing() {
        assertEquals(SeekStep(SeekGate.IDLE, sendMs = null), SeekGate.IDLE.settled())
    }
}
