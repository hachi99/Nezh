package com.nezhlabs.nezh.library.playlist.exports

import com.nezhlabs.nezh.library.db.PlaylistEntity
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import com.nezhlabs.nezh.library.playlist.imports.ParseResult
import com.nezhlabs.nezh.library.playlist.imports.SourceFile
import com.nezhlabs.nezh.library.playlist.imports.parsePlaylistFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M3u8ExportTest {

    private val ext = "com.android.externalstorage.documents"
    private val playlist = PlaylistEntity("p", "Lista", 0, createdAt = 1)
    private val noVolumes = VolumeDirectories { null }
    private val volumes = VolumeDirectories { mapOf("primary" to "/storage/emulated/0", "1234-ABCD" to "/storage/1234-ABCD/")[it] }

    private fun entry(
        id: String,
        trackId: String?,
        title: String = "Título $id",
        artist: String? = "Artista",
        sourceFileName: String? = null,
    ) = PlaylistEntryEntity(id, "p", 0, trackId, title, artist, "Álbum", "Artista", 5, sourceFileName)

    private fun m3u8(
        entries: List<PlaylistEntryEntity>,
        files: Map<String, StoredFile> = emptyMap(),
        destination: ExportDestination? = null,
        dirs: VolumeDirectories = noVolumes,
    ): String = StringBuilder().also { writeM3u8(PlaylistExportData(playlist, entries, files, cover = null), destination, dirs, it) }.toString()

    private fun locations(text: String) = text.lines().drop(1).filter { it.isNotEmpty() && !it.startsWith("#EXTINF:") }

    @Test
    fun anEmptyPlaylistIsTheHeaderAlone() {
        assertEquals("#EXTM3U\n", m3u8(emptyList()))
    }

    @Test
    fun everyEntryInItsOrderWithDuplicatesAndUnavailableOnes() {
        val a = "$ext::primary:Music/a.mp3"
        val text = m3u8(
            listOf(entry("1", a), entry("2", "other::gone"), entry("3", a), entry("4", null, sourceFileName = "x.flac")),
            files = mapOf(a to StoredFile("a.mp3", 215_400)),
        )
        assertEquals(
            "#EXTM3U\n" +
                "#EXTINF:215,Título 1 - Artista\na.mp3\n" +
                "#EXTINF:-1,Título 2 - Artista\nunknown-2\n" +
                "#EXTINF:215,Título 3 - Artista\na.mp3\n" +
                "#EXTINF:-1,Título 4 - Artista\nx.flac\n",
            text,
        )
    }

    @Test
    fun theDurationIsRoundedToSecondsAndUnknownIsMinusOne() {
        val files = mapOf("t::1" to StoredFile("1.mp3", 1_499), "t::2" to StoredFile("2.mp3", 1_500), "t::3" to StoredFile("3.mp3", null))
        val text = m3u8(listOf(entry("1", "t::1"), entry("2", "t::2"), entry("3", "t::3")), files)
        assertEquals(listOf("#EXTINF:1,", "#EXTINF:2,", "#EXTINF:-1,"), text.lines().filter { it.startsWith("#EXTINF") }.map { it.substringBefore(',') + "," })
    }

    @Test
    fun theTitleAloneWhenTheArtistIsUnknownAndNoLineBreakSurvives() {
        val text = m3u8(listOf(entry("1", null, title = "Uno\r\nDos", artist = null), entry("2", null, title = "T", artist = "A\nB", sourceFileName = "x\ny.mp3")))
        assertEquals("#EXTM3U\n#EXTINF:-1,Uno  Dos\nunknown-1\n#EXTINF:-1,T - A B\nx y.mp3\n", text)
    }

    @Test
    fun l1IsARelativePathWhenTheM3u8IsInTheSameVolume() {
        val entries = listOf(
            entry("1", "$ext::primary:Music/Rock/a.mp3"),
            entry("2", "$ext::primary:Music/Lists/b.mp3"),
            entry("3", "$ext::primary:c.mp3"),
            entry("4", "$ext::1234-ABCD:Music/d.mp3"), // another volume: not relative
        )
        val text = m3u8(entries, destination = ExportDestination(ext, "primary:Music/Lists/mine.m3u8"), dirs = volumes)
        assertEquals(listOf("../Rock/a.mp3", "b.mp3", "../../c.mp3", "/storage/1234-ABCD/Music/d.mp3"), locations(text))
        val atRoot = m3u8(entries.take(1), destination = ExportDestination(ext, "primary:list.m3u8"))
        assertEquals(listOf("Music/Rock/a.mp3"), locations(atRoot))
    }

    @Test
    fun l2IsAnAbsolutePathOnlyWhenTheVolumeDirectoryIsKnown() {
        val entries = listOf(entry("1", "$ext::primary:Music/a.mp3"), entry("2", "$ext::9999-0000:Music/b.mp3"))
        // Written somewhere that is not ExternalStorageProvider (Downloads, a cloud): no relative path.
        val text = m3u8(entries, destination = ExportDestination("com.android.providers.downloads.documents", "msf:12"), dirs = volumes)
        assertEquals(listOf("/storage/emulated/0/Music/a.mp3", "b.mp3"), locations(text))
    }

    @Test
    fun l3IsTheFileNameAndNoOtherProvidersIdBecomesAPath() {
        val entries = listOf(
            entry("1", "com.android.providers.media.documents::audio:123"), // MediaStore: opaque
            entry("2", "com.android.providers.media.documents::audio:124", sourceFileName = "imported.m4a"),
            entry("3", "cloud::abc"),
            entry("4", "$ext::home:x.mp3"), // the Documents folder, not a volume
            entry("5", "not an id"),
        )
        val files = mapOf("com.android.providers.media.documents::audio:123" to StoredFile("Song.flac", null))
        val text = m3u8(entries, files, destination = ExportDestination(ext, "primary:l.m3u8"), dirs = volumes)
        assertEquals(listOf("Song.flac", "imported.m4a", "unknown-3", "unknown-4", "unknown-5"), locations(text))
        assertTrue("never a content URI", "content://" !in text)
    }

    @Test
    fun anUnavailableEntryUsesWhatRoomOrItsIdStillSays() {
        // Folder without permission: its tracks row is kept (StoredFile); removed folder: only the id is left.
        val entries = listOf(entry("1", "cloud::x", sourceFileName = "old.mp3"), entry("2", "$ext::primary:Music/gone.mp3"))
        val text = m3u8(entries, files = mapOf("cloud::x" to StoredFile("Kept.mp3", 1000)))
        assertEquals(listOf("Kept.mp3", "gone.mp3"), locations(text))
    }

    @Test
    fun aLocationStartingWithHashIsNotAComment() {
        val entries = listOf(entry("1", "$ext::primary:Music/#1 Hit.mp3"), entry("2", null, sourceFileName = "#2.mp3"))
        val text = m3u8(entries, destination = ExportDestination(ext, "primary:Music/l.m3u8"))
        assertEquals(listOf("./#1 Hit.mp3", "./#2.mp3"), locations(text))
    }

    @Test
    fun nezhsOwnImportReadsItBackInOrderWithItsFileNames() {
        val a = "$ext::primary:Music/Rock/a.mp3"
        val entries = listOf(entry("1", a), entry("2", "cloud::z", sourceFileName = "#z.flac"), entry("3", a), entry("4", null))
        val text = m3u8(entries, mapOf(a to StoredFile("a.mp3", 1000)), ExportDestination(ext, "primary:Lists/l.m3u8"), volumes)
        val parsed = (parsePlaylistFile("l.m3u8", text.toByteArray(Charsets.UTF_8)) as ParseResult.Parsed).playlist
        assertEquals(
            listOf(SourceFile.Named("a.mp3"), SourceFile.Named("#z.flac"), SourceFile.Named("a.mp3"), SourceFile.Named("unknown-4")),
            parsed.entries.map { it.file },
        )
        assertEquals("Título 1 - Artista", parsed.entries[0].title)
    }

    @Test
    fun aHundredThousandEntriesAreWrittenWithoutTheImportLimit() {
        val entries = (0 until 100_000).map { entry("e$it", "$ext::primary:Music/${it % 7}.mp3") }
        val text = m3u8(entries, dirs = volumes)
        val lines = locations(text)
        assertEquals(100_000, lines.size)
        assertEquals("/storage/emulated/0/Music/3.mp3", lines[3])
        assertEquals("/storage/emulated/0/Music/${99_999 % 7}.mp3", lines[99_999])
        assertEquals(1 + 2 * 100_000, text.lines().count { it.isNotEmpty() })
    }

    @Test
    fun theProposedFileNameIsSafe() {
        assertEquals("Rock_Pop_ 2_3.m3u8", exportFileName("Rock/Pop: 2*3", "m3u8", "playlist"))
        assertEquals("hidden.m3u8", exportFileName(" ..hidden ", "m3u8", "playlist"))
        assertEquals("playlist.nezhplaylist", exportFileName("...", "nezhplaylist", "playlist"))
        assertEquals("a_b.m3u8", exportFileName("a\nb", "m3u8", "playlist"))
        val long = "x".repeat(99) + "😀"
        assertEquals("x".repeat(99) + ".m3u8", exportFileName(long, "m3u8", "playlist"))
    }
}
