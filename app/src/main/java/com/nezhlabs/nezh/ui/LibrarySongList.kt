package com.nezhlabs.nezh.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.TrackSection
import kotlinx.coroutines.launch
import com.nezhlabs.nezh.ui.theme.accentCheckboxColors
import com.nezhlabs.nezh.ui.theme.accentForeground

/** Height of a song row; the cover fills it, edge to edge. */
internal val SongRowHeight = 56.dp
/** Width kept free on the right of every row for the alphabet index. */
internal val IndexWidth = 24.dp
/** The index, in list order: A–Z, then # (digits, symbols, other scripts). */
internal val IndexLabels: List<String> = ('A'..'Z').map { it.toString() } + TrackSection.OTHER

/** Rows of the song list before the first letter: the "Aleatorio" row. */
private const val LEADING_ROWS = 1

/**
 * Position of each letter's header in the song list, where [leadingRows] rows come first and every
 * section is its header followed by its tracks: the header of section i comes after the leading
 * rows, i headers and `start` tracks.
 */
internal fun sectionHeaderPositions(sections: List<TrackSection>, leadingRows: Int = 0): Map<String, Int> =
    sections.mapIndexed { i, section -> section.label to leadingRows + section.start + i }.toMap()

/** The index letter under [y] in an index [height] pixels tall (positions outside are clamped). */
internal fun indexLabelAt(y: Float, height: Int): String {
    if (height <= 0) return IndexLabels.first()
    val i = (y / height * IndexLabels.size).toInt().coerceIn(0, IndexLabels.lastIndex)
    return IndexLabels[i]
}

/**
 * The song list: one continuous surface of compact rows (cover flush left, title, artist · album),
 * hairline separators, a compact letter header before each group, and an alphabet index on the
 * right edge to jump between letters by tapping or sliding.
 *
 * The first row is "Aleatorio" ([onShuffleAll]): an action, not a song.
 *
 * Rows have no item keys on purpose (see LibraryTab): during progressive scans keyed rows made the
 * list drift. Sections are index ranges into [LibraryState.tracks]; nothing is copied.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibrarySongList(
    library: LibraryState,
    currentMediaId: String?,
    onTrackClick: (Int) -> Unit,
    onShuffleAll: () -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    onAddToPlaylist: (List<Track>) -> Unit = {},
    /** While it is active, tapping a song toggles it (nothing plays). */
    selection: SongSelection? = null,
) {
    val selecting = selection?.active == true
    // Id of the track whose menu is open; kept here so rows stay light and the menu follows its track.
    var menuFor by remember { mutableStateOf<String?>(null) }
    // List position of each letter's header: leading rows + headers before it + tracks before it.
    val headerPositions = remember(library.sections) { sectionHeaderPositions(library.sections, LEADING_ROWS) }
    val scope = rememberCoroutineScope()
    val separator = MaterialTheme.colorScheme.outlineVariant

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item(contentType = "shuffle") { ShuffleAllRow(separator = separator, onClick = { if (!selecting) onShuffleAll() }) }
            library.sections.forEach { section ->
                stickyHeader(contentType = "letter") { LetterHeader(section.label) }
                items(count = section.size, contentType = { "song" }) { offset ->
                    val index = section.start + offset
                    val track = library.tracks[index]
                    SongRow(
                        track = track,
                        isCurrent = track.id == currentMediaId,
                        separator = separator,
                        onClick = { if (selecting) selection!!.toggle(track.id) else onTrackClick(index) },
                        menuOpen = menuFor == track.id,
                        onOpenMenu = { menuFor = track.id },
                        onCloseMenu = { menuFor = null },
                        onPlayNext = onPlayNext,
                        onAddToQueue = onAddToQueue,
                        onAddToPlaylist = { onAddToPlaylist(listOf(it)) },
                        selected = if (selecting) selection!!.isSelected(track.id) else null,
                    )
                }
            }
        }
        AlphabetIndex(
            available = headerPositions.keys,
            onSelect = { label ->
                headerPositions[label]?.let { position -> scope.launch { listState.scrollToItem(position) } }
            },
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(IndexWidth),
        )
    }
}

/**
 * "Aleatorio": a row of the list, shaped like a song row (same height, a square where the cover
 * goes, separator, room for the index) but marked as an action: the shuffle icon on an accent
 * square instead of a cover, the label in the accent color, no subtitle and no options menu.
 */
