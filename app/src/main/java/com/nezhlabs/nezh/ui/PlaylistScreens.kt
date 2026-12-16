package com.nezhlabs.nezh.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import com.nezhlabs.nezh.library.db.PlaylistSummary
import com.nezhlabs.nezh.library.playlist.MAX_DESCRIPTION_LENGTH
import com.nezhlabs.nezh.library.playlist.exports.ExportFormat
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExporter
import com.nezhlabs.nezh.library.playlist.exports.PlaylistRestorer
import com.nezhlabs.nezh.library.playlist.imports.PlaylistImporter
import com.nezhlabs.nezh.library.playlist.limitDescription
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import com.nezhlabs.nezh.ui.theme.accentOutlinedTextFieldColors
import com.nezhlabs.nezh.ui.theme.accentTextButtonColors

// Playlists: the list of the user's playlists (manual order) and a playlist's page with its entries
// (manual order, duplicates allowed). Everything is read from Room through PlaylistStore only while
// shown; edits go to PlaylistStore by id. Playing goes through the existing queue (PlayerConnection).

/** What the Playlists screens read and do; wired in MainActivity. */
data class PlaylistActions(
    /** Collected only while a screen showing playlists is composed. */
    val observePlaylists: () -> Flow<List<PlaylistSummary>> = { emptyFlow() },
    val observeEntries: (playlistId: String) -> Flow<List<PlaylistEntryEntity>> = { emptyFlow() },
    /** Creates an empty playlist; [onCreated] gets its id once it is saved. */
    val onCreate: (name: String, onCreated: (String) -> Unit) -> Unit = { _, _ -> },
    /** Creates a playlist with [tracks] (from «Agregar a playlist»); the screen stays where it is. */
    val onCreateWithTracks: (name: String, tracks: List<Track>) -> Unit = { _, _ -> },
    val onRename: (playlistId: String, name: String) -> Unit = { _, _ -> },
    /** Sets the description as typed (PlaylistStore trims it; blank: none). */
    val onSetDescription: (playlistId: String, description: String) -> Unit = { _, _ -> },
    val onDelete: (playlistId: String) -> Unit = {},
    /**
     * Moves a playlist right after [afterId]; null: to the start. [onRejected] runs if nothing was
     * moved (failed, or stale), so the list drops the order it showed in advance.
     */
    val onMovePlaylist: (playlistId: String, afterId: String?, onRejected: () -> Unit) -> Unit = { _, _, _ -> },
    val onAddTracks: (playlistId: String, playlistName: String, tracks: List<Track>) -> Unit = { _, _, _ -> },
    val onRemoveEntries: (playlistId: String, entryIds: List<String>) -> Unit = { _, _ -> },
    /** Moves an entry right after [afterEntryId] of its playlist; null: to the start. [onRejected]: as for playlists. */
    val onMoveEntry: (entryId: String, afterEntryId: String?, onRejected: () -> Unit) -> Unit = { _, _, _ -> },
    /** Plays the playlist's available songs in their saved order, from [startEntryId] (null: the first). */
    val onPlay: (playlistId: String, startEntryId: String?) -> Unit = { _, _ -> },
    /** «aleatorio» of the playlist's available songs. */
    val onShuffle: (playlistId: String) -> Unit = {},
    /** An action on an entry whose song is not in the library: only a notice. */
    val onUnavailable: () -> Unit = {},
    /** Makes [image] (from [rememberCoverPicker]) the playlist's cover; a failure keeps the previous one. */
    val onSetCover: (playlistId: String, image: Uri) -> Unit = { _, _ -> },
    /** Back to no cover of its own. */
    val onRemoveCover: (playlistId: String) -> Unit = {},
    /** The URI ArtworkImage shows a playlist's cover file (`coverFile`) from. */
    val coverUri: (coverFile: String) -> String? = { null },
    /** «Importar playlist» (app-wide, see PlaylistImport); null: not offered. */
    val importer: PlaylistImporter? = null,
    /** «Exportar» in each playlist's menu (app-wide, see PlaylistExporter); null: not offered. */
    val exporter: PlaylistExporter? = null,
    /** «Nueva playlist» › restore a `.nezhplaylist` backup (app-wide, see PlaylistRestorer); null: not offered. */
    val restorer: PlaylistRestorer? = null,
)

