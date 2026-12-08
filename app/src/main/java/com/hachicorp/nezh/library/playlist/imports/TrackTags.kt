package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.Track
import java.util.Locale

// Strict matching by tags: a second way to find a song whose file name the library does not have,
// only when the source gives its title, artist and album (iTunes TXT/TSV and XML). Never approximate:
// the three tags must be equal (tagKey) and exactly one library song may have them.

/** The tags compared: nothing else (no album artist, duration, numbers or file names). */
enum class TagField { TITLE, ARTIST, ALBUM }

/**
 * [value] as tags are compared: NFC, without leading and trailing white space, runs of spaces as one,
 * in lower case (Locale.ROOT, whatever the device's language). Accents and punctuation count. Null
 * when there is no value (null or blank): a missing tag is never compared.
 */
fun tagKey(value: String?): String? {
    val text = value?.let(::nfc)?.trim()?.replace(SPACES, " ") ?: return null
    return text.ifEmpty { null }?.lowercase(Locale.ROOT)
}

private val SPACES = Regex(" {2,}")

/** A track's tags as compared: its title tag (never the file-name title), artist and album. */
internal fun Track.tagValue(field: TagField): String? = when (field) {
    TagField.TITLE -> tagTitle
    TagField.ARTIST -> artist
    TagField.ALBUM -> album
}

/** A source entry's tags. */
internal fun ImportedEntry.tagValue(field: TagField): String? = when (field) {
    TagField.TITLE -> title
    TagField.ARTIST -> artist
    TagField.ALBUM -> album
}

/** A tag the source and the library file both have, with different values ([tagKey]). */
data class TagConflict(val field: TagField, val source: String, val library: String)

/** The tags of [entry] that contradict [track]'s; a tag missing on either side is not compared. */
internal fun tagConflicts(entry: ImportedEntry, track: Track): List<TagConflict> = TagField.entries.mapNotNull { field ->
    val source = entry.tagValue(field)
    val library = track.tagValue(field)
    val sourceKey = tagKey(source) ?: return@mapNotNull null
    val libraryKey = tagKey(library) ?: return@mapNotNull null
    if (sourceKey == libraryKey) null else TagConflict(field, source!!, library!!)
}

/**
 * The library's songs by their three tags ([tagKey]), built once per import from the library already
 * read (no file is read again, nothing is stored). Songs without all three tags are not in it. Every
 * song with a key is kept, so several songs with the same tags are seen as ambiguous.
 */
internal class TrackTagIndex private constructor(private val byTags: Map<Key, List<LibraryMatch>>) {

    /** Every library song whose three tags equal [entry]'s, in the library's search order; the entry must have all three. */
    fun find(entry: ImportedEntry): List<LibraryMatch> = keyOf(entry::tagValue)?.let { byTags[it] }.orEmpty()

    private data class Key(val title: String, val artist: String, val album: String)

    companion object {
        /** [matches]: every library file, in the search order. */
        fun of(matches: List<LibraryMatch>): TrackTagIndex {
            val byTags = HashMap<Key, MutableList<LibraryMatch>>()
            for (match in matches) {
                val key = keyOf(match.track::tagValue) ?: continue
                byTags.getOrPut(key) { ArrayList(1) } += match
            }
            return TrackTagIndex(byTags)
        }

        private fun keyOf(value: (TagField) -> String?): Key? {
            val title = tagKey(value(TagField.TITLE)) ?: return null
            val artist = tagKey(value(TagField.ARTIST)) ?: return null
            val album = tagKey(value(TagField.ALBUM)) ?: return null
            return Key(title, artist, album)
        }
    }
}

// --- M3U/M3U8: title and artist only -------------------------------------------------------------

/**
 * The title and artist of an M3U entry as iTunes writes its #EXTINF text: "Title - Artist", with
 * exactly one " - " and both sides non-empty ([tagKey]). Anything else (no separator, several, an
 * empty side) gives nothing: the order is never guessed or reversed.
 */
