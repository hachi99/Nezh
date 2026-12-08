package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.playlist.imports.NameDifference.CASE
import com.hachicorp.nezh.library.playlist.imports.NameDifference.EXTENSION
import com.hachicorp.nezh.library.playlist.imports.NameDifference.EXTRA_TEXT
import com.hachicorp.nezh.library.playlist.imports.NameDifference.SPACING_PUNCTUATION
import com.hachicorp.nezh.library.playlist.imports.NameDifference.TEXT_BEFORE_TITLE
import com.hachicorp.nezh.library.playlist.imports.NameDifference.TRACK_NUMBER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Library files whose names only look like the one asked for: suggestions for the report. The names
 * are the real ones of an iTunes export and of the owner's library (2026-12-08); exact matching is
 * untouched (they never resolve).
 */
class SimilarFileNamesTest {

    private val folder = FolderKey("p", "jodidofy")
    private fun track(innerPath: String) =
        Track(id = "p/$innerPath", documentUri = "content://p/$innerPath", title = innerPath, relativePath = "jodidofy/$innerPath", folder = folder, innerPath = innerPath)

    private fun index(vararg paths: String) = LibraryFileIndex.of(listOf(folder to "jodidofy"), paths.map(::track))

    /** Each suggestion as "<path inside the folder>: <differences>". */
    private fun LibraryFileIndex.suggested(name: String) = similarTo(name).map { it.match.innerPath to it.differences }

    @Test
    fun aDifferentTrackNumberIsOnlyASuggestionNeverAMatch() {
        val library = index("Dwight Yoakam/Dwight Yoakam - A Long Way Home/01 - Same Fool.mp3")
        assertEquals(Resolution.NotFound, library.resolve("1-01 Same Fool.mp3"))
        assertEquals(
            listOf("Dwight Yoakam/Dwight Yoakam - A Long Way Home/01 - Same Fool.mp3" to setOf(TRACK_NUMBER)),
            library.suggested("1-01 Same Fool.mp3"),
        )
    }

    @Test
    fun anArtistBeforeTheTitleCaseAndPunctuationAreNamed() {
        val library = index(
            "DuranguenseGOD/Montez De Durango - Lágrimas De Cristal.mp3",
            "U2/War deluxe CD1/07 Two Hearts Beat As One.mp3",
            "U2/Boy/09-The Electric Co.mp3",
            "U2/October/U2 - Rejoice.mp3",
        )
        // The source's name in NFD (as macOS writes it): compared in NFC, like the matching.
        assertEquals(listOf("DuranguenseGOD/Montez De Durango - Lágrimas De Cristal.mp3" to setOf(TRACK_NUMBER, TEXT_BEFORE_TITLE)), library.suggested("1-01 Lágrimas De Cristal.mp3"))
        assertEquals(listOf("U2/War deluxe CD1/07 Two Hearts Beat As One.mp3" to setOf(CASE)), library.suggested("07 Two Hearts Beat as One.mp3"))
        assertEquals(listOf("U2/Boy/09-The Electric Co.mp3" to setOf(SPACING_PUNCTUATION)), library.suggested("09 The Electric Co..mp3"))
        assertEquals(listOf("U2/October/U2 - Rejoice.mp3" to setOf(TRACK_NUMBER, TEXT_BEFORE_TITLE)), library.suggested("1-04 Rejoice.mp3"))
    }

    /** The real case: the only file is another version. It is suggested, with the bracketed text flagged. */
    @Test
    fun anotherVersionIsSuggestedAndFlaggedNeverConfirmed() {
        val kygo = "U2/U2 - Songs Of Experience (Deluxe Edition)/17 - U2 - You’re The Best Thing About Me (U2 Vs. Kygo).mp3"
        val library = index(kygo)
        assertEquals(Resolution.NotFound, library.resolve("03 You_re The Best Thing About Me.mp3"))
        assertEquals(
            listOf(kygo to setOf(TRACK_NUMBER, TEXT_BEFORE_TITLE, EXTRA_TEXT, SPACING_PUNCTUATION)),
            library.suggested("03 You_re The Best Thing About Me.mp3"),
        )
    }

    @Test
    fun everyCandidateIsShownInTheSearchOrderNoneIsChosen() {
        val library = index("swing/Stay.mp3", "A/07_Stay (Faraway, So Close).mp3", "A/Stay (Live).m4a", "B/Other - Stay.mp3")
        // Bracketed text is ignored only to find files; each suggestion says what differs.
        assertEquals(
            listOf(
                "A/07_Stay (Faraway, So Close).mp3" to setOf(TRACK_NUMBER, SPACING_PUNCTUATION),
                "A/Stay (Live).m4a" to setOf(TRACK_NUMBER, EXTRA_TEXT, EXTENSION),
                "B/Other - Stay.mp3" to setOf(TRACK_NUMBER, TEXT_BEFORE_TITLE, EXTRA_TEXT),
                "swing/Stay.mp3" to setOf(TRACK_NUMBER, EXTRA_TEXT),
            ),
            library.suggested("05 Stay (Faraway, So Close!).mp3"),
        )
    }

    @Test
    fun anExactNameIsNeverASuggestionAndUnrelatedNamesAreNone() {
        val library = index("A/Song.mp3", "B/01 - Song.mp3", "C/Something Else.mp3")
        assertEquals(listOf("B/01 - Song.mp3"), library.similarTo("Song.mp3").map { it.match.innerPath })
        assertTrue(library.similarTo("Nothing Like It.mp3").isEmpty())
    }
}
