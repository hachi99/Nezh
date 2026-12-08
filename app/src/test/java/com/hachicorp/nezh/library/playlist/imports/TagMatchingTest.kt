package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.playlist.PlaylistImportEntry
import com.hachicorp.nezh.library.playlist.imports.TagField.ALBUM
import com.hachicorp.nezh.library.playlist.imports.TagField.ARTIST
import com.hachicorp.nezh.library.playlist.imports.TagField.TITLE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/**
 * Strict matching by tags: a file name the library lacks is found by its title, artist and album
 * (all three, equal after [tagKey], exactly one song), and an exact name whose tags contradict the
 * source's is blocked. Names from the owner's real iTunes exports and library (2026-12-08).
 */
class TagMatchingTest {

    // --- tagKey -----------------------------------------------------------------------------------

    @Test
    fun tagsAreComparedInNfcTrimmedWithSpacesCollapsedAndInLowerCase() {
        assertEquals(tagKey("Same Fool"), tagKey("same fool"))
        assertEquals(tagKey("Home of the Blues"), tagKey("Home Of The Blues"))
        assertEquals(tagKey("Same Fool"), tagKey("  Same   Fool "))
        assertEquals("NFD and NFC are one", tagKey("Lágrimas"), tagKey("Lágrimas"))
        assertNull("blank is missing", tagKey("   "))
        assertNull(tagKey(null))
    }

    @Test
    fun accentsAndPunctuationStillCount() {
        assert(tagKey("Lágrimas De Cristal") != tagKey("lagrimas de cristal"))
        assert(tagKey("I'm So Blue") != tagKey("I_m_So_Blue"))
        assert(tagKey("The Electric Co.") != tagKey("The Electric Co"))
    }

