package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Now Playing's controls share the seek bar's colors: the theme's accent for play/pause (its
 * background) and for shuffle / repeat when they are on; neutral theme colors otherwise. The state
 * is also announced (stateDescription), so it does not depend on color alone.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingControlsColorTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    private var playback by mutableStateOf(
        PlaybackUiState(connection = ConnectionStatus.CONNECTED, currentIndex = 0, currentMediaId = "m", currentTitle = "Título", showPlayButton = true),
    )

    private fun show() {
        compose.setContent {
            MaterialTheme(colorScheme = SCHEME) {
                NowPlayingScreen(
                    playback = playback,
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(),
                    support = NowPlayingSupport(currentDocument = { Uri.parse("content://t/doc") }, loadLyrics = { null }),
                    onClose = {},
                )
            }
        }
    }

    private fun pixels(description: Int, color: Color): Int {
        compose.waitForIdle()
        return SeekBarPixels.count(compose.onNodeWithContentDescription(text(description)).captureToImage(), color)
    }

    private fun stateOf(description: Int, state: Int) {
        compose.onNodeWithContentDescription(text(description))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(state)))
    }

    @Test
    fun playPauseHasAnAccentBackgroundAndAContrastingSymbol() {
        show()
        // The button is a filled circle of the accent with the symbol on top in onPrimary.
        assertTrue(pixels(R.string.action_play, SCHEME.primary) > 500)
        assertTrue(pixels(R.string.action_play, SCHEME.onPrimary) > 50)
        playback = playback.copy(showPlayButton = false)
        assertTrue(pixels(R.string.action_pause, SCHEME.primary) > 500)
        assertTrue(pixels(R.string.action_pause, SCHEME.onPrimary) > 50)
    }

    @Test
    fun shuffleIsAccentOnlyWhileOn() {
        playback = playback.copy(shuffleEnabled = false)
        show()
        stateOf(R.string.action_shuffle, R.string.shuffle_off)
        assertEquals(0, pixels(R.string.action_shuffle, SCHEME.primary))
        assertTrue("neutral icon drawn", pixels(R.string.action_shuffle, SCHEME.background) < totalPixels(R.string.action_shuffle))
        playback = playback.copy(shuffleEnabled = true)
        stateOf(R.string.action_shuffle, R.string.shuffle_on)
        assertTrue(pixels(R.string.action_shuffle, SCHEME.primary) > 20)
    }

    @Test
    fun repeatIsAccentForTheQueueAndForOneTrackAndNeutralWhenOff() {
        playback = playback.copy(repeatMode = Player.REPEAT_MODE_OFF)
        show()
        stateOf(R.string.action_repeat, R.string.repeat_off)
        assertEquals(0, pixels(R.string.action_repeat, SCHEME.primary))
        playback = playback.copy(repeatMode = Player.REPEAT_MODE_ALL)
        stateOf(R.string.action_repeat, R.string.repeat_all)
        assertTrue(pixels(R.string.action_repeat, SCHEME.primary) > 20)
        playback = playback.copy(repeatMode = Player.REPEAT_MODE_ONE)
        stateOf(R.string.action_repeat, R.string.repeat_one)
        assertTrue(pixels(R.string.action_repeat, SCHEME.primary) > 20)
    }

    @Test
    fun previousAndNextKeepTheNeutralContentColor() {
        playback = playback.copy(canSkipToNext = true)
        show()
        for (button in listOf(R.string.action_previous, R.string.action_next)) {
            assertEquals(0, pixels(button, SCHEME.primary))
            assertTrue(pixels(button, SCHEME.onBackground) > 20)
        }
    }

    private fun totalPixels(description: Int): Int {
        val node = compose.onNodeWithContentDescription(text(description)).fetchSemanticsNode()
        return node.size.width * node.size.height
    }

    private companion object {
        val SCHEME = lightColorScheme(
            primary = Color(0xFF7B2FBE), onPrimary = Color.White,
            background = Color.White, onBackground = Color(0xFF202020),
            surface = Color.White, onSurface = Color(0xFF202020), onSurfaceVariant = Color(0xFF505050),
        )
    }
}
