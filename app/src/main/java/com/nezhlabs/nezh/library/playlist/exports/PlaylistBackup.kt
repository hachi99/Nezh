package com.nezhlabs.nezh.library.playlist.exports

import java.io.OutputStream
import java.io.Writer
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Nezh's own playlist backup (.nezhplaylist): a ZIP with `manifest.json` first and, when the playlist
// has its own cover, `cover.jpg` (the stored JPEG, byte for byte). No audio. Pure: no Android, no
// database; JSON is written by hand (org.json is not available to JVM tests, and no dependency is added).

const val BACKUP_FORMAT = "nezh-playlist-backup"
const val BACKUP_FORMAT_VERSION = 1
const val BACKUP_MANIFEST = "manifest.json"
const val BACKUP_COVER = "cover.jpg"

/**
 * Writes [data] as a backup to [out] (finished, not closed). The manifest:
 * - `format`, `formatVersion` (a reader refuses a version it does not know), `exportedAt` (epoch ms);
 * - `playlist`: `id`, `name`, `description`, `createdAt`, `cover` (`file`, `sha256`, `bytes`; null: none);
 * - `entryCount`, and `entries` in the playlist's order (its Room positions are not exported): `entryId`,
 *   `trackId` (null too), `addedAt`, the four snapshots, `sourceFileName`, and `fileName` (informative:
 *   the file name Nezh knows, else null).
 * Streamed: a playlist of any length is never held as one string.
 */
fun writeBackup(data: PlaylistExportData, exportedAt: Long, out: OutputStream) {
    val zip = ZipOutputStream(out)
    zip.putNextEntry(ZipEntry(BACKUP_MANIFEST))
    val json = zip.bufferedWriter(Charsets.UTF_8)
    writeManifest(data, exportedAt, json)
    json.flush() // never closed: that would close the ZIP
    zip.closeEntry()
    data.cover?.let { cover ->
        zip.putNextEntry(ZipEntry(BACKUP_COVER))
        zip.write(cover)
        zip.closeEntry()
    }
    zip.finish()
}

private fun writeManifest(data: PlaylistExportData, exportedAt: Long, out: Writer) {
    val playlist = data.playlist
    out.write("{\n")
    out.write("  \"format\": ${json(BACKUP_FORMAT)},\n")
    out.write("  \"formatVersion\": $BACKUP_FORMAT_VERSION,\n")
    out.write("  \"exportedAt\": $exportedAt,\n")
    out.write("  \"playlist\": {\n")
    out.write("    \"id\": ${json(playlist.id)},\n")
    out.write("    \"name\": ${json(playlist.name)},\n")
    out.write("    \"description\": ${json(playlist.description)},\n")
    out.write("    \"createdAt\": ${playlist.createdAt},\n")
    val cover = data.cover?.let { "{ \"file\": ${json(BACKUP_COVER)}, \"sha256\": ${json(sha256(it))}, \"bytes\": ${it.size} }" } ?: "null"
    out.write("    \"cover\": $cover\n")
    out.write("  },\n")
    out.write("  \"entryCount\": ${data.entries.size},\n")
    out.write("  \"entries\": [")
    data.entries.forEachIndexed { i, entry ->
        out.write(if (i == 0) "\n" else ",\n")
        out.write(
            "    { \"entryId\": ${json(entry.entryId)}, \"trackId\": ${json(entry.trackId)}, \"addedAt\": ${entry.addedAt}, " +
                "\"titleSnapshot\": ${json(entry.titleSnapshot)}, \"artistSnapshot\": ${json(entry.artistSnapshot)}, " +
                "\"albumSnapshot\": ${json(entry.albumSnapshot)}, \"albumOwnerSnapshot\": ${json(entry.albumOwnerSnapshot)}, " +
                "\"sourceFileName\": ${json(entry.sourceFileName)}, \"fileName\": ${json(knownFileName(entry, data.files))} }",
        )
    }
    out.write(if (data.entries.isEmpty()) "]\n" else "\n  ]\n")
    out.write("}\n")
}

/** SHA-256 of [bytes], lower-case hex. */
internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * [text] as a JSON string (RFC 8259), or `null`: `"` and `\` escaped, control characters and lone
 * surrogates as `\uXXXX`, so any Kotlin string comes back unchanged.
 */
internal fun json(text: String?): String {
    if (text == null) return "null"
    val out = StringBuilder(text.length + 2).append('"')
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c == '"' -> out.append("\\\"")
            c == '\\' -> out.append("\\\\")
            c == '\n' -> out.append("\\n")
            c == '\r' -> out.append("\\r")
            c == '\t' -> out.append("\\t")
            c < ' ' -> out.append("\\u%04x".format(c.code))
            c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                out.append(c).append(text[i + 1])
                i++
            }
            c.isSurrogate() -> out.append("\\u%04x".format(c.code))
            else -> out.append(c)
        }
        i++
    }
    return out.append('"').toString()
}
