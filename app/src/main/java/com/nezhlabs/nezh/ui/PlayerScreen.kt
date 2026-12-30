package com.nezhlabs.nezh.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.background
import androidx.media3.common.Player
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryFolder
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlaybackErrorKind
import com.nezhlabs.nezh.playback.PlaybackErrorReport
import com.nezhlabs.nezh.playback.PlaybackErrorStage
import com.nezhlabs.nezh.playback.PlaybackUiState
import com.nezhlabs.nezh.playback.QueueItem
import com.nezhlabs.nezh.playback.QueueSnapshot
import com.nezhlabs.nezh.playback.SleepTimerChoice
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import com.nezhlabs.nezh.update.UpdateState
import com.nezhlabs.nezh.ui.theme.accentForeground
import com.nezhlabs.nezh.ui.theme.accentTextButtonColors

/** User actions, kept together so the screen stays stateless. */
data class PlayerActions(
    val onPlayPause: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onPrevious: () -> Unit = {},
    /** The next / previous track in the play order (cover swipes); never a restart of the current one. */
    val onNextTrack: () -> Unit = {},
    val onPreviousTrack: () -> Unit = {},
    val onToggleShuffle: () -> Unit = {},
    val onCycleRepeat: () -> Unit = {},
    val onQueueItemClick: (Int) -> Unit = {},
    val onTrackClick: (Int) -> Unit = {},
    /** Replace the queue with these tracks and play from the one at the index (Buscar's results). */
    val onPlayTracks: (List<Track>, Int) -> Unit = { _, _ -> },
    /** "Aleatorio": play the whole library in shuffle order. */
    val onShuffleAll: () -> Unit = {},
    /** «Shuffle all» of a collection: play these tracks in shuffle order (Artistas, Álbumes, Géneros). */
    val onShuffleTracks: (List<Track>) -> Unit = {},
    val onPlayNext: (Track) -> Unit = {},
    val onAddToQueue: (Track) -> Unit = {},
    val onRemoveFromQueue: (QueueSnapshot, Int) -> Unit = { _, _ -> },
    val onMoveInQueue: (QueueSnapshot, Int, Int) -> Unit = { _, _, _ -> },
    val onClearUpcoming: (QueueSnapshot) -> Unit = {},
    /** The queue's sleep timer: set, replace, or (null) switch off. */
    val onSetSleepTimer: (SleepTimerChoice?) -> Unit = {},
    val onAddFolder: () -> Unit = {},
    val onReauthorizeFolder: (LibraryFolder) -> Unit = {},
    val onRemoveFolder: (LibraryFolder) -> Unit = {},
    val onRefreshLibrary: () -> Unit = {},
    val onRetryConnection: () -> Unit = {},
    /** The sections' new configuration (order and visibility), from Editar secciones. */
    val onSectionsChange: (SectionLayout) -> Unit = {},
    /** The section the user is in now, to open it again on the next start. */
    val onSectionVisited: (Section) -> Unit = {},
    /** Más › Tema: the new theme (appearance and accent). */
    val onThemeChange: (ThemeSettings) -> Unit = {},
    /** Buscar's «Reproducir coincidencias» was checked or unchecked. */
    val onPlayMatchesChange: (Boolean) -> Unit = {},
    val playlists: PlaylistActions = PlaylistActions(),
    /** Every song menu's «Add to / Remove from Favorites», and the Favorites page. */
    val favorites: FavoriteActions = FavoriteActions(),
    /** Más › «Buscar actualizaciones». */
    val updates: UpdateActions = UpdateActions(),
)

/**
 * Hierarchy: the selected section (above the playback bar and the section bar) -> Now Playing ->
 * queue sheet. Changing section or closing Now Playing only changes what is shown; playback, the
 * notification and external controls are unaffected.
 *
 * [sections] is the stored configuration; the app opens at [SectionLayout.startSection]. Changes
 * go to [PlayerActions.onSectionsChange], and each section the user enters to
 * [PlayerActions.onSectionVisited].
 */
