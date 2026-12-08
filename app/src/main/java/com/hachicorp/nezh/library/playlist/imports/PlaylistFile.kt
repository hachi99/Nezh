package com.hachicorp.nezh.library.playlist.imports

import java.util.Locale

// A playlist file the user picked to import, read into its entries. Pure: no Android, no database.
// Structural problems reject the whole file (nothing is imported); an entry that names no usable file
// is kept, unavailable (see SourceFile).

/** The largest file imported: 10 MiB. */
const val MAX_IMPORT_BYTES = 10 * 1024 * 1024

/** The most entries a playlist file may have. */
const val MAX_IMPORT_ENTRIES = 20_000

/** One entry of an imported playlist, in its order (repeats are separate entries). */
data class ImportedEntry(
    /** Its location as the file writes it (for the report); null when the file gives none. */
    val location: String?,
    /** The file name it names, or why it names none. */
    val file: SourceFile,
    // What the file says about the song: reported, and compared by tags only when the playlist has them.
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
)

/**
 * A playlist read from a file: its proposed [name] (never blank) and its [entries] in order. [hasTags]:
 * its entries' title, artist and album are real tags (iTunes TXT/TSV and XML), so they can be compared;
 * an M3U's #EXTINF text is only shown ("Title - Artist" as iTunes writes it, never split).
 */
data class ImportedPlaylist(val name: String, val entries: List<ImportedEntry>, val hasTags: Boolean = false)

/** Why a whole file is not imported. */
enum class ImportRejection {
    /** Not an extension Nezh imports, or not the structure that extension stands for. */
    UNSUPPORTED_FORMAT,
    /** Over [MAX_IMPORT_BYTES]. */
    TOO_LARGE,
    /** Over [MAX_IMPORT_ENTRIES]. */
    TOO_MANY_ENTRIES,
    /** Its text encoding cannot be identified safely. */
    UNREADABLE_ENCODING,
    /** An HLS stream playlist (#EXT-X-* directives). */
    HLS_PLAYLIST,
    /** Broken: bad XML, a value of the wrong type, a row that does not match its header… */
    MALFORMED,
    /** iTunes XML that is not exactly one ordinary playlist (a library, a smart playlist, a folder, several). */
    NOT_A_SINGLE_PLAYLIST,
    /** XML with entity declarations or an internal DTD subset. */
    UNSAFE_XML,
}

sealed interface ParseResult {
    data class Parsed(val playlist: ImportedPlaylist) : ParseResult
    data class Rejected(val reason: ImportRejection) : ParseResult
}

/**
 * Reads [bytes], the file picked, by the extension of its [displayName] (any case): `.m3u`/`.m3u8`,
 * iTunes `.txt`/`.tsv`, or iTunes `.xml`/`.plist`. The proposed name is the playlist's own (iTunes
 * XML), else the file name without its extension. Blocking and CPU-bound: run it off the main thread.
 */
fun parsePlaylistFile(displayName: String, bytes: ByteArray): ParseResult {
    val extension = displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
    val parser: (ByteArray) -> ImportedPlaylist = when (extension) {
        "m3u" -> { b -> parseM3u(b, utf8Only = false) }
        "m3u8" -> { b -> parseM3u(b, utf8Only = true) }
        "txt", "tsv" -> ::parseItunesText
        "xml", "plist" -> ::parseItunesXml
        else -> return ParseResult.Rejected(ImportRejection.UNSUPPORTED_FORMAT)
    }
    if (bytes.size > MAX_IMPORT_BYTES) return ParseResult.Rejected(ImportRejection.TOO_LARGE)
    val read = try {
        parser(bytes)
    } catch (e: ImportRejected) {
        return ParseResult.Rejected(e.reason)
    }
    val name = read.name.trim().ifEmpty { displayName.substringBeforeLast('.') }
    return ParseResult.Parsed(read.copy(name = name, hasTags = extension in TAGGED_EXTENSIONS))
}

/** The formats whose entries carry real title, artist and album tags. */
private val TAGGED_EXTENSIONS = setOf("txt", "tsv", "xml", "plist")

/** Thrown by a parser to reject the whole file; [parsePlaylistFile] turns it into [ParseResult.Rejected]. */
internal class ImportRejected(val reason: ImportRejection) : Exception(reason.name)

/** Collects a file's entries, rejecting it as soon as there are more than [MAX_IMPORT_ENTRIES]. */
internal class EntryList {
    val entries = ArrayList<ImportedEntry>()

    operator fun plusAssign(entry: ImportedEntry) {
        if (entries.size == MAX_IMPORT_ENTRIES) throw ImportRejected(ImportRejection.TOO_MANY_ENTRIES)
        entries += entry
    }
}
