package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.playlist.PlaylistImportEntry
import com.hachicorp.nezh.playback.StringLookup

// What an import will create, and what its report says. Pure: built from a read file and the library.

/** An entry the report tells about; [number] is its place in the playlist, from 1. */
sealed interface ReportItem {
    val number: Int

    /**
     * Not imported: what the source said ([title], [artist], [album], [location], [fileName]) and why
     * ([reason], with its [tags] detail), with library files whose names only look like it
     * ([suggestions]: for the user to check, never imported).
     */
    data class Unavailable(
        override val number: Int,
        val title: String?,
        val location: String?,
        val fileName: String?,
        val reason: UnavailableReason,
        val suggestions: List<Suggestion> = emptyList(),
        val artist: String? = null,
        val album: String? = null,
        val tags: TagDetail? = null,
    ) : ReportItem

    /** Its file name is in several places: [used] is in the playlist, [others] are not. */
    data class Duplicate(
        override val number: Int,
        val location: String?,
        val fileName: String,
        val used: LibraryMatch,
        val others: List<LibraryMatch>,
    ) : ReportItem

    /**
     * M3U/M3U8: imported because exactly one library song has its #EXTINF title and artist ([match]),
     * its file name being absent. No album could confirm it is the same recording.
     */
    data class FoundByTitleAndArtist(
        override val number: Int,
        val text: String,
        val location: String?,
        val fileName: String,
        val match: LibraryMatch,
    ) : ReportItem

    /**
     * M3U/M3U8: strict title + artist matching found nothing, but these library songs have the entry's
     * title and a composite artist credit ("/" or ";") whose first component is the entry's artist
     * ([title], [artist] from its #EXTINF [text]). Never imported unless the user selects one.
     */
    data class CompositeSuggestion(
        override val number: Int,
        val text: String,
        val title: String,
        val artist: String,
        val location: String?,
        val fileName: String,
        val candidates: List<LibraryMatch>,
    ) : ReportItem
}

/** Why matching by tags did not import an entry, beyond its [UnavailableReason]. */
sealed interface TagDetail {
    /** [UnavailableReason.MISSING_TAGS]: the source lacks these. */
    data class Missing(val fields: List<TagField>) : TagDetail
    /** [UnavailableReason.AMBIGUOUS_TAGS]: every library song with the same tags (none is chosen). */
    data class Ambiguous(val candidates: List<LibraryMatch>) : TagDetail
    /** [UnavailableReason.TAG_CONFLICT]: the file with that name, and the tags that contradict the source's. */
    data class Conflict(val match: LibraryMatch, val conflicts: List<TagConflict>) : TagDetail
}

/** A read file resolved against the library: the playlist it would create, and its problems. */
data class ImportPreview(
    /** The picked file's name. */
    val sourceName: String,
    val proposedName: String,
    /** What would be stored without any choice of the user: the songs found automatically, in the file's order. */
    val entries: List<PlaylistImportEntry>,
    /** The source entry number (from 1) of each of [entries]. */
    val entryNumbers: List<Int>,
    /** The source's entries that are not found: only reported, never stored. */
    val unavailable: List<ReportItem.Unavailable>,
    val duplicates: List<ReportItem.Duplicate>,
    /** Entries among [entries] found by title and artist only (M3U/M3U8): reported so they can be checked. */
    val byTitleAndArtist: List<ReportItem.FoundByTitleAndArtist> = emptyList(),
    /** Possible matches the user decides on, one by one ([finalEntries]); none is imported by default. */
    val suggestions: List<ReportItem.CompositeSuggestion> = emptyList(),
) {
    init {
        require(entryNumbers.size == entries.size) { "one source number per entry" }
    }

    /** The source's entries: each one is found automatically ([entries]), [unavailable], or a suggestion. */
    val total: Int get() = entries.size + unavailable.size + suggestions.size
    /** Found automatically (suggestions never count). */
    val available: Int get() = entries.size

    /** A report is only made when there is something to tell. */
    val needsReport: Boolean get() =
        unavailable.isNotEmpty() || duplicates.isNotEmpty() || byTitleAndArtist.isNotEmpty() || suggestions.isNotEmpty()

    /** How many entries are unavailable for each reason, in [UnavailableReason]'s order. */
    val reasons: List<Pair<UnavailableReason, Int>>
        get() = unavailable.groupingBy { it.reason }.eachCount().toList().sortedBy { it.first.ordinal }
}

