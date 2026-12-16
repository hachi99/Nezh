package com.nezhlabs.nezh.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.playback.PlaybackUiState
import kotlinx.coroutines.launch
import com.nezhlabs.nezh.ui.theme.accentForeground

/** What Now Playing shows over itself, one at a time: the menu, or what one of its options opens. */
internal enum class NowPlayingPanel { NONE, MENU, TECHNICAL_INFO, SLEEP_TIMER }

/**
 * Now Playing's ⋮ menu, from the bottom: the song's options ([track]: the song playing, null when it
 * is not in the library), then the playback ones. Each option closes the sheet first, then acts; Back
 * or dragging it down closes it. «Go to album» and «Go to artist» open, through [onGoTo], the page
 * Álbumes or Artistas opens for the song (disabled when it has none: albumPageOf, artistPageOf).
 * «Edit metadata» is shown, disabled, as «Coming soon». Nothing here touches the player, except
 * through the sleep timer dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NowPlayingMenu(
    playback: PlaybackUiState,
    track: Track?,
    favorites: Favorites?,
    onDismiss: () -> Unit,
    onOpen: (NowPlayingPanel) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onGoTo: (Section, CollectionPage) -> Unit = { _, _ -> },
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // The sheet slides away, then the option acts: the next panel never overlaps it.
    val close: (() -> Unit) -> Unit = { then -> scope.launch { sheet.hide() }.invokeOnCompletion { then() } }
    val hasTrack = playback.currentIndex >= 0
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, shape = RectangleShape, tonalElevation = 0.dp) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 12.dp)) {
                Text(
                    playback.currentTitle ?: stringResource(R.string.untitled_track),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                artistAlbum(playback).takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // The song.
            val favorite = track != null && favorites != null && track.id in favorites
            MenuRow(
                icon = R.drawable.ic_favorite,
                label = stringResource(if (favorite) R.string.action_remove_from_favorites else R.string.action_add_to_favorites),
                enabled = track != null && favorites != null,
                tint = if (favorite) accentForeground else null,
            ) {
                close {
                    onDismiss()
                    if (track != null && favorites != null) {
                        if (favorite) favorites.actions.onRemove(track) else favorites.actions.onAdd(track)
                    }
                }
            }
            MenuRow(R.drawable.ic_playlist, stringResource(R.string.action_add_to_playlist), enabled = track != null) {
                close {
                    onDismiss()
                    track?.let(onAddToPlaylist)
                }
            }
            val album = albumPageOf(track)
            MenuRow(R.drawable.ic_album, stringResource(R.string.action_go_to_album), enabled = album != null) {
                close {
                    onDismiss()
                    album?.let { onGoTo(Section.ALBUMS, it) }
                }
            }
            val artist = artistPageOf(track)
            MenuRow(R.drawable.ic_person, stringResource(R.string.action_go_to_artist), enabled = artist != null) {
                close {
                    onDismiss()
                    artist?.let { onGoTo(Section.ARTISTS, it) }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))

            // Playback.
            val timer = playback.sleepTimer
            val on = stringResource(R.string.sleep_timer_on)
            MenuRow(
                icon = R.drawable.ic_timer,
                label = stringResource(R.string.sleep_timer),
                supporting = timer?.let { sleepTimerStatus(it) },
                tint = if (timer != null) accentForeground else null,
                modifier = if (timer != null) Modifier.semantics { stateDescription = on } else Modifier,
            ) { close { onOpen(NowPlayingPanel.SLEEP_TIMER) } }
            MenuRow(R.drawable.ic_info, stringResource(R.string.action_technical_info), enabled = hasTrack) {
                close { onOpen(NowPlayingPanel.TECHNICAL_INFO) }
            }
            ComingSoonRow(R.drawable.ic_edit, stringResource(R.string.action_edit_metadata))
        }
    }
}

/** An option not available yet: shown disabled, with «Coming soon»; it does nothing. */
@Composable
private fun ComingSoonRow(icon: Int, label: String) {
    MenuRow(icon, label, supporting = stringResource(R.string.coming_soon), enabled = false) {}
}

/** One option: its icon, its label and an optional second line; at least 56 dp tall. */
@Composable
private fun MenuRow(
    icon: Int,
    label: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val content = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = DISABLED_ALPHA) }
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant.let { if (enabled) it else it.copy(alpha = DISABLED_ALPHA) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = if (enabled) tint ?: secondary else secondary, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = content)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (enabled && tint != null) tint else secondary) }
        }
    }
}

/** Material's opacity for disabled content. */
private const val DISABLED_ALPHA = 0.38f
