package com.nezhlabs.nezh.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.update.AvailableUpdate
import com.nezhlabs.nezh.update.CheckResult
import com.nezhlabs.nezh.update.DownloadState
import com.nezhlabs.nezh.update.InstallState
import com.nezhlabs.nezh.update.NoteBlock
import com.nezhlabs.nezh.update.UpdateProblem
import com.nezhlabs.nezh.update.UpdateState
import com.nezhlabs.nezh.update.releaseNoteBlocks
import java.text.DateFormat
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import com.nezhlabs.nezh.ui.theme.accentTextButtonColors

/** What the update screens can ask for. */
data class UpdateActions(
    val onCheck: () -> Unit = {},
    val onDownload: () -> Unit = {},
    val onCancelDownload: () -> Unit = {},
    val onInstall: () -> Unit = {},
    /** Opens Android's confirmation again for the session waiting for it. */
    val onContinueInstall: () -> Unit = {},
    /** «Later» in the dialog. */
    val onLater: () -> Unit = {},
    /** Android's setting that lets Nezh install apps. */
    val onOpenInstallSettings: () -> Unit = {},
)

/**
 * Más › «Buscar actualizaciones»: checks once when opened (not again after a rotation), then shows
 * the installed version, the check's result and, when there is one, the update with its notes,
 * its download and its installation.
 */
@Composable
internal fun UpdatesScreen(state: UpdateState, actions: UpdateActions, modifier: Modifier = Modifier) {
    var checkedOnOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!checkedOnOpen) {
            checkedOnOpen = true
            actions.onCheck()
        }
    }
    val (installActions, installTaps) = rememberInstallTaps(actions)
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.update_installed_version, state.installed?.toString() ?: "—"))
        CheckStatus(state, actions)
        state.available?.let { update ->
            HorizontalDivider()
            UpdateDetails(update, state)
            DownloadStatus(state, actions, installTaps)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { PrimaryAction(state, installActions, filled = true) }
        }
    }
}

@Composable
private fun CheckStatus(state: UpdateState, actions: UpdateActions) {
    val semantics = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (state.checking) {
        Row(semantics, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(24.dp))
            Text(stringResource(R.string.update_checking))
        }
        return
    }
    when (val result = state.lastCheck) {
        is CheckResult.Failed -> Column(semantics, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(result.problem.message()), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = actions.onCheck) { Text(stringResource(R.string.action_retry)) }
        }
        CheckResult.UpToDate -> Column(semantics, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.update_up_to_date), style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = actions.onCheck) { Text(stringResource(R.string.update_check_again)) }
        }
        CheckResult.UpdateFound, null -> if (state.available == null) {
            OutlinedButton(onClick = actions.onCheck) { Text(stringResource(R.string.update_check_again)) }
        }
    }
}

/**
 * The update dialog, while [UpdateState.showPrompt]: the update and its notes, then «Descargar
 * actualización» (or the download's progress, or «Instalar actualización» once verified) and
 * «Más tarde». Closing it in any way counts as «Más tarde»; a running download continues.
 */
