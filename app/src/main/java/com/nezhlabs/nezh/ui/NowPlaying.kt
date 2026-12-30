package com.nezhlabs.nezh.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.TechnicalInfo
import com.nezhlabs.nezh.playback.duration
import kotlinx.coroutines.delay
import com.nezhlabs.nezh.ui.theme.accentForeground

/** Player access that Now Playing needs beyond the state (position, lyrics, technical info). */
data class NowPlayingSupport(
    val positionMs: () -> Long = { 0L },
    val durationMs: () -> Long = { 0L },
    val seekTo: (Long) -> Unit = {},
    /** Entry id of the queue entry the player is on now (null: none or not confirmed yet). */
    val currentEntryId: () -> String? = { null },
    /** Seeks only while that entry is still the current one; false (no seek) otherwise. */
    val seekWithinEntry: (entryId: String, positionMs: Long) -> Boolean = { _, _ -> false },
    val currentDocument: () -> Uri? = { null },
    /** Lyrics embedded in the file (null if none). Called off the main thread by the caller. */
    val loadLyrics: suspend (Uri) -> String? = { null },
    val technicalInfo: suspend () -> TechnicalInfo = { TechnicalInfo(emptyList(), emptyList()) },
)

/** Secondary line: "artist · album", skipping what is unknown. */
internal fun artistAlbum(state: PlaybackUiState): String =
    listOfNotNull(state.currentArtist?.takeIf { it.isNotBlank() }, state.currentAlbum?.takeIf { it.isNotBlank() }).joinToString(" · ")

/** Cover of the current track: the library's cached cover, else the queue item's. */
internal fun currentArtwork(playback: PlaybackUiState, library: LibraryState): String? =
    playback.currentMediaId?.let { library.tracksById[it]?.artworkUri }
        ?: playback.currentIndex.takeIf { it in 0 until playback.queue.size }?.let { playback.queue[it].artworkUri }

/**
 * The bottom playback bar: title, "artist · album", previous / play-pause / next in the accent
 * color. No background, card or shadow: a hairline separates it from the content. Tapping the text
 * or swiping it from right to left opens Now Playing (an alternative to the Now Playing button; it
 * does not compete with the list's scrolling, the alphabet index or the system back gesture).
 */