@Composable
fun PlayerScreen(
    playback: PlaybackUiState,
    library: LibraryState,
    actions: PlayerActions,
    modifier: Modifier = Modifier,
    nowPlayingSupport: NowPlayingSupport = NowPlayingSupport(),
    sections: SectionSettings = SectionSettings(),
    searchPlaysMatches: Boolean = true,
    /** What is known about updates, for Más › «Buscar actualizaciones». */
    updates: UpdateState = UpdateState(installed = null, loaded = true),
    /** The theme chosen, for Más › Tema. */
    theme: ThemeSettings = ThemeSettings(),
    /** Now Playing's optional header button, given by the build type (Debug: Cast; Release: none). */
    castButton: (@Composable (PlaybackUiState) -> Unit)? = null,
) {
    val layout = sections.layout
    var destination by rememberSaveable {
        mutableStateOf<Destination>(Destination.InBar(layout.startSection(sections.lastVisited)))
    }
    var nowPlayingOpen by rememberSaveable { mutableStateOf(false) }
    // Also while (re)connecting, with the last known state: what plays stays shown; its controls
    // wait for the connection (MiniPlayerBar, Now Playing). Not when the service is unavailable.
    val hasQueue = playback.connection != ConnectionStatus.UNAVAILABLE && playback.queue.isNotEmpty()
    // Nothing to show once the queue is gone (e.g. its last item was removed).
    if (!hasQueue && nowPlayingOpen && playback.connection == ConnectionStatus.CONNECTED) nowPlayingOpen = false
    val onSectionVisited by rememberUpdatedState(actions.onSectionVisited)
    LaunchedEffect(destination) { onSectionVisited(destination.visited) }
    val backToMore = { destination = Destination.InBar(Section.MORE) }
    // Now Playing covers the section, which stays composed under it: nothing there may keep the
    // focus. A focused field (Buscar's) would keep its keyboard over Now Playing, and bring it back
    // whenever the window gets its focus again (e.g. after unlocking the phone).
    val focusManager = LocalFocusManager.current
    val openNowPlaying = {
        focusManager.clearFocus()
        nowPlayingOpen = true
    }
    BackHandler(enabled = nowPlayingOpen) { nowPlayingOpen = false }
    BackHandler(enabled = !nowPlayingOpen && destination is Destination.FromMore, onBack = backToMore)
    // Keeps each section's own state (scroll position...) while another one is shown.
    val savedStates = rememberSaveableStateHolder()
    val libraryListState = rememberLazyListState()
    // «Agregar a playlist», from any section: the songs to add while the dialog is open.
    // Saved as the songs' ids, so the dialog survives a recreation (a rotation); the songs are
    // looked up in the library again.
    // Replaced whole, never changed in place; an ArrayList, which the saved state can hold.
    var addingIds by rememberSaveable { mutableStateOf<List<String>?>(null) }
    // Now Playing's «Ir al álbum» / «Ir al artista»: the page that section opens on top of its own
    // pages (once), while Now Playing closes. A hidden section is reached as Más opens it.
    var pendingPage by rememberSaveable { mutableStateOf<Pair<Section, CollectionPage>?>(null) }
    val goTo: (Section, CollectionPage) -> Unit = { section, page ->
        destination = if (layout.isVisible(section)) Destination.InBar(section) else Destination.FromMore(MorePage.HiddenSection(section))
        pendingPage = section to page
        nowPlayingOpen = false
    }
    val pageFor = { section: Section -> pendingPage?.takeIf { it.first == section }?.second }
    val pageOpened = { pendingPage = null }
    val onAddToPlaylist: (List<Track>) -> Unit = { tracks -> addingIds = tracks.mapTo(ArrayList()) { it.id } }
    // Read once Room has them, and kept while this screen is shown: the song menus show them all.
    val favoriteActions = actions.favorites
    val favoriteList by remember(favoriteActions.observe) { favoriteActions.observe() }.collectAsState(initial = null)
    val favorites = remember(favoriteList, favoriteActions) { favoriteList?.let { Favorites(it, favoriteActions) } }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // Where height is short (landscape), the sections go in a rail at the left; else the bar below.
        val rail = useNavigationRail(maxWidth, maxHeight)
        val selectSection: (Section) -> Unit = { destination = Destination.InBar(it) }
        // While Now Playing covers it, all this is hidden from accessibility services.
        Row(modifier = Modifier.fillMaxSize().then(if (nowPlayingOpen) Modifier.clearAndSetSemantics {} else Modifier)) {
            // Más, selected from one of its pages, goes back to Más itself.
            if (rail) SectionRail(sections = layout.bar, selected = destination.barSection, onSelect = selectSection)
            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                // The license notice has its own title bar (Back goes from a text to the list, then to Más).
                if (destination != Destination.FromMore(MorePage.Licenses)) {
                    TitleBar(
                        title = stringResource(destination.title()),
                        onBack = if (destination is Destination.FromMore) backToMore else null,
                        onOpenNowPlaying = if (hasQueue) openNowPlaying else null,
                    )
                }
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    PlaybackMessages(playback, onRetryConnection = actions.onRetryConnection)
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    // Every song menu below offers «Add to / Remove from Favorites».
                    CompositionLocalProvider(LocalFavorites provides favorites) {
                        savedStates.SaveableStateProvider(destination.stateKey) {
                            when (val shown = destination) {
                                is Destination.InBar -> SectionContent(shown.section, playback, library, actions, layout, libraryListState, searchPlaysMatches, backEnabled = !nowPlayingOpen, onAddToPlaylist, pageFor(shown.section), pageOpened) {
                                    destination = Destination.FromMore(it)
                                }
                                is Destination.FromMore -> when (val page = shown.page) {
                                    is MorePage.HiddenSection -> SectionContent(page.section, playback, library, actions, layout, libraryListState, searchPlaysMatches, backEnabled = !nowPlayingOpen, onAddToPlaylist, pageFor(page.section), pageOpened) {}
                                    MorePage.EditSections -> EditSectionsScreen(layout = layout, onChange = actions.onSectionsChange)
                                    MorePage.Theme -> ThemeScreen(settings = theme, onChange = actions.onThemeChange)
                                    MorePage.Folders -> FoldersTab(
                                        library = library,
                                        onAddFolder = actions.onAddFolder,
                                        onReauthorize = actions.onReauthorizeFolder,
                                        onRemove = actions.onRemoveFolder,
                                        onRefresh = actions.onRefreshLibrary,
                                    )
                                    MorePage.Updates -> UpdatesScreen(state = updates, actions = actions.updates)
                                    MorePage.Licenses -> LicensesScreen(onClose = backToMore, backEnabled = !nowPlayingOpen)
                                }
                            }
                        }
                    }
                }
                ScanRibbon(scanning = library.isScanning)
                if (hasQueue) MiniPlayerBar(playback, actions, onOpen = openNowPlaying)
                if (!rail) SectionBar(sections = layout.bar, selected = destination.barSection, onSelect = selectSection)
            }
        }
        AnimatedVisibility(
            visible = nowPlayingOpen,
            enter = slideInHorizontally { it },
            exit = slideOutHorizontally { it },
        ) {
            NowPlayingScreen(
                playback = playback,
                library = library,
                actions = actions,
                support = nowPlayingSupport,
                onClose = { nowPlayingOpen = false },
                modifier = Modifier.fillMaxSize(),
                favorites = favorites,
                onAddToPlaylist = onAddToPlaylist,
                onGoTo = goTo,
                castButton = castButton,
            )
        }
    }
    addingIds?.takeIf { library.loaded }?.let { ids ->
        val tracks = ids.mapNotNull { library.tracksById[it] }
        // None of them is in the library any more: nothing to add.
        if (tracks.isEmpty()) LaunchedEffect(ids) { addingIds = null }
        else AddToPlaylistDialog(tracks, actions.playlists, onDismiss = { addingIds = null })
    }
}

