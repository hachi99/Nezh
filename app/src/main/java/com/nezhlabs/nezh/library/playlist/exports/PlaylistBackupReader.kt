package com.nezhlabs.nezh.library.playlist.exports

import com.nezhlabs.nezh.library.TrackIdentity
import com.nezhlabs.nezh.library.playlist.MAX_COVER_SOURCE_BYTES
import com.nezhlabs.nezh.library.playlist.MAX_DESCRIPTION_LENGTH
import java.io.BufferedReader
import java.io.EOFException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** The playlist a backup holds, as its manifest says (checked). */
data class BackupPlaylist(val id: String, val name: String, val description: String?, val createdAt: Long)

/** One entry of a backup, in its order. */
data class BackupEntry(
    val entryId: String,
    val trackId: String?,
    val addedAt: Long,
    val titleSnapshot: String,
    val artistSnapshot: String?,
    val albumSnapshot: String?,
    val albumOwnerSnapshot: String?,
    val sourceFileName: String?,
)

/** A backup read whole and checked: nothing in it was trusted before. [cover]: the JPEG as stored, or null. */
class PlaylistBackupContent(val playlist: BackupPlaylist, val entries: List<BackupEntry>, val cover: ByteArray?)

/** Why a backup is not restored. */
enum class BackupRejection {
    /** Not a backup, or a broken one: not a ZIP, a bad CRC, unexpected files, a manifest that does not hold. */
    INVALID,
    /** Made by a newer Nezh (a `formatVersion` this one does not know). */
    UNSUPPORTED_VERSION,
    /** Over the limits ([MAX_BACKUP_ENTRIES], [MAX_MANIFEST_BYTES], the cover's). */
    TOO_LARGE,
}

sealed interface BackupReadResult {
    class Read(val content: PlaylistBackupContent) : BackupReadResult
    data class Rejected(val reason: BackupRejection) : BackupReadResult
}

/** The most entries restored: the number the format was designed for. */
const val MAX_BACKUP_ENTRIES = 100_000

/** The largest manifest read (uncompressed): 100,000 long entries fit. */
const val MAX_MANIFEST_BYTES = 128 * 1024 * 1024

/** How much a backup may hold; the defaults are the app's, tests make them small. */
data class BackupLimits(
    val maxEntries: Int = MAX_BACKUP_ENTRIES,
    val maxManifestBytes: Int = MAX_MANIFEST_BYTES,
    val maxCoverBytes: Int = MAX_COVER_SOURCE_BYTES,
)

/**
 * Reads and checks a backup as writeBackup makes it; nothing is written anywhere. Nothing in the file
 * is trusted:
 * - the ZIP holds `manifest.json` and, only when the manifest names one, `cover.jpg`: any other name
 *   (a path such as `../x` included), a directory or a name twice is refused, and no name is ever used
 *   as a path; a bad CRC or a broken stream is refused (ZipInputStream checks each entry it reads whole);
 * - the manifest is strict UTF-8 JSON: `format` must be [BACKUP_FORMAT]; a `formatVersion` above
 *   [BACKUP_FORMAT_VERSION] is [BackupRejection.UNSUPPORTED_VERSION]; every field has its type; ids are
 *   UUIDs (no entry id twice), track ids are TrackIdentity ids; the name is not blank, the description
 *   within MAX_DESCRIPTION_LENGTH; `entryCount` is the number of entries; fields this version does not
 *   know are skipped;
 * - the cover has the manifest's size and SHA-256, and [coverUsable] (it decodes) accepts it;
 * - [limits] stop reading as soon as they are passed (a ZIP bomb inflates no further).
 * Blocking, CPU-bound: off the main thread. An IOException that is not about the file's contents (the
 * provider failing) is thrown.
 */
