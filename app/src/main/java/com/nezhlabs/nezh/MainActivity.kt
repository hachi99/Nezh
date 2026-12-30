package com.nezhlabs.nezh

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.toDrawable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.nezhlabs.nezh.library.FolderKey
import com.nezhlabs.nezh.library.LibraryNotice
import com.nezhlabs.nezh.library.LyricsReader
import com.nezhlabs.nezh.library.MusicLibrary
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.library.favorites.FavoriteResult
import com.nezhlabs.nezh.library.favorites.FavoriteRow
import com.nezhlabs.nezh.library.favorites.FavoritesStore
import com.nezhlabs.nezh.library.favorites.playableFavorites
import com.nezhlabs.nezh.library.playlist.CoverImage
import com.nezhlabs.nezh.library.playlist.PlaylistResult
import com.nezhlabs.nezh.library.playlist.PlaylistStore
import com.nezhlabs.nezh.library.playlist.imports.ImportNotice
import com.nezhlabs.nezh.library.playlist.imports.ImportRejection
import com.nezhlabs.nezh.library.playlist.imports.MAX_IMPORT_BYTES
import com.nezhlabs.nezh.library.playlist.imports.MAX_IMPORT_ENTRIES
import com.nezhlabs.nezh.library.playlist.exports.BackupRejection
import com.nezhlabs.nezh.library.playlist.exports.ExportNotice
import com.nezhlabs.nezh.library.playlist.exports.RestoreNotice
import com.nezhlabs.nezh.library.playlist.imports.PlaylistImporter
import com.nezhlabs.nezh.playback.playPlaylist
import com.nezhlabs.nezh.playback.ConnectionStatus
import com.nezhlabs.nezh.playback.PlayerConnection
import com.nezhlabs.nezh.playback.technicalInfo
import com.nezhlabs.nezh.ui.CastReceiverNotice
import com.nezhlabs.nezh.ui.FavoriteActions
import com.nezhlabs.nezh.ui.LocalCoverPlaceholder
import com.nezhlabs.nezh.ui.NowPlayingSupport
import com.nezhlabs.nezh.ui.PlayerActions
import com.nezhlabs.nezh.ui.PlayerScreen
import com.nezhlabs.nezh.ui.PlaylistActions
import com.nezhlabs.nezh.ui.SearchSettingsStore
import com.nezhlabs.nezh.ui.SectionStore
import com.nezhlabs.nezh.ui.titleOrUntitled
import com.nezhlabs.nezh.ui.ThemeSettingsStore
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import com.nezhlabs.nezh.ui.UpdateActions
import com.nezhlabs.nezh.ui.UpdatePrompt
import com.nezhlabs.nezh.update.InstallState
import com.nezhlabs.nezh.update.UpdateInstaller
import com.nezhlabs.nezh.update.UpdateManager
import com.nezhlabs.nezh.update.UpdateProblem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var playerConnection: PlayerConnection
    private val library: MusicLibrary get() = (application as NezhApplication).library
    private val sections: SectionStore get() = (application as NezhApplication).sections
    private val searchSettings: SearchSettingsStore get() = (application as NezhApplication).searchSettings
    private val themeStore: ThemeSettingsStore get() = (application as NezhApplication).themeSettings
    private val updates: UpdateManager get() = (application as NezhApplication).updates

    override fun onCreate(savedInstanceState: Bundle?) {
        // The window before Compose draws: AMOLED's black (Theme.Nezh), or Light's when it is already
        // known (a recreation; on a cold start the stored theme is still being read).
        val known = themeStore.settings.value
        if (known?.appearance == Appearance.LIGHT) setTheme(R.style.Theme_Nezh_Light)
        super.onCreate(savedInstanceState)
        // Shows the player's last known state (a rotation) until it connects.
        playerConnection = PlayerConnection(this, (application as NezhApplication).lastPlaybackState)
        library.load()
        keepQueueWithinLibrary()
        // Opened, not recreated (a rotation): a known update is offered again, and GitHub is
        // asked if the last successful check is 24 h old. In the background; startup does not wait.
        if (savedInstanceState == null) updates.onAppOpened()
        // Android's confirmation for an update, opened at once only while this Activity is in front;
        // otherwise the update screens offer «Continuar instalación».
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                updates.confirmations.collect { showInstallConfirmation(it) }
            }
        }
        showAppearance(known?.appearance ?: Appearance.AMOLED, background = null)
        setContent {
            val storedTheme by themeStore.settings.collectAsState()
            val chosenTheme = storedTheme ?: ThemeSettings()
            NezhTheme(chosenTheme) {
                val background = MaterialTheme.colorScheme.background
                LaunchedEffect(chosenTheme.appearance, background) { showAppearance(chosenTheme.appearance, background.toArgb()) }
                val playback by playerConnection.state.collectAsState()
                val libraryState by library.state.collectAsState()
                val sectionSettings by sections.settings.collectAsState()
                val playMatches by searchSettings.playMatches.collectAsState()
                val updateState by updates.state.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                // The picker result is delivered even if the Activity was recreated meanwhile.
                val pickFolder = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree()
                ) { uri -> uri?.let(library::addFolder) }
                // Back from Android's «install unknown apps» setting: install if now allowed.
                val installSettings = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { if (UpdateInstaller.mayRequestInstalls(this@MainActivity)) installUpdate() }
                val updateActions = UpdateActions(
                    onCheck = updates::checkNow,
                    onDownload = updates::download,
                    onCancelDownload = updates::cancelDownload,
                    onInstall = ::installUpdate,
                    onContinueInstall = {
                        (updateState.install as? InstallState.AwaitingConfirmation)?.let { showInstallConfirmation(it.sessionId) }
                    },
                    onLater = updates::dismissPrompt,
                    onOpenInstallSettings = {
                        // Only asked for where the setting exists (API 26+, see UpdateInstaller.mayRequestInstalls).
                        if (Build.VERSION.SDK_INT >= 26) try {
                            installSettings.launch(UpdateInstaller.installPermissionSettings(this@MainActivity))
                        } catch (e: ActivityNotFoundException) {
                            updates.reportInstallProblem(UpdateProblem.INSTALLER_UNAVAILABLE)
                        }
                    },
                )

                /** Confirms a queue action on [track] with [message] (it takes the title). */
                fun confirm(message: Int, track: Track) {
                    val title = titleOrUntitled(track.title, getString(R.string.untitled_track))
                    scope.launch {
                        // One confirmation at a time: queueing several tracks must not queue snackbars.
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(getString(message, title), duration = SnackbarDuration.Short)
                    }
                }

                /** A short notice; a newer one replaces it instead of queueing. */
                fun notify(text: String) {
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(text, duration = SnackbarDuration.Short)
                    }
                }

                val importNotice by playlistImporter.notice.collectAsState()
                val importNoticeText = importNotice?.let { importNoticeText(it) }
                LaunchedEffect(importNotice) {
                    if (importNoticeText != null) {
                        playlistImporter.dismissNotice()
                        notify(importNoticeText)
                    }
                }

                val exporter = (application as NezhApplication).playlistExporter
                val exportNotice by exporter.notice.collectAsState()
                val exportNoticeText = exportNotice?.let { exportNoticeText(it) }
                LaunchedEffect(exportNotice) {
                    if (exportNoticeText != null) {
                        exporter.dismissNotice()
                        notify(exportNoticeText)
                    }
                }

                val restorer = (application as NezhApplication).playlistRestorer
                val restoreNotice by restorer.notice.collectAsState()
                val restoreNoticeText = restoreNotice?.let { restoreNoticeText(it) }
                LaunchedEffect(restoreNotice) {
                    if (restoreNoticeText != null) {
                        restorer.dismissNotice()
                        notify(restoreNoticeText)
                    }
                }

                val noticeText = libraryState.notice?.let { noticeText(it) }
                LaunchedEffect(libraryState.notice) {
                    if (noticeText != null) {
                        snackbarHostState.showSnackbar(noticeText)
                        library.dismissNotice()
                    }
                }
                CastReceiverNotice(playback.castReceiverMayPlayOn, snackbarHostState)
                // Once per refused edit; a newer refusal replaces the message instead of queueing it.
                LaunchedEffect(playback.refusedEdit) {
                    if (playback.refusedEdit != 0L) {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(getString(R.string.queue_changed_try_again), duration = SnackbarDuration.Short)
                    }
                }

                // Built once: the song menus read the favorites through it (LocalFavorites).
                val favoriteActions = remember { favoriteActions(::confirm, ::notify) }
                val actions = PlayerActions(
                    onPlayPause = playerConnection::playPause,
                    onNext = playerConnection::next,
                    onPrevious = playerConnection::previous,
                    onNextTrack = playerConnection::nextTrack,
                    onPreviousTrack = playerConnection::previousTrack,
                    onToggleShuffle = playerConnection::toggleShuffle,
                    onCycleRepeat = playerConnection::cycleRepeatMode,
                    onQueueItemClick = playerConnection::playAt,
                    onTrackClick = { index ->
                        val tracks = libraryState.tracks
                        lifecycleScope.launch { playerConnection.playTracks(tracks, index) }
                    },
                    onPlayTracks = { tracks, index ->
                        lifecycleScope.launch { playerConnection.playTracks(tracks, index) }
                    },
                    onShuffleTracks = { tracks ->
                        lifecycleScope.launch { playerConnection.shuffleAll(tracks) }
                    },
                    onShuffleAll = {
                        // The whole library (every folder), not only the rows on screen.
                        val tracks = libraryState.tracks
                        lifecycleScope.launch { playerConnection.shuffleAll(tracks) }
                    },
                    onPlayNext = { track ->
                        if (playerConnection.playNext(track)) confirm(R.string.play_next_confirmation, track)
                    },
                    onAddToQueue = { track ->
                        if (playerConnection.addToQueue(track)) confirm(R.string.added_to_queue, track)
                    },
                    onRemoveFromQueue = { queue, index -> playerConnection.removeFromQueue(queue, index) },
                    onMoveInQueue = { queue, from, to -> playerConnection.moveInQueue(queue, from, to) },
                    onClearUpcoming = { queue -> playerConnection.clearUpcoming(queue) },
                    onSetSleepTimer = playerConnection::setSleepTimer,
                    onAddFolder = { launchFolderPicker { pickFolder.launch(null) } },
                    onReauthorizeFolder = { folder -> launchFolderPicker { pickFolder.launch(folder.uri) } },
                    onRemoveFolder = { folder ->
                        library.removeFolder(folder.key) { relocations -> moveSessionOffFolder(folder.key, relocations) }
                    },
                    onRefreshLibrary = library::refresh,
                    onRetryConnection = playerConnection::connect,
                    onSectionsChange = sections::setLayout,
                    onSectionVisited = sections::setLastVisited,
                    onPlayMatchesChange = searchSettings::setPlayMatches,
                    onThemeChange = themeStore::set,
                    playlists = playlistActions(::notify),
                    favorites = favoriteActions,
                    updates = updateActions,
                )
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                ) { innerPadding ->
                    // Read from disk in the background once per process: the first section to open
                    // depends on them, so the screen waits for them (a few milliseconds).
                    val settings = sectionSettings
                    val searchPlaysMatches = playMatches
                    if (settings != null && searchPlaysMatches != null && storedTheme != null) {
                        // Every cover without an image (song lists, Now Playing) shows the placeholder chosen in Más › Tema.
                        CompositionLocalProvider(LocalCoverPlaceholder provides chosenTheme.coverPlaceholder) {
                            PlayerScreen(
                                playback = playback,
                                library = libraryState,
                                actions = actions,
                                modifier = Modifier.padding(innerPadding),
                                nowPlayingSupport = nowPlayingSupport,
                                sections = settings,
                                searchPlaysMatches = searchPlaysMatches,
                                updates = updateState,
                                theme = chosenTheme,
                                // Defined per build type (src/debug, src/release): main has no Cast reference.
                                castButton = nowPlayingCastButton(),
                            )
                        }
                    }
                    UpdatePrompt(updateState, updateActions)
                }
            }
        }
    }

    /**
     * The system bars drawn over Nezh's own background (edge to edge) with icons readable on
     * [appearance]'s, and the window behind Compose filled with [background] (null: the window
     * theme's), so no other color shows while Compose draws or recreates.
     */
    private fun showAppearance(appearance: Appearance, background: Int?) {
        val bars = when (appearance) {
            Appearance.AMOLED -> SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            // Where the navigation bar's buttons are always white (before Android 8), a dark scrim
            // keeps them visible over a light screen.
            Appearance.LIGHT -> SystemBarStyle.light(android.graphics.Color.TRANSPARENT, LIGHT_NAVIGATION_SCRIM)
        }
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        background?.let { window.setBackgroundDrawable(it.toDrawable()) }
    }

    /**
     * Hands the verified update to Android's installer (a session), after checking it again;
     * Android asks the user to confirm. Where Nezh may not ask to install apps yet, explains how
     * to allow it.
     */
    private fun installUpdate() {
        lifecycleScope.launch {
            val apk = updates.verifiedApkForInstall() ?: return@launch
            if (!UpdateInstaller.mayRequestInstalls(this@MainActivity)) {
                updates.reportInstallProblem(UpdateProblem.INSTALL_NOT_ALLOWED)
                return@launch
            }
            updates.install(apk)
        }
    }

    /**
     * Opens Android's confirmation for an update session, from this visible Activity (a receiver
     * may not start activities while Nezh is in the background). If Android refuses, the session
     * keeps waiting and the screen still offers to continue or to install again.
     */
    private fun showInstallConfirmation(sessionId: Int) {
        val confirmation = (application as NezhApplication).sessionInstaller.confirmation(sessionId) ?: return
        try {
            startActivity(confirmation)
        } catch (e: ActivityNotFoundException) {
            updates.reportInstallProblem(UpdateProblem.INSTALLER_UNAVAILABLE)
        } catch (e: SecurityException) {
            updates.reportInstallProblem(UpdateProblem.INSTALLER_UNAVAILABLE)
        }
    }

    private val playlistStore: PlaylistStore get() = (application as NezhApplication).playlists
    private val favoritesStore: FavoritesStore get() = (application as NezhApplication).favorites

    /**
     * The favorites actions. Edits run in the application's scope, as playlist edits do; each one is
     * confirmed ([confirm]: a message and the song) or, if Room refused it, gives one notice.
     */
    private fun favoriteActions(confirm: (Int, Track) -> Unit, notify: (String) -> Unit): FavoriteActions {
        val appScope = (application as NezhApplication).appScope
        fun edit(track: Track, done: Int, operation: suspend () -> FavoriteResult) {
            appScope.launch {
                when (operation()) {
                    FavoriteResult.FAILED -> notify(getString(R.string.favorites_change_failed))
                    else -> confirm(done, track)
                }
            }
        }
        fun play(rows: List<FavoriteRow>, startTrackId: String?, shuffle: Boolean) {
            lifecycleScope.launch {
                val queue = playableFavorites(rows, startTrackId)
                when {
                    queue.tracks.isEmpty() -> notify(getString(R.string.favorites_nothing_available))
                    shuffle -> playerConnection.shuffleAll(queue.tracks)
                    else -> playerConnection.playTracks(queue.tracks, queue.startIndex)
                }
                if (queue.tracks.isNotEmpty() && queue.skipped > 0) {
                    notify(resources.getQuantityString(R.plurals.playlist_skipped, queue.skipped, queue.skipped))
                }
            }
        }
        return FavoriteActions(
            observe = favoritesStore::observe,
            onAdd = { track -> edit(track, R.string.favorites_added) { favoritesStore.add(track) } },
            onRemove = { track -> edit(track, R.string.favorites_removed) { favoritesStore.remove(track.id) } },
            onPlay = { rows, startTrackId -> play(rows, startTrackId, shuffle = false) },
            onShuffle = { rows -> play(rows, startTrackId = null, shuffle = true) },
        )
    }
    private val playlistImporter: PlaylistImporter get() = (application as NezhApplication).playlistImporter

    /**
     * The Playlists actions. Edits run in the application's scope, so leaving a screen or the Activity
     * does not cancel them (the process dying does: a transaction is then simply not applied); each
     * gives at most one notice.
     */
    private fun playlistActions(notify: (String) -> Unit): PlaylistActions {
        val appScope = (application as NezhApplication).appScope
        fun edit(operation: suspend () -> PlaylistResult, onDone: (PlaylistResult) -> Unit = {}) {
            appScope.launch {
                val result = operation()
                if (result == PlaylistResult.Failed) notify(getString(R.string.playlist_change_failed))
                onDone(result)
            }
        }
        fun added(name: String, count: Int) = notify(resources.getQuantityString(R.plurals.playlist_added, count, count, name))
        return PlaylistActions(
            observePlaylists = playlistStore::observePlaylists,
            observeEntries = playlistStore::observeEntries,
            onCreate = { name, onCreated ->
                edit({ playlistStore.create(name) }) { if (it is PlaylistResult.Created) onCreated(it.id) }
            },
            onCreateWithTracks = { name, tracks ->
                edit({ playlistStore.createWithTracks(name, tracks) }) { if (it is PlaylistResult.Created) added(name.trim(), it.added) }
            },
            onRename = { id, name -> edit({ playlistStore.rename(id, name) }) },
            onSetDescription = { id, description -> edit({ playlistStore.setDescription(id, description) }) },
            onDelete = { id -> edit({ playlistStore.delete(id) }) },
            onMovePlaylist = { id, afterId, onRejected ->
                edit({ playlistStore.movePlaylist(id, afterId) }) { if (it !is PlaylistResult.Done) onRejected() }
            },
            onAddTracks = { id, name, tracks ->
                edit({ playlistStore.addTracks(id, tracks) }) { if (it is PlaylistResult.Done) added(name, it.count) }
            },
            onRemoveEntries = { id, entryIds ->
                edit({ playlistStore.removeEntries(id, entryIds) }) {
                    if (it is PlaylistResult.Done && it.count > 0) notify(resources.getQuantityString(R.plurals.playlist_removed, it.count, it.count))
                }
            },
            onMoveEntry = { entryId, afterId, onRejected ->
                edit({ playlistStore.moveEntry(entryId, afterId) }) { if (it !is PlaylistResult.Done) onRejected() }
            },
            onPlay = { id, startEntryId -> playPlaylist(id, startEntryId, shuffle = false, notify) },
            onShuffle = { id -> playPlaylist(id, startEntryId = null, shuffle = true, notify) },
            onUnavailable = { notify(getString(R.string.playlist_song_unavailable)) },
            onSetCover = { id, image ->
                appScope.launch {
                    val covers = (application as NezhApplication).playlistCovers
                    when (val made = withContext(Dispatchers.Default) { covers.process { contentResolver.openInputStream(image) } }) {
                        is CoverImage.Ready -> edit({ playlistStore.setCover(id, made.cover) })
                        CoverImage.TooLarge -> notify(getString(R.string.playlist_cover_too_large))
                        CoverImage.Unusable -> notify(getString(R.string.playlist_cover_unusable))
                    }
                }
            },
            onRemoveCover = { id -> edit({ playlistStore.setCover(id, null) }) },
            coverUri = { file -> Uri.fromFile(playlistStore.coverFile(file)).toString() },
            importer = playlistImporter,
            exporter = (application as NezhApplication).playlistExporter,
            restorer = (application as NezhApplication).playlistRestorer,
        )
    }

    /** Plays the playlist's available songs (see [playPlaylist]); unavailable ones are counted in one notice. */
    private fun playPlaylist(id: String, startEntryId: String?, shuffle: Boolean, notify: (String) -> Unit) {
        lifecycleScope.launch {
            val entries = playlistStore.entries(id)
            val queue = playerConnection.playPlaylist(entries, library.state.value.tracksById, startEntryId, shuffle)
            when {
                queue.tracks.isEmpty() -> notify(getString(R.string.playlist_nothing_available))
                queue.skipped > 0 -> notify(resources.getQuantityString(R.plurals.playlist_skipped, queue.skipped, queue.skipped))
            }
        }
    }

    private val lyricsReader by lazy { LyricsReader(this) }

    /** Position, seeking, lyrics and technical info for Now Playing. File reads run on IO. */
    private val nowPlayingSupport by lazy {
        NowPlayingSupport(
            positionMs = playerConnection::positionMs,
            durationMs = playerConnection::durationMs,
            seekTo = playerConnection::seekTo,
            currentEntryId = playerConnection::currentEntryId,
            seekWithinEntry = playerConnection::seekWithinEntry,
            currentDocument = playerConnection::currentDocumentUri,
            loadLyrics = { uri -> withContext(Dispatchers.IO) { lyricsReader.read(uri) } },
            technicalInfo = {
                // Player state is read on the main thread; the file size query runs on IO.
                val format = playerConnection.currentAudioFormat()
                val mediaId = playerConnection.state.value.currentMediaId
                val track = mediaId?.let { library.state.value.tracksById[it] }
                val duration = track?.durationMs ?: playerConnection.durationMs().takeIf { it > 0 }
                val uri = playerConnection.currentDocumentUri()
                val size = uri?.let { withContext(Dispatchers.IO) { documentSize(it) } }
                technicalInfo(format, track?.relativePath ?: track?.title, size, duration) { id, args -> getString(id, *args) }
            },
        )
    }

    /** Size of a document from its provider, or null if the provider does not report it. */
    private fun documentSize(uri: Uri): Long? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    } catch (e: SecurityException) {
        Log.i(TAG, "Size not readable: ${e.javaClass.simpleName}")
        null
    } catch (e: IllegalArgumentException) {
        Log.i(TAG, "Size not readable: ${e.javaClass.simpleName}")
        null
    }

    override fun onStart() {
        super.onStart()
        playerConnection.connect()
    }

    override fun onResume() {
        super.onResume()
        // An installation session that ended while Nezh was away no longer keeps it waiting.
        updates.refreshInstall()
    }

    override fun onStop() {
        playerConnection.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        // The last playback state is kept only for the Activity that replaces this one (a rotation).
        // Otherwise no screen will show it, and it would hold the queue's data for nothing.
        if (!isChangingConfigurations) (application as NezhApplication).lastPlaybackState.forget()
        super.onDestroy()
    }

    /**
     * Keeps the queue consistent with the library: removes the tracks of folders the user removed
     * (see [com.nezhlabs.nezh.library.QueueFilter]). Runs whenever the library changes or the UI
     * (re)connects.
     */
    private fun keepQueueWithinLibrary() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Never prune before the folder list is known.
                val filters = library.state
                    .map { if (it.loaded) it.queueFilter() else null }
                    .distinctUntilChanged()
                val connected = playerConnection.state
                    .map { it.connection == ConnectionStatus.CONNECTED }
                    .distinctUntilChanged()
                combine(filters, connected) { filter, isConnected -> filter?.takeIf { isConnected } }
                    // distinct before filtering, so a reconnect (null -> filter) prunes again.
                    .distinctUntilChanged()
                    .filterNotNull()
                    .collect { filter ->
                        // Where each queued track can still be played from (any configured folder,
                        // with or without permission): such entries move there instead of leaving.
                        val queue = playerConnection.state.value.queue
                        val locations = library.locationsOf((0 until queue.size).map { queue[it].id })
                        playerConnection.removeItemsNotAllowed(filter.copy(relocations = locations))
                    }
            }
        }
    }

    /**
     * Before folder [folder] is removed, while its permission is still held: the queue entries of
     * its tracks still in other folders move to those files ([relocations]), in the saved session and
     * in the live queue (PlaybackSessionStore.relocate). False, and the folder is not removed, if that
     * did not finish in time: it is then cancelled, so nothing moves after the permission is gone.
     */
    private suspend fun moveSessionOffFolder(folder: FolderKey, relocations: Map<String, String>): Boolean {
        if (relocations.isEmpty()) return true
        val relocation = (application as NezhApplication).playbackSession.relocate(folder, relocations)
        return withContext(Dispatchers.IO) { relocation.await(RELOCATION_START_TIMEOUT_MS, RELOCATION_RUN_TIMEOUT_MS) }
    }

    private fun launchFolderPicker(launch: () -> Unit) {
        try {
            launch()
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "No folder picker available", e)
            Toast.makeText(this, R.string.error_picker_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val TAG = "MainActivity"
        /** How long a folder removal waits for the queue to start moving (the writer may be busy saving). */
        const val RELOCATION_START_TIMEOUT_MS = 2_500L
        /** Once started, how long it may take (one transaction and one change on the player thread). */
        const val RELOCATION_RUN_TIMEOUT_MS = 10_000L
    }
}

