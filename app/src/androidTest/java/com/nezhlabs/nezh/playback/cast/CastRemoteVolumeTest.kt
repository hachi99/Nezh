package com.nezhlabs.nezh.playback.cast

import androidx.media3.common.DeviceInfo
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Remote volume (owner-approved 2026-12-22): in remote mode the session's device volume is the
 * receiver's (as it reports it), and setting it sends commands to the receiver; in local mode
 * nothing changes. Seen from a MediaController, as the system's volume keys and panel see it.
 * FakeCastLink receiver.
 */
@RunWith(AndroidJUnit4::class)
internal class CastRemoteVolumeTest : RemoteModeHarness() {
    private val clock = FakeClock()
    private val link by lazy { FakeCastLink(hub, clock) }
    private val delivery = FakeDelivery()

    private fun connect() {
        val config = CastSessionConfig(link, delivery, reconnectWindowMs = 30_000, stopConfirmationWindowMs = 800, seekSettleMs = 300, clock = clock::now, stallWindowMs = 60_000)
        assertTrue(hub.connect(config))
        awaitState(CastModeState.CONNECTING)
        link.startSession()
    }

    private fun castPlaying(): Load {
        playLocally()
        connect()
        val load = link.await<Load>()
        link.loaded(load)
        link.status(load.seq, ReceiverState.PLAYING, 1_000)
        awaitState(CastModeState.REMOTE_PLAYING)
        return load
    }

    private fun volume(level: Double, muted: Boolean = false, steps: Int = 20, fixed: Boolean = false, gen: Long = link.gen) =
        link.deliver(VolumeChanged(gen, RemoteVolume(level, muted, steps, fixed)))

    private fun canSetVolume() = onMain { c.isCommandAvailable(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS) }

    @Test
    fun theReceiversVolumeIsTheSessionsDeviceVolumeInRemoteModeOnly() {
        playLocally()
        assertEquals("local: the phone", DeviceInfo.PLAYBACK_TYPE_LOCAL, onMain { c.deviceInfo.playbackType })
        connect()
        val load = link.await<Load>()
        link.loaded(load)
        link.status(load.seq, ReceiverState.PLAYING, 1_000)
        awaitState(CastModeState.REMOTE_PLAYING)
        // Remote, volume not reported yet: no volume offered (as before this change).
        await("remote device") { onMain { c.deviceInfo.playbackType } == DeviceInfo.PLAYBACK_TYPE_REMOTE }
        assertFalse(canSetVolume())
        volume(0.5)
        await("the receiver's range") { onMain { c.deviceInfo.maxVolume } == 20 }
        assertEquals(10, onMain { c.deviceVolume })
        assertFalse(onMain { c.isDeviceMuted })
        assertTrue(canSetVolume())
        // Back to local: the phone's device again, and no command reaches the receiver.
        link.end()
        awaitState(CastModeState.LOCAL)
        await("local device") { onMain { c.deviceInfo.playbackType } == DeviceInfo.PLAYBACK_TYPE_LOCAL }
        assertTrue("nothing sent to the receiver", link.sent<SetVolume>().isEmpty() && link.sent<SetMuted>().isEmpty())
    }

    @Test
    fun settingTheVolumeAndMuteSendsThemToTheReceiverWithinItsRange() {
        castPlaying()
        volume(0.5)
        await("range") { canSetVolume() }
        onMain { c.setDeviceVolume(15, 0) }
        assertEquals(0.75, link.await<SetVolume>().level, 1e-9)
        // The ends of the receiver's range (a MediaController itself drops values outside it).
        onMain { c.setDeviceVolume(20, 0) }
        assertEquals("the maximum", 1.0, link.await<SetVolume> { it.level == 1.0 }.level, 1e-9)
        onMain { c.setDeviceVolume(0, 0) }
        assertEquals("the minimum", 0.0, link.await<SetVolume> { it.level == 0.0 }.level, 1e-9)
        // Steps from what the receiver last reported (10 of 20): one up, one down.
        onMain { c.increaseDeviceVolume(0) }
        assertEquals(0.55, link.await<SetVolume> { it.level > 0.5 && it.level < 0.6 }.level, 1e-9)
        onMain { c.decreaseDeviceVolume(0) }
        assertEquals(0.45, link.await<SetVolume> { it.level > 0.4 && it.level < 0.5 }.level, 1e-9)
        onMain { c.setDeviceMuted(true, 0) }
        assertTrue(link.await<SetMuted>().muted)
        onMain { c.setDeviceMuted(false, 0) }
        assertFalse(link.await<SetMuted> { !it.muted }.muted)
        assertFalse("never the local player", local().playWhenReady)
    }

    @Test
    fun aChangeMadeByAnotherControllerIsShown() {
        castPlaying()
        volume(0.5)
        await("10") { onMain { c.deviceVolume } == 10 }
        volume(0.2, muted = true)
        await("the receiver's new volume") { onMain { c.deviceVolume == 4 && c.isDeviceMuted } }
        volume(1.0)
        await("max, unmuted") { onMain { c.deviceVolume == 20 && !c.isDeviceMuted } }
    }

    @Test
    fun aReceiverWithAFixedVolumeOffersNoVolumeControl() {
        castPlaying()
        volume(0.5, fixed = true)
        afterControllerDelay(200)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_REMOTE, onMain { c.deviceInfo.playbackType })
        assertEquals(0, onMain { c.deviceInfo.maxVolume })
        assertFalse(canSetVolume())
        onPlayer { it.setVolume(0.9) }
        afterControllerDelay(200)
        assertTrue(link.sent<SetVolume>().isEmpty())
    }

    @Test
    fun whileSuspendedOrAfterTheEndNoVolumeCommandIsSent() {
        castPlaying()
        volume(0.5)
        await("range") { canSetVolume() }
        link.suspend()
        awaitState(CastModeState.SUSPENDED)
        await("no volume while suspended") { !canSetVolume() }
        onPlayer { it.setVolume(0.9) }
        link.end()
        awaitState(CastModeState.LOCAL)
        onPlayer { it.setVolume(0.9) }
        onPlayer { it.setMuted(true) }
        afterControllerDelay(200)
        assertTrue(link.sent<SetVolume>().isEmpty() && link.sent<SetMuted>().isEmpty())
        assertFalse(local().playWhenReady)
    }

    @Test
    fun aVolumeReportOfAnotherSessionIsDropped() {
        castPlaying()
        val first = link.gen
        volume(0.5)
        await("10") { onMain { c.deviceVolume } == 10 }
        // A report of an earlier session generation (late) changes nothing.
        volume(0.9, gen = first - 1)
        afterControllerDelay(200)
        assertEquals(10, onMain { c.deviceVolume })
        // After the session ends, its late report does not reach the local device.
        link.end()
        awaitState(CastModeState.LOCAL)
        volume(0.9, gen = first)
        afterControllerDelay(200)
        assertEquals(DeviceInfo.PLAYBACK_TYPE_LOCAL, onMain { c.deviceInfo.playbackType })
        assertEquals(null, onPlayer { it.volume })
    }
}
