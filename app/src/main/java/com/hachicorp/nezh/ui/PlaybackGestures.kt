package com.hachicorp.nezh.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.pow

// --- Swipes on the cover ------------------------------------------------------------------------

internal enum class TrackSwipe { NEXT, PREVIOUS }

/** What a horizontal movement must reach to change the track. Adjust after device testing. */
internal object SwipeThresholds {
    /** Horizontal distance from the touch-down point. */
    val distance = 64.dp
    /** Horizontal speed when the finger lifts, in dp per second. */
    val velocity = 400.dp
    /** The horizontal distance must be at least this many times the vertical one. */
    const val HORIZONTAL_RATIO = 2f
}

/**
 * The track change a finished movement asks for: left = next, right = previous (the owner's
 * choice). Null unless it went far enough, was still moving that way fast enough when the finger
 * lifted, and was mostly horizontal (both thresholds inclusive).
 */
internal fun swipeDirection(dx: Float, dy: Float, velocityX: Float, minDistancePx: Float, minVelocityPx: Float): TrackSwipe? {
    if (abs(dx) < minDistancePx || abs(dx) < SwipeThresholds.HORIZONTAL_RATIO * abs(dy)) return null
    return when {
        dx < 0 && velocityX <= -minVelocityPx -> TrackSwipe.NEXT
        dx > 0 && velocityX >= minVelocityPx -> TrackSwipe.PREVIOUS
        else -> null
    }
}

// --- One recognizer for the cover ---------------------------------------------------------------

/** The cover's three logical zones, in equal thirds from left to right. */
internal enum class CoverZone { REWIND, LYRICS, FAST_FORWARD }

/** The zone a touch at [x] falls in, on a cover [widthPx] wide (outside it: the nearest edge zone). */
internal fun coverZone(x: Float, widthPx: Float): CoverZone = when {
    x < widthPx / 3f -> CoverZone.REWIND
    x < widthPx * 2f / 3f -> CoverZone.LYRICS
    else -> CoverZone.FAST_FORWARD
}

/** How a touch on the cover opened, before the long-press time ran out. */
private sealed interface Opening {
    /** Over already: a tap (already reported), or a gesture that is not ours. */
    data object Ended : Opening
    /** Moved past the touch slop: a drag, mostly [horizontal] or not. */
    data class Drag(val horizontal: Boolean) : Opening
}

/** The touch's own change in [changes], or null when it is no longer this gesture's alone. */
private fun List<PointerInputChange>.own(down: PointerInputChange): PointerInputChange? =
    firstOrNull { it.id == down.id }?.takeUnless { it.isConsumed || count { c -> c.pressed } > 1 }

/** Follows the touch from [down] until it is a tap ([onTap]), a drag, or not ours. */
private suspend fun AwaitPointerEventScope.awaitOpening(
    down: PointerInputChange,
    tracker: VelocityTracker,
    onTap: () -> Unit,
): Opening {
    while (true) {
        val change = awaitPointerEvent().changes.own(down) ?: return Opening.Ended
        if (change.changedToUp()) {
            change.consume()
            onTap()
            return Opening.Ended
        }
        tracker.addPointerInputChange(change)
        val moved = change.position - down.position
        if (abs(moved.x) > viewConfiguration.touchSlop || abs(moved.y) > viewConfiguration.touchSlop) {
            change.consume()
            return Opening.Drag(horizontal = abs(moved.x) > abs(moved.y))
        }
    }
}

/**
 * The cover's touch gestures, from one recognizer so they can never overlap. Each touch becomes
 * exactly one of:
 * - a tap (lifted before the long-press time, without moving past the touch slop): [onTap] with
 *   its zone;
 * - a drag (moved past the touch slop before the long-press time), from any zone: if it started
 *   mostly horizontal and [swipeDirection] accepts it when the finger lifts, [onSwipe]; otherwise
 *   nothing. A drag never becomes a hold;
 * - a hold (still down, without having moved past the touch slop, when the long-press time runs
 *   out): [onHoldStart] with its zone, and [onHoldEnd] when it ends. Movement after that is
 *   ignored, so a hold never becomes a swipe.
 * The zone is always the one of the touch-down point ([coverZone]), never where the finger ends.
 * [onHoldEnd] is called however the hold ends: lift, cancelled gesture, or the cover leaving the
 * screen. A gesture taken by someone else (a child that consumed it, such as the lyrics scrolling
 * or their close button), a cancelled one, or a second finger before it is a hold does nothing.
 *
 * The gesture loop outlives recompositions (and track changes): the callbacks must read the
 * caller's current state when called (rememberUpdatedState), not capture it.
 */
