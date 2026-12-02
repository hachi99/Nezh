package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import com.hachicorp.nezh.playback.PlayerConnection
import com.hachicorp.nezh.playback.entryId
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
import java.util.concurrent.TimeUnit

/**
 * Songs played from Álbumes, Artistas and Géneros through the real path (PlayerConnection →
 * PlaybackService), wired as MainActivity wires them: the album's songs in the order shown (or one
 * artist's, from their discography), from the song tapped. Shuffle and repeat keep their own
 * rules, and navigating alone never touches the queue.
 */
@RunWith(AndroidJUnit4::class)
class CollectionPlaybackTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "c")
    private val folder = FolderKey(TestTreeProvider.AUTHORITY, "c")

    /** (title, artist, album, album artist, genre) */
    private val songs = listOf(
        listOf("Bohemian Rhapsody", "Queen", "A Night at the Opera", null, "Rock"),
        listOf("Love of My Life", "Queen", "A Night at the Opera", null, "Rock"),
        listOf("You're My Best Friend", "Queen", "A Night at the Opera", null, "Rock"),
        listOf("Under Pressure", "Queen", "Now 50", "Various Artists", "Pop"),
        listOf("Hips Don't Lie", "Shakira", "Now 50", "Various Artists", "Pop"),
        listOf("Zafiro", "Banda Z", "Mar", null, "Pop"),
    )

    private fun track(s: List<String?>): Track {
        val docId = "c/${s[0]}.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = s[0]!!, relativePath = docId, folder = folder, fileTitle = s[0]!!,
            artist = s[1], album = s[2], albumArtist = s[3], genre = s[4],
        )
    }

    private val library = TitleOrder.sort(songs.map(::track)).let { (sorted, sections) ->
        LibraryState(loaded = true, folders = listOf(LibraryFolder(folder, tree, "c", FolderStatus.READY, sorted.size)), tracks = sorted, sections = sections)
    }

    private lateinit var connection: PlayerConnection
    private lateinit var watcher: MediaController
    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    @Before
    fun setUp() {
        val spec = songs.joinToString("\n") { "c/${it[0]}.mp3|321481|1|formats/mp3_cbr_tagged.mp3" }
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

    /** The app's screen, wired as MainActivity wires it. */
    private fun show() {
        compose.setContent {
            val playback by connection.state.collectAsState()
            NezhTheme {
                PlayerScreen(
                    playback = playback,
                    library = library,
                    actions = PlayerActions(
                        onPlayTracks = { tracks, index -> CoroutineScope(Dispatchers.Main.immediate).launch { connection.playTracks(tracks, index) } },
                        onShuffleTracks = { tracks -> CoroutineScope(Dispatchers.Main.immediate).launch { connection.shuffleAll(tracks) } },
                        onPlayNext = { connection.playNext(it) },
                        onAddToQueue = { connection.addToQueue(it) },
                    ),
                    sections = SectionSettings(SectionLayout.Default.withVisible(Section.GENRES, true)),
                )
            }
        }
    }

    private fun titleOf(mediaId: String) = library.tracks.single { it.id == mediaId }.title
    private fun queueTitles(): List<String> = onMain { (0 until watcher.mediaItemCount).map { titleOf(watcher.getMediaItemAt(it).mediaId) } }
    private fun currentTitle(): String? = onMain { watcher.currentMediaItem?.mediaId?.let(::titleOf) }
    private fun tab(section: Int) = compose.onNode(hasText(uiText(section)) and isTab).performClick()
    private fun waitFor(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    /** Taps [text], waiting for it first (collections are grouped off the main thread). */
    private fun tap(text: String) {
        waitFor(text)
        compose.onAllNodes(hasText(text)).onFirst().performClick()
    }

    private fun tapSongAndWaitForPlay(title: String, count: Int) {
        tap(title)
        compose.waitUntil(15_000) { onMain { watcher.isPlaying && watcher.mediaItemCount == count && watcher.currentMediaItem?.mediaId?.let(::titleOf) == title } }
    }

    // --- «Todo aleatorio» -------------------------------------------------------------------------

    private val shuffleAll get() = uiText(R.string.collection_shuffle_all)

    /** The entries in the order they play from the current one, without repeating. Main thread. */
    private fun playOrder(): List<String?> {
        val timeline = watcher.currentTimeline
        val window = androidx.media3.common.Timeline.Window()
        val order = ArrayList<String?>()
        var i = watcher.currentMediaItemIndex
        while (i != C.INDEX_UNSET) {
            order += timeline.getWindow(i, window).mediaItem.entryId()
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, watcher.shuffleModeEnabled)
        }
        return order
    }

    /** Taps «Todo aleatorio» and waits until the shuffled queue of [expected] plays; checks it is only those, once each. */
    private fun shuffleAndExpect(expected: List<String>) {
        tap(shuffleAll)
        compose.waitUntil(15_000) {
            onMain { watcher.isPlaying && watcher.shuffleModeEnabled && watcher.mediaItemCount == expected.size } &&
                queueTitles().sorted() == expected.sorted()
        }
        assertEquals("only the songs of what is shown, each once", expected.sorted(), queueTitles().sorted())
        onMain {
            assertEquals("the current song starts the play order", C.INDEX_UNSET, watcher.previousMediaItemIndex)
            assertEquals("every entry plays once", expected.size, playOrder().toSet().size)
        }
    }

    /** «Todo aleatorio» is only inside a collection, never on the whole lists. */
    @Test
    fun theWholeListsHaveNoShuffleAll() {
        show()
        tab(R.string.section_artists)
        waitFor("Queen")
        compose.onNodeWithText(shuffleAll).assertDoesNotExist()
        tab(R.string.section_albums)
        waitFor("Now 50")
        compose.onNodeWithText(shuffleAll).assertDoesNotExist()
        tab(R.string.section_genres)
        waitFor("Pop")
        compose.onNodeWithText(shuffleAll).assertDoesNotExist()
    }

    @Test
    fun shuffleAnArtistWithSeveralAlbums() {
        show()
        tab(R.string.section_artists)
        tap("Queen")
        waitFor("Now 50")
        shuffleAndExpect(listOf("Bohemian Rhapsody", "Love of My Life", "You're My Best Friend", "Under Pressure"))
    }

    /** The whole genre, whoever performs it: not one artist's songs, nor an artist's other genres. */
    @Test
    fun shuffleAGenreWithSeveralArtists() {
        show()
        tab(R.string.section_genres)
        tap("Pop")
        waitFor("Shakira")
        shuffleAndExpect(listOf("Under Pressure", "Hips Don't Lie", "Zafiro"))
    }

    @Test
    fun shuffleAnAlbumOpenedFromAlbums() {
        show()
        tab(R.string.section_albums)
        tap("Now 50")
        waitFor("Hips Don't Lie")
        shuffleAndExpect(listOf("Under Pressure", "Hips Don't Lie"))
    }

    @Test
    fun shuffleAnAlbumOpenedFromAnArtist() {
        show()
        tab(R.string.section_artists)
        tap("Queen")
        tap("Now 50")
        waitFor("Under Pressure")
        shuffleAndExpect(listOf("Under Pressure"))
    }

    @Test
    fun shuffleAnAlbumOpenedFromAGenreThroughAnArtist() {
        show()
        tab(R.string.section_genres)
        tap("Pop")
        tap("Queen")
        tap("A Night at the Opera")
        waitFor("Love of My Life")
        shuffleAndExpect(listOf("Bohemian Rhapsody", "Love of My Life", "You're My Best Friend"))
    }

    /** Repeat All wraps the shuffled album; Play Next goes right after the current song. */
    @Test
    fun shuffleKeepsRepeatAndPlayNext() {
        show()
        tab(R.string.section_albums)
        tap("A Night at the Opera")
        waitFor("Love of My Life")
        shuffleAndExpect(listOf("Bohemian Rhapsody", "Love of My Life", "You're My Best Friend"))
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        compose.waitUntil(5_000) { onMain { watcher.repeatMode == Player.REPEAT_MODE_ALL } }
        onMain { assertTrue("Repeat All: something always follows", watcher.previousMediaItemIndex != C.INDEX_UNSET) }
        val current = currentTitle()!!
        val other = listOf("Bohemian Rhapsody", "Love of My Life", "You're My Best Friend").first { it != current }
        compose.onNode(hasContentDescription(uiText(R.string.action_track_options, other))).performClick()
        compose.onNodeWithText(uiText(R.string.action_play_next)).performClick()
        compose.waitUntil(5_000) { queueTitles().size == 4 }
        assertEquals(current, currentTitle())
        assertEquals("Play Next: right after the current song", other, titleOf(onMain { watcher.getMediaItemAt(watcher.nextMediaItemIndex).mediaId }))
    }

    /** As if the process died after «Todo aleatorio»: the session comes back paused, same entries and shuffle order. */
    @Test
    fun aShuffledCollectionIsRestoredAfterTheProcessDies() {
        show()
        tab(R.string.section_artists)
        tap("Queen")
        waitFor("Now 50")
        shuffleAndExpect(listOf("Bohemian Rhapsody", "Love of My Life", "You're My Best Friend", "Under Pressure"))
        val before = onMain { Triple((0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() }, playOrder(), watcher.currentMediaItem?.entryId()) }
        val store = (context.applicationContext as com.hachicorp.nezh.NezhApplication).playbackSession
        // The save of this queue is written (saves follow the player's change).
        compose.waitUntil(10_000) {
            store.awaitWrites()
            val latch = java.util.concurrent.CountDownLatch(1)
            var savedIds: List<String>? = null
            store.load { savedIds = it?.plan?.entries?.map { e -> e.entryId }; latch.countDown() }
            latch.await(5, TimeUnit.SECONDS)
            savedIds == before.first
        }
        onMain {
            watcher.release()
            connection.disconnect()
        }
        assertTrue("the service stops", com.hachicorp.nezh.playback.PlaybackServiceControl.stop(context))
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        connection = onMain { PlayerConnection(context).also { it.connect() } }
        compose.waitUntil(15_000) { onMain { watcher.mediaItemCount == 4 } }
        onMain {
            assertEquals("same entries", before.first, (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() })
            assertTrue("shuffle restored", watcher.shuffleModeEnabled)
            assertEquals("same current entry", before.third, watcher.currentMediaItem?.entryId())
            assertEquals("same shuffle order", before.second, playOrder())
            assertTrue("restored paused", !watcher.playWhenReady)
        }
    }

    @Test
    fun anAlbumFromTheListPlaysAllItsSongsFromTheOneTapped() {
        show()
        tab(R.string.section_albums)
        tap("Now 50")
        tapSongAndWaitForPlay("Hips Don't Lie", 2)
        assertEquals("the album in the order shown (by artist)", listOf("Under Pressure", "Hips Don't Lie"), queueTitles())
    }

    @Test
    fun anAlbumOpenedFromAnArtistPlaysOnlyThatArtistsSongs() {
        show()
        tab(R.string.section_artists)
        tap("Queen")
        tap("Now 50")
        tapSongAndWaitForPlay("Under Pressure", 1)
        assertEquals(listOf("Under Pressure"), queueTitles())
    }

    @Test
    fun fromAGenreThroughTheArtistToTheAlbum() {
        show()
        tab(R.string.section_genres)
        tap("Pop")
        tap("Queen")
        tap("A Night at the Opera")
        tapSongAndWaitForPlay("Love of My Life", 3)
        assertEquals(listOf("Bohemian Rhapsody", "Love of My Life", "You're My Best Friend"), queueTitles())
        onMain { assertEquals("then the next song of the album", 2, watcher.nextMediaItemIndex) }
    }

    @Test
    fun withShuffleTheSongTappedComesFirstAndOnlyTheAlbumFollows() {
        onMain { connection.toggleShuffle() }
        compose.waitUntil(5_000) { onMain { watcher.shuffleModeEnabled } }
        show()
        tab(R.string.section_albums)
        tap("A Night at the Opera")
        tapSongAndWaitForPlay("Love of My Life", 3)
        onMain {
            assertTrue("shuffle stays on", watcher.shuffleModeEnabled)
            assertEquals("first in the play order", C.INDEX_UNSET, watcher.previousMediaItemIndex)
        }
        assertEquals(listOf("Bohemian Rhapsody", "Love of My Life", "You're My Best Friend"), queueTitles().sorted())
    }

    @Test
    fun repeatAllWrapsToTheAlbumsFirstSongAndRepeatOffDoesNot() {
        show()
        tab(R.string.section_albums)
        tap("A Night at the Opera")
        tapSongAndWaitForPlay("You're My Best Friend", 3)
        onMain { assertEquals("repeat off: nothing after the album", C.INDEX_UNSET, watcher.nextMediaItemIndex) }
        onMain { watcher.repeatMode = Player.REPEAT_MODE_ALL }
        compose.waitUntil(5_000) { onMain { watcher.nextMediaItemIndex == 0 } }
        assertEquals("Bohemian Rhapsody", titleOf(onMain { watcher.getMediaItemAt(watcher.nextMediaItemIndex).mediaId }))
    }

    @Test
    fun navigatingWithoutTappingASongLeavesTheQueueAlone() {
        show()
        tab(R.string.section_albums)
        tap("Mar")
        tapSongAndWaitForPlay("Zafiro", 1)
        val before = onMain { (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() } to watcher.currentPosition }
        // Through every section and page, and back.
        tab(R.string.section_artists)
        tap("Queen")
        tap("Now 50")
        waitFor("Under Pressure")
        tab(R.string.section_genres)
        tap("Rock")
        tap("Queen")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        tab(R.string.section_albums)
        compose.waitForIdle()
        onMain {
            assertEquals("same entries", before.first, (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() })
            assertTrue("still playing", watcher.isPlaying)
            assertTrue("never restarted", watcher.currentPosition >= before.second)
        }
        assertEquals("Zafiro", currentTitle())
    }

    @Test
    fun playNextAndAddToQueueFromAnAlbumPage() {
        show()
        tab(R.string.section_albums)
        tap("Mar")
        tapSongAndWaitForPlay("Zafiro", 1)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        tap("A Night at the Opera")
        waitFor("Love of My Life")
        compose.onNode(hasContentDescription(uiText(R.string.action_track_options, "Love of My Life"))).performClick()
        compose.onNodeWithText(uiText(R.string.action_play_next)).performClick()
        compose.waitUntil(5_000) { queueTitles().size == 2 }
        compose.onNode(hasContentDescription(uiText(R.string.action_track_options, "Bohemian Rhapsody"))).performClick()
        compose.onNodeWithText(uiText(R.string.action_add_to_queue)).performClick()
        compose.waitUntil(5_000) { queueTitles().size == 3 }
        assertEquals(listOf("Zafiro", "Love of My Life", "Bohemian Rhapsody"), queueTitles())
        assertEquals("Zafiro", currentTitle())
    }
}
