package com.nezhlabs.nezh.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.db.FavoriteEntity
import com.nezhlabs.nezh.library.favorites.FavoriteRow
import com.nezhlabs.nezh.library.favorites.favoriteRows
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

// Favorites: songs the user marked from a song's ⋮ menu, reached from the top of Playlists. Read
// from Room (FavoritesStore) while the screen is shown; edits go to the store by track id. Playing
// goes through the existing queue (PlayerConnection), as a playlist's songs do.

/** What the favorites screens read and do; wired in MainActivity. */
data class FavoriteActions(
    /** Collected while the main screen is shown. */
    val observe: () -> Flow<List<FavoriteEntity>> = { emptyFlow() },
    val onAdd: (Track) -> Unit = {},
    val onRemove: (Track) -> Unit = {},
    /** Plays the available favorites of [rows] in that order, from [startTrackId] (null: the first). */
    val onPlay: (rows: List<FavoriteRow>, startTrackId: String?) -> Unit = { _, _ -> },
    /** «Shuffle all» of the available favorites of [rows]. */
    val onShuffle: (rows: List<FavoriteRow>) -> Unit = {},
)

/** The favorites as Room has them now, and what can be done with them. */
@Immutable
internal class Favorites(val list: List<FavoriteEntity>, val actions: FavoriteActions) {
    private val ids: Set<String> = list.mapTo(HashSet()) { it.trackId }
    operator fun contains(trackId: String): Boolean = trackId in ids
}

/**
 * The favorites for every song row's menu (and the Favorites page), provided by the main screen
 * once Room has read them; null (no favorites entry in the menus) until then and outside it.
 */
internal val LocalFavorites = compositionLocalOf<Favorites?> { null }

/** «Favorites» at the top of Playlists: the heart on an accent square, and how many songs. */
@Composable
internal fun FavoritesRow(count: Int?, separator: Color, onClick: () -> Unit) {
    CoverRow(
        title = stringResource(R.string.favorites),
        subtitle = count?.let { pluralStringResource(R.plurals.library_track_count, it, it) },
        separator = separator,
        onClick = onClick,
        modifier = Modifier.semantics { role = Role.Button },
    ) {
        Box(Modifier.size(SongRowHeight).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_favorite),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/**
 * The Favorites page: every favorite in library title order, unavailable ones dimmed (from their
 * snapshots). Tapping a song plays the available favorites from it; «Shuffle all» plays them in
 * shuffle order. Each row has the usual song menu, where «Remove from Favorites» takes it away.
 */
@Composable
internal fun FavoritesPage(
    favorites: Favorites,
    library: LibraryState,
    currentMediaId: String?,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (List<Track>) -> Unit,
    onUnavailable: () -> Unit,
    onBack: () -> Unit,
) {
    val rows = remember(favorites.list, library.tracksById) { favoriteRows(favorites.list, library.tracksById) }
    val separator = MaterialTheme.colorScheme.outlineVariant
    var menuFor by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(
            title = stringResource(R.string.favorites),
            subtitle = pluralStringResource(R.plurals.library_track_count, rows.size, rows.size),
            onBack = onBack,
        )
        LazyColumn(state = rememberLazyListState(), modifier = Modifier.fillMaxSize()) {
            if (rows.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    Text(
                        text = stringResource(R.string.favorites_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    )
                }
            } else {
                item(key = "shuffle", contentType = "shuffle") { CollectionShuffleRow(separator) { favorites.actions.onShuffle(rows) } }
            }
            items(count = rows.size, key = { rows[it].track.id }, contentType = { "favorite" }) { index ->
                val (track, available) = rows[index]
                SongRow(
                    track = track,
                    isCurrent = available && track.id == currentMediaId,
                    separator = separator,
                    onClick = { if (available) favorites.actions.onPlay(rows, track.id) else onUnavailable() },
                    menuOpen = menuFor == track.id,
                    onOpenMenu = { menuFor = track.id },
                    onCloseMenu = { menuFor = null },
                    onPlayNext = { if (available) onPlayNext(it) else onUnavailable() },
                    onAddToQueue = { if (available) onAddToQueue(it) else onUnavailable() },
                    available = available,
                    onAddToPlaylist = { if (available) onAddToPlaylist(listOf(it)) else onUnavailable() },
                )
            }
        }
    }
}
