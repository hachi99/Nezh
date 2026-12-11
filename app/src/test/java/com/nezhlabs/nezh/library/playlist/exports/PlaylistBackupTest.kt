package com.nezhlabs.nezh.library.playlist.exports

import com.nezhlabs.nezh.library.db.PlaylistEntity
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class PlaylistBackupTest {

    private val ext = "com.android.externalstorage.documents"

    private fun entry(id: String, trackId: String?, title: String = "T$id", sourceFileName: String? = null) =
        PlaylistEntryEntity(id, "p", 1024L * id.length, trackId, title, "Ar", null, "Ow", 7, sourceFileName)

    /** The backup's ZIP entries, in their order: name to bytes. */
    private fun backup(data: PlaylistExportData, exportedAt: Long = 99): List<Pair<String, ByteArray>> {
        val out = ByteArrayOutputStream()
        writeBackup(data, exportedAt, out)
        val files = ArrayList<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) {
                val next = zip.nextEntry ?: break
                files += next.name to zip.readBytes()
            }
        }
        return files
    }

    @Test
    fun anEmptyPlaylistWithoutCoverIsTheManifestAlone() {
        val files = backup(PlaylistExportData(PlaylistEntity("id-1", "Vacía", 0, createdAt = 5), emptyList(), emptyMap(), cover = null))
        assertEquals(listOf("manifest.json"), files.map { it.first })
        assertEquals(
            """
            {
              "format": "nezh-playlist-backup",
              "formatVersion": 1,
              "exportedAt": 99,
              "playlist": {
                "id": "id-1",
                "name": "Vacía",
                "description": null,
                "createdAt": 5,
                "cover": null
              },
              "entryCount": 0,
              "entries": []
            }

            """.trimIndent(),
            files.single().second.toString(Charsets.UTF_8),
        )
    }

    @Test
    fun entriesKeepTheirOrderDuplicatesNullIdsAndWhatRoomKnows() {
        val a = "$ext::primary:Music/a.mp3"
        val data = PlaylistExportData(
            PlaylistEntity("p", "Mía", 3, createdAt = 1, description = "Línea 1\nLínea \"2\""),
            listOf(entry("2", a), entry("1", null, sourceFileName = "x.flac"), entry("3", a), entry("4", "cloud::gone")),
            mapOf(a to StoredFile("a.mp3", 1000)),
            cover = null,
        )
        val manifest = backup(data).single().second.toString(Charsets.UTF_8)
        assertTrue(manifest, "\"description\": \"Línea 1\\nLínea \\\"2\\\"\"," in manifest)
        assertTrue("\"entryCount\": 4," in manifest)
        val rows = manifest.lines().filter { it.trimStart().startsWith("{ \"entryId\"") }
        assertEquals(
            listOf(
                """    { "entryId": "2", "trackId": "$a", "addedAt": 7, "titleSnapshot": "T2", "artistSnapshot": "Ar", "albumSnapshot": null, "albumOwnerSnapshot": "Ow", "sourceFileName": null, "fileName": "a.mp3" },""",
                """    { "entryId": "1", "trackId": null, "addedAt": 7, "titleSnapshot": "T1", "artistSnapshot": "Ar", "albumSnapshot": null, "albumOwnerSnapshot": "Ow", "sourceFileName": "x.flac", "fileName": null },""",
                """    { "entryId": "3", "trackId": "$a", "addedAt": 7, "titleSnapshot": "T3", "artistSnapshot": "Ar", "albumSnapshot": null, "albumOwnerSnapshot": "Ow", "sourceFileName": null, "fileName": "a.mp3" },""",
                """    { "entryId": "4", "trackId": "cloud::gone", "addedAt": 7, "titleSnapshot": "T4", "artistSnapshot": "Ar", "albumSnapshot": null, "albumOwnerSnapshot": "Ow", "sourceFileName": null, "fileName": null }""",
            ),
            rows,
        )
        assertTrue("no Room positions", "position" !in manifest)
    }

    @Test
    fun theCoverTravelsByteForByteWithItsHashAndSize() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        val files = backup(PlaylistExportData(PlaylistEntity("p", "C", 0, createdAt = 1, coverFile = "h.jpg"), emptyList(), emptyMap(), jpeg))
        assertEquals(listOf("manifest.json", "cover.jpg"), files.map { it.first })
        assertArrayEquals(jpeg, files[1].second)
        val manifest = files[0].second.toString(Charsets.UTF_8)
        assertTrue(manifest, "\"cover\": { \"file\": \"cover.jpg\", \"sha256\": \"${sha256(jpeg)}\", \"bytes\": 7 }" in manifest)
        // SHA-256 of these 7 bytes, computed independently (sha256sum).
        assertEquals("ed812b5630335b55ef9a3502826b18fabe1c5d095d3890af99375d8812014154", sha256(jpeg))
    }

    @Test
    fun jsonStringsComeBackUnchanged() {
        assertEquals("null", json(null))
        assertEquals("\"a\\\\b\\\"c\\t\\u0001\"", json("a\\b\"c\t\u0001"))
        assertEquals("\"😀\"", json("😀"))
        assertEquals("\"\\ud800x\"", json("\uD800x"))
    }

    @Test
    fun aHundredThousandEntriesAreStreamedInOrder() {
        val entries = (0 until 100_000).map { entry("e$it", "$ext::primary:Music/$it.mp3") }
        val manifest = backup(PlaylistExportData(PlaylistEntity("p", "Grande", 0, createdAt = 1), entries, emptyMap(), null)).single().second.toString(Charsets.UTF_8)
        assertTrue("\"entryCount\": 100000," in manifest)
        val ids = Regex("\"entryId\": \"(e\\d+)\"").findAll(manifest).map { it.groupValues[1] }.toList()
        assertEquals(entries.map { it.entryId }, ids)
    }
}