@Composable
internal fun ShuffleAllRow(
    separator: Color,
    onClick: () -> Unit,
    label: String = stringResource(R.string.library_shuffle_all),
    actionLabel: String = stringResource(R.string.library_shuffle_all_description),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(SongRowHeight)
            .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick)
            .drawBehind {
                val y = size.height - 0.5f
                drawLine(separator, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            }
            .padding(end = IndexWidth),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(SongRowHeight).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_shuffle),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            text = label,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = accentForeground,
            maxLines = 1,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

/** A compact group bar (a letter in Música, an artist in Buscar), as its own row (it sticks to the top while its group scrolls). */
@Composable
internal fun LetterHeader(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(start = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * One song: square cover filling the row's height at the left edge, title (bold) over
 * artist · album (lower contrast), the options menu, and room for the index. The menu ends with
 * «Add to / Remove from Favorites» wherever the main screen provides the favorites. A hairline separator
 * at the bottom; no padding, card, corner or background of its own. The current song is marked by
 * a play glyph and the title in the accent color (and announced as playing).
 *
 * In a playlist: an entry whose song is not in the library ([available] false) is dimmed and marked
 * «No disponible»; the menu then also has «Reproducir» ([onPlay]) first and «Eliminar de la
 * playlist» ([onRemoveFromPlaylist]). «Agregar a playlist» ([onAddToPlaylist]) comes last.
 *
 * In a list's selection mode ([selected] not null) the row is a checkbox: [onClick] toggles it, and
 * there is no menu.
 *
 * Without [showCover] (an album's page, whose header already shows the cover) the text starts at
 * the row's edge, as a name row's does.
 */
@Composable
internal fun SongRow(
    track: Track,
    isCurrent: Boolean,
    separator: Color,
    onClick: () -> Unit,
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    onCloseMenu: () -> Unit,
    onPlayNext: (Track) -> Unit,
    onAddToQueue: (Track) -> Unit,
    modifier: Modifier = Modifier,
    available: Boolean = true,
    onPlay: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onAddToPlaylist: ((Track) -> Unit)? = null,
    selected: Boolean? = null,
    showCover: Boolean = true,
) {
    val nowPlaying = if (isCurrent) stringResource(R.string.now_playing_indicator) else null
    val unavailable = if (available) null else stringResource(R.string.track_unavailable)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(SongRowHeight)
            .then(
                if (selected == null) Modifier.clickable(onClick = onClick)
                else Modifier.toggleable(value = selected, role = Role.Checkbox, onValueChange = { onClick() })
            )
            .semantics {
                when {
                    nowPlaying != null -> stateDescription = nowPlaying
                    unavailable != null -> stateDescription = unavailable
                }
            }
            .drawBehind {
                val y = size.height - 0.5f
                drawLine(separator, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            }
            .padding(end = IndexWidth)
            .alpha(if (available) 1f else UNAVAILABLE_ALPHA),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCover) ArtworkImage(artworkUri = track.artworkUri, size = SongRowHeight)
        Column(modifier = Modifier.weight(1f).padding(start = if (showCover) 10.dp else 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isCurrent) {
                    Icon(
                        painter = painterResource(R.drawable.ic_play),
                        contentDescription = null,
                        tint = accentForeground,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = titleOrUntitled(track.title),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isCurrent) accentForeground else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = if (unavailable == null) track.subtitle() else listOf(unavailable, track.subtitle()).filter { it.isNotEmpty() }.joinToString(" · "),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected != null) {
            Checkbox(colors = accentCheckboxColors(), checked = selected, onCheckedChange = null, modifier = Modifier.padding(horizontal = 6.dp))
            return@Row
        }
        Box {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = SongRowHeight)
                    .clickable(onClick = onOpenMenu)
                    .semantics { role = Role.Button },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_more_vert),
                    contentDescription = stringResource(R.string.action_track_options, titleOrUntitled(track.title)),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (menuOpen) {
                // Queue (and playlist) actions: tapping the song already plays it.
                DropdownMenu(expanded = true, onDismissRequest = onCloseMenu) {
                    if (onPlay != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_play)) },
                            onClick = {
                                onCloseMenu()
                                onPlay()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_play_next)) },
                        onClick = {
                            onCloseMenu()
                            onPlayNext(track)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_add_to_queue)) },
                        onClick = {
                            onCloseMenu()
                            onAddToQueue(track)
                        },
                    )
                    if (onRemoveFromPlaylist != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_remove_from_playlist)) },
                            onClick = {
                                onCloseMenu()
                                onRemoveFromPlaylist()
                            },
                        )
                    }
                    if (onAddToPlaylist != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_add_to_playlist)) },
                            onClick = {
                                onCloseMenu()
                                onAddToPlaylist(track)
                            },
                        )
                    }
                    FavoriteMenuItem(track, available, onCloseMenu)
                }
            }
        }
    }
}

