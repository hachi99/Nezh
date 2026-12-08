package com.hachicorp.nezh.library.playlist.imports

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which parser a picked file goes to, its limits, and the playlist's proposed name. */
class PlaylistFileTest {

    private fun rejected(reason: ImportRejection) = ParseResult.Rejected(reason)
    private fun parsed(name: String, bytes: ByteArray) = (parsePlaylistFile(name, bytes) as ParseResult.Parsed).playlist

    @Test
    fun theExtensionChoosesTheFormatWhateverItsCase() {
        val m3u = "/music/a.mp3\n".toByteArray()
        for (name in listOf("Mix.m3u", "Mix.M3U", "Mix.m3u8", "Mix.M3u8")) {
            assertEquals(name, listOf("a.mp3"), parsed(name, m3u).entries.map { (it.file as SourceFile.Named).fileName })
        }
        val tsv = "Nombre\tUbicación\nA\tMac:a.mp3\n".toByteArray()
        for (name in listOf("Mix.txt", "Mix.TXT", "Mix.tsv")) {
            assertEquals(name, 1, parsed(name, tsv).entries.size)
        }
    }

    @Test
    fun anotherOrNoExtensionIsNotAFormatNezhImports() {
        val bytes = "/music/a.mp3\n".toByteArray()
        for (name in listOf("Mix.pls", "Mix.xspf", "Mix.csv", "Mix", "m3u", "Mix.m3u.bak")) {
            assertEquals(name, rejected(ImportRejection.UNSUPPORTED_FORMAT), parsePlaylistFile(name, bytes))
        }
    }

    @Test
    fun theProposedNameIsTheFileNameWithoutItsExtension() {
        assertEquals("Road trip", parsed("Road trip.m3u8", ByteArray(0)).name)
        assertEquals("Mix.2024", parsed("Mix.2024.m3u", ByteArray(0)).name)
        assertEquals("Lista", parsed("Lista.txt", "Ubicación\n".toByteArray()).name)
    }

    @Test
    fun aFileOfExactlyTenMebibytesIsReadAndOneByteMoreIsRejected() {
        val line = "/m/a.mp3\n".toByteArray()
        val limit = 10 * 1024 * 1024
        assertEquals(MAX_IMPORT_BYTES, limit)
        // One entry, then one comment line filling the file up to the limit.
        val exact = ByteArray(limit) { '#'.code.toByte() }
        line.copyInto(exact)
        exact[limit - 1] = '\n'.code.toByte()
        assertEquals(1, parsed("Big.m3u", exact).entries.size)
        assertEquals(rejected(ImportRejection.TOO_LARGE), parsePlaylistFile("Big.m3u", exact + '\n'.code.toByte()))
    }

    @Test
    fun anEmptyFileIsAnEmptyPlaylist() {
        assertEquals(emptyList<ImportedEntry>(), parsed("Empty.m3u", ByteArray(0)).entries)
    }
}