/**
 * What importing [playlist] (read from the file [sourceName]) would create with the library [library]:
 * an entry per source entry that resolves to one library song, in the file's order, repeats included.
 * Anything else is not an entry: it is only reported. For an entry that names a file:
 * 1. Its exact file name ([LibraryFileIndex.resolve]; the first of several places: reported).
 * 2. If found and the playlist has tags ([ImportedPlaylist.hasTags]): a title, artist or album on both
 *    sides that differs ([tagKey]) blocks the entry (TAG_CONFLICT); nothing else is tried for it.
 * 3. If not found and the playlist has tags: the library songs with the same three tags
 *    ([TrackTagIndex], built once here): exactly one is imported; none or several, nothing is.
 * A playlist without tags (M3U/M3U8): its exact file name first, never checked against #EXTINF; if not
 * found, the title and artist of an iTunes #EXTINF ("Title - Artist", [itunesTitleAndArtist]) against
 * the songs' title tag and artist ([TitleArtistIndex], built once here): exactly one is imported (and
 * reported as such); several, nothing is; none, the songs with that title whose composite artist credit
 * ("/" or ";") has the entry's artist as first component ([CompositeCreditIndex]) are offered as a
 * [ReportItem.CompositeSuggestion], never imported automatically. An entry that names no file is never
 * looked up.
 */
fun importPreviewOf(sourceName: String, playlist: ImportedPlaylist, library: LibraryFileIndex): ImportPreview {
    val entries = ArrayList<PlaylistImportEntry>(playlist.entries.size)
    val entryNumbers = ArrayList<Int>(playlist.entries.size)
    val unavailable = ArrayList<ReportItem.Unavailable>()
    val duplicates = ArrayList<ReportItem.Duplicate>()
    val byTags by lazy(LazyThreadSafetyMode.NONE) { TrackTagIndex.of(library.all) }
    val byTitleArtist by lazy(LazyThreadSafetyMode.NONE) { TitleArtistIndex.of(library.all) }
    val foundByTitleArtist = ArrayList<ReportItem.FoundByTitleAndArtist>()
    val byCompositeCredit by lazy(LazyThreadSafetyMode.NONE) { CompositeCreditIndex.of(library.all) }
    val suggestions = ArrayList<ReportItem.CompositeSuggestion>()

    fun imported(number: Int, track: Track, fileName: String) {
        entries += PlaylistImportEntry(track, fileName)
        entryNumbers += number
    }

    fun missing(number: Int, entry: ImportedEntry, fileName: String?, reason: UnavailableReason, tags: TagDetail? = null) {
        // Only a name the library does not have gets suggestions; they never become entries.
        val suggestions = if (fileName != null && reason != UnavailableReason.TAG_CONFLICT) library.similarTo(fileName) else emptyList()
        unavailable += ReportItem.Unavailable(
            number, entry.title?.takeIf { it.isNotBlank() }, entry.location, fileName, reason, suggestions,
            artist = entry.artist?.takeIf { it.isNotBlank() }, album = entry.album?.takeIf { it.isNotBlank() }, tags = tags,
        )
    }

    fun notFoundInM3u(number: Int, entry: ImportedEntry, fileName: String) {
        val (title, artist) = itunesTitleAndArtist(entry.title) ?: return missing(number, entry, fileName, UnavailableReason.NOT_IN_LIBRARY)
        val candidates = byTitleArtist.find(title, artist)
        when (candidates.size) {
            0 -> {
                val composite = byCompositeCredit.find(title, artist)
                if (composite.isEmpty()) return missing(number, entry, fileName, UnavailableReason.NO_TITLE_ARTIST_MATCH)
                suggestions += ReportItem.CompositeSuggestion(number, entry.title!!, title, artist, entry.location, fileName, composite)
            }
            1 -> {
                imported(number, candidates.single().track, fileName)
                foundByTitleArtist += ReportItem.FoundByTitleAndArtist(number, entry.title!!, entry.location, fileName, candidates.single())
            }
            else -> missing(number, entry, fileName, UnavailableReason.AMBIGUOUS_TITLE_ARTIST, TagDetail.Ambiguous(candidates))
        }
    }

    fun notFoundByName(number: Int, entry: ImportedEntry, fileName: String) {
        if (!playlist.hasTags) return notFoundInM3u(number, entry, fileName)
        val lacking = missingTags(entry)
        if (lacking.isNotEmpty()) return missing(number, entry, fileName, UnavailableReason.MISSING_TAGS, TagDetail.Missing(lacking))
        val candidates = byTags.find(entry)
        when (candidates.size) {
            0 -> missing(number, entry, fileName, UnavailableReason.NO_TAG_MATCH)
            1 -> imported(number, candidates.single().track, fileName)
            else -> missing(number, entry, fileName, UnavailableReason.AMBIGUOUS_TAGS, TagDetail.Ambiguous(candidates))
        }
    }

    playlist.entries.forEachIndexed { index, entry ->
        val number = index + 1
        when (val file = entry.file) {
            is SourceFile.Unnamed -> missing(number, entry, null, file.reason)
            is SourceFile.Named -> when (val found = library.resolve(file.fileName)) {
                Resolution.NotFound -> notFoundByName(number, entry, file.fileName)
                is Resolution.Found -> {
                    val conflicts = if (playlist.hasTags) tagConflicts(entry, found.match.track) else emptyList()
                    if (conflicts.isNotEmpty()) {
                        missing(number, entry, file.fileName, UnavailableReason.TAG_CONFLICT, TagDetail.Conflict(found.match, conflicts))
                    } else {
                        imported(number, found.match.track, file.fileName)
                        if (found.others.isNotEmpty()) duplicates += ReportItem.Duplicate(number, entry.location, file.fileName, found.match, found.others)
                    }
                }
            }
        }
    }
    return ImportPreview(sourceName, playlist.name, entries, entryNumbers, unavailable, duplicates, foundByTitleArtist, suggestions)
}

