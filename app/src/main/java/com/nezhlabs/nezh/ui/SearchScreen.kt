package com.nezhlabs.nezh.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import com.nezhlabs.nezh.ui.theme.accentCheckboxColors
import com.nezhlabs.nezh.ui.theme.accentForeground

/** Typing pauses this long before the library is searched; a newer query cancels an older one. */
private const val SEARCH_DELAY_MS = 200L

/** The results of a query, grouped by artist ([searchGroups]), and the library version they were found in. */
private class SearchResults(val tracks: List<Track>, val groups: List<ArtistGroup>) {
    /** Every match, in the order shown: the queue «Reproducir coincidencias» plays. */
    val queue: List<Track> = groups.flatMap { it.tracks }
}

/**
 * Buscar: the library's songs whose title, artist, album or file name match what is typed
 * ([search]), grouped by artist ([searchGroups]), with the same rows and menus as Música.
 *
 * Tapping a song replaces the queue ([onPlayTracks]) and plays it first: with [playMatches] (the
 * «Reproducir coincidencias» checkbox) the queue is every match in the order shown, starting at
 * that song; without it, the song alone. The query is kept while another section is shown.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchScreen(
    library: LibraryState,
    currentMediaId: String?,
    playMatches: Boolean,
    onPlayMatchesChange: (Boolean) -> Unit,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    modifier: Modifier = Modifier,
    onAddToPlaylist: (List<Track>) -> Unit = {},
    /** False while Now Playing covers it: Back is then Now Playing's. */
    backEnabled: Boolean = true,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val selection = rememberSongSelection()
    // Other results: what was selected may no longer be shown. Only when the query changes: a
    // recreation (rotation) brings the same query and its selection back.
    var selectedFor by rememberSaveable { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query != selectedFor) {
            selection.clear()
            selectedFor = query
        }
    }
    val tracks = library.tracks
    var results by remember { mutableStateOf<SearchResults?>(null) }
    // Off the main thread: the searchable text once per version of the library, then each query.
    LaunchedEffect(tracks) {
        val index = withContext(Dispatchers.Default) { searchIndex(tracks) }
        snapshotFlow { query }.collectLatest { typed ->
            if (typed.isBlank()) {
                results = null
                return@collectLatest
            }
            delay(SEARCH_DELAY_MS)
            results = withContext(Dispatchers.Default) { SearchResults(tracks, searchGroups(tracks, search(index, typed))) }
        }
    }
    // Results of another version of the library are never shown (nor played): they may be stale.
    // Compared by content, as the effect's key is: the library gives an equal list in a new
    // instance on updates that change no track (a scan starting or ending), and the effect, not
    // restarted for it, would never stamp results with that instance.
    val shown = results?.takeIf { it.tracks == tracks && query.isNotBlank() }
    KeepSelectionWithin(selection, shown?.queue) { it.id }
    val keyboard = LocalSoftwareKeyboardController.current
    var menuFor by remember { mutableStateOf<String?>(null) }

    val showCheckbox = !(library.loaded && tracks.isEmpty())
    // What is said instead of results; null while searching or when there are results.
    val message = when {
        library.loaded && tracks.isEmpty() ->
            stringResource(if (library.folders.isEmpty()) R.string.library_empty_no_folders else R.string.library_empty_no_tracks)
        query.isBlank() -> stringResource(R.string.search_prompt)
        shown != null && shown.queue.isEmpty() -> stringResource(R.string.search_no_results, query.trim())
        else -> null
    }
    val found = shown?.takeIf { message == null }
    val separator = MaterialTheme.colorScheme.outlineVariant
    val unknownArtist = stringResource(R.string.unknown_artist)

    val field = @Composable {
        // Material 3's search bar: a pill, filled with the surface container colour, no outline.
        TextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            singleLine = true,
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                cursorColor = accentForeground,
            ),
            placeholder = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
            trailingIcon = if (query.isEmpty()) null else {
                {
                    IconButton(onClick = { query = "" }) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_clear))
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        )
    }
    val playMatchesRow = @Composable { PlayMatchesRow(checked = playMatches, onCheckedChange = onPlayMatchesChange) }
    val selectionBar = @Composable { results: SearchResults ->
        SelectionBar(selection, backEnabled) {
            SelectionAction(selection, R.string.action_add_to_playlist) {
                onAddToPlaylist(selection.chosen(results.queue) { it.id })
                selection.end()
            }
        }
    }
    val countRow = @Composable { results: SearchResults ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = pluralStringResource(R.plurals.library_track_count, results.queue.size, results.queue.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 4.dp),
            )
            SelectButton(selection)
        }
    }

    /** The results, grouped by artist under sticky headers. */
    fun LazyListScope.songs(results: SearchResults) {
        var first = 0 // position in results.queue of the group's first song
        results.groups.forEachIndexed { g, group ->
            val groupStart = first
            stickyHeader(key = "artist-$g", contentType = "artist") { LetterHeader(group.artist ?: unknownArtist) }
            itemsIndexed(group.tracks, key = { _, track -> track.id }, contentType = { _, _ -> "song" }) { i, track ->
                SongRow(
                    track = track,
                    isCurrent = track.id == currentMediaId,
                    separator = separator,
                    onClick = {
                        when {
                            selection.active -> selection.toggle(track.id)
                            playMatches -> onPlayTracks(results.queue, groupStart + i)
                            else -> onPlayTracks(listOf(track), 0)
                        }
                    },
                    menuOpen = menuFor == track.id,
                    onOpenMenu = { menuFor = track.id },
                    onCloseMenu = { menuFor = null },
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onAddToPlaylist = { onAddToPlaylist(listOf(it)) },
                    selected = if (selection.active) selection.isSelected(track.id) else null,
                )
            }
            first += group.tracks.size
        }
    }

    BoxWithConstraints(modifier = modifier) {
        if (maxHeight >= FixedSearchHeaderMinHeight) {
            // The field, the checkbox and the count stay in place; only the results scroll.
            Column(modifier = Modifier.fillMaxSize()) {
                field()
                if (showCheckbox) playMatchesRow()
                when {
                    message != null -> EmptyMessage(message)
                    found != null -> {
                        if (selection.active) selectionBar(found) else countRow(found)
                        LazyColumn(modifier = Modifier.fillMaxSize()) { songs(found) }
                    }
                }
            }
        } else {
            // Too short for that (a phone in landscape): the field, the checkbox and the count
            // scroll away with the results. Only the selection bar stays, with its actions at hand.
            Column(modifier = Modifier.fillMaxSize()) {
                if (found != null && selection.active) selectionBar(found)
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    item(key = "field", contentType = "field") { field() }
                    if (showCheckbox) item(key = "play-matches", contentType = "play-matches") { playMatchesRow() }
                    when {
                        message != null -> item(key = "message", contentType = "message") { EmptyMessage(message) }
                        found != null -> {
                            if (!selection.active) item(key = "count", contentType = "count") { countRow(found) }
                            songs(found)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Below this height Buscar's field, checkbox and count scroll with the results. Together they take
 * about 170 dp: in less than this they would leave the results room for fewer than three songs.
 */
private val FixedSearchHeaderMinHeight = 360.dp

/** «Reproducir coincidencias»: a discreet checkbox row under the search field. */
@Composable
private fun PlayMatchesRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(colors = accentCheckboxColors(), checked = checked, onCheckedChange = null, modifier = Modifier.minimumInteractiveComponentSize())
        Text(
            text = stringResource(R.string.search_play_matches),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