@Composable
private fun noticeText(notice: LibraryNotice): String = when (notice) {
    LibraryNotice.FolderAlreadyAdded -> stringResource(R.string.notice_folder_already_added)
    LibraryNotice.StorageRootNotAllowed -> stringResource(R.string.notice_storage_root_not_allowed)
    LibraryNotice.InvalidFolder -> stringResource(R.string.notice_invalid_folder)
    LibraryNotice.PermissionNotPersisted -> stringResource(R.string.notice_permission_not_persisted)
    is LibraryNotice.PermissionsLost ->
        pluralStringResource(R.plurals.notice_permissions_lost, notice.count, notice.count)
    LibraryNotice.SaveFailed -> stringResource(R.string.notice_save_failed)
}

@Composable
private fun restoreNoticeText(notice: RestoreNotice): String = when (notice) {
    RestoreNotice.Restored -> stringResource(R.string.restore_done)
    RestoreNotice.RestoredAsCopy -> stringResource(R.string.restore_done_copy)
    RestoreNotice.Cancelled -> stringResource(R.string.restore_cancelled)
    RestoreNotice.Unreadable -> stringResource(R.string.import_unreadable_file)
    RestoreNotice.Failed -> stringResource(R.string.restore_failed)
    is RestoreNotice.Rejected -> when (notice.reason) {
        BackupRejection.INVALID -> stringResource(R.string.restore_invalid)
        BackupRejection.UNSUPPORTED_VERSION -> stringResource(R.string.restore_newer_version)
        BackupRejection.TOO_LARGE -> stringResource(R.string.restore_too_large)
    }
}

