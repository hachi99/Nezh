package com.nezhlabs.nezh.playback

import com.nezhlabs.nezh.playback.LateArtworkGate.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class LateArtworkGateTest {
    private val gate = LateArtworkGate()

    @Test
    fun localModeAlwaysForwardsTheLateNotification() {
        repeat(3) {
            gate.building("file:///a.jpg")
            assertEquals(Action.FORWARD, gate.late("file:///a.jpg", remote = false))
        }
    }

    @Test
    fun remoteModeAsksForOneUpdateInsteadOfForwarding() {
        gate.building("file:///a.jpg")
        assertEquals(Action.REFRESH, gate.late("file:///a.jpg", remote = true))
    }

    @Test
    fun theSameCoverComingBackLateAgainIsDroppedSoUpdatesCannotLoop() {
        // A cache that never serves the cover: every update would come back late.
        gate.building("file:///a.jpg")
        assertEquals(Action.REFRESH, gate.late("file:///a.jpg", remote = true))
        repeat(5) {
            gate.building("file:///a.jpg")
            assertEquals(Action.DROP, gate.late("file:///a.jpg", remote = true))
        }
    }

    @Test
    fun anotherCoverAllowsAnUpdateAgain() {
        gate.building("file:///a.jpg")
        assertEquals(Action.REFRESH, gate.late("file:///a.jpg", remote = true))
        gate.building("file:///b.jpg")
        assertEquals(Action.REFRESH, gate.late("file:///b.jpg", remote = true))
        gate.building("file:///a.jpg")
        assertEquals(Action.REFRESH, gate.late("file:///a.jpg", remote = true))
    }

    @Test
    fun aStaleLateNotificationOfAnEarlierCoverStillCounts() {
        gate.building("file:///a.jpg")
        gate.building("file:///b.jpg")
        assertEquals(Action.REFRESH, gate.late("file:///a.jpg", remote = true))
        assertEquals(Action.REFRESH, gate.late("file:///b.jpg", remote = true))
        assertEquals(Action.DROP, gate.late("file:///b.jpg", remote = true))
    }

    @Test
    fun embeddedCoversAreComparedByIdentity() {
        val data = byteArrayOf(1, 2, 3)
        gate.building(data)
        assertEquals(Action.REFRESH, gate.late(data, remote = true))
        assertEquals(Action.DROP, gate.late(data, remote = true))
        // Equal bytes in another array: another cover for the gate (one more update, still bounded).
        val copy = data.copyOf()
        gate.building(copy)
        assertEquals(Action.REFRESH, gate.late(copy, remote = true))
    }

    @Test
    fun goingBackToLocalForwardsAgain() {
        gate.building("file:///a.jpg")
        assertEquals(Action.REFRESH, gate.late("file:///a.jpg", remote = true))
        assertEquals(Action.FORWARD, gate.late("file:///a.jpg", remote = false))
    }
}