@Composable
internal fun MiniPlayerBar(playback: PlaybackUiState, actions: PlayerActions, onOpen: () -> Unit) {
    val divider = MaterialTheme.colorScheme.outlineVariant
    val threshold = with(LocalDensity.current) { 56.dp.toPx() }
    val open = stringResource(R.string.action_open_now_playing)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .drawBehind { drawLine(divider, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1f) }
            .pointerInput(Unit) {
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dx = 0f },
                    onDragEnd = { if (dx < -threshold) onOpen() },
                    onDragCancel = { dx = 0f },
                ) { change, amount ->
                    change.consume()
                    dx += amount
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .clickable(onClickLabel = open, onClick = onOpen)
                .padding(start = 16.dp, end = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = titleOrUntitled(playback.currentTitle),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            DetailLine(artistAlbum(playback), MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val accent = accentForeground
        // Until the player is connected (a reconnection shows the last known state), nothing can be
        // sent to it: the controls are disabled, in their own disabled color.
        val connected = playback.connection == ConnectionStatus.CONNECTED
        IconButton(onClick = actions.onPrevious, enabled = connected) {
            Icon(painterResource(R.drawable.ic_skip_previous), stringResource(R.string.action_previous), tint = if (connected) accent else LocalContentColor.current)
        }
        IconButton(onClick = actions.onPlayPause, enabled = connected) {
            Icon(
                painterResource(if (playback.showPlayButton) R.drawable.ic_play else R.drawable.ic_pause),
                stringResource(if (playback.showPlayButton) R.string.action_play else R.string.action_pause),
                tint = if (connected) accent else LocalContentColor.current,
                modifier = Modifier.size(32.dp),
            )
        }
        // As in Now Playing: only when the player has somewhere to go next.
        val canNext = connected && playback.canSkipToNext
        IconButton(onClick = actions.onNext, enabled = canNext, modifier = Modifier.padding(end = 4.dp)) {
            // Disabled: the button's own disabled color, as Nezh's other disabled controls.
            Icon(
                painterResource(R.drawable.ic_skip_next),
                stringResource(R.string.action_next),
                tint = if (canNext) accent else LocalContentColor.current,
            )
        }
    }
}

/**
 * Now Playing: the cover as the main element (tap it for the lyrics), title / artist / album,
 * position, transport with shuffle and repeat, a ⋮ button for the song's menu (NowPlayingMenu:
 * favorites, playlists, sleep timer, technical information), and the real player queue in a bottom
 * sheet (drag it up to open, down to close). [favorites]: as the song menus have them (null: not read
 * yet); [onAddToPlaylist]: the main screen's «Agregar a playlist».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NowPlayingScreen(
    playback: PlaybackUiState,
    library: LibraryState,
    actions: PlayerActions,
    support: NowPlayingSupport,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    favorites: Favorites? = null,
    onAddToPlaylist: (List<Track>) -> Unit = {},
    /** «Ir al álbum» / «Ir al artista»: the main screen opens [CollectionPage] in its section. */
    onGoTo: (Section, CollectionPage) -> Unit = { _, _ -> },
    /** An optional button in the header, before the options, given the playback state (Debug builds: Cast; Release: none). */
    castButton: (@Composable (PlaybackUiState) -> Unit)? = null,
) {
    val sheet = rememberBottomSheetScaffoldState(rememberStandardBottomSheetState(initialValue = SheetValue.PartiallyExpanded))
    // One panel at a time over Now Playing (kept across a rotation): the menu, or what it opened.
    var panel by rememberSaveable { mutableStateOf(NowPlayingPanel.NONE) }
    BottomSheetScaffold(
        scaffoldState = sheet,
        // The sheet must not draw outside this screen (e.g. under the navigation bar).
        // Touches on empty areas must not reach the library underneath.
        modifier = modifier.clipToBounds().pointerInput(Unit) { detectTapGestures { } },
        sheetPeekHeight = 56.dp,
        sheetShape = RectangleShape,
        sheetShadowElevation = 0.dp,
        sheetTonalElevation = 0.dp,
        sheetContainerColor = MaterialTheme.colorScheme.surface,
        sheetDragHandle = { QueueSheetHandle(playback) },
        sheetContent = {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            QueueTab(
                queue = playback.queue,
                currentIndex = playback.currentIndex,
                trackInfo = { id -> library.tracksById[id] },
                actions = QueueActions(
                    onPlay = actions.onQueueItemClick,
                    onRemove = actions.onRemoveFromQueue,
                    onMove = actions.onMoveInQueue,
                    onClearUpcoming = actions.onClearUpcoming,
                ),
                modifier = Modifier.fillMaxWidth().fillMaxSize(),
                shuffleChanging = playback.shuffleChanging,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        NowPlayingContent(
            playback = playback,
            artworkUri = currentArtwork(playback, library),
            actions = actions,
            support = support,
            onClose = onClose,
            onOptions = { panel = NowPlayingPanel.MENU },
            modifier = Modifier.padding(padding),
            castButton = castButton,
        )
    }
    when (panel) {
        NowPlayingPanel.NONE -> Unit
        NowPlayingPanel.MENU -> NowPlayingMenu(
            playback = playback,
            track = playback.currentMediaId?.let { library.tracksById[it] },
            favorites = favorites,
            onDismiss = { panel = NowPlayingPanel.NONE },
            onOpen = { panel = it },
            onAddToPlaylist = { onAddToPlaylist(listOf(it)) },
            onGoTo = onGoTo,
        )
        NowPlayingPanel.TECHNICAL_INFO -> TechnicalInfoSheet(playback.currentMediaId, support, onDismiss = { panel = NowPlayingPanel.NONE })
        NowPlayingPanel.SLEEP_TIMER -> SleepTimerDialog(
            timer = playback.sleepTimer,
            onAccept = { choice ->
                panel = NowPlayingPanel.NONE
                actions.onSetSleepTimer(choice)
            },
            onDismiss = { panel = NowPlayingPanel.NONE },
        )
    }
}

/** The sheet's visible strip while closed: a grip, "Cola · N", and the shuffle / repeat state. */
@Composable
private fun QueueSheetHandle(playback: PlaybackUiState) {
    Column(modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp)) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(width = 32.dp, height = 4.dp)
                .background(MaterialTheme.colorScheme.outlineVariant, RectangleShape)
                .align(Alignment.CenterHorizontally),
        )
        Row(modifier = Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.queue_sheet_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Text(
                pluralStringResource(R.plurals.library_track_count, playback.queue.size, playback.queue.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            val modes = listOfNotNull(
                stringResource(R.string.action_shuffle).takeIf { playback.shuffleEnabled },
                when (playback.repeatMode) {
                    androidx.media3.common.Player.REPEAT_MODE_ALL -> stringResource(R.string.action_repeat) + ": " + stringResource(R.string.repeat_all)
                    androidx.media3.common.Player.REPEAT_MODE_ONE -> stringResource(R.string.action_repeat) + ": " + stringResource(R.string.repeat_one)
                    else -> null
                },
            ).joinToString(" · ")
            if (modes.isNotEmpty()) Text(modes, style = MaterialTheme.typography.bodySmall, color = accentForeground)
        }
    }
}

/** Narrowest the details may be beside the cover: the transport row (five buttons) and its margins. */
private val DetailsMinWidth = 320.dp

/** Widest the details get beside the cover: a large window does not stretch them. */
private val DetailsMaxWidth = 480.dp

/**
 * The cover's side when it goes beside the details, else null (it goes above them, as in portrait).
 * Beside them only in an area wider than tall that still leaves the details [DetailsMinWidth]; the
 * cover then takes the whole height, but never more than half the width.
 */
internal fun coverBesideDetails(width: Dp, height: Dp): Dp? {
    if (width <= height) return null
    val side = minOf(height, width / 2)
    return side.takeIf { width - side >= DetailsMinWidth }
}

/**
 * The header, the cover and the details: stacked (portrait), or the cover on the left and the rest
 * on the right when the area is wide enough for both ([coverBesideDetails]). The right side scrolls
 * only when a short window cannot fit it.
 */
@Composable
private fun NowPlayingContent(
    playback: PlaybackUiState,
    artworkUri: String?,
    actions: PlayerActions,
    support: NowPlayingSupport,
    onClose: () -> Unit,
    onOptions: () -> Unit,
    modifier: Modifier = Modifier,
    castButton: (@Composable (PlaybackUiState) -> Unit)? = null,
) {
    val hasTrack = playback.currentIndex >= 0
    // Before the player is connected (a reconnection shows the last known state) nothing is sent to it.
    val connected = playback.connection == ConnectionStatus.CONNECTED
    // The cover goes edge to edge; the header and everything below it keep the side margins.
    val margins = Modifier.padding(horizontal = 24.dp)
    // A rewind / fast-forward held on the cover; PositionBar runs it.
    var scan by remember { mutableStateOf<Scan?>(null) }
    // Each track has its own lyrics state. Kept here, outside both arrangements: a rotation brings
    // the screen back in the other one, and the lyrics must still be open.
    var showLyrics by rememberSaveable(playback.currentMediaId) { mutableStateOf(false) }
    val header = @Composable {
        // The title is centred on the whole width, whatever the buttons at the end (Debug: Cast);
        // it keeps clear of two buttons on each side.
        Box(modifier = margins.fillMaxWidth().height(56.dp)) {
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.CenterStart)) {
                Icon(painterResource(R.drawable.ic_chevron_left), stringResource(R.string.action_back_to_library))
            }
            Text(
                stringResource(R.string.now_playing_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 96.dp),
            )
            Row(modifier = Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                castButton?.invoke(playback)
                IconButton(onClick = onOptions) {
                    Icon(
                        painterResource(R.drawable.ic_more_vert),
                        stringResource(R.string.now_playing_options),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
            }
        }
    }
    val cover = @Composable { coverModifier: Modifier ->
        CoverWithLyrics(
            mediaId = playback.currentMediaId,
            artworkUri = artworkUri,
            showLyrics = showLyrics,
            onShowLyrics = { showLyrics = it },
            support = support,
            onSwipe = { swipe ->
                // Only where the player has somewhere to go (its own command availability).
                when (swipe) {
                    TrackSwipe.NEXT -> if (connected && playback.canSkipToNext) actions.onNextTrack()
                    TrackSwipe.PREVIOUS -> if (connected && playback.canSkipToPreviousTrack) actions.onPreviousTrack()
                }
            },
            scanning = scan?.forward,
            onHoldStart = { forward ->
                // Only on a track with a known duration, bound to the entry playing now.
                if (hasTrack && support.durationMs() > 0) support.currentEntryId()?.let { scan = Scan(forward, it) }
            },
            onHoldEnd = { scan = null },
            onStep = { forward ->
                val entry = support.currentEntryId()
                val total = support.durationMs()
                if (entry != null && total > 0) {
                    support.seekWithinEntry(entry, stepTarget(support.positionMs(), forward, TrackScan.ACCESSIBILITY_STEP_MS, total))
                }
            },
            modifier = coverModifier,
        )
    }
    val details = @Composable { Column(modifier = margins) { NowPlayingDetails(playback, hasTrack, actions, support, scan, onScanOver = { scan = null }) } }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val side = coverBesideDetails(maxWidth, maxHeight)
        if (side == null) {
            Column(modifier = Modifier.fillMaxSize()) {
                header()
                cover(Modifier.weight(1f).fillMaxWidth())
                details()
            }
        } else {
            val height = maxHeight
            Row(modifier = Modifier.fillMaxSize()) {
                cover(Modifier.width(side).fillMaxHeight())
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // The header at the top and the details at the bottom, as in portrait.
                    Column(
                        modifier = Modifier.widthIn(max = DetailsMaxWidth).fillMaxWidth().heightIn(min = height),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        header()
                        details()
                    }
                }
            }
        }
    }
}

