package com.nezhlabs.nezh.library.playlist.exports

import com.nezhlabs.nezh.library.db.PlaylistEntity
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** readBackup on what the exporter writes, and on every way a file can be broken or hostile. */
class PlaylistBackupReaderTest {

    private val ext = "com.android.externalstorage.documents"
    private val playlistId = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private fun uuid(n: Int) = "00000000-0000-4000-8000-%012d".format(n)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
    private val usable: (ByteArray) -> Boolean = { true }

    private fun entry(n: Int, trackId: String?, title: String = "T$n", source: String? = null) =
        PlaylistEntryEntity(uuid(n), playlistId, n * 1024L, trackId, title, "Ar$n", "Al", null, 100L + n, source)

    private val a = "$ext::primary:Music/a.mp3"
    private val entries = listOf(entry(1, a), entry(2, null, source = "x.flac"), entry(3, a), entry(4, "cloud::gone", title = "Línea \"1\"\n\uD800"))

    private fun data(entries: List<PlaylistEntryEntity> = this.entries, cover: ByteArray? = jpeg, description: String? = "Mi descripción") =
        PlaylistExportData(PlaylistEntity(playlistId, "  Mía  ", 7, createdAt = 55, description = description, coverFile = cover?.let { "c.jpg" }), entries, emptyMap(), cover)

    private fun exported(data: PlaylistExportData = data()) = ByteArrayOutputStream().also { writeBackup(data, 99, it) }.toByteArray()

    private fun read(bytes: ByteArray, coverUsable: (ByteArray) -> Boolean = usable, limits: BackupLimits = BackupLimits()) =
        readBackup(ByteArrayInputStream(bytes), coverUsable, limits)

