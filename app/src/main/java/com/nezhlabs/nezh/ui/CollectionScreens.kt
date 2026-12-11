package com.nezhlabs.nezh.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.TitleOrder
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.TrackSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Serializable

// Artistas, Álbumes and Géneros: each section is a list, and Back walks back through the pages it
// opened (its own stack, kept with the section's saved state). The artist and album pages are the
// same whichever way they were opened:
//   Artistas → artist → album → its songs
//   Álbumes → album → its songs
//   Géneros → genre → artist → album → its songs

/** A page opened from a collection list. Names are the entries' own (null: the unknown entry). */
internal sealed interface CollectionPage : Serializable {
    data class ArtistPage(val name: String?) : CollectionPage
    data class GenrePage(val name: String?) : CollectionPage

    /**
     * An album ([title], [owner]: see [Album]). Opened from an artist's discography ([fromArtist]),
     * it shows only the songs of [artist]; otherwise, all of them.
     */
    data class AlbumPage(val title: String?, val owner: String?, val fromArtist: Boolean = false, val artist: String? = null) : CollectionPage
}

/**
 * The album page of [track] (a library track: its album is in Álbumes), as Álbumes opens it: its
 * album name with its owner ([Track.albumOwner]), so albums of the same name stay apart. Null: no
 * song, or no album name (its «Álbum desconocido» is not an album to go to).
 */
internal fun albumPageOf(track: Track?): CollectionPage.AlbumPage? =
    track?.takeIf { !it.album.isNullOrBlank() }?.let { CollectionPage.AlbumPage(it.album, it.albumOwner) }

/** The artist page of [track] (a library track), as Artistas groups it: its performer. Null: no song, or nobody tagged. */
internal fun artistPageOf(track: Track?): CollectionPage.ArtistPage? =
    track?.performer?.takeIf { it.isNotBlank() }?.let { CollectionPage.ArtistPage(it) }

/** The collections of the library's current version, made off the main thread, once per version. */
private object CollectionsCache {
    @Volatile private var last: Pair<List<Track>, LibraryCollections>? = null

    fun cached(tracks: List<Track>): LibraryCollections? = last?.takeIf { it.first === tracks }?.second

    suspend fun of(tracks: List<Track>): LibraryCollections = cached(tracks)
        ?: withContext(Dispatchers.Default) { libraryCollections(tracks) }.also { last = tracks to it }
}

/**
 * The collections of [tracks]: at once when already made (another section, or coming back here),
 * else null until made. While a newer library version is being grouped (a scan), the previous
 * collections stay shown: they hold tracks, never positions, so nothing plays the wrong song.
 */
@Composable
private fun rememberCollections(tracks: List<Track>): LibraryCollections? {
    val collections by produceState(CollectionsCache.cached(tracks), tracks) { value = CollectionsCache.of(tracks) }
    return collections
}

/**
 * Artistas, Álbumes or Géneros ([section]). [backEnabled] is false while Now Playing covers it, so
 * Back then closes Now Playing, not a page here. [openPage] (from Now Playing) goes on top of the
 * pages open, once, unless it already is the top one; then [onPageOpened].
 */
