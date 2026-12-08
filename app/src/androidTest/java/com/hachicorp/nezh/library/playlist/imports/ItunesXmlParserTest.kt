package com.hachicorp.nezh.library.playlist.imports

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.library.playlist.imports.SourceFile.Named
import com.hachicorp.nezh.library.playlist.imports.SourceFile.Unnamed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * iTunes XML (plist) with Android's own XML parser: a single playlist only, its items resolved
 * through the file's Tracks, and every unsafe construct (entities, internal DTD subsets, external DTDs)
 * refused without reading anything outside the file. Synthetic files: real iTunes exports (Windows and
 * macOS) are still to be checked.
 */
@RunWith(AndroidJUnit4::class)
class ItunesXmlParserTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun parse(xml: String, name: String = "Export.xml") = parsePlaylistFile(name, xml.toByteArray(Charsets.UTF_8))
    private fun playlist(xml: String) = (parse(xml) as ParseResult.Parsed).playlist
    private fun rejected(reason: ImportRejection) = ParseResult.Rejected(reason)

    private val doctype = """<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">"""

    private fun track(id: Int, name: String?, location: String?, artist: String? = "Artista", album: String? = "Álbum") = buildString {
        append("<key>$id</key><dict><key>Track ID</key><integer>$id</integer>")
        name?.let { append("<key>Name</key><string>$it</string>") }
        artist?.let { append("<key>Artist</key><string>$it</string>") }
        album?.let { append("<key>Album</key><string>$it</string>") }
        append("<key>Total Time</key><integer>215000</integer><key>Loved</key><true/>")
        location?.let { append("<key>Location</key><string>$it</string>") }
        append("</dict>")
    }

    private fun playlistDict(name: String?, items: List<Int?>?, extra: String = "") = buildString {
        append("<dict>")
        name?.let { append("<key>Name</key><string>$it</string>") }
        append("<key>Playlist ID</key><integer>99</integer><key>Playlist Persistent ID</key><string>0A1B</string>")
        append(extra)
        items?.let { ids ->
            append("<key>Playlist Items</key><array>")
            ids.forEach { id -> append(if (id == null) "<dict><key>Other</key><string>x</string></dict>" else "<dict><key>Track ID</key><integer>$id</integer></dict>") }
            append("</array>")
        }
        append("</dict>")
    }

    private fun export(tracks: String, playlists: String, prolog: String = """<?xml version="1.0" encoding="UTF-8"?>
$doctype""") = """$prolog
<plist version="1.0">
<dict>
	<key>Major Version</key><integer>1</integer>
	<key>Date</key><date>2026-12-01T10:00:00Z</date>
	<key>Application Version</key><string>12.13</string>
	<key>Music Folder</key><string>file:///Users/me/Music/iTunes/iTunes%20Media/</string>
	<key>Tracks</key>
	<dict>
$tracks
	</dict>
	<key>Playlists</key>
	<array>
$playlists
	</array>
</dict>
</plist>
"""

    private val tracks = track(10, "Creep", "file:///Users/me/Music/02%20Creep.mp3") +
        track(11, "Caf&#233; &amp; t&#xE9;", "file://localhost/C:/Users/me/Music/Caf%C3%A9.m4a") +
        track(12, "No file", null) +
        track(13, "Stream", "http://radio.example/live")

    @Test
    fun aSinglePlaylistGivesItsNameAndItsItemsInOrderWithRepeats() {
        val parsed = playlist(export(tracks, playlistDict("Viaje &amp; más", listOf(11, 10, 11))))
        assertEquals("Viaje & más", parsed.name)
        assertEquals(listOf(Named("Café.m4a"), Named("02 Creep.mp3"), Named("Café.m4a")), parsed.entries.map { it.file })
        assertEquals(listOf("Café & té", "Creep", "Café & té"), parsed.entries.map { it.title })
        assertEquals(listOf("Artista", "Álbum"), parsed.entries.first().let { listOf(it.artist, it.album) })
        assertEquals("file://localhost/C:/Users/me/Music/Caf%C3%A9.m4a", parsed.entries.first().location)
        assertTrue("its Name, Artist and Album are tags: matching by tags may use them", parsed.hasTags)
    }

    @Test
    fun itemsThatCannotBeResolvedStayAsUnavailableEntries() {
        val parsed = playlist(export(tracks, playlistDict("Mix", listOf(null, 404, 12, 13, 10))))
        assertEquals(
            listOf(
                Unnamed(UnavailableReason.TRACK_ID_MISSING),
                Unnamed(UnavailableReason.TRACK_ID_UNKNOWN),
                Unnamed(UnavailableReason.NO_LOCATION),
                Unnamed(UnavailableReason.REMOTE_REFERENCE),
                Named("02 Creep.mp3"),
            ),
            parsed.entries.map { it.file },
        )
        assertEquals("a track's name is kept even without a location", listOf(null, null, "No file", "Stream", "Creep"), parsed.entries.map { it.title })
    }

    @Test
    fun withoutPlaylistItemsThePlaylistIsEmpty() {
        assertEquals(emptyList<ImportedEntry>(), playlist(export(tracks, playlistDict("Empty", null))).entries)
        assertEquals(emptyList<ImportedEntry>(), playlist(export("", playlistDict("Empty", emptyList()))).entries)
    }

    @Test
    fun withoutANameTheFileNameIsProposed() {
        assertEquals("Export", playlist(export(tracks, playlistDict(null, listOf(10)))).name)
        assertEquals("Export", playlist(export(tracks, playlistDict("   ", listOf(10)))).name)
    }

    @Test
    fun theExtensionPlistIsAccepted() {
        assertEquals(1, (parse(export(tracks, playlistDict("Mix", listOf(10))), "Mix.PLIST") as ParseResult.Parsed).playlist.entries.size)
    }

    @Test
    fun moreThanOnePlaylistOrNoneIsRejected() {
        val two = playlistDict("A", listOf(10)) + playlistDict("B", listOf(11))
        assertEquals(rejected(ImportRejection.NOT_A_SINGLE_PLAYLIST), parse(export(tracks, two)))
        assertEquals(rejected(ImportRejection.NOT_A_SINGLE_PLAYLIST), parse(export(tracks, "")))
    }

    @Test
    fun aLibraryASmartPlaylistAndAFolderAreRejected() {
        for (extra in listOf(
            "<key>Master</key><true/>",
            "<key>Smart Info</key><data>AQEAAwAAAAI=</data>",
            "<key>Smart Criteria</key><data>U0xzdAABAAE=</data>",
            "<key>Folder</key><true/>",
            "<key>Distinguished Kind</key><integer>4</integer>",
        )) {
            assertEquals(extra, rejected(ImportRejection.NOT_A_SINGLE_PLAYLIST), parse(export(tracks, playlistDict("Library", listOf(10), extra))))
        }
    }

    @Test
    fun aFileThatIsNotAnItunesPlaylistExportIsNotRecognized() {
        assertEquals(rejected(ImportRejection.UNSUPPORTED_FORMAT), parse("""<?xml version="1.0"?><plist version="1.0"><dict><key>Tracks</key><dict/></dict></plist>"""))
        assertEquals(rejected(ImportRejection.UNSUPPORTED_FORMAT), parse("""<?xml version="1.0"?><plist version="1.0"><array/></plist>"""))
        assertEquals(rejected(ImportRejection.UNSUPPORTED_FORMAT), parse("""<?xml version="1.0"?><rss><channel/></rss>"""))
    }

    @Test
    fun malformedXmlOrValuesOfTheWrongTypeAreRejected() {
        val good = export(tracks, playlistDict("Mix", listOf(10)))
        assertEquals(rejected(ImportRejection.MALFORMED), parse(good.replace("</plist>", "")))
        assertEquals(rejected(ImportRejection.MALFORMED), parse(good.replace("<key>Name</key><string>Creep</string>", "<key>Name</key><string>Creep")))
        assertEquals(rejected(ImportRejection.MALFORMED), parse(good.replace("<integer>10</integer></dict></array>", "<integer>ten</integer></dict></array>")))
        assertEquals(rejected(ImportRejection.MALFORMED), parse(good.replace("<key>Playlists</key>", "<key>Playlists</key><string>x</string><key>Other</key>")))
        assertEquals(rejected(ImportRejection.MALFORMED), parse(good + "<plist/>"))
        assertEquals(rejected(ImportRejection.MALFORMED), parse("not xml at all"))
    }

    /** Android's parser would drop it silently, turning the name into another file's. */
    @Test
    fun anUndeclaredEntityIsMalformedNeverDropped() {
        val xml = export(track(10, "Song", "file:///Music/a&b;.mp3"), playlistDict("Mix", listOf(10)))
        assertEquals(rejected(ImportRejection.MALFORMED), parse(xml))
        assertEquals(rejected(ImportRejection.MALFORMED), parse(export(tracks, playlistDict("Rock & Roll", listOf(10)))))
    }

    @Test
    fun anXmlFileThatIsNotUtf8IsRejected() {
        val latin = export(tracks, playlistDict("Canción", listOf(10)), """<?xml version="1.0" encoding="ISO-8859-1"?>""")
        assertEquals(rejected(ImportRejection.UNREADABLE_ENCODING), parsePlaylistFile("Export.xml", latin.toByteArray(Charsets.ISO_8859_1)))
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + export(tracks, playlistDict("Mix", listOf(10))).toByteArray(Charsets.UTF_16LE)
        assertEquals(rejected(ImportRejection.UNREADABLE_ENCODING), parsePlaylistFile("Export.xml", utf16))
    }

    @Test
    fun twentyThousandItemsAreReadAndOneMoreRejectsTheFile() {
        val limit = List(20_000) { 10 }
        assertEquals(20_000, playlist(export(tracks, playlistDict("Big", limit))).entries.size)
        assertEquals(rejected(ImportRejection.TOO_MANY_ENTRIES), parse(export(tracks, playlistDict("Big", limit + 10))))
    }

    // --- Safety ---------------------------------------------------------------------------------------

    private fun secretFile(): File = File(context.cacheDir, "xxe-secret.txt").apply { writeText("TOP-SECRET") }

    @Test
    fun anExternalEntityIsRejectedAndTheFileItNamesIsNotRead() {
        val secret = secretFile()
        val xml = export(
            track(10, "&leak;", "file:///Users/me/Music/a.mp3"),
            playlistDict("&leak;", listOf(10)),
            """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist [ <!ENTITY leak SYSTEM "file://${secret.absolutePath}"> ]>""",
        )
        val result = parse(xml)
        assertEquals(rejected(ImportRejection.UNSAFE_XML), result)
        assertFalse("TOP-SECRET" in result.toString())
    }

    @Test
    fun internalEntitiesAndEntityExpansionAreRejected() {
        val laughs = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
            append("<!DOCTYPE plist [\n<!ENTITY lol0 \"lol\">\n")
            for (i in 1..9) append("<!ENTITY lol$i \"${"&lol${i - 1};".repeat(10)}\">\n")
            append("]>")
        }
        assertEquals(rejected(ImportRejection.UNSAFE_XML), parse(export(tracks, playlistDict("&lol9;", listOf(10)), laughs)))
        val parameter = """<?xml version="1.0"?>
<!DOCTYPE plist [ <!ENTITY % p SYSTEM "http://127.0.0.1/evil.dtd"> %p; ]>"""
        assertEquals(rejected(ImportRejection.UNSAFE_XML), parse(export(tracks, playlistDict("Mix", listOf(10)), parameter)))
    }

    @Test
    fun anyInternalDtdSubsetIsRejected() {
        val subset = """<?xml version="1.0"?>
<!DOCTYPE plist [ <!ATTLIST plist version CDATA "1.0"> ]>"""
        assertEquals(rejected(ImportRejection.UNSAFE_XML), parse(export(tracks, playlistDict("Mix", listOf(10)), subset)))
        // A '>' inside a quoted identifier does not end the DOCTYPE: the subset after it is still found.
        val quoted = """<?xml version="1.0"?>
<!DOCTYPE plist SYSTEM "a>b.dtd" [ <!ATTLIST plist version CDATA "1.0"> ]>"""
        assertEquals(rejected(ImportRejection.UNSAFE_XML), parse(export(tracks, playlistDict("Mix", listOf(10)), quoted)))
    }

    /** An external DTD is never read: an entity it would define stays unknown, so the file is malformed. */
    @Test
    fun anExternalDtdIsNotRead() {
        val secret = secretFile()
        val dtd = File(context.cacheDir, "xxe.dtd").apply { writeText("<!ENTITY leak SYSTEM \"file://${secret.absolutePath}\">") }
        val xml = export(
            tracks,
            playlistDict("&leak;", listOf(10)),
            """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist SYSTEM "file://${dtd.absolutePath}">""",
        )
        val result = parse(xml)
        assertEquals(rejected(ImportRejection.MALFORMED), result)
        assertFalse("TOP-SECRET" in result.toString())
    }

    @Test
    fun appleDoctypeAloneIsFineAndNothingIsFetched() {
        // The DTD URL is remote; the parser does not read it (Nezh also has no INTERNET permission).
        assertEquals("Mix", playlist(export(tracks, playlistDict("Mix", listOf(10)))).name)
    }
}
