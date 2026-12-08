package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/**
 * Which library file an imported file name resolves to: only the exact name (NFC, case and extension
 * included); among several, the first in the search order (roots in the user's order; in each
 * directory its files first, then its subdirectories, depth first; names by their Locale.ROOT lower
 * case, then as they are; then the track id), whatever order the library lists them in.
 */
class LibraryFileIndexTest {

    private val music = FolderKey("p", "Music")
    private val more = FolderKey("p", "More")
    /** The user's folders in their order, as LibraryState lists them (android.net.Uri is not on the JVM). */
    private val folders = listOf(music to "Music", more to "More")

    private fun track(folder: FolderKey, innerPath: String, id: String = "${folder.treeDocumentId}/$innerPath") =
        Track(id = id, documentUri = "content://p/$id", title = innerPath, relativePath = "${folder.treeDocumentId}/$innerPath", folder = folder, innerPath = innerPath)

    private fun index(vararg tracks: Track, roots: List<Pair<FolderKey, String>> = folders) =
        LibraryFileIndex.of(roots, tracks.toList())

    private fun LibraryFileIndex.chosen(name: String) = (resolve(name) as? Resolution.Found)?.match?.innerPath
    private fun LibraryFileIndex.order(name: String) =
        (resolve(name) as Resolution.Found).let { listOf(it.match) + it.others }.map { "${it.rootOrdinal}:${it.innerPath}" }

    @Test
    fun onlyTheExactNameWithItsExtensionMatches() {
        val idx = index(track(music, "Rock/04 lovesong.mp3"))
        assertEquals("Rock/04 lovesong.mp3", idx.chosen("04 lovesong.mp3"))
        assertEquals(Resolution.NotFound, idx.resolve("04 Lovesong.mp3"))
        assertEquals(Resolution.NotFound, idx.resolve("04 lovesong.MP3"))
        assertEquals(Resolution.NotFound, idx.resolve("04 lovesong.flac"))
        assertEquals(Resolution.NotFound, idx.resolve("04 lovesong"))
        assertEquals(Resolution.NotFound, idx.resolve("lovesong.mp3"))
        assertEquals("no path matching", Resolution.NotFound, idx.resolve("Rock/04 lovesong.mp3"))
    }

    @Test
    fun namesAreComparedInNfcOnBothSides() {
        val nfc = "Café.mp3"
        val nfd = "Café.mp3"
        assertEquals(nfd, index(track(music, nfd)).chosen(nfc))
        assertEquals(nfc, index(track(music, nfc)).chosen(nfd))
    }

    @Test
    fun aSingleMatchHasNoOthers() {
        val found = index(track(music, "a.mp3"), track(music, "b.mp3")).resolve("a.mp3") as Resolution.Found
        assertEquals(emptyList<LibraryMatch>(), found.others)
        assertEquals("Music/a.mp3", found.match.track.id)
    }

    @Test
    fun theFirstRootTheUserAddedWinsWhateverTheLibraryOrder() {
        val idx = index(track(more, "x.mp3"), track(music, "Deep/Deeper/x.mp3"))
        assertEquals(listOf("1:Deep/Deeper/x.mp3", "2:x.mp3"), idx.order("x.mp3"))
    }

    @Test
    fun aDirectorysFilesComeBeforeItsSubdirectoriesDepthFirst() {
        val idx = index(
            track(music, "B/x.mp3"),
            track(music, "A/B/x.mp3"),
            track(music, "A/x.mp3"),
            track(music, "x.mp3"),
            track(music, "A/A/x.mp3"),
        )
        assertEquals(listOf("1:x.mp3", "1:A/x.mp3", "1:A/A/x.mp3", "1:A/B/x.mp3", "1:B/x.mp3"), idx.order("x.mp3"))
    }

    @Test
    fun directoriesSortByTheirLowerCaseThenAsTheyAreInUtf16Order() {
        val idx = index(
            track(music, "Zeta/x.mp3"),
            track(music, "rock/x.mp3"),
            track(music, "alpha/x.mp3"),
            track(music, "Rock/x.mp3"),
            track(music, "Émile/x.mp3"),
        )
        assertEquals(
            "alpha < Rock < rock (same lower case: as they are) < Zeta < Émile (not a linguistic order)",
            listOf("1:alpha/x.mp3", "1:Rock/x.mp3", "1:rock/x.mp3", "1:Zeta/x.mp3", "1:Émile/x.mp3"),
            idx.order("x.mp3"),
        )
    }

    @Test
    fun theOrderDoesNotDependOnTheDevicesLanguage() {
        val tracks = arrayOf(track(music, "ib/x.mp3"), track(music, "Ia/x.mp3"))
        val default = Locale.getDefault()
        try {
            // In Turkish "I".lowercase() is a dotless ı, which would sort after "ib".
            Locale.setDefault(Locale.forLanguageTag("tr"))
            assertEquals(listOf("1:Ia/x.mp3", "1:ib/x.mp3"), index(*tracks).order("x.mp3"))
        } finally {
            Locale.setDefault(default)
        }
    }

    @Test
    fun directoriesWithTheSameNfcNameFallBackToTheTrackId() {
        val nfc = track(music, "Café/x.mp3", id = "id-2")
        val nfd = track(music, "Café/x.mp3", id = "id-1")
        assertEquals(listOf("id-1", "id-2"), (index(nfc, nfd).resolve("x.mp3") as Resolution.Found).let { listOf(it.match) + it.others }.map { it.track.id })
    }

    @Test
    fun theResultIsTheSameForEveryOrderOfTheLibrary() {
        val tracks = listOf(
            track(more, "x.mp3"),
            track(music, "b/x.mp3"),
            track(music, "B/x.mp3"),
            track(music, "a/c/x.mp3"),
            track(music, "x.mp3"),
            track(music, "a/x.mp3"),
        )
        val expected = listOf("1:x.mp3", "1:a/x.mp3", "1:a/c/x.mp3", "1:B/x.mp3", "1:b/x.mp3", "2:x.mp3")
        val random = java.util.Random(7)
        repeat(50) {
            val shuffled = tracks.shuffled(random)
            assertEquals(expected, index(*shuffled.toTypedArray()).order("x.mp3"))
        }
    }

    @Test
    fun everyMatchSaysWhichRootItIsInEvenWhenRootsShareAName() {
        val other = FolderKey("q", "Music")
        // More has no permission now: it lists no track, but it keeps its place in the user's list.
        val roots = listOf(music to "Music", more to "More", other to "Music")
        val found = index(track(other, "Rock/Amsterdam.flac"), track(music, "Rock/Amsterdam.flac"), roots = roots)
            .resolve("Amsterdam.flac") as Resolution.Found
        assertEquals(LibraryMatchPlace(1, "Music", "Rock/Amsterdam.flac"), found.match.place)
        assertEquals("ordinals count every folder of the user's list", listOf(LibraryMatchPlace(3, "Music", "Rock/Amsterdam.flac")), found.others.map { it.place })
    }

    @Test
    fun anEmptyLibraryFindsNothing() {
        assertEquals(Resolution.NotFound, index().resolve("a.mp3"))
        assertNull(index().chosen("a.mp3"))
    }

    private val LibraryMatch.place get() = LibraryMatchPlace(rootOrdinal, rootName, innerPath)

    private data class LibraryMatchPlace(val ordinal: Int, val root: String, val innerPath: String)
}
