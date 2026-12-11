package com.nezhlabs.nezh.library.playlist

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.db.PlaylistEntity
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import com.nezhlabs.nezh.library.playlist.exports.ContentResolverExportFiles
import com.nezhlabs.nezh.library.playlist.exports.ExportDestination
import com.nezhlabs.nezh.library.playlist.exports.ExportFiles
import com.nezhlabs.nezh.library.playlist.exports.ExportFormat
import com.nezhlabs.nezh.library.playlist.exports.ExportNotice
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExportData
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExporter
import com.nezhlabs.nezh.library.playlist.exports.VolumeDirectories
import com.nezhlabs.nezh.library.playlist.exports.isReadableImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipInputStream
import android.graphics.Bitmap
import android.graphics.Color

/** PlaylistExporter: from «Save as» to the written document, and every way it can end. */
@RunWith(AndroidJUnit4::class)
class PlaylistExporterTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(context.cacheDir, "export-test").apply { mkdirs() }
    private val target = File(dir, "out")
    private val uri = Uri.fromFile(target)

    @After
    fun clean() {
        dir.deleteRecursively()
    }

    private val jpeg: ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.JPEG, 85, it)
    }.toByteArray()

    private fun data(cover: ByteArray? = null) = PlaylistExportData(
        PlaylistEntity("p", "Lista", 0, createdAt = 1, coverFile = cover?.let { "c.jpg" }),
        listOf(
            PlaylistEntryEntity("e1", "p", 0, "com.android.externalstorage.documents::primary:Music/ñ.mp3", "Canción", "Artista", null, null, 2),
            PlaylistEntryEntity("e2", "p", 1, null, "Perdida", null, null, null, 3),
        ),
        emptyMap(),
        cover,
    )

    private fun exporter(files: ExportFiles = ContentResolverExportFiles(context), read: suspend (String) -> PlaylistExportData? = { data() }) =
        PlaylistExporter(scope, files, read, VolumeDirectories { null })

    private fun PlaylistExporter.finish(): ExportNotice = runBlocking { withTimeout(10_000) { notice.filterNotNull().first() } }

    @Test
    fun anM3u8IsWrittenAsUtf8WithoutABom() {
        val exporter = exporter()
        exporter.start("p", "Lista: 1", ExportFormat.M3U8, "playlist")
        assertEquals("Lista_ 1.m3u8", exporter.pending.value!!.fileName)
        exporter.save(uri)
        assertNull("nothing pending any more", exporter.pending.value)
        assertEquals(ExportNotice.Saved, exporter.finish())
        assertEquals("#EXTM3U\n#EXTINF:-1,Canción - Artista\nñ.mp3\n#EXTINF:-1,Perdida\nunknown-e2\n", target.readText(Charsets.UTF_8))
        assertTrue("no BOM", target.readBytes()[0] == '#'.code.toByte())
    }

    @Test
    fun aBackupIsAZipWithTheManifestAndTheCoverAsStored() {
        assertTrue(isReadableImage(jpeg))
        val exporter = exporter(read = { data(jpeg) })
        exporter.start("p", "Lista", ExportFormat.BACKUP, "playlist")
        assertEquals("Lista.nezhplaylist", exporter.pending.value!!.fileName)
        exporter.save(uri)
        assertEquals(ExportNotice.Saved, exporter.finish())
        val names = ArrayList<String>()
        var cover: ByteArray? = null
        ZipInputStream(target.inputStream()).use { zip ->
            while (true) {
                val next = zip.nextEntry ?: break
                names += next.name
                val bytes = zip.readBytes()
                if (next.name == "cover.jpg") cover = bytes
                if (next.name == "manifest.json") assertTrue("\"entryCount\": 2," in bytes.toString(Charsets.UTF_8))
            }
        }
        assertEquals(listOf("manifest.json", "cover.jpg"), names)
        assertArrayEquals(jpeg, cover)
    }

    @Test
    fun aCoverThatDoesNotDecodeIsLeftOutAndSaid() {
        assertFalse(isReadableImage(byteArrayOf(1, 2, 3)))
        val exporter = exporter(read = { data(byteArrayOf(1, 2, 3)) })
        exporter.start("p", "Lista", ExportFormat.BACKUP, "playlist")
        exporter.save(uri)
        assertEquals(ExportNotice.SavedWithoutCover, exporter.finish())
        val names = ZipInputStream(target.inputStream()).use { zip -> generateSequence { zip.nextEntry?.name }.toList() }
        assertEquals(listOf("manifest.json"), names)
    }

    @Test
    fun cancellingWritesNothing() {
        val files = RecordingFiles()
        val exporter = exporter(files)
        exporter.start("p", "Lista", ExportFormat.M3U8, "playlist")
        exporter.save(null)
        assertEquals(ExportNotice.Cancelled, exporter.finish())
        assertNull(exporter.pending.value)
        assertEquals(emptyList<String>(), files.calls)
    }

    @Test
    fun aFailedWriteOrAGonePlaylistDeletesTheDocumentAndSaysSo() {
        val failing = RecordingFiles(fail = true)
        val exporter = exporter(failing)
        exporter.start("p", "Lista", ExportFormat.M3U8, "playlist")
        exporter.save(uri)
        assertEquals(ExportNotice.Failed, exporter.finish())
        assertEquals(listOf("write", "delete"), failing.calls)

        val files = RecordingFiles()
        val gone = exporter(files, read = { null })
        gone.start("p", "Lista", ExportFormat.BACKUP, "playlist")
        gone.save(uri)
        assertEquals(ExportNotice.Failed, gone.finish())
        assertEquals(listOf("delete"), files.calls)
    }

    @Test
    fun aDestinationWithNoExportPendingIsDeleted() {
        val files = RecordingFiles()
        val exporter = exporter(files)
        exporter.save(uri) // the process was restarted while «Save as» showed
        assertEquals(ExportNotice.Failed, exporter.finish())
        assertEquals(listOf("delete"), files.calls)
    }

    private class RecordingFiles(private val fail: Boolean = false) : ExportFiles {
        val calls = mutableListOf<String>()
        override fun write(uri: Uri, content: (OutputStream) -> Unit) {
            calls += "write"
            if (fail) throw IOException("disk full")
            content(ByteArrayOutputStream())
        }
        override fun destination(uri: Uri): ExportDestination? = null
        override fun delete(uri: Uri) {
            calls += "delete"
        }
    }
}
