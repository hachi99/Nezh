package com.nezhlabs.nezh.playback

import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The local seams (stage6r-b1-design.md S4) make exactly the player calls Nezh made before they
 * existed. A recording player sits between them and a real ExoPlayer on the main looper.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackSeamsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var exo: ExoPlayer
    private lateinit var recorder: Recorder

    private class Recorder(player: Player) : ForwardingPlayer(player) {
        val calls = mutableListOf<String>()
        override fun prepare() { calls += "prepare"; super.prepare() }
        override fun play() { calls += "play"; super.play() }
        override fun pause() { calls += "pause"; super.pause() }
        override fun seekToNextMediaItem() { calls += "seekToNextMediaItem"; super.seekToNextMediaItem() }
    }

    private fun entry(name: String): MediaItem {
        val file = File(instrumentation.targetContext.cacheDir, "seams-$name")
        if (!file.exists()) instrumentation.context.assets.open("formats/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        return checkNotNull(queueItem("track:$name", Uri.fromFile(file), name, name, null).preparedForQueue())
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun awaitState(state: Int) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (onMain { exo.playbackState } != state && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        assertEquals(state, onMain { exo.playbackState })
    }

    @Before
    fun setUp() {
        onMain {
            exo = ExoPlayer.Builder(instrumentation.targetContext).setLooper(Looper.getMainLooper()).build()
            exo.volume = 0f
            recorder = Recorder(exo)
        }
    }

    @After
    fun tearDown() {
        onMain { exo.release() }
    }

    @Test
    fun playingAnIdlePlayerPreparesItFirst() {
        onMain {
            exo.setMediaItem(entry("mp3_cbr_tagged.mp3"))
            LocalTransport(recorder).playCurrent()
            assertEquals(listOf("prepare", "play"), recorder.calls)
            assertTrue(exo.playWhenReady)
        }
    }

    @Test
    fun playingAPreparedPlayerOnlyPlays() {
        onMain {
            exo.setMediaItem(entry("mp3_cbr_tagged.mp3"))
            exo.prepare()
        }
        awaitState(Player.STATE_READY)
        onMain {
            LocalTransport(recorder).playCurrent()
            assertEquals(listOf("play"), recorder.calls)
        }
    }

    @Test
    fun skippingAfterAFailureMovesToTheNextEntryAndPrepares() {
        onMain {
            exo.setMediaItems(listOf(entry("mp3_cbr_tagged.mp3"), entry("mp3_cbr_untagged.mp3")))
            LocalTransport(recorder).skipToNextAfterFailure()
            assertEquals(listOf("seekToNextMediaItem", "prepare"), recorder.calls)
            assertEquals(1, exo.currentMediaItemIndex)
        }
    }

    @Test
    fun pausingPausesAndPlayWhenReadyIsThePlayers() {
        onMain {
            exo.setMediaItem(entry("mp3_cbr_tagged.mp3"))
            exo.playWhenReady = true
            val transport = LocalTransport(recorder)
            assertTrue(transport.playWhenReady)
            transport.pause()
            assertEquals(listOf("pause"), recorder.calls)
            assertFalse(transport.playWhenReady)
        }
    }

    @Test
    fun thePositionSourceReadsTheLocalPlayerAsTheSessionWasSaved() {
        val items = listOf(entry("mp3_cbr_tagged.mp3"), entry("mp3_cbr_untagged.mp3"))
        onMain {
            val source = LocalPositionSource(exo)
            assertNull(source.currentEntryId)
            exo.setMediaItems(items, 1, 1_500)
            exo.prepare()
        }
        awaitState(Player.STATE_READY)
        onMain {
            val source = LocalPositionSource(exo)
            assertEquals(items[1].entryId(), source.currentEntryId)
            assertEquals(savedPosition(exo.currentPosition, exo.duration, ended = false), source.positionMs)
            assertFalse(source.playWhenReady)
            exo.playWhenReady = true
            assertTrue(source.playWhenReady)
        }
    }
}
