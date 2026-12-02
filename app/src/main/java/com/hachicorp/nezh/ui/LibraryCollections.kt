package com.hachicorp.nezh.ui

import com.hachicorp.nezh.library.TitleOrder
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackSection
import java.text.Collator
import java.util.Locale

// Artistas, Álbumes and Géneros: derived in memory from LibraryState.tracks (pure functions, run
// off the main thread once per library version: see collectionsOf). Names are compared with the
// locale's collator at secondary strength, as in Buscar: names differing only in case are one entry,
// shown with the spelling of its first song in library order. Names are never split or rewritten.

/**
 * An album: the tracks sharing an album name ([title]) and an album owner ([artist]: the album
 * artist, else the track's artist; [Track.albumOwner]). Null [title]: the songs of [artist] without
 * an album («Álbum desconocido»); null [artist]: nobody is tagged.
 */
internal class Album(val title: String?, val artist: String?, val tracks: List<Track>) {
    /** The most common year of its songs (a tie: the earliest), or null when none has one. */
    val year: Int? = tracks.mapNotNull { it.year }.groupingBy { it }.eachCount()
        .entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.key

    /** The cover of its first song that has one. */
    val artworkUri: String? = tracks.firstNotNullOfOrNull { it.artworkUri }
}

/** One album of an artist's discography: the whole [album], and the songs of it this artist performs. */
internal class ArtistAlbum(val album: Album, val tracks: List<Track>)

/**
 * A performer ([Track.performer]); null [name]: songs nobody is tagged for («Artista desconocido»).
 * An album artist alone (e.g. "Various Artists") is not an artist: its albums are found through
 * their songs' performers. [albums]: chronological, those without a year last, ties alphabetical.
 */
internal class Artist(val name: String?, val albums: List<ArtistAlbum>) {
    /** Every song they perform, from all their albums («Todo aleatorio» of the artist). */
    fun tracks(): List<Track> = albums.flatMap { it.tracks }
}

/**
 * A genre: the whole genre field, never split; null [name]: songs without one. [artists]:
 * alphabetical. [tracks]: its songs (library order), whoever performs them.
 */
internal class Genre(val name: String?, val artists: List<Artist>, val tracks: List<Track>)

/** The library's artists, albums and genres, each list alphabetical with its letter sections, unknown entries last. */
internal class LibraryCollections(
    val artists: List<Artist>,
    val artistSections: List<TrackSection>,
    val albums: List<Album>,
    val albumSections: List<TrackSection>,
    val genres: List<Genre>,
    val genreSections: List<TrackSection>,
    private val collator: Collator,
) {
    private fun key(name: String?): String? = identity(collator, name)
    private val artistsByKey = artists.associateBy { key(it.name) }
    private val albumsByKey = albums.associateBy { key(it.title) to key(it.artist) }
    private val genresByKey = genres.associateBy { key(it.name) }

    fun artist(name: String?): Artist? = artistsByKey[key(name)]
    fun album(title: String?, artist: String?): Album? = albumsByKey[key(title) to key(artist)]
    fun genre(name: String?): Genre? = genresByKey[key(name)]
}