/**
 * One line of a song's details that keeps its height without text (a tag the song lacks), so the
 * lines and controls below stay where they are from one song to the next. Empty, it is not read
 * by accessibility services.
 */
@Composable
private fun DetailLine(text: String?, style: TextStyle, color: Color, modifier: Modifier = Modifier, textAlign: TextAlign? = null) {
    val shown = text?.takeIf { it.isNotBlank() }
    Text(
        text = shown ?: "",
        style = style,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = if (shown == null) modifier.clearAndSetSemantics {} else modifier,
    )
}

/** Title, artist and album (right-aligned), position and transport, below the cover. */
@Composable
private fun NowPlayingDetails(
    playback: PlaybackUiState,
    hasTrack: Boolean,
    actions: PlayerActions,
    support: NowPlayingSupport,
    scan: Scan?,
    onScanOver: () -> Unit,
) {
    Spacer(Modifier.height(16.dp))
    // The same height for every song: the title always takes two lines (a one-line title sits on
    // the lower one, next to the artist), and the artist and album lines are there even without
    // those tags. So a long title or a missing tag, alone or together, moves nothing below.
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomEnd) {
        val titleStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)
        Text("", style = titleStyle, minLines = 2, modifier = Modifier.clearAndSetSemantics {}) // reserves two lines
        Text(
            // "Nothing playing" is its own state (no track), not the untitled fallback.
            text = if (hasTrack || !playback.currentTitle.isNullOrBlank()) titleOrUntitled(playback.currentTitle) else stringResource(R.string.nothing_playing),
            style = titleStyle,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Right,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    DetailLine(playback.currentArtist, MaterialTheme.typography.bodyLarge, accentForeground, Modifier.fillMaxWidth(), TextAlign.Right)
    DetailLine(playback.currentAlbum, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.fillMaxWidth(), TextAlign.Right)
    Spacer(Modifier.height(8.dp))
    PositionBar(playback, support, scan, onScanOver)
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Not before the player is connected: a reconnection shows the last known state only.
        val enabled = hasTrack && playback.connection == ConnectionStatus.CONNECTED
        ShuffleButton(playback.shuffleEnabled, enabled, actions.onToggleShuffle)
        IconButton(onClick = actions.onPrevious, enabled = enabled) {
            Icon(painterResource(R.drawable.ic_skip_previous), stringResource(R.string.action_previous), modifier = Modifier.size(32.dp))
        }
        FilledIconButton(onClick = actions.onPlayPause, enabled = enabled, modifier = Modifier.size(64.dp)) {
            Icon(
                painterResource(if (playback.showPlayButton) R.drawable.ic_play else R.drawable.ic_pause),
                stringResource(if (playback.showPlayButton) R.string.action_play else R.string.action_pause),
                modifier = Modifier.size(32.dp),
            )
        }
        // Only when the player has somewhere to go next (its own command availability).
        IconButton(onClick = actions.onNext, enabled = enabled && playback.canSkipToNext) {
            Icon(painterResource(R.drawable.ic_skip_next), stringResource(R.string.action_next), modifier = Modifier.size(32.dp))
        }
        RepeatButton(playback.repeatMode, enabled, actions.onCycleRepeat)
    }
}