@Composable
internal fun UpdatePrompt(state: UpdateState, actions: UpdateActions) {
    val update = state.available ?: return
    if (!state.showPrompt) return
    val verified = state.download == DownloadState.Verified
    val (installActions, installTaps) = rememberInstallTaps(actions)
    AlertDialog(
        onDismissRequest = actions.onLater,
        title = { Text(stringResource(if (verified) R.string.update_verified_title else R.string.update_available_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                UpdateDetails(update, state)
                DownloadStatus(state, actions, installTaps)
            }
        },
        confirmButton = { PrimaryAction(state, installActions, filled = false) },
        dismissButton = { TextButton(colors = accentTextButtonColors(), onClick = actions.onLater) { Text(stringResource(R.string.update_later)) } },
    )
}

/**
 * Download, cancel the download, install, or continue an installation waiting for Android's
 * confirmation: what can be done with the update now. Installing again from a waiting state whose
 * confirmation was lost starts a new session (the user's explicit request).
 */
@Composable
private fun PrimaryAction(state: UpdateState, actions: UpdateActions, filled: Boolean) {
    val install = state.install
    val (label, onClick) = when (state.download) {
        is DownloadState.Downloading, DownloadState.Verifying -> R.string.update_cancel_download to actions.onCancelDownload
        DownloadState.Verified -> if (install is InstallState.AwaitingConfirmation && install.canShow) {
            R.string.update_continue_install to actions.onContinueInstall
        } else {
            R.string.update_install to actions.onInstall
        }
        DownloadState.Idle, is DownloadState.Failed -> R.string.update_download to actions.onDownload
    }
    // Nothing to cancel any more while the file is verified, nor to tap while the session is written.
    val enabled = state.download != DownloadState.Verifying && install != InstallState.Preparing
    if (filled) {
        Button(onClick = onClick, enabled = enabled) { Text(stringResource(label)) }
    } else {
        TextButton(colors = accentTextButtonColors(), onClick = onClick, enabled = enabled) { Text(stringResource(label)) }
    }
}

@Composable
private fun UpdateDetails(update: AvailableUpdate, state: UpdateState) {
    val context = LocalContext.current
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.update_new_version, update.version.toString()), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.update_installed_version, state.installed?.toString() ?: "—"))
        Text(stringResource(R.string.update_published, releaseDate(update.publishedAt, locale)))
        Text(stringResource(R.string.update_size, Formatter.formatShortFileSize(context, update.apk.size)))
    }
    Text(stringResource(R.string.update_notes_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    ReleaseNotes(update.notes)
}

/** The release's complete notes, with their headings, lists and paragraphs. */
@Composable
private fun ReleaseNotes(markdown: String) {
    val blocks = releaseNoteBlocks(markdown)
    if (blocks.isEmpty()) {
        Text(stringResource(R.string.update_no_notes), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (block in blocks) {
            when (block) {
                is NoteBlock.Heading -> Text(block.text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                is NoteBlock.Bullet -> Row(Modifier.padding(start = (12 * block.depth).dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•", style = MaterialTheme.typography.bodyMedium)
                    Text(block.text, style = MaterialTheme.typography.bodyMedium)
                }
                is NoteBlock.Paragraph -> Text(block.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * [actions] with an «Instalar» that also counts its taps, and the count: each tap shows the
 * installation's problem again if it is still there (DownloadStatus).
 */
@Composable
private fun rememberInstallTaps(actions: UpdateActions): Pair<UpdateActions, Int> {
    var taps by remember { mutableIntStateOf(0) }
    val counted = remember(actions) { actions.copy(onInstall = { taps++; actions.onInstall() }) }
    return counted to taps
}

/**
 * The download's progress or result, the installation's state and its problem. The problem (for
 * instance, Android does not let Nezh install apps yet, with «Abrir ajustes») is scrolled into
 * view when it appears and on each [installTaps]: it comes after the release notes, which can be
 * long, and «Instalar» must not seem to do nothing.
 */
@Composable
private fun DownloadStatus(state: UpdateState, actions: UpdateActions, installTaps: Int = 0) {
    val context = LocalContext.current
    val semantics = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
    when (val download = state.download) {
        is DownloadState.Downloading -> Column(semantics, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val fraction = if (download.total > 0) (download.downloaded.toFloat() / download.total).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            Text(
                stringResource(
                    R.string.update_downloading,
                    Formatter.formatShortFileSize(context, download.downloaded),
                    Formatter.formatShortFileSize(context, download.total),
                ),
            )
        }
        DownloadState.Verifying -> Column(semantics, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.update_verifying))
        }
        is DownloadState.Failed -> Text(stringResource(download.problem.message()), semantics, color = MaterialTheme.colorScheme.error)
        DownloadState.Verified -> Column(semantics, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.update_verified_message, state.available?.version?.toString().orEmpty()),
                style = MaterialTheme.typography.titleSmall,
            )
            when (val install = state.install) {
                InstallState.Preparing -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.update_install_preparing))
                }
                is InstallState.AwaitingConfirmation -> Text(
                    stringResource(if (install.canShow) R.string.update_waiting_confirmation else R.string.update_confirmation_lost),
                )
                InstallState.Idle -> Unit
            }
        }
        DownloadState.Idle -> Unit
    }
    state.installProblem?.let { problem ->
        val requester = remember { BringIntoViewRequester() }
        LaunchedEffect(problem, installTaps) { requester.bringIntoView() }
        Column(Modifier.bringIntoViewRequester(requester), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(problem.message()), color = MaterialTheme.colorScheme.error)
            if (problem == UpdateProblem.INSTALL_NOT_ALLOWED) {
                OutlinedButton(onClick = actions.onOpenInstallSettings) { Text(stringResource(R.string.update_open_settings)) }
            }
        }
    }
}

/** "2026-12-10T12:00:00Z" as a date in [locale]; the text itself if it is not in that form. */
internal fun releaseDate(iso: String, locale: Locale): String = try {
    val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    DateFormat.getDateInstance(DateFormat.LONG, locale).format(parser.parse(iso)!!)
} catch (e: ParseException) {
    iso
}

private fun UpdateProblem.message(): Int = when (this) {
    UpdateProblem.OFFLINE -> R.string.update_error_offline
    UpdateProblem.TIMEOUT -> R.string.update_error_timeout
    UpdateProblem.RATE_LIMITED -> R.string.update_error_rate_limited
    UpdateProblem.SERVER_ERROR -> R.string.update_error_server
    UpdateProblem.NETWORK_ERROR -> R.string.update_error_network
    UpdateProblem.INVALID_RELEASE -> R.string.update_error_invalid_release
    UpdateProblem.MISSING_ASSETS -> R.string.update_error_missing_assets
    UpdateProblem.DOWNLOAD_FAILED -> R.string.update_error_download
    UpdateProblem.CHECKSUM_MISMATCH -> R.string.update_error_checksum
    UpdateProblem.WRONG_PACKAGE -> R.string.update_error_package
    UpdateProblem.WRONG_VERSION -> R.string.update_error_version
    UpdateProblem.WRONG_CERTIFICATE -> R.string.update_error_certificate
    UpdateProblem.INVALID_APK -> R.string.update_error_invalid_apk
    UpdateProblem.STORAGE -> R.string.update_error_storage
    UpdateProblem.INSTALLED_VERSION_UNKNOWN -> R.string.update_error_installed_version
    UpdateProblem.INSTALL_NOT_ALLOWED -> R.string.update_permission_message
    UpdateProblem.INSTALLER_UNAVAILABLE -> R.string.update_error_installer
    UpdateProblem.INSTALL_BLOCKED -> R.string.update_error_install_blocked
    UpdateProblem.INSTALL_CONFLICT -> R.string.update_error_install_conflict
    UpdateProblem.INSTALL_INCOMPATIBLE -> R.string.update_error_install_incompatible
    UpdateProblem.INSTALL_FAILED -> R.string.update_error_install_failed
}