internal fun itunesTitleAndArtist(extinf: String?): Pair<String, String>? {
    val parts = extinf?.split(TITLE_ARTIST_SEPARATOR) ?: return null
    if (parts.size != 2) return null
    val (title, artist) = parts
    return if (tagKey(title) == null || tagKey(artist) == null) null else title to artist
}

private const val TITLE_ARTIST_SEPARATOR = " - "

/**
 * The library's songs by title tag and artist ([tagKey]): for M3U/M3U8 entries whose file name the
 * library lacks (they have no album). Built at most once per import; songs without both tags are not
 * in it; every song with a key is kept, so several are seen as ambiguous.
 */
internal class TitleArtistIndex private constructor(private val byTitleArtist: Map<Pair<String, String>, List<LibraryMatch>>) {

    /** Every library song whose title tag and artist equal [title] and [artist], in the search order. */
    fun find(title: String, artist: String): List<LibraryMatch> {
        val key = (tagKey(title) ?: return emptyList()) to (tagKey(artist) ?: return emptyList())
        return byTitleArtist[key].orEmpty()
    }

    companion object {
        /** [matches]: every library file, in the search order. */
        fun of(matches: List<LibraryMatch>): TitleArtistIndex {
            val byTitleArtist = HashMap<Pair<String, String>, MutableList<LibraryMatch>>()
            for (match in matches) {
                val title = tagKey(match.track.tagValue(TagField.TITLE)) ?: continue
                val artist = tagKey(match.track.tagValue(TagField.ARTIST)) ?: continue
                byTitleArtist.getOrPut(title to artist) { ArrayList(1) } += match
            }
            return TitleArtistIndex(byTitleArtist)
        }
    }
}

// --- M3U/M3U8: composite artist credits (suggestions only) --------------------------------------

/**
 * The first component of a composite artist credit: the text before its first "/" or ";" (with or
 * without spaces), trimmed. Null for a credit without either (or with nothing before it). Nothing else
 * is a separator ("&", ",", "y", "and", "con", "+", "feat", "ft" are part of the credit), and the first
 * component is not taken to be the primary artist.
 */
internal fun firstCreditComponent(credit: String?): String? {
    val end = credit?.indexOfAny(CREDIT_SEPARATORS) ?: return null
    if (end < 0) return null
    return credit.substring(0, end).trim().ifEmpty { null }
}

private val CREDIT_SEPARATORS = charArrayOf('/', ';')

/**
 * The library's songs whose artist credit is composite, by title tag and the credit's first component
 * ([tagKey]): possible matches for M3U/M3U8 entries that strict title + artist matching does not find.
 * Built at most once per import; only ever suggested, never imported without the user's choice.
 */
internal class CompositeCreditIndex private constructor(private val byTitleFirst: Map<Pair<String, String>, List<LibraryMatch>>) {

    /** Every library song with title tag [title] whose credit's first component is [artist], in the search order. */
    fun find(title: String, artist: String): List<LibraryMatch> {
        val key = (tagKey(title) ?: return emptyList()) to (tagKey(artist) ?: return emptyList())
        return byTitleFirst[key].orEmpty()
    }

    companion object {
        /** [matches]: every library file, in the search order. */
        fun of(matches: List<LibraryMatch>): CompositeCreditIndex {
            val byTitleFirst = HashMap<Pair<String, String>, MutableList<LibraryMatch>>()
            for (match in matches) {
                val title = tagKey(match.track.tagValue(TagField.TITLE)) ?: continue
                val first = tagKey(firstCreditComponent(match.track.tagValue(TagField.ARTIST))) ?: continue
                byTitleFirst.getOrPut(title to first) { ArrayList(1) } += match
            }
            return CompositeCreditIndex(byTitleFirst)
        }
    }
}

/** The tags [entry] lacks for strict matching. */
internal fun missingTags(entry: ImportedEntry): List<TagField> = TagField.entries.filter { tagKey(entry.tagValue(it)) == null }