private fun Destination.title(): Int = when (this) {
    is Destination.InBar -> section.label
    is Destination.FromMore -> when (val p = page) {
        is MorePage.HiddenSection -> p.section.label
        MorePage.EditSections -> R.string.more_edit_sections
        MorePage.Theme -> R.string.more_theme
        MorePage.Folders -> R.string.more_music_folders
        MorePage.Updates -> R.string.more_check_updates
        MorePage.Licenses -> R.string.licenses_title
    }
}

/** The screen of [section]; [onOpenFromMore] opens one of Más's pages. */
@Composable
private fun SectionContent(
    section: Section,
    playback: PlaybackUiState,
    library: LibraryState,
    actions: PlayerActions,
    layout: SectionLayout,
    libraryListState: LazyListState,
    searchPlaysMatches: Boolean,
    /** False while Now Playing covers the section: Back is then Now Playing's. */
    backEnabled: Boolean,
    onAddToPlaylist: (List<Track>) -> Unit,
    /** A page to open in a collection section (from Now Playing), and how it says it did. */
    openPage: CollectionPage?,
    onPageOpened: () -> Unit,
    onOpenFromMore: (MorePage) -> Unit,
) {
    when (section) {
        Section.MUSIC -> LibraryTab(
            library = library,
            currentMediaId = playback.currentMediaId,
            onTrackClick = actions.onTrackClick,
            onShuffleAll = actions.onShuffleAll,
            onPlayNext = actions.onPlayNext,
            onAddToQueue = actions.onAddToQueue,
            onAddToPlaylist = onAddToPlaylist,
            onAddFolder = actions.onAddFolder,
            modifier = Modifier.fillMaxSize(),
            listState = libraryListState,
            backEnabled = backEnabled,
        )
        Section.SEARCH -> SearchScreen(
            library = library,
            currentMediaId = playback.currentMediaId,
            playMatches = searchPlaysMatches,
            onPlayMatchesChange = actions.onPlayMatchesChange,
            onPlayTracks = actions.onPlayTracks,
            onPlayNext = actions.onPlayNext,
            onAddToQueue = actions.onAddToQueue,
            onAddToPlaylist = onAddToPlaylist,
            modifier = Modifier.fillMaxSize(),
            backEnabled = backEnabled,
        )
        Section.ARTISTS, Section.ALBUMS, Section.GENRES -> CollectionSection(
            section = section,
            library = library,
            currentMediaId = playback.currentMediaId,
            backEnabled = backEnabled,
            onPlayTracks = actions.onPlayTracks,
            onShuffleTracks = actions.onShuffleTracks,
            onPlayNext = actions.onPlayNext,
            onAddToQueue = actions.onAddToQueue,
            onAddToPlaylist = onAddToPlaylist,
            modifier = Modifier.fillMaxSize(),
            openPage = openPage,
            onPageOpened = onPageOpened,
        )
        Section.PLAYLISTS -> PlaylistsSection(
            library = library,
            currentMediaId = playback.currentMediaId,
            backEnabled = backEnabled,
            actions = actions.playlists,
            onPlayNext = actions.onPlayNext,
            onAddToQueue = actions.onAddToQueue,
            onAddToPlaylist = onAddToPlaylist,
            modifier = Modifier.fillMaxSize(),
        )
        Section.MORE -> MoreScreen(layout = layout, onOpen = onOpenFromMore, modifier = Modifier.fillMaxSize())
    }
}

