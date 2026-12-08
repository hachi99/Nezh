package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.playlist.PlaylistImportEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * M3U/M3U8 entries whose title and artist find no song by strict matching: a library song with the
 * same title whose artist credit is composite ("/" or ";") and whose FIRST component equals the
 * entry's artist is offered as a possible match, never imported unless the user selects it. Names
 * from the owner's real library (2026-12-08).
 */
class CompositeCreditTest {

    // --- The first component ------------------------------------------------------------------------

    @Test
    fun theFirstComponentIsTheTextBeforeTheFirstSlashOrSemicolon() {
        assertEquals("K-Paz De La Sierra", firstCreditComponent("K-Paz De La Sierra / José Manuel Zamacona"))
        assertEquals("Warbalist", firstCreditComponent("Warbalist/Metal-Mare/Atticus/Dalken Starbyne"))
        assertEquals("Coldplay", firstCreditComponent("Coldplay;Jay-Z"))
        assertEquals("Frank Sinatra", firstCreditComponent("Frank Sinatra; Bono"))
        assertEquals("Joji", firstCreditComponent("Joji;D33J;Shlohmo"))
        assertEquals("first of either kind", "Silva Hound", firstCreditComponent("Silva Hound; Michael Kovach / Chi-Chi"))
    }

    @Test
    fun otherSeparatorsAreNeverInterpreted() {
        listOf(
            "Brooks & Dunn", "Earth, Wind & Fire", "Grover Washington, Jr.", "Julion Alvarez Y Su Norteño Banda",
            "Dion And The Belmonts", "Julieta Venegas A Dueto Con Anita Tijoux", "Copilot Music + Sound",
            "Snoop Dogg feat. The Doors", "Rhythms Del Mundo ft Maroon 5", "Montez De Durango",
        ).forEach { assertNull(it, firstCreditComponent(it)) }
        assertNull("no first component", firstCreditComponent(" / Slash"))
        assertNull(firstCreditComponent(null))
    }

    // --- Suggestions ----------------------------------------------------------------------------------

    private val folder = FolderKey("p", "jodidofy")
    private fun track(innerPath: String, title: String?, artist: String?) = Track(
        id = "p/$innerPath", documentUri = "content://p/$innerPath", title = title ?: innerPath, relativePath = "jodidofy/$innerPath",
        folder = folder, fileTitle = innerPath, tagTitle = title, artist = artist, album = "Album", innerPath = innerPath,
    )

    private val pero = track("DuranguenseGOD/21 - K-Paz De La Sierra - Pero Te Vas A Arrepentir.mp3", "Pero Te Vas A Arrepentir", "K-Paz De La Sierra / José Manuel Zamacona")
    private val loco = track("DuranguenseGOD/K-Paz De La Sierra - Ese Loco Soy Yo (Album Version).mp3", "Ese Loco Soy Yo (Album Version)", "K-Paz De La Sierra / Juan Tavares")
    private val amores = track("DuranguenseGOD/Los Primos MX - Son De Amores (feat. Ponzoña Musical).mp3", "Son De Amores (feat. Ponzoña Musical)", "Los Primos MX / Ponzoña Musical")
    private val rhythms = track("Rhythms/Still Haven't Found.mp3", "I Still Haven't Found What I'm Looking For", "Rhythms Del Mundo;U2;Coco Freeman")

    private fun index(vararg tracks: Track) = LibraryFileIndex.of(listOf(folder to "jodidofy"), tracks.toList())
    private fun m3u(vararg extinfs: String) = ImportedPlaylist(
        "Mix", extinfs.mapIndexed { i, text -> ImportedEntry("/x/${i + 1}.mp3", SourceFile.Named("source ${i + 1}.mp3"), text) },
    )

    @Test
    fun theThreeRealCasesAreSuggestionsNeverAutomaticImports() {
        val p = importPreviewOf(
            "DuranguenseGOD.m3u",
            m3u("Pero Te Vas A Arrepentir - K-Paz De La Sierra", "Ese Loco Soy Yo (Album Version) - K-Paz De La Sierra", "Son De Amores (feat. Ponzoña Musical) - Los Primos MX"),
            index(pero, loco, amores),
        )
        assertEquals(emptyList<PlaylistImportEntry>(), p.entries)
        assertEquals(listOf(listOf(pero), listOf(loco), listOf(amores)), p.suggestions.map { s -> s.candidates.map { it.track } })
        assertEquals(listOf("Pero Te Vas A Arrepentir" to "K-Paz De La Sierra"), p.suggestions.take(1).map { it.title to it.artist })
        assertEquals("suggestions are neither found nor unavailable", listOf(3, 0, 0, 3), listOf(p.total, p.available, p.unavailable.size, p.suggestions.size))
        assertEquals(true, p.needsReport)
    }

