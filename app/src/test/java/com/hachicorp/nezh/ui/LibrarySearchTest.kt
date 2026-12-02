package com.hachicorp.nezh.ui

import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.Track
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySearchTest {

    private val folder = FolderKey("p", "Music")

    private fun track(title: String, artist: String? = null, album: String? = null, file: String = title) = Track(
        id = "id-$title-$artist-$file",
        documentUri = "content://p/$file",
        title = title,
        relativePath = "Carpeta con nombre/$file.mp3",
        folder = folder,
        fileTitle = file,
        artist = artist,
        album = album,
    )

    /** The library, in its order (as LibraryState.tracks). */
    private val library = listOf(
        track("Abbey Road Medley", artist = "The Beatles", album = "Abbey Road"),
        track("Canción del Mariachi", artist = "Antonio Banderas", album = "Desperado"),
        track("¿Dónde Estás Corazón?", artist = "Shakira", album = "Pies Descalzos"),
        track("Hyperballad", artist = "Björk", album = "Post"),
        track("Año Cero", artist = null, album = null, file = "01 - ano cero (demo)"),
        track("Señorita", artist = "Shawn Mendes, Camila Cabello", album = null),
        track("Пачка сигарет", artist = "Кино", album = "Звезда по имени Солнце"),
        track("夜に駆ける", artist = "YOASOBI", album = "THE BOOK"),
        track("Untitled", artist = null, album = null, file = "grabación_ensayo-2021"),
    )
    private val index = searchIndex(library)

    private fun titles(query: String) = search(index, query).map { library[it].title }

    @Test
    fun caseDoesNotMatter() {
        assertEquals(listOf("Abbey Road Medley"), titles("ABBEY road"))
        assertEquals(listOf("Abbey Road Medley"), titles("beatles"))
    }

    @Test
    fun accentsDiaeresisAndEnyeDoNotMatter() {
        assertEquals(listOf("Canción del Mariachi"), titles("cancion"))
        assertEquals("written with the accent too", listOf("Canción del Mariachi"), titles("CANCIÓN"))
        assertEquals(listOf("Hyperballad"), titles("bjork"))
        assertEquals(listOf("Hyperballad"), titles("Björk"))
        // The ñ folds to n (an accepted consequence: "ano" also finds "año").
        assertEquals(listOf("Año Cero"), titles("ano"))
        assertEquals(listOf("Señorita"), titles("senorita"))
        assertEquals(listOf("Señorita"), titles("señ"))
        assertEquals(listOf("¿Dónde Estás Corazón?"), titles("donde estas"))
    }

    @Test
    fun punctuationIsASeparator() {
        assertEquals(listOf("¿Dónde Estás Corazón?"), titles("corazón?"))
        assertEquals(listOf("¿Dónde Estás Corazón?"), titles("¿¡dónde!?"))
        assertEquals("parts of a file name", listOf("Untitled"), titles("grabacion ensayo 2021"))
        assertEquals(listOf("Untitled"), titles("ensayo-2021"))
        assertEquals("a query of signs only is no query", emptyList<String>(), titles("¿?¡! -"))
    }

    @Test
    fun otherScriptsAreKeptAsTheyAre() {
        assertEquals(listOf("Пачка сигарет"), titles("кино"))
        assertEquals("Cyrillic case folding", listOf("Пачка сигарет"), titles("ПАЧКА"))
        assertEquals(listOf("Пачка сигарет"), titles("солнце"))
        assertEquals(listOf("夜に駆ける"), titles("夜に"))
        // が (with a voiced mark) is not reduced to か: no aggressive transliteration.
        assertEquals(emptyList<String>(), titles("か"))
        assertEquals(listOf("夜に駆ける"), titles("駆ける"))
    }

    @Test
    fun everyWordMustMatchButEachMayMatchADifferentField() {
        assertEquals("title + artist", listOf("Abbey Road Medley"), titles("medley beatles"))
        assertEquals("album + artist", listOf("Canción del Mariachi"), titles("desperado banderas"))
        assertEquals("one word does not match", emptyList<String>(), titles("medley shakira"))
    }

    @Test
    fun partialWordsMatch() {
        assertEquals(listOf("Abbey Road Medley"), titles("abb ro"))
        assertEquals(listOf("Canción del Mariachi"), titles("ariac"))
        // In Abbey, in Cabello (an artist) and in grabación (a file name).
        assertEquals("several tracks", listOf("Abbey Road Medley", "Señorita", "Untitled"), titles("ab"))
    }

    @Test
    fun missingFieldsAreSimplyNotSearched() {
        assertEquals(listOf("Año Cero"), titles("demo"))
        assertEquals(listOf("Untitled"), titles("untitled"))
    }

    @Test
    fun folderPathsAreNotSearched() {
        assertEquals(emptyList<String>(), titles("carpeta"))
        assertEquals("nor the file extension", emptyList<String>(), titles("mp3"))
    }

    @Test
    fun aBlankQueryFindsNothing() {
        assertEquals(emptyList<String>(), titles(""))
        assertEquals(emptyList<String>(), titles("   "))
        assertEquals(emptyList<String>(), titles("\t\n"))
    }

    @Test
    fun resultsKeepTheLibrarysOrder() {
        // "a" is in nearly every track: the order is the library's, every time.
        val all = search(index, "a")
        assertEquals(all.sorted(), all)
        assertEquals(all, search(index, "a"))
        assertEquals(listOf("Abbey Road Medley", "Señorita", "Untitled"), titles("ab"))
    }

    /** isLatin stands for Character.UnicodeScript (API 24; the app supports 23): it must agree on every letter. */
    @Test
    fun isLatinAgreesWithUnicodeScriptsOnEveryLetter() {
        val disagree = (0..Character.MAX_CODE_POINT).filter { cp ->
            Character.isLetter(cp) && isLatin(cp) != (Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN)
        }
        assertEquals(emptyList<String>(), disagree.map { "U+%04X".format(it) })
    }
}