/**
 * How long the scan ribbon stays after a scan ends: the library scans its folders one after
 * another, with a moment between two, and the ribbon must not blink there.
 */
private const val SCAN_RIBBON_HOLD_MS = 500L

/**
 * «Escaneando biblioteca…»: an accent ribbon (the theme's primary, its text in onPrimary: black or
 * white, whichever reads on any accent), right above the mini player and the
 * section bar, in every section while the library is scanned ([scanning], the library's own state).
 * Nothing in it can be touched; it takes its own row, so it covers nothing.
 */
@Composable
internal fun ScanRibbon(scanning: Boolean) {
    var shown by remember { mutableStateOf(scanning) }
    LaunchedEffect(scanning) {
        if (scanning) {
            shown = true
        } else {
            delay(SCAN_RIBBON_HOLD_MS)
            shown = false
        }
    }
    if (!shown) return
    val colors = MaterialTheme.colorScheme
    Text(
        text = stringResource(R.string.library_scanning),
        color = colors.onPrimary,
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.primary)
            // Said once by TalkBack when it appears; its focus covers the whole ribbon.
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

/** Title of what is shown, Back when it was opened from Más, and the way to Now Playing. */
@Composable
private fun TitleBar(title: String, onBack: (() -> Unit)?, onOpenNowPlaying: (() -> Unit)?) {
    Row(
        modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = if (onBack == null) 16.dp else 0.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_chevron_left), stringResource(R.string.action_back))
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (onOpenNowPlaying != null) {
            TextButton(colors = accentTextButtonColors(), onClick = onOpenNowPlaying) {
                Text(stringResource(R.string.action_now_playing))
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun PlaybackMessages(state: PlaybackUiState, onRetryConnection: () -> Unit) {
    if (state.connection == ConnectionStatus.UNAVAILABLE) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ErrorText(stringResource(R.string.service_unavailable), Modifier.weight(1f))
            TextButton(colors = accentTextButtonColors(), onClick = onRetryConnection) { Text(stringResource(R.string.action_retry)) }
        }
    }
    state.error?.let { ErrorText(errorMessage(it)) }
    if (state.skippedCount > 0) {
        ErrorText(
            pluralStringResource(
                R.plurals.playback_skipped,
                state.skippedCount,
                state.skippedCount,
                state.lastSkippedTitle.orEmpty(),
                state.lastSkipped?.let { reasonText(it) }.orEmpty(),
            )
        )
    }
}

@Composable
private fun errorMessage(report: PlaybackErrorReport): String {
    val title = titleOrUntitled(report.title)
    return when (report.kind) {
        PlaybackErrorKind.FILE -> stringResource(R.string.error_file, title, reasonText(report))
        PlaybackErrorKind.PERMISSION -> stringResource(R.string.error_permission, title)
        PlaybackErrorKind.OTHER -> stringResource(R.string.error_other)
    }
}

/** "formato o contenedor no compatible (ERROR_CODE_…)": the stage in words, plus the exact code. */
@Composable
private fun reasonText(report: PlaybackErrorReport): String {
    val stage = stringResource(
        when (report.stage) {
            PlaybackErrorStage.READ_FILE -> R.string.error_stage_read
            PlaybackErrorStage.CONTAINER -> R.string.error_stage_container
            PlaybackErrorStage.DECODER -> R.string.error_stage_decoder
            PlaybackErrorStage.OTHER -> R.string.error_stage_other
        }
    )
    return if (report.code.isEmpty()) stage else "$stage (${report.code})"
}

@Composable
private fun ErrorText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier.padding(top = 4.dp),
    )
}

