package com.hachicorp.nezh.library.playlist.imports

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.io.StringReader

/**
 * An iTunes XML playlist export: a plist whose top dictionary has `Tracks` (a dictionary of track
 * dictionaries by Track ID) and `Playlists` (an array with exactly one ordinary playlist).
 *
 * Safety, before parsing: the text must be UTF-8 ([utf8Text]); a file with an entity declaration or an
 * internal DTD subset is rejected (UNSAFE_XML), and so is any reference but XML's own (MALFORMED).
 * Android's pull parser then reads it without processing the DOCTYPE, so no external DTD or entity is
 * ever read.
 *
 * - A library export, a smart playlist or a folder (Master, Smart Info, Smart Criteria, Folder,
 *   Distinguished Kind), several playlists or none: NOT_A_SINGLE_PLAYLIST.
 * - Its items, in order, name tracks by Track ID; an item without one, an unknown one, a track without
 *   a Location, or a Location that names no file keeps the entry, unavailable. No Playlist Items: empty.
 * - Values of the wrong type, or broken XML: MALFORMED. No Tracks or Playlists: UNSUPPORTED_FORMAT.
 * Only Name, Artist, Album and Location are kept from a track; everything else is skipped.
 */
internal fun parseItunesXml(bytes: ByteArray): ImportedPlaylist {
    val text = utf8Text(bytes)
    rejectUnsafeDeclarations(text)
    // Android's parser drops an undeclared entity silently (measured on API 29): "a&x;.mp3" would
    // become "a.mp3" and could match another file. Only XML's own references are allowed.
    if (UNKNOWN_REFERENCE.containsMatchIn(text)) throw ImportRejected(ImportRejection.MALFORMED)
    return try {
        PlistReader(text).read()
    } catch (e: XmlPullParserException) {
        throw ImportRejected(ImportRejection.MALFORMED)
    } catch (e: IOException) {
        throw ImportRejected(ImportRejection.MALFORMED)
    }
}

/** Entity declarations (general or parameter) and internal DTD subsets: never needed by iTunes. */
private fun rejectUnsafeDeclarations(text: String) {
    if ("<!ENTITY" in text) throw ImportRejected(ImportRejection.UNSAFE_XML)
    val doctype = text.indexOf("<!DOCTYPE")
    if (doctype < 0) return
    // The declaration ends at the first '>' outside its quoted identifiers; a '[' before it opens a subset.
    var quote: Char? = null
    for (i in doctype until text.length) {
        val c = text[i]
        when {
            quote != null -> if (c == quote) quote = null
            c == '"' || c == '\'' -> quote = c
            c == '[' -> throw ImportRejected(ImportRejection.UNSAFE_XML)
            c == '>' -> return
        }
    }
    throw ImportRejected(ImportRejection.UNSAFE_XML) // never closed
}

/** An `&` that does not start one of XML's five predefined entities or a character reference. */
private val UNKNOWN_REFERENCE = Regex("""&(?!(?:amp|lt|gt|quot|apos);|#[0-9]+;|#x[0-9A-Fa-f]+;)""")

/** Playlist keys of what is not one ordinary playlist. */
private val NOT_ORDINARY = setOf("Master", "Smart Info", "Smart Criteria", "Folder", "Distinguished Kind")

private class TrackInfo(val name: String?, val artist: String?, val album: String?, val location: String?)

