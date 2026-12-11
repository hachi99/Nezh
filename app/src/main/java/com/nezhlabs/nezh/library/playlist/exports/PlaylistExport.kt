package com.nezhlabs.nezh.library.playlist.exports

import com.nezhlabs.nezh.library.EXTERNAL_STORAGE_AUTHORITY
import com.nezhlabs.nezh.library.TrackIdentity
import com.nezhlabs.nezh.library.db.PlaylistEntity
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity

// A playlist as one export reads it, and what can be said about where each entry's file is. Pure: no
// Android, no database. Nothing here checks that a file exists: an export writes what Nezh knows.

/** What Room still has about a track's file (its `tracks` row), whether or not its folder can be read now. */
data class StoredFile(val displayName: String, val durationMs: Long?)

/**
 * A playlist read for one export, whole, in one transaction (PlaylistStore.exportData): the playlist,
 * its [entries] in their order (duplicates and unavailable ones included), the [files] Room has for
 * their track ids, and its own cover's JPEG bytes as stored ([cover]; null: none, or it could not be read).
 */
class PlaylistExportData(
    val playlist: PlaylistEntity,
    val entries: List<PlaylistEntryEntity>,
    val files: Map<String, StoredFile>,
    val cover: ByteArray?,
)

/** The document an export is written to, as SAF names it (authority and document id). */
data class ExportDestination(val authority: String, val documentId: String)

/**
 * The absolute directory of an `ExternalStorageProvider` root ("primary", or a volume's UUID), only
 * when Android says where it is; null otherwise (then no absolute path is written).
 */
fun interface VolumeDirectories {
    fun of(rootId: String): String?
}

/**
 * A place inside an `ExternalStorageProvider` volume: [rootId] and the [segments] of its path. Its
 * document ids are `"<rootId>:<path>"` (AOSP, Android 6.0 and later; see StorageRoots.kt). Other
 * providers' ids are opaque: they give no path. The "home" root is a folder (Documents), not a volume.
 */
internal data class VolumePath(val rootId: String, val segments: List<String>)

internal fun volumePathOf(authority: String, documentId: String): VolumePath? {
    if (authority != EXTERNAL_STORAGE_AUTHORITY) return null
    val separator = documentId.indexOf(':', startIndex = 1)
    if (separator < 0) return null
    val rootId = documentId.substring(0, separator)
    if (rootId == HOME_ROOT_ID) return null
    val segments = documentId.substring(separator + 1).split('/').filter { it.isNotEmpty() }
    if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
    return VolumePath(rootId, segments)
}

private const val HOME_ROOT_ID = "home"

/** Where the file of [trackId] is in its volume, when its id says so. */
private fun volumePathOfTrack(trackId: String?): VolumePath? =
    trackId?.let(TrackIdentity::parse)?.let { (authority, documentId) -> volumePathOf(authority, documentId) }

/** The file name of an entry as Nezh knows it: its `tracks` row's, else the last part of its volume path; null: unknown. */
internal fun knownFileName(entry: PlaylistEntryEntity, files: Map<String, StoredFile>): String? =
    entry.trackId?.let(files::get)?.displayName?.takeIf { it.isNotEmpty() } ?: volumePathOfTrack(entry.trackId)?.segments?.last()

/**
 * The M3U8 location of [entry], the first that can be told:
 * - L1: a path relative to the M3U8 itself, when both are in the same `ExternalStorageProvider` volume;
 * - L2: an absolute path, when its volume's directory is known ([volumes]);
 * - L3: its file name (from Room, its id, or the file an import named);
 * - else `unknown-<entryId>`: a placeholder that keeps the entry, never a real file.
 * A location starting with `#` gets `./` (a `#` line is a comment); CR and LF become spaces. Never a
 * `content://` URI: other apps cannot open it, and Nezh's own import takes it for a remote reference.
 */
internal fun m3u8Location(
    entry: PlaylistEntryEntity,
    files: Map<String, StoredFile>,
    destination: VolumePath?,
    volumes: VolumeDirectories,
): String {
    val track = volumePathOfTrack(entry.trackId)
    val location = when {
        track != null && destination != null && destination.rootId == track.rootId -> relativePath(from = destination.segments.dropLast(1), to = track.segments)
        else -> track?.let { path -> volumes.of(path.rootId)?.trimEnd('/')?.let { "$it/${path.segments.joinToString("/")}" } }
            ?: knownFileName(entry, files)
            ?: entry.sourceFileName?.takeIf { it.isNotEmpty() }
            ?: "unknown-${entry.entryId}"
    }
    val oneLine = withoutLineBreaks(location)
    return if (oneLine.startsWith('#')) "./$oneLine" else oneLine
}

/** The path from directory [from] to file [to] (segments of one volume), with `..` where they part. */
private fun relativePath(from: List<String>, to: List<String>): String {
    var common = 0
    while (common < from.size && common < to.size - 1 && from[common] == to[common]) common++
    return (List(from.size - common) { ".." } + to.drop(common)).joinToString("/")
}

private fun withoutLineBreaks(text: String): String = text.replace('\r', ' ').replace('\n', ' ')

/**
 * Writes [data] as an M3U8 playlist to [out]: `#EXTM3U`, then for each entry, in order (duplicates and
 * unavailable entries included), `#EXTINF:<seconds>,<title> - <artist>` (as Nezh's import reads it;
 * the title alone when the artist is unknown; -1 seconds when the duration is) and its location
 * ([m3u8Location]). Its title and artist are the entry's snapshots. Lines end with LF; the caller
 * encodes UTF-8 without a BOM. [destination]: where the M3U8 is written, for relative paths.
 */
fun writeM3u8(data: PlaylistExportData, destination: ExportDestination?, volumes: VolumeDirectories, out: Appendable) {
    val target = destination?.let { volumePathOf(it.authority, it.documentId) }
    out.append("#EXTM3U\n")
    for (entry in data.entries) {
        val seconds = entry.trackId?.let(data.files::get)?.durationMs?.takeIf { it >= 0 }?.let { (it + 500) / 1000 } ?: -1
        val text = entry.artistSnapshot?.takeIf { it.isNotEmpty() }?.let { "${entry.titleSnapshot} - $it" } ?: entry.titleSnapshot
        out.append("#EXTINF:").append(seconds.toString()).append(',').append(withoutLineBreaks(text)).append('\n')
        out.append(m3u8Location(entry, data.files, target, volumes)).append('\n')
    }
}

/** The longest name proposed, in UTF-16 units, before its extension. */
private const val MAX_FILE_NAME_LENGTH = 100

/**
 * The file name proposed for exporting playlist [name]: characters file systems refuse (`\ / : * ? " < > |`
 * and control characters) become `_`, leading dots and spaces go (no hidden file), at most
 * [MAX_FILE_NAME_LENGTH] units (never splitting a surrogate pair), then [extension]. [fallback] when
 * nothing is left.
 */
fun exportFileName(name: String, extension: String, fallback: String): String {
    val clean = name.map { if (it in REFUSED || it.isISOControl()) '_' else it }.joinToString("").trim().trimStart('.', ' ')
    val cut = if (clean.length <= MAX_FILE_NAME_LENGTH) clean else clean.take(MAX_FILE_NAME_LENGTH).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
    return "${cut.trimEnd().ifEmpty { fallback }}.$extension"
}

private const val REFUSED = "\\/:*?\"<>|"