internal fun Modifier.coverGestures(
    onTap: (CoverZone) -> Unit,
    onSwipe: (TrackSwipe) -> Unit,
    onHoldStart: (CoverZone) -> Unit,
    onHoldEnd: () -> Unit,
): Modifier = pointerInput(Unit) {
    val minDistance = SwipeThresholds.distance.toPx()
    val minVelocity = SwipeThresholds.velocity.toPx()
    awaitEachGesture {
        val down = awaitFirstDown()
        val zone = coverZone(down.position.x, size.width.toFloat())
        val tracker = VelocityTracker().apply { addPointerInputChange(down) }
        when (val opening = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitOpening(down, tracker) { onTap(zone) } }) {
            Opening.Ended -> Unit
            is Opening.Drag -> while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUpIgnoreConsumed()) {
                    // Compose delivers a cancelled gesture as an already consumed release.
                    if (opening.horizontal && !change.isConsumed) {
                        tracker.addPointerInputChange(change)
                        val moved = change.position - down.position
                        swipeDirection(moved.x, moved.y, tracker.calculateVelocity().x, minDistance, minVelocity)?.let(onSwipe)
                    }
                    change.consume()
                    break
                }
                if (change.isConsumed || event.changes.count { it.pressed } > 1) break
                tracker.addPointerInputChange(change)
                change.consume()
            }
            null -> {
                onHoldStart(zone)
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!change.pressed) break
                    }
                } finally {
                    onHoldEnd()
                }
            }
        }
    }
}

// --- Press-and-hold scanning --------------------------------------------------------------------

/**
 * Rewind / fast-forward while held, as on a tape or MiniDisc deck: the position moves at
 * [INITIAL_SPEED] times real time, doubling every [DOUBLING_MS] held, up to [MAX_SPEED]. The
 * player is sought once every [UPDATE_INTERVAL_MS] (5 seeks per second), never faster. Adjust
 * after device testing.
 */
internal object TrackScan {
    const val UPDATE_INTERVAL_MS = 200L
    /** 4× real time: 0.8 s of the track per update at first. */
    const val INITIAL_SPEED = 4f
    /** 32× real time: 6.4 s of the track per update, reached after 3 s held. */
    const val MAX_SPEED = 32f
    const val DOUBLING_MS = 1_000L
    /** Fast-forward stops this far before the end, so holding it never skips to the next track. */
    const val END_MARGIN_MS = 1_000L
    /** One step for the accessibility actions (accessibility services cannot hold). */
    const val ACCESSIBILITY_STEP_MS = 10_000L
}

/** Scanning speed (times real time) after holding for [heldMs]. */
internal fun scanSpeed(heldMs: Long): Float =
    minOf(TrackScan.MAX_SPEED, TrackScan.INITIAL_SPEED * 2f.pow(heldMs.coerceAtLeast(0).toFloat() / TrackScan.DOUBLING_MS))

/**
 * The position one update after [fromMs], held for [heldMs]: never before the start, and never
 * past the end; forward stops [TrackScan.END_MARGIN_MS] before it (and does not move back if the
 * track already played past that point).
 */
internal fun scanTarget(fromMs: Long, forward: Boolean, heldMs: Long, durationMs: Long): Long =
    stepTarget(fromMs, forward, (scanSpeed(heldMs) * TrackScan.UPDATE_INTERVAL_MS).toLong(), durationMs)

/** [fromMs] moved by [stepMs] in the direction asked, within the bounds of [scanTarget]. */
internal fun stepTarget(fromMs: Long, forward: Boolean, stepMs: Long, durationMs: Long): Long {
    if (!forward) return (fromMs - stepMs).coerceIn(0, maxOf(durationMs, 0))
    val limit = durationMs - TrackScan.END_MARGIN_MS
    return if (fromMs >= limit) fromMs.coerceIn(0, maxOf(durationMs, 0)) else minOf(fromMs + stepMs, limit)
}