@Composable
private fun exportNoticeText(notice: ExportNotice): String = when (notice) {
    ExportNotice.Saved -> stringResource(R.string.export_saved)
    ExportNotice.SavedWithoutCover -> stringResource(R.string.export_saved_without_cover)
    ExportNotice.Cancelled -> stringResource(R.string.export_cancelled)
    ExportNotice.Failed -> stringResource(R.string.export_failed)
}

@Composable
private fun importNoticeText(notice: ImportNotice): String = when (notice) {
    ImportNotice.LibraryBusy -> stringResource(R.string.import_library_busy)
    ImportNotice.FileUnreadable -> stringResource(R.string.import_unreadable_file)
    ImportNotice.CreateFailed -> stringResource(R.string.import_failed)
    ImportNotice.ReportSaved -> stringResource(R.string.import_report_saved)
    ImportNotice.ReportNotSaved -> stringResource(R.string.import_report_not_saved)
    ImportNotice.ReportFailed -> stringResource(R.string.import_report_failed)
    is ImportNotice.Rejected -> when (notice.reason) {
        ImportRejection.UNSUPPORTED_FORMAT -> stringResource(R.string.import_rejected_unsupported)
        ImportRejection.TOO_LARGE -> stringResource(R.string.import_rejected_too_large, MAX_IMPORT_BYTES / (1024 * 1024))
        ImportRejection.TOO_MANY_ENTRIES -> pluralStringResource(R.plurals.import_rejected_too_many, MAX_IMPORT_ENTRIES, MAX_IMPORT_ENTRIES)
        ImportRejection.UNREADABLE_ENCODING -> stringResource(R.string.import_rejected_encoding)
        ImportRejection.HLS_PLAYLIST -> stringResource(R.string.import_rejected_hls)
        ImportRejection.MALFORMED -> stringResource(R.string.import_rejected_malformed)
        ImportRejection.NOT_A_SINGLE_PLAYLIST -> stringResource(R.string.import_rejected_not_single)
        ImportRejection.UNSAFE_XML -> stringResource(R.string.import_rejected_unsafe)
    }
}

/** Light appearance, before Android 8: behind the always-white navigation buttons (androidx.activity's default dark scrim). */
private const val LIGHT_NAVIGATION_SCRIM = 0x801B1B1B.toInt()
