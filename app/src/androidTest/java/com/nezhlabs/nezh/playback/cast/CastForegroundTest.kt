package com.nezhlabs.nezh.playback.cast

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.MainActivity
import com.nezhlabs.nezh.playback.PlaybackService
import com.nezhlabs.nezh.playback.TestCoverProvider
import com.nezhlabs.nezh.playback.preparedForQueue
import com.nezhlabs.nezh.playback.queueItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * D1 (stage7-d1-d2-fix-design.md): while remote mode lasts, PlaybackService stays started and in the
 * foreground, even with the receiver paused and no screen bound; when local playback is back, the
 * service's own lifecycle applies again. Measured on hardware before the fix: with the receiver
 * paused, leaving the last screen destroyed the service, and that ended the cast session.
 *
 * A receiver paused after playing is not tested here: Media3 keeps the foreground for a while after a
 * pause (its foreground timeout), longer than a test can wait, so such a test passes without D1.
 *
 * Also R1 (a cover loaded late, which Media3 applies outside onUpdateNotificationAsync), R2 (an
 * emptied remote queue ends casting) and the task removed while the receiver is paused.
 */
@RunWith(AndroidJUnit4::class)
internal class CastForegroundTest : RemoteModeHarness() {
    private val clock = FakeClock()
    private val link by lazy { FakeCastLink(hub, clock) }
    private val delivery = FakeDelivery()

    private fun connect() {
        val config = CastSessionConfig(link, delivery, reconnectWindowMs = 1_500, stopConfirmationWindowMs = 800, seekSettleMs = 300, clock = clock::now)
        assertTrue(hub.connect(config))
        awaitState(CastModeState.CONNECTING)
        link.startSession()
    }

    /** Remote mode with the receiver paused on the first entry, never having played (the hardware case). */
    private fun castPausedNeverPlayed(items: List<MediaItem>? = null): Load {
        if (items == null) {
            playLocally(play = false)
        } else {
            onMain {
                c.setMediaItems(items, 0, 0)
                c.prepare()
                c.playWhenReady = false
            }
            await("local ready") { onMain { c.playbackState == Player.STATE_READY } }
        }
        connect()
        val load = link.await<Load>()
        link.loaded(load)
        link.status(load.seq, ReceiverState.PAUSED, 0)
        awaitState(CastModeState.REMOTE_PAUSED)
        return load
    }

    @Suppress("DEPRECATION") // Still returns the caller's own services, which is all this needs.
    private fun serviceRecord(): ActivityManager.RunningServiceInfo? =
        context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
            .firstOrNull { it.service.className == PlaybackService::class.java.name }

    private fun isForeground(): Boolean = serviceRecord()?.foreground == true

    /** Releases every controller this test holds: no screen is bound to the service any more. */
    private fun releaseScreens() {
        onMain { c.release() }
    }

    /** A new controller, as a screen coming back (the harness's teardown needs one). */
    private fun reconnectScreen() {
        val future = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        c = future.get(10, TimeUnit.SECONDS)
    }

    /** The service stays alive for the whole [windowMs]: it is checked throughout, not once at the end. */
    private fun assertStaysAlive(windowMs: Long) {
        val end = SystemClock.elapsedRealtime() + windowMs
        while (SystemClock.elapsedRealtime() < end) {
            assertTrue("PlaybackService was destroyed", serviceRecord() != null)
            SystemClock.sleep(100)
        }
    }

    /** The service stays in the foreground for the whole [windowMs]. */
    private fun assertStaysForeground(windowMs: Long) {
        val end = SystemClock.elapsedRealtime() + windowMs
        while (SystemClock.elapsedRealtime() < end) {
            assertTrue("PlaybackService left the foreground", isForeground())
            SystemClock.sleep(50)
        }
    }

    // --- Media3's notification ---------------------------------------------------------------------

