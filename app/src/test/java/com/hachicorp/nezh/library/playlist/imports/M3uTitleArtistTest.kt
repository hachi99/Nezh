package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.playlist.PlaylistImportEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * M3U/M3U8: the exact file name first; if the library lacks it, the title and artist of an iTunes
 * #EXTINF ("Title - Artist", exactly one " - ") against the songs' title tag and artist, with exactly
 * one candidate. No album, no reversed order, no partial artists. Names from the owner's real iTunes
 * M3U exports and library (2026-12-08).
 */
class M3uTitleArtistTest {

    private val folder = FolderKey("p", "jodidofy")
    private fun track(innerPath: String, title: String?, artist: String?, album: String? = "Album") = Track(
        id = "p/$innerPath", documentUri = "content://p/$innerPath", title = title ?: innerPath.substringAfterLast('/').substringBeforeLast('.'),
        relativePath = "jodidofy/$innerPath", folder = folder, fileTitle = innerPath.substringAfterLast('/').substringBeforeLast('.'),
        tagTitle = title, artist = artist, album = album, innerPath = innerPath,
    )

    private val breathe = track("U2/No Line on the Horizon/10 Breathe.mp3", "Breathe", "U2", "No Line on the Horizon")
    private val lagrimas = track("DuranguenseGOD/Montez De Durango - Lágrimas De Cristal.mp3", "Lágrimas De Cristal", "Montez De Durango", "De Durango A Chicago")
    private val electric = track("U2/Boy/09-The Electric Co.mp3", "The Electric Co.", "U2", "Boy")

    private fun index(vararg tracks: Track) = LibraryFileIndex.of(listOf(folder to "jodidofy"), tracks.toList())

    /** An M3U8 as iTunes writes it (CR line ends): each pair is "#EXTINF text" (or null: no #EXTINF) and its path. */
    private fun m3u(vararg entries: Pair<String?, String>): ImportedPlaylist {
        val text = buildString {
            append("#EXTM3U\r")
            for ((extinf, path) in entries) {
                if (extinf != null) append("#EXTINF:200,").append(extinf).append('\r')
                append(path).append('\r')
            }
        }
        return (parsePlaylistFile("Mix.m3u8", text.toByteArray()) as ParseResult.Parsed).playlist
    }

    private fun preview(library: LibraryFileIndex, vararg entries: Pair<String?, String>) = importPreviewOf("Mix.m3u8", m3u(*entries), library)

    @Test
    fun anExactFileNameComesFirstAndIsNeverCheckedAgainstItsExtinf() {
        val other = track("X/Other.mp3", "Something", "Else")
        val p = preview(index(breathe, other), "Something - Else" to "/Users/hachi/Music/U2/10 Breathe.mp3")
        assertEquals(listOf(breathe), p.entries.map { it.track })
        assertEquals("found by name, not by title and artist", emptyList<ReportItem>(), p.byTitleAndArtist + p.unavailable)
    }

    @Test
    fun withoutTheFileNameExactlyOneSongWithTheTitleAndArtistIsImportedAndReported() {
        val p = preview(index(lagrimas), "Lágrimas De Cristal - Montez De Durango" to "/Users/hachi/Music/Montez De Durango/1-01 Lágrimas De Cristal.mp3")
        assertEquals(listOf(PlaylistImportEntry(lagrimas, "1-01 Lágrimas De Cristal.mp3")), p.entries)
        assertEquals(listOf(lagrimas), p.byTitleAndArtist.map { it.match.track })
        assertEquals(true, p.needsReport)
    }

    @Test
    fun noSongWithThatTitleAndArtistIsNotFound() {
        val p = preview(index(breathe), "Rejoice - U2" to "/x/1-04 Rejoice.mp3")
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        assertEquals(UnavailableReason.NO_TITLE_ARTIST_MATCH, p.unavailable.single().reason)
    }

    @Test
    fun severalSongsWithThatTitleAndArtistAreAmbiguousAndNoneIsChosen() {
        val swing = track("swing/Johnny Cash - Folsom Prison Blues.mp3", "Folsom Prison Blues", "Johnny Cash", "A")
        val md = track("md/Johnny Cash - Folsom Prison Blues.mp3", "Folsom Prison Blues", "Johnny Cash", "B")
        val p = preview(index(swing, md), "Folsom Prison Blues - Johnny Cash" to "/x/1-02 Folsom Prison Blues.mp3")
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        val item = p.unavailable.single()
        assertEquals(UnavailableReason.AMBIGUOUS_TITLE_ARTIST, item.reason)
        assertEquals(listOf(md, swing), (item.tags as TagDetail.Ambiguous).candidates.map { it.track })
    }

