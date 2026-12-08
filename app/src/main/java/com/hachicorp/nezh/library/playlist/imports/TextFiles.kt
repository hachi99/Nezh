package com.hachicorp.nezh.library.playlist.imports

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

// Reading the text of a playlist file: only encodings that can be identified safely; anything else
// rejects the file (UNREADABLE_ENCODING). Decoding is strict: no byte is ever replaced.

private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
private val UTF16LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
private val UTF16BE_BOM = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

/** Bytes Windows-1252 leaves undefined: a file that has any is not Windows-1252. */
private val WINDOWS_1252_UNDEFINED = setOf(0x81, 0x8D, 0x8F, 0x90, 0x9D)

private fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

private fun unreadable(): Nothing = throw ImportRejected(ImportRejection.UNREADABLE_ENCODING)

/** [bytes] from [offset] in [charset], strictly; null if they are not valid in it. */
private fun decodeStrictly(bytes: ByteArray, offset: Int, charset: Charset): String? = try {
    charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
        .toString()
} catch (e: CharacterCodingException) {
    null // not this encoding: the caller tries no other or rejects the file
}

/** Text with a NUL is binary (or UTF-16 without a BOM): never a playlist. */
private fun String.withoutNul(): String = if ('\u0000' in this) unreadable() else this

/** UTF-8, with or without a BOM; nothing else. */
internal fun utf8Text(bytes: ByteArray): String {
    val offset = if (bytes.startsWith(UTF8_BOM)) UTF8_BOM.size else 0
    return (decodeStrictly(bytes, offset, Charsets.UTF_8) ?: unreadable()).withoutNul()
}

/**
 * An M3U file's text. UTF-16 (a BOM) and NUL bytes are refused. M3U8 is UTF-8 only; M3U is UTF-8, or
 * else Windows-1252 when none of its bytes is one Windows-1252 leaves undefined.
 */
internal fun m3uText(bytes: ByteArray, utf8Only: Boolean): String {
    if (bytes.startsWith(UTF16LE_BOM) || bytes.startsWith(UTF16BE_BOM) || bytes.any { it.toInt() == 0 }) unreadable()
    if (utf8Only) return utf8Text(bytes)
    val offset = if (bytes.startsWith(UTF8_BOM)) UTF8_BOM.size else 0
    decodeStrictly(bytes, offset, Charsets.UTF_8)?.let { return it }
    if (bytes.any { (it.toInt() and 0xFF) in WINDOWS_1252_UNDEFINED }) unreadable()
    return decodeStrictly(bytes, 0, Charset.forName("windows-1252")) ?: unreadable()
}

/** An iTunes TXT/TSV file's text: UTF-16 with its BOM (little or big endian), or UTF-8 (BOM optional). */
internal fun itunesTextText(bytes: ByteArray): String = when {
    bytes.startsWith(UTF16LE_BOM) -> decodeStrictly(bytes, UTF16LE_BOM.size, Charsets.UTF_16LE)?.withoutNul() ?: unreadable()
    bytes.startsWith(UTF16BE_BOM) -> decodeStrictly(bytes, UTF16BE_BOM.size, Charsets.UTF_16BE)?.withoutNul() ?: unreadable()
    else -> utf8Text(bytes)
}

/** [text]'s lines, whatever their ends: LF, CRLF or CR. */
internal fun linesOf(text: String): List<String> = text.split(LINE_END)

private val LINE_END = Regex("\r\n|\r|\n")

/** A header as compared: trimmed, NFC, lower case (Locale.ROOT). */
internal fun headerKey(header: String): String = nfc(header.trim()).lowercase(Locale.ROOT)
