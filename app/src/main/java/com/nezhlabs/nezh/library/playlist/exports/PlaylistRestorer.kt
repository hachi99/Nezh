package com.nezhlabs.nezh.library.playlist.exports

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.nezhlabs.nezh.library.playlist.COVER_SIDE
import com.nezhlabs.nezh.library.playlist.PlaylistResult
import com.nezhlabs.nezh.library.playlist.imports.ContentResolverImportFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/** What a restore ended in. */
sealed interface RestoreNotice {
    data object Restored : RestoreNotice
    /** Restored with new ids: the backup's were in use (the same playlist is still here, or was restored before). */
    data object RestoredAsCopy : RestoreNotice
    /** The user closed the picker without choosing. */
    data object Cancelled : RestoreNotice
    /** The file could not be read (the provider refused or failed). */
    data object Unreadable : RestoreNotice
    data class Rejected(val reason: BackupRejection) : RestoreNotice
    /** The backup was valid, but storing it failed: nothing was changed. */
    data object Failed : RestoreNotice
}

/** The documents a restore reads; blocking. */
interface RestoreFiles {
    fun name(uri: Uri): String
    fun open(uri: Uri): InputStream
}

/** [RestoreFiles] through the document the system picker returns (no storage permission), as the import reads it. */
class ContentResolverRestoreFiles(private val files: ContentResolverImportFiles) : RestoreFiles {
    override fun name(uri: Uri): String = files.displayName(uri)
    override fun open(uri: Uri): InputStream = files.open(uri)
}

/** The extension of Nezh's backups ([ExportFormat.BACKUP]). */
private val BACKUP_SUFFIX = ".${ExportFormat.BACKUP.extension}"

/** Whether [jpeg] decodes as an image no larger than a playlist cover ([COVER_SIDE]); only its bounds are read. */
fun isRestorableCover(jpeg: ByteArray): Boolean {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    return bounds.outWidth in 1..COVER_SIDE && bounds.outHeight in 1..COVER_SIDE
}

/**
 * Restoring a `.nezhplaylist` backup, app-wide (NezhApplication): it goes on while the Activity is
 * recreated (not when the process dies, and then nothing was written). The file is read and checked
 * whole (readBackup) before anything is written; then PlaylistStore.restore stores it in one go. A
 * restored playlist waits in [pendingOpen] until the screen opens it.
 */
class PlaylistRestorer(
    private val scope: CoroutineScope,
    private val files: RestoreFiles,
    private val restore: suspend (PlaylistBackupContent) -> PlaylistResult,
    private val coverUsable: (ByteArray) -> Boolean = ::isRestorableCover,
) {
    private val _busy = MutableStateFlow(false)
    /** A restore is under way: the screen shows it, and another one is not started. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _pendingOpen = MutableStateFlow<String?>(null)
    val pendingOpen: StateFlow<String?> = _pendingOpen.asStateFlow()

    private val _notice = MutableStateFlow<RestoreNotice?>(null)
    val notice: StateFlow<RestoreNotice?> = _notice.asStateFlow()

    /** Restores the backup at [uri]; null: the picker was cancelled. */
    fun restore(uri: Uri?) {
        if (uri == null) {
            _notice.value = RestoreNotice.Cancelled
            return
        }
        if (_busy.value) return
        _busy.value = true
        scope.launch {
            val notice = try {
                restoreFrom(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "The backup could not be read", e)
                RestoreNotice.Unreadable
            } catch (e: SecurityException) {
                Log.w(TAG, "The backup could not be read", e)
                RestoreNotice.Unreadable
            } catch (e: RuntimeException) {
                // A bug: logged, and said as a failure (PlaylistStore changed nothing it did not finish).
                Log.e(TAG, "The backup could not be restored", e)
                RestoreNotice.Failed
            } finally {
                _busy.value = false
            }
            _notice.value = notice
        }
    }

    private suspend fun restoreFrom(uri: Uri): RestoreNotice {
        val read = withContext(Dispatchers.IO) {
            // Only Nezh's backups, by extension as the import does: a provider's MIME type says little.
            if (!files.name(uri).lowercase(Locale.ROOT).endsWith(BACKUP_SUFFIX)) return@withContext BackupReadResult.Rejected(BackupRejection.INVALID)
            files.open(uri).use { readBackup(BufferedInputStream(it), coverUsable) }
        }
        return when (read) {
            is BackupReadResult.Rejected -> RestoreNotice.Rejected(read.reason)
            is BackupReadResult.Read -> when (val result = restore(read.content)) {
                is PlaylistResult.Restored -> {
                    _pendingOpen.value = result.id
                    if (result.asCopy) RestoreNotice.RestoredAsCopy else RestoreNotice.Restored
                }
                else -> RestoreNotice.Failed
            }
        }
    }

    /** The screen opened the restored playlist [id]. */
    fun opened(id: String) {
        if (_pendingOpen.value == id) _pendingOpen.value = null
    }

    fun dismissNotice() {
        _notice.value = null
    }

    private companion object {
        const val TAG = "PlaylistRestorer"
    }
}
