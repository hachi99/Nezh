package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.playlist.PlaylistImportEntry
import com.hachicorp.nezh.playback.StringLookup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an import will create (its entries) and what its report says, from a read file and the library. */
class ImportPreviewTest {

    private val music = FolderKey("p", "Music")
    private val more = FolderKey("p", "More")
    private fun track(folder: FolderKey, innerPath: String) =
        Track(id = "${folder.treeDocumentId}/$innerPath", documentUri = "content://p/$innerPath", title = "Tag ${innerPath.substringAfterLast('/')}",
            relativePath = "${folder.treeDocumentId}/$innerPath", folder = folder, innerPath = innerPath)

    private val creep = track(music, "Rock/02 Creep.mp3")
    private val dupFirst = track(music, "x.mp3")
    private val dupSecond = track(more, "Live/x.mp3")
    private val index = LibraryFileIndex.of(listOf(music to "Music", more to "More"), listOf(creep, dupSecond, dupFirst))

    private fun entry(file: SourceFile, location: String? = null, title: String? = null, artist: String? = null, album: String? = null) =
        ImportedEntry(location, file, title, artist, album)

    private fun named(name: String) = SourceFile.Named(name)

    private fun preview(vararg entries: ImportedEntry) =
        importPreviewOf("Mix.m3u", ImportedPlaylist("Mix", entries.toList()), index)

    @Test
    fun resolvedEntriesAreTheirLibraryTracksWithTheirSourceFileName() {
        val p = preview(entry(named("02 Creep.mp3"), "/music/02 Creep.mp3", title = "Creep (source)"))
        assertEquals(listOf(PlaylistImportEntry(creep, "02 Creep.mp3")), p.entries)
        assertEquals(1, p.available)
        assertEquals(emptyList<ReportItem>(), p.unavailable + p.duplicates)
        assertFalse(p.needsReport)
    }

    @Test
    fun songsNotFoundAreOnlyReportedNeverEntries() {
        val p = preview(
            entry(named("Lost.flac"), "/m/Lost.flac", title = "Lost song", artist = "Nobody", album = "Gone"),
            entry(named("Nameless.mp3"), "/m/Nameless.mp3"),
            entry(SourceFile.Unnamed(UnavailableReason.REMOTE_REFERENCE), "http://radio/live"),
            entry(SourceFile.Unnamed(UnavailableReason.EMPTY_LOCATION), title = "   "),
        )
        assertEquals("nothing found: an empty playlist", emptyList<PlaylistImportEntry>(), p.entries)
        assertEquals("the preview still counts them", listOf(4, 0, 4), listOf(p.total, p.available, p.unavailable.size))
        assertEquals(
            listOf(
                ReportItem.Unavailable(1, "Lost song", "/m/Lost.flac", "Lost.flac", UnavailableReason.NOT_IN_LIBRARY, artist = "Nobody", album = "Gone"),
                ReportItem.Unavailable(2, null, "/m/Nameless.mp3", "Nameless.mp3", UnavailableReason.NOT_IN_LIBRARY),
                ReportItem.Unavailable(3, null, "http://radio/live", null, UnavailableReason.REMOTE_REFERENCE),
                ReportItem.Unavailable(4, null, null, null, UnavailableReason.EMPTY_LOCATION),
            ),
            p.unavailable,
        )
        assertEquals(
            "in UnavailableReason's order",
            listOf(UnavailableReason.REMOTE_REFERENCE to 1, UnavailableReason.EMPTY_LOCATION to 1, UnavailableReason.NOT_IN_LIBRARY to 2),
            p.reasons,
        )
        assertTrue(p.needsReport)
    }

    @Test
    fun theSongsFoundKeepTheFilesOrderAndRepeatsWithoutTheMissingOnes() {
        val p = preview(
            entry(named("02 Creep.mp3")),
            entry(named("Lost.flac")),
            entry(named("x.mp3")),
            entry(SourceFile.Unnamed(UnavailableReason.REMOTE_REFERENCE), "http://radio/live"),
            entry(named("02 Creep.mp3")),
        )
        assertEquals(
            listOf(PlaylistImportEntry(creep, "02 Creep.mp3"), PlaylistImportEntry(dupFirst, "x.mp3"), PlaylistImportEntry(creep, "02 Creep.mp3")),
            p.entries,
        )
        assertEquals("their numbers in the file", listOf(2, 4), p.unavailable.map { it.number })
        assertEquals(listOf(5, 3, 2), listOf(p.total, p.available, p.unavailable.size))
    }

