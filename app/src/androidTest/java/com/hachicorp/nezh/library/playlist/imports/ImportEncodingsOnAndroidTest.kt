package com.hachicorp.nezh.library.playlist.imports

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.library.playlist.imports.SourceFile.Named
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The text encodings of playlist files with Android's own charsets (ICU), which may differ from the
 * JVM's that the unit tests use: Windows-1252 and its undefined bytes, UTF-16 with a BOM, strict UTF-8.
 */
@RunWith(AndroidJUnit4::class)
class ImportEncodingsOnAndroidTest {

    private fun names(name: String, bytes: ByteArray) =
        (parsePlaylistFile(name, bytes) as ParseResult.Parsed).playlist.entries.map { (it.file as? Named)?.fileName }

    private fun rejected(reason: ImportRejection) = ParseResult.Rejected(reason)

    @Test
    fun anM3uInWindows1252IsRead() {
        val bytes = "/música/canción – “ok” €.mp3\n".toByteArray(charset("windows-1252"))
        assertEquals(listOf("canción – “ok” €.mp3"), names("Mix.m3u", bytes))
    }

    @Test
    fun aByteWindows1252LeavesUndefinedRejectsTheM3u() {
        for (undefined in listOf(0x81, 0x8D, 0x8F, 0x90, 0x9D)) {
            val bytes = "/m/a".toByteArray() + undefined.toByte() + ".mp3\n".toByteArray()
            assertEquals(Integer.toHexString(undefined), rejected(ImportRejection.UNREADABLE_ENCODING), parsePlaylistFile("Mix.m3u", bytes))
        }
    }

    @Test
    fun invalidUtf8RejectsAnM3u8() {
        val bytes = "/m/a".toByteArray() + 0xC3.toByte() + ".mp3\n".toByteArray()
        assertEquals(rejected(ImportRejection.UNREADABLE_ENCODING), parsePlaylistFile("Mix.m3u8", bytes))
    }

    @Test
    fun anItunesTextInUtf16WithABomIsReadAndALoneSurrogateIsNot() {
        val text = "Nombre\tUbicación\nCanción\tMac:Música:canción ñ.mp3\n"
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        assertEquals(listOf("canción ñ.mp3"), names("Mix.txt", le))
        assertEquals(listOf("canción ñ.mp3"), names("Mix.txt", be))
        val lone = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0xD8.toByte())
        assertEquals(rejected(ImportRejection.UNREADABLE_ENCODING), parsePlaylistFile("Mix.txt", lone))
    }
}
