package com.hachicorp.nezh.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.FolderKey
import com.hachicorp.nezh.library.FolderStatus
import com.hachicorp.nezh.library.LibraryFolder
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.library.Track
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.playback.QueueItem
import com.hachicorp.nezh.playback.QueueSnapshot
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bug: with the search field focused, Now Playing was opened over Buscar (which stays composed
 * under it); locking and unlocking the phone gave the window its focus back, and the still-focused
 * field brought its keyboard up over Now Playing. Opening Now Playing must leave nothing focused
 * under it; the query and the results stay.
 *
 * The lock is real: the screen is turned off and on with key events, and the keyguard dismissed
 * (an emulator without a PIN). The keyboard's visibility is read from the input method service.
 */
@RunWith(AndroidJUnit4::class)
class SearchKeyboardNowPlayingTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder = FolderKey("p", "Music")
    private val track = Track(
        id = "id-z", documentUri = "content://p/z", title = "Zafiro", relativePath = "Music/Zafiro.mp3", folder = folder,
        fileTitle = "Zafiro", artist = "Banda X",
    )
    private val library = LibraryState(
        loaded = true,
        folders = listOf(LibraryFolder(folder, android.net.Uri.EMPTY, "Music", FolderStatus.READY, 1)),
        tracks = listOf(track),
    )
    private val playing = PlaybackUiState(
        connection = ConnectionStatus.CONNECTED,
        queue = QueueSnapshot.of(listOf(QueueItem("id-z", "Zafiro"))),
        currentIndex = 0,
        currentMediaId = "id-z",
        currentTitle = "Zafiro",
        currentArtist = "Banda X",
        showPlayButton = false,
    )

    @After
    fun wakeUp() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).let { fd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
        }

    private fun keyboardShown() = shell("dumpsys input_method").contains("mInputShown=true")

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for $what" }
            Thread.sleep(100)
        }
    }

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private val unfocused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, false)

    @Test
    fun theSearchKeyboardDoesNotComeBackOverNowPlayingAfterUnlocking() {
        compose.setContent {
            NezhTheme { PlayerScreen(playback = playing, library = library, actions = PlayerActions()) }
        }
        compose.onNode(hasText(uiText(R.string.section_search)) and isTab).performClick()
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("zaf")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Zafiro")).fetchSemanticsNodes().size >= 2 }
        // Without a visible keyboard (e.g. a hardware keyboard setting), this scenario cannot be observed.
        assumeTrue("the software keyboard is shown for the focused field", runCatching { waitFor("keyboard") { keyboardShown() } }.isSuccess)

        compose.onNodeWithText(uiText(R.string.action_now_playing)).performClick()
        compose.waitForIdle()
        waitFor("the keyboard to hide when Now Playing opens") { !keyboardShown() }

        // Lock and unlock: the window loses its focus and gets it back.
        shell("input keyevent KEYCODE_SLEEP")
        waitFor("the screen to turn off") { shell("dumpsys power").contains("mWakefulness=Asleep") }
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        waitFor("the activity window to have its focus back") { compose.activity.hasWindowFocus() }
        compose.waitForIdle()
        // Long enough for an input session that would start on window focus to show its keyboard.
        Thread.sleep(1_000)
        assertFalse("no keyboard over Now Playing after unlocking", keyboardShown())

        // Back to Buscar: the query and the results are still there, the field without focus.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasSetTextAction()).assert(hasText("zaf")).assert(unfocused)
        assertTrue("the result and the mini player", compose.onAllNodes(hasText("Zafiro")).fetchSemanticsNodes().size >= 2)
        assertFalse(keyboardShown())
    }
}