/**
 * What the import stores: the songs found automatically and the suggestions the user selected
 * ([chosen]: source entry number to the selected song's track id, which must be one of that entry's
 * candidates), in the file's order. Anything else is left out.
 */
fun finalEntries(preview: ImportPreview, chosen: Map<Int, String>): List<PlaylistImportEntry> {
    val numbered = preview.entryNumbers.zip(preview.entries).toMutableList()
    for (suggestion in preview.suggestions) {
        val id = chosen[suggestion.number] ?: continue
        val match = suggestion.candidates.firstOrNull { it.track.id == id } ?: continue
        numbered += suggestion.number to PlaylistImportEntry(match.track, suggestion.fileName)
    }
    return numbered.sortedBy { it.first }.map { it.second }
}

/** Where a library song is, as the report and the preview show it: "[N] root/path", N being the folder's place in the list. */
fun placeOf(match: LibraryMatch): String = "[${match.rootOrdinal}] ${match.rootName}/${match.innerPath}"

/** The report's two languages, English first: each label is written "English / Español" (once when equal). */
class ReportLanguages(val english: StringLookup, val spanish: StringLookup)

/**
 * The report of an import into the playlist [playlistName], in English and Spanish ([languages]): its
 * counts, then each unavailable entry (what the source said and why, and the library files whose names
 * only look like it: suggestions, never imported), then each entry whose file name is in several places
 * (the file used and the others), then the entries found by title and artist only, then the possible
 * matches the user selected ([chosen], as for [finalEntries]); those not selected are unavailable. A
 * place is "[N] root/path", N being the folder's place in the list.
 */
