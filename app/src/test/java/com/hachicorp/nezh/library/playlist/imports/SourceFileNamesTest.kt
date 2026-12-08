package com.hachicorp.nezh.library.playlist.imports

import com.hachicorp.nezh.library.playlist.imports.SourceFile.Named
import com.hachicorp.nezh.library.playlist.imports.SourceFile.Unnamed
import org.junit.Assert.assertEquals
import org.junit.Test

/** The file name an imported entry names, taken from its reference as each format writes it. */
class SourceFileNamesTest {

    private fun unnamed(reason: UnavailableReason) = Unnamed(reason)

    // --- M3U references -------------------------------------------------------------------------------

    @Test
    fun anM3uPathGivesItsLastSegmentWhateverTheSystem() {
        assertEquals(Named("04 lovesong.mp3"), m3uSourceFile("/home/me/Music/04 lovesong.mp3"))
        assertEquals(Named("04 lovesong.mp3"), m3uSourceFile("C:\\Users\\me\\Música\\04 lovesong.mp3"))
        assertEquals(Named("04 lovesong.mp3"), m3uSourceFile("c:/Users/me/04 lovesong.mp3"))
        assertEquals(Named("04 lovesong.mp3"), m3uSourceFile("\\\\server\\share\\04 lovesong.mp3"))
        assertEquals(Named("04 lovesong.mp3"), m3uSourceFile("../Rock/04 lovesong.mp3"))
        assertEquals(Named("04 lovesong.mp3"), m3uSourceFile("04 lovesong.mp3"))
    }

    @Test
    fun anM3uPathIsNotPercentDecodedAndKeepsItsExactText() {
        assertEquals(Named("a%20b.mp3"), m3uSourceFile("/music/a%20b.mp3"))
        val nfd = "Cafe\u0301.mp3"
        assertEquals("not normalized here: the match key is", Named(nfd), m3uSourceFile("/music/$nfd"))
    }

    @Test
    fun anM3uReferenceWithoutAFileNameHasNone() {
        assertEquals(unnamed(UnavailableReason.EMPTY_LOCATION), m3uSourceFile(""))
        assertEquals(unnamed(UnavailableReason.EMPTY_LOCATION), m3uSourceFile("   "))
        assertEquals(unnamed(UnavailableReason.NO_FILE_NAME), m3uSourceFile("/music/Rock/"))
        assertEquals(unnamed(UnavailableReason.NO_FILE_NAME), m3uSourceFile("C:\\Music\\.."))
        assertEquals(unnamed(UnavailableReason.NO_FILE_NAME), m3uSourceFile("."))
    }

    @Test
    fun anyM3uSchemeButFileIsRemoteAndADriveLetterIsNotAScheme() {
        for (remote in listOf("http://host/a.mp3", "https://host/a.mp3", "HTTPS://host/a.mp3", "rtsp://host/live", "content://media/1", "ftp://h/a.mp3", "x-app:track/1")) {
            assertEquals(remote, unnamed(UnavailableReason.REMOTE_REFERENCE), m3uSourceFile(remote))
        }
        assertEquals(Named("song.flac"), m3uSourceFile("C:\\Music\\song.flac"))
        assertEquals(Named("song.flac"), m3uSourceFile("file:///C:/Music/song.flac"))
    }

    // --- file:// URIs (M3U and iTunes XML) -------------------------------------------------------------

    @Test
    fun aFileUriIsDecodedSegmentBySegmentAfterSplitting() {
        assertEquals(Named("04 lovesong.mp3"), itunesXmlSourceFile("file:///Users/me/Music/04%20lovesong.mp3"))
        assertEquals(Named("Café.mp3"), itunesXmlSourceFile("file://localhost/C:/Users/me/Caf%C3%A9.mp3"))
        assertEquals("%2F is not a separator", Named("AC/DC.mp3"), itunesXmlSourceFile("file:///Music/AC%2FDC.mp3"))
        assertEquals("+ is not a space", Named("a+b.mp3"), itunesXmlSourceFile("file:///Music/a+b.mp3"))
        assertEquals(Named("a.mp3"), itunesXmlSourceFile("FILE:///Music/a.mp3"))
        assertEquals(Named("a.mp3"), itunesXmlSourceFile("file:/Music/a.mp3"))
        assertEquals("query and fragment are not the name", Named("a.mp3"), itunesXmlSourceFile("file:///Music/a.mp3?x=1#y"))
        assertEquals(Named("100%.mp3"), m3uSourceFile("file:///Music/100%25.mp3"))
    }

    @Test
    fun aFileUriKeepsTheDecodedTextExactlyIncludingNfd() {
        assertEquals(Named("Cafe\u0301.mp3"), itunesXmlSourceFile("file:///Music/Cafe%CC%81.mp3"))
    }

    @Test
    fun aBadlyEncodedFileUriHasNoFileName() {
        assertEquals(unnamed(UnavailableReason.NO_FILE_NAME), itunesXmlSourceFile("file:///Music/a%ZZ.mp3"))
        assertEquals(unnamed(UnavailableReason.NO_FILE_NAME), itunesXmlSourceFile("file:///Music/a%2.mp3"))
        assertEquals("not UTF-8", unnamed(UnavailableReason.NO_FILE_NAME), itunesXmlSourceFile("file:///Music/a%FF.mp3"))
        assertEquals(unnamed(UnavailableReason.NO_FILE_NAME), itunesXmlSourceFile("file:///Music/"))
        assertEquals(unnamed(UnavailableReason.NO_FILE_NAME), itunesXmlSourceFile("file://localhost"))
    }

    @Test
    fun anItunesXmlLocationThatIsNotAFileIsRemote() {
        assertEquals(unnamed(UnavailableReason.REMOTE_REFERENCE), itunesXmlSourceFile("http://audio.example/stream"))
        assertEquals(unnamed(UnavailableReason.EMPTY_LOCATION), itunesXmlSourceFile(""))
    }

    // --- iTunes TXT/TSV locations ---------------------------------------------------------------------

    @Test
    fun anHfsLocationGivesTheTextAfterItsLastColon() {
        assertEquals(Named("04 lovesong.mp3"), itunesTextSourceFile("Macintosh HD:Users:me:Music:iTunes:04 lovesong.mp3"))
        assertEquals("a / is part of an HFS name", Named("AC/DC.mp3"), itunesTextSourceFile("Macintosh HD:Music:AC/DC.mp3"))
        assertEquals(unnamed(UnavailableReason.NO_FILE_NAME), itunesTextSourceFile("Macintosh HD:Music:"))
    }

    @Test
    fun aWindowsLocationGivesItsLastSegment() {
        assertEquals(Named("04 lovesong.mp3"), itunesTextSourceFile("C:\\Users\\me\\Music\\iTunes\\04 lovesong.mp3"))
        assertEquals(Named("04 lovesong.mp3"), itunesTextSourceFile("\\\\server\\share\\04 lovesong.mp3"))
    }

    @Test
    fun anEmptyItunesTextLocationIsReportedAsEmpty() {
        assertEquals(unnamed(UnavailableReason.EMPTY_LOCATION), itunesTextSourceFile(""))
        assertEquals(unnamed(UnavailableReason.EMPTY_LOCATION), itunesTextSourceFile("  "))
    }
}