@Preview(showBackground = true)
@Composable
private fun PlayerScreenPreview() {
    NezhTheme {
        PlayerScreen(
            playback = PlaybackUiState(
                connection = ConnectionStatus.CONNECTED,
                queue = QueueSnapshot.of(listOf(QueueItem("1", "Primera canción"), QueueItem("2", "Segunda canción"))),
                currentIndex = 0,
                currentMediaId = "1",
                currentTitle = "Primera canción",
                currentArtist = "Artista",
                showPlayButton = false,
                skippedCount = 1,
                lastSkippedTitle = "archivo_roto",
            ),
            library = LibraryState(loaded = true),
            actions = PlayerActions(),
        )
    }
}

/** Shuffle: dimmed when off, accent color when on; the state is announced. */
@Composable
internal fun ShuffleButton(on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val state = stringResource(if (on) R.string.shuffle_on else R.string.shuffle_off)
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { stateDescription = state }) {
        Icon(
            painter = painterResource(R.drawable.ic_shuffle),
            contentDescription = stringResource(R.string.action_shuffle),
            tint = if (on) accentForeground else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        )
    }
}

/** Repeat: dimmed when off; accent "repeat" for the whole queue; accent "repeat one" for a track. */
@Composable
internal fun RepeatButton(mode: Int, enabled: Boolean, onClick: () -> Unit) {
    val state = stringResource(
        when (mode) {
            Player.REPEAT_MODE_ALL -> R.string.repeat_all
            Player.REPEAT_MODE_ONE -> R.string.repeat_one
            else -> R.string.repeat_off
        }
    )
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { stateDescription = state }) {
        Icon(
            painter = painterResource(if (mode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat),
            contentDescription = stringResource(R.string.action_repeat),
            tint = if (mode == Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f) else accentForeground,
        )
    }
}

/**
 * D8 (P-D8-2): a cast session ended by itself while the receiver played ([castReceiverMayPlayOn]):
 * one snackbar, shown over every screen (Now Playing included). The service tells it once per such
 * end and the flag lasts until the user acts, so the snackbar shows once per end; a voluntary stop
 * never sets it. Information only: nothing reconnects, stops the receiver or plays locally.
 */
@Composable
internal fun CastReceiverNotice(castReceiverMayPlayOn: Boolean, snackbars: SnackbarHostState) {
    val text = stringResource(R.string.cast_receiver_may_play_on)
    LaunchedEffect(castReceiverMayPlayOn) {
        if (castReceiverMayPlayOn) {
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(text, duration = SnackbarDuration.Long)
        }
    }
}