fun readBackup(input: InputStream, coverUsable: (ByteArray) -> Boolean, limits: BackupLimits = BackupLimits()): BackupReadResult = try {
    BackupReadResult.Read(readChecked(input, coverUsable, limits))
} catch (e: Refused) {
    BackupReadResult.Rejected(e.reason)
} catch (e: JsonError) {
    BackupReadResult.Rejected(BackupRejection.INVALID)
} catch (e: ZipException) {
    BackupReadResult.Rejected(BackupRejection.INVALID)
} catch (e: EOFException) {
    BackupReadResult.Rejected(BackupRejection.INVALID) // a ZIP cut short
} catch (e: CharacterCodingException) {
    BackupReadResult.Rejected(BackupRejection.INVALID) // a manifest that is not UTF-8
}

private class Refused(val reason: BackupRejection) : Exception(reason.name)

private fun refuse(reason: BackupRejection = BackupRejection.INVALID): Nothing = throw Refused(reason)

private fun readChecked(input: InputStream, coverUsable: (ByteArray) -> Boolean, limits: BackupLimits): PlaylistBackupContent {
    val zip = ZipInputStream(input)
    var manifest: Manifest? = null
    var cover: ByteArray? = null
    var coverSeen = false
    while (true) {
        val entry = zip.nextEntry ?: break
        if (entry.isDirectory) refuse()
        when (entry.name) {
            BACKUP_MANIFEST -> {
                if (manifest != null) refuse()
                manifest = readManifest(Limited(zip, limits.maxManifestBytes), limits)
            }
            BACKUP_COVER -> {
                if (coverSeen) refuse()
                coverSeen = true
                cover = Limited(zip, limits.maxCoverBytes).readBytes()
            }
            else -> refuse()
        }
    }
    val read = manifest ?: refuse()
    val described = read.cover
    when {
        described == null && coverSeen -> refuse()
        described != null && cover == null -> refuse()
        described != null && cover != null ->
            if (cover.size.toLong() != described.bytes || sha256(cover) != described.sha256 || !coverUsable(cover)) refuse()
    }
    return PlaylistBackupContent(read.playlist, read.entries, cover)
}

/** [input] as it is, refused as too large as soon as it gives more than [limit] bytes. Never closes [input]. */
private class Limited(private val input: InputStream, private val limit: Int) : InputStream() {
    private var count = 0L

    override fun read(): Int = input.read().also { if (it >= 0) counted(1) }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = input.read(buffer, offset, length).also { if (it > 0) counted(it) }

    private fun counted(n: Int) {
        count += n
        if (count > limit) refuse(BackupRejection.TOO_LARGE)
    }
}

private class ManifestCover(val sha256: String, val bytes: Long)

private class Manifest(val playlist: BackupPlaylist, val cover: ManifestCover?, val entries: List<BackupEntry>)

/** The longest string field accepted: far beyond any tag, small enough to bound memory. */
private const val MAX_STRING = 16_384

private val UUID_FORM = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
private val SHA256_FORM = Regex("[0-9a-f]{64}")

private fun JsonPull.uuid(): String = string().takeIf { UUID_FORM.matches(it) } ?: fail("a UUID expected")

private fun JsonPull.trackIdOrNull(): String? = stringOrNull()?.also { if (TrackIdentity.parse(it) == null) fail("a track id expected") }

/** Reads the object, then fails unless every one of [required] was among its keys. */
private fun JsonPull.fields(required: Set<String>, value: (String) -> Unit) {
    val seen = HashSet<String>()
    obj { key ->
        seen += key
        value(key)
    }
    if (!seen.containsAll(required)) fail("missing ${required - seen}")
}

