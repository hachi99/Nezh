package com.nezhlabs.nezh.playback.cast

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.playback.entryId
import com.nezhlabs.nezh.playback.preparedForQueue
import com.nezhlabs.nezh.playback.queueItem
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress

/**
 * Point 4, remote metadata (owner-approved 2026-12-22): each `Load` carries its own entry's title,
 * index tags and cover, never another entry's; the cover is served next to the audio under its own
 * token, never counted as the audio's HTTP outcome. FakeCastLink receiver; FakeDelivery, then the real
 * delivery over loopback with a raw socket client (the in-app ExoPlayer receiver ignores metadata).
 * The tracks are not in this app's library index, so every load must carry no artist or album.
 */
@RunWith(AndroidJUnit4::class)
internal class CastRemoteMetadataTest : RemoteModeHarness() {
    private val clock = FakeClock()
    private val link by lazy { FakeCastLink(hub, clock) }
    private val fake = FakeDelivery()
    private val covers = File(context.filesDir, "artwork")
    private val written = ArrayList<File>()

    @After
    fun removeCovers() {
        written.forEach(File::delete)
    }

    private fun connect(delivery: DeliveryPort = fake, stallWindowMs: Long = 60_000) {
        val config = CastSessionConfig(link, delivery, reconnectWindowMs = 1_500, stopConfirmationWindowMs = 800, seekSettleMs = 300, clock = clock::now, stallWindowMs = stallWindowMs)
        assertTrue(hub.connect(config))
        awaitState(CastModeState.CONNECTING)
        link.startSession()
    }

    /** A cover file in Nezh's own cover cache (removed after the test). */
    private fun cover(name: String, bytes: ByteArray = ByteArray(1_000) { (it * 7).toByte() }): File {
        covers.mkdirs()
        return File(covers, name).also { it.writeBytes(bytes); written += it }
    }

    /** A queue entry of [file] titled [title], with [cover] as its cached cover. */
    private fun item(title: String, cover: Uri?, file: String = "mp3_cbr_untagged.mp3"): MediaItem {
        val uri = checkNotNull(entry(file).requestMetadata.mediaUri)
        return checkNotNull(queueItem("track:meta:$title", uri, title, title, cover?.toString()).preparedForQueue())
    }

    private fun queue(items: List<MediaItem>, play: Boolean = true) {
        onMain {
            c.setMediaItems(items, 0, 0)
            c.prepare()
            c.playWhenReady = play
        }
        await("local queue") { onMain { c.mediaItemCount == items.size && c.playbackState == Player.STATE_READY } }
    }

    private fun Load.entry(): String = checkNotNull(RemoteContentId.parse(contentId)).entryId

    private fun entryIdAt(index: Int): String = onMain { checkNotNull(c.getMediaItemAt(index).entryId()) }

    // --- FakeDelivery: what each Load carries --------------------------------------------------------

