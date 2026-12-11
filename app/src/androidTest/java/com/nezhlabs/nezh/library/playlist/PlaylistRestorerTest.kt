package com.nezhlabs.nezh.library.playlist

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.artwork.ArtworkStore
import com.nezhlabs.nezh.library.db.NezhDatabase
import com.nezhlabs.nezh.library.playlist.exports.BackupRejection
import com.nezhlabs.nezh.library.playlist.exports.ContentResolverRestoreFiles
import com.nezhlabs.nezh.library.playlist.exports.PlaylistRestorer
import com.nezhlabs.nezh.library.playlist.exports.RestoreFiles
import com.nezhlabs.nezh.library.playlist.exports.RestoreNotice
import com.nezhlabs.nezh.library.playlist.exports.isRestorableCover
import com.nezhlabs.nezh.library.playlist.exports.writeBackup
import com.nezhlabs.nezh.library.playlist.imports.ContentResolverImportFiles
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * From a file to a playlist: what the exporter wrote, restored on another database (as on another
 * phone, or after reinstalling), and every way the restore refuses or fails without leaving anything.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistRestorerTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = File(context.cacheDir, "restorer-test-${UUID.randomUUID()}").apply { mkdirs() }
    private lateinit var source: NezhDatabase
    private lateinit var target: NezhDatabase
    private lateinit var from: PlaylistStore
    private lateinit var into: PlaylistStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun jpeg(side: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }.compress(Bitmap.CompressFormat.JPEG, 85, it)
    }.toByteArray()

    private fun track(name: String) = Track(
        id = "com.android.externalstorage.documents::primary:Music/$name.mp3", documentUri = "content://x/$name",
        title = name, relativePath = "Music/$name.mp3", folder = FolderKey("com.android.externalstorage.documents", "primary:Music"), artist = "Ar",
    )

    @Before
    fun open() {
        source = NezhDatabase.open(context, name = null)
        target = NezhDatabase.open(context, name = null)
        from = PlaylistStore(source, ArtworkStore(File(base, "from")))
        into = PlaylistStore(target, ArtworkStore(File(base, "into")))
    }

    @After
    fun close() {
        source.close()
        target.close()
        base.deleteRecursively()
    }

    /** A playlist on [from], exported by the real writer into a file named [name]. */
    private fun exported(name: String = "Mía.nezhplaylist", cover: ByteArray? = jpeg(64)): Pair<String, Uri> = runBlocking {
        val id = (from.createWithTracks("Mía", listOf(track("a"), track("b"), track("a"))) as PlaylistResult.Created).id
        from.setDescription(id, "Para correr")
        if (cover != null) from.setCover(id, PlaylistCover(cover))
        val file = File(base, name)
        file.outputStream().use { writeBackup(from.exportData(id)!!, 1, it) }
        id to Uri.fromFile(file)
    }

    private fun restorer(files: RestoreFiles = ContentResolverRestoreFiles(ContentResolverImportFiles(context.contentResolver)), store: PlaylistStore = into) =
        PlaylistRestorer(scope, files, store::restore)

    private fun PlaylistRestorer.finish(): RestoreNotice = runBlocking { withTimeout(20_000) { notice.filterNotNull().first() } }

    private fun playlistsIn(db: NezhDatabase) = db.playlistDao().playlistPositions().map { it.id }

    @Test
    fun whatTheExporterWroteComesBackWholeOnAnotherDatabase() {
        val cover = jpeg(64)
        val (id, uri) = exported(cover = cover)
        val restorer = restorer()
        restorer.restore(uri)
        assertEquals(RestoreNotice.Restored, restorer.finish())
        assertEquals("waits to be opened", id, restorer.pendingOpen.value)
        assertFalse(restorer.busy.value)

        val original = source.playlistDao().playlist(id)!!
        val restored = target.playlistDao().playlist(id)!!
        assertEquals(original.copy(position = restored.position), restored)
        val strip = { e: com.nezhlabs.nezh.library.db.PlaylistEntryEntity -> e.copy(position = 0) }
        assertEquals(source.playlistDao().entries(id).map(strip), target.playlistDao().entries(id).map(strip))
        assertArrayEquals("the cover byte for byte", cover, into.coverFile(restored.coverFile!!).readBytes())
    }

    @Test
    fun restoringItAgainMakesACopyAndSaysSo() {
        val (id, uri) = exported(cover = null)
        val restorer = restorer()
        restorer.restore(uri)
        assertEquals(RestoreNotice.Restored, restorer.finish())
        restorer.dismissNotice()
        restorer.restore(uri)
        assertEquals(RestoreNotice.RestoredAsCopy, restorer.finish())
        val ids = playlistsIn(target)
        assertEquals(2, ids.size)
        assertEquals(id, ids[0])
        assertEquals("the copy opens", ids[1], restorer.pendingOpen.value)
    }

    @Test
    fun cancellingOrAnotherExtensionRestoresNothing() {
        val restorer = restorer()
        restorer.restore(null)
        assertEquals(RestoreNotice.Cancelled, restorer.finish())
        restorer.dismissNotice()

        val (_, uri) = exported(name = "Mía.zip")
        restorer.restore(uri)
        assertEquals(RestoreNotice.Rejected(BackupRejection.INVALID), restorer.finish())
        assertEquals(emptyList<String>(), playlistsIn(target))
        assertNull(restorer.pendingOpen.value)
    }

    @Test
    fun aBrokenOrNewerBackupIsRefusedBeforeAnythingIsWritten() {
        val restorer = restorer()
        val broken = File(base, "roto.nezhplaylist").apply { writeText("PK not really") }
        restorer.restore(Uri.fromFile(broken))
        assertEquals(RestoreNotice.Rejected(BackupRejection.INVALID), restorer.finish())
        restorer.dismissNotice()

        // A cover larger than any Nezh makes (600 px) is not a playlist cover.
        val zipWithBigCover = File(base, "Grande2.nezhplaylist")
        runBlocking {
            val id = (from.create("Otra") as PlaylistResult.Created).id
            val data = from.exportData(id)!!
            zipWithBigCover.outputStream().use {
                writeBackup(com.nezhlabs.nezh.library.playlist.exports.PlaylistExportData(data.playlist, data.entries, data.files, jpeg(600)), 1, it)
            }
        }
        restorer.restore(Uri.fromFile(zipWithBigCover))
        assertEquals(RestoreNotice.Rejected(BackupRejection.INVALID), restorer.finish())
        assertEquals(emptyList<String>(), playlistsIn(target))
    }

    @Test
    fun theCoverCheckReadsOnlyBounds() {
        assertTrue(isRestorableCover(jpeg(512)))
        assertFalse(isRestorableCover(jpeg(513)))
        assertFalse(isRestorableCover(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun anUnreadableFileOrAFailedStoreIsSaidAndLeavesNothing() {
        val failing = object : RestoreFiles {
            override fun name(uri: Uri) = "x.nezhplaylist"
            override fun open(uri: Uri): InputStream = throw IOException("provider gone")
        }
        val unreadable = restorer(failing)
        unreadable.restore(Uri.parse("content://nowhere/x"))
        assertEquals(RestoreNotice.Unreadable, unreadable.finish())

        val (_, uri) = exported()
        target.openHelper.writableDatabase.execSQL("CREATE TRIGGER boom BEFORE INSERT ON playlist_entries BEGIN SELECT RAISE(ABORT, 'boom'); END")
        val restorer = restorer()
        restorer.restore(uri)
        assertEquals(RestoreNotice.Failed, restorer.finish())
        assertEquals(emptyList<String>(), playlistsIn(target))
        assertEquals("no orphan cover", emptyList<String>(), File(base, "into").listFiles { f -> f.isFile }.orEmpty().map { it.name })
        assertNull(restorer.pendingOpen.value)
    }
}