    @Test
    fun aLaterComponentNeverMatches() {
        val p = importPreviewOf("U2.m3u8", m3u("I Still Haven't Found What I'm Looking For - U2", "Pero Te Vas A Arrepentir - José Manuel Zamacona"), index(rhythms, pero))
        assertEquals(emptyList<ReportItem.CompositeSuggestion>(), p.suggestions)
        assertEquals(List(2) { UnavailableReason.NO_TITLE_ARTIST_MATCH }, p.unavailable.map { it.reason })
    }

    @Test
    fun anExactNameOrAStrictMatchComesFirstAndAddsNoSuggestion() {
        val solo = track("K-Paz/Pero Te Vas A Arrepentir.mp3", "Pero Te Vas A Arrepentir", "K-Paz De La Sierra")
        val byName = ImportedPlaylist("Mix", listOf(ImportedEntry("/x/a.mp3", SourceFile.Named("21 - K-Paz De La Sierra - Pero Te Vas A Arrepentir.mp3"), "Pero Te Vas A Arrepentir - K-Paz De La Sierra")))
        assertEquals(listOf(pero), importPreviewOf("Mix.m3u", byName, index(pero, solo)).entries.map { it.track })
        val strict = importPreviewOf("Mix.m3u", m3u("Pero Te Vas A Arrepentir - K-Paz De La Sierra"), index(pero, solo))
        assertEquals(listOf(solo), strict.entries.map { it.track })
        assertEquals(emptyList<ReportItem.CompositeSuggestion>(), strict.suggestions)
    }

    @Test
    fun aStrictAmbiguityStaysAmbiguousWithoutSuggestions() {
        val a = track("A/Pero.mp3", "Pero Te Vas A Arrepentir", "K-Paz De La Sierra")
        val b = track("B/Pero.mp3", "Pero Te Vas A Arrepentir", "K-Paz De La Sierra")
        val p = importPreviewOf("Mix.m3u", m3u("Pero Te Vas A Arrepentir - K-Paz De La Sierra"), index(a, b, pero))
        assertEquals(UnavailableReason.AMBIGUOUS_TITLE_ARTIST, p.unavailable.single().reason)
        assertEquals(emptyList<ReportItem.CompositeSuggestion>(), p.suggestions)
    }

    @Test
    fun severalCompositeCandidatesAreAllOffered() {
        val other = track("Live/Pero.mp3", "Pero Te Vas A Arrepentir", "K-Paz De La Sierra;Banda X")
        val p = importPreviewOf("Mix.m3u", m3u("Pero Te Vas A Arrepentir - K-Paz De La Sierra"), index(pero, other))
        assertEquals(listOf(pero, other), p.suggestions.single().candidates.map { it.track })
    }

    @Test
    fun aTaggedPlaylistNeverGetsSuggestions() {
        val playlist = ImportedPlaylist("Mix", listOf(ImportedEntry("x", SourceFile.Named("1-01 Pero.mp3"), "Pero Te Vas A Arrepentir", "K-Paz De La Sierra", "Más Capaces Que Nunca")), hasTags = true)
        val p = importPreviewOf("Mix.txt", playlist, index(pero))
        assertEquals(emptyList<ReportItem.CompositeSuggestion>(), p.suggestions)
        assertEquals(UnavailableReason.NO_TAG_MATCH, p.unavailable.single().reason)
    }

    // --- Decisions and the final entries --------------------------------------------------------------

    @Test
    fun onlySelectedSuggestionsAreImportedInTheFilesOrderWithRepeats() {
        val solo = track("Ak-7/Digale.mp3", "Digale", "Ak-7")
        val playlist = m3u(
            "Pero Te Vas A Arrepentir - K-Paz De La Sierra", // 1: suggestion
            "Digale - Ak-7", // 2: automatic
            "Pero Te Vas A Arrepentir - K-Paz De La Sierra", // 3: the same suggestion again
            "Son De Amores (feat. Ponzoña Musical) - Los Primos MX", // 4: suggestion
            "Digale - Ak-7", // 5: automatic
        )
        val p = importPreviewOf("Mix.m3u", playlist, index(pero, amores, solo))
        assertEquals(listOf(1, 3, 4), p.suggestions.map { it.number })
        assertEquals("nothing selected: automatic matches only", listOf(solo, solo), finalEntries(p, emptyMap()).map { it.track })
        assertEquals(
            "each appearance decided on its own, in the file's order",
            listOf(solo, pero, amores, solo),
            finalEntries(p, mapOf(3 to pero.id, 4 to amores.id)).map { it.track },
        )
        assertEquals(listOf("source 1.mp3", "source 2.mp3", "source 3.mp3", "source 4.mp3", "source 5.mp3"), finalEntries(p, mapOf(1 to pero.id, 3 to pero.id, 4 to amores.id)).map { it.sourceFileName })
    }

    @Test
    fun aSelectionThatIsNotOneOfTheEntrysCandidatesImportsNothing() {
        val p = importPreviewOf("Mix.m3u", m3u("Pero Te Vas A Arrepentir - K-Paz De La Sierra"), index(pero, loco))
        assertEquals(emptyList<PlaylistImportEntry>(), finalEntries(p, mapOf(1 to loco.id, 2 to pero.id)))
    }
}
