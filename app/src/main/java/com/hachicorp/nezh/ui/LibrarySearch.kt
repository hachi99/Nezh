package com.hachicorp.nezh.ui

import com.hachicorp.nezh.library.Track
import java.text.CollationKey
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

// Library search, in memory: over LibraryState.tracks, which the library already keeps, in its
// order. Pure functions: the screen runs them off the main thread.

/**
 * The searchable text of every track of a library, in library order: for each track, its displayed
 * title, artist, album and file name (without extension), as [searchKey]s. Folder paths are not
 * searched. Made once per version of the library ([searchIndex]).
 */
internal class SearchIndex(internal val keys: List<List<String>>)

internal fun searchIndex(tracks: List<Track>): SearchIndex =
    SearchIndex(tracks.map { t -> listOfNotNull(t.title, t.performer, t.album, t.fileTitle).map(::searchKey) })

/**
 * The positions (in library order) of the tracks matching [query]: each of its words is part of at
 * least one of the track's fields, not necessarily the same one. A query without words (blank, or
 * only signs) matches nothing.
 */
internal fun search(index: SearchIndex, query: String): List<Int> {
    val words = searchKey(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    return index.keys.indices.filter { i ->
        val fields = index.keys[i]
        words.all { word -> fields.any { it.contains(word) } }
    }
}

/**
 * [text] as search compares it:
 * - lower case;
 * - without the accents of Latin letters ("Canción" → "cancion", "Björk" → "bjork", "ñ" → "n");
 * - every character that is not a letter or a digit (punctuation, signs, spaces) is a separator,
 *   written as one space ("¿Dónde?" → " donde ").
 * Other scripts are kept as they are: their marks are part of the letter ("が" stays "が").
 */
internal fun searchKey(text: String): String {
    val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
    val out = StringBuilder(decomposed.length)
    var afterLatinLetter = false
    var i = 0
    while (i < decomposed.length) {
        val cp = decomposed.codePointAt(i)
        i += Character.charCount(cp)
        when {
            isMark(cp) -> if (!afterLatinLetter) out.appendCodePoint(cp)
            Character.isLetterOrDigit(cp) -> {
                out.appendCodePoint(Character.toLowerCase(cp))
                afterLatinLetter = Character.isLetter(cp) && isLatin(cp)
            }
            else -> {
                out.append(' ')
                afterLatinLetter = false
            }
        }
    }
    // Marks kept (other scripts) go back onto their letters.
    return Normalizer.normalize(out, Normalizer.Form.NFC)
}

/**
 * Whether the letter [cp] is of the Latin script, as Character.UnicodeScript says (which needs
 * API 24; the app supports 23). LibrarySearchTest checks it against Character.UnicodeScript.
 */
internal fun isLatin(cp: Int): Boolean = LATIN_LETTERS.any { cp in it }

/** The Latin script's letters, from Character.UnicodeScript (Unicode 16, JDK 25). */
private val LATIN_LETTERS = arrayOf(
    0x0041..0x005A, 0x0061..0x007A, 0x00AA..0x00AA, 0x00BA..0x00BA,
    0x00C0..0x00D6, 0x00D8..0x00F6, 0x00F8..0x02B8, 0x02E0..0x02E4,
    0x1D00..0x1D25, 0x1D2C..0x1D5C, 0x1D62..0x1D65, 0x1D6B..0x1D77,
    0x1D79..0x1DBE, 0x1E00..0x1EFF, 0x2071..0x2071, 0x207F..0x207F,
    0x2090..0x209C, 0x212A..0x212B, 0x2132..0x2132, 0x214E..0x214E,
    0x2183..0x2184, 0x2C60..0x2C7F, 0xA722..0xA787, 0xA78B..0xA7CD,
    0xA7D0..0xA7D1, 0xA7D3..0xA7D3, 0xA7D5..0xA7DC, 0xA7F2..0xA7FF,
    0xAB30..0xAB5A, 0xAB5C..0xAB64, 0xAB66..0xAB69, 0xFB00..0xFB06,
    0xFF21..0xFF3A, 0xFF41..0xFF5A, 0x10780..0x10785, 0x10787..0x107B0,
    0x107B2..0x107BA, 0x1DF00..0x1DF1E, 0x1DF25..0x1DF2A,
)

private fun isMark(cp: Int): Boolean = when (Character.getType(cp)) {
    Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> true
    else -> false
}

/** The results of a search shown under one artist ([artist] null: songs without one). */
internal class ArtistGroup(val artist: String?, val tracks: List<Track>)

/**
 * The tracks at [positions] (a search's results, in library order) grouped by artist, as Buscar
 * shows them and as its queue plays them ([List.flatMap] of the groups):
 * - artists alphabetically, with [locale]'s collator at secondary strength (case is ignored, accents
 *   are a secondary difference); artists equal at that strength are one group, headed by the
 *   spelling of its first song;
 * - songs without an artist (none, or blank) in one last group;
 * - within a group, songs keep the library's order, which is by title ([com.hachicorp.nezh.library.TitleOrder]).
 */
internal fun searchGroups(tracks: List<Track>, positions: List<Int>, locale: Locale = Locale.getDefault()): List<ArtistGroup> {
    val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    val byArtist = LinkedHashMap<CollationKey?, MutableList<Track>>()
    for (position in positions) {
        val track = tracks[position]
        val artist = track.performer?.takeIf { it.isNotBlank() }
        byArtist.getOrPut(artist?.let(collator::getCollationKey)) { ArrayList() } += track
    }
    val named = byArtist.entries.filter { it.key != null }.sortedBy { it.key }
        .map { ArtistGroup(it.value.first().performer, it.value) }
    val unknown = byArtist[null]?.let { listOf(ArtistGroup(null, it)) }.orEmpty()
    return named + unknown
}
