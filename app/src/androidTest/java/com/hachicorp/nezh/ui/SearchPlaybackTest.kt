package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.NezhApplication
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.TitleOrder
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackService
import com.hachicorp.nezh.playback.PlaybackSessionStore
import com.hachicorp.nezh.playback.PlayerConnection
import com.hachicorp.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Buscar's results played through the real path (PlayerConnection → PlaybackService), wired as
 * MainActivity wires them: with «Reproducir coincidencias» the queue is every match in the order
 * shown, from the song tapped; without it, that song alone. The song menus, shuffle, repeat and the
 * saved session keep their own rules.
 */
@RunWith(AndroidJUnit4::class)
class SearchPlaybackTest {

    @get:Rule
    val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "s")
    private val folder = FolderKey(TestTreeProvider.AUTHORITY, "s")
    private val songs = listOf(
        "Bésame Mucho" to "Consuelo Velázquez",
        "Come Together" to "The Beatles",
        "Zafiro" to "Banda Z",
        "Abbey Road" to "The Beatles",
        "Canción" to null,
        "Mar azul" to "Banda Z",
    )

    private fun track(name: String, artist: String?): Track {
        val docId = "s/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name, relativePath = docId, folder = folder, fileTitle = name, artist = artist,
        )
    }

    /** In library order (TitleOrder), as MusicLibrary gives it. */
    private val library = TitleOrder.sort(songs.map { (name, artist) -> track(name, artist) }).let { (sorted, sections) ->
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, tree, "s", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }

    /** "an" matches Banda Z's two songs (artist) and Canción (title), shown in this order; nothing by the others. */
    private val query = "an"
    private val matchesShown = listOf("Mar azul", "Zafiro", "Canción")

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController

    @Before
    fun setUp() {
        val spec = songs.joinToString("\n") { "s/${it.first}.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        connection = onMain { PlayerConnection(context).also { it.connect() } }
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        compose.waitUntil(10_000) { connection.state.value.connection == ConnectionStatus.CONNECTED }
    }

    @After
    fun tearDown() {
        onMain {
            if (connection.state.value.shuffleEnabled) connection.toggleShuffle()
            watcher.repeatMode = Player.REPEAT_MODE_OFF
            watcher.stop()
            watcher.clearMediaItems()
            watcher.release()
            connection.disconnect()
        }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    /** Buscar as MainActivity shows it, with its checkbox state held here (on at first, as on a new install). */
    private fun showSearch() {
        compose.setContent {
            var playMatches by remember { mutableStateOf(true) }
            NezhTheme {
                SearchScreen(
                    library = library,
                    currentMediaId = null,
                    playMatches = playMatches,
                    onPlayMatchesChange = { playMatches = it },
                    // As MainActivity: lifecycleScope (main thread) → playTracks.
                    onPlayTracks = { tracks, index -> CoroutineScope(Dispatchers.Main.immediate).launch { connection.playTracks(tracks, index) } },
                    onPlayNext = { connection.playNext(it) },
                    onAddToQueue = { connection.addToQueue(it) },
                )
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput(query)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Zafiro")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun titleOf(mediaId: String) = library.tracks.single { it.id == mediaId }.title
    private fun queueTitles(): List<String> = onMain { (0 until watcher.mediaItemCount).map { titleOf(watcher.getMediaItemAt(it).mediaId) } }
    private fun currentTitle(): String? = onMain { watcher.currentMediaItem?.mediaId?.let(::titleOf) }

    private fun tapAndWaitForPlay(title: String, count: Int) {
        compose.onNodeWithText(title).performClick()
        compose.waitUntil(15_000) { onMain { watcher.isPlaying && watcher.mediaItemCount == count && watcher.currentMediaItem?.mediaId?.let(::titleOf) == title } }
    }

    private fun menu(title: String, action: Int) {
        compose.onNodeWithContentDescription(uiText(R.string.action_track_options, title)).performClick()
        compose.onNodeWithText(uiText(action)).performClick()
    }

    @Test
    fun checkedPlaysEveryMatchInTheOrderShownFromTheSongTapped() {
        showSearch()
        tapAndWaitForPlay("Zafiro", matchesShown.size)
        assertEquals("only the matches, in the order shown (no other song)", matchesShown, queueTitles())
        assertEquals("the song tapped plays first", "Zafiro", currentTitle())
        onMain {
            assertEquals("then the next match", 2, watcher.nextMediaItemIndex)
            watcher.seekToNextMediaItem()
        }
        compose.waitUntil(5_000) { currentTitle() == "Canción" }
        onMain { assertEquals("no wrap to the first result with repeat off", C.INDEX_UNSET, watcher.nextMediaItemIndex) }
    }

    @Test
    fun uncheckedPlaysOnlyThatSong() {
        showSearch()
        compose.onNodeWithText(uiText(R.string.search_play_matches)).performClick()
        tapAndWaitForPlay("Zafiro", 1)
        assertEquals(listOf("Zafiro"), queueTitles())
    }

    @Test
    fun playNextAndAddToQueueWorkWithMatches() {
        showSearch()
        tapAndWaitForPlay("Mar azul", matchesShown.size)
        menu("Canción", R.string.action_play_next)
        compose.waitUntil(5_000) { queueTitles().size == 4 }
        menu("Zafiro", R.string.action_add_to_queue)
        compose.waitUntil(5_000) { queueTitles().size == 5 }
        assertEquals(listOf("Mar azul", "Canción", "Zafiro", "Canción", "Zafiro"), queueTitles())
        assertEquals("the menu does not change the song playing", "Mar azul", currentTitle())
    }

    @Test
    fun playNextAndAddToQueueWorkWithTheSongAlone() {
        showSearch()
        compose.onNodeWithText(uiText(R.string.search_play_matches)).performClick()
        tapAndWaitForPlay("Zafiro", 1)
        menu("Canción", R.string.action_add_to_queue)
        compose.waitUntil(5_000) { queueTitles().size == 2 }
        menu("Mar azul", R.string.action_play_next)
        compose.waitUntil(5_000) { queueTitles().size == 3 }
        assertEquals(listOf("Zafiro", "Mar azul", "Canción"), queueTitles())
        assertEquals("Zafiro", currentTitle())
    }

    /** Shuffle keeps Música's rule: the song tapped first, the rest of the queue (only matches) at random. */
    @Test
    fun withShuffleTheSongTappedComesFirstAndOnlyMatchesFollow() {
        onMain { connection.toggleShuffle() }
        compose.waitUntil(5_000) { onMain { watcher.shuffleModeEnabled } }
        showSearch()
        tapAndWaitForPlay("Zafiro", matchesShown.size)
        onMain {
            assertTrue("shuffle stays on", watcher.shuffleModeEnabled)
            assertEquals("first in the play order", C.INDEX_UNSET, watcher.previousMediaItemIndex)
        }
        assertEquals(matchesShown.sorted(), queueTitles().sorted())
    }

    /** Repeat keeps its rule: Repeat All goes from the last match back to the first; nothing else is added. */
    @Test
    fun repeatAllWrapsToTheFirstMatch() {
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        showSearch()
        tapAndWaitForPlay("Canción", matchesShown.size)
        onMain { assertEquals(0, watcher.nextMediaItemIndex) }
        assertEquals("Mar azul", titleOf(onMain { watcher.getMediaItemAt(watcher.nextMediaItemIndex).mediaId }))
        assertEquals(matchesShown, queueTitles())
    }

    /** The search queue is saved as any queue: its entries, in order, and the song playing. */
    @Test
    fun theSearchQueueIsTheSavedSession() {
        showSearch()
        tapAndWaitForPlay("Zafiro", matchesShown.size)
        val store = (context.applicationContext as NezhApplication).playbackSession
        val ids = matchesShown.map { title -> library.tracks.single { it.title == title }.id }
        // Saves run after the player reports the change: read until the save of this queue is there.
        val deadline = System.currentTimeMillis() + 10_000
        var plan = saved(store)?.plan
        while (plan?.entries?.map { it.trackId } != ids && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            plan = saved(store)?.plan
        }
        assertEquals(ids, plan?.entries?.map { it.trackId })
        assertEquals("the song playing", 1, plan?.currentIndex)
        val entryIds = onMain { (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).mediaId } }
        assertEquals(ids, entryIds)
    }

    private fun saved(store: PlaybackSessionStore): PlaybackSessionStore.Restored? {
        store.awaitWrites()
        val result = AtomicReference<PlaybackSessionStore.Restored?>()
        val done = CountDownLatch(1)
        store.load { result.set(it); done.countDown() }
        check(done.await(10, TimeUnit.SECONDS))
        return result.get()
    }
}
