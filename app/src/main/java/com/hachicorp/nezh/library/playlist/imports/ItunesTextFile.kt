package com.hachicorp.nezh.library.playlist.imports

/** The columns read, by their headers in Spanish and English iTunes (as [headerKey] makes them). */
private enum class ItunesColumn(vararg headers: String) {
    LOCATION("Ubicación", "Location"),
    NAME("Nombre", "Name"),
    ARTIST("Artista", "Artist"),
    ALBUM("Álbum", "Album");

    val keys: Set<String> = headers.mapTo(HashSet(), ::headerKey)
}

/**
 * An iTunes TXT/TSV playlist ([itunesTextText] for its encoding): a header row, then one row per
 * entry, fields separated by tabs, with no quoting (a quote is text).
 * - Columns are found by header ([ItunesColumn]), in any position; others are ignored. The location
 *   column is required: without it the structure is not recognized. A known header twice is malformed.
 * - Every row must have as many fields as the header; otherwise the file is malformed (no row is
 *   guessed at). Empty lines are ignored.
 * - An empty location keeps the entry, unavailable. Name, artist and album are only shown.
 * Its name is the file's.
 */
internal fun parseItunesText(bytes: ByteArray): ImportedPlaylist {
    val lines = linesOf(itunesTextText(bytes)).filter { it.isNotEmpty() }
    val header = lines.firstOrNull()?.split('\t') ?: throw ImportRejected(ImportRejection.UNSUPPORTED_FORMAT)
    val columns = HashMap<ItunesColumn, Int>()
    header.forEachIndexed { index, text ->
        val column = ItunesColumn.entries.firstOrNull { headerKey(text) in it.keys } ?: return@forEachIndexed
        if (columns.put(column, index) != null) throw ImportRejected(ImportRejection.MALFORMED)
    }
    val location = columns[ItunesColumn.LOCATION] ?: throw ImportRejected(ImportRejection.UNSUPPORTED_FORMAT)
    fun List<String>.field(column: ItunesColumn): String? = columns[column]?.let { this[it] }?.takeIf { it.isNotBlank() }

    val entries = EntryList()
    for (line in lines.drop(1)) {
        val fields = line.split('\t')
        if (fields.size != header.size) throw ImportRejected(ImportRejection.MALFORMED)
        entries += ImportedEntry(
            location = fields[location].takeIf { it.isNotBlank() },
            file = itunesTextSourceFile(fields[location]),
            title = fields.field(ItunesColumn.NAME),
            artist = fields.field(ItunesColumn.ARTIST),
            album = fields.field(ItunesColumn.ALBUM),
        )
    }
    return ImportedPlaylist(name = "", entries = entries.entries)
}