@Composable
internal fun CollectionSection(
    section: Section,
    library: LibraryState,
    currentMediaId: String?,
    backEnabled: Boolean,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onShuffleTracks: (List<Track>) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    modifier: Modifier = Modifier,
    onAddToPlaylist: (List<Track>) -> Unit = {},
    openPage: CollectionPage? = null,
    onPageOpened: () -> Unit = {},
) {
    var stack by rememberSaveable { mutableStateOf(listOf<CollectionPage>()) }
    LaunchedEffect(openPage) {
        if (openPage == null) return@LaunchedEffect
        if (stack.lastOrNull() != openPage) stack = stack + openPage
        onPageOpened()
    }
    BackHandler(enabled = backEnabled && stack.isNotEmpty()) { stack = stack.dropLast(1) }
    val open: (CollectionPage) -> Unit = { stack = stack + it }
    val back = { stack = stack.dropLast(1) }
    val collections = rememberCollections(library.tracks)

    if (library.loaded && library.tracks.isEmpty()) {
        EmptyMessage(
            stringResource(if (library.folders.isEmpty()) R.string.library_empty_no_folders else R.string.library_empty_no_tracks),
            modifier,
        )
        return
    }
    collections ?: return
    // Each page keeps its own scroll position while pages above it are shown.
    val pageStates = rememberSaveableStateHolder()
    val page = stack.lastOrNull()
    pageStates.SaveableStateProvider("${stack.size}:$page") {
        Box(modifier) {
            when (page) {
                null -> when (section) {
                    Section.ARTISTS -> NameList(collections.artists, collections.artistSections, { it.name }, R.string.unknown_artist) {
                        open(CollectionPage.ArtistPage(it.name))
                    }
                    Section.GENRES -> NameList(collections.genres, collections.genreSections, { it.name }, R.string.unknown_genre) {
                        open(CollectionPage.GenrePage(it.name))
                    }
                    else -> AlbumList(collections.albums, collections.albumSections) {
                        open(CollectionPage.AlbumPage(it.title, it.artist))
                    }
                }
                is CollectionPage.ArtistPage -> {
                    val artist = collections.artist(page.name)
                    if (artist == null) GoneBack(library, back) else ArtistPage(artist, back, onShuffle = { onShuffleTracks(artist.tracks()) }) { album ->
                        open(CollectionPage.AlbumPage(album.title, album.artist, fromArtist = true, artist = artist.name))
                    }
                }
                is CollectionPage.GenrePage -> {
                    val genre = collections.genre(page.name)
                    if (genre == null) GoneBack(library, back)
                    else GenrePage(genre, back, onShuffle = { onShuffleTracks(genre.tracks) }) { open(CollectionPage.ArtistPage(it.name)) }
                }
                is CollectionPage.AlbumPage -> {
                    val album = collections.album(page.title, page.owner)
                    val tracks = if (!page.fromArtist) album?.tracks
                    else collections.artist(page.artist)?.albums?.firstOrNull { it.album === album }?.tracks
                    if (album == null || tracks == null) GoneBack(library, back)
                    else AlbumPage(album, tracks, currentMediaId, back, onPlayTracks, onShuffleTracks, onPlayNext, onAddToQueue, onAddToPlaylist, backEnabled)
                }
            }
        }
    }
}

/** A page whose entry left the library (a rescan changed it): back to the page before. */
@Composable
private fun GoneBack(library: LibraryState, back: () -> Unit) {
    LaunchedEffect(library.tracks) { if (library.loaded) back() }
}

// --- Lists ------------------------------------------------------------------------------------

/**
 * A list of names (artists, genres): the song list's structure (letter headers, hairline
 * separators, the alphabet index) without covers. [unknown] names the entry without one. With
 * [onShuffle] (a genre's page, never the whole lists), «Shuffle all» comes first.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun <T> NameList(
    items: List<T>,
    sections: List<TrackSection>,
    name: (T) -> String?,
    unknown: Int,
    onShuffle: (() -> Unit)? = null,
    onClick: (T) -> Unit,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val separator = MaterialTheme.colorScheme.outlineVariant
    val unknownName = stringResource(unknown)
    val leadingRows = if (onShuffle == null) 0 else 1
    val headerPositions = remember(sections, leadingRows) { sectionHeaderPositions(sections, leadingRows) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            if (onShuffle != null) item(contentType = "shuffle") { CollectionShuffleRow(separator, onShuffle) }
            sections.forEach { section ->
                stickyHeader(contentType = "letter") { LetterHeader(section.label) }
                items(count = section.size, contentType = { "name" }) { offset ->
                    val item = items[section.start + offset]
                    NameRow(name(item) ?: unknownName, separator) { onClick(item) }
                }
            }
        }
        AlphabetIndex(
            available = headerPositions.keys,
            onSelect = { label -> headerPositions[label]?.let { scope.launch { listState.scrollToItem(it) } } },
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(IndexWidth),
        )
    }
}

/** Every album: the song list's structure, a row per album, alphabetical with the alphabet index. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumList(albums: List<Album>, sections: List<TrackSection>, onClick: (Album) -> Unit) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val separator = MaterialTheme.colorScheme.outlineVariant
    val headerPositions = remember(sections) { sectionHeaderPositions(sections) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            sections.forEach { section ->
                stickyHeader(contentType = "letter") { LetterHeader(section.label) }
                items(count = section.size, contentType = { "album" }) { offset ->
                    val album = albums[section.start + offset]
                    AlbumRow(album, songCount = album.tracks.size, showArtist = true, separator) { onClick(album) }
                }
            }
        }
        AlphabetIndex(
            available = headerPositions.keys,
            onSelect = { label -> headerPositions[label]?.let { scope.launch { listState.scrollToItem(it) } } },
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(IndexWidth),
        )
    }
}

// --- Pages ------------------------------------------------------------------------------------

/**
 * An artist: «Shuffle all» (every song of theirs, from all their albums), then only their
 * albums, oldest first (those without a year last).
 */
