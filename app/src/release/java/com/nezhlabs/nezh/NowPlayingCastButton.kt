package com.nezhlabs.nezh

import androidx.compose.runtime.Composable
import com.nezhlabs.nezh.playback.PlaybackUiState

/** Release builds have no Cast (S8 deferred, owner decision 2026-12-21): Now Playing gets no button. */
internal fun nowPlayingCastButton(): (@Composable (PlaybackUiState) -> Unit)? = null
