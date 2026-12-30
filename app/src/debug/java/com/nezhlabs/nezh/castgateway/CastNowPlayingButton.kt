package com.nezhlabs.nezh.castgateway

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.playback.PlaybackUiState

/** What Now Playing's Cast button shows (UI steps 2–4, Debug only). */
internal enum class CastButtonState { INACTIVE, CONNECTING, CONNECTED, RECONNECTING, STOPPING, UNAVAILABLE }

/**
 * The button's state from the gateway's own state, its one source of truth (null: no gateway yet,
 * so nothing of Cast exists). An ending session is stopping; an ended or failed one is inactive.
 */
internal fun castButtonState(state: CastGatewayState?): CastButtonState = when {
    state == null -> CastButtonState.INACTIVE
    state.availability == CastGatewayState.Availability.UNAVAILABLE -> CastButtonState.UNAVAILABLE
    else -> when (state.session.phase) {
        SessionPhase.STARTING -> CastButtonState.CONNECTING
        SessionPhase.STARTED, SessionPhase.RESUMED -> CastButtonState.CONNECTED
        SessionPhase.SUSPENDED, SessionPhase.RESUMING -> CastButtonState.RECONNECTING
        SessionPhase.ENDING -> CastButtonState.STOPPING
        SessionPhase.NONE, SessionPhase.START_FAILED, SessionPhase.ENDED, SessionPhase.RESUME_FAILED -> CastButtonState.INACTIVE
    }
}

/** What a tap does: without a session, the native chooser (step 3); otherwise Nezh's sheet (step 4). */
internal enum class CastTap { OPEN_CHOOSER, OPEN_SHEET }

internal fun castTap(state: CastButtonState): CastTap =
    if (state == CastButtonState.INACTIVE) CastTap.OPEN_CHOOSER else CastTap.OPEN_SHEET

/** The sheet's status line. */
internal enum class CastSheetStatus { CONNECTING, PLAYING, PAUSED, RECONNECTING, STOPPING, UNAVAILABLE }

/**
 * The sheet's status from the button's state and the player's (the remote one while casting); null
 * when there is nothing to show, so an open sheet closes (the session ended or failed).
 * [stopRequested]: the user pressed «Stop casting» and the session has not changed since.
 */
internal fun castSheetStatus(button: CastButtonState, showPlayButton: Boolean, stopRequested: Boolean): CastSheetStatus? = when (button) {
    CastButtonState.INACTIVE -> null
    CastButtonState.UNAVAILABLE -> CastSheetStatus.UNAVAILABLE
    CastButtonState.STOPPING -> CastSheetStatus.STOPPING
    else -> when {
        stopRequested -> CastSheetStatus.STOPPING
        button == CastButtonState.CONNECTING -> CastSheetStatus.CONNECTING
        button == CastButtonState.RECONNECTING -> CastSheetStatus.RECONNECTING
        showPlayButton -> CastSheetStatus.PAUSED
        else -> CastSheetStatus.PLAYING
    }
}

/**
 * Now Playing's Cast button. Showing it creates nothing of Cast: it reads the gateway only if one
 * exists, again on each resume (back from the chooser or «Nezh Cast»), with no polling. A tap with no
 * session opens the chooser screen ([NezhCastChooserActivity]), which is the user's request for Cast;
 * with a session (or Cast unavailable) it opens the sheet. Taps never repeat an open chooser.
 */
@Composable
internal fun CastNowPlayingButton(playback: PlaybackUiState) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    var gateway by remember { mutableStateOf(CastGateway.existing()) }
    // Set when the chooser screen is asked for; cleared when this screen is back.
    var chooserAsked by remember { mutableStateOf(false) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                gateway = CastGateway.existing()
                chooserAsked = false
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    CastControl(
        state = gateway?.states?.collectAsState()?.value,
        showPlayButton = playback.showPlayButton,
        openChooser = {
            if (!chooserAsked) {
                chooserAsked = true
                context.startActivity(Intent(context, NezhCastChooserActivity::class.java))
            }
        },
        stop = { gateway?.stopCasting() },
    )
}

