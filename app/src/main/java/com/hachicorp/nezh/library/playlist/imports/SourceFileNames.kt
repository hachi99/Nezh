package com.hachicorp.nezh.library.playlist.imports

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

// The file name an imported playlist entry names: the only thing that resolves it to a library file
// (see LibraryFileIndex). The path around it is never used for matching. Names are returned exactly as
// the source writes them (after percent-decoding a file URI); matching normalizes them.

/** Why an imported entry has no library song. */
enum class UnavailableReason {
    /** A URI with a scheme other than `file` (a stream, a web address…): never downloaded. */
    REMOTE_REFERENCE,
    /** The source gives an empty location. */
    EMPTY_LOCATION,
    /** iTunes XML: a playlist item without a Track ID. */
    TRACK_ID_MISSING,
    /** iTunes XML: a Track ID that is not in the file's Tracks. */
    TRACK_ID_UNKNOWN,
    /** iTunes XML: a track without a Location. */
    NO_LOCATION,
    /** The location names no file (ends in a separator, `.`/`..`, or cannot be decoded). */
    NO_FILE_NAME,
    /** No library file has that name (a playlist without tags: M3U/M3U8, matched by name only). */
    NOT_IN_LIBRARY,
    /** No library file has that name, and the source lacks the title, artist or album to look by tags. */
    MISSING_TAGS,
    /** No library file has that name, and no library song has the same title, artist and album. */
    NO_TAG_MATCH,
    /** No library file has that name, and several library songs have the same title, artist and album. */
    AMBIGUOUS_TAGS,
    /** The library file with that name has a title, artist or album that contradicts the source's. */
    TAG_CONFLICT,
    /** M3U/M3U8: no library file has that name, and no library song has its #EXTINF title and artist. */
    NO_TITLE_ARTIST_MATCH,
    /** M3U/M3U8: no library file has that name, and several library songs have its #EXTINF title and artist. */
    AMBIGUOUS_TITLE_ARTIST,
    /** M3U/M3U8: a possible match through a composite artist credit was offered, and the user did not select it. */
    SUGGESTION_NOT_CONFIRMED,
}

/** The file name a source location names, or why it names none. */
sealed interface SourceFile {
    /** [fileName] exactly as the source writes it, extension included. */
    data class Named(val fileName: String) : SourceFile
    data class Unnamed(val reason: UnavailableReason) : SourceFile
}

/**
 * An M3U/M3U8 reference: a `file:` URI, another URI (remote), or a path in any system's form
 * (POSIX, Windows, UNC, relative), which is not percent-decoded. A one-letter "scheme" is a Windows
 * drive (`C:\Music\a.flac`), not a URI.
 */
fun m3uSourceFile(reference: String): SourceFile = when {
    reference.isBlank() -> SourceFile.Unnamed(UnavailableReason.EMPTY_LOCATION)
    else -> when (schemeOf(reference)) {
        null -> lastSegment(reference, '/', '\\')
        "file" -> fileUriName(reference)
        else -> SourceFile.Unnamed(UnavailableReason.REMOTE_REFERENCE)
    }
}

/**
 * An iTunes TXT/TSV location. iTunes for Windows writes a Windows path (a drive letter, or UNC);
 * iTunes for macOS writes an HFS path, whose separator is `:` (a `/` there is part of a name).
 * A POSIX name that contains `:` cannot be told apart in an HFS path: its part after the `:` is taken.
 */
fun itunesTextSourceFile(location: String): SourceFile = when {
    location.isBlank() -> SourceFile.Unnamed(UnavailableReason.EMPTY_LOCATION)
    WINDOWS_PATH.containsMatchIn(location) -> lastSegment(location, '\\', '/')
    else -> lastSegment(location, ':')
}

/** An iTunes XML `Location`: a `file:` URI; any other URI is remote. */
fun itunesXmlSourceFile(location: String): SourceFile = when {
    location.isBlank() -> SourceFile.Unnamed(UnavailableReason.EMPTY_LOCATION)
    schemeOf(location) == "file" -> fileUriName(location)
    else -> SourceFile.Unnamed(UnavailableReason.REMOTE_REFERENCE)
}

/** `C:\` or `C:/` (a drive), or `\\server` (UNC), at the start. */
private val WINDOWS_PATH = Regex("""^(?:[A-Za-z]:[\\/]|\\\\)""")

/** A URI scheme (RFC 3986) of two characters or more, in lower case; null when there is none. */
private val SCHEME = Regex("""^([A-Za-z][A-Za-z0-9+.\-]+):""")

private fun schemeOf(text: String): String? = SCHEME.find(text)?.groupValues?.get(1)?.lowercase(Locale.ROOT)

/** The text after the last of [separators]; none when that is empty, `.` or `..`. */
private fun lastSegment(path: String, vararg separators: Char): SourceFile {
    val name = path.substring(path.lastIndexOfAny(separators) + 1)
    return if (name.isEmpty() || name == "." || name == "..") SourceFile.Unnamed(UnavailableReason.NO_FILE_NAME) else SourceFile.Named(name)
}

/**
 * The name in a `file:` URI: its path (after an authority such as `localhost`, before a query or
 * fragment) is split on `/` first, then only its last segment is percent-decoded, so `%2F` stays
 * part of the name. `+` is not a space. A malformed escape or bytes that are not UTF-8: no name.
 */
private fun fileUriName(uri: String): SourceFile {
    val afterScheme = uri.substring(uri.indexOf(':') + 1)
    val path = if (afterScheme.startsWith("//")) {
        afterScheme.substring(2).let { authorityAndPath -> authorityAndPath.indexOf('/').let { if (it < 0) "" else authorityAndPath.substring(it) } }
    } else {
        afterScheme
    }
    val segment = path.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val decoded = percentDecoded(segment) ?: return SourceFile.Unnamed(UnavailableReason.NO_FILE_NAME)
    return lastSegment(decoded)
}

/** [text] with its `%XX` escapes decoded as UTF-8 (strict); null if an escape or the bytes are invalid. */
private fun percentDecoded(text: String): String? {
    if ('%' !in text) return text
    val bytes = ByteArrayOutputStream(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '%') {
            if (i + 2 >= text.length) return null // fewer than two hex digits left
            val high = Character.digit(text[i + 1], 16)
            val low = Character.digit(text[i + 2], 16)
            if (high < 0 || low < 0) return null
            bytes.write(high * 16 + low)
            i += 3
        } else {
            val end = if (Character.isHighSurrogate(c) && i + 1 < text.length) i + 2 else i + 1
            bytes.write(text.substring(i, end).toByteArray(Charsets.UTF_8))
            i = end
        }
    }
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes.toByteArray()))
            .toString()
    } catch (e: CharacterCodingException) {
        null // not UTF-8: the location names no file Nezh can match
    }
}
