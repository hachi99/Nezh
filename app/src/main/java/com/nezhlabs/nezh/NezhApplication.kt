package com.nezhlabs.nezh

import android.app.Application
import android.content.res.Configuration
import android.util.Log
import com.nezhlabs.nezh.library.FolderStore
import com.nezhlabs.nezh.library.LibraryIndexer
import com.nezhlabs.nezh.library.MusicLibrary
import com.nezhlabs.nezh.library.PlatformMetadataReader
import com.nezhlabs.nezh.library.SafFolderPermissions
import com.nezhlabs.nezh.library.SafTreeScanner
import com.nezhlabs.nezh.library.artwork.ArtworkCacheManager
import com.nezhlabs.nezh.library.artwork.ArtworkStore
import com.nezhlabs.nezh.library.db.NezhDatabase
import com.nezhlabs.nezh.library.playlist.PlaylistCoverProcessor
import com.nezhlabs.nezh.library.playlist.PlaylistStore
import com.nezhlabs.nezh.library.favorites.FavoritesStore
import com.nezhlabs.nezh.library.playlist.exports.AndroidVolumeDirectories
import com.nezhlabs.nezh.library.playlist.exports.ContentResolverExportFiles
import com.nezhlabs.nezh.library.playlist.exports.ContentResolverRestoreFiles
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExporter
import com.nezhlabs.nezh.library.playlist.exports.PlaylistRestorer
import com.nezhlabs.nezh.library.playlist.imports.ContentResolverImportFiles
import com.nezhlabs.nezh.library.playlist.imports.PlaylistImporter
import com.nezhlabs.nezh.library.playlist.imports.ReportLanguages
import com.nezhlabs.nezh.playback.LastPlaybackState
import com.nezhlabs.nezh.playback.PlaybackSessionStore
import com.nezhlabs.nezh.playback.StringLookup
import com.nezhlabs.nezh.ui.SearchSettingsStore
import com.nezhlabs.nezh.ui.SectionStore
import com.nezhlabs.nezh.ui.ThemeSettingsStore
import com.nezhlabs.nezh.update.ApkDownloader
import com.nezhlabs.nezh.update.GithubReleaseSource
import com.nezhlabs.nezh.update.PlatformApkInspector
import com.nezhlabs.nezh.update.PlatformHttpGet
import com.nezhlabs.nezh.update.PreferencesUpdateStore
import com.nezhlabs.nezh.update.SessionInstaller
import com.nezhlabs.nezh.update.UpdateManager
import com.nezhlabs.nezh.update.installedApp
import com.nezhlabs.nezh.update.parseGithubRelease
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/** Creates the app-wide objects on first use (manual wiring, no DI framework). */
class NezhApplication : Application() {

