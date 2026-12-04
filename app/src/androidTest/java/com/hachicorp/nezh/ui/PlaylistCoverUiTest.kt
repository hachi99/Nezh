package com.hachicorp.nezh.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.library.artwork.ArtworkStore
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.playlist.CoverImage
import com.hachicorp.nezh.library.playlist.PlaylistCoverProcessor
import com.hachicorp.nezh.library.playlist.PlaylistResult
import com.hachicorp.nezh.library.playlist.PlaylistStore
import com.hachicorp.nezh.library.playlist.testCoverFiles
import com.hachicorp.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * A playlist's own cover on screen: in its page's header and in the list, picked by tapping the
 * cover (the system picker is stood in for: it answers [answer]), changed, removed, kept when the
 * pick is cancelled or fails. Images are checked by their pixels where Compose can capture them
 * (API 26+); below that, by what Room holds.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistCoverUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val images = File(context.cacheDir, "cover-ui-test-${UUID.randomUUID()}").apply { mkdirs() }
    private lateinit var db: NezhDatabase
    private lateinit var files: ArtworkStore
    private lateinit var store: PlaylistStore
    private val processor = PlaylistCoverProcessor()

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        files = testCoverFiles()
        store = PlaylistStore(db, files)
    }

    @After
    fun close() {
        compose.activityRule.scenario.onActivity { it.setContent {} }
        compose.waitForIdle()
        db.close()
        images.deleteRecursively()
        files.directory.deleteRecursively()
    }

    // --- The picker, stood in for ---------------------------------------------------------------------

    /** What the picker answers: an image, or null (cancelled). */
    private var answer: Uri? = null
    private var launches = 0

    private val registryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                launches++
                dispatchResult(requestCode, answer)
            }
        }
    }

    /** A picked file: a solid [color] photo, 600 × 400. */
    private fun photo(name: String, color: Int): Uri {
        val bitmap = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val file = File(images, name)
        file.writeBytes(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
        bitmap.recycle()
        return Uri.fromFile(file)
    }

    private val red get() = photo("red.jpg", Color.RED)
    private val blue get() = photo("blue.jpg", Color.BLUE)

    // --- The screen, wired as MainActivity wires it ----------------------------------------------------

    private val notices = mutableListOf<String>()

    private fun actions(): PlaylistActions {
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        return PlaylistActions(
            observePlaylists = store::observePlaylists,
            observeEntries = store::observeEntries,
            onSetCover = { id, image ->
                scope.launch {
                    when (val made = withContext(Dispatchers.Default) { processor.process { context.contentResolver.openInputStream(image) } }) {
                        is CoverImage.Ready -> if (store.setCover(id, made.cover) == PlaylistResult.Failed) notices += "failed"
                        CoverImage.TooLarge -> notices += "too large"
                        CoverImage.Unusable -> notices += "unusable"
                    }
                }
            },
            onRemoveCover = { id -> scope.launch { store.setCover(id, null) } },
            coverUri = { file -> Uri.fromFile(store.coverFile(file)).toString() },
        )
    }

    private val track = Track(id = "t", documentUri = "content://p/t", title = "Alpha", relativePath = "Music/t.mp3", folder = FolderKey("p", "Music"))

    private fun show() {
        val actions = actions()
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                NezhTheme {
                    neutralColor = MaterialTheme.colorScheme.surfaceVariant.toArgb()
                    PlaylistsSection(LibraryState(loaded = true), currentMediaId = null, backEnabled = true, actions, {}, {}, {})
                }
            }
        }
    }

    private fun seed(name: String, withSong: Boolean = false): String = runBlocking {
        val id = (store.create(name) as PlaylistResult.Created).id
        if (withSong) store.addTracks(id, listOf(track))
        id
    }

    /** Gives playlist [id] the cover made from [image], as a pick would. */
    private fun coverWith(id: String, image: Uri) = runBlocking {
        val made = processor.process { context.contentResolver.openInputStream(image) } as CoverImage.Ready
        assertEquals(PlaylistResult.Done(1), store.setCover(id, made.cover))
    }

    private fun coverFile(id: String) = db.playlistDao().playlist(id)!!.coverFile

    private fun shown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = compose.waitUntil(5_000) { shown(text) }
    private fun tap(text: String) = compose.onNodeWithText(text).performClick()
    private fun back() = compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    private val headerCover get() = compose.onNode(hasContentDescription(uiText(R.string.playlist_cover)))

    private fun openPage(name: String) {
        waitFor(name)
        tap(name)
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(uiText(R.string.playlist_cover))).fetchSemanticsNodes().isNotEmpty() }
    }

    // --- What is shown, by its pixels ------------------------------------------------------------------

    private val canCapture = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    /** The theme's neutral square color, read where the screen is composed. */
    private var neutralColor = 0

    private fun near(a: Int, b: Int) =
        Math.abs(Color.red(a) - Color.red(b)) < 12 && Math.abs(Color.green(a) - Color.green(b)) < 12 && Math.abs(Color.blue(a) - Color.blue(b)) < 12

    /**
     * What the square at the left of [node] (as tall as it) shows: "red", "blue", "neutral" (the
     * neutral square with its icon), or "other" (e.g. an image still loading: a plain square).
     */
    private fun coverShown(node: SemanticsNodeInteraction): String {
        val image = node.captureToImage().asAndroidBitmap()
        val s = image.height
        val corner = image.getPixel(s / 8, s / 8)
        val middle = image.getPixel(s / 2, s / 2)
        val icon = (s / 4 until 3 * s / 4).any { y -> (s / 4 until 3 * s / 4).any { x -> !near(image.getPixel(x, y), neutralColor) } }
        return when {
            Color.red(corner) > 200 && Color.blue(corner) < 60 && Color.red(middle) > 200 -> "red"
            Color.blue(corner) > 200 && Color.red(corner) < 60 && Color.blue(middle) > 200 -> "blue"
            near(corner, neutralColor) && icon -> "neutral"
            else -> "other"
        }
    }

    /** The header's cover shows [expected] (once it has loaded). */
    private fun headerShows(expected: String) {
        if (!canCapture) return
        compose.waitUntil(5_000) { coverShown(headerCover) == expected }
    }

    /** The list row of [name] shows [expected] in its thumbnail (a square as tall as the row, at its left). */
    private fun rowShows(name: String, expected: String) {
        if (!canCapture) return
        compose.waitUntil(5_000) { coverShown(compose.onNode(hasText(name) and hasClickAction())) == expected }
    }

    // --- Tests ----------------------------------------------------------------------------------------

    @Test
    fun withoutACoverBothViewsShowTheNeutralIcon() {
        seed("Mix")
        show()
        rowShows("Mix", "neutral")
        openPage("Mix")
        headerShows("neutral")
    }

    @Test
    fun tappingTheNeutralIconPicksAnImageShownInThePageAndTheList() {
        val id = seed("Mix")
        answer = red
        show()
        openPage("Mix")
        headerCover.performClick()
        assertEquals("the picker opens at once", 1, launches)
        compose.waitUntil(5_000) { coverFile(id) != null }
        headerShows("red")
        back()
        rowShows("Mix", "red")
    }

    @Test
    fun withACoverTappingItOffersChangingIt() {
        val id = seed("Mix")
        coverWith(id, red)
        val before = coverFile(id)
        show()
        rowShows("Mix", "red")
        openPage("Mix")
        headerShows("red")
        answer = blue
        headerCover.performClick()
        assertEquals("a menu first, not the picker", 0, launches)
        tap(uiText(R.string.playlist_change_cover))
        compose.waitUntil(5_000) { coverFile(id) != before }
        headerShows("blue")
        // The store deletes it right after Room is updated: wait for that, not only for Room.
        compose.waitUntil(5_000) { before !in files.listFileNames() }
        back()
        rowShows("Mix", "blue")
    }

    @Test
    fun removingTheCoverBringsBackTheNeutralIconInBothViews() {
        val id = seed("Mix")
        coverWith(id, red)
        show()
        openPage("Mix")
        headerShows("red")
        headerCover.performClick()
        tap(uiText(R.string.playlist_remove_cover))
        compose.waitUntil(5_000) { coverFile(id) == null }
        assertEquals("the picker is not involved", 0, launches)
        headerShows("neutral")
        // The store deletes it right after Room is updated: wait for that, not only for Room.
        compose.waitUntil(5_000) { files.listFileNames().isEmpty() }
        back()
        rowShows("Mix", "neutral")
    }

    @Test
    fun cancellingThePickKeepsTheCover() {
        val id = seed("Mix")
        coverWith(id, red)
        val before = coverFile(id)
        answer = null
        show()
        openPage("Mix")
        headerCover.performClick()
        tap(uiText(R.string.playlist_change_cover))
        compose.waitForIdle()
        assertEquals(1, launches)
        assertEquals(before, coverFile(id))
        headerShows("red")
    }

    @Test
    fun anUnusableOrTooLargeImageKeepsTheCoverWithANotice() {
        val id = seed("Mix")
        coverWith(id, red)
        val before = coverFile(id)
        show()
        openPage("Mix")
        answer = Uri.fromFile(File(images, "not-an-image.jpg").apply { writeText("not an image") })
        headerCover.performClick()
        tap(uiText(R.string.playlist_change_cover))
        compose.waitUntil(5_000) { notices.isNotEmpty() }
        answer = Uri.fromFile(File(images, "huge.jpg").apply { writeBytes(ByteArray(5 * 1024 * 1024 + 1)) })
        headerCover.performClick()
        tap(uiText(R.string.playlist_change_cover))
        compose.waitUntil(5_000) { notices.size == 2 }
        assertEquals(listOf("unusable", "too large"), notices)
        assertEquals(before, coverFile(id))
        headerShows("red")
    }

    @Test
    fun whenTheNewCoverCannotBeSavedTheOldOneStays() {
        val id = seed("Mix")
        coverWith(id, red)
        val before = coverFile(id)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_cover BEFORE UPDATE OF coverFile ON playlists BEGIN SELECT RAISE(ABORT, 'refused by the test'); END"
        )
        answer = blue
        show()
        openPage("Mix")
        headerCover.performClick()
        tap(uiText(R.string.playlist_change_cover))
        compose.waitUntil(5_000) { notices.isNotEmpty() }
        assertEquals(listOf("failed"), notices)
        assertEquals(before, coverFile(id))
        assertEquals("only the old file", listOf(before), files.listFileNames())
        headerShows("red")
    }

    @Test
    fun theCoverSaysWhatATapDoesAndIsNotTappableWhileSelecting() {
        seed("Mix", withSong = true)
        show()
        openPage("Mix")
        val label = SemanticsMatcher("click label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == uiText(R.string.playlist_change_cover) }
        compose.onNode(hasContentDescription(uiText(R.string.playlist_cover)) and label).assertExists()
        waitFor(uiText(R.string.action_select))
        tap(uiText(R.string.action_select))
        headerCover.assertHasNoClickAction()
        headerCover.performClick()
        assertEquals("selecting: no picker", 0, launches)
        back()
        compose.waitForIdle()
        headerCover.assertHasClickAction()
    }

    /** Room names cover file [name] for playlist [id], whatever is on disk (as after the file was lost). */
    private fun pointAt(id: String, name: String) = assertEquals(1, db.playlistDao().setCover(id, name))

    @Test
    fun aCoverFileThatIsGoneShowsTheNeutralIconInBothViews() {
        val id = seed("Mix")
        val gone = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef.jpg"
        pointAt(id, gone)
        show()
        rowShows("Mix", "neutral")
        openPage("Mix")
        headerShows("neutral")
        assertEquals("shown only: Room keeps it", gone, coverFile(id))
    }

    @Test
    fun aCoverFileThatCannotBeDecodedShowsTheNeutralIconInBothViews() {
        val id = seed("Mix")
        val broken = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210.jpg"
        files.fileFor(broken).writeText("not an image")
        pointAt(id, broken)
        show()
        rowShows("Mix", "neutral")
        openPage("Mix")
        headerShows("neutral")
        assertEquals("shown only: Room and the file are kept", broken, coverFile(id))
        assertTrue(files.fileFor(broken).isFile)
    }

    @Test
    fun theCoverSitsWhereTheNeutralIconWas() {
        val id = seed("Mix")
        show()
        openPage("Mix")
        val neutral = headerCover.fetchSemanticsNode().boundsInRoot
        coverWith(id, red)
        compose.waitUntil(5_000) { coverFile(id) != null }
        compose.waitForIdle()
        assertEquals("same place and size", neutral, headerCover.fetchSemanticsNode().boundsInRoot)
        assertNotNull(coverFile(id))
        runBlocking { store.setCover(id, null) }
        compose.waitForIdle()
        assertNull(coverFile(id))
        assertEquals(neutral, headerCover.fetchSemanticsNode().boundsInRoot)
    }
}
