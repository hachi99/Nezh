package com.nezhlabs.nezh.playback.cast

import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.TestTreeProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException
import java.net.InetAddress
import java.net.Socket

/**
 * Cast delivery: a library file opened through SAF as the server hands it to
 * the receiver, with a real DocumentsProvider (the test provider), and served over HTTP with a Range.
 */
@RunWith(AndroidJUnit4::class)
class SafMediaTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val resolver = instrumentation.targetContext.contentResolver
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "c")
    private val asset = instrumentation.context.assets.open("formats/mp3_cbr_tagged.mp3").use { it.readBytes() }

    private fun uri(path: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, path)

    private fun set(spec: String) {
        resolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
    }

    @After
    fun clear() = set("")

    @Test
    fun aDocumentIsReadWithItsLengthTypeAndPositions() {
        set("c/a.mp3|-|1|formats/mp3_cbr_tagged.mp3")
        // The test provider answers neither getType nor a single-document query: the extension's type.
        assertEquals(MimeChoice("audio/mpeg", "extension"), SafOpenedMedia.mimeType(resolver, uri("c/a.mp3"), "Music/a.mp3"))
        assertEquals(MimeChoice("application/octet-stream", "fallback"), SafOpenedMedia.mimeType(resolver, uri("c/a.mp3"), "Music/noextension"))
        SafOpenedMedia.open(resolver, uri("c/a.mp3")).use { media ->
            assertEquals(asset.size.toLong(), media.length)
            assertTrue("a regular file: positions work", media.canSeek)
            assertArrayEquals(asset, media.input.readBytes())
            assertTrue(media.seekTo(1000))
            assertArrayEquals(asset.copyOfRange(1000, asset.size), media.input.readBytes())
        }
    }

    @Test
    fun onlyAShortPlainExtensionIsLogged() {
        assertEquals("m4a", SafOpenedMedia.logExtension("Music/Álbum/Canción.M4A"))
        assertEquals("flac", SafOpenedMedia.logExtension("a.flac"))
        assertEquals("-", SafOpenedMedia.logExtension("Music/noextension"))
        assertEquals("not a short extension", "-", SafOpenedMedia.logExtension("Music/My.Private Name/track"))
        assertEquals("-", SafOpenedMedia.logExtension("a.verylongext"))
    }

    @Test
    fun theAudioStreamIsReadFromTheFileItself() {
        set("c/a.flac|-|1|formats/flac_tagged.flac\nc/b.m4a|-|1|formats/alac_24_96k_stereo.m4a\nc/c.mid|-|1|formats/unsupported.mid")
        val context = instrumentation.targetContext
        // Android's FLAC extractor decodes the file itself: its stream is PCM (measured on API 29),
        // which is why the lab logs the container from the file's first bytes as well.
        val flac = audioStreams(context, uri("c/a.flac")).logText()
        assertTrue(flac, flac.startsWith("audioTracks=1 codec=audio/raw sampleRate=44100 channels=1") || flac.startsWith("audioTracks=1 codec=audio/flac sampleRate=44100 channels=1"))
        assertEquals("flac", SafOpenedMedia.open(resolver, uri("c/a.flac")).use { containerOf(readHead(it.input)) })
        assertEquals("mp4", SafOpenedMedia.open(resolver, uri("c/b.m4a")).use { containerOf(readHead(it.input)) })
        val alac = audioStreams(context, uri("c/b.m4a")).logText()
        // Android's extractor finds no stream in an ALAC M4A on API 23 (measured); on 29 and 37 it does.
        if (Build.VERSION.SDK_INT >= 29) assertTrue(alac, alac.startsWith("audioTracks=1 codec=audio/alac sampleRate=96000 channels=2"))
        else assertTrue(alac, alac.startsWith("audioTracks="))
        val midi = audioStreams(context, uri("c/c.mid")).logText()
        assertTrue("never throws, never names the file: $midi", midi.startsWith("audioTracks=") && "c.mid" !in midi)
    }

    @Test(expected = FileNotFoundException::class)
    fun aMissingDocumentIsNotFound() {
        set("c/a.mp3|-|1|formats/mp3_cbr_tagged.mp3")
        SafOpenedMedia.open(resolver, uri("c/gone.mp3")).close()
    }

    @Test
    fun theServerHandsOutARangeOfTheRealDocument() {
        set("c/a.mp3|-|1|formats/mp3_cbr_tagged.mp3")
        val logs = ArrayList<String>()
        val server = CastMediaServer(InetAddress.getLoopbackAddress()) { synchronized(logs) { logs += it } }
        server.start()
        try {
            val path = server.register(ServedMedia("t1", "audio/mpeg") { SafOpenedMedia.open(resolver, uri("c/a.mp3")) })
            Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
                socket.getOutputStream().write("GET $path HTTP/1.1\r\nRange: bytes=2000-2999\r\n\r\n".toByteArray())
                val raw = socket.getInputStream().readBytes()
                val text = String(raw, Charsets.ISO_8859_1)
                assertTrue(text, text.startsWith("HTTP/1.1 206"))
                assertTrue(text, text.contains("Content-Range: bytes 2000-2999/${asset.size}"))
                val body = raw.copyOfRange(text.indexOf("\r\n\r\n") + 4, raw.size)
                assertArrayEquals(asset.copyOfRange(2000, 3000), body)
            }
        } finally {
            server.stop()
        }
        synchronized(logs) { assertTrue(logs.toString(), logs.none { "a.mp3" in it || "content://" in it }) }
    }
}