/**
 * The cover, square, edge to edge when the height allows (else as large as fits). Tapping it shows
 * the lyrics embedded in the file over a darkened cover (white, centered, scrollable); tapping
 * again or the close button hides them. Lyrics are read on
 * demand, off the main thread, and never affect playback.
 *
 * It is also the deck's control surface, through one recognizer ([coverGestures]), in three
 * logical thirds: a tap in the center third shows or hides the lyrics; holding the left or right
 * third rewinds or fast-forwards ([onHoldStart] / [onHoldEnd]) and shows the direction
 * ([scanning]: true = forward) over the cover while it lasts. A swipe from anywhere asks for the
 * next track (left) or the previous one (right) ([onSwipe]). Accessibility services get the same as actions: one
 * [TrackScan.ACCESSIBILITY_STEP_MS] step back or forward ([onStep]).
 */
@Composable
private fun CoverWithLyrics(
    mediaId: String?,
    artworkUri: String?,
    showLyrics: Boolean,
    onShowLyrics: (Boolean) -> Unit,
    support: NowPlayingSupport,
    onSwipe: (TrackSwipe) -> Unit,
    scanning: Boolean?,
    onHoldStart: (forward: Boolean) -> Unit,
    onHoldEnd: () -> Unit,
    onStep: (forward: Boolean) -> Unit,
    modifier: Modifier,
) {
    // The gesture loop outlives recompositions: everything it calls is read here, for the track
    // shown now. (Each track has its own lyrics state, so a captured toggle would flip the state
    // of the track the loop started on.)
    val toggleLyrics by rememberUpdatedState { if (mediaId != null) onShowLyrics(!showLyrics) }
    val swipe by rememberUpdatedState(onSwipe)
    val holdStart by rememberUpdatedState(onHoldStart)
    val holdEnd by rememberUpdatedState(onHoldEnd)
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth, maxHeight)
        val toggle = stringResource(if (showLyrics) R.string.lyrics_hide else R.string.lyrics_show)
        val rewind = stringResource(R.string.action_rewind)
        val fastForward = stringResource(R.string.action_fast_forward)
        val scanningLabel = stringResource(R.string.scan_active)
        Box(
            modifier = Modifier
                .size(side)
                .coverGestures(
                    // Center: lyrics; left / right: rewind / fast-forward while held. Swipes from anywhere.
                    onTap = { zone -> if (zone == CoverZone.LYRICS) toggleLyrics() },
                    onSwipe = { swipe(it) },
                    onHoldStart = { zone ->
                        when (zone) {
                            CoverZone.REWIND -> holdStart(false)
                            CoverZone.FAST_FORWARD -> holdStart(true)
                            CoverZone.LYRICS -> Unit
                        }
                    },
                    onHoldEnd = { holdEnd() },
                )
                .semantics {
                    contentDescription = toggle
                    if (mediaId != null) {
                        role = Role.Button
                        onClick { onShowLyrics(!showLyrics); true }
                        customActions = listOf(
                            CustomAccessibilityAction(rewind) { onStep(false); true },
                            CustomAccessibilityAction(fastForward) { onStep(true); true },
                        )
                    }
                    if (scanning != null) stateDescription = scanningLabel
                },
            contentAlignment = Alignment.Center,
        ) {
            // Without a cover, the placeholder chosen in Más › Tema; the lyrics darken it as they darken a cover.
            ArtworkImage(artworkUri = artworkUri, size = side)
            if (showLyrics && mediaId != null) LyricsOverlay(mediaId, support, onClose = { onShowLyrics(false) })
            // While a rewind / fast-forward is held: its direction, in the accent, only for as long as it lasts.
            if (scanning != null) {
                Icon(
                    painterResource(if (scanning) R.drawable.ic_scan_forward else R.drawable.ic_scan_back),
                    contentDescription = null,
                    tint = accentForeground,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), CircleShape)
                        .padding(16.dp)
                        .size(48.dp),
                )
            }
        }
    }
}

