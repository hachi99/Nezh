package com.hachicorp.nezh.ui

import android.content.ComponentName
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.MainActivity
import com.hachicorp.nezh.NezhApplication
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.TestTreeProvider
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.TrackIdentity
import com.hachicorp.nezh.playback.PlaybackService
import com.hachicorp.nezh.playback.displayTitle
import com.hachicorp.nezh.playback.entryId
import com.hachicorp.nezh.playback.requestInsert
import com.hachicorp.nezh.playback.requestShuffle
import com.hachicorp.nezh.library.resolveTitle
import com.hachicorp.nezh.playback.toMediaItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * The new navigation with the real app and player: going through every section and every page of
 * Más leaves the queue, the play order (shuffle), repeat, the play-next block and playback itself
 * exactly as they were, and the mini player follows the real current track throughout.
 */
@RunWith(AndroidJUnit4::class)
class MainNavigationPlayerTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tree = DocumentsContract.buildTreeDocumentUri(TestTreeProvider.AUTHORITY, "nav")
    private val tracks = (1..6).map { track("Pista $it") }

    private lateinit var watcher: MediaController
    private val sectionStore get() = (context.applicationContext as NezhApplication).sections
    private var savedSections: SectionSettings? = null
    private val errors = Collections.synchronizedList(ArrayList<PlaybackException>())
    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            errors += error
        }
    }

    private fun track(name: String): Track {
        val docId = "nav/$name.mp3"
        return Track(
            id = TrackIdentity.of(TestTreeProvider.AUTHORITY, docId),
            documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
            title = name,
            relativePath = docId,
            folder = FolderKey(TestTreeProvider.AUTHORITY, "nav"),
        )
    }

    private fun text(id: Int) = context.getString(id)

    @Before
    fun setUp() {
        // 20 s files.
        val size = instrumentation.context.assets.open("formats/mp3_cbr_untagged.mp3").use { it.readBytes().size }
        val spec = tracks.joinToString("\n") { "${it.relativePath}|$size|1|formats/mp3_cbr_untagged.mp3" }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, spec, null)
        // As NowPlayingGesturesPlayerTest: the app prunes the queue to its library once; the test queue comes after.
        val library = (context.applicationContext as NezhApplication).library
        compose.waitUntil(15_000) { library.state.value.loaded }
        // Every section in the bar, whatever the device had; the device's own settings come back after.
        compose.waitUntil(5_000) { sectionStore.settings.value != null }
        savedSections = sectionStore.settings.value
        onMain { sectionStore.setLayout(SectionLayout.Default) }
        compose.waitForIdle()
        SystemClock.sleep(1_000)
        watcher = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.get(10, TimeUnit.SECONDS)
        onMain { watcher.addListener(listener) }
    }

    @After
    fun tearDown() {
        onMain { watcher.requestShuffle(false) }.get(10, TimeUnit.SECONDS)
        onMain {
            watcher.removeListener(listener)
            watcher.repeatMode = Player.REPEAT_MODE_OFF
            watcher.stop()
            watcher.clearMediaItems()
            watcher.release()
        }
        context.contentResolver.call(Uri.parse("content://${TestTreeProvider.AUTHORITY}"), TestTreeProvider.METHOD_SET, "", null)
        savedSections?.let { saved ->
            onMain {
                sectionStore.setLayout(saved.layout)
                saved.lastVisited?.let(sectionStore::setLastVisited)
            }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun entryIds(): List<String?> = (0 until watcher.mediaItemCount).map { watcher.getMediaItemAt(it).entryId() }

    /** The entries in the order they will play from the current one (shuffle included), without repeating. */
    private fun playOrder(): List<String?> {
        val timeline = watcher.currentTimeline
        val order = mutableListOf<String?>()
        var index = watcher.currentMediaItemIndex
        while (index != C.INDEX_UNSET) {
            order += watcher.getMediaItemAt(index).entryId()
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, watcher.shuffleModeEnabled)
        }
        return order
    }

    private data class PlayerState(
        val entries: List<String?>,
        val order: List<String?>,
        val current: String?,
        val shuffle: Boolean,
        val repeat: Int,
        val playWhenReady: Boolean,
    )

    private fun playerState() = onMain {
        PlayerState(entryIds(), playOrder(), watcher.currentMediaItem?.entryId(), watcher.shuffleModeEnabled, watcher.repeatMode, watcher.playWhenReady)
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun barItem(label: Int) = compose.onNode(hasText(text(label)) and isTab)
    private fun moreRow(label: Int) = compose.onNode(hasText(text(label)) and !isTab)

    /** The mini player shows the player's real current track and its pause button. */
    private fun assertMiniPlayerShowsCurrent() {
        // As the app names it: the tag title, else the file's name.
        val title = onMain { resolveTitle(watcher.mediaMetadata.title?.toString(), watcher.currentMediaItem?.displayTitle()) }!!
        val miniPlayerText = SemanticsMatcher("opens Now Playing") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == text(R.string.action_open_now_playing)
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(title) and miniPlayerText).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(text(R.string.action_pause)).assertIsDisplayed()
    }

    @Test
    fun goingThroughEverySectionChangesNothingInPlayback() {
        onMain {
            watcher.setMediaItems(tracks.map { it.toMediaItem() }, 0, 0)
            watcher.repeatMode = Player.REPEAT_MODE_ALL
            watcher.prepare()
            watcher.play()
        }
        compose.waitUntil(15_000) { onMain { watcher.isPlaying && entryIds().all { it != null } } }
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestShuffle(true) }.get(10, TimeUnit.SECONDS).resultCode)
        // A play-next block of one: the next play-next must go right after it.
        val first = track("Pista 1").toMediaItem()
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestInsert(first, playNext = true) }.get(10, TimeUnit.SECONDS).resultCode)
        compose.waitUntil(10_000) { onMain { watcher.mediaItemCount == 7 && entryIds().all { it != null } } }
        compose.waitForIdle()
        val before = playerState()
        assertTrue(before.shuffle)

        val sections = listOf(R.string.section_music, R.string.section_artists, R.string.section_albums, R.string.section_playlists, R.string.section_search, R.string.section_more)
        repeat(2) {
            sections.forEach { label ->
                barItem(label).performClick()
                compose.waitForIdle()
                assertMiniPlayerShowsCurrent()
            }
            listOf(R.string.more_edit_sections, R.string.more_music_folders, R.string.licenses_title).forEach { page ->
                moreRow(page).performClick()
                compose.waitForIdle()
                assertMiniPlayerShowsCurrent()
                compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
                compose.waitForIdle()
            }
        }
        assertEquals("queue, play order, shuffle, repeat and play/pause untouched", before, playerState())
        assertTrue(onMain { watcher.isPlaying })

        // The play-next block is intact: a second play-next lands right after the first.
        val second = track("Pista 2").toMediaItem()
        assertEquals(SessionResult.RESULT_SUCCESS, onMain { watcher.requestInsert(second, playNext = true) }.get(10, TimeUnit.SECONDS).resultCode)
        compose.waitUntil(10_000) { onMain { watcher.mediaItemCount == 8 && entryIds().all { it != null } } }
        val after = playerState().order
        assertEquals(before.order[1], after[1])
        assertEquals(second.mediaId, onMain { watcher.getMediaItemAt(entryIds().indexOf(after[2])).mediaId })

        // A track change while in another section: the mini player follows it.
        barItem(R.string.section_search).performClick()
        onMain { watcher.seekToNextMediaItem() }
        compose.waitUntil(10_000) { onMain { watcher.currentMediaItem?.entryId() } == after[1] }
        assertMiniPlayerShowsCurrent()
        assertTrue(errors.isEmpty())
    }
}