    @Test
    fun aLoadCarriesItsOwnTitleAndCoverAndNoInventedTags() {
        fake.covers = true
        queue(listOf(item("Uno", Uri.parse("file:///cover/uno.jpg")), item("Dos", null)))
        connect()
        val first = link.await<Load>()
        assertEquals("Uno", first.meta.title)
        assertEquals("http://fake/c/${first.entry()}", first.meta.imageUrl)
        assertNull("not in the index: no artist", first.meta.artist)
        assertNull(first.meta.album)
        assertNull(first.meta.albumArtist)
        link.loaded(first)
        link.status(first.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        onMain { c.seekToNextMediaItem() }
        val second = link.await<Load> { it.seq > first.seq }
        assertEquals("Dos", second.meta.title)
        assertNull("no cover: no image", second.meta.imageUrl)
        assertEquals(entryIdAt(1), second.entry())
    }

    /** The current entry changes after the prepare and before its result: that load still says what it plays. */
    @Test
    fun aCurrentEntryChangeBetweenPrepareAndResultNeverMixesTheMeta() {
        fake.covers = true
        queue(listOf(item("Uno", Uri.parse("file:///c/1.jpg")), item("Dos", Uri.parse("file:///c/2.jpg")), item("Tres", Uri.parse("file:///c/3.jpg"))))
        fake.hold = true
        connect()
        await("first prepared") { fake.prepared.size == 1 }
        val preparedEntry = checkNotNull(fake.prepared.single().second.entryId())
        // On the player thread, in this order: the result arrives, then a queue edit moves the current
        // entry (as Nezh's queue commands do, before the posted reconcile runs).
        onPlayer { controller ->
            fake.hold = false
            fake.releaseHeld()
            controller.localPlayer.seekTo(2, 0)
        }
        link.await<Load>()
        // The first Load sent (await returns the latest, which may already be the reconcile's).
        val first = link.sent<Load>().minBy { it.seq }
        assertEquals("the load's own entry", preparedEntry, first.entry())
        assertEquals("its own title", "Uno", first.meta.title)
        assertEquals("its own cover", "http://fake/c/$preparedEntry", first.meta.imageUrl)
        // Then the reconcile loads the new current entry, with its own meta.
        val next = link.await<Load> { it.seq > first.seq }
        assertEquals(entryIdAt(2), next.entry())
        assertEquals("Tres", next.meta.title)
        assertEquals("http://fake/c/${next.entry()}", next.meta.imageUrl)
    }

    /** Its entry left the queue before the result: nothing is sent for it; the reconcile loads the new current one. */
    @Test
    fun aResultWhoseEntryLeftTheQueueIsNotSent() {
        fake.covers = true
        queue(listOf(item("Uno", Uri.parse("file:///c/1.jpg")), item("Dos", Uri.parse("file:///c/2.jpg"))))
        fake.hold = true
        connect()
        await("first prepared") { fake.prepared.size == 1 }
        onPlayer { controller ->
            fake.hold = false
            fake.releaseHeld()
            controller.localPlayer.removeMediaItem(0)
        }
        val load = link.await<Load>()
        assertEquals("Dos", load.meta.title)
        assertEquals(entryIdAt(0), load.entry())
        afterControllerDelay(300)
        assertEquals("only the new current entry's load", 1, link.sent<Load>().size)
    }

    @Test
    fun fastChangesSendOnlyTheLastEntrysMeta() {
        fake.covers = true
        queue(listOf(item("Uno", Uri.parse("file:///c/1.jpg")), item("Dos", Uri.parse("file:///c/2.jpg")), item("Tres", Uri.parse("file:///c/3.jpg"))))
        connect()
        val first = link.await<Load>()
        link.loaded(first)
        link.status(first.seq, ReceiverState.PLAYING, 0)
        awaitState(CastModeState.REMOTE_PLAYING)
        fake.hold = true
        onMain {
            c.seekTo(1, 0)
            c.seekTo(2, 0)
        }
        await("two prepared") { fake.prepared.size == 3 }
        fake.hold = false
        fake.releaseHeld()
        afterControllerDelay(300)
        val loads = link.sent<Load>().filter { it.seq > first.seq }
        assertEquals("the stale result is dropped", 1, loads.size)
        assertEquals("Tres", loads.single().meta.title)
        assertEquals("http://fake/c/${loads.single().entry()}", loads.single().meta.imageUrl)
    }

    @Test
    fun aSkippedIncompatibleEntryNeverLendsItsMeta() {
        fake.covers = true
        queue(listOf(item("Uno", Uri.parse("file:///c/1.jpg")), item("Dos", null), item("Tres", Uri.parse("file:///c/3.jpg"))))
        connect()
        val first = link.await<Load>()
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED)
        val second = link.await<Load> { it.seq > first.seq }
        assertEquals("Dos", second.meta.title)
        assertNull("Dos has no cover; Uno's is not reused", second.meta.imageUrl)
        link.mediaFailed(second.seq, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED)
        val third = link.await<Load> { it.seq > second.seq }
        assertEquals("Tres", third.meta.title)
        assertEquals("http://fake/c/${third.entry()}", third.meta.imageUrl)
        // A late error of a skipped load changes nothing.
        link.mediaFailed(first.seq, CastMediaErrors.MEDIA_SRC_NOT_SUPPORTED)
        afterControllerDelay(300)
        assertEquals(3, link.sent<Load>().size)
    }

    /** Regression: D4's one reload of a stalled load carries the same entry's meta and cover. */
    @Test
    fun aStallReloadCarriesTheSameEntrysMetaAndCover() {
        fake.covers = true
        queue(listOf(item("Uno", Uri.parse("file:///c/1.jpg")), item("Dos", Uri.parse("file:///c/2.jpg"))))
        connect(stallWindowMs = 1_500)
        val first = link.await<Load>()
        link.loaded(first)
        link.status(first.seq, ReceiverState.PLAYING, 3_000)
        awaitState(CastModeState.REMOTE_PLAYING)
        link.status(first.seq, ReceiverState.BUFFERING, 4_000)
        val reload = link.await<Load>(timeoutMs = 5_000) { it.seq > first.seq }
        assertEquals(first.entry(), reload.entry())
        assertEquals(first.meta, reload.meta)
        assertEquals(4_000L, reload.startMs)
    }

