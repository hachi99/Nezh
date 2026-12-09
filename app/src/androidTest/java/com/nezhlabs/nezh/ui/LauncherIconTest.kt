package com.nezhlabs.nezh.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import androidx.core.content.res.ResourcesCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.hypot

/**
 * Nezh's launcher icon: adaptive from API 26 (the owner's background and foreground, the
 * foreground inset so the whole design is inside the 66 dp safe zone, no monochrome layer), and
 * the legacy 48 dp bitmaps before API 26.
 */
@RunWith(AndroidJUnit4::class)
class LauncherIconTest {

    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
    private val icons = listOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round)

    private fun icon(id: Int): Drawable = ResourcesCompat.getDrawable(resources, id, null)!!

    @Test
    fun fromApi26BothIconsAreAdaptiveWithTheOwnersLayersAndNoMonochrome() {
        assumeTrue(Build.VERSION.SDK_INT >= 26)
        for (id in icons) {
            val adaptive = icon(id) as AdaptiveIconDrawable
            val background = adaptive.background as BitmapDrawable
            val foreground = (adaptive.foreground as InsetDrawable).drawable as BitmapDrawable
            // Decoded for the screen, never enlarged beyond the supplied 1024 px.
            assertTrue("background ${background.bitmap.width} px", background.bitmap.width <= 1024)
            assertTrue("foreground ${foreground.bitmap.width} px", foreground.bitmap.width <= 1024)
            if (Build.VERSION.SDK_INT >= 33) assertNull("no monochrome layer", adaptive.monochrome)
        }
    }

    /**
     * The foreground layer as Android draws it on the 108 dp canvas: every visible pixel inside the
     * 66 dp safe circle (so no launcher mask cuts the hexagon or the N), and the design not shrunk
     * far below it.
     */
    @Test
    fun theWholeDesignIsInsideTheSafeZone() {
        assumeTrue(Build.VERSION.SDK_INT >= 26)
        for (id in icons) {
            val side = 1080 // 10 px per dp
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val foreground = (icon(id) as AdaptiveIconDrawable).foreground
            foreground.setBounds(0, 0, side, side)
            foreground.draw(Canvas(bitmap))
            val center = side / 2f
            var farthest = 0f
            for (y in 0 until side) for (x in 0 until side) {
                if ((bitmap.getPixel(x, y) ushr 24) > 8) farthest = maxOf(farthest, hypot(x + 0.5f - center, y + 0.5f - center))
            }
            val farthestDp = farthest / 10
            assertTrue("design reaches $farthestDp dp from the center (safe zone: 33 dp)", farthestDp <= 33f)
            assertTrue("design not shrunk too far: $farthestDp dp", farthestDp >= 30f)
        }
    }

    @Test
    fun beforeApi26TheLegacyIconsAre48dpBitmaps() {
        assumeTrue(Build.VERSION.SDK_INT < 26)
        val expected = 48 * resources.displayMetrics.density
        for (id in icons) {
            val legacy = icon(id) as BitmapDrawable
            assertEquals(expected, legacy.intrinsicWidth.toFloat(), 1f)
            assertEquals(expected, legacy.intrinsicHeight.toFloat(), 1f)
        }
    }
}