    /** No #EXTINF title, no " - ", several " - ", or an empty side: nothing is looked up. */
    @Test
    fun anExtinfThatIsNotExactlyTitleDashArtistIsNeverLookedUp() {
        val p = preview(
            index(breathe, track("A/B.mp3", "Breathe - U2", "Live"), track("C/D.mp3", "U2", "Breathe")),
            null to "/x/a.mp3",
            "Breathe" to "/x/b.mp3",
            "Breathe - U2 - Live" to "/x/c.mp3",
        )
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        assertEquals(List(3) { UnavailableReason.NOT_IN_LIBRARY }, p.unavailable.map { it.reason })
        val noComma = (parsePlaylistFile("Mix.m3u", "#EXTINF:200 Breathe - U2\r/x/e.mp3\r".toByteArray()) as ParseResult.Parsed).playlist
        assertEquals(emptyList<PlaylistImportEntry>(), importPreviewOf("Mix.m3u", noComma, index(breathe)).entries)
        assertNull(itunesTitleAndArtist("Breathe -  "))
        assertNull(itunesTitleAndArtist(" - U2"))
        assertNull(itunesTitleAndArtist("  - U2"))
        assertEquals("Breathe" to "U2", itunesTitleAndArtist("Breathe - U2"))
    }

    /** Never reversed: "Artist - Title" finds nothing even when the reversed pair would. */
    @Test
    fun theOrderIsNeverReversed() {
        val p = preview(index(breathe), "U2 - Breathe" to "/x/1-10 Breathe.mp3")
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
    }

    @Test
    fun caseSpacesAndNfcAreNormalizedAccentsAndPunctuationCount() {
        val library = index(lagrimas, electric)
        val normalized = preview(library, "lágrimas  de CRISTAL - montez de durango" to "/x/1.mp3")
        assertEquals(listOf(lagrimas), normalized.entries.map { it.track })
        val p = preview(library, "Lagrimas De Cristal - Montez De Durango" to "/x/1.mp3", "The Electric Co - U2" to "/x/2.mp3")
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
    }

    /** A song without a title tag is never found by its file-name title. */
    @Test
    fun theFileNameTitleIsNeverUsedForATrackWithoutATitleTag() {
        val untagged = track("U2/Breathe.mp3", null, "U2")
        val p = preview(index(untagged), "Breathe - U2" to "/x/10 Breathe.mp3")
        assertEquals("Breathe", untagged.title)
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
    }

    /**
     * Real case: the library's artist tag also credits a guest; not the same artist, so never imported
     * automatically. Since P6.8-C (intended change) the composite credit is offered as a possible match
     * for the user to confirm, instead of "no match" (CompositeCreditTest).
     */
    @Test
    fun anArtistWithMoreCreditsIsNotTheSameArtist() {
        val kpaz = track("DuranguenseGOD/21 - K-Paz De La Sierra - Pero Te Vas A Arrepentir.mp3", "Pero Te Vas A Arrepentir", "K-Paz De La Sierra / José Manuel Zamacona")
        val p = preview(index(kpaz), "Pero Te Vas A Arrepentir - K-Paz De La Sierra" to "/x/1-01 Pero Te Vas A Arrepentir.mp3")
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        assertEquals(emptyList<ReportItem>(), p.unavailable + p.byTitleAndArtist)
        assertEquals(listOf(kpaz), p.suggestions.single().candidates.map { it.track })
    }

    /** TXT/XML keep their three tags: an entry without an album is not looked up by title and artist. */
    @Test
    fun aTaggedPlaylistNeverUsesTitleAndArtistAlone() {
        val playlist = ImportedPlaylist("Mix", listOf(ImportedEntry("x", SourceFile.Named("1-01 Breathe.mp3"), "Breathe", "U2", null)), hasTags = true)
        val p = importPreviewOf("Mix.txt", playlist, index(breathe))
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        assertEquals(UnavailableReason.MISSING_TAGS, p.unavailable.single().reason)
        assertEquals(emptyList<ReportItem>(), p.byTitleAndArtist)
    }

    @Test
    fun theFilesOrderAndRepeatsAreKeptAndUnresolvedEntriesAreLeftOut() {
        val p = preview(
            index(breathe, lagrimas),
            "Lágrimas De Cristal - Montez De Durango" to "/x/1-01 Lágrimas De Cristal.mp3",
            "Breathe - U2" to "/x/10 Breathe.mp3",
            "Nothing - Nobody" to "/x/n.mp3",
            "Lágrimas De Cristal - Montez De Durango" to "/x/1-01 Lágrimas De Cristal.mp3",
        )
        assertEquals(listOf(lagrimas, breathe, lagrimas), p.entries.map { it.track })
        assertEquals(listOf(1, 4), p.byTitleAndArtist.map { it.number })
        assertEquals(listOf(3), p.unavailable.map { it.number })
        assertEquals(listOf(4, 3, 1), listOf(p.total, p.available, p.unavailable.size))
    }
}
