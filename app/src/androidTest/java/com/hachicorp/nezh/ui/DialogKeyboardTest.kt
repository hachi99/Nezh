package com.hachicorp.nezh.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.res.Configuration
import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.flow.first
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.db.NezhDatabase
import com.hachicorp.nezh.library.playlist.PlaylistResult
import com.hachicorp.nezh.library.playlist.PlaylistStore
import com.hachicorp.nezh.library.playlist.testCoverFiles
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The dialogs that take text, with the software keyboard really shown, in portrait and landscape:
 * the field being typed in and the dialog's confirm and cancel buttons stay above the keyboard.
 * Positions are compared on screen with the keyboard's own window.
 */
@RunWith(AndroidJUnit4::class)
class DialogKeyboardTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation: UiAutomation get() = instrumentation.uiAutomation
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore

    @Before
    fun open() {
        db = NezhDatabase.open(instrumentation.targetContext, name = null)
        store = PlaylistStore(db, testCoverFiles())
        runBlocking { store.create("Viaje") as PlaylistResult.Created }
        // The windows on screen (the keyboard's included) are read through accessibility.
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
    }

    @After
    fun close() {
        compose.activityRule.scenario.onActivity { it.setContent {} }
        compose.waitForIdle()
        db.close()
        automation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    private fun turn(landscape: Boolean) {
        automation.setRotation(if (landscape) UiAutomation.ROTATION_FREEZE_90 else UiAutomation.ROTATION_FREEZE_0)
        val wanted = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == wanted }
    }

    private fun show() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
        val actions = PlayerActions(
            playlists = PlaylistActions(
                observePlaylists = store::observePlaylists,
                observeEntries = store::observeEntries,
                onCreate = { name, _ -> scope.launch { store.create(name) } },
            ),
        )
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                NezhTheme {
                    PlayerScreen(playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED), library = LibraryState(loaded = true), actions = actions)
                }
            }
        }
        compose.waitForIdle()
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tap(text: String) = compose.onNodeWithText(text).performClick()
    private fun inDialog(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    /**
     * The keyboard's window on screen once it is shown and has settled with [node] (both stop
     * moving: the keyboard's slide and the dialog's move); null if this device shows no keyboard.
     */
    private fun keyboard(node: SemanticsNodeInteraction): Rect? {
        val deadline = System.currentTimeMillis() + 5_000
        var previous: Pair<Rect, Float>? = null
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            val window = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            val bounds = window?.let { Rect().also(it::getBoundsInScreen) }
            if (bounds != null && !bounds.isEmpty) {
                val now = bounds to node.bottomOnScreen()
                if (now == previous) return bounds
                previous = now
            }
            Thread.sleep(100)
        }
        return previous?.first
    }

    /** The node's bottom edge on screen, in pixels. */
    private fun SemanticsNodeInteraction.bottomOnScreen(): Float = fetchSemanticsNode().let { it.positionOnScreen.y + it.size.height }

    private fun assertAboveKeyboard(what: String, node: SemanticsNodeInteraction, keyboard: Rect) {
        val bottom = node.bottomOnScreen()
        assertTrue("$what ends at $bottom, the keyboard starts at ${keyboard.top}", bottom <= keyboard.top + 1)
    }

    private val dialogField get() = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))

    /** Starts typing in the dialog's field; the keyboard's window once settled (the test is skipped without one). */
    private fun startTyping(): Rect {
        dialogField.performClick()
        val keyboard = keyboard(dialogField)
        assumeTrue("this device shows a software keyboard", keyboard != null)
        assertAboveKeyboard("the field", dialogField, keyboard!!)
        return keyboard
    }

    /** Portrait: the field, [confirm] and Cancel all stay above the keyboard. */
    private fun checkEverythingAboveTheKeyboard(confirm: String) {
        val keyboard = startTyping()
        assertAboveKeyboard(confirm, inDialog(confirm), keyboard)
        assertAboveKeyboard("Cancel", inDialog(uiText(R.string.action_cancel)), keyboard)
    }

    private fun openNewPlaylistDialog(landscape: Boolean) {
        turn(landscape)
        show()
        compose.onNode(hasText(uiText(R.string.section_playlists)) and isTab).performClick()
        tap(uiText(R.string.playlists_new))
    }

    private fun openDescriptionDialog(landscape: Boolean) {
        turn(landscape)
        show()
        compose.onNode(hasText(uiText(R.string.section_playlists)) and isTab).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Viaje")).fetchSemanticsNodes().isNotEmpty() }
        tap("Viaje")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(uiText(R.string.playlist_add_description))).fetchSemanticsNodes().isNotEmpty() }
        tap(uiText(R.string.playlist_add_description))
    }

    private fun playlistNames() = runBlocking { store.observePlaylists().first().map { it.name } }

    @Test
    fun aNewPlaylistsNameInPortrait() {
        openNewPlaylistDialog(landscape = false)
        checkEverythingAboveTheKeyboard(uiText(R.string.playlist_create))
    }

    /**
     * Landscape: the keyboard leaves no room for the whole dialog. The field stays shown, and the
     * keyboard's own Done key creates the playlist (Back, as always, closes the keyboard first).
     */
    @Test
    fun aNewPlaylistsNameInLandscapeIsConfirmedFromTheKeyboard() {
        openNewPlaylistDialog(landscape = true)
        startTyping()
        dialogField.performTextInput("Ruta")
        dialogField.performImeAction()
        compose.waitUntil(5_000) { "Ruta" in playlistNames() }
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    /** An empty name: Done does not create anything (as the disabled Create button). */
    @Test
    fun doneWithAnEmptyNameCreatesNothing() {
        openNewPlaylistDialog(landscape = true)
        startTyping()
        dialogField.performImeAction()
        compose.waitForIdle()
        compose.onNode(isDialog()).assertExists()
        assertEquals(listOf("Viaje"), playlistNames())
    }

    @Test
    fun aDescriptionInPortrait() {
        openDescriptionDialog(landscape = false)
        checkEverythingAboveTheKeyboard(uiText(R.string.action_save))
    }

    /**
     * Landscape: the field (several lines: Enter is a new line) stays shown above the keyboard;
     * closing the keyboard with Back shows Save and Cancel again, with what was typed.
     */
    @Test
    fun aDescriptionInLandscapeShowsItsButtonsOnceTheKeyboardCloses() {
        openDescriptionDialog(landscape = true)
        startTyping()
        dialogField.performTextInput("Para el camino")
        compose.activityRule.scenario.onActivity { }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK) // closes the keyboard
        compose.waitUntil(5_000) { automation.windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }
        compose.waitForIdle()
        val screenBottom = instrumentation.targetContext.resources.displayMetrics.heightPixels
        for (button in listOf(uiText(R.string.action_save), uiText(R.string.action_cancel))) {
            val bottom = inDialog(button).bottomOnScreen()
            assertTrue("$button ends at $bottom, the screen at $screenBottom", bottom <= screenBottom)
        }
        dialogField.assert(hasText("Para el camino"))
    }
}
