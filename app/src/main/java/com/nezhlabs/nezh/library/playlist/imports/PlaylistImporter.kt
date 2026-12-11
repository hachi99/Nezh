package com.nezhlabs.nezh.library.playlist.imports

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.playlist.PlaylistImportEntry
import com.nezhlabs.nezh.library.playlist.PlaylistResult
import com.nezhlabs.nezh.library.playlist.readAtMost
import com.nezhlabs.nezh.playback.StringLookup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Where an import is: what its dialogs show. */
sealed interface ImportStep {
    data object Idle : ImportStep
    /** The picked file is being read and resolved. */
    data object Analyzing : ImportStep
    /**
     * Waiting for the user to confirm or cancel. [chosen]: the possible matches the user selected, by
     * source entry number, as the selected song's track id ([PlaylistImporter.choose]); none by default.
     */
    data class Preview(val preview: ImportPreview, val chosen: Map<Int, String> = emptyMap()) : ImportStep
    /** Confirmed: the playlist is being created (it cannot be cancelled any more). */
    data object Creating : ImportStep
}

/** One message for the user about an import. */
sealed interface ImportNotice {
    /** The library is loading or scanning: importing now would miss songs. */
    data object LibraryBusy : ImportNotice
    data object FileUnreadable : ImportNotice
    data class Rejected(val reason: ImportRejection) : ImportNotice
    data object CreateFailed : ImportNotice
    data object ReportSaved : ImportNotice
    /** The user cancelled choosing where to save it. */
    data object ReportNotSaved : ImportNotice
    data object ReportFailed : ImportNotice
}

/** A report waiting to be saved: its [text], the [fileName] proposed, and whether its destination was already asked for. */
data class PendingReport(val text: String, val fileName: String, val requested: Boolean = false)

/** Reading the picked file and writing the report; blocking, both may throw [IOException] or [SecurityException]. */
interface ImportFiles {
    /** The file's display name and its bytes; null bytes when it is over [MAX_IMPORT_BYTES] (reading stops there). */
    fun read(uri: Uri): Pair<String, ByteArray?>

    fun write(uri: Uri, text: String)
}

/** [ImportFiles] through the documents the system picker returns. */
class ContentResolverImportFiles(private val resolver: ContentResolver) : ImportFiles {
    override fun read(uri: Uri): Pair<String, ByteArray?> {
        val bytes = (resolver.openInputStream(uri) ?: throw IOException("No stream for the picked file"))
            .use { readAtMost(it, MAX_IMPORT_BYTES) }
        return displayName(uri) to bytes
    }

    override fun write(uri: Uri, text: String) = write(uri) { it.write(text.toByteArray(Charsets.UTF_8)) }

    /** Writes the document at [uri] with [content], from its start; the stream is closed whatever happens. */
    fun write(uri: Uri, content: (OutputStream) -> Unit) {
        // "wt": Android leaves truncation on "w" up to each provider; MediaStore's Downloads (measured on
        // API 29 and 37) kept a longer old document's tail after the new text.
        (resolver.openOutputStream(uri, "wt") ?: throw IOException("No stream for $uri")).use(content)
    }

    /** The picked document's contents, as a stream the caller closes. */
    fun open(uri: Uri): InputStream = resolver.openInputStream(uri) ?: throw IOException("No stream for $uri")

    /** The name the provider shows, else the URI's last segment. */
    fun displayName(uri: Uri): String =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
}

/**
 * The playlist import, app-wide (NezhApplication) so it survives the Activity being recreated: a
 * rotation or a trip to the background changes nothing. It keeps three things apart:
 * - [step]: the analysis and its preview; [abandon] (leaving Playlists, Back, the Activity finishing)
 *   drops them, so nothing is pending when the user comes back;
 * - [pendingOpen]: the playlist just created, until the screen opens it;
 * - [pendingReport]: the report of an import that was created, until it is saved, fails, or the user
 *   cancels choosing where; dropping the preview never drops it.
 * The process dying loses all three (nothing is stored); a created playlist stays, as Room has it.
 */
