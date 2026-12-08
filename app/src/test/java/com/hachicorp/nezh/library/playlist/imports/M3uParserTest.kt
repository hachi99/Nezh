package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.playlist.imports.SourceFile.Named
import com.hachicorp.nezh.library.playlist.imports.SourceFile.Unnamed
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * M3U and M3U8: their encodings, lines, comments, #EXTINF titles, repeated entries, HLS and remote
 * references, and the entry limit. Synthetic files: no real player's export has been checked yet.
 */
class M3uParserTest {

    private fun parse(bytes: ByteArray, name: String = "Mix.m3u") = parsePlaylistFile(name, bytes)
    private fun entries(text: String, name: String = "Mix.m3u") = entries(text.toByteArray(Charsets.UTF_8), name)
    private fun entries(bytes: ByteArray, name: String = "Mix.m3u") = (parse(bytes, name) as ParseResult.Parsed).playlist.entries
    private fun names(entries: List<ImportedEntry>) = entries.map { (it.file as? Named)?.fileName }
    private fun rejected(reason: ImportRejection) = ParseResult.Rejected(reason)

    private val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    @Test
    fun aPlainListOfPathsNeedsNoHeader() {
        assertEquals(listOf("a.mp3", "b.flac"), names(entries("/music/a.mp3\nC:\\Music\\b.flac\n")))
    }

    @Test
    fun theExtendedFormKeepsEachExtinfTitleForTheNextEntryOnly() {
        val text = """
            #EXTM3U
            #EXTINF:215,Radiohead - Creep
            /music/creep.mp3
            /music/untitled.mp3
            #EXTINF:-1 tvg-name="a, b" group-title="x",Title, with comma
            /music/c.mp3
        """.trimIndent()
        val parsed = entries(text)
        assertEquals(listOf("creep.mp3", "untitled.mp3", "c.mp3"), names(parsed))
        assertEquals("not split into artist and title", listOf("Radiohead - Creep", null, "Title, with comma"), parsed.map { it.title })
        assertEquals("#EXTINF never gives an artist", listOf(null, null, null), parsed.map { it.artist })
    }

    @Test
    fun anExtinfWithoutATitleGivesNone() {
        assertEquals(listOf(null, null), entries("#EXTINF:100\n/a.mp3\n#EXTINF:100,   \n/b.mp3\n").map { it.title })
    }

    @Test
    fun commentsBlankLinesAndOtherDirectivesAreIgnored() {
        val text = "#EXTM3U\n\n# a comment\n#EXTART:Somebody\n#PLAYLIST:Name\n   \n/a.mp3\n\n"
        val parsed = entries(text)
        assertEquals(listOf("a.mp3"), names(parsed))
        assertEquals("#EXTART is ignored", null, parsed.single().artist)
    }

    @Test
    fun crLfAndCrLineEndingsAllWork() {
        for (eol in listOf("\n", "\r\n", "\r")) {
            assertEquals(eol.toList().toString(), listOf("a.mp3", "b.mp3"), names(entries("#EXTM3U${eol}/a.mp3${eol}/b.mp3$eol")))
        }
    }

    @Test
    fun repeatedEntriesStayInTheirOrder() {
        assertEquals(listOf("b.mp3", "a.mp3", "b.mp3", "b.mp3"), names(entries("/b.mp3\n/a.mp3\n/b.mp3\n/b.mp3\n")))
    }

    @Test
    fun eachEntryKeepsItsLocationAsWritten() {
        val parsed = entries("  /music/a b.mp3  \nhttp://radio.example/live\n")
        assertEquals(listOf("/music/a b.mp3", "http://radio.example/live"), parsed.map { it.location })
        assertEquals(Unnamed(UnavailableReason.REMOTE_REFERENCE), parsed[1].file)
    }

    @Test
    fun anyHlsDirectiveRejectsTheWholeFile() {
        assertEquals(rejected(ImportRejection.HLS_PLAYLIST), parse("#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg1.ts\n".toByteArray()))
        assertEquals(rejected(ImportRejection.HLS_PLAYLIST), parse("/a.mp3\n#ext-x-endlist\n".toByteArray(), "Mix.m3u8"))
    }

    @Test
    fun utf8WithOrWithoutABomIsRead() {
        val text = "/música/canción ñ.mp3\n"
        assertEquals(listOf("canción ñ.mp3"), names(entries(text, "Mix.m3u8")))
        assertEquals(listOf("canción ñ.mp3"), names(entries(utf8Bom + text.toByteArray(), "Mix.m3u8")))
        assertEquals(listOf("canción ñ.mp3"), names(entries(utf8Bom + text.toByteArray(), "Mix.m3u")))
    }

    @Test
    fun anM3u8ThatIsNotUtf8IsRejected() {
        val latin = "/música/canción.mp3\n".toByteArray(charset("windows-1252"))
        assertEquals(rejected(ImportRejection.UNREADABLE_ENCODING), parse(latin, "Mix.m3u8"))
    }

    @Test
    fun anM3uThatIsNotUtf8IsReadAsWindows1252() {
        val latin = "/música/canción – “ok”.mp3\n".toByteArray(charset("windows-1252"))
        assertEquals(listOf("canción – “ok”.mp3"), names(entries(latin)))
    }

    @Test
    fun anM3uWithAByteWindows1252LeavesUndefinedIsRejected() {
        for (undefined in listOf(0x81, 0x8D, 0x8F, 0x90, 0x9D)) {
            val bytes = "/m/a".toByteArray() + undefined.toByte() + ".mp3\n".toByteArray()
            assertEquals(Integer.toHexString(undefined), rejected(ImportRejection.UNREADABLE_ENCODING), parse(bytes))
        }
    }

    @Test
    fun utf16AndNulBytesAreRejectedInBothFormats() {
        val utf16le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "/a.mp3\n".toByteArray(Charsets.UTF_16LE)
        val utf16be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "/a.mp3\n".toByteArray(Charsets.UTF_16BE)
        val noBom = "/a.mp3\n".toByteArray(Charsets.UTF_16LE)
        for (name in listOf("Mix.m3u", "Mix.m3u8")) {
            for (bytes in listOf(utf16le, utf16be, noBom, "/a\u0000.mp3\n".toByteArray())) {
                assertEquals(name, rejected(ImportRejection.UNREADABLE_ENCODING), parse(bytes, name))
            }
        }
    }

    @Test
    fun twentyThousandEntriesAreReadAndOneMoreRejectsTheFile() {
        val limit = buildString { repeat(20_000) { append("/m/a.mp3\n") } }
        assertEquals(MAX_IMPORT_ENTRIES, 20_000)
        assertEquals(20_000, entries(limit).size)
        assertEquals(rejected(ImportRejection.TOO_MANY_ENTRIES), parse((limit + "/m/a.mp3\n").toByteArray()))
    }
}