/** The button and its sheet for the gateway's [state]; an ended or failed session leaves no sheet behind. */
@Composable
internal fun CastControl(state: CastGatewayState?, showPlayButton: Boolean, openChooser: () -> Unit, stop: () -> Unit) {
    val button = castButtonState(state)
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    CastButton(button, onClick = {
        when (castTap(button)) {
            CastTap.OPEN_CHOOSER -> openChooser()
            CastTap.OPEN_SHEET -> sheetOpen = true
        }
    })
    LaunchedEffect(button) { if (button == CastButtonState.INACTIVE) sheetOpen = false }
    if (sheetOpen && state != null && button != CastButtonState.INACTIVE) {
        CastSheet(state = state, button = button, showPlayButton = showPlayButton, onStop = stop, onDismiss = { sheetOpen = false })
    }
}

/** The button for [state]: 48 dp, a described state, no animation. */
@Composable
internal fun CastButton(state: CastButtonState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.nezhcast_button)
    val stateText = stringResource(buttonStateText(state))
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val tint = when (state) {
        CastButtonState.CONNECTED -> MaterialTheme.colorScheme.primary
        CastButtonState.UNAVAILABLE -> muted.copy(alpha = 0.38f)
        else -> muted.copy(alpha = 0.7f)
    }
    val icon = when (state) {
        CastButtonState.CONNECTED, CastButtonState.CONNECTING, CastButtonState.RECONNECTING, CastButtonState.STOPPING -> R.drawable.ic_cast_connected
        else -> R.drawable.ic_cast
    }
    IconButton(
        onClick = onClick,
        // 48 dp: Material's IconButton is 40 dp here; the touch area must be at least 48 dp.
        modifier = modifier.size(48.dp).semantics {
            contentDescription = description
            stateDescription = stateText
        },
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint)
    }
}

private fun buttonStateText(state: CastButtonState): Int = when (state) {
    CastButtonState.INACTIVE -> R.string.nezhcast_button_inactive
    CastButtonState.CONNECTING -> R.string.nezhcast_button_connecting
    CastButtonState.CONNECTED -> R.string.nezhcast_button_connected
    CastButtonState.RECONNECTING -> R.string.nezhcast_button_reconnecting
    CastButtonState.STOPPING -> R.string.nezhcast_button_stopping
    CastButtonState.UNAVAILABLE -> R.string.nezhcast_button_unavailable
}

/**
 * The connected sheet (step 4): the receiver's model (its name is not kept, on purpose), the status,
 * «Stop casting» (the gateway's own, as in «Nezh Cast») and «Close». «Stop casting» is pressed once
 * per session state; it comes back if the state changes or the sheet is opened again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CastSheet(
    state: CastGatewayState,
    button: CastButtonState,
    showPlayButton: Boolean,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
) {
    var stopRequested by remember(button) { mutableStateOf(false) }
    val status = castSheetStatus(button, showPlayButton, stopRequested) ?: return
    ModalBottomSheet(onDismissRequest = onDismiss, shape = RectangleShape, tonalElevation = 0.dp) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.nezhcast_button), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            state.receiverModel?.let { Text(stringResource(R.string.nezhcast_sheet_receiver, it), style = MaterialTheme.typography.bodyMedium) }
            val statusText = when (status) {
                CastSheetStatus.CONNECTING -> stringResource(R.string.nezhcast_button_connecting)
                CastSheetStatus.PLAYING -> stringResource(R.string.nezhcast_sheet_playing)
                CastSheetStatus.PAUSED -> stringResource(R.string.nezhcast_sheet_paused)
                CastSheetStatus.RECONNECTING -> stringResource(R.string.nezhcast_button_reconnecting)
                CastSheetStatus.STOPPING -> stringResource(R.string.nezhcast_button_stopping)
                CastSheetStatus.UNAVAILABLE -> state.problem?.let { problemText(it) } ?: stringResource(R.string.nezhcast_button_unavailable)
            }
            Text(
                statusText,
                style = MaterialTheme.typography.bodyLarge,
                color = if (status == CastSheetStatus.UNAVAILABLE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { stateDescription = statusText },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.nezhcast_close)) }
                if (status != CastSheetStatus.UNAVAILABLE) {
                    Button(
                        onClick = {
                            stopRequested = true
                            onStop()
                        },
                        enabled = status != CastSheetStatus.STOPPING,
                    ) { Text(stringResource(R.string.nezhcast_stop)) }
                }
            }
        }
    }
}