/**
 * The Playlists section: the list (with «Favorites» at its top), or the page of the playlist or of
 * the favorites opened from it ([backEnabled] false while Now Playing covers it: Back is then Now
 * Playing's). The favorites come from the main screen (LocalFavorites).
 */
@Composable
internal fun PlaylistsSection(
    library: LibraryState,
    currentMediaId: String?,
    backEnabled: Boolean,
    actions: PlaylistActions,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (List<Track>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var favoritesOpen by rememberSaveable { mutableStateOf(false) }
    val favorites = LocalFavorites.current
    // The open playlist once the list has shown it: a playlist just created is opened before the
    // list includes it, so missing means deleted only after it was seen.
    var seenId by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = backEnabled && openId != null) { openId = null }
    BackHandler(enabled = backEnabled && favoritesOpen) { favoritesOpen = false }
    // The store's flows: collected while this section is shown, not recreated by recompositions.
    val playlists by remember { actions.observePlaylists() }.collectAsState(initial = null)
    val open = openId?.let { id -> playlists?.firstOrNull { it.id == id } }
    if (open != null) seenId = open.id
    // An imported playlist is opened like a new one, even if the Activity was recreated meanwhile.
    val startImport = actions.importer?.let { importer -> rememberPlaylistImport(importer, onOpen = { openId = it }) }
    // So is a restored one.
    val startRestore = actions.restorer?.let { restorer -> rememberPlaylistRestore(restorer, onOpen = { openId = it }) }
    Box(modifier) {
        when {
            favoritesOpen && favorites != null -> FavoritesPage(
                favorites, library, currentMediaId, onPlayNext, onAddToQueue, onAddToPlaylist,
                onUnavailable = actions.onUnavailable,
                onBack = { favoritesOpen = false },
            )
            // Until the favorites are read again (after a recreation): the list waits.
            favoritesOpen -> Unit
            open != null -> PlaylistPage(open, library, currentMediaId, backEnabled, actions, onPlayNext, onAddToQueue, onAddToPlaylist, onBack = { openId = null })
            // Deleted meanwhile: back to the list (or, just created or still loading, wait for it).
            openId != null -> if (playlists != null && seenId == openId) LaunchedEffect(openId) { openId = null }
            // «Nueva playlist» at once; the playlists (and «none yet») once read.
            else -> PlaylistList(playlists, actions, onImport = startImport, onRestore = startRestore, favoriteCount = favorites?.list?.size, onOpenFavorites = { favoritesOpen = true }, onOpen = { openId = it })
        }
    }
}

// --- The list -----------------------------------------------------------------------------------

/**
 * «Favorites» ([favoriteCount] songs, null: not read yet), then the playlists in their order (null:
 * not read yet), after «Nueva playlist». That offers an empty playlist (named here) or, when
 * [onImport] is given, importing one from a file.
 */