    @Test
    fun aNameInSeveralPlacesUsesTheFirstAndIsReportedPerEntry() {
        val p = preview(entry(named("x.mp3")), entry(named("02 Creep.mp3")), entry(named("x.mp3")))
        assertEquals(listOf(PlaylistImportEntry(dupFirst, "x.mp3"), PlaylistImportEntry(creep, "02 Creep.mp3"), PlaylistImportEntry(dupFirst, "x.mp3")), p.entries)
        assertEquals(listOf(1, 3), p.duplicates.map { it.number })
        assertEquals(listOf("Music/x.mp3" to listOf("More/Live/x.mp3")), p.duplicates.take(1).map { it.used.track.id to it.others.map { o -> o.track.id } })
        assertEquals(3, p.available)
        assertTrue(p.needsReport)
    }

    @Test
    fun anEmptyPlaylistNeedsNoReport() {
        val p = preview()
        assertEquals(0, p.total)
        assertFalse(p.needsReport)
    }

    // --- The report ---------------------------------------------------------------------------------

    private fun nameOf(id: Int) = R.string::class.java.fields.first { it.getInt(null) == id }.name

    /** Every text as "<resource name>(<arguments>)", so the report's structure can be checked in any language. */
    private val strings = StringLookup { id, args ->
        val name = nameOf(id)
        if (args.isEmpty()) name else "$name(${args.joinToString("|")})"
    }

    /**
     * English as "<name>", Spanish as "es:<name>"; "Playlist" is the same word in both languages, so
     * import_report_playlist is the same text in both, as in the app.
     */
    private val languages = ReportLanguages(
        english = StringLookup { id, _ -> nameOf(id) },
        spanish = StringLookup { id, _ -> nameOf(id).let { if (it == "import_report_playlist") it else "es:$it" } },
    )

    /** A label as the report writes it: English, then Spanish. */
    private fun both(name: String) = "$name / es:$name"

    @Test
    fun theReportIsInEnglishThenSpanishAndListsEachProblemEntry() {
        val p = preview(
            entry(named("x.mp3"), "C:\\Music\\x.mp3"),
            entry(named("Lost.flac"), "/m/Lost.flac", title = "Lost song"),
            entry(SourceFile.Unnamed(UnavailableReason.TRACK_ID_UNKNOWN)),
        )
        assertEquals(
            listOf(
                both("import_report_title"),
                "import_report_playlist: Road trip",
                "${both("import_report_source")}: Mix.m3u",
                "${both("import_report_count_total")}: 3",
                "${both("import_report_count_available")}: 1",
                "${both("import_report_count_unavailable")}: 2",
                "${both("import_report_count_duplicates")}: 1",
                "",
                both("import_report_unavailable_header"),
                "",
                "#2 Lost song",
                "    ${both("import_report_location")}: /m/Lost.flac",
                "    ${both("import_report_file_name")}: Lost.flac",
                "    ${both("import_report_reason")}: ${both("import_reason_not_in_library")}",
                "",
                "#3 ${both("import_untitled_entry")}",
                "    ${both("import_report_reason")}: ${both("import_reason_track_id_unknown")}",
                "",
                both("import_report_duplicates_header"),
                "",
                "#1 x.mp3",
                "    ${both("import_report_location")}: C:\\Music\\x.mp3",
                "    ${both("import_report_used")}: [1] Music/x.mp3",
                "    ${both("import_report_not_used")}: [2] More/Live/x.mp3",
                "",
            ),
            importReport("Road trip", p, languages).split("\n"),
        )
    }