    private val scope: CoroutineScope by lazy {
        val errors = CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "Unexpected library error", throwable)
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + errors)
    }

    val database: NezhDatabase by lazy { NezhDatabase.open(this) }

    /** Private persistent storage (not cacheDir, which Android may clear at any time). */
    private val artworkStore: ArtworkStore by lazy { ArtworkStore(File(filesDir, "artwork")) }

    val artworkCache: ArtworkCacheManager by lazy {
        ArtworkCacheManager(artworkStore, database.artworkDao(), database.trackDao())
    }

    /** App-wide library state; survives Activity recreation. */
    val library: MusicLibrary by lazy {
        val scanner = SafTreeScanner(contentResolver)
        MusicLibrary(
            db = database,
            indexer = LibraryIndexer(database, scanner, PlatformMetadataReader(this), artworkCache),
            artwork = artworkCache,
            artworkDirectory = artworkStore.directory,
            permissions = SafFolderPermissions(scanner),
            legacyStore = FolderStore(this),
            scope = scope,
        )
    }

    /** The last playback session, saved by PlaybackService so it can be restored after the process dies. */
    internal val playbackSession: PlaybackSessionStore by lazy { PlaybackSessionStore(database, artworkStore.directory) }

    /** Where a remote (Cast) session reaches the playback service; nothing of Cast exists until one connects. */
    internal val castMode: com.nezhlabs.nezh.playback.cast.CastModeHub by lazy { com.nezhlabs.nezh.playback.cast.CastModeHub() }

    /**
     * The user's playlists. Their own covers live in filesDir/playlist-covers, apart from the music
     * artwork (filesDir/artwork) and its cleanup; leftovers of an interrupted cover change are removed
     * once per process.
     */
    val playlists: PlaylistStore by lazy {
        PlaylistStore(database, ArtworkStore(File(filesDir, "playlist-covers"))).also { store -> scope.launch { store.sweepCovers() } }
    }

    /** The user's favorite songs (Room's favorites table); the only writer. */
    val favorites: FavoritesStore by lazy { FavoritesStore(database) }

    /** Makes picked images into playlist covers. */
    val playlistCovers: PlaylistCoverProcessor by lazy { PlaylistCoverProcessor() }

    /**
     * «Importar playlist»: its analysis, preview, playlist to open and report to save survive the
     * Activity being recreated (not the process). Its report is in the system's language.
     */
    val playlistImporter: PlaylistImporter by lazy {
        PlaylistImporter(
            scope = scope,
            files = ContentResolverImportFiles(contentResolver),
            library = { library.state.value },
            createPlaylist = playlists::createImported,
            strings = StringLookup { id, args -> getString(id, *args) },
            report = ReportLanguages(english = stringsIn(Locale.ENGLISH), spanish = stringsIn(Locale.forLanguageTag("es"))),
        )
    }

    /** «Exportar» of a playlist: the export waiting for «Save as» survives the Activity being recreated (not the process). */
    val playlistExporter: PlaylistExporter by lazy {
        PlaylistExporter(
            scope = scope,
            files = ContentResolverExportFiles(this),
            read = playlists::exportData,
            volumes = AndroidVolumeDirectories(this),
        )
    }

    /** «Restaurar un respaldo Nezh»: a restore under way survives the Activity being recreated (not the process). */
    val playlistRestorer: PlaylistRestorer by lazy {
        PlaylistRestorer(scope = scope, files = ContentResolverRestoreFiles(ContentResolverImportFiles(contentResolver)), restore = playlists::restore)
    }

    /** This app's texts in [locale], whatever the system's language (resources only: no setting changes). */
    private fun stringsIn(locale: Locale): StringLookup {
        val configuration = Configuration(resources.configuration).apply { setLocale(locale) }
        val localized = createConfigurationContext(configuration)
        return StringLookup { id, args -> localized.getString(id, *args) }
    }

    /**
     * For operations that must not be cancelled when a screen or the Activity goes away (playlist
     * edits). It lives as long as the process, no longer.
     */
    val appScope: CoroutineScope get() = scope

    /** Which sections the bar shows, in what order, and the last one visited; survives Activity recreation. */
    val sections: SectionStore by lazy { SectionStore(this, scope) }

    /** Buscar's «Reproducir coincidencias»; survives Activity recreation. */
    val searchSettings: SearchSettingsStore by lazy { SearchSettingsStore(this, scope) }

    /** Más › Tema; read by MainActivity before it draws. */
    val themeSettings: ThemeSettingsStore by lazy { ThemeSettingsStore(this, scope) }

    /**
     * The player's last state as a connection saw it: a recreated Activity's new connection shows
     * it while it connects. In memory only (this process); the player stays the authority.
     */
    val lastPlaybackState = LastPlaybackState()

    /**
     * Updates from GitHub Releases: what was found and downloaded survives the process (the
     * "updates" preferences and filesDir/updates); checks and downloads run only when asked.
     */
    /** The installation sessions of updates; holds Android's confirmation screens in memory. */
    val sessionInstaller: SessionInstaller by lazy { SessionInstaller(this) }

    val updates: UpdateManager by lazy {
        val http = PlatformHttpGet()
        UpdateManager(
            scope = scope,
            store = PreferencesUpdateStore(this),
            source = GithubReleaseSource(http, ::parseGithubRelease),
            downloader = ApkDownloader(http, PlatformApkInspector(packageManager), File(filesDir, "updates")),
            sessions = sessionInstaller,
            installed = installedApp(this),
            clock = System::currentTimeMillis,
        )
    }

    private companion object {
        const val TAG = "NezhApplication"
    }
}
