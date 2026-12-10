package com.nezhlabs.nezh.ui

import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.update.AvailableUpdate
import com.nezhlabs.nezh.update.CheckResult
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
import java.util.Locale

/** The update dialog and Más › «Buscar actualizaciones», driven by [UpdateState]. */
@RunWith(AndroidJUnit4::class)
class UpdateScreensUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val update = AvailableUpdate(
        version = Version(1, 1, 0),
        tag = "v1.1.0",
        publishedAt = "2026-12-10T12:00:00Z",
        notes = "## What's Changed\n* feat: sleep timer\n* fix: **queue** order\n\nLast paragraph of the notes",
        apk = GithubAsset("nezh-1.1.0.apk", "https://github.com/x/nezh-1.1.0.apk", 4_000_000),
        checksum = GithubAsset("nezh-1.1.0.apk.sha256", "https://github.com/x/nezh-1.1.0.apk.sha256", 81),
    )
    private val calls = mutableListOf<String>()
    private val actions = UpdateActions(
        onCheck = { calls += "check" },
        onDownload = { calls += "download" },
        onCancelDownload = { calls += "cancel" },
        onInstall = { calls += "install" },
        onContinueInstall = { calls += "continue" },
        onLater = { calls += "later" },
        onOpenInstallSettings = { calls += "settings" },
    )
    private val context get() = compose.activity
    private var state by mutableStateOf(UpdateState(installed = Version(1, 0, 0), loaded = true, available = update))

    private fun showPrompt() = compose.setContent { NezhTheme { UpdatePrompt(state, actions) } }

    @Test
    fun theDialogShowsTheVersionsDateSizeAndCompleteNotes() {
        showPrompt()
        compose.onNodeWithText(uiText(R.string.update_available_title)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_new_version, "1.1.0")).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_installed_version, "1.0.0")).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_published, releaseDate(update.publishedAt, Locale.getDefault()))).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_size, Formatter.formatShortFileSize(context, 4_000_000))).assertIsDisplayed()
        for (text in listOf("What's Changed", "feat: sleep timer", "fix: queue order", "Last paragraph of the notes")) {
            compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText(uiText(R.string.update_download)).performClick()
        compose.onNodeWithText(uiText(R.string.update_later)).performClick()
        assertEquals(listOf("download", "later"), calls)
    }

    @Test
    fun laterHidesTheDialog() {
        showPrompt()
        compose.onNodeWithText(uiText(R.string.update_available_title)).assertIsDisplayed()
        state = state.copy(promptDismissed = true)
        compose.onNodeWithText(uiText(R.string.update_available_title)).assertDoesNotExist()
    }

    @Test
    fun downloadingShowsProgressAndCancelsThenFailureAllowsRetry() {
        state = state.copy(download = DownloadState.Downloading(1_000_000, 4_000_000))
        showPrompt()
        val progress = uiText(
            R.string.update_downloading,
            Formatter.formatShortFileSize(context, 1_000_000),
            Formatter.formatShortFileSize(context, 4_000_000),
        )
        compose.onNodeWithText(progress).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_cancel_download)).performClick()
        assertEquals(listOf("cancel"), calls)

        state = state.copy(download = DownloadState.Verifying)
        compose.onNodeWithText(uiText(R.string.update_verifying)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_cancel_download)).assertIsNotEnabled()

        state = state.copy(download = DownloadState.Failed(UpdateProblem.WRONG_CERTIFICATE))
        compose.onNodeWithText(uiText(R.string.update_error_certificate)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_download)).performClick()
        assertEquals(listOf("cancel", "download"), calls)
    }

    @Test
    fun aVerifiedUpdateOffersInstallationAndExplainsThePermission() {
        state = state.copy(download = DownloadState.Verified)
        showPrompt()
        compose.onNodeWithText(uiText(R.string.update_verified_title)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_verified_message, "1.1.0")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_install)).performClick()
        state = state.copy(installProblem = UpdateProblem.INSTALL_NOT_ALLOWED)
        compose.onNodeWithText(uiText(R.string.update_permission_message)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_open_settings)).performScrollTo().performClick()
        assertEquals(listOf("install", "settings"), calls)
    }

    @Test
    fun whileTheSessionIsWrittenNothingCanBeTapped() {
        state = state.copy(download = DownloadState.Verified, install = InstallState.Preparing)
        showPrompt()
        compose.onNodeWithText(uiText(R.string.update_install_preparing)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_install)).assertIsNotEnabled()
    }

    @Test
    fun aWaitingConfirmationCanBeOpenedAgainOrTheInstallationRepeated() {
        // Android's screen is known (it could not be opened, or the user left it): continue.
        state = state.copy(download = DownloadState.Verified, install = InstallState.AwaitingConfirmation(5, canShow = true))
        showPrompt()
        compose.onNodeWithText(uiText(R.string.update_waiting_confirmation)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_continue_install)).performClick()
        // Lost with the process: installing again is the way, and «Más tarde» stays.
        state = state.copy(install = InstallState.AwaitingConfirmation(5, canShow = false))
        compose.onNodeWithText(uiText(R.string.update_confirmation_lost)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_install)).performClick()
        compose.onNodeWithText(uiText(R.string.update_later)).assertIsDisplayed()
        assertEquals(listOf("continue", "install"), calls)
    }

    @Test
    fun installationFailuresAreExplainedAndInstallingAgainIsOffered() {
        state = state.copy(download = DownloadState.Verified, installProblem = UpdateProblem.INSTALL_CONFLICT)
        showPrompt()
        compose.onNodeWithText(uiText(R.string.update_error_install_conflict)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_install)).performClick()
        assertEquals(listOf("install"), calls)
    }

    @Test
    fun thePageChecksOnceWhenOpenedNotAfterARecreation() {
        state = UpdateState(installed = Version(1, 0, 0), loaded = true, checking = true)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { NezhTheme { UpdatesScreen(state, actions) } }
        compose.onNodeWithText(uiText(R.string.update_checking)).assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(listOf("check"), calls)

        state = state.copy(checking = false, lastCheck = CheckResult.UpToDate)
        compose.onNodeWithText(uiText(R.string.update_up_to_date)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_installed_version, "1.0.0")).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_check_again)).performClick()
        assertEquals(listOf("check", "check"), calls)

        state = state.copy(lastCheck = CheckResult.Failed(UpdateProblem.OFFLINE))
        compose.onNodeWithText(uiText(R.string.update_error_offline)).assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.action_retry)).performClick()
        assertEquals(listOf("check", "check", "check"), calls)

        state = state.copy(lastCheck = CheckResult.UpdateFound, available = update)
        compose.onNodeWithText(uiText(R.string.update_new_version, "1.1.0")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Last paragraph of the notes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(uiText(R.string.update_download)).performScrollTo().performClick()
        assertEquals(listOf("check", "check", "check", "download"), calls)
    }
}
