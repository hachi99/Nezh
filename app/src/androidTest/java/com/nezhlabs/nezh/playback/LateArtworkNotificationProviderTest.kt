package com.nezhlabs.nezh.playback

import android.app.Notification
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.collect.ImmutableList
import com.nezhlabs.nezh.castspike.SpikeSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * D1, R1: what [LateArtworkNotificationProvider] does with a notification that Media3's provider
 * finishes late (its cover loaded). The delegate holds the late callback so the test decides when,
 * and how often, it comes back; the session is real, so the cover is read as the wrapper reads it.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class LateArtworkNotificationProviderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession

    private val delegate = HoldingProvider()
    private var remote = false
    private var refreshes = 0
    private val forwarded = mutableListOf<MediaNotification>()
    private val provider = LateArtworkNotificationProvider(delegate, { remote }, { refreshes++ })

    @Suppress("DEPRECATION") // An empty platform notification is enough here.
    private val late = MediaNotification(LATE_ID, Notification())

    /** Media3's own action factory is internal; the delegate never uses it. */
    private val actions = Proxy.newProxyInstance(
        MediaNotification.ActionFactory::class.java.classLoader,
        arrayOf(MediaNotification.ActionFactory::class.java),
    ) { _, _, _ -> null } as MediaNotification.ActionFactory

    @Before
    fun createSession() = SpikeSupport.onMain {
        player = ExoPlayer.Builder(context).build()
        session = MediaSession.Builder(context, player).setId("late-artwork-${UUID.randomUUID()}").build()
    }

    @After
    fun releaseSession() = SpikeSupport.onMain {
        session.release()
        player.release()
    }

    private fun showCover(cover: String) = SpikeSupport.onMain {
        player.setMediaItem(
            MediaItem.Builder().setMediaId(cover).setUri(Uri.parse("file:///nothing.mp3"))
                .setMediaMetadata(MediaMetadata.Builder().setArtworkUri(Uri.parse(cover)).build())
                .build(),
        )
    }

    /** Media3 builds the notification (the cover still loading), then the cover comes back late. */
    private fun buildThenLate() = SpikeSupport.onMain {
        provider.createNotification(session, ImmutableList.of(), actions) { forwarded += it }
        delegate.callbacks.last().onNotificationChanged(late)
    }

    @Test
    fun inLocalModeTheLateNotificationIsForwardedUnchanged() {
        showCover("file:///covers/a.jpg")
        buildThenLate()
        buildThenLate()
        assertEquals(2, forwarded.size)
        assertSame(late, forwarded[0])
        assertEquals(0, refreshes)
    }

    @Test
    fun inRemoteModeAnUpdateIsAskedForInsteadOfTheLateNotification() {
        remote = true
        showCover("file:///covers/a.jpg")
        buildThenLate()
        assertEquals(1, refreshes)
        assertEquals("Media3's late path is never reached in remote mode", 0, forwarded.size)
    }

    @Test
    fun aCoverThatKeepsComingBackLateAsksForOneUpdateOnly() {
        remote = true
        showCover("file:///covers/a.jpg")
        // As if the cache never served it: every rebuild comes back late again.
        repeat(5) { buildThenLate() }
        assertEquals(1, refreshes)
        assertEquals(0, forwarded.size)
    }

    @Test
    fun anotherCoverAsksForItsOwnUpdate() {
        remote = true
        showCover("file:///covers/a.jpg")
        buildThenLate()
        showCover("file:///covers/b.jpg")
        buildThenLate()
        assertEquals(2, refreshes)
    }

    @Test
    fun backInLocalModeLateNotificationsAreForwardedAgain() {
        remote = true
        showCover("file:///covers/a.jpg")
        buildThenLate()
        remote = false
        buildThenLate()
        assertEquals(1, refreshes)
        assertEquals(1, forwarded.size)
    }

    /** Returns a notification at once and keeps the late callback, as Media3's provider does while a cover loads. */
    private class HoldingProvider : MediaNotification.Provider {
        val callbacks = mutableListOf<MediaNotification.Provider.Callback>()

        @Suppress("DEPRECATION")
        override fun createNotification(
            mediaSession: MediaSession,
            mediaButtonPreferences: ImmutableList<CommandButton>,
            actionFactory: MediaNotification.ActionFactory,
            onNotificationChangedCallback: MediaNotification.Provider.Callback,
        ): MediaNotification {
            callbacks += onNotificationChangedCallback
            return MediaNotification(LATE_ID, Notification())
        }

        override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle): Boolean = false

        override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
            throw UnsupportedOperationException("not used by the wrapper's late path")
    }

    private companion object {
        const val LATE_ID = 4242
    }
}
