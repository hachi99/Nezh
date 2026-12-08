package com.hachicorp.nezh.library.playlist.imports

import java.util.Locale

// Library files whose names look like one an import did not find: suggestions for the report only.
// They never resolve an entry (LibraryFileIndex.resolve stays exact) and never change any count.

/** How a suggested file's name differs from the name the source asked for. */
enum class NameDifference {
    /** The leading track number's digits differ, or it is missing on one side ("1-01 Title" / "01 - Title"). */
    TRACK_NUMBER,
    /** The file has more text before the title, usually an artist ("Artist - Title"). */
    TEXT_BEFORE_TITLE,
    /** Text in brackets differs or is missing ("Title" / "Title (Live)"): maybe another version. */
    EXTRA_TEXT,
    /** Upper and lower case. */
    CASE,
    /** Spaces, hyphens, underscores or punctuation. */
    SPACING_PUNCTUATION,
    /** The file's extension (another format). */
    EXTENSION,
}

/** A library file whose name looks like the one asked for: never a match, only something to check. */
data class Suggestion(val match: LibraryMatch, val differences: Set<NameDifference>)

/**
 * The library's file names by loose keys. A name is seen as "<track number><title><bracketed text>.<ext>";
 * its key is its title in lower case (Locale.ROOT) with only letters and digits. A file is suggested when
 * its key, or the key of what follows one of its " - " (the text before it being an artist, usually),
 * equals the asked name's key, with or without the bracketed text of either. Exact matches are not
 * suggestions. All are kept, in the library's search order.
 */
internal class SimilarFileNames private constructor(
    private val byKey: Map<String, List<LibraryMatch>>,
    private val order: Map<LibraryMatch, Int>,
) {

    fun similarTo(fileName: String): List<Suggestion> {
        val asked = NameParts(fileName)
        val found = LinkedHashSet<LibraryMatch>()
        for (key in asked.keys()) byKey[key]?.let(found::addAll)
        return found
            .filter { nfc(it.innerPath.substringAfterLast('/')) != asked.name }
            .sortedBy { order.getValue(it) }
            .map { Suggestion(it, differences(asked, NameParts(it.innerPath.substringAfterLast('/')))) }
    }

    companion object {
        /** [matches]: every library file, in the search order. */
        fun of(matches: List<LibraryMatch>): SimilarFileNames {
            val byKey = HashMap<String, MutableList<LibraryMatch>>()
            for (match in matches) {
                val parts = NameParts(match.innerPath.substringAfterLast('/'))
                val keys = LinkedHashSet<String>()
                for (title in parts.titles()) {
                    keys += looseKey(title)
                    keys += looseKey(withoutBrackets(title))
                }
                keys.filter { it.isNotEmpty() }.forEach { byKey.getOrPut(it) { ArrayList(1) } += match }
            }
            return SimilarFileNames(byKey, matches.withIndex().associate { (i, match) -> match to i })
        }
    }
}

/** A file name split as the suggestions see it. */
private class NameParts(raw: String) {
    val name = nfc(raw)
    private val dot = name.lastIndexOf('.')
    val stem = if (dot > 0) name.substring(0, dot) else name
    val extension = if (dot > 0) name.substring(dot + 1) else ""
    val trackNumber = TRACK_NUMBER.find(stem)?.value?.takeIf { it.length < stem.length }.orEmpty()
    val body = stem.substring(trackNumber.length)

    /** The asked name's keys: its title, with and without its bracketed text. */
    fun keys(): List<String> = listOf(looseKey(body), looseKey(withoutBrackets(body))).filter { it.isNotEmpty() }.distinct()

    /** The file's possible titles: its body, then what follows each " - " in it. */
    fun titles(): List<String> = buildList {
        add(body)
        var at = body.indexOf(SEPARATOR)
        while (at >= 0) {
            add(body.substring(at + SEPARATOR.length))
            at = body.indexOf(SEPARATOR, at + 1)
        }
    }
}

/** What separates the two names, comparing the asked title with the file's title that matched it. */
private fun differences(asked: NameParts, file: NameParts): Set<NameDifference> {
    val wanted = looseKey(asked.body)
    val wantedShort = looseKey(withoutBrackets(asked.body))
    val titles = file.titles()
    val title = titles.firstOrNull { looseKey(it) == wanted }
        ?: titles.first { looseKey(it) == wanted || looseKey(withoutBrackets(it)) == wantedShort || looseKey(withoutBrackets(it)) == wanted || looseKey(it) == wantedShort }
    val result = sortedSetOf<NameDifference>()
    if (title !== titles.first()) result += NameDifference.TEXT_BEFORE_TITLE
    when {
        asked.trackNumber.filter(Char::isDigit) != file.trackNumber.filter(Char::isDigit) -> result += NameDifference.TRACK_NUMBER
        asked.trackNumber != file.trackNumber -> result += NameDifference.SPACING_PUNCTUATION // "09 " / "09-"
    }
    val sameBrackets = looseKey(title) == wanted
    if (!sameBrackets) result += NameDifference.EXTRA_TEXT
    val a = if (sameBrackets) asked.body else withoutBrackets(asked.body)
    val b = if (sameBrackets) title else withoutBrackets(title)
    if (a != b) {
        if (a.lowercase(Locale.ROOT) == b.lowercase(Locale.ROOT)) {
            result += NameDifference.CASE
        } else {
            val lettersA = a.filter(Char::isLetterOrDigit)
            val lettersB = b.filter(Char::isLetterOrDigit)
            result += NameDifference.SPACING_PUNCTUATION
            if (lettersA != lettersB) result += NameDifference.CASE
        }
    }
    when {
        asked.extension == file.extension -> Unit
        asked.extension.lowercase(Locale.ROOT) == file.extension.lowercase(Locale.ROOT) -> result += NameDifference.CASE
        else -> result += NameDifference.EXTENSION
    }
    return result
}

/** Lower case (Locale.ROOT), letters and digits only. */
private fun looseKey(text: String): String = text.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

/** [text] without its trailing bracketed groups: "Title (Live) [2009]" is "Title". */
private fun withoutBrackets(text: String): String = text.replace(TRAILING_BRACKETS, "")

/** A leading track number with what separates it from the title: "1-01 ", "01 - ", "01. ", "04_", "7) ". */
private val TRACK_NUMBER = Regex("""^\d{1,3}(?:-\d{1,3})?(?:\s*[-._)]\s*|\s+)""")
private val TRAILING_BRACKETS = Regex("""(?:\s*[(\[][^()\[\]]*[)\]])+\s*$""")
private const val SEPARATOR = " - "
