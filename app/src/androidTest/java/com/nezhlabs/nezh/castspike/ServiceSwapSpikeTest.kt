package com.nezhlabs.nezh.castspike

import android.content.ComponentName
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.castspike.SpikeSupport.await
import com.nezhlabs.nezh.castspike.SpikeSupport.entry
import com.nezhlabs.nezh.castspike.SpikeSupport.log
import com.nezhlabs.nezh.castspike.SpikeSupport.on
import com.nezhlabs.nezh.castspike.SpikeSupport.onMain
import com.nezhlabs.nezh.castspike.SpikeSupport.shell
import com.nezhlabs.nezh.playback.PlaybackService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cast S1 spike (Stage 6-R §10, checks 3 and 4): the media notification and media keys follow a
 * swapped session player. Only a MediaSessionService posts Media3's notification, and a test
 * service cannot run in the app's process without a manifest change, so this uses Nezh's real
 * PlaybackService, unmodified. Its session is found in Media3's own registry of sessions
 * (MediaSession.SESSION_ID_TO_SESSION_MAP, private: read by reflection, here only) and swapped on
 * its own thread (NezhPlayback). Evidence: `adb logcat -s NezhCastS1`.
 */
@RunWith(AndroidJUnit4::class)
class ServiceSwapSpikeTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val disconnects = AtomicInteger()
    private var controller: MediaController? = null
    private val pauseLabel = context.getString(androidx.media3.session.R.string.media3_controls_pause_description)
    private val playLabel = context.getString(androidx.media3.session.R.string.media3_controls_play_description)

    @After
    fun tearDown() {
        controller?.let { c -> onMain { c.stop(); c.clearMediaItems(); c.release() } }
    }

    /** The running PlaybackService's session and its thread (NezhPlayback), without touching the session off its thread. */
    private fun serviceSession(): Pair<MediaSession, Handler> {
        val thread = Thread.getAllStackTraces().keys.single { it.name == "NezhPlayback" } as HandlerThread
        val field = MediaSession::class.java.getDeclaredField("SESSION_ID_TO_SESSION_MAP").apply { isAccessible = true }
        val lock = MediaSession::class.java.getDeclaredField("STATIC_LOCK").apply { isAccessible = true }.get(null)!!
        val sessions = synchronized(lock) { (field.get(null) as Map<*, *>).values.filterIsInstance<MediaSession>() }
        val handler = Handler(thread.looper)
        val session = sessions.single { s -> on(handler) { s.player.applicationLooper == thread.looper } }
        return session to handler
    }

    /** This app's platform playback state in `dumpsys media_session`: its number and the raw line. */
    private fun platformState(): Pair<Int?, String> {
        val dump = shell("dumpsys media_session")
        val at = dump.indexOf("package=${SpikeSupport.packageName}")
        if (at < 0) return null to "no session of the app"
        val line = dump.substring(at).lineSequence().firstOrNull { "state=PlaybackState" in it }?.trim() ?: return null to "no state line"
        val number = Regex("""state=PlaybackState \{state=\D*(\d+)""").find(line)?.groupValues?.get(1)?.toInt()
        return number to line.take(140)
    }

    /** This app's media notification in `dumpsys notification`, or null. */
    private fun notification(): String? {
        val dump = shell("dumpsys notification --noredact")
        return dump.split("NotificationRecord(").drop(1).firstOrNull { "pkg=${SpikeSupport.packageName}" in it.substringBefore("\n") }
            ?.substringBefore("NotificationRecord(")
    }

    /** The session the system sends media keys to, as `dumpsys media_session` names it. */
    private fun mediaButtonSession(): String =
        shell("dumpsys media_session").lines().filter { "button session" in it.lowercase() || "media button" in it.lowercase() }
            .joinToString(" | ") { it.trim() }.ifEmpty { "media button session: not listed" }

    private fun foreground(): String =
        shell("dumpsys activity services ${SpikeSupport.packageName}/com.nezhlabs.nezh.playback.PlaybackService")
            .lines().firstOrNull { "isForeground=" in it }?.trim() ?: "isForeground=? (not listed)"

    @Test
    fun theNotificationAndMediaKeysFollowTheSwappedPlayer() {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        controller = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) { disconnects.incrementAndGet() }
            })
            .buildAsync().get(10, TimeUnit.SECONDS)
        val c = controller!!
        onMain { c.setMediaItems(listOf(entry("mp3_cbr_tagged.mp3"), entry("mp3_cbr_untagged.mp3"), entry("mp3_vbr_xing.mp3"))); c.prepare(); c.play() }
        assertTrue("the real service plays locally", await(10_000) { onMain { c.isPlaying } })
        assertTrue("its notification exists", await(10_000) { notification() != null })
        log("check 3 local: platformState=${platformState()} ${foreground()} notificationHasPause=${notification()?.contains(pauseLabel)}")

        // Positive control for check 4: the same keys on the local player, before any swap.
        log("check 4 control: ${SpikeSupport.dispatchMediaKey("pause")}")
        val localPause = await(5_000) { onMain { !c.isPlaying } }
        log("check 4 control: ${SpikeSupport.dispatchMediaKey("play")}")
        val localPlay = await(5_000) { onMain { c.isPlaying } }
        log("check 4 control on the local player: pause=$localPause play=$localPlay ${mediaButtonSession()}")
        val keysWorkLocally = localPause && localPlay

        val (session, handler) = serviceSession()
        val original = on(handler) { session.player }
        val spy = on(handler) {
            original.pause()
            original.stop()
            SpyRemotePlayer(original).also {
                it.setRemote(true, 12_000)
                session.setPlayer(it)
            }
        }
        fun modelIdle() = on(handler) { original.playbackState == Player.STATE_IDLE && !original.playWhenReady }

        // Check 3: the notification and the platform session follow the swapped player.
        assertTrue("check 3: platform session PLAYING (3) from the swapped player", await(5_000) { platformState().first == 3 })
        assertTrue("check 3: notification offers Pause", await(5_000) { notification()?.contains(pauseLabel) == true })
        log("check 3 swapped playing: platformState=${platformState()} ${foreground()} model idle=${modelIdle()}")
        on(handler) { spy.setRemote(false) }
        assertTrue("check 3: platform session PAUSED (2)", await(5_000) { platformState().first == 2 })
        assertTrue("check 3: notification offers Play", await(5_000) { notification()?.contains(playLabel) == true })
        log("check 3 swapped paused: platformState=${platformState()} ${foreground()}")
        log("check 3 notification excerpt: ${notification()?.lines()?.filter { "\"" in it || "actions" in it }?.take(8)?.joinToString(" | ") { it.trim() }}")

        // Check 4: media keys, as the system sends them (headsets and Bluetooth go the same way).
        // Every key is sent and recorded before asserting, with the system's media-button session.
        log("check 4: ${mediaButtonSession()}")
        val results = LinkedHashMap<String, Boolean>()
        for ((key, expected) in listOf("play" to "play", "pause" to "pause", "next" to "seekToNext")) {
            val before = spy.calls.size
            log("check 4: ${SpikeSupport.dispatchMediaKey(key)}")
            val arrived = await(5_000) { spy.calls.drop(before).any { it.startsWith(expected) || (expected == "play" && it == "setPlayWhenReady(true)") || (expected == "pause" && it == "setPlayWhenReady(false)") } }
            results[key] = arrived
            log("check 4: key=$key arrived=$arrived calls=${spy.calls.drop(before)} model idle=${modelIdle()} platformState=${platformState().first} ${mediaButtonSession()}")
        }
        assertTrue("check 4: model still idle after the keys", modelIdle())
        assertTrue("check 4: keys do not even reach the local player here (positive control failed); results on the swapped player $results", keysWorkLocally)
        assertTrue("check 4: every key reached the swapped player: $results (calls ${spy.calls})", results.values.all { it })

        // Back to the local player.
        on(handler) { session.setPlayer(original) }
        val spyCalls = spy.calls.size
        onMain { c.prepare(); c.play() }
        assertTrue("local plays again", await(10_000) { onMain { c.isPlaying } })
        assertTrue("notification offers Pause again", await(5_000) { notification()?.contains(pauseLabel) == true })
        assertEquals("no disconnection", 0, disconnects.get())
        assertEquals("after the swap back, commands go to the local player, not the spy", spyCalls, spy.calls.size)
        assertFalse("model plays locally again", modelIdle())
        log("back to local: platformState=${platformState()} ${foreground()} disconnects=${disconnects.get()}")
    }
}
