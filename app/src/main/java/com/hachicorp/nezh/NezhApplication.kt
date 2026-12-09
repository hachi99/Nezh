package com.hachicorp.nezh

import android.app.Application
import android.content.res.Configuration
import android.util.Log
import com.hachicorp.nezh.library.FolderStore
import com.hachicorp.nezh.library.LibraryIndexer
import com.hachicorp.nezh.library.MusicLibrary
import com.hachicorp.nezh.library.PlatformMetadataReader
import com.hachicorp.nezh.library.SafFolderPermissions
import com.hachicorp.nezh.library.SafTreeScanner
import com.hachicorp.nezh.library.artwork.ArtworkCacheManager
import com.hachicorp.nezh.library.artwork.ArtworkStore
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.playlist.PlaylistCoverProcessor
import com.hachicorp.nezh.library.playlist.PlaylistStore
import com.hachicorp.nezh.library.playlist.imports.ContentResolverImportFiles
import com.hachicorp.nezh.library.playlist.imports.PlaylistImporter
import com.hachicorp.nezh.library.playlist.imports.ReportLanguages
import com.hachicorp.nezh.playback.LastPlaybackState
import com.hachicorp.nezh.playback.PlaybackSessionStore
import com.hachicorp.nezh.playback.StringLookup
import com.hachicorp.nezh.ui.SearchSettingsStore
import com.hachicorp.nezh.ui.SectionStore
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

    /**
     * The user's playlists. Their own covers live in filesDir/playlist-covers, apart from the music
     * artwork (filesDir/artwork) and its cleanup; leftovers of an interrupted cover change are removed
     * once per process.
     */
    val playlists: PlaylistStore by lazy {
        PlaylistStore(database, ArtworkStore(File(filesDir, "playlist-covers"))).also { store -> scope.launch { store.sweepCovers() } }
    }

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

    /**
     * The player's last state as a connection saw it: a recreated Activity's new connection shows
     * it while it connects. In memory only (this process); the player stays the authority.
     */
    val lastPlaybackState = LastPlaybackState()

    private companion object {
        const val TAG = "NezhApplication"
    }
}
