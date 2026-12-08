package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.playlist.imports.SourceFile.Named
import com.hachicorp.nezh.library.playlist.imports.SourceFile.Unnamed
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * iTunes TXT/TSV: columns found by their header (Spanish or English), encodings, line endings, empty
 * locations and malformed rows. Synthetic files: real iTunes exports (Windows and macOS) are still to
 * be checked.
 */
class ItunesTextParserTest {

    private fun parse(text: String, name: String = "Mix.txt") = parsePlaylistFile(name, text.toByteArray(Charsets.UTF_8))
    private fun entries(text: String) = (parse(text) as ParseResult.Parsed).playlist.entries
    private fun entries(bytes: ByteArray) = (parsePlaylistFile("Mix.txt", bytes) as ParseResult.Parsed).playlist.entries
    private fun names(entries: List<ImportedEntry>) = entries.map { (it.file as? Named)?.fileName }
    private fun rejected(reason: ImportRejection) = ParseResult.Rejected(reason)

    private val spanish = listOf(
        "Nombre\tArtista\tCompositor\tÁlbum\tGrupo\tObra\tGénero\tTamaño\tUbicación",
        "Creep\tRadiohead\t\tPablo Honey\t\t\tRock\t1234\tMacintosh HD:Users:me:Music:02 Creep.mp3",
        "Untitled\t\t\t\t\t\t\t\t",
        "Creep\tRadiohead\t\tPablo Honey\t\t\tRock\t1234\tMacintosh HD:Users:me:Music:02 Creep.mp3",
    )

    @Test
    fun columnsAreFoundByTheirSpanishHeaderAndOtherColumnsIgnored() {
        val parsed = entries(spanish.joinToString("\r") + "\r")
        assertEquals(listOf("02 Creep.mp3", null, "02 Creep.mp3"), names(parsed))
        assertEquals(listOf("Creep", "Untitled", "Creep"), parsed.map { it.title })
        assertEquals(listOf("Radiohead", null, "Radiohead"), parsed.map { it.artist })
        assertEquals(listOf("Pablo Honey", null, "Pablo Honey"), parsed.map { it.album })
        assertEquals("an empty location is kept as unavailable", Unnamed(UnavailableReason.EMPTY_LOCATION), parsed[1].file)
        assertEquals(listOf("Macintosh HD:Users:me:Music:02 Creep.mp3", null, "Macintosh HD:Users:me:Music:02 Creep.mp3"), parsed.map { it.location })
    }

    @Test
    fun englishHeadersInAnyOrderWindowsLocations() {
        val text = "Location\tTime\tAlbum\tName\tArtist\nC:\\Users\\me\\Music\\01 Song.m4a\t200\tAlb\tSong\tArt\n"
        val parsed = entries(text).single()
        assertEquals(Named("01 Song.m4a"), parsed.file)
        assertEquals(listOf("Song", "Art", "Alb"), listOf(parsed.title, parsed.artist, parsed.album))
    }

    @Test
    fun headersAreMatchedAfterTrimmingNfcAndIgnoringCase() {
        val nfd = "Ubicación"
        val text = " NOMBRE \t$nfd \tálbum\nA\tMac:a.mp3\tB\n"
        val parsed = entries(text).single()
        assertEquals(Named("a.mp3"), parsed.file)
        assertEquals(listOf("A", "B"), listOf(parsed.title, parsed.album))
    }

    @Test
    fun onlyTheLocationColumnIsRequired() {
        val parsed = entries("Ubicación\nMac:Music:a.mp3\n").single()
        assertEquals(Named("a.mp3"), parsed.file)
        assertEquals(listOf(null, null, null), listOf(parsed.title, parsed.artist, parsed.album))
    }

    @Test
    fun withoutALocationColumnTheStructureIsNotRecognized() {
        assertEquals(rejected(ImportRejection.UNSUPPORTED_FORMAT), parse("Nombre\tArtista\nCreep\tRadiohead\n"))
        assertEquals(rejected(ImportRejection.UNSUPPORTED_FORMAT), parse("/music/a.mp3\n/music/b.mp3\n"))
        assertEquals(rejected(ImportRejection.UNSUPPORTED_FORMAT), parse(""))
    }

    @Test
    fun aRowWithMoreOrFewerFieldsThanTheHeaderIsMalformed() {
        assertEquals(rejected(ImportRejection.MALFORMED), parse("Nombre\tUbicación\nA\tMac:a.mp3\textra\n"))
        assertEquals(rejected(ImportRejection.MALFORMED), parse("Nombre\tUbicación\nA\n"))
    }

    @Test
    fun aKnownHeaderTwiceIsMalformed() {
        assertEquals(rejected(ImportRejection.MALFORMED), parse("Ubicación\tLocation\nMac:a.mp3\tMac:b.mp3\n"))
    }

    @Test
    fun quotesAreOrdinaryText() {
        assertEquals(listOf("\"Hey\" Jude"), entries("Nombre\tUbicación\n\"Hey\" Jude\tMac:a.mp3\n").map { it.title })
    }

    @Test
    fun lfCrLfAndCrLineEndingsAllWork() {
        for (eol in listOf("\n", "\r\n", "\r")) {
            assertEquals(listOf("a.mp3", "b.mp3"), names(entries("Ubicación${eol}Mac:a.mp3${eol}Mac:b.mp3$eol")))
        }
    }

    @Test
    fun utf8AndUtf16WithABomAreRead() {
        val text = spanish.joinToString("\r\n")
        val expected = listOf("02 Creep.mp3", null, "02 Creep.mp3")
        assertEquals(expected, names(entries(text.toByteArray(Charsets.UTF_8))))
        assertEquals(expected, names(entries(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8))))
        assertEquals(expected, names(entries(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE))))
        assertEquals(expected, names(entries(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE))))
    }

    @Test
    fun anythingElseIsAnUnreadableEncoding() {
        val text = "Ubicación\nMac:canción.mp3\n"
        for (bytes in listOf(
            text.toByteArray(charset("windows-1252")),
            text.toByteArray(Charsets.UTF_16LE),
            byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0xD8.toByte()), // a lone surrogate
        )) {
            assertEquals(rejected(ImportRejection.UNREADABLE_ENCODING), parsePlaylistFile("Mix.txt", bytes))
        }
    }

    @Test
    fun aHeaderAloneIsAnEmptyPlaylistAndTwentyThousandOneRowsAreTooMany() {
        assertEquals(emptyList<ImportedEntry>(), entries("Ubicación\n"))
        val rows = buildString { append("Ubicación\n"); repeat(20_000) { append("Mac:a.mp3\n") } }
        assertEquals(20_000, entries(rows).size)
        assertEquals(rejected(ImportRejection.TOO_MANY_ENTRIES), parse(rows + "Mac:a.mp3\n"))
    }
}
