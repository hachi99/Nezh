package com.hachicorp.nezh.library

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** The platform metadata reader on the format fixtures (tools/fixtures). */
@RunWith(AndroidJUnit4::class)
class MetadataReaderTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val reader = PlatformMetadataReader(instrumentation.targetContext)
    private val dir = File(instrumentation.targetContext.cacheDir, "metadata-fixtures").apply { mkdirs() }

    private fun fixture(name: String): Uri {
        val file = File(dir, name)
        instrumentation.context.assets.open("formats/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(file)
    }

    @Test
    fun readsTagsDurationAndEmbeddedCover() {
        val m = reader.read(fixture("mp3_cbr_tagged.mp3"))!!
        assertEquals("Título de prueba", m.title)
        assertEquals("Artista de prueba", m.artist)
        assertEquals("Álbum de prueba", m.album)
        assertTrue("duration ${m.durationMs}", abs(m.durationMs!! - 20_010) < 500)
        assertNotNull(m.picture)
    }

    @Test
    fun readsFlacVorbisComments() {
        val m = reader.read(fixture("flac_tagged.flac"))!!
        assertEquals("Título FLAC", m.title)
        assertEquals("Artista FLAC", m.artist)
    }

    @Test
    fun fileWithoutTagsIsReadableWithNullTags() {
        val m = reader.read(fixture("mp3_cbr_untagged.mp3"))!!
        assertNull(m.title)
        assertNull(m.artist)
        assertNull(m.picture)
    }

    @Test
    fun corruptFileReturnsNullInsteadOfThrowing() {
        val m = reader.read(fixture("corrupt.mp3"))
        // Either unreadable (null) or readable without tags; it must never throw.
        if (m != null) assertNull(m.title)
    }

    private fun tagFixture(name: String, folder: String = "tags"): Uri {
        val file = File(dir, name)
        instrumentation.context.assets.open("$folder/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(file)
    }

    /** The collection fields of tools/fixtures/make_tag_fixtures.py, per format (see TagFormatMatrixTest). */
    private fun assertCollectionFields(name: String, year: Int) {
        val m = reader.read(tagFixture(name))!!
        assertEquals(name, "Canción de prueba", m.title)
        assertEquals("$name: the track's artist, not replaced", "Intérprete Invitado", m.artist)
        assertEquals(name, "Artista del Álbum", m.albumArtist)
        assertEquals(name, "Álbum de prueba", m.album)
        assertEquals("$name: the whole field, not split", "Rock; Pop/Indie", m.genre)
        assertEquals(name, year, m.year)
        assertEquals(name, 3, m.trackNumber)
        assertEquals(name, 1, m.discNumber)
    }

    @Test
    fun mp3Id3v23CollectionFields() = assertCollectionFields("mp3_id3v23_full.mp3", 1999)

    /** The platform gives no year for ID3v2.4's TDRC: Nezh's ID3 reader does. */
    @Test
    fun mp3Id3v24CollectionFields() = assertCollectionFields("mp3_id3v24_full.mp3", 2001)

    @Test
    fun flacCollectionFields() = assertCollectionFields("flac_full.flac", 1999)

    /** The M4A's year is its ©day, not the file's creation time (which Android also reports, as DATE). */
    @Test
    fun m4aCollectionFields() = assertCollectionFields("m4a_full.m4a", 1999)

    @Test
    fun anM4aWithoutYearHasNoYear() {
        // Its creation time is unset (1904): Android reports DATE 19040101T000000.000Z.
        assertNull(reader.read(tagFixture("latin_accents_ilst.m4a", "unicode"))!!.year)
    }

    /** As stored: "(17)" (an ID3v1 genre number) is not translated. */
    @Test
    fun aNumericId3GenreIsKeptAsStored() {
        assertEquals("(17)", reader.read(tagFixture("mp3_id3v23_numeric_genre.mp3"))!!.genre)
    }

    /** Two GENRE comments: Android gives one of them (measured: the last); Nezh adds none. */
    @Test
    fun flacWithTwoGenreCommentsHasOneGenre() {
        assertEquals("Blues", reader.read(tagFixture("flac_two_genres.flac"))!!.genre)
    }

    /** Android reads no RIFF INFO tags: a WAV has only its file name. */
    @Test
    fun wavInfoTagsAreNotRead() {
        val m = reader.read(tagFixture("wav_info.wav"))!!
        assertNull(m.title)
        assertNull(m.artist)
        assertNull(m.genre)
        assertNull(m.year)
    }

    @Test
    fun readCost() {
        val uri = fixture("mp3_cbr_tagged.mp3")
        reader.read(uri) // warm-up
        val runs = 30
        val start = SystemClock.elapsedRealtime()
        repeat(runs) { reader.read(uri) }
        Log.i("NezhPerfBench", "metadata read (tagged MP3 + cover, file URI): ${(SystemClock.elapsedRealtime() - start) / runs.toDouble()} ms/file")
    }
}