    // --- The real delivery over loopback: the cover's own token -----------------------------------

    private data class Fetched(val status: Int, val type: String?, val bytes: ByteArray)

    /** One raw HTTP GET (not subject to the app's network security config). */
    private fun fetch(url: String): Fetched {
        val uri = java.net.URI(url)
        java.net.Socket(uri.host, uri.port).use { socket ->
            socket.soTimeout = 10_000
            socket.getOutputStream().write("GET ${uri.path} HTTP/1.1\r\nHost: receiver\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            val input = java.io.BufferedInputStream(socket.getInputStream())
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) break
                head.append(b.toChar())
            }
            val lines = head.lines()
            val status = lines.first().split(' ').getOrNull(1)?.toIntOrNull() ?: -1
            val type = lines.firstOrNull { it.startsWith("Content-Type:", ignoreCase = true) }?.substringAfter(':')?.trim()
            return Fetched(status, type, input.readBytes())
        }
    }

    @Test
    fun theCoverIsServedUnderItsOwnTokenRevokedAtTheNextLoadAndNeverCountsAsTheAudio() {
        val delivery = CastDelivery(context) { InetAddress.getByName("127.0.0.1") }
        val jpeg = ByteArray(2_048) { (it % 251).toByte() }
        val coverA = cover("meta0test0a.jpg", jpeg)
        val coverB = cover("meta0test0b.png")
        queue(listOf(item("Uno", Uri.fromFile(coverA)), item("Dos", Uri.fromFile(coverB)), item("Tres", Uri.fromFile(File(covers, "meta0test0gone.jpg")))))
        run {
            connect(delivery)
            val a = link.await<Load>(timeoutMs = 10_000)
            val image = checkNotNull(a.meta.imageUrl)
            assertNotEquals("its own token", a.url, image)
            assertEquals(java.net.URI(a.url).port, java.net.URI(image).port)
            // The cover: its bytes and type; the audio's outcome untouched by it.
            val got = fetch(image)
            assertEquals(200, got.status)
            assertEquals("image/jpeg", got.type)
            assertArrayEquals(jpeg, got.bytes)
            assertEquals("a cover request is not the audio's", HttpOutcome.NO_REQUEST, delivery.httpOutcome(a.seq))
            assertEquals(200, fetch(a.url).status)
            await("audio served") { delivery.httpOutcome(a.seq) == HttpOutcome.SERVED }
            link.loaded(a)
            link.status(a.seq, ReceiverState.PLAYING, 0)
            awaitState(CastModeState.REMOTE_PLAYING)

            // Next load: A's cover is revoked; B's is a PNG.
            onMain { c.seekToNextMediaItem() }
            val b = link.await<Load>(timeoutMs = 10_000) { it.seq > a.seq }
            assertEquals(404, fetch(image).status)
            val imageB = checkNotNull(b.meta.imageUrl)
            assertEquals("image/png", fetch(imageB).type)

            // Evicted after the load was prepared: the image 404s, the audio of that load is served.
            coverB.delete()
            assertEquals(404, fetch(imageB).status)
            assertEquals(200, fetch(b.url).status)
            await("audio served") { delivery.httpOutcome(b.seq) == HttpOutcome.SERVED }
            link.loaded(b)
            link.status(b.seq, ReceiverState.PLAYING, 0)
            awaitState(CastModeState.REMOTE_PLAYING)

            // Gone before the prepare: no image at all.
            onMain { c.seekToNextMediaItem() }
            val third = link.await<Load>(timeoutMs = 10_000) { it.seq > b.seq }
            assertNull(third.meta.imageUrl)
            assertEquals("Tres", third.meta.title)
            assertFalse("never local", local().playWhenReady)
        }
        // The next test's isolation stops the service, which stops this delivery and its server.
    }

    @Test
    fun aCoverOutsideNezhsCoverCacheIsNeverOffered() {
        val delivery = CastDelivery(context) { InetAddress.getByName("127.0.0.1") }
        val outside = File(context.cacheDir, "meta0test-outside.jpg").also { it.writeBytes(ByteArray(10)); written += it }
        queue(listOf(item("Uno", Uri.fromFile(outside))))
        connect(delivery)
        val load = link.await<Load>(timeoutMs = 10_000)
        assertNull(load.meta.imageUrl)
        assertNotNull(load.url)
    }
}