    @Test
    fun theDevicesLanguageDoesNotChangeTheComparison() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr")) // Turkish lower-cases "I" as "ı"
            assertEquals("title", tagKey("TITLE"))
            assertEquals(tagKey("I'M SO BLUE"), tagKey("i'm so blue"))
        } finally {
            Locale.setDefault(before)
        }
    }

    // --- Resolution -------------------------------------------------------------------------------

    private val folder = FolderKey("p", "jodidofy")
    private fun track(innerPath: String, title: String?, artist: String?, album: String?) = Track(
        id = "p/$innerPath", documentUri = "content://p/$innerPath", title = title ?: innerPath, relativePath = "jodidofy/$innerPath",
        folder = folder, fileTitle = innerPath.substringAfterLast('/').substringBeforeLast('.'), tagTitle = title, artist = artist, album = album,
        innerPath = innerPath,
    )

    private val sameFool = track("Dwight Yoakam/A Long Way Home/01 - Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home")
    private val homeBlues = track("Dwight Yoakam/Buenas Noches/04 - Home of the Blues.mp3", "Home Of The Blues", "Dwight Yoakam", "Buenas Noches From a Lonely Room")
    private val lagrimas = track("DuranguenseGOD/Montez De Durango - Lágrimas De Cristal.mp3", "Lágrimas De Cristal", "Montez De Durango", "De Durango A Chicago")

    private fun index(vararg tracks: Track) = LibraryFileIndex.of(listOf(folder to "jodidofy"), tracks.toList())
    private fun entry(fileName: String, title: String?, artist: String?, album: String?) =
        ImportedEntry("Macintosh HD:Music:$fileName", SourceFile.Named(fileName), title, artist, album)
    private fun tagged(vararg entries: ImportedEntry) = ImportedPlaylist("Home of the Blues", entries.toList(), hasTags = true)
    private fun preview(library: LibraryFileIndex, playlist: ImportedPlaylist) = importPreviewOf("Home of the Blues.txt", playlist, library)

    @Test
    fun aSongWhoseThreeTagsAreEqualIsImportedWhateverItsFileName() {
        val p = preview(index(sameFool, homeBlues), tagged(
            entry("1-01 Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home"),
            entry("1-04 Home of the Blues.mp3", "Home of the Blues", "DWIGHT YOAKAM", " Buenas Noches  From a Lonely Room"),
        ))
        assertEquals(listOf(PlaylistImportEntry(sameFool, "1-01 Same Fool.mp3"), PlaylistImportEntry(homeBlues, "1-04 Home of the Blues.mp3")), p.entries)
        assertEquals(emptyList<ReportItem>(), p.unavailable)
    }

    @Test
    fun oneDifferentTagIsNoMatch() {
        val library = index(sameFool)
        listOf(
            entry("1-01 Same Fool.mp3", "Same Fool (Live)", "Dwight Yoakam", "A Long Way Home"),
            entry("1-01 Same Fool.mp3", "Same Fool", "Dwight Yoakam & Friends", "A Long Way Home"),
            entry("1-01 Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home (Deluxe)"),
        ).forEach { e ->
            val p = preview(library, tagged(e))
            assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
            assertEquals(UnavailableReason.NO_TAG_MATCH, p.unavailable.single().reason)
        }
    }

    @Test
    fun withoutAllThreeTagsInTheSourceNothingIsLookedUp() {
        val p = preview(index(sameFool), tagged(entry("1-01 Same Fool.mp3", "Same Fool", "Dwight Yoakam", null), entry("x.mp3", null, " ", null)))
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        assertEquals(listOf(TagDetail.Missing(listOf(ALBUM)), TagDetail.Missing(listOf(TITLE, ARTIST, ALBUM))), p.unavailable.map { it.tags })
        assertEquals(listOf(UnavailableReason.MISSING_TAGS, UnavailableReason.MISSING_TAGS), p.unavailable.map { it.reason })
    }

    /** A library song without a title tag is never matched by its file name's title. */
    @Test
    fun aLibrarySongWithoutAllThreeTagsIsNeverACandidate() {
        val untagged = track("Same Fool.mp3", null, "Dwight Yoakam", "A Long Way Home")
        val noAlbum = track("B/Same Fool.mp3", "Same Fool", "Dwight Yoakam", null)
        val p = preview(index(untagged, noAlbum), tagged(entry("1-01 Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home")))
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        assertEquals(UnavailableReason.NO_TAG_MATCH, p.unavailable.single().reason)
    }

    @Test
    fun severalSongsWithTheSameTagsAreAmbiguousAndNoneIsChosen() {
        val copy = track("Backup/Same Fool.mp3", "same fool", "Dwight Yoakam", "A Long Way Home")
        val p = preview(index(sameFool, copy), tagged(entry("1-01 Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home")))
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        val item = p.unavailable.single()
        assertEquals(UnavailableReason.AMBIGUOUS_TAGS, item.reason)
        assertEquals("both, in the search order", listOf(copy, sameFool), (item.tags as TagDetail.Ambiguous).candidates.map { it.track })
    }

    // --- An exact name ----------------------------------------------------------------------------

    @Test
    fun anExactNameWithoutSourceTagsOrWithEqualTagsIsImported() {
        val library = index(sameFool)
        val p = preview(library, tagged(
            entry("01 - Same Fool.mp3", null, null, null),
            entry("01 - Same Fool.mp3", "SAME FOOL", "Dwight Yoakam", "A Long Way Home"),
        ))
        assertEquals(listOf(sameFool, sameFool), p.entries.map { it.track })
    }

    @Test
    fun aTagMissingOnEitherSideIsNotAContradiction() {
        val noAlbum = track("01 - Same Fool.mp3", "Same Fool", "Dwight Yoakam", null)
        val p = preview(index(noAlbum), tagged(entry("01 - Same Fool.mp3", "Same Fool", null, "Anything")))
        assertEquals(listOf(noAlbum), p.entries.map { it.track })
    }

    /** Blocked, and no other song is looked for: not even one whose three tags are the source's. */
    @Test
    fun anExactNameWithAContradictoryTagIsBlockedWithoutLookingFurther() {
        val wrong = track("Live/Same Fool.mp3", "Same Fool", "Someone Else", "A Long Way Home")
        val p = preview(index(wrong, sameFool), tagged(entry("Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home")))
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        val item = p.unavailable.single()
        assertEquals(UnavailableReason.TAG_CONFLICT, item.reason)
        assertEquals(TagDetail.Conflict(LibraryFileIndex.of(listOf(folder to "jodidofy"), listOf(wrong)).resolveMatch("Same Fool.mp3"), listOf(TagConflict(ARTIST, "Dwight Yoakam", "Someone Else"))), item.tags)
    }

    /** Several files with the name: the first in the search order decides, as before; the others are not tried. */
    @Test
    fun withSeveralFilesOfThatNameOnlyTheFirstIsChecked() {
        val first = track("A/Same Fool.mp3", "Same Fool", "Someone Else", "A Long Way Home")
        val second = track("B/Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home")
        val library = index(second, first)
        val blocked = preview(library, tagged(entry("Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home")))
        assertEquals(emptyList<PlaylistImportEntry>(), blocked.entries)
        assertEquals(first, (blocked.unavailable.single().tags as TagDetail.Conflict).match.track)
        val agreed = preview(library, tagged(entry("Same Fool.mp3", "Same Fool", "Someone Else", null)))
        assertEquals(listOf(first), agreed.entries.map { it.track })
        assertEquals("still reported as a name in several places", listOf(second), agreed.duplicates.single().others.map { it.track })
    }

    // --- Formats ----------------------------------------------------------------------------------

    /**
     * M3U/M3U8 have no tag stages: an exact name is never checked against "#EXTINF:…,Breathe - U2", and
     * a miss is not looked up by three tags (only by title and artist: M3uTitleArtistTest).
     */
    @Test
    fun aPlaylistWithoutTagsIsMatchedByNameOnly() {
        val breathe = track("U2/No Line on the Horizon/10 Breathe.mp3", "Breathe", "U2", "No Line on the Horizon")
        val m3u = "#EXTM3U\r#EXTINF:300,Breathe - U2\r/Users/hachi/Music/U2/No Line on the Horizon/10 Breathe.mp3\r#EXTINF:289,Same Fool\r/x/1-01 Same Fool.mp3\r"
        val playlist = (parsePlaylistFile("U2.m3u8", m3u.toByteArray()) as ParseResult.Parsed).playlist
        assertEquals(false, playlist.hasTags)
        val p = importPreviewOf("U2.m3u8", playlist, index(breathe, sameFool))
        assertEquals("the exact name, not blocked by its #EXTINF", listOf(breathe), p.entries.map { it.track })
        assertEquals("no lookup by tags", UnavailableReason.NOT_IN_LIBRARY, p.unavailable.single().reason)
    }

    @Test
    fun anItunesTextExportHasTagsAndIsMatchedByThem() {
        val txt = "Nombre\tArtista\tÁlbum\tUbicación\r" +
            "Same Fool\tDwight Yoakam\tA Long Way Home\tMacintosh HD:Users:hachi:Music:1-01 Same Fool.mp3\r" +
            "Lágrimas De Cristal\tMontez De Durango\tDe Durango A Chicago\tMacintosh HD:Users:hachi:Music:1-01 Lágrimas De Cristal.mp3\r"
        val playlist = (parsePlaylistFile("Home of the Blues.txt", txt.toByteArray()) as ParseResult.Parsed).playlist
        assertEquals(true, playlist.hasTags)
        assertEquals(listOf(sameFool, lagrimas), importPreviewOf("Home of the Blues.txt", playlist, index(sameFool, lagrimas)).entries.map { it.track })
    }

    // --- The import ---------------------------------------------------------------------------------

    @Test
    fun theFilesOrderAndRepeatsAreKeptAndUnresolvedEntriesAreLeftOut() {
        val copy = track("Backup/Lágrimas.mp3", "Lágrimas De Cristal", "Montez De Durango", "De Durango A Chicago")
        val p = preview(index(sameFool, lagrimas, copy, homeBlues), tagged(
            entry("1-01 Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home"),
            entry("1-01 Lágrimas De Cristal.mp3", "Lágrimas De Cristal", "Montez De Durango", "De Durango A Chicago"),
            entry("04 - Home of the Blues.mp3", "Home of the Blues", "Someone Else", null),
            entry("Nothing.mp3", "Nothing", "Nobody", "Nowhere"),
            entry("1-01 Same Fool.mp3", "Same Fool", "Dwight Yoakam", "A Long Way Home"),
        ))
        assertEquals(listOf(sameFool, sameFool), p.entries.map { it.track })
        assertEquals(listOf(2 to UnavailableReason.AMBIGUOUS_TAGS, 3 to UnavailableReason.TAG_CONFLICT, 4 to UnavailableReason.NO_TAG_MATCH), p.unavailable.map { it.number to it.reason })
        assertEquals(listOf(5, 2, 3), listOf(p.total, p.available, p.unavailable.size))
    }

    // --- Cost ---------------------------------------------------------------------------------------

    /**
     * 20,000 library songs and 20,000 entries (the most a file may have), half found by tags only: one
     * index, one lookup per entry. Times go to the test's output (diagnosis, not a product log); the bound
     * only catches a scan of the library per entry (20,000 × 20,000).
     */
    @Test
    fun twentyThousandEntriesAreResolvedAgainstTwentyThousandSongsWithOneIndex() {
        val songs = List(20_000) { i -> track("Artist ${i % 500}/Album ${i % 50}/${i.toString().padStart(5, '0')} - Song $i.mp3", "Song $i", "Artist ${i % 500}", "Album ${i % 50}") }
        val library = index(*songs.toTypedArray())
        val entries = List(20_000) { i ->
            if (i % 2 == 0) entry(songs[i].innerPath.substringAfterLast('/'), "Song $i", "Artist ${i % 500}", "Album ${i % 50}")
            else entry("1-01 Song $i.mp3", "song $i", "ARTIST ${i % 500}", "Album ${i % 50}")
        }
        val runtime = Runtime.getRuntime()
        System.gc()
        val usedBefore = runtime.totalMemory() - runtime.freeMemory()
        val buildStart = System.nanoTime()
        val tags = TrackTagIndex.of(library.all)
        val buildMs = (System.nanoTime() - buildStart) / 1_000_000
        System.gc()
        val indexBytes = runtime.totalMemory() - runtime.freeMemory() - usedBefore
        assertEquals(1, tags.find(entries[1]).size)

        val start = System.nanoTime()
        val p = importPreviewOf("Big.txt", tagged(*entries.toTypedArray()), library)
        val resolveMs = (System.nanoTime() - start) / 1_000_000
        val smallStart = System.nanoTime()
        importPreviewOf("Old World Blues.txt", tagged(*entries.take(117).toTypedArray()), library)
        val smallMs = (System.nanoTime() - smallStart) / 1_000_000
        println("NezhTagBench index build ms=$buildMs (~${indexBytes / 1024} KiB) | 20000 entries ms=$resolveMs | 117 entries ms=$smallMs")

        assertEquals(20_000, p.available)
        assertEquals(songs, p.entries.map { it.track })
        assert(resolveMs < 15_000) { "resolving took $resolveMs ms" }
    }

    private fun LibraryFileIndex.resolveMatch(name: String) = (resolve(name) as Resolution.Found).match
}