@Composable
private fun PlaylistList(
    loaded: List<PlaylistSummary>?,
    actions: PlaylistActions,
    onImport: (() -> Unit)?,
    onRestore: (() -> Unit)?,
    favoriteCount: Int?,
    onOpenFavorites: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val playlists = loaded.orEmpty()
    val separator = MaterialTheme.colorScheme.outlineVariant
    // The dialogs that take text survive a recreation (a rotation), with what was typed; renaming
    // keeps the playlist's id, looked up again once the list is loaded.
    var choosing by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    val renaming = renamingId?.let { id -> playlists.firstOrNull { it.id == id } }
    // Gone meanwhile (deleted elsewhere): nothing to rename.
    LaunchedEffect(loaded, renamingId) { if (loaded != null && renamingId != null && renaming == null) renamingId = null }
    var deleting by remember { mutableStateOf<PlaylistSummary?>(null) }
    // The format chooser survives a recreation, as the other dialogs do; gone meanwhile: nothing to export.
    var exportingId by rememberSaveable { mutableStateOf<String?>(null) }
    val exporting = exportingId?.let { id -> playlists.firstOrNull { it.id == id } }
    LaunchedEffect(loaded, exportingId) { if (loaded != null && exportingId != null && exporting == null) exportingId = null }
    actions.exporter?.let { ExportLaunchers(it) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    // The order shown: the saved one, with a move just made applied until the saved one catches up
    // (or back to the saved one if the move is rejected: then nothing changes in Room).
    var shown by remember(playlists) { mutableStateOf(playlists) }
    val saved by rememberUpdatedState(playlists)
    val listState = rememberLazyListState()
    val reorder = rememberRowReorder(listState, rows = shown, count = shown.size, enabled = shown.size > 1) { from, to ->
        val moved = shown.moved(from, to)
        shown = moved
        actions.onMovePlaylist(moved[to].id, moved.getOrNull(to - 1)?.id) { shown = saved }
    }
    val newPlaylist = { if (onImport != null || onRestore != null) choosing = true else creating = true }
    // Until Room has read the playlists, «Nueva playlist» alone, outside the list. The list is not
    // measured before its rows exist: a position brought back by a recreation (a rotation) would be
    // clamped to that one row and lost.
    if (loaded == null) {
        Column {
            FavoritesRow(favoriteCount, separator, onClick = onOpenFavorites)
            ActionRow(stringResource(R.string.playlists_new), separator, onClick = newPlaylist)
        }
    } else LazyColumn(state = listState, userScrollEnabled = !reorder.dragging, modifier = Modifier.fillMaxSize().then(reorder.gestures)) {
        item(key = "favorites", contentType = "action") {
            FavoritesRow(favoriteCount, separator, onClick = onOpenFavorites)
        }
        item(key = "new", contentType = "action") {
            ActionRow(stringResource(R.string.playlists_new), separator, onClick = newPlaylist)
        }
        if (shown.isEmpty()) {
            item(key = "empty", contentType = "empty") { Hint(stringResource(R.string.playlists_empty)) }
        }
        items(count = shown.size, key = { it }, contentType = { "playlist" }) { slot ->
            val playlist = shown[reorder.sourceAt(slot)]
            CoverRow(
                title = playlist.name,
                subtitle = pluralStringResource(R.plurals.library_track_count, playlist.entryCount, playlist.entryCount),
                separator = separator,
                onClick = { if (!reorder.dragging) onOpen(playlist.id) },
                modifier = with(reorder) { Modifier.reorderableRow(slot, MaterialTheme.colorScheme.surfaceContainerHighest) },
                trailing = {
                    OptionsButton(stringResource(R.string.playlist_options, playlist.name), menuFor == playlist.id, { menuFor = playlist.id }, { menuFor = null }) {
                        MenuItem(R.string.action_play) { actions.onPlay(playlist.id, null) }
                        MenuItem(R.string.collection_shuffle_all) { actions.onShuffle(playlist.id) }
                        MenuItem(R.string.action_rename) { renamingId = playlist.id }
                        if (actions.exporter != null) MenuItem(R.string.action_export) { exportingId = playlist.id }
                        MenuItem(R.string.action_delete) { deleting = playlist }
                    }
                },
            ) { PlaylistThumbnail(coverUri = playlist.coverFile?.let(actions.coverUri)) }
        }
    }

    if (choosing && (onImport != null || onRestore != null)) {
        NewPlaylistDialog(
            onEmpty = { choosing = false; creating = true },
            onImport = onImport?.let { { choosing = false; it() } },
            onRestore = onRestore?.let { { choosing = false; it() } },
            onDismiss = { choosing = false },
        )
    }
    if (creating) {
        NameDialog(R.string.playlists_new, R.string.playlist_create, initial = "", onDismiss = { creating = false }) { name ->
            creating = false
            actions.onCreate(name, onOpen)
        }
    }
    renaming?.let { playlist ->
        NameDialog(R.string.playlist_rename_title, R.string.action_save, initial = playlist.name, onDismiss = { renamingId = null }) { name ->
            renamingId = null
            actions.onRename(playlist.id, name)
        }
    }
    if (exporting != null && actions.exporter != null) {
        val fallback = stringResource(R.string.export_file_name_fallback)
        ExportDialog(exporting.name, onDismiss = { exportingId = null }) { format ->
            exportingId = null
            actions.exporter.start(exporting.id, exporting.name, format, fallback)
        }
    }
    deleting?.let { playlist ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.playlist_delete_title, playlist.name)) },
            text = { Text(stringResource(R.string.playlist_delete_message)) },
            confirmButton = {
                TextButton(colors = accentTextButtonColors(), onClick = {
                    deleting = null
                    actions.onDelete(playlist.id)
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(colors = accentTextButtonColors(), onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * A playlist's cover, [side] wide (a row's height, or its page's cover): its own image ([coverUri]),
 * shown as every cover is (ArtworkImage), else the neutral square with the playlist icon; also when
 * that image cannot be loaded (its file is gone or does not decode).
 */
@Composable
private fun PlaylistThumbnail(side: Dp = SongRowHeight, coverUri: String? = null) {
    if (coverUri != null) {
        ArtworkImage(coverUri, side) { PlaylistThumbnail(side) }
        return
    }
    Box(Modifier.size(side).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        Icon(
            painterResource(R.drawable.ic_playlist),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(side * 3 / 7),
        )
    }
}

// --- A playlist's page ----------------------------------------------------------------------------

/**
 * A playlist's page: its entries in their order (duplicates included; unavailable ones dimmed, from
 * their snapshots). Tapping one plays the playlist from it; a long press drags it; «Seleccionar»
 * chooses entries (not songs: each appearance on its own) to remove or to add to a playlist. Its
 * name and description are edited by tapping them in the header (not while selecting).
 */
@Composable
private fun PlaylistPage(
    playlist: PlaylistSummary,
    library: LibraryState,
    currentMediaId: String?,
    backEnabled: Boolean,
    actions: PlaylistActions,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddToPlaylist: (List<Track>) -> Unit,
    onBack: () -> Unit,
) {
    val entries by remember(playlist.id) { actions.observeEntries(playlist.id) }.collectAsState(initial = null)
    val separator = MaterialTheme.colorScheme.outlineVariant
    val tracksById = library.tracksById
    var menuFor by remember { mutableStateOf<String?>(null) }
    val selection = rememberSongSelection()
    KeepSelectionWithin(selection, entries) { it.entryId }
    // Survive a recreation (a rotation), with what was typed.
    var renaming by rememberSaveable { mutableStateOf(false) }
    var describing by rememberSaveable { mutableStateOf(false) }
    val pickCover = rememberCoverPicker { image -> actions.onSetCover(playlist.id, image) }
    Column(Modifier.fillMaxSize()) {
        val loaded = entries
        if (selection.active && loaded != null) {
            SelectionBar(selection, backEnabled) {
                SelectionAction(selection, R.string.action_delete) {
                    actions.onRemoveEntries(playlist.id, selection.chosen(loaded) { it.entryId }.map { it.entryId })
                    selection.end()
                }
                SelectionAction(selection, R.string.action_add_to_playlist) {
                    // Only songs in the library can be added; unavailable entries are left out.
                    val tracks = selection.chosen(loaded) { it.entryId }.mapNotNull { it.trackId?.let(tracksById::get) }
                    if (tracks.isEmpty()) actions.onUnavailable() else onAddToPlaylist(tracks)
                    selection.end()
                }
            }
        } else {
            PageHeader(title = null, subtitle = null, onBack, action = if (loaded.isNullOrEmpty()) null else ({ SelectButton(selection) }))
        }
        val count = pluralStringResource(R.plurals.library_track_count, playlist.entryCount, playlist.entryCount)
        if (loaded == null) return@Column
        var shown by remember(loaded) { mutableStateOf(loaded) }
        val saved by rememberUpdatedState(loaded)
        val listState = rememberLazyListState()
        val reorder = rememberRowReorder(listState, rows = shown, count = shown.size, enabled = shown.size > 1 && !selection.active) { from, to ->
            val moved = shown.moved(from, to)
            shown = moved
            actions.onMoveEntry(moved[to].entryId, moved.getOrNull(to - 1)?.entryId) { shown = saved }
        }
        LazyColumn(state = listState, userScrollEnabled = !reorder.dragging, modifier = Modifier.fillMaxSize().then(reorder.gestures)) {
            // Not an Int key: only the entries (keyed by position) can be dragged.
            item(key = "header", contentType = "header") {
                DetailHeader(
                    title = playlist.name,
                    secondary = playlist.description,
                    metadata = count,
                    editTitle = if (selection.active) null else HeaderEdit(stringResource(R.string.action_rename)) { renaming = true },
                    editSecondary = if (selection.active) null else HeaderEdit(stringResource(R.string.playlist_edit_description)) { describing = true },
                    secondaryHint = stringResource(R.string.playlist_add_description),
                ) { side ->
                    PageCover(
                        side = side,
                        coverUri = playlist.coverFile?.let(actions.coverUri),
                        editable = !selection.active,
                        onPick = pickCover,
                        onRemove = { actions.onRemoveCover(playlist.id) },
                    )
                }
            }
            if (shown.isEmpty()) {
                item(key = "empty", contentType = "empty") { Hint(stringResource(R.string.playlist_empty)) }
            } else {
                item(key = "shuffle", contentType = "shuffle") { CollectionShuffleRow(separator) { if (!selection.active) actions.onShuffle(playlist.id) } }
            }
            items(count = shown.size, key = { it }, contentType = { "entry" }) { slot ->
                val entry = shown[reorder.sourceAt(slot)]
                val track = entry.trackId?.let(tracksById::get)
                val unavailable = actions.onUnavailable
                val play = { if (track == null) unavailable() else actions.onPlay(playlist.id, entry.entryId) }
                SongRow(
                    track = track ?: entry.snapshotTrack(),
                    isCurrent = track != null && track.id == currentMediaId,
                    separator = separator,
                    onClick = {
                        when {
                            selection.active -> selection.toggle(entry.entryId)
                            !reorder.dragging -> play()
                        }
                    },
                    menuOpen = menuFor == entry.entryId,
                    onOpenMenu = { menuFor = entry.entryId },
                    onCloseMenu = { menuFor = null },
                    onPlayNext = { if (track == null) unavailable() else onPlayNext(track) },
                    onAddToQueue = { if (track == null) unavailable() else onAddToQueue(track) },
                    modifier = with(reorder) { Modifier.reorderableRow(slot, MaterialTheme.colorScheme.surfaceContainerHighest) },
                    available = track != null,
                    onPlay = play,
                    onRemoveFromPlaylist = { actions.onRemoveEntries(playlist.id, listOf(entry.entryId)) },
                    onAddToPlaylist = { if (track == null) unavailable() else onAddToPlaylist(listOf(track)) },
                    selected = if (selection.active) selection.isSelected(entry.entryId) else null,
                )
            }
        }
    }

    if (renaming) {
        NameDialog(R.string.playlist_rename_title, R.string.action_save, initial = playlist.name, onDismiss = { renaming = false }) { name ->
            renaming = false
            actions.onRename(playlist.id, name)
        }
    }
    if (describing) {
        DescriptionDialog(initial = playlist.description.orEmpty(), onDismiss = { describing = false }) { description ->
            describing = false
            actions.onSetDescription(playlist.id, description)
        }
    }
}

/**
 * A playlist page's cover, tapped to change it: with none yet, the image picker opens at once; with
 * one, a menu offers changing or removing it. Not while selecting songs ([editable] false).
 */
@Composable
private fun PageCover(side: Dp, coverUri: String?, editable: Boolean, onPick: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val description = stringResource(R.string.playlist_cover)
    val tap = if (!editable) Modifier else Modifier.clickable(onClickLabel = stringResource(R.string.playlist_change_cover), role = Role.Button) {
        if (coverUri == null) onPick() else menu = true
    }
    Box(Modifier.semantics { contentDescription = description }.then(tap)) {
        PlaylistThumbnail(side, coverUri)
        if (menu && editable) {
            DropdownMenu(expanded = true, onDismissRequest = { menu = false }) {
                with(MenuScope { menu = false }) {
                    MenuItem(R.string.playlist_change_cover, onPick)
                    MenuItem(R.string.playlist_remove_cover, onRemove)
                }
            }
        }
    }
}

/**
 * What an unavailable entry shows: its snapshot, shaped as a track for [SongRow]. Display only: it is
 * never played (an unavailable entry only shows a notice). An entry without a track is named by its
 * own entry id, which no library track has.
 */
private fun PlaylistEntryEntity.snapshotTrack() = Track(
    id = trackId ?: entryId,
    documentUri = "",
    title = titleSnapshot,
    relativePath = "",
    folder = FolderKey("", ""),
    artist = artistSnapshot,
    album = albumSnapshot,
)

// --- «Agregar a playlist» ---------------------------------------------------------------------------

/**
 * Adds [tracks] to the playlist chosen, or to a new one («Nueva playlist»: named, created with them,
 * and the screen stays where it is).
 */
@Composable
internal fun AddToPlaylistDialog(tracks: List<Track>, actions: PlaylistActions, onDismiss: () -> Unit) {
    val playlists by remember { actions.observePlaylists() }.collectAsState(initial = null)
    var naming by rememberSaveable { mutableStateOf(false) }
    if (naming) {
        NameDialog(R.string.playlists_new, R.string.playlist_create, initial = "", onDismiss = onDismiss) { name ->
            onDismiss()
            actions.onCreateWithTracks(name, tracks)
        }
        return
    }
    val separator = MaterialTheme.colorScheme.outlineVariant
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.action_add_to_playlist)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item(key = "new") { ActionRow(stringResource(R.string.playlists_new), separator) { naming = true } }
                items(playlists.orEmpty(), key = { it.id }) { playlist ->
                    CoverRow(
                        title = playlist.name,
                        subtitle = pluralStringResource(R.plurals.library_track_count, playlist.entryCount, playlist.entryCount),
                        separator = separator,
                        onClick = {
                            onDismiss()
                            actions.onAddTracks(playlist.id, playlist.name, tracks)
                        },
                    ) { PlaylistThumbnail(coverUri = playlist.coverFile?.let(actions.coverUri)) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(colors = accentTextButtonColors(), onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// --- Shared pieces ------------------------------------------------------------------------------

/** «Nueva playlist»: an empty one ([onEmpty], named next) or one imported from a file ([onImport], named in its preview). */
@Composable
private fun NewPlaylistDialog(onEmpty: () -> Unit, onImport: (() -> Unit)?, onRestore: (() -> Unit)?, onDismiss: () -> Unit) {
    val separator = MaterialTheme.colorScheme.outlineVariant
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.playlists_new)) },
        text = {
            Column {
                ActionRow(stringResource(R.string.playlist_new_empty), separator, stringResource(R.string.playlist_new_empty_hint), onEmpty)
                onImport?.let { ActionRow(stringResource(R.string.playlist_new_import), separator, stringResource(R.string.playlist_new_import_hint), it) }
                onRestore?.let { ActionRow(stringResource(R.string.playlist_new_restore), separator, stringResource(R.string.playlist_new_restore_hint), it) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(colors = accentTextButtonColors(), onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** «Exportar»: the two formats, each with what it keeps. */
@Composable
private fun ExportDialog(name: String, onDismiss: () -> Unit, onChoose: (ExportFormat) -> Unit) {
    val separator = MaterialTheme.colorScheme.outlineVariant
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.export_title, name)) },
        text = {
            Column {
                ActionRow(stringResource(R.string.export_m3u8), separator, stringResource(R.string.export_m3u8_hint)) { onChoose(ExportFormat.M3U8) }
                ActionRow(stringResource(R.string.export_backup), separator, stringResource(R.string.export_backup_hint)) { onChoose(ExportFormat.BACKUP) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(colors = accentTextButtonColors(), onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * The system's «Save as» for the pending export, opened once: a rotation while it shows opens nothing
 * again, and its answer reaches [exporter] through the launcher registered again.
 */
@Composable
private fun ExportLaunchers(exporter: PlaylistExporter) {
    val m3u8 = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.M3U8.mimeType)) { exporter.save(it) }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ExportFormat.BACKUP.mimeType)) { exporter.save(it) }
    val pending by exporter.pending.collectAsState()
    LaunchedEffect(pending) {
        val export = pending ?: return@LaunchedEffect
        if (export.requested) return@LaunchedEffect
        exporter.requested()
        try {
            (if (export.format == ExportFormat.M3U8) m3u8 else backup).launch(export.fileName)
        } catch (e: ActivityNotFoundException) {
            Log.e("PlaylistExport", "No app to save the export", e)
            exporter.save(null)
        }
    }
}

/**
 * «Restaurar un respaldo Nezh»: the system's document picker (any type: providers report it
 * inconsistently; the restorer checks the extension and the contents), a progress dialog while it
 * runs, and the restored playlist opened ([onOpen]), even after a recreation. Returns what starts it.
 */
@Composable
private fun rememberPlaylistRestore(restorer: PlaylistRestorer, onOpen: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restorer.restore(uri) }
    val busy by restorer.busy.collectAsState()
    val toOpen by restorer.pendingOpen.collectAsState()
    val open by rememberUpdatedState(onOpen)
    LaunchedEffect(toOpen) {
        toOpen?.let { id ->
            open(id)
            restorer.opened(id)
        }
    }
    if (busy) ProgressDialog(R.string.restore_in_progress, onCancel = null, title = R.string.playlist_new_restore)
    return {
        if (!busy) {
            try {
                pick.launch(arrayOf("*/*"))
            } catch (e: ActivityNotFoundException) {
                Log.e("PlaylistRestore", "No document picker available", e)
                Toast.makeText(context, R.string.error_picker_unavailable, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** A name for a playlist: never blank (the action is disabled until there is one). */
@Composable
private fun NameDialog(title: Int, confirm: Int, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    val valid = name.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                colors = accentOutlinedTextFieldColors(),
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.playlist_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                // The keyboard's Done confirms, as the button does: in landscape the keyboard leaves
                // no room for the dialog's buttons while typing.
                keyboardActions = KeyboardActions(onDone = { if (valid) onConfirm(name.trim()) }),
            )
        },
        confirmButton = { TextButton(colors = accentTextButtonColors(), onClick = { onConfirm(name.trim()) }, enabled = valid) { Text(stringResource(confirm)) } },
        dismissButton = { TextButton(colors = accentTextButtonColors(), onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** A playlist's description: several lines, up to MAX_DESCRIPTION_LENGTH (shown); saving it blank removes it. */
@Composable
private fun DescriptionDialog(initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.playlist_edit_description)) },
        text = {
            OutlinedTextField(
                colors = accentOutlinedTextFieldColors(),
                value = text,
                onValueChange = { text = limitDescription(it) },
                minLines = 3,
                maxLines = 8,
                supportingText = { Text(stringResource(R.string.playlist_description_counter, text.length, MAX_DESCRIPTION_LENGTH)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        },
        confirmButton = { TextButton(colors = accentTextButtonColors(), onClick = { onConfirm(text) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(colors = accentTextButtonColors(), onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** An action row shaped like a song row, as «Aleatorio» is: the playlist icon on an accent square. */
@Composable
private fun ActionRow(label: String, separator: Color, subtitle: String? = null, onClick: () -> Unit) {
    CoverRow(
        title = label,
        subtitle = subtitle,
        separator = separator,
        onClick = onClick,
        modifier = Modifier.semantics { role = Role.Button },
    ) {
        Box(Modifier.size(SongRowHeight).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_playlist),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    )
}

/** The ⋮ button of a row and its menu ([content]: [MenuItem]s, each closing the menu). */
@Composable
private fun OptionsButton(description: String, open: Boolean, onOpen: () -> Unit, onClose: () -> Unit, content: @Composable MenuScope.() -> Unit) {
    Box {
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = SongRowHeight)
                .clickable(onClick = onOpen)
                .semantics { role = Role.Button },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_more_vert),
                contentDescription = description,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (open) DropdownMenu(expanded = true, onDismissRequest = onClose) { MenuScope(onClose).content() }
    }
}

private class MenuScope(val close: () -> Unit)

@Composable
private fun MenuScope.MenuItem(label: Int, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
        close()
        onClick()
    })
}

/** [this] with the item at [from] moved to [to]. */
private fun <T> List<T>.moved(from: Int, to: Int): List<T> = toMutableList().apply { add(to, removeAt(from)) }

// --- Reordering by long press and drag (as in the queue) -------------------------------------------

/** A row being dragged: [from] its position in [rows], the list shown when the drag began. */
@Stable
private class RowDrag(val from: Int, val rows: Any) {
    var dy by mutableFloatStateOf(0f)
    var pointerY by mutableFloatStateOf(0f)
}

/**
 * Long press and drag over the rows of a LazyColumn whose reorderable rows are keyed by their
 * position 0 until [count] (other items use other keys), with the queue's drag math (dragTarget,
 * dragSourceAt); "Subir"/"Bajar" for accessibility services. [onMove] gets positions in [rows].
 */
private class RowReorder(
    val gestures: Modifier,
    private val drag: RowDrag?,
    private val positions: (RowDrag) -> DragPositions?,
    private val rowPx: Float,
    private val count: Int,
    private val enabled: Boolean,
    private val moveUp: String,
    private val moveDown: String,
    private val onMove: (Int, Int) -> Unit,
) {
    val dragging: Boolean get() = drag != null

    /** Position in the rows of the row shown at [slot] while one is held over the list. */
    fun sourceAt(slot: Int): Int {
        val p = drag?.let(positions) ?: return slot
        return dragSourceAt(slot, p.from, p.target)
    }

    /** The held row's lift and offset, and the accessibility moves. */
    fun Modifier.reorderableRow(slot: Int, liftedBackground: Color): Modifier {
        val held = drag?.takeIf { it.from == slot && positions(it) != null }
        val moves = this.semantics {
            customActions = listOfNotNull(
                if (enabled && slot > 0) CustomAccessibilityAction(moveUp) { onMove(slot, slot - 1); true } else null,
                if (enabled && slot < count - 1) CustomAccessibilityAction(moveDown) { onMove(slot, slot + 1); true } else null,
            )
        }
        if (held == null) return moves
        return moves
            .zIndex(1f)
            .graphicsLayer {
                val p = positions(held)
                translationY = if (p == null) 0f else held.dy - (p.target - p.from) * rowPx
            }
            .background(liftedBackground)
    }
}

@Composable
private fun rememberRowReorder(listState: LazyListState, rows: Any, count: Int, enabled: Boolean, onMove: (Int, Int) -> Unit): RowReorder {
    val rowPx = with(LocalDensity.current) { SongRowHeight.toPx() }
    val haptics = LocalHapticFeedback.current
    var drag by remember { mutableStateOf<RowDrag?>(null) }
    // New rows end a drag: its positions may no longer be valid.
    LaunchedEffect(rows) { drag = null }
    val positions = { d: RowDrag -> dragPositions(d.rows, rows, d.from, d.dy, rowPx, 0, count) }
    // Scrolls while a row is held near the top or bottom edge, so it can travel the whole list.
    LaunchedEffect(drag) {
        val d = drag ?: return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val height = listState.layoutInfo.viewportSize.height.toFloat()
            val speed = when {
                d.pointerY < rowPx -> -(rowPx - d.pointerY) / rowPx * MAX_DRAG_SCROLL_PX_PER_FRAME
                d.pointerY > height - rowPx -> (d.pointerY - (height - rowPx)) / rowPx * MAX_DRAG_SCROLL_PX_PER_FRAME
                else -> 0f
            }
            if (speed != 0f) d.dy += listState.scrollBy(speed)
        }
    }
    val gestures = Modifier.pointerInput(rows, rowPx, enabled) {
        if (!enabled) return@pointerInput
        detectDragGesturesAfterLongPress(
            onDragStart = { offset ->
                val position = listState.layoutInfo.visibleItemsInfo
                    .firstOrNull { offset.y.toInt() in it.offset until it.offset + it.size }
                    ?.key as? Int
                if (position != null) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    drag = RowDrag(position, rows).also { it.pointerY = offset.y }
                }
            },
            onDrag = { change, amount ->
                drag?.let {
                    change.consume()
                    it.dy += amount.y
                    it.pointerY = change.position.y
                }
            },
            onDragEnd = {
                drag?.let(positions)?.let { p -> if (p.target != p.from) onMove(p.from, p.target) }
                drag = null
            },
            onDragCancel = { drag = null },
        )
    }
    return RowReorder(
        gestures, drag, positions, rowPx, count, enabled,
        stringResource(R.string.action_move_up), stringResource(R.string.action_move_down), onMove,
    )
}

private const val MAX_DRAG_SCROLL_PX_PER_FRAME = 24f
