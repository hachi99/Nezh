package com.nezhlabs.nezh.castgateway

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.mediarouter.app.MediaRouteButton
import androidx.mediarouter.media.MediaRouteSelector
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.playback.PlaybackService
import com.nezhlabs.nezh.ui.theme.NezhTheme

/**
 * Debug builds only (stage6r-b1-design.md S6): the entry point to cast Nezh's current queue with
 * the real gateway. Not the product's Cast UI. Opening it is the user's request for Cast, so it
 * starts `CastContext` (once per process). The native `MediaRouteButton` opens the native chooser.
 * While visible it keeps a MediaController on the playback service, so the service exists to
 * receive the session. Its theme is AppCompat (`Theme.NezhCast`) because mediarouter's views and
 * dialogs read AppCompat attributes; Nezh's own theme is unchanged.
 */
class NezhCastActivity : FragmentActivity() {
    private val gateway by lazy { CastGateway.of(this) }
    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        gateway.requestCast()
        setContent {
            NezhTheme {
                Surface(Modifier.fillMaxSize()) {
                    val state by gateway.states.collectAsState()
                    Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.nezhcast_title), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.nezhcast_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        Text(
                            stringResource(
                                R.string.nezhcast_status,
                                availabilityText(state.availability),
                                sessionText(state.session),
                                state.receiverModel ?: "–",
                            ),
                        )
                        state.problem?.let { Text(problemText(it), color = MaterialTheme.colorScheme.error) }
                        val selector = gateway.routeSelector
                        if (state.availability == CastGatewayState.Availability.READY && selector != null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CastButton(selector)
                                Text(stringResource(R.string.nezhcast_choose))
                            }
                        }
                        OutlinedButton(onClick = gateway::stopCasting) { Text(stringResource(R.string.nezhcast_stop)) }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        controller?.let { future -> future.addListener({ runCatching { future.get().release() } }, MoreExecutors.directExecutor()) }
        controller = null
        super.onStop()
    }

    companion object {
        /** The `MediaRouteButton`'s view tag, for tests. */
        const val CAST_BUTTON_TAG = "nezh-cast-button"
    }
}

/**
 * The native Cast button. It listens to known routes while attached (no discovery request) and
 * opens the native chooser, which requests discovery while shown.
 */
@Composable
private fun CastButton(selector: MediaRouteSelector) {
    AndroidView(
        factory = { context ->
            MediaRouteButton(context).apply {
                tag = NezhCastActivity.CAST_BUTTON_TAG
                dialogFactory = CastGateway.ChooserFactory()
                // Shown even without Wi-Fi: the chooser then says there is nothing to cast to.
                setAlwaysVisible(true)
                routeSelector = selector
            }
        },
        update = { it.routeSelector = selector },
        modifier = Modifier.size(48.dp),
    )
}

@Composable
private fun availabilityText(availability: CastGatewayState.Availability): String = stringResource(
    when (availability) {
        CastGatewayState.Availability.NOT_REQUESTED -> R.string.nezhcast_availability_not_requested
        CastGatewayState.Availability.STARTING -> R.string.nezhcast_availability_starting
        CastGatewayState.Availability.READY -> R.string.nezhcast_availability_ready
        CastGatewayState.Availability.UNAVAILABLE -> R.string.nezhcast_availability_unavailable
    },
)

@Composable
private fun sessionText(session: SessionView): String {
    val phase = stringResource(
        when (session.phase) {
            SessionPhase.NONE -> R.string.nezhcast_session_none
            SessionPhase.STARTING -> R.string.nezhcast_session_starting
            SessionPhase.STARTED -> R.string.nezhcast_session_started
            SessionPhase.START_FAILED -> R.string.nezhcast_session_start_failed
            SessionPhase.ENDING -> R.string.nezhcast_session_ending
            SessionPhase.ENDED -> R.string.nezhcast_session_ended
            SessionPhase.RESUMING -> R.string.nezhcast_session_resuming
            SessionPhase.RESUMED -> R.string.nezhcast_session_resumed
            SessionPhase.RESUME_FAILED -> R.string.nezhcast_session_resume_failed
            SessionPhase.SUSPENDED -> R.string.nezhcast_session_suspended
        },
    )
    return session.code?.let { stringResource(R.string.nezhcast_with_code, phase, it) } ?: phase
}

@Composable
internal fun problemText(problem: GatewayProblem): String = when (problem) {
    GatewayProblem.PlayerNotRunning -> stringResource(R.string.nezhcast_problem_player_not_running)
    is GatewayProblem.StartFailed -> stringResource(R.string.nezhcast_problem_start_failed, problem.code)
    is GatewayProblem.Unavailable -> stringResource(R.string.nezhcast_problem_unavailable, problem.cause)
    is GatewayProblem.IncompatibleOptions -> stringResource(R.string.nezhcast_problem_incompatible_options, problem.options.joinToString())
}
