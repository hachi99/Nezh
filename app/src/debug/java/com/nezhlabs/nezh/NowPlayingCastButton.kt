package com.nezhlabs.nezh

import androidx.compose.runtime.Composable
import com.nezhlabs.nezh.castgateway.CastNowPlayingButton
import com.nezhlabs.nezh.playback.PlaybackUiState

/** Debug builds: Now Playing's header shows the Cast button (UI steps 2–4: state, native chooser, connected sheet). */
internal fun nowPlayingCastButton(): (@Composable (PlaybackUiState) -> Unit)? = { playback -> CastNowPlayingButton(playback) }