@Composable
private fun ArtistPage(artist: Artist, onBack: () -> Unit, onShuffle: () -> Unit, onOpen: (Album) -> Unit) {
    val separator = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxSize()) {
        PageHeader(artist.name ?: stringResource(R.string.unknown_artist), subtitle = null, onBack)
        LazyColumn(Modifier.fillMaxSize()) {
            item(contentType = "shuffle") { CollectionShuffleRow(separator, onShuffle) }
            itemsIndexed(artist.albums, contentType = { _, _ -> "album" }) { _, entry ->
                AlbumRow(entry.album, songCount = entry.tracks.size, showArtist = false, separator) { onOpen(entry.album) }
            }
        }
    }
}

/** A genre: its artists, as the artist list shows them; «Shuffle all» plays every song of the genre. */
@Composable
private fun GenrePage(genre: Genre, onBack: () -> Unit, onShuffle: () -> Unit, onOpen: (Artist) -> Unit) {
    val sections = remember(genre) { letterSections(genre.artists.map { it.name }) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(genre.name ?: stringResource(R.string.unknown_genre), subtitle = null, onBack)
        NameList(genre.artists, sections, { it.name }, R.string.unknown_artist, onShuffle, onOpen)
    }
}

/**
 * An album's songs ([tracks]: all of them, or one artist's), alphabetically; grouped by artist when
 * there are several. Tapping a song plays these songs, in the order shown, from it; «Shuffle
 * all» plays them in shuffle order. «Seleccionar» chooses several to add to a playlist.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumPage(
    album: Album,
    tracks: List<Track>,
    currentMediaId: String?,
    onBack: () -> Unit,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onShuffleTracks: (List<Track>) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (List<Track>) -> Unit = {},
    backEnabled: Boolean = true,
) {
    val groups = remember(tracks) { searchGroups(tracks, tracks.indices.toList()) }
    val shown = remember(groups) { groups.flatMap { it.tracks } }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val separator = MaterialTheme.colorScheme.outlineVariant
    val unknownArtist = stringResource(R.string.unknown_artist)
    val selection = rememberSongSelection()
    KeepSelectionWithin(selection, shown) { it.id }
    Column(Modifier.fillMaxSize()) {
        if (selection.active) {
            SelectionBar(selection, backEnabled) {
                SelectionAction(selection, R.string.action_add_to_playlist) {
                    onAddToPlaylist(selection.chosen(shown) { it.id })
                    selection.end()
                }
            }
        } else {
            PageHeader(title = null, subtitle = null, onBack) { SelectButton(selection) }
        }
        val title = album.title ?: stringResource(R.string.unknown_album)
        val artist = album.artist ?: stringResource(R.string.unknown_artist)
        val metadata = listOfNotNull(album.year?.toString(), pluralStringResource(R.plurals.library_track_count, tracks.size, tracks.size)).joinToString(" · ")
        LazyColumn(Modifier.fillMaxSize()) {
            // Read only: an album's identity is its tags.
            item(key = "header", contentType = "header") {
                DetailHeader(title, secondary = artist, metadata = metadata) { side -> ArtworkImage(album.artworkUri, side) }
            }
            item(contentType = "shuffle") { CollectionShuffleRow(separator) { if (!selection.active) onShuffleTracks(shown) } }
            var first = 0
            groups.forEachIndexed { g, group ->
                val groupStart = first
                if (groups.size > 1) stickyHeader(key = "artist-$g", contentType = "artist") { LetterHeader(group.artist ?: unknownArtist) }
                itemsIndexed(group.tracks, contentType = { _, _ -> "song" }) { i, track ->
                    SongRow(
                        track = track,
                        isCurrent = track.id == currentMediaId,
                        separator = separator,
                        onClick = { if (selection.active) selection.toggle(track.id) else onPlayTracks(shown, groupStart + i) },
                        menuOpen = menuFor == track.id,
                        onOpenMenu = { menuFor = track.id },
                        onCloseMenu = { menuFor = null },
                        onPlayNext = onPlayNext,
                        onAddToQueue = onAddToQueue,
                        onAddToPlaylist = { onAddToPlaylist(listOf(it)) },
                        selected = if (selection.active) selection.isSelected(track.id) else null,
                        // The header above already shows the album's cover.
                        showCover = false,
                    )
                }
                first += group.tracks.size
            }
        }
    }
}

/**
 * The page's bar under the section's title: the way back, the page's [title] (an artist, a genre)
 * and an optional [action]. Without a title (album and playlist pages: their DetailHeader shows it)
 * it is the bar alone.
 */
