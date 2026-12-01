package com.hachicorp.nezh.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor

/** Segment geometry of [SegmentedSeekBar]; the touch area is taller than the segments. */
internal object SeekBarSegments {
    val width = 4.dp
    val gap = 2.dp
    val height = 14.dp
    val touchHeight = 48.dp
}

/** How many segments of [segmentPx], with [gapPx] between them, fit in [widthPx] (at least one). */
internal fun segmentCount(widthPx: Float, segmentPx: Float, gapPx: Float): Int =
    floor((widthPx + gapPx) / (segmentPx + gapPx)).toInt().coerceAtLeast(1)

/**
 * How many segments show as played at [fraction] of the track: the segment holding the position is
 * lit. A position within [BOUNDARY] of a segment's start has not entered it yet (float rounding).
 */
internal fun playedSegments(fraction: Float, count: Int): Int =
    ceil(fraction.coerceIn(0f, 1f) * count - BOUNDARY).toInt().coerceIn(0, count)

private const val BOUNDARY = 1e-3f

/** Position in the track (0..1) for a touch at [x] on a bar [widthPx] wide. */
internal fun fractionAt(x: Float, widthPx: Float): Float =
    if (widthPx <= 0f) 0f else (x / widthPx).coerceIn(0f, 1f)

/**
 * The playback position as a row of small, evenly spread segments: played ones in the theme's
 * accent ([androidx.compose.material3.ColorScheme.primary]), pending ones in its neutral
 * outlineVariant. The segments only draw the position; seeking uses the exact touch position, not
 * the segment it falls in.
 *
 * Touch: a tap or a horizontal drag reports the touched position through [onSeeking] while the
 * finger is down; lifting it calls [onSeekFinished] (the caller seeks once, there). A gesture taken
 * over by someone else, or interrupted, calls [onSeekCancelled] instead and nothing is sought.
 * Accessibility: a progress bar with a "set progress" action, as the slider it replaces.
 */
@Composable
internal fun SegmentedSeekBar(
    fraction: Float,
    enabled: Boolean,
    description: String,
    onSeeking: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onSeekCancelled: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val played = MaterialTheme.colorScheme.primary
    val pending = MaterialTheme.colorScheme.outlineVariant
    val seeking by rememberUpdatedState(onSeeking)
    val finished by rememberUpdatedState(onSeekFinished)
    val cancelled by rememberUpdatedState(onSeekCancelled)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .height(SeekBarSegments.touchHeight)
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
                if (enabled) {
                    setProgress { target ->
                        seeking(target.coerceIn(0f, 1f))
                        finished()
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    seeking(fractionAt(down.position.x, size.width.toFloat()))
                    var lifted = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.changedToUpIgnoreConsumed()) {
                                // Compose delivers a cancelled gesture as a release that is already consumed.
                                lifted = !change.isConsumed
                                change.consume()
                                break
                            }
                            if (change.isConsumed) break
                            change.consume()
                            seeking(fractionAt(change.position.x, size.width.toFloat()))
                        }
                    } finally {
                        if (lifted) finished() else cancelled()
                    }
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(SeekBarSegments.height)) {
            val gap = SeekBarSegments.gap.toPx()
            val count = segmentCount(size.width, SeekBarSegments.width.toPx(), gap)
            // Spread the leftover width over the segments, so the row fills the bar evenly.
            val segment = (size.width - gap * (count - 1)) / count
            val lit = playedSegments(fraction, count)
            for (i in 0 until count) {
                drawRect(
                    color = if (i < lit) played else pending,
                    topLeft = Offset(i * (segment + gap), 0f),
                    size = Size(segment, size.height),
                )
            }
        }
    }
}
