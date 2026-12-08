package com.hachicorp.nezh.library.playlist.imports

/**
 * An M3U or M3U8 playlist ([m3uText] for its encoding). Each line, trimmed, is:
 * - empty: ignored;
 * - `#EXT-X-…` (any case): an HLS stream playlist, so the whole file is rejected;
 * - `#EXTINF:…`: the title of the next entry, the text after its first comma outside quotes (never
 *   split into artist and title);
 * - any other `#` line (#EXTM3U, #EXTART…): ignored;
 * - anything else: an entry, in order, repeats included ([m3uSourceFile]).
 * No #EXTM3U header is needed. Its name is the file's (M3U has none).
 */
internal fun parseM3u(bytes: ByteArray, utf8Only: Boolean): ImportedPlaylist {
    val entries = EntryList()
    var title: String? = null
    for (raw in linesOf(m3uText(bytes, utf8Only))) {
        val line = raw.trim()
        when {
            line.isEmpty() -> Unit
            line.startsWith("#EXT-X-", ignoreCase = true) -> throw ImportRejected(ImportRejection.HLS_PLAYLIST)
            line.startsWith("#EXTINF:", ignoreCase = true) -> title = extinfTitle(line)
            line.startsWith("#") -> Unit
            else -> {
                entries += ImportedEntry(location = line, file = m3uSourceFile(line), title = title)
                title = null
            }
        }
    }
    return ImportedPlaylist(name = "", entries = entries.entries)
}

/** `#EXTINF:<duration> <attributes>,<title>`: the text after the first comma outside quotes; null if blank. */
private fun extinfTitle(line: String): String? {
    var quoted = false
    for (i in line.indices) {
        when (line[i]) {
            '"' -> quoted = !quoted
            ',' -> if (!quoted) return line.substring(i + 1).trim().ifEmpty { null }
        }
    }
    return null
}