fun importReport(
    playlistName: String,
    preview: ImportPreview,
    languages: ReportLanguages,
    chosen: Map<Int, String> = emptyMap(),
): String = buildString {
    fun both(id: Int): String {
        val english = languages.english.get(id)
        val spanish = languages.spanish.get(id)
        return if (english == spanish) english else "$english / $spanish"
    }
    fun line(text: String = "") = append(text).append('\n')
    fun field(indent: String, label: Int, value: Any) = line("$indent${both(label)}: $value")
    fun place(match: LibraryMatch) = oneLine(placeOf(match))
    val confirmed = preview.suggestions.mapNotNull { s ->
        chosen[s.number]?.let { id -> s.candidates.firstOrNull { it.track.id == id } }?.let { s to it }
    }
    val notConfirmed = preview.suggestions - confirmed.map { it.first }.toSet()

    line(both(R.string.import_report_title))
    field("", R.string.import_report_playlist, oneLine(playlistName))
    field("", R.string.import_report_source, oneLine(preview.sourceName))
    field("", R.string.import_report_count_total, preview.total)
    field("", R.string.import_report_count_available, preview.available + confirmed.size)
    field("", R.string.import_report_count_unavailable, preview.unavailable.size + notConfirmed.size)
    field("", R.string.import_report_count_duplicates, preview.duplicates.size)
    if (preview.unavailable.isNotEmpty() || notConfirmed.isNotEmpty()) {
        line()
        line(both(R.string.import_report_unavailable_header))
        for (row in (preview.unavailable + notConfirmed).sortedBy { it.number }) {
            line()
            if (row is ReportItem.CompositeSuggestion) {
                line("#${row.number} ${oneLine(row.text)}")
                row.location?.let { field(DETAIL, R.string.import_report_location, oneLine(it)) }
                field(DETAIL, R.string.import_report_file_name, oneLine(row.fileName))
                field(DETAIL, R.string.import_report_reason, both(reasonText(UnavailableReason.SUGGESTION_NOT_CONFIRMED)))
                for (candidate in row.candidates) {
                    field("$SUGGESTION- ", R.string.import_report_composite_credit, oneLine(candidate.track.artist.orEmpty()))
                    field("$SUGGESTION  ", R.string.import_report_suggestion_place, place(candidate))
                }
                continue
            }
            val item = row as ReportItem.Unavailable
            line("#${item.number} ${oneLine(item.title ?: item.fileName ?: both(R.string.import_untitled_entry))}")
            item.location?.let { field(DETAIL, R.string.import_report_location, oneLine(it)) }
            item.fileName?.let { field(DETAIL, R.string.import_report_file_name, oneLine(it)) }
            item.artist?.let { field(DETAIL, R.string.import_report_artist, oneLine(it)) }
            item.album?.let { field(DETAIL, R.string.import_report_album, oneLine(it)) }
            field(DETAIL, R.string.import_report_reason, both(reasonText(item.reason)))
            when (val tags = item.tags) {
                null -> Unit
                is TagDetail.Missing -> field(DETAIL, R.string.import_report_missing_tags, tags.fields.joinToString(", ") { both(fieldText(it)) })
                is TagDetail.Ambiguous -> {
                    val label = if (item.reason == UnavailableReason.AMBIGUOUS_TITLE_ARTIST) R.string.import_report_same_title_artist else R.string.import_report_same_tags
                    tags.candidates.forEach { field(DETAIL, label, place(it)) }
                }
                is TagDetail.Conflict -> {
                    field(DETAIL, R.string.import_report_conflict_file, place(tags.match))
                    line("$DETAIL${both(R.string.import_report_conflicts)}")
                    tags.conflicts.forEach { line("$SUGGESTION${both(fieldText(it.field))}: ${oneLine(it.source)} ≠ ${oneLine(it.library)}") }
                }
            }
            if (item.suggestions.isNotEmpty()) {
                line("$DETAIL${both(R.string.import_report_suggestions)}")
                for (suggestion in item.suggestions) {
                    field("$SUGGESTION- ", R.string.import_report_suggestion_file, oneLine(suggestion.match.innerPath.substringAfterLast('/')))
                    field("$SUGGESTION  ", R.string.import_report_suggestion_place, place(suggestion.match))
                    field("$SUGGESTION  ", R.string.import_report_suggestion_differences, suggestion.differences.joinToString("; ") { both(differenceText(it)) })
                }
            }
        }
    }
    if (preview.duplicates.isNotEmpty()) {
        line()
        line(both(R.string.import_report_duplicates_header))
        for (item in preview.duplicates) {
            line()
            line("#${item.number} ${oneLine(item.fileName)}")
            item.location?.let { field(DETAIL, R.string.import_report_location, oneLine(it)) }
            field(DETAIL, R.string.import_report_used, place(item.used))
            item.others.forEach { field(DETAIL, R.string.import_report_not_used, place(it)) }
        }
    }
    if (preview.byTitleAndArtist.isNotEmpty()) {
        line()
        line(both(R.string.import_report_title_artist_header))
        for (item in preview.byTitleAndArtist) {
            line()
            line("#${item.number} ${oneLine(item.text)}")
            item.location?.let { field(DETAIL, R.string.import_report_location, oneLine(it)) }
            field(DETAIL, R.string.import_report_file_name, oneLine(item.fileName))
            field(DETAIL, R.string.import_report_used, place(item.match))
        }
    }
    if (confirmed.isNotEmpty()) {
        line()
        line(both(R.string.import_report_confirmed_header))
        for ((item, match) in confirmed) {
            line()
            line("#${item.number} ${oneLine(item.text)}")
            item.location?.let { field(DETAIL, R.string.import_report_location, oneLine(it)) }
            field(DETAIL, R.string.import_report_file_name, oneLine(item.fileName))
            field(DETAIL, R.string.import_report_composite_credit, oneLine(match.track.artist.orEmpty()))
            field(DETAIL, R.string.import_report_used, place(match))
        }
    }
}

