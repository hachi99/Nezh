package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.Track
import java.text.Normalizer
import java.util.Locale

/** A library file an imported file name matched, and where it is (for the report). */
data class LibraryMatch(
    val track: Track,
    /** Its folder's place in the user's folder list, from 1 (every folder counts, readable or not). */
    val rootOrdinal: Int,
    /** Its folder's name. */
    val rootName: String,
    /** Its path inside that folder: "<subdirectories>/<file name>". */
    val innerPath: String,
)

/** What an imported file name resolves to. */
sealed interface Resolution {
    /** [match] is used; [others] have the same name too, in the search order. */
    data class Found(val match: LibraryMatch, val others: List<LibraryMatch>) : Resolution
    data object NotFound : Resolution
}

/**
 * The library's files by name, built in memory from [LibraryState] for one import (no index is
 * stored). A file name resolves only to files with exactly that name (both in NFC; case and extension
 * count); among several, the first in the search order is used:
 * 1. the folders in the user's order (the order they were added);
 * 2. inside a folder, depth first: a directory's files before its subdirectories;
 * 3. files and subdirectories by name: their lower case (Locale.ROOT), then the names as they are, both
 *    in String.compareTo's order (UTF-16 code units), after NFC: no Collator, nothing from the device's
 *    language;
 * 4. then the track id, so the order is total.
 * The library already lists each track once (nested folders: through the first folder), so the same
 * file is never two matches. Only tracks [LibraryState] shows (readable folders) are found.
 */
class LibraryFileIndex private constructor(
    private val byName: Map<String, List<LibraryMatch>>,
    private val similar: SimilarFileNames,
    /** Every library file, in the search order (read only: for the tag index). */
    internal val all: List<LibraryMatch>,
) {

    fun resolve(fileName: String): Resolution {
        val matches = byName[nfc(fileName)] ?: return Resolution.NotFound
        return Resolution.Found(matches.first(), matches.drop(1))
    }

    /** Files whose names only look like [fileName] ([SimilarFileNames]): for the report, never a match. */
    fun similarTo(fileName: String): List<Suggestion> = similar.similarTo(fileName)

    companion object {
        fun of(library: LibraryState): LibraryFileIndex = of(library.folders.map { it.key to it.name }, library.tracks)

        /** [roots]: the user's folders in their order, with their names. Pure: also for JVM tests. */
        internal fun of(roots: List<Pair<FolderKey, String>>, tracks: List<Track>): LibraryFileIndex {
            val places = roots.withIndex().associate { (i, root) -> root.first to (i + 1 to root.second) }
            val all = ArrayList<Placed>(tracks.size)
            for (track in tracks) {
                val (ordinal, rootName) = places[track.folder] ?: continue
                all += Placed(LibraryMatch(track, ordinal, rootName, track.innerPath), track.innerPath.split('/').map(::nfc))
            }
            all.sortWith(SEARCH_ORDER)
            val byName = all.groupBy({ it.segments.last() }, { it.match })
            val matches = all.map { it.match }
            return LibraryFileIndex(byName, SimilarFileNames.of(matches), matches)
        }

        private class Placed(val match: LibraryMatch, val segments: List<String>)

        private val SEARCH_ORDER: Comparator<Placed> =
            compareBy<Placed> { it.match.rootOrdinal }
                .then { a, b -> comparePaths(a.segments, b.segments) }
                .thenBy { it.match.track.id }
    }
}

/**
 * Two file paths of one folder (NFC segments, the file last) in depth-first order, a directory's
 * files before its subdirectories: at the first segment that differs, a file comes before a
 * directory; otherwise the names decide ([compareNames]).
 */
internal fun comparePaths(a: List<String>, b: List<String>): Int {
    val common = minOf(a.size, b.size)
    for (i in 0 until common) {
        if (a[i] == b[i]) continue
        val aIsFile = i == a.lastIndex
        val bIsFile = i == b.lastIndex
        return when {
            aIsFile && !bIsFile -> -1
            bIsFile && !aIsFile -> 1
            else -> compareNames(a[i], b[i])
        }
    }
    return a.size.compareTo(b.size)
}

/** By lower case (Locale.ROOT), then as they are; both in UTF-16 code unit order. */
internal fun compareNames(a: String, b: String): Int {
    val byLowerCase = a.lowercase(Locale.ROOT).compareTo(b.lowercase(Locale.ROOT))
    return if (byLowerCase != 0) byLowerCase else a.compareTo(b)
}

internal fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)