    /** Similar names are listed under the entry as suggestions; they are not entries and change no count. */
    @Test
    fun similarNamesAreOnlySuggestionsInTheReport() {
        val kygo = track(more, "U2/17 - U2 - You’re The Best Thing About Me (U2 Vs. Kygo).mp3")
        val stay = track(music, "Stay.mp3")
        val library = LibraryFileIndex.of(listOf(music to "Music", more to "More"), listOf(creep, kygo, stay))
        val p = importPreviewOf(
            "U2.m3u8",
            ImportedPlaylist("U2", listOf(
                ImportedEntry(null, named("02 Creep.mp3"), null, null, null),
                ImportedEntry(null, named("03 You_re The Best Thing About Me.mp3"), null, null, null),
                ImportedEntry(null, named("1-01 Stay.mp3"), null, null, null),
            )),
            library,
        )
        assertEquals("only the exact name is imported", listOf(PlaylistImportEntry(creep, "02 Creep.mp3")), p.entries)
        assertEquals("suggestions change no count", listOf(3, 1, 2), listOf(p.total, p.available, p.unavailable.size))
        val lines = importReport("U2", p, languages).split("\n")
        val kygoAt = lines.indexOf("#2 03 You_re The Best Thing About Me.mp3")
        assertEquals(
            listOf(
                "#2 03 You_re The Best Thing About Me.mp3",
                "    ${both("import_report_file_name")}: 03 You_re The Best Thing About Me.mp3",
                "    ${both("import_report_reason")}: ${both("import_reason_not_in_library")}",
                "    ${both("import_report_suggestions")}",
                "        - ${both("import_report_suggestion_file")}: 17 - U2 - You’re The Best Thing About Me (U2 Vs. Kygo).mp3",
                "          ${both("import_report_suggestion_place")}: [2] More/U2/17 - U2 - You’re The Best Thing About Me (U2 Vs. Kygo).mp3",
                "          ${both("import_report_suggestion_differences")}: " + listOf(
                    "import_difference_track_number", "import_difference_text_before_title", "import_difference_extra_text", "import_difference_spacing_punctuation",
                ).joinToString("; ") { both(it) },
            ),
            lines.subList(kygoAt, kygoAt + 7),
        )
        assertTrue("never presented as found: no Used line", lines.none { it.contains("import_report_used") })
    }

    /** CR, LF and tab in any outside value are written as the literal text `\r`, `\n`, `\t`: no extra line or column. */
    @Test
    fun controlCharactersInOutsideValuesCannotAddLinesOrColumns() {
        val odd = FolderKey("p", "Odd")
        val first = track(odd, "A\tB/y.mp3")
        val second = track(more, "C\rD/y.mp3")
        val similar = track(more, "E/01 - a\nb.mp3")
        val oddIndex = LibraryFileIndex.of(listOf(odd to "Odd\nRoot", more to "More"), listOf(first, second, similar))
        val p = importPreviewOf(
            "Mix\r\n.m3u",
            ImportedPlaylist("Mix", listOf(
                ImportedEntry("/m/a\nb.mp3", named("a\nb.mp3"), "Line\r\nbreak\tsong", null, null),
                ImportedEntry("\t/m/y.mp3\r", named("y.mp3"), null, null, null),
            )),
            oddIndex,
        )
        val report = importReport("Road\ntrip", p, languages)
        assertFalse('\r' in report)
        assertFalse('\t' in report)
        assertEquals(
            listOf(
                both("import_report_title"),
                "import_report_playlist: Road\\ntrip",
                "${both("import_report_source")}: Mix\\r\\n.m3u",
                "${both("import_report_count_total")}: 2",
                "${both("import_report_count_available")}: 1",
                "${both("import_report_count_unavailable")}: 1",
                "${both("import_report_count_duplicates")}: 1",
                "",
                both("import_report_unavailable_header"),
                "",
                "#1 Line\\r\\nbreak\\tsong",
                "    ${both("import_report_location")}: /m/a\\nb.mp3",
                "    ${both("import_report_file_name")}: a\\nb.mp3",
                "    ${both("import_report_reason")}: ${both("import_reason_not_in_library")}",
                "    ${both("import_report_suggestions")}",
                "        - ${both("import_report_suggestion_file")}: 01 - a\\nb.mp3",
                "          ${both("import_report_suggestion_place")}: [2] More/E/01 - a\\nb.mp3",
                "          ${both("import_report_suggestion_differences")}: ${both("import_difference_track_number")}",
                "",
                both("import_report_duplicates_header"),
                "",
                "#2 y.mp3",
                "    ${both("import_report_location")}: \\t/m/y.mp3\\r",
                "    ${both("import_report_used")}: [1] Odd\\nRoot/A\\tB/y.mp3",
                "    ${both("import_report_not_used")}: [2] More/C\\rD/y.mp3",
                "",
            ),
            report.split("\n"),
        )
    }

