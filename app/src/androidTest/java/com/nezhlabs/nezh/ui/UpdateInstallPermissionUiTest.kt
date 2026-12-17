package com.nezhlabs.nezh.ui

import android.app.UiAutomation
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.update.AvailableUpdate
import com.nezhlabs.nezh.update.DownloadState
import com.nezhlabs.nezh.update.GithubAsset
import com.nezhlabs.nezh.update.InstallState
import com.nezhlabs.nezh.update.UpdateProblem
import com.nezhlabs.nezh.update.UpdateState
import com.nezhlabs.nezh.update.Version
import com.nezhlabs.nezh.ui.theme.NezhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * «Instalar» when Android does not let Nezh install apps yet: the explanation and «Abrir ajustes»
 * come into view by themselves, below long release notes, in the dialog and in Más › «Buscar
 * actualizaciones», in portrait and landscape. The permission itself is MainActivity's (as there:
 * missing → INSTALL_NOT_ALLOWED; allowed on return from Android's settings → installation).
 */
@RunWith(AndroidJUnit4::class)
class UpdateInstallPermissionUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Notes long enough that the end of the dialog is out of view. */
    private val notes = (1..30).joinToString("\n") { "* change number $it of this release, described at some length" }
    private val update = AvailableUpdate(
        version = Version(1, 1, 0),
        tag = "v1.1.0",
        publishedAt = "2026-12-10T12:00:00Z",
        notes = "## What's Changed\n$notes",
        apk = GithubAsset("nezh-1.1.0.apk", "https://github.com/x/nezh-1.1.0.apk", 4_000_000),
        checksum = GithubAsset("nezh-1.1.0.apk.sha256", "https://github.com/x/nezh-1.1.0.apk.sha256", 81),
    )
    private var state by mutableStateOf(UpdateState(installed = Version(1, 0, 0), loaded = true, available = update, download = DownloadState.Verified))
    private var allowed = false
    private val calls = mutableListOf<String>()

    /** What MainActivity.installUpdate does: installs if allowed, else reports the missing permission. */
    private fun install() {
        if (allowed) {
            calls += "install"
            state = state.copy(install = InstallState.Preparing, installProblem = null)
        } else {
            state = state.copy(installProblem = UpdateProblem.INSTALL_NOT_ALLOWED)
        }
    }

    private val actions = UpdateActions(onInstall = ::install, onOpenInstallSettings = { calls += "settings" })

    private fun showPrompt() {
        compose.setContent { NezhTheme { UpdatePrompt(state, actions) } }
        compose.waitForIdle()
    }

    private fun text(id: Int) = compose.onNodeWithText(uiText(id))

    private fun installTapped() {
        text(R.string.update_install).performClick()
        compose.waitForIdle()
    }

    @Test
    fun withThePermissionInstallingGoesOnAsBefore() {
        allowed = true
        showPrompt()
        installTapped()
        assertEquals(listOf("install"), calls)
        compose.onAllNodes(androidx.compose.ui.test.hasText(uiText(R.string.update_permission_message))).fetchSemanticsNodes().let { assertEquals(0, it.size) }
        text(R.string.update_install_preparing).assertExists()
    }

    @Test
    fun withoutThePermissionInstallShowsWhatIsNeededAndOpenSettings() {
        showPrompt()
        // The notes really push the end of the dialog out of view.
        compose.onNodeWithText("change number 30", substring = true).assertIsNotDisplayed()
        installTapped()
        text(R.string.update_permission_message).assertIsDisplayed()
        text(R.string.update_open_settings).assertIsDisplayed()
        assertEquals("nothing installed", emptyList<String>(), calls)
    }

    @Test
    fun installingAgainShowsItAgainAfterScrollingAway() {
        showPrompt()
        installTapped()
        text(R.string.update_open_settings).assertIsDisplayed()
        compose.onNodeWithText("What's Changed").performScrollTo()
        compose.waitForIdle()
        text(R.string.update_open_settings).assertIsNotDisplayed()
        installTapped()
        text(R.string.update_open_settings).assertIsDisplayed()
    }

    @Test
    fun backFromSettingsWithoutThePermissionTheDialogStillExplainsIt() {
        showPrompt()
        installTapped()
        text(R.string.update_open_settings).performClick()
        assertEquals(listOf("settings"), calls)
        // Back without allowing it: nothing happens by itself; the explanation and both actions remain.
        compose.waitForIdle()
        text(R.string.update_permission_message).assertIsDisplayed()
        text(R.string.update_open_settings).assertIsDisplayed()
        text(R.string.update_install).assertIsEnabled()
        assertEquals(listOf("settings"), calls)
    }

    @Test
    fun backFromSettingsWithThePermissionTheInstallationContinues() {
        showPrompt()
        installTapped()
        text(R.string.update_open_settings).performClick()
        // Allowed in Android's settings; MainActivity installs once on the way back.
        allowed = true
        compose.runOnIdle { install() }
        compose.waitForIdle()
        assertEquals(listOf("settings", "install"), calls)
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText(uiText(R.string.update_permission_message))).fetchSemanticsNodes().size)
        text(R.string.update_install_preparing).assertExists()
    }

    @Test
    fun onThePageTooInstallShowsOpenSettings() {
        compose.setContent { NezhTheme { UpdatesScreen(state, actions) } }
        compose.waitForIdle()
        compose.onNodeWithText("change number 30", substring = true).assertIsNotDisplayed()
        compose.onNodeWithText(uiText(R.string.update_install)).performScrollTo().performClick()
        compose.waitForIdle()
        text(R.string.update_open_settings).assertIsDisplayed()
    }

    @Test
    fun inLandscapeTooInstallShowsOpenSettings() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        try {
            compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
            showPrompt()
            installTapped()
            text(R.string.update_open_settings).assertIsDisplayed()
        } finally {
            automation.setRotation(UiAutomation.ROTATION_FREEZE_0)
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }
}