@Composable
internal fun PageHeader(title: String?, subtitle: String?, onBack: () -> Unit, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().height(SongRowHeight).padding(end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_chevron_left), stringResource(R.string.action_back))
        }
        Column(Modifier.weight(1f)) {
            if (title != null) {
                Text(
                    text = title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        action?.invoke()
    }
}

// --- Rows -------------------------------------------------------------------------------------

/** «Shuffle all»: Música's «Aleatorio» row, for the songs of what is shown. */
@Composable
internal fun CollectionShuffleRow(separator: Color, onClick: () -> Unit) {
    ShuffleAllRow(
        separator = separator,
        onClick = onClick,
        label = stringResource(R.string.collection_shuffle_all),
        actionLabel = stringResource(R.string.collection_shuffle_all_description),
    )
}

/** A name alone (an artist, a genre): the song row's height and separator, no cover. */
@Composable
private fun NameRow(name: String, separator: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(SongRowHeight)
            .clickable(onClick = onClick)
            .drawBehind {
                val y = size.height - 0.5f
                drawLine(separator, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            }
            .padding(start = 16.dp, end = IndexWidth),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = name,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** An album, shaped like a song row: its cover, its name, and artist · year · songs below. */
@Composable
private fun AlbumRow(album: Album, songCount: Int, showArtist: Boolean, separator: Color, onClick: () -> Unit) {
    CoverRow(
        title = album.title ?: stringResource(R.string.unknown_album),
        subtitle = albumSubtitle(album, songCount, showArtist),
        separator = separator,
        onClick = onClick,
    ) {
        ArtworkImage(artworkUri = album.artworkUri, size = SongRowHeight)
    }
}

/**
 * A collection shaped like a song row (Álbumes, Playlists): [thumbnail] filling the row's height at
 * the left edge, the [title] (bold) over the [subtitle], an optional [trailing] control, a hairline
 * separator and room for the alphabet index.
 */
@Composable
internal fun CoverRow(
    title: String,
    subtitle: String?,
    separator: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    thumbnail: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(SongRowHeight)
            .clickable(onClick = onClick)
            .drawBehind {
                val y = size.height - 0.5f
                drawLine(separator, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            }
            .padding(end = IndexWidth),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        thumbnail()
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Artist · year · N songs (the artist when [showArtist]; the year when known). */
@Composable
private fun albumSubtitle(album: Album, songCount: Int, showArtist: Boolean): String =
    listOfNotNull(
        if (showArtist) album.artist ?: stringResource(R.string.unknown_artist) else null,
        album.year?.toString(),
        pluralStringResource(R.plurals.library_track_count, songCount, songCount),
    ).joinToString(" · ")

/** The letter sections of names already in list order (unknown, null, under "#"). */
private fun letterSections(names: List<String?>): List<TrackSection> {
    val sections = ArrayList<TrackSection>()
    names.forEachIndexed { i, name ->
        val label = name?.let(TitleOrder::sectionOf) ?: TrackSection.OTHER
        val last = sections.lastOrNull()
        if (last?.label == label) sections[sections.lastIndex] = last.copy(size = last.size + 1)
        else sections += TrackSection(label, i, 1)
    }
    return sections
}
