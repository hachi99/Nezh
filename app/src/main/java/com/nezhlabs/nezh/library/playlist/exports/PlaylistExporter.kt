package com.nezhlabs.nezh.library.playlist.exports

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.util.Log
import android.webkit.MimeTypeMap
import com.nezhlabs.nezh.library.playlist.imports.ContentResolverImportFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

/**
 * What a playlist can be exported as, and its file's [extension]. «Save as» is given [mimeType]: the
 * type this device maps the extension to, else generic binary. A provider whose MIME type and
 * extension disagree renames the document to match (measured with DocumentsUI's Downloads,
 * ExportSaveAsTest): `audio/x-mpegurl` made "x.m3u8" into "x.m3u8.m3u" on API 23, and
 * `application/zip` made "x.nezhplaylist" into "x.nezhplaylist.zip" on API 29.
 */
enum class ExportFormat(val extension: String) {
    /** Songs only, for other players (writeM3u8). */
    M3U8("m3u8"),

    /** Nezh's own backup: a ZIP (writeBackup). */
    BACKUP("nezhplaylist"),
    ;

    val mimeType: String get() = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
}

/** An export waiting for its destination: [fileName] proposed, and whether «Save as» was already opened. */
data class PendingExport(val playlistId: String, val format: ExportFormat, val fileName: String, val requested: Boolean = false)

sealed interface ExportNotice {
    data object Saved : ExportNotice
    /** Saved, but the playlist's cover could not be read or decoded: it is not in the backup. */
    data object SavedWithoutCover : ExportNotice
    /** The user closed «Save as» without choosing. */
    data object Cancelled : ExportNotice
    /** Nothing usable was written (a document left half written is deleted when the provider allows it). */
    data object Failed : ExportNotice
}

/** The documents an export writes; blocking. */
interface ExportFiles {
    /** Writes [uri] from its start with [content]; may throw IOException or SecurityException. */
    fun write(uri: Uri, content: (OutputStream) -> Unit)

    /** [uri] as SAF names it; null when it is not a document URI. */
    fun destination(uri: Uri): ExportDestination?

    /** Deletes [uri], if the provider allows it; never throws. */
    fun delete(uri: Uri)
}

/** [ExportFiles] through the documents the system's «Save as» returns (no storage permission). */
class ContentResolverExportFiles(private val context: Context) : ExportFiles {
    private val writer = ContentResolverImportFiles(context.contentResolver)

    override fun write(uri: Uri, content: (OutputStream) -> Unit) = writer.write(uri, content)

    override fun destination(uri: Uri): ExportDestination? =
        if (DocumentsContract.isDocumentUri(context, uri)) uri.authority?.let { ExportDestination(it, DocumentsContract.getDocumentId(uri)) } else null

    override fun delete(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            // FileNotFoundException, SecurityException, UnsupportedOperationException… depending on the provider.
            Log.w(TAG, "The unfinished export could not be deleted", e)
        }
    }
}

/**
 * Where `ExternalStorageProvider` roots are, only as Android states it: "primary" is this user's
 * shared storage (Environment); another volume (its UUID) is known from API 30 (StorageVolume.getDirectory).
 */
class AndroidVolumeDirectories(private val context: Context) : VolumeDirectories {
    override fun of(rootId: String): String? = when {
        rootId == "primary" -> @Suppress("DEPRECATION") Environment.getExternalStorageDirectory()?.path
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
            context.getSystemService(StorageManager::class.java)?.storageVolumes?.firstOrNull { it.uuid == rootId }?.directory?.path
        else -> null
    }
}

/** Whether [jpeg] decodes as an image (its bounds only). */
fun isReadableImage(jpeg: ByteArray): Boolean {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    return bounds.outWidth > 0 && bounds.outHeight > 0
}

/**
 * «Exportar», app-wide (NezhApplication) so the export waiting for «Save as» survives the Activity
 * being recreated (not the process). [start] proposes the file; the screen opens «Save as» once
 * ([requested]); [save] writes it. The playlist is only read (PlaylistStore.exportData), never changed.
 */
class PlaylistExporter(
    private val scope: CoroutineScope,
    private val files: ExportFiles,
    private val read: suspend (playlistId: String) -> PlaylistExportData?,
    private val volumes: VolumeDirectories,
    private val coverReadable: (ByteArray) -> Boolean = ::isReadableImage,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _pending = MutableStateFlow<PendingExport?>(null)
    val pending: StateFlow<PendingExport?> = _pending.asStateFlow()

    private val _notice = MutableStateFlow<ExportNotice?>(null)
    val notice: StateFlow<ExportNotice?> = _notice.asStateFlow()

    /** Exports playlist [playlistId] (named [name]) as [format]; [fallbackName]: the file's name when [name] leaves none. */
    fun start(playlistId: String, name: String, format: ExportFormat, fallbackName: String) {
        _pending.value = PendingExport(playlistId, format, exportFileName(name, format.extension, fallbackName))
    }

    /** «Save as» was opened for the pending export. */
    fun requested() {
        _pending.value = _pending.value?.copy(requested = true)
    }

    /** Writes the pending export to [uri]; null: the user cancelled. */
    fun save(uri: Uri?) {
        val export = _pending.value
        _pending.value = null
        if (uri == null) {
            _notice.value = ExportNotice.Cancelled
            return
        }
        scope.launch {
            val notice = try {
                if (export == null) {
                    Log.w(TAG, "A destination arrived with no export pending (the process was restarted)")
                    null
                } else {
                    write(export, uri)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "The playlist could not be exported", e)
                null
            } catch (e: RuntimeException) {
                // SecurityException from the provider, or the database refusing the read.
                Log.w(TAG, "The playlist could not be exported", e)
                null
            }
            if (notice == null) withContext(Dispatchers.IO) { files.delete(uri) }
            _notice.value = notice ?: ExportNotice.Failed
        }
    }

    /** Null: the playlist no longer exists. */
    private suspend fun write(export: PendingExport, uri: Uri): ExportNotice? {
        val data = read(export.playlistId) ?: return null
        val cover = withContext(Dispatchers.Default) { data.cover?.takeIf(coverReadable) }
        val written = if (cover === data.cover) data else PlaylistExportData(data.playlist, data.entries, data.files, cover = null)
        withContext(Dispatchers.IO) {
            val destination = files.destination(uri)
            files.write(uri) { out ->
                when (export.format) {
                    ExportFormat.M3U8 -> out.bufferedWriter(Charsets.UTF_8).let { text ->
                        writeM3u8(written, destination, volumes, text)
                        text.flush() // the stream is closed by write
                    }
                    ExportFormat.BACKUP -> writeBackup(written, clock(), out)
                }
            }
        }
        return if (data.cover != null && cover == null) ExportNotice.SavedWithoutCover else ExportNotice.Saved
    }

    fun dismissNotice() {
        _notice.value = null
    }
}

private const val TAG = "PlaylistExporter"