    /** Each reason of matching by tags says what it needs: the conflicting values, the candidates, what is missing. */
    @Test
    fun theReportExplainsEveryTagOutcome() {
        val conflicting = track(music, "A/Same Fool.mp3").copy(tagTitle = "Same Fool", artist = "Someone\tElse", album = "A Long Way Home")
        val first = track(music, "B/x1.mp3").copy(tagTitle = "Song", artist = "Art", album = "Alb")
        val second = track(more, "C/x2.mp3").copy(tagTitle = "song", artist = "Art", album = "Alb")
        val library = LibraryFileIndex.of(listOf(music to "Music", more to "More"), listOf(conflicting, first, second))
        val p = importPreviewOf(
            "Mix.txt",
            ImportedPlaylist("Mix", listOf(
                ImportedEntry(null, named("Same Fool.mp3"), "Same Fool", "Dwight Yoakam", null),
                ImportedEntry(null, named("1-01 Song.mp3"), "Song", "Art", "Alb"),
                ImportedEntry(null, named("Other.mp3"), "Other", null, "X"),
                ImportedEntry(null, named("None.mp3"), "None", "Nobody", "Nowhere"),
            ), hasTags = true),
            library,
        )
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        val lines = importReport("Mix", p, languages).split("\n")
        val from = lines.indexOf(both("import_report_unavailable_header")) + 2
        assertEquals(
            listOf(
                "#1 Same Fool",
                "    ${both("import_report_file_name")}: Same Fool.mp3",
                "    ${both("import_report_artist")}: Dwight Yoakam",
                "    ${both("import_report_reason")}: ${both("import_reason_tag_conflict")}",
                "    ${both("import_report_conflict_file")}: [1] Music/A/Same Fool.mp3",
                "    ${both("import_report_conflicts")}",
                "        ${both("import_field_artist")}: Dwight Yoakam ≠ Someone\\tElse",
                "",
                "#2 Song",
                "    ${both("import_report_file_name")}: 1-01 Song.mp3",
                "    ${both("import_report_artist")}: Art",
                "    ${both("import_report_album")}: Alb",
                "    ${both("import_report_reason")}: ${both("import_reason_ambiguous_tags")}",
                "    ${both("import_report_same_tags")}: [1] Music/B/x1.mp3",
                "    ${both("import_report_same_tags")}: [2] More/C/x2.mp3",
                "",
                "#3 Other",
                "    ${both("import_report_file_name")}: Other.mp3",
                "    ${both("import_report_album")}: X",
                "    ${both("import_report_reason")}: ${both("import_reason_missing_tags")}",
                "    ${both("import_report_missing_tags")}: ${both("import_field_artist")}",
                "",
                "#4 None",
                "    ${both("import_report_file_name")}: None.mp3",
                "    ${both("import_report_artist")}: Nobody",
                "    ${both("import_report_album")}: Nowhere",
                "    ${both("import_report_reason")}: ${both("import_reason_no_tag_match")}",
                "",
            ),
            lines.subList(from, lines.size),
        )
    }

    /** M3U: a song found by title and artist is listed as such; an ambiguous one names title and artist only (no album). */
    @Test
    fun theReportTellsWhatAnM3uFoundByTitleAndArtistOnly() {
        val found = track(music, "A/Montez De Durango - Lágrimas De Cristal.mp3").copy(tagTitle = "Lágrimas De Cristal", artist = "Montez De Durango")
        val swing = track(music, "swing/Folsom.mp3").copy(tagTitle = "Folsom Prison Blues", artist = "Johnny Cash")
        val md = track(more, "md/Folsom.mp3").copy(tagTitle = "Folsom Prison Blues", artist = "Johnny Cash")
        val library = LibraryFileIndex.of(listOf(music to "Music", more to "More"), listOf(found, swing, md))
        val p = importPreviewOf(
            "Mix.m3u8",
            ImportedPlaylist("Mix", listOf(
                ImportedEntry("/x/1-01 Lágrimas De Cristal.mp3", named("1-01 Lágrimas De Cristal.mp3"), "Lágrimas De Cristal - Montez De Durango"),
                ImportedEntry(null, named("1-02 Folsom Prison Blues.mp3"), "Folsom Prison Blues - Johnny Cash"),
            )),
            library,
        )
        val lines = importReport("Mix", p, languages).split("\n")
        val ambiguous = lines.indexOf("#2 Folsom Prison Blues - Johnny Cash")
        assertEquals(
            listOf(
                "#2 Folsom Prison Blues - Johnny Cash",
                "    ${both("import_report_file_name")}: 1-02 Folsom Prison Blues.mp3",
                "    ${both("import_report_reason")}: ${both("import_reason_ambiguous_title_artist")}",
                "    ${both("import_report_same_title_artist")}: [1] Music/swing/Folsom.mp3",
                "    ${both("import_report_same_title_artist")}: [2] More/md/Folsom.mp3",
            ),
            lines.subList(ambiguous, ambiguous + 5),
        )
        val section = lines.indexOf(both("import_report_title_artist_header"))
        assertEquals(
            listOf(
                both("import_report_title_artist_header"),
                "",
                "#1 Lágrimas De Cristal - Montez De Durango",
                "    ${both("import_report_location")}: /x/1-01 Lágrimas De Cristal.mp3",
                "    ${both("import_report_file_name")}: 1-01 Lágrimas De Cristal.mp3",
                "    ${both("import_report_used")}: [1] Music/A/Montez De Durango - Lágrimas De Cristal.mp3",
                "",
            ),
            lines.subList(section, lines.size),
        )
    }

