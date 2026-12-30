package com.nezhlabs.nezh.castlab

import android.annotation.SuppressLint
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.NezhApplication
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.Track
import com.nezhlabs.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * EXPERIMENTAL (Cast lab, debug builds only): its own launcher entry, «Nezh Cast lab», declared in
 * app/src/debug/AndroidManifest.xml. Receivers, connect, a library track to play, stop, disconnect.
 * Nezh's own player is untouched. The lab (Cast session and HTTP server) ends when this screen is
 * closed (Back); a rotation keeps it.
 */
class CastLabActivity : ComponentActivity() {

    private lateinit var controller: CastLabController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = CastLab.controller ?: CastLabController(applicationContext, CastLab.scope).also { CastLab.controller = it }
        val library = (application as NezhApplication).library
        library.load()
        enableEdgeToEdge()
        setContent {
            NezhTheme {
                val state by controller.states.collectAsState()
                val libraryState by library.state.collectAsState()
                CastLabScreen(state, libraryState.tracks, controller)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        CastLabLog.i("app foreground (lab screen started)")
        controller.startDiscovery()
    }

    override fun onStop() {
        controller.stopDiscovery()
        CastLabLog.i("app background (lab screen stopped)")
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) CastLab.end()
        super.onDestroy()
    }
}

/** The lab's single controller, kept across a rotation; ended with the screen. */
internal object CastLab {
    // It holds the application context only (never the Activity), and is cleared in end().
    @SuppressLint("StaticFieldLeak")
    var controller: CastLabController? = null
    var scope = newScope()
        private set

    fun end() {
        controller?.close()
        controller = null
        scope.cancel()
        scope = newScope()
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

@Composable
private fun CastLabScreen(state: CastLabState, tracks: List<Track>, controller: CastLabController) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.castlab_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.castlab_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.castlab_status, state.session, state.receiverModel ?: "-", state.player, state.serverRunning.toString()))
            state.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!state.castReady) Text(stringResource(R.string.castlab_loading))
            Text(stringResource(R.string.castlab_receivers), style = MaterialTheme.typography.titleMedium)
            if (state.routes.isEmpty()) Text(stringResource(R.string.castlab_no_receivers))
            for (route in state.routes) {
                OutlinedButton(onClick = { controller.connect(route.id) }, enabled = !route.selected) {
                    Text(if (route.selected) stringResource(R.string.castlab_connected_to, route.name) else route.name)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = controller::stopPlayback) { Text(stringResource(R.string.castlab_stop)) }
                OutlinedButton(onClick = controller::disconnect) { Text(stringResource(R.string.castlab_disconnect)) }
            }
            HorizontalDivider()
            Text(stringResource(R.string.castlab_tracks, tracks.size), style = MaterialTheme.typography.titleMedium)
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(tracks, key = { it.id }) { track ->
                    val current = track.id == state.currentTrackId
                    Text(
                        text = (if (current) "▶ " else "") + track.title + (track.artist?.let { " · $it" } ?: ""),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable { controller.play(track) }.padding(vertical = 12.dp),
                    )
                }
            }
        }
    }
}