private const val DETAIL = "    "
private const val SUGGESTION = "        "

/** How a suggested file's name differs, as a resource. */
fun differenceText(difference: NameDifference): Int = when (difference) {
    NameDifference.TRACK_NUMBER -> R.string.import_difference_track_number
    NameDifference.TEXT_BEFORE_TITLE -> R.string.import_difference_text_before_title
    NameDifference.EXTRA_TEXT -> R.string.import_difference_extra_text
    NameDifference.CASE -> R.string.import_difference_case
    NameDifference.SPACING_PUNCTUATION -> R.string.import_difference_spacing_punctuation
    NameDifference.EXTENSION -> R.string.import_difference_extension
}

/**
 * [text] (from the imported file or the library) fit for one line of the report: CR, LF and tab are
 * written as the literal text `\r`, `\n` and `\t`, so no value adds a line or a column.
 */
internal fun oneLine(text: String): String =
    text.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")

/** Why an entry is unavailable, as a resource. */
fun reasonText(reason: UnavailableReason): Int = when (reason) {
    UnavailableReason.REMOTE_REFERENCE -> R.string.import_reason_remote
    UnavailableReason.EMPTY_LOCATION -> R.string.import_reason_empty_location
    UnavailableReason.TRACK_ID_MISSING -> R.string.import_reason_track_id_missing
    UnavailableReason.TRACK_ID_UNKNOWN -> R.string.import_reason_track_id_unknown
    UnavailableReason.NO_LOCATION -> R.string.import_reason_no_location
    UnavailableReason.NO_FILE_NAME -> R.string.import_reason_no_file_name
    UnavailableReason.NOT_IN_LIBRARY -> R.string.import_reason_not_in_library
    UnavailableReason.MISSING_TAGS -> R.string.import_reason_missing_tags
    UnavailableReason.NO_TAG_MATCH -> R.string.import_reason_no_tag_match
    UnavailableReason.AMBIGUOUS_TAGS -> R.string.import_reason_ambiguous_tags
    UnavailableReason.NO_TITLE_ARTIST_MATCH -> R.string.import_reason_no_title_artist_match
    UnavailableReason.AMBIGUOUS_TITLE_ARTIST -> R.string.import_reason_ambiguous_title_artist
    UnavailableReason.SUGGESTION_NOT_CONFIRMED -> R.string.import_reason_suggestion_not_confirmed
    UnavailableReason.TAG_CONFLICT -> R.string.import_reason_tag_conflict
}

/** A compared tag's name, as a resource. */
fun fieldText(field: TagField): Int = when (field) {
    TagField.TITLE -> R.string.import_field_title
    TagField.ARTIST -> R.string.import_field_artist
    TagField.ALBUM -> R.string.import_field_album
}

/** The name proposed for the report of [playlistName], with the characters folders refuse replaced. */
fun reportFileName(playlistName: String, strings: StringLookup): String =
    strings.get(R.string.import_report_file_name_suggestion, playlistName.replace(UNSAFE_FILE_NAME_CHARACTERS, "_"))

private val UNSAFE_FILE_NAME_CHARACTERS = Regex("""[\\/:*?"<>|]""")