    private fun content(bytes: ByteArray) = (read(bytes) as BackupReadResult.Read).content
    private fun rejected(bytes: ByteArray, coverUsable: (ByteArray) -> Boolean = usable, limits: BackupLimits = BackupLimits()) =
        (read(bytes, coverUsable, limits) as? BackupReadResult.Rejected)?.reason

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> files.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() } }
    }.toByteArray()

    /** The exporter's manifest for [data], as text. */
    private fun manifest(data: PlaylistExportData = data()): String {
        val out = ByteArrayOutputStream()
        writeBackup(PlaylistExportData(data.playlist, data.entries, data.files, data.cover), 99, out)
        return java.util.zip.ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { it.nextEntry; it.readBytes() }.toString(Charsets.UTF_8)
    }

    /** A backup whose manifest is the exporter's with [change] applied, and the cover when it names one. */
    private fun edited(change: (String) -> String, cover: ByteArray? = jpeg): ByteArray {
        val text = change(manifest(data(cover = cover)))
        return if (cover != null) zip("manifest.json" to text.toByteArray(), "cover.jpg" to cover) else zip("manifest.json" to text.toByteArray())
    }

    // --- What the exporter writes comes back whole ------------------------------------------------

    @Test
    fun aBackupWithItsCoverComesBackWhole() {
        val read = content(exported())
        assertEquals(BackupPlaylist(playlistId, "Mía", "Mi descripción", 55), read.playlist)
        assertEquals(
            entries.map { BackupEntry(it.entryId, it.trackId, it.addedAt, it.titleSnapshot, it.artistSnapshot, it.albumSnapshot, it.albumOwnerSnapshot, it.sourceFileName) },
            read.entries,
        )
        assertArrayEquals(jpeg, read.cover)
    }

    @Test
    fun withoutCoverAndEmpty() {
        val read = content(exported(data(entries = emptyList(), cover = null, description = null)))
        assertEquals(BackupPlaylist(playlistId, "Mía", null, 55), read.playlist)
        assertEquals(emptyList<BackupEntry>(), read.entries)
        assertNull(read.cover)
    }

    @Test
    fun aHundredThousandEntriesInTheirOrder() {
        val many = (1..100_000).map { entry(it, "$ext::primary:Music/${it % 9}.mp3") }
        val read = content(exported(data(entries = many, cover = null)))
        assertEquals(many.map { it.entryId }, read.entries.map { it.entryId })
    }

    @Test
    fun unknownFieldsOfThisVersionAreIgnored() {
        val read = content(edited({ it.replace("\"exportedAt\": 99,", "\"exportedAt\": 99, \"later\": {\"x\": [1, 2.5e3, true, null, \"y\"]},") }))
        assertEquals(4, read.entries.size)
    }

    // --- Broken files -------------------------------------------------------------------------------

    @Test
    fun notAZipATruncatedOneOrABadCrcIsInvalid() {
        assertEquals(BackupRejection.INVALID, rejected("not a zip at all".toByteArray()))
        assertEquals(BackupRejection.INVALID, rejected(ByteArray(0)))
        val good = exported()
        assertEquals(BackupRejection.INVALID, rejected(good.copyOf(good.size / 2)))
        // A byte of the manifest's compressed data changed: its CRC no longer matches.
        val damaged = good.copyOf().also { it[60] = (it[60].toInt() xor 0x55).toByte() }
        assertEquals(BackupRejection.INVALID, rejected(damaged))
    }

    @Test
    fun aManifestThatIsNotTheFormatIsInvalidAndANewerVersionIsSaid() {
        assertEquals(BackupRejection.INVALID, rejected(zip("manifest.json" to "{".toByteArray())))
        assertEquals(BackupRejection.INVALID, rejected(zip("manifest.json" to "[]".toByteArray())))
        assertEquals(BackupRejection.INVALID, rejected(edited({ "$it x" })))
        assertEquals(BackupRejection.INVALID, rejected(edited({ it.replace("nezh-playlist-backup", "other-backup") })))
        assertEquals(BackupRejection.UNSUPPORTED_VERSION, rejected(edited({ it.replace("\"formatVersion\": 1", "\"formatVersion\": 2") })))
        assertEquals(BackupRejection.INVALID, rejected(edited({ it.replace("\"formatVersion\": 1", "\"formatVersion\": 0") })))
        assertEquals(BackupRejection.INVALID, rejected(edited({ it.replace("\"formatVersion\": 1", "\"formatVersion\": \"1\"") })))
        assertEquals(BackupRejection.INVALID, rejected(edited({ it.replace("\"formatVersion\": 1,", "") })))
        // Not UTF-8.
        assertEquals(BackupRejection.INVALID, rejected(zip("manifest.json" to byteArrayOf('{'.code.toByte(), 0xC3.toByte(), '}'.code.toByte()))))
    }

    @Test
    fun badValuesInsideTheManifestAreInvalid() {
        listOf<(String) -> String>(
            { it.replace("\"entryCount\": 4", "\"entryCount\": 5") },
            { it.replace("\"entryCount\": 4", "\"entryCount\": 3") },
            { it.replace("\"id\": \"$playlistId\"", "\"id\": \"not-a-uuid\"") },
            { it.replace("\"id\": \"$playlistId\"", "\"id\": \"1-1-1-1-1\"") },
            { it.replace(uuid(2), uuid(1)) }, // two entries with one id
            { it.replace("\"entryId\": \"${uuid(3)}\"", "\"entryId\": null") },
            { it.replace("\"trackId\": \"cloud::gone\"", "\"trackId\": \"no separator\"") },
            { it.replace("\"trackId\": \"cloud::gone\"", "\"trackId\": 5") },
            { it.replace("\"name\": \"  Mía  \"", "\"name\": \"   \"") },
            { it.replace("\"description\": \"Mi descripción\"", "\"description\": \"${"x".repeat(301)}\"") },
            { it.replace("\"titleSnapshot\": \"T1\"", "\"titleSnapshot\": null") },
            { it.replace("\"addedAt\": 101", "\"addedAt\": 1.5") },
            { it.replace("\"createdAt\": 55,", "\"createdAt\": 55, \"createdAt\": 56,") }, // a key twice
            { it.replace("\"createdAt\": 55,", "") }, // a key missing
            { it.replace("\"entries\": [", "\"entries\": {").replace("\n  ]\n}", "\n  }\n}") },
        ).forEachIndexed { i, change -> assertEquals("change $i", BackupRejection.INVALID, rejected(edited(change))) }
    }

    @Test
    fun theCoverMustBeTheOneTheManifestDescribes() {
        val other = jpeg.copyOf().also { it[2] = 9 }
        val manifest = manifest(data())
        assertEquals("another hash", BackupRejection.INVALID, rejected(zip("manifest.json" to manifest.toByteArray(), "cover.jpg" to other)))
        assertEquals("another size", BackupRejection.INVALID, rejected(edited({ it.replace("\"bytes\": 7", "\"bytes\": 8") })))
        assertEquals("another file", BackupRejection.INVALID, rejected(edited({ it.replace("\"file\": \"cover.jpg\"", "\"file\": \"../cover.jpg\"") })))
        assertEquals("named but missing", BackupRejection.INVALID, rejected(zip("manifest.json" to manifest.toByteArray())))
        assertEquals("there but not named", BackupRejection.INVALID, rejected(zip("manifest.json" to manifest(data(cover = null)).toByteArray(), "cover.jpg" to jpeg)))
        assertEquals("does not decode", BackupRejection.INVALID, rejected(exported(), coverUsable = { false }))
        assertEquals("too large", BackupRejection.TOO_LARGE, rejected(exported(), limits = BackupLimits(maxCoverBytes = 6)))
    }

    @Test
    fun unexpectedOrRepeatedFilesAndPathsOutsideAreRejected() {
        val manifest = manifest(data(cover = null)).toByteArray()
        assertEquals(BackupRejection.INVALID, rejected(zip("../manifest.json" to manifest)))
        assertEquals(BackupRejection.INVALID, rejected(zip("dir/manifest.json" to manifest)))
        assertEquals(BackupRejection.INVALID, rejected(zip("manifest.json" to manifest, "../../evil.so" to byteArrayOf(1))))
        assertEquals(BackupRejection.INVALID, rejected(zip("manifest.json" to manifest, "extra.txt" to byteArrayOf(1))))
        // ZipOutputStream refuses a name twice: the second gets a name of the same length, then its bytes are patched.
        val twice = String(zip("manifest.json" to manifest, "manifest.jsoX" to manifest), Charsets.ISO_8859_1)
            .replace("manifest.jsoX", "manifest.json").toByteArray(Charsets.ISO_8859_1)
        assertEquals(BackupRejection.INVALID, rejected(twice))
        assertEquals(BackupRejection.INVALID, rejected(zip("cover.jpg" to jpeg)))
    }

    @Test
    fun limitsAreKeptWithoutReadingFurther() {
        assertEquals(BackupRejection.TOO_LARGE, rejected(exported(), limits = BackupLimits(maxEntries = 3)))
        assertEquals(BackupRejection.TOO_LARGE, rejected(exported(), limits = BackupLimits(maxManifestBytes = 100)))
        // A manifest that inflates far beyond the limit (a ZIP bomb) stops at the limit.
        val bomb = zip("manifest.json" to ByteArray(50 * 1024 * 1024) { ' '.code.toByte() })
        assertTrue("small on disk", bomb.size < 1024 * 1024)
        assertEquals(BackupRejection.TOO_LARGE, rejected(bomb, limits = BackupLimits(maxManifestBytes = 1024 * 1024)))
    }
}
