package com.nezhlabs.nezh.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.FolderStatus
import com.nezhlabs.nezh.library.LibraryFolder
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.ui.theme.accentForeground
import com.nezhlabs.nezh.ui.theme.accentTextButtonColors

/** Height of every track row in the library and the queue (uniform rows keep reordering simple). */
internal val TrackRowHeight = 64.dp

@Composable
internal fun LibraryTab(
    library: LibraryState,
    currentMediaId: String?,
    onTrackClick: (Int) -> Unit,
    onShuffleAll: () -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    onAddFolder: () -> Unit,
    modifier: Modifier = Modifier,
    onAddToPlaylist: (List<Track>) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    /** False while Now Playing covers it: Back is then Now Playing's. */
    backEnabled: Boolean = true,
) {
    val selection = rememberSongSelection()
    KeepSelectionWithin(selection, library.tracks.takeIf { library.loaded }) { it.id }
    Column(modifier = modifier) {
        // A scan is shown by the screen's own ribbon (ScanRibbon), not here.
        when {
            !library.loaded -> Unit
            library.folders.isEmpty() -> EmptyMessage(
                text = stringResource(R.string.library_empty_no_folders),
                actionLabel = stringResource(R.string.action_add_folder),
                onAction = onAddFolder,
            )
            // While the first scan has found nothing yet, "no songs" would be wrong: nothing until it ends.
            library.tracks.isEmpty() -> if (!library.isScanning) EmptyMessage(text = stringResource(R.string.library_empty_no_tracks))
            else -> {
                if (selection.active) {
                    SelectionBar(selection, backEnabled) {
                        SelectionAction(selection, R.string.action_add_to_playlist) {
                            onAddToPlaylist(selection.chosen(library.tracks) { it.id })
                            selection.end()
                        }
                    }
                } else {
                    LibraryHeader(trackCount = library.tracks.size, selection)
                }
                LibrarySongList(
                    library = library,
                    currentMediaId = currentMediaId,
                    onTrackClick = onTrackClick,
                    onShuffleAll = onShuffleAll,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onAddToPlaylist = onAddToPlaylist,
                    listState = listState,
                    selection = selection,
                )
            }
        }
    }
}

/**
 * Música's metadata, right under the section's title, as one line at the left: how many songs
 * (secondary), «·», and «Seleccionar», a text action in the accent color (no button shape). No bar
 * of its own: no background, and only [LibraryHeaderHeight] tall.
 *
 * Seleccionar's touch area is 48 dp tall all the same: Compose widens a touch target smaller than
 * that. The 4 dp it gains above its row are the end of the title bar under the title, where nothing
 * else takes taps («Ahora suena» is at the other end, and its own 48 dp end 4 dp before anyway).
 */
@Composable
private fun LibraryHeader(trackCount: Int, selection: SongSelection) {
    Row(
        modifier = Modifier.fillMaxWidth().height(LibraryHeaderHeight).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = pluralStringResource(R.plurals.library_track_count, trackCount, trackCount),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // Only a visual separator: TalkBack reads the count, then the button.
        Text(
            text = "·",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp).clearAndSetSemantics {},
        )
        Text(
            text = stringResource(R.string.action_select),
            style = MaterialTheme.typography.labelLarge,
            color = accentForeground,
            maxLines = 1,
            modifier = Modifier
                .fillMaxHeight()
                .clickable(role = Role.Button, onClick = selection::start)
                .wrapContentHeight()
                .padding(horizontal = 6.dp),
        )
    }
}

/** Música's metadata row: compact, yet with Seleccionar's touch area clear of the title bar's button. */
private val LibraryHeaderHeight = 40.dp

/** Artist · album, or the folder the file is in when the tags have neither. */
internal fun Track.subtitle(): String =
    listOfNotNull(performer, album).joinToString(" · ").ifEmpty { relativePath.substringBeforeLast('/') }

@Composable
internal fun SectionHeader(
    label: String,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 16.dp, end = 8.dp)
            .height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = accentForeground,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

/**
 * One track: cover, title and subtitle, with optional trailing actions. The current track is
 * marked with a tinted background and a bold, primary-colored title, and announced as such.
 */
@Composable
internal fun TrackRow(
    title: String,
    subtitle: String?,
    artworkUri: String?,
    isCurrent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val nowPlaying = if (isCurrent) stringResource(R.string.now_playing_indicator) else null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(TrackRowHeight)
            .background(background)
            .clickable(onClick = onClick)
            .semantics { if (nowPlaying != null) stateDescription = nowPlaying }
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkImage(artworkUri = artworkUri, size = 40.dp)
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = titleOrUntitled(title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.Bold else null,
                color = if (isCurrent) accentForeground else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

@Composable
internal fun FoldersTab(
    library: LibraryState,
    onAddFolder: () -> Unit,
    onReauthorize: (LibraryFolder) -> Unit,
    onRemove: (LibraryFolder) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingRemoval by remember { mutableStateOf<LibraryFolder?>(null) }
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onAddFolder) { Text(stringResource(R.string.action_add_folder)) }
            OutlinedButton(
                onClick = onRefresh,
                enabled = library.loaded && library.folders.isNotEmpty() && !library.isScanning,
            ) { Text(stringResource(R.string.action_refresh_library)) }
        }
        HorizontalDivider()
        if (library.loaded && library.folders.isEmpty()) {
            EmptyMessage(text = stringResource(R.string.folders_empty))
        }
        LazyColumn {
            items(library.folders, key = { it.key.toString() }) { folder ->
                FolderRow(
                    folder = folder,
                    onReauthorize = { onReauthorize(folder) },
                    onRemove = { pendingRemoval = folder },
                )
            }
        }
    }
    pendingRemoval?.let { folder ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(stringResource(R.string.remove_folder_title, folder.name)) },
            text = { Text(stringResource(R.string.remove_folder_message)) },
            confirmButton = {
                TextButton(colors = accentTextButtonColors(), onClick = {
                    pendingRemoval = null
                    onRemove(folder)
                }) { Text(stringResource(R.string.action_remove_folder)) }
            },
            dismissButton = {
                TextButton(colors = accentTextButtonColors(), onClick = { pendingRemoval = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun FolderRow(folder: LibraryFolder, onReauthorize: () -> Unit, onRemove: () -> Unit) {
    val problem = folder.status == FolderStatus.NO_PERMISSION || folder.status == FolderStatus.UNAVAILABLE
    ListItem(
        headlineContent = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(
                    text = when (folder.status) {
                        FolderStatus.SCANNING -> stringResource(R.string.folder_status_scanning)
                        FolderStatus.READY -> pluralStringResource(
                            R.plurals.folder_status_ready, folder.trackCount, folder.trackCount,
                        )
                        FolderStatus.NO_PERMISSION -> stringResource(R.string.folder_status_no_permission)
                        FolderStatus.UNAVAILABLE -> stringResource(R.string.folder_status_unavailable)
                    },
                    color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (folder.skippedDirectories > 0) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.folder_skipped_directories,
                            folder.skippedDirectories,
                            folder.skippedDirectories,
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        trailingContent = {
            Row {
                if (folder.status == FolderStatus.NO_PERMISSION) {
                    TextButton(colors = accentTextButtonColors(), onClick = onReauthorize) { Text(stringResource(R.string.action_reauthorize_folder)) }
                }
                TextButton(colors = accentTextButtonColors(), onClick = onRemove) { Text(stringResource(R.string.action_remove_folder)) }
            }
        },
    )
}

@Composable
internal fun EmptyMessage(
    text: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Box(modifier = modifier.fillMaxWidth().padding(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionLabel != null) Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}
