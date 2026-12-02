package com.hachicorp.nezh.library

/**
 * A track or disc number as tags store it: "3", "03", or "3/12" (number/total: ID3 TRCK/TPOS, and
 * MP4 trkn/disk as Android reports them). Null when there is none, or it is not a positive number.
 * The total is not kept: Nezh does not use it.
 */
internal fun tagNumber(text: String?): Int? =
    text?.substringBefore('/')?.trim()?.toIntOrNull()?.takeIf { it > 0 }

/** "yyyy", optionally followed by "-month[-day[Thh:mm...]]" (ID3 TYER / TDRC, Vorbis DATE, MP4 ©day). */
private val TAG_DATE = Regex("""(\d{4})(-.*)?""")

/**
 * The year of a tag date, or null. Only the forms tags use are read: Android also reports an MP4
 * file's creation time as its date ("19040101T000000.000Z" when unset), which is not the year of
 * the music and is rejected (no "-" after the year).
 */
internal fun tagYear(text: String?): Int? {
    val match = text?.trim()?.let(TAG_DATE::matchEntire) ?: return null
    return match.groupValues[1].toInt().takeIf { it > 0 }
}