private class PlistReader(text: String) {
    private val parser: XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(StringReader(text))
    }

    fun read(): ImportedPlaylist {
        if (parser.nextTag() != XmlPullParser.START_TAG || parser.name != "plist") unsupported()
        if (parser.nextTag() != XmlPullParser.START_TAG || parser.name != "dict") unsupported()
        var tracks: Map<Long, TrackInfo>? = null
        var playlist: Pair<String?, List<Long?>>? = null
        var playlists = false
        forEachEntry { key ->
            when (key) {
                "Tracks" -> tracks = readTracks()
                "Playlists" -> { playlists = true; playlist = readPlaylists() }
                else -> skip()
            }
        }
        if (parser.nextTag() != XmlPullParser.END_TAG || parser.name != "plist") malformed()
        // Nothing but white space after the root element.
        var after = parser.next()
        while (after == XmlPullParser.TEXT && parser.isWhitespace) after = parser.next()
        if (after != XmlPullParser.END_DOCUMENT) malformed()
        val byId = tracks ?: unsupported()
        if (!playlists) unsupported()
        val (name, items) = playlist ?: throw ImportRejected(ImportRejection.NOT_A_SINGLE_PLAYLIST)

        val entries = EntryList()
        for (id in items) entries += entryOf(id, byId)
        return ImportedPlaylist(name = name.orEmpty(), entries = entries.entries)
    }

    private fun entryOf(id: Long?, tracks: Map<Long, TrackInfo>): ImportedEntry {
        if (id == null) return ImportedEntry(null, SourceFile.Unnamed(UnavailableReason.TRACK_ID_MISSING))
        val track = tracks[id] ?: return ImportedEntry(null, SourceFile.Unnamed(UnavailableReason.TRACK_ID_UNKNOWN))
        val file = track.location?.let(::itunesXmlSourceFile) ?: SourceFile.Unnamed(UnavailableReason.NO_LOCATION)
        return ImportedEntry(track.location, file, track.name, track.artist, track.album)
    }

    /** `Tracks`: a dictionary of track dictionaries, keyed by Track ID. */
    private fun readTracks(): Map<Long, TrackInfo> {
        expectStart("dict")
        val tracks = HashMap<Long, TrackInfo>()
        forEachEntry { key ->
            val id = key.toLongOrNull() ?: malformed()
            expectStart("dict")
            var name: String? = null
            var artist: String? = null
            var album: String? = null
            var location: String? = null
            forEachEntry { field ->
                when (field) {
                    "Name" -> name = readString()
                    "Artist" -> artist = readString()
                    "Album" -> album = readString()
                    "Location" -> location = readString()
                    else -> skip()
                }
            }
            tracks[id] = TrackInfo(name?.ifBlank { null }, artist?.ifBlank { null }, album?.ifBlank { null }, location?.ifEmpty { null })
        }
        return tracks
    }

    /** `Playlists`: exactly one ordinary playlist (its name and its items' Track IDs); null if there is none. */
    private fun readPlaylists(): Pair<String?, List<Long?>>? {
        expectStart("array")
        var found: Pair<String?, List<Long?>>? = null
        while (parser.nextTag() == XmlPullParser.START_TAG) {
            if (found != null) throw ImportRejected(ImportRejection.NOT_A_SINGLE_PLAYLIST)
            found = readPlaylist()
        }
        return found
    }

    private fun readPlaylist(): Pair<String?, List<Long?>> {
        expectCurrent("dict")
        var name: String? = null
        var items: List<Long?> = emptyList()
        forEachEntry { key ->
            when (key) {
                in NOT_ORDINARY -> throw ImportRejected(ImportRejection.NOT_A_SINGLE_PLAYLIST)
                "Name" -> name = readString()
                "Playlist Items" -> items = readItems()
                else -> skip()
            }
        }
        return name to items
    }

    /** `Playlist Items`: an array of dictionaries, each with its Track ID (null when it has none). */
    private fun readItems(): List<Long?> {
        expectStart("array")
        val items = ArrayList<Long?>()
        while (parser.nextTag() == XmlPullParser.START_TAG) {
            expectCurrent("dict")
            var id: Long? = null
            forEachEntry { key -> if (key == "Track ID") id = readInteger() else skip() }
            if (items.size == MAX_IMPORT_ENTRIES) throw ImportRejected(ImportRejection.TOO_MANY_ENTRIES)
            items += id
        }
        return items
    }

    // --- plist primitives: the parser is on the START_TAG of a dict when forEachEntry starts ---------

    /** Each `<key>` of the dict the parser is in, with the parser then before its value; ends on `</dict>`. */
    private inline fun forEachEntry(onEntry: (String) -> Unit) {
        while (parser.nextTag() == XmlPullParser.START_TAG) {
            if (parser.name != "key") malformed()
            onEntry(parser.nextText())
        }
        if (parser.name != "dict") malformed()
    }

    private fun readString(): String {
        expectStart("string")
        return parser.nextText()
    }

    private fun readInteger(): Long {
        expectStart("integer")
        return parser.nextText().trim().toLongOrNull() ?: malformed()
    }

    /** Skips the next value, whatever it is (empty elements such as `<true/>` included). */
    private fun skip() {
        if (parser.nextTag() != XmlPullParser.START_TAG) malformed()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> malformed()
            }
        }
    }

    private fun expectStart(tag: String) {
        if (parser.nextTag() != XmlPullParser.START_TAG) malformed()
        expectCurrent(tag)
    }

    private fun expectCurrent(tag: String) {
        if (parser.name != tag) malformed()
    }

    private fun malformed(): Nothing = throw ImportRejected(ImportRejection.MALFORMED)

    private fun unsupported(): Nothing = throw ImportRejected(ImportRejection.UNSUPPORTED_FORMAT)
}