    private fun mediaNotification(): StatusBarNotification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) }

    /** The cover as posted: API 37 keeps it only in the extras (Notification.largeIcon is null there). */
    @Suppress("DEPRECATION") // Bundle.get: the value is an Icon or a Bitmap depending on the API level.
    private fun hasCover(): Boolean = mediaNotification()?.notification?.let { it.largeIcon != null || it.extras.get(Notification.EXTRA_LARGE_ICON) != null } == true

    /** How many times the notification was posted during [windowMs] (each post has its own time). */
    private fun postsDuring(windowMs: Long): Int {
        val times = HashSet<Long>()
        val end = SystemClock.elapsedRealtime() + windowMs
        while (SystemClock.elapsedRealtime() < end) {
            mediaNotification()?.let { times += it.postTime }
            SystemClock.sleep(10)
        }
        return times.size
    }

    private fun shownTitle(): String? = mediaNotification()?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    /** The title the notification shows for an untagged fixture: its file name without extension. */
    private fun title(name: String) = name.substringBeforeLast('.')

    /**
     * Waits until the notification shows [title] and has not been posted again for 1 s. Android drops
     * a package's notification posts above about 5 per second ("Shedding", seen on API 37) and never
     * retries them; entering remote mode posts a burst, so the update a test watches must not start
     * inside it.
     */
    private fun awaitNotificationSettled(title: String) {
        await("the notification shows $title", 10_000) { shownTitle() == title }
        var last = mediaNotification()?.postTime
        var since = SystemClock.elapsedRealtime()
        await("the notification settled", 10_000) {
            val now = mediaNotification()?.postTime
            if (now != last) {
                last = now
                since = SystemClock.elapsedRealtime()
            }
            SystemClock.elapsedRealtime() - since >= 1_000
        }
    }

    /** A cover file of this run (a new name, so no cache from an earlier test holds it). */
    private fun coverUri(content: ByteArray? = null): String {
        val file = File(context.cacheDir, "r1-cover-${UUID.randomUUID()}.png")
        if (content != null) {
            file.writeBytes(content)
        } else {
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return Uri.fromFile(file).toString()
    }

    /** Fixtures without an embedded cover (mp3_cbr_tagged has one: make_audio_fixtures.py). */
    private val uncovered = listOf("mp3_cbr_untagged.mp3", "mp3_vbr_xing.mp3", "mp3_partial_tags.mp3")

    /** A queue entry for fixture [name] whose cached cover is [cover] (as the library's index gives it). */
    private fun entryWithCover(name: String, cover: String): MediaItem {
        val audio = checkNotNull(entry(name).requestMetadata.mediaUri)
        return checkNotNull(queueItem("track:cover:$name", audio, name.substringBeforeLast('.'), name, cover).preparedForQueue())
    }

    // --- D1 ---------------------------------------------------------------------------------------

    @Test
    fun aPausedRemoteSessionKeepsTheServiceInTheForegroundWithNoScreenBound() {
        castPausedNeverPlayed()
        await("foreground while remote, paused") { isForeground() }
        releaseScreens()
        // Before D1 the service was destroyed right after the last unbind, ending the session.
        assertStaysAlive(3_000)
        assertTrue("still in the foreground", isForeground())
        assertEquals(CastModeState.REMOTE_PAUSED, onPlayer { it.state })
        assertTrue("the session was not ended: ${link.commands}", link.sent<EndSession>().isEmpty())
        reconnectScreen()
    }

    @Test
    fun returningToLocalGivesUpTheForeground() {
        castPausedNeverPlayed()
        await("foreground while remote") { isForeground() }
        hub.stopCasting()
        awaitState(CastModeState.LOCAL, timeoutMs = 10_000)
        // Local paused: the service's own lifecycle again, which keeps no foreground while nothing plays.
        await("no foreground once local is back") { !isForeground() }
        assertTrue(onMain { !c.playWhenReady })
    }

    // --- R1: a cover that arrives late ---------------------------------------------------------------

    /**
     * Jumps to entry [index] and waits until its cover [id] is loading (held by [TestCoverProvider])
     * and the notification Media3 posted at once, without the cover, has settled.
     */
    private fun jumpToHeldCover(index: Int, id: String) {
        onMain { c.seekTo(index, 0) }
        await("the cover is loading") { TestCoverProvider.wasOpened(context, id) }
        awaitNotificationSettled(title(uncovered[index]))
        assertFalse("the cover is not there yet", hasCover())
    }

    @Test
    fun aLateCoverWhileRemoteAndPausedKeepsTheForeground() {
        val id = UUID.randomUUID().toString()
        val load = castPausedNeverPlayed(listOf(entry(uncovered[0]), entryWithCover(uncovered[1], TestCoverProvider.uri(id).toString())))
        await("foreground while remote, paused") { isForeground() }
        awaitNotificationSettled(title(uncovered[0]))
        assertFalse("the first entry has no cover", hasCover())
        // Another entry while paused: its cover is still loading when Media3 builds the notification.
        jumpToHeldCover(1, id)
        link.await<Load> { it.seq > load.seq }
        assertTrue(isForeground())
        TestCoverProvider.release(context, id)
        await("the cover reached the notification") { hasCover() }
        // Media3's late path would leave the foreground here (receiver paused, never played).
        assertStaysForeground(1_500)
        assertTrue(link.sent<EndSession>().isEmpty())
    }

    @Test
    fun aCoverThatCannotLoadKeepsTheForegroundAndAsksForNoMoreUpdates() {
        val lateFailure = UUID.randomUUID().toString()
        val broken = entryWithCover(uncovered[1], coverUri(content = "not an image".toByteArray()))
        val missing = entryWithCover(uncovered[2], Uri.fromFile(File(context.cacheDir, "r1-missing-${UUID.randomUUID()}.png")).toString())
        val failsLate = entryWithCover(uncovered[0], TestCoverProvider.uri(lateFailure).toString())
        var load = castPausedNeverPlayed(listOf(entry(uncovered[0]), broken, missing, failsLate))
        await("foreground while remote, paused") { isForeground() }
        awaitNotificationSettled(title(uncovered[0]))
        assertFalse("the first entry has no cover", hasCover())
        for (index in 1..3) {
            if (index == 3) {
                onMain { c.seekTo(index, 0) }
                await("the cover is loading") { TestCoverProvider.wasOpened(context, lateFailure) }
                awaitNotificationSettled(title(uncovered[0]))
                TestCoverProvider.fail(context, lateFailure)
            } else {
                onMain { c.seekTo(index, 0) }
                awaitNotificationSettled(title(uncovered[index]))
            }
            load = link.await<Load> { it.seq > load.seq }
            // A failed cover is only logged by Media3: no late notification, so nothing is asked for.
            // A loop would post the notification again and again (Android lets a few through per second).
            val posts = postsDuring(2_000)
            assertTrue("the notification was posted $posts times in 2 s after entry $index (1 = no new post)", posts <= 2)
            assertTrue("still in the foreground", isForeground())
            assertFalse("no cover", hasCover())
        }
    }

    @Test
    fun inLocalModeALateCoverIsAppliedAsBefore() {
        // Paused, never played: Media3 shows the notification without the foreground, and the late
        // cover reaches it through Media3's own path (forwarded unchanged).
        val id = UUID.randomUUID().toString()
        onMain {
            c.setMediaItems(listOf(entry(uncovered[0]), entryWithCover(uncovered[1], TestCoverProvider.uri(id).toString())), 0, 0)
            c.prepare()
            c.playWhenReady = false
        }
        await("local ready") { onMain { c.playbackState == Player.STATE_READY } }
        awaitNotificationSettled(title(uncovered[0]))
        assertFalse(hasCover())
        jumpToHeldCover(1, id)
        TestCoverProvider.release(context, id)
        await("the cover reached the notification") { hasCover() }
        assertFalse("local and paused: no foreground, as before", isForeground())
        // Playing: Media3's foreground, the cover kept.
        onMain { c.play() }
        await("foreground while playing") { isForeground() }
        assertTrue(hasCover())
    }

    // --- R2: an emptied remote queue ----------------------------------------------------------------

    @Test
    fun emptyingTheQueueWhileRemoteEndsCastingAndComesBackPausedWithoutTheForeground() {
        val load = castPausedNeverPlayed()
        await("foreground while remote, paused") { isForeground() }
        onMain { c.clearMediaItems() }
        // «Dejar de enviar»'s path: the receiver stops, then the session ends.
        link.await<StopMedia> { it.seq == load.seq }
        link.status(load.seq, ReceiverState.IDLE, positionMs = null, idleReason = IdleReason.CANCELED)
        link.await<EndSession>()
        awaitState(CastModeState.LOCAL)
        val local = local()
        assertFalse("no local audio", local.playWhenReady)
        assertEquals(0, onPlayer { it.localPlayer.mediaItemCount })
        await("no foreground") { !isForeground() }
        await("no notification") { mediaNotification() == null }
    }

    // --- The task removed while the receiver is paused ----------------------------------------------

    @Test
    fun removingTheTaskWhileTheReceiverIsPausedEndsCasting() {
        val am = context.getSystemService(ActivityManager::class.java)
        // A task of an earlier run may still be listed (or be going away: its info then throws).
        // Removed before casting, so only the task this test opens exists while remote.
        fun nezhTasks() = am.appTasks.filter { task ->
            runCatching { task.taskInfo?.baseActivity?.className == MainActivity::class.java.name }.getOrDefault(false)
        }
        nezhTasks().forEach { runCatching { it.finishAndRemoveTask() } }
        await("no earlier Nezh task", 10_000) { nezhTasks().isEmpty() }
        castPausedNeverPlayed()
        await("foreground while remote, paused") { isForeground() }
        // Nezh's screen in a task of its own, as the user opens it.
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        await("Nezh's task", 10_000) { nezhTasks().size == 1 }
        releaseScreens()
        // Swiped away from Recents: nothing plays (the receiver is paused), so the service stops (S7 decision).
        nezhTasks().single().finishAndRemoveTask()
        link.await<EndSession>(timeoutMs = 10_000)
        await("service destroyed", 10_000) { serviceRecord() == null }
        reconnectScreen()
    }
}