    /**
     * M3U possible matches through a composite credit: a selected one is listed as imported after
     * confirmation, an unselected one as not confirmed with every candidate; full credits, escaped.
     */
    @Test
    fun theReportTellsWhichPossibleMatchesWereConfirmed() {
        val pero = track(music, "D/Pero.mp3").copy(tagTitle = "Pero Te Vas A Arrepentir", artist = "K-Paz De La Sierra / José Manuel Zamacona")
        val amores = track(more, "D/Amores.mp3").copy(tagTitle = "Son De Amores", artist = "Los Primos MX / Ponzoña\tMusical")
        val library = LibraryFileIndex.of(listOf(music to "Music", more to "More"), listOf(pero, amores))
        val p = importPreviewOf(
            "Mix.m3u",
            ImportedPlaylist("Mix", listOf(
                ImportedEntry("/x/1-01 Pero.mp3", named("1-01 Pero.mp3"), "Pero Te Vas A Arrepentir - K-Paz De La Sierra"),
                ImportedEntry(null, named("1-02 Amores.mp3"), "Son De Amores - Los Primos MX"),
            )),
            library,
        )
        assertTrue("suggestions always make a report", p.needsReport)
        val lines = importReport("Mix", p, languages, chosen = mapOf(1 to pero.id)).split("\n")
        assertEquals(
            listOf("${both("import_report_count_total")}: 2", "${both("import_report_count_available")}: 1", "${both("import_report_count_unavailable")}: 1"),
            lines.subList(3, 6),
        )
        val notConfirmed = lines.indexOf("#2 Son De Amores - Los Primos MX")
        assertEquals(
            listOf(
                "#2 Son De Amores - Los Primos MX",
                "    ${both("import_report_file_name")}: 1-02 Amores.mp3",
                "    ${both("import_report_reason")}: ${both("import_reason_suggestion_not_confirmed")}",
                "        - ${both("import_report_composite_credit")}: Los Primos MX / Ponzoña\\tMusical",
                "          ${both("import_report_suggestion_place")}: [2] More/D/Amores.mp3",
            ),
            lines.subList(notConfirmed, notConfirmed + 5),
        )
        val confirmed = lines.indexOf(both("import_report_confirmed_header"))
        assertEquals(
            listOf(
                both("import_report_confirmed_header"),
                "",
                "#1 Pero Te Vas A Arrepentir - K-Paz De La Sierra",
                "    ${both("import_report_location")}: /x/1-01 Pero.mp3",
                "    ${both("import_report_file_name")}: 1-01 Pero.mp3",
                "    ${both("import_report_composite_credit")}: K-Paz De La Sierra / José Manuel Zamacona",
                "    ${both("import_report_used")}: [1] Music/D/Pero.mp3",
                "",
            ),
            lines.subList(confirmed, lines.size),
        )
        val none = importReport("Mix", p, languages).split("\n")
        assertTrue("nothing chosen: no confirmed section", none.none { it == both("import_report_confirmed_header") })
        assertTrue(none.count { it.endsWith(both("import_reason_suggestion_not_confirmed")) } == 2)
    }

    @Test
    fun theReportsFileNameIsSafeForAnyFolder() {
        assertEquals("import_report_file_name_suggestion(AC_DC_ live_ 1_2)", reportFileName("AC/DC: live? 1\\2", strings))
    }
}