private fun readManifest(bytes: InputStream, limits: BackupLimits): Manifest {
    val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    val json = JsonPull(BufferedReader(InputStreamReader(bytes, decoder)), MAX_STRING)
    var playlist: Pair<BackupPlaylist, ManifestCover?>? = null
    var entryCount = -1L
    var entries: List<BackupEntry> = emptyList()
    json.fields(setOf("format", "formatVersion", "exportedAt", "playlist", "entryCount", "entries")) { key ->
        when (key) {
            "format" -> if (json.string() != BACKUP_FORMAT) refuse()
            "formatVersion" -> {
                val version = json.long()
                if (version > BACKUP_FORMAT_VERSION) refuse(BackupRejection.UNSUPPORTED_VERSION)
                if (version < BACKUP_FORMAT_VERSION) json.fail("a bad version: $version")
            }
            "exportedAt" -> json.long()
            "playlist" -> playlist = readPlaylist(json, limits)
            "entryCount" -> entryCount = json.long().also { if (it > limits.maxEntries) refuse(BackupRejection.TOO_LARGE) }
            "entries" -> entries = readEntries(json, limits)
            else -> json.skip()
        }
    }
    json.end() // reads the entry to its end: ZipInputStream checks its CRC there
    if (entryCount != entries.size.toLong()) json.fail("entryCount is not the number of entries")
    val ids = HashSet<String>(entries.size * 2)
    if (!entries.all { ids.add(it.entryId.lowercase()) }) json.fail("an entry id twice")
    val (read, cover) = playlist ?: json.fail("no playlist")
    return Manifest(read, cover, entries)
}

private fun readPlaylist(json: JsonPull, limits: BackupLimits): Pair<BackupPlaylist, ManifestCover?> {
    var id = ""
    var name = ""
    var description: String? = null
    var createdAt = 0L
    var cover: ManifestCover? = null
    json.fields(setOf("id", "name", "description", "createdAt", "cover")) { key ->
        when (key) {
            "id" -> id = json.uuid()
            "name" -> name = json.string().trim().ifEmpty { json.fail("a blank name") }
            "description" -> description = json.stringOrNull()?.also { if (it.length > MAX_DESCRIPTION_LENGTH) json.fail("a description too long") }
            "createdAt" -> createdAt = json.long()
            "cover" -> cover = if (json.isNull()) null else readCover(json, limits)
            else -> json.skip()
        }
    }
    return BackupPlaylist(id, name, description, createdAt) to cover
}

private fun readCover(json: JsonPull, limits: BackupLimits): ManifestCover {
    var sha = ""
    var bytes = 0L
    json.fields(setOf("file", "sha256", "bytes")) { key ->
        when (key) {
            "file" -> if (json.string() != BACKUP_COVER) json.fail("another cover file")
            "sha256" -> sha = json.string().takeIf { SHA256_FORM.matches(it) } ?: json.fail("a bad SHA-256")
            "bytes" -> {
                bytes = json.long()
                if (bytes <= 0) json.fail("a bad cover size")
                if (bytes > limits.maxCoverBytes) refuse(BackupRejection.TOO_LARGE)
            }
            else -> json.skip()
        }
    }
    return ManifestCover(sha, bytes)
}

private val ENTRY_FIELDS = setOf(
    "entryId", "trackId", "addedAt", "titleSnapshot", "artistSnapshot", "albumSnapshot", "albumOwnerSnapshot", "sourceFileName", "fileName",
)

private fun readEntries(json: JsonPull, limits: BackupLimits): List<BackupEntry> {
    val entries = ArrayList<BackupEntry>()
    json.arr {
        if (entries.size == limits.maxEntries) refuse(BackupRejection.TOO_LARGE)
        var entryId = ""
        var trackId: String? = null
        var addedAt = 0L
        var title = ""
        var artist: String? = null
        var album: String? = null
        var albumOwner: String? = null
        var source: String? = null
        json.fields(ENTRY_FIELDS) { key ->
            when (key) {
                "entryId" -> entryId = json.uuid()
                "trackId" -> trackId = json.trackIdOrNull()
                "addedAt" -> addedAt = json.long()
                "titleSnapshot" -> title = json.string()
                "artistSnapshot" -> artist = json.stringOrNull()
                "albumSnapshot" -> album = json.stringOrNull()
                "albumOwnerSnapshot" -> albumOwner = json.stringOrNull()
                "sourceFileName" -> source = json.stringOrNull()
                "fileName" -> json.stringOrNull() // informative only
                else -> json.skip()
            }
        }
        entries += BackupEntry(entryId, trackId, addedAt, title, artist, album, albumOwner, source)
    }
    return entries
}
