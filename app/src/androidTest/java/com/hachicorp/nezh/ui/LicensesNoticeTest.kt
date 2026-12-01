package com.hachicorp.nezh.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.height
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hachicorp.nezh.R
import com.hachicorp.nezh.library.LibraryState
import com.hachicorp.nezh.playback.ConnectionStatus
import com.hachicorp.nezh.playback.PlaybackUiState
import com.hachicorp.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The license notice ("Aviso de licencias"): last row of Más, with or without hidden sections, and its screen. */
@RunWith(AndroidJUnit4::class)
class LicensesNoticeTest {

    @get:Rule
    val compose = createComposeRule()

    private val entry = uiText(R.string.licenses_title)

    private fun assertEntryBelow(text: String) {
        val above = compose.onNodeWithText(text).getUnclippedBoundsInRoot()
        val notice = compose.onNodeWithText(entry).getUnclippedBoundsInRoot()
        assertTrue("$entry must be below $text", notice.top >= above.bottom)
    }

    @Test
    fun entryIsLastInMoreWithOrWithoutHiddenSections() {
        var layout by mutableStateOf(SectionLayout.Default)
        compose.setContent { NezhTheme { MoreScreen(layout = layout, onOpen = {}) } }
        compose.onNodeWithText(entry).assertIsDisplayed()
            .assert(hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertTrue(compose.onNodeWithText(entry).getUnclippedBoundsInRoot().height.value >= 48f)
        assertEntryBelow(uiText(R.string.more_music_folders))

        layout = layout.withVisible(Section.ALBUMS, false).withVisible(Section.SEARCH, false)
        compose.waitForIdle()
        assertEntryBelow(uiText(R.string.section_albums))
        assertEntryBelow(uiText(R.string.section_search))
        assertEntryBelow(uiText(R.string.more_music_folders))
    }

    @Test
    fun opensTheNoticeAndAFullLicenseTextAndGoesBack() {
        compose.setContent {
            NezhTheme {
                PlayerScreen(
                    playback = PlaybackUiState(connection = ConnectionStatus.CONNECTED),
                    library = LibraryState(loaded = true),
                    actions = PlayerActions(),
                )
            }
        }
        compose.onNode(hasText(uiText(R.string.section_more)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        compose.onNodeWithText(entry).performClick()

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("AndroidX Media3"))
        compose.onNodeWithText("AndroidX Media3").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("https://github.com/androidx/media"))
        compose.onNodeWithText("https://github.com/androidx/media").assertIsDisplayed()

        // Media3's license text, complete.
        val media3Text = uiText(R.string.licenses_show_text_of, "AndroidX Media3")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(media3Text))
        compose.onNodeWithContentDescription(media3Text).assertIsDisplayed().performClick()
        compose.onNodeWithText("Apache License, Version 2.0").assertIsDisplayed()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("END OF TERMS AND CONDITIONS", substring = true)).assertExists()

        // Back: text -> list -> Más.
        Espresso.pressBack()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("AndroidX Media3"))
        compose.onNodeWithText("AndroidX Media3").assertIsDisplayed()
        compose.onNodeWithContentDescription(uiText(R.string.action_back)).performClick()
        compose.onNodeWithText(entry).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.more_edit_sections)).assertIsDisplayed()
    }

    /** The Java ALAC decoder's BSD license and Hammerton's notice open as two separate, complete texts. */
    @Test
    fun bothAlacDecoderNoticesOpenSeparately() {
        compose.setContent { NezhTheme { LicensesScreen(onClose = {}) } }

        val hammerton = uiText(R.string.licenses_show_text_of, "ALAC (Apple Lossless Audio Codec) decoder")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(hammerton))
        compose.onNodeWithText(uiText(R.string.licenses_holder, "David Hammerton")).assertExists()
        compose.onNodeWithContentDescription(hammerton).performClick()
        compose.onNodeWithText("ALAC decoder license (David Hammerton)").assertIsDisplayed()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Permission is hereby granted", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Copyright (c) 2005 David Hammerton", substring = true)).assertExists()
        compose.onNode(hasText("permission notice shall be", substring = true)).assertExists()
        compose.onNode(hasText("OTHER DEALINGS IN THE SOFTWARE.", substring = true)).assertExists()
        compose.onNodeWithContentDescription(uiText(R.string.action_back)).performClick()

        val java = uiText(R.string.licenses_show_text_of, "Java Apple Lossless Decoder")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(java))
        compose.onNodeWithContentDescription(java).performClick()
        compose.onNodeWithText("Java Apple Lossless Decoder license").assertIsDisplayed()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Peter McQuillan", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Redistributions of source code must retain", substring = true)).assertExists()
        compose.onAllNodes(hasText("Permission is hereby granted", substring = true)).assertCountEquals(0)
    }

    @Test
    fun everyComponentOfTheInventoryIsListed() {
        compose.setContent { NezhTheme { LicensesScreen(onClose = {}) } }
        thirdPartyComponents.forEach { component ->
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(component.name))
            compose.onNodeWithText(component.name).assertIsDisplayed()
        }
    }
}
