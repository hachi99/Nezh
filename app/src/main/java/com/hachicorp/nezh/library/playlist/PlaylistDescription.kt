package com.hachicorp.nezh.library.playlist

/** The longest description a playlist can have, in UTF-16 units (what the text field counts). */
const val MAX_DESCRIPTION_LENGTH = 300

/** What a description typed as [raw] is stored as: without outer spaces (inner line breaks kept); blank is none. */
fun playlistDescription(raw: String): String? = raw.trim().ifEmpty { null }

/** [input] cut to [MAX_DESCRIPTION_LENGTH], never through the middle of a character (a surrogate pair). */
fun limitDescription(input: String): String {
    if (input.length <= MAX_DESCRIPTION_LENGTH) return input
    val cut = input.take(MAX_DESCRIPTION_LENGTH)
    return if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut
}