class PlaylistImporter(
    private val scope: CoroutineScope,
    private val files: ImportFiles,
    private val library: () -> LibraryState,
    private val createPlaylist: suspend (name: String, entries: List<PlaylistImportEntry>) -> PlaylistResult,
    /** The system's language: notices and the report's proposed file name. */
    private val strings: StringLookup,
    /** The report's languages (English, then Spanish), whatever the system's. */
    private val report: ReportLanguages,
) {
    private val _step = MutableStateFlow<ImportStep>(ImportStep.Idle)
    val step: StateFlow<ImportStep> = _step.asStateFlow()

    private val _pendingOpen = MutableStateFlow<String?>(null)
    val pendingOpen: StateFlow<String?> = _pendingOpen.asStateFlow()

    private val _pendingReport = MutableStateFlow<PendingReport?>(null)
    val pendingReport: StateFlow<PendingReport?> = _pendingReport.asStateFlow()

    private val _notice = MutableStateFlow<ImportNotice?>(null)
    val notice: StateFlow<ImportNotice?> = _notice.asStateFlow()

    private var analysis: Job? = null

    /** Whether a file may be picked now: not while another import is under way, nor while the library loads or scans. */
    fun canStart(): Boolean {
        if (_step.value != ImportStep.Idle) return false
        val state = library()
        if (!state.loaded || state.isScanning) {
            _notice.value = ImportNotice.LibraryBusy
            return false
        }
        return true
    }

    /** Reads and resolves the picked file, off the main thread; ends in a preview or a notice. */
    fun analyze(uri: Uri) {
        if (_step.value != ImportStep.Idle) return
        _step.value = ImportStep.Analyzing
        analysis = scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) { analysisOf(uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "The picked file could not be read", e)
                Analysis.Refused(ImportNotice.FileUnreadable)
            } catch (e: RuntimeException) {
                // A provider refusing access (SecurityException), or a bug: logged, and the dialog closes.
                Log.e(TAG, "The picked file could not be imported", e)
                Analysis.Refused(ImportNotice.FileUnreadable)
            }
            when (outcome) {
                is Analysis.Ready -> _step.value = ImportStep.Preview(outcome.preview)
                is Analysis.Refused -> {
                    _step.value = ImportStep.Idle
                    _notice.value = outcome.notice
                }
            }
        }
    }

    private sealed interface Analysis {
        data class Ready(val preview: ImportPreview) : Analysis
        data class Refused(val notice: ImportNotice) : Analysis
    }

    /** Reads, parses and resolves the file at [uri] against the library now. Blocking. */
    private fun analysisOf(uri: Uri): Analysis {
        val (name, bytes) = files.read(uri)
        if (bytes == null) return Analysis.Refused(ImportNotice.Rejected(ImportRejection.TOO_LARGE))
        val playlist = when (val parsed = parsePlaylistFile(name, bytes)) {
            is ParseResult.Rejected -> return Analysis.Refused(ImportNotice.Rejected(parsed.reason))
            is ParseResult.Parsed -> parsed.playlist
        }
        return Analysis.Ready(importPreviewOf(name, playlist, LibraryFileIndex.of(library())))
    }

    /** The user cancelled, went Back, left Playlists, or the Activity finished: no analysis or preview stays. */
    fun abandon() {
        if (_step.value == ImportStep.Analyzing || _step.value is ImportStep.Preview) {
            analysis?.cancel()
            analysis = null
            _step.value = ImportStep.Idle
        }
    }

    /**
     * The user's decision on the possible match of source entry [number]: the selected song's track id
     * (one of that entry's candidates), or null to not import it. Kept with the preview (app-wide), so a
     * rotation keeps it; a cancelled import drops it.
     */
    fun choose(number: Int, trackId: String?) {
        _step.update { step ->
            if (step !is ImportStep.Preview) return@update step
            val suggestion = step.preview.suggestions.firstOrNull { it.number == number } ?: return@update step
            when {
                trackId == null -> step.copy(chosen = step.chosen - number)
                suggestion.candidates.any { it.track.id == trackId } -> step.copy(chosen = step.chosen + (number to trackId))
                else -> step
            }
        }
    }

    /**
     * Creates the previewed playlist named [name] (PlaylistStore: whole or not at all), with the songs
     * found automatically and the possible matches the user selected ([finalEntries]). Then the
     * playlist is to be opened ([pendingOpen]) and, if there is something to tell, its report saved
     * ([pendingReport]). A failure gives a notice and no report. It runs in the app's scope: leaving
     * the screen does not stop it.
     */
    fun confirm(name: String) {
        val step = _step.value as? ImportStep.Preview ?: return
        val preview = step.preview
        val chosen = step.chosen
        if (name.isBlank()) return
        _step.value = ImportStep.Creating
        scope.launch {
            when (val result = createPlaylist(name, finalEntries(preview, chosen))) {
                is PlaylistResult.Created -> {
                    if (preview.needsReport) {
                        val clean = name.trim()
                        val text = withContext(Dispatchers.Default) { importReport(clean, preview, report, chosen) }
                        _pendingReport.value = PendingReport(text, reportFileName(clean, strings))
                    }
                    _pendingOpen.value = result.id
                    _step.value = ImportStep.Idle
                }
                else -> {
                    Log.w(TAG, "Imported playlist not created: $result")
                    _step.value = ImportStep.Idle
                    _notice.value = ImportNotice.CreateFailed
                }
            }
        }
    }

    /** The screen opened playlist [id]. */
    fun opened(id: String) {
        _pendingOpen.update { if (it == id) null else it }
    }

    /** Where to save the report is being asked for: it must not be asked again (e.g. after a rotation). */
    fun reportRequested() {
        _pendingReport.update { it?.copy(requested = true) }
    }

    /** Saves the report at [uri] (null: the user cancelled); either way it is then no longer pending. */
    fun saveReport(uri: Uri?) {
        val report = _pendingReport.value
        if (uri == null) {
            _pendingReport.value = null
            _notice.value = ImportNotice.ReportNotSaved
            return
        }
        scope.launch {
            val saved = report != null && try {
                withContext(Dispatchers.IO) { files.write(uri, report.text) }
                true
            } catch (e: IOException) {
                Log.w(TAG, "The import report could not be written", e)
                false
            } catch (e: SecurityException) {
                Log.w(TAG, "The import report could not be written", e)
                false
            }
            if (report == null) Log.w(TAG, "A report destination arrived with no report pending (the process was restarted)")
            _pendingReport.value = null
            _notice.value = if (saved) ImportNotice.ReportSaved else ImportNotice.ReportFailed
        }
    }

    fun dismissNotice() {
        _notice.value = null
    }

    private companion object {
        const val TAG = "PlaylistImporter"
    }
}