/**
 * «Add to Favorites» or «Remove from Favorites», as [track] is now (LocalFavorites); none where the
 * favorites are not provided. An unavailable song can only be removed: it may have no track at all.
 */
@Composable
private fun FavoriteMenuItem(track: Track, available: Boolean, onCloseMenu: () -> Unit) {
    val favorites = LocalFavorites.current ?: return
    val favorite = track.id in favorites
    if (!available && !favorite) return
    DropdownMenuItem(
        text = { Text(stringResource(if (favorite) R.string.action_remove_from_favorites else R.string.action_add_to_favorites)) },
        onClick = {
            onCloseMenu()
            if (favorite) favorites.actions.onRemove(track) else favorites.actions.onAdd(track)
        },
    )
}

/** How much an unavailable playlist entry is dimmed. */
private const val UNAVAILABLE_ALPHA = 0.45f

/** Space above and below the index's letters. */
private val IndexVerticalPadding = 4.dp

/**
 * Smallest an index letter may be: Nezh's smallest text (the section bar's labels shrink down to
 * 10 sp, i.e. 10 dp at the default text size).
 */
private val MinIndexLetter = 10.dp

/**
 * Whether the 27 letters fit legibly in [lettersHeight]: each in its slot, at 0.75 of it, at least
 * [MinIndexLetter] tall. That takes 360 dp: a list in portrait has it, a phone in landscape does not.
 */
internal fun alphabetIndexFits(lettersHeight: Dp): Boolean = lettersHeight / IndexLabels.size * 0.75f >= MinIndexLetter

/**
 * The alphabet index on the right edge: A–Z and #, evenly spread over the list's height. Touching
 * a letter jumps to its group; sliding along the index moves from letter to letter. Letters without
 * songs are dimmed and inert. While touched, a light strip shows the index is active. Each letter is
 * also a button for accessibility services. Where the height cannot fit legible letters
 * ([alphabetIndexFits]), there is no index: the list scrolls as any other.
 */
@Composable
internal fun AlphabetIndex(
    available: Set<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var active by remember { mutableStateOf(false) }
    // The gesture outlives recompositions: it must always use the current letters and positions
    // (the library grows while a folder is scanned), not those of the first composition.
    val currentAvailable by rememberUpdatedState(available)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val haptics = LocalHapticFeedback.current
    val activeStrip = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val enabledColor = accentForeground
    val disabledColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
    BoxWithConstraints(
        // Keep the index out of the system's bottom gesture area (dragging up from "#" must not
        // send the app home).
        modifier = modifier.windowInsetsPadding(
            WindowInsets.systemGestures.exclude(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)
        ),
    ) {
        val lettersHeight = maxHeight - IndexVerticalPadding * 2
        // Too short for legible letters: no index at all (nothing drawn, touched or excluded from
        // the back gesture); the list is scrolled as any other.
        if (alphabetIndexFits(lettersHeight)) {
            // Equal slots (the same split indexLabelAt uses), and letters never taller than their slot.
            val slot = lettersHeight / IndexLabels.size
            val fontSize = with(LocalDensity.current) { minOf(11.sp.toPx(), (slot * 0.75f).toPx()).toSp() }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // Excluded from the edge "back" gesture where allowed.
                    .systemGestureExclusion()
                    .padding(vertical = IndexVerticalPadding)
                    .background(if (active) activeStrip else Color.Transparent, RoundedCornerShape(12.dp))
                    .pointerInput(Unit) {
                        var last: String? = null
                        fun select(y: Float) {
                            val label = indexLabelAt(y, size.height)
                            if (label in currentAvailable && label != last) {
                                last = label
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnSelect(label)
                            }
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            active = true
                            last = null
                            select(down.position.y)
                            down.consume()
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                // Also on release: a quick flick ends on the letter where the finger lifts.
                                select(change.position.y)
                                change.consume()
                                if (!change.pressed) break
                            }
                            active = false
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                IndexLabels.forEach { label ->
                    val enabled = label in available
                    val description = stringResource(R.string.index_jump_to, label)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(slot)
                            .semantics {
                                contentDescription = description
                                role = Role.Button
                                if (enabled) onClick { onSelect(label); true } else disabled()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = fontSize,
                            lineHeight = fontSize,
                            fontWeight = FontWeight.Bold,
                            color = if (enabled) enabledColor else disabledColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
