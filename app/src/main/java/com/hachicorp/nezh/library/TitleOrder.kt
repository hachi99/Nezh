package com.hachicorp.nezh.library

import java.text.CollationKey
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** A run of consecutive tracks under one alphabetical separator. */
data class TrackSection(
    /** "A"–"Z", or [OTHER] for titles that do not start with a Latin letter. */
    val label: String,
    /** Index of the section's first track in the sorted list. */
    val start: Int,
    val size: Int,
) {
    companion object {
        const val OTHER = "#"
    }
}

/**
 * Library order: by title, A–Z, then [TrackSection.OTHER] (digits, symbols and other scripts).
 *
 * - Sections come first, so every section is one contiguous run and never repeats.
 * - Within a section, titles are compared with the device locale's collator at secondary strength:
 *   case is ignored and accents are a secondary difference ("e" < "é" < "f"), as in a dictionary.
 * - Leading punctuation and spaces are skipped for sorting and grouping ("¿Qué?" goes under Q).
 * - Ties (same title ignoring case) are broken by the exact title, then the relative path, then the
 *   track id, so the order is total and deterministic. Metadata is never modified.
 * The same rules order artists, albums and genres by name ([sortByName]).
 */
object TitleOrder {

    /** The separator a title belongs to. */
    fun sectionOf(title: String): String {
        val first = sortTitle(title).firstOrNull() ?: return TrackSection.OTHER
        // Base letter without diacritics: "É" → "E", "Ñ" → "N".
        val base = Normalizer.normalize(first.toString(), Normalizer.Form.NFD).first().uppercaseChar()
        return if (base in 'A'..'Z') base.toString() else TrackSection.OTHER
    }

    /** Sorts [tracks] (ids are unique) and returns them with their sections. */
    fun sort(tracks: List<Track>, locale: Locale = Locale.getDefault()): Pair<List<Track>, List<TrackSection>> =
        sortByName(tracks, locale, name = { it.title }, tieBreak = compareBy<Track>({ it.relativePath }, { it.id }))

    /**
     * Sorts [items] by [name] in library order (the rules above, for any name: an artist, an album,
     * a genre) and returns them with their sections. Ties (same name ignoring case) are broken by
     * the exact name, then [tieBreak]; items still tied keep their order.
     */
    fun <T> sortByName(
        items: List<T>,
        locale: Locale = Locale.getDefault(),
        name: (T) -> String,
        tieBreak: Comparator<T>? = null,
    ): Pair<List<T>, List<TrackSection>> {
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        var order = compareBy<SortKey<T>> { it.rank }.thenBy { it.key }.thenBy { it.name }
        // Kotlin's thenBy, not Comparator.thenComparing: that one needs API 24 (minSdk is 23).
        if (tieBreak != null) order = order.thenBy(tieBreak) { it.item }
        val keys = items.map { SortKey(it, name(it), collator) }.sortedWith(order)
        val sorted = keys.map { it.item }
        val sections = ArrayList<TrackSection>()
        var start = 0
        while (start < keys.size) {
            val label = keys[start].section
            var end = start + 1
            while (end < keys.size && keys[end].section == label) end++
            sections += TrackSection(label, start, end - start)
            start = end
        }
        return sorted to sections
    }

    private fun sortTitle(title: String): String = title.trimStart { !it.isLetterOrDigit() }

    private class SortKey<T>(val item: T, val name: String, collator: Collator) {
        val section = sectionOf(name)
        val rank = if (section == TrackSection.OTHER) 26 else section[0] - 'A'
        val key: CollationKey = collator.getCollationKey(sortTitle(name))
    }
}