private sealed interface LyricsState {
    data object Loading : LyricsState
    data class Loaded(val text: String?) : LyricsState
}

@Composable
private fun LyricsOverlay(mediaId: String, support: NowPlayingSupport, onClose: () -> Unit) {
    val lyrics by produceState<LyricsState>(LyricsState.Loading, mediaId) {
        value = LyricsState.Loaded(support.currentDocument()?.let { support.loadLyrics(it) })
    }
    Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.66f))) {
        when (val state = lyrics) {
            LyricsState.Loading -> Unit
            is LyricsState.Loaded -> {
                val text = state.text
                if (text == null) {
                    Text(
                        stringResource(R.string.lyrics_empty),
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    )
                } else {
                    Text(
                        text,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge,
                        lineHeight = MaterialTheme.typography.bodyLarge.lineHeight * 1.15f,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 48.dp),
                    )
                }
            }
        }
        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd)) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.lyrics_hide), tint = Color.White)
        }
    }
}

/** A rewind / fast-forward in progress, for the queue entry that was playing when it started. */
private data class Scan(val forward: Boolean, val entryId: String)

/**
 * Elapsed / remaining time and the segmented seek bar; the position is read from the player while
 * shown. It also runs [scan], a rewind / fast-forward held on the cover.
 *
 * A scan seeks the current track every [TrackScan.UPDATE_INTERVAL_MS], faster the longer it is
 * held ([scanTarget]), from one loop that only runs while there is a scan. Each seek names the
 * entry it is for, so it never lands on another track; the loop ends when the hold ends (lift,
 * cancelled touch), when the track changes ([onScanOver]), and when this bar leaves the screen.
 * Seeking does not touch play/pause: a paused track stays paused, a playing one keeps playing.
 */