/** [tracks] in library order (LibraryState.tracks): every grouping keeps it, so songs stay alphabetical. */
internal fun libraryCollections(tracks: List<Track>, locale: Locale = Locale.getDefault()): LibraryCollections {
    val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    fun key(name: String?): String? = identity(collator, name)

    // Albums, by (name, owner).
    val albumTracks = LinkedHashMap<Pair<String?, String?>, MutableList<Track>>()
    for (track in tracks) albumTracks.getOrPut(key(track.album) to key(track.albumOwner)) { ArrayList() } += track
    val albumOf = HashMap<Pair<String?, String?>, Album>()
    for ((k, list) in albumTracks) {
        val first = list.first()
        albumOf[k] = Album(first.album?.takeIf { it.isNotBlank() }, first.albumOwner?.takeIf { it.isNotBlank() }, list)
    }
    val (albums, albumSections) = sortedWithUnknownLast(albumOf.values.toList(), locale, { it.title }) { named ->
        // Same name: by owner, unknown owner last.
        sortedWithUnknownLast(named, locale, { it.artist }).first
    }

    // Artists, by performer: their albums, with the songs of each they perform.
    val artistTracks = LinkedHashMap<String?, MutableList<Track>>()
    for (track in tracks) artistTracks.getOrPut(key(track.performer)) { ArrayList() } += track
    val artistOf = HashMap<String?, Artist>()
    for ((k, list) in artistTracks) {
        val byAlbum = LinkedHashMap<Album, MutableList<Track>>()
        for (track in list) byAlbum.getOrPut(albumOf.getValue(key(track.album) to key(track.albumOwner))) { ArrayList() } += track
        // Oldest first, no year last; the same year alphabetically, no album name last.
        val chronological = byAlbum.map { (album, own) -> ArtistAlbum(album, own) }.sortedWith(
            compareBy<ArtistAlbum>({ it.album.year ?: Int.MAX_VALUE }, { it.album.title == null }, { it.album.title?.let(collator::getCollationKey) })
        )
        artistOf[k] = Artist(list.first().performer?.takeIf { it.isNotBlank() }, chronological)
    }
    val (artists, artistSections) = sortedWithUnknownLast(artistOf.values.toList(), locale, { it.name })
    val artistOrder = artists.withIndex().associate { (i, a) -> a to i }

    // Genres: their songs, and the artists with songs in each.
    class GenreEntry(val name: String?, val artists: MutableSet<Artist> = LinkedHashSet(), val tracks: MutableList<Track> = ArrayList())
    val genreEntries = LinkedHashMap<String?, GenreEntry>()
    for (track in tracks) {
        val entry = genreEntries.getOrPut(key(track.genre)) { GenreEntry(track.genre?.takeIf { it.isNotBlank() }) }
        entry.artists += artistOf.getValue(key(track.performer))
        entry.tracks += track
    }
    val genreList = genreEntries.values.map { Genre(it.name, it.artists.sortedBy { a -> artistOrder.getValue(a) }, it.tracks) }
    val (genres, genreSections) = sortedWithUnknownLast(genreList, locale, { it.name })

    return LibraryCollections(artists, artistSections, albums, albumSections, genres, genreSections, collator)
}

/**
 * [items] in library order by [name] ([TitleOrder.sortByName]), those without a name last, in the
 * "#" section. [sameName] orders items whose names are equal ignoring case (they keep their order otherwise).
 */
private fun <T> sortedWithUnknownLast(
    items: List<T>,
    locale: Locale,
    name: (T) -> String?,
    sameName: ((List<T>) -> List<T>)? = null,
): Pair<List<T>, List<TrackSection>> {
    val (named, unknown) = items.partition { name(it) != null }
    var (sorted, sections) = TitleOrder.sortByName(named, locale, name = { name(it)!! })
    if (sameName != null) {
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        sorted = sorted.groupByConsecutive { identity(collator, name(it)) }.flatMap(sameName)
    }
    val unknownSorted = if (sameName != null) sameName(unknown) else unknown
    if (unknownSorted.isEmpty()) return sorted to sections
    val last = sections.lastOrNull()
    val withUnknown = if (last?.label == TrackSection.OTHER) {
        sections.dropLast(1) + last.copy(size = last.size + unknownSorted.size)
    } else {
        sections + TrackSection(TrackSection.OTHER, sorted.size, unknownSorted.size)
    }
    return (sorted + unknownSorted) to withUnknown
}

/**
 * What makes two names one entry: their collation key ([collator] at secondary strength), as
 * comparable bytes (held in a String). Null for no name or a blank one.
 */
private fun identity(collator: Collator, name: String?): String? =
    name?.takeIf { it.isNotBlank() }?.let { String(collator.getCollationKey(it).toByteArray(), Charsets.ISO_8859_1) }

/** Runs of consecutive items with an equal [key]. */
private fun <T, K> List<T>.groupByConsecutive(key: (T) -> K): List<List<T>> {
    val runs = ArrayList<MutableList<T>>()
    var previous: Any? = Any()
    for (item in this) {
        val k = key(item)
        if (runs.isEmpty() || k != previous) runs += ArrayList<T>()
        runs.last() += item
        previous = k
    }
    return runs
}
