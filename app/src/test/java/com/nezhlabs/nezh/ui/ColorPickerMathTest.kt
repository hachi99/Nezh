package com.nezhlabs.nezh.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The custom color picker's HSV: the square and the bar map to the colors expected. */
class ColorPickerMathTest {

    @Test
    fun primariesAndGrays() {
        assertEquals(0xFF0000, hsvToRgb(0f, 1f, 1f))
        assertEquals(0x00FF00, hsvToRgb(120f, 1f, 1f))
        assertEquals(0x0000FF, hsvToRgb(240f, 1f, 1f))
        assertEquals(0xFF0000, hsvToRgb(360f, 1f, 1f))
        assertEquals(0xFFFFFF, hsvToRgb(200f, 0f, 1f))
        assertEquals(0x000000, hsvToRgb(200f, 1f, 0f))
        assertEquals(0x808080, hsvToRgb(0f, 0f, 128f / 255f))
    }

    @Test
    fun everyColorOfTheSquareRoundTrips() {
        // Coarse grid of the RGB cube: HSV of each and back gives the same color.
        for (r in 0..255 step 15) for (g in 0..255 step 15) for (b in 0..255 step 15) {
            val rgb = (r shl 16) or (g shl 8) or b
            val (h, s, v) = rgbToHsv(rgb).toList()
            assertEquals("%06X".format(rgb), rgb, hsvToRgb(h, s, v))
        }
    }

    @Test
    fun theHsvOfAColor() {
        val hsv = rgbToHsv(0xB69CFF)
        assertEquals(255.8f, hsv[0], 0.1f)
        assertEquals(1f - 0x9C / 255f, hsv[1], 0.001f)
        assertEquals(1f, hsv[2], 0.001f)
        assertEquals(0f, rgbToHsv(0x777777)[1], 0f)
    }
}
