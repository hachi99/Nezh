package com.hachicorp.nezh.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import kotlin.math.abs

/** Pixel checks shared by the seek bar and control color tests. */
internal object SeekBarPixels {

    /** Same color, allowing for the rounding of the color conversions (not for blending). */
    fun close(a: Color, b: Color, tolerance: Float = 6f / 255f): Boolean =
        abs(a.red - b.red) <= tolerance && abs(a.green - b.green) <= tolerance &&
            abs(a.blue - b.blue) <= tolerance

    /** Runs of [played] and of [pending] pixels along the middle row of [image]: its segments. */
    fun segmentRuns(image: ImageBitmap, played: Color, pending: Color): Pair<Int, Int> {
        val pixels = image.toPixelMap()
        val y = pixels.height / 2
        var playedRuns = 0
        var pendingRuns = 0
        var last = 0
        for (x in 0 until pixels.width) {
            val c = pixels[x, y]
            val kind = when {
                close(c, played) -> 1
                close(c, pending) -> 2
                else -> 0
            }
            if (kind != 0 && kind != last) if (kind == 1) playedRuns++ else pendingRuns++
            last = kind
        }
        return playedRuns to pendingRuns
    }

    /** How many pixels of [image] are [color]. */
    fun count(image: ImageBitmap, color: Color): Int {
        val pixels = image.toPixelMap()
        var n = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) if (close(pixels[x, y], color)) n++
        return n
    }
}