@Composable
private fun PositionBar(playback: PlaybackUiState, support: NowPlayingSupport, scan: Scan?, onScanOver: () -> Unit) {
    var position by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val scanOver by rememberUpdatedState(onScanOver)
    // Read from the player only while connected: reconnecting, the last position stays shown.
    val connected = playback.connection == ConnectionStatus.CONNECTED
    LaunchedEffect(playback.currentMediaId, playback.showPlayButton, connected) {
        while (connected) {
            if (!dragging) position = support.positionMs()
            durationMs = support.durationMs()
            delay(250)
        }
    }
    LaunchedEffect(scan, playback.currentIndex, playback.currentMediaId) {
        val active = scan ?: return@LaunchedEffect
        // The track changed since the hold started: this scan is over.
        if (support.currentEntryId() != active.entryId) {
            scanOver()
            return@LaunchedEffect
        }
        var target = support.positionMs()
        var heldMs = 0L
        while (true) {
            delay(TrackScan.UPDATE_INTERVAL_MS)
            val total = support.durationMs()
            if (total <= 0) continue
            target = scanTarget(target, active.forward, heldMs, total)
            if (!support.seekWithinEntry(active.entryId, target)) {
                scanOver()
                return@LaunchedEffect
            }
            position = target
            heldMs += TrackScan.UPDATE_INTERVAL_MS
        }
    }
    val fraction = if (durationMs > 0) (position.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    SegmentedSeekBar(
        fraction = if (dragging) dragValue else fraction,
        enabled = durationMs > 0,
        description = stringResource(R.string.seek_description),
        onSeeking = { dragging = true; dragValue = it },
        onSeekFinished = {
            if (durationMs > 0) {
                val target = (dragValue * durationMs).toLong()
                support.seekTo(target)
                position = target
            }
            dragging = false
        },
        onSeekCancelled = { dragging = false },
    )
    Row(modifier = Modifier.fillMaxWidth()) {
        val shown = if (dragging) (dragValue * durationMs).toLong() else position
        val scanning = scan != null
        // While scanning, the elapsed time is the indicator: in the accent, where the scan is.
        Text(
            duration(shown),
            style = MaterialTheme.typography.labelSmall,
            color = if (scanning) accentForeground else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (scanning) FontWeight.SemiBold else null,
            modifier = Modifier.weight(1f),
        )
        Text(if (durationMs > 0) "-" + duration(durationMs - shown) else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The technical information panel: shown only on request, read for the current track. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TechnicalInfoSheet(mediaId: String?, support: NowPlayingSupport, onDismiss: () -> Unit) {
    val info by produceState<TechnicalInfo?>(null, mediaId) { value = support.technicalInfo() }
    ModalBottomSheet(onDismissRequest = onDismiss, shape = RectangleShape, tonalElevation = 0.dp) {
        // Scrolls when it does not fit (a phone in landscape): every row can be read.
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text(stringResource(R.string.action_technical_info), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            val current = info
            when {
                current == null -> Unit
                current.isEmpty -> Text(stringResource(R.string.tech_unavailable), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
                else -> {
                    InfoGroup(stringResource(R.string.tech_stream_header), current.stream)
                    InfoGroup(stringResource(R.string.tech_file_header), current.file)
                }
            }
        }
    }
}

@Composable
private fun InfoGroup(title: String, rows: List<Pair<String, String>>) {
    if (rows.isEmpty()) return
    Text(title, style = MaterialTheme.typography.labelLarge, color = accentForeground, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
    rows.forEach { (label, value) ->
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
        }
    }
}
