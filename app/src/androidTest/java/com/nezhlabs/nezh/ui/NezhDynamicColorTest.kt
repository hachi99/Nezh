package com.nezhlabs.nezh.ui

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * On Android 12+, NezhTheme's default accent is the system's dynamic color scheme, and the seek
 * bar is drawn with its accent. No Compose test rule (Espresso 3.5.1 does not run on API 37): the content is set on a
 * plain activity and the bar is read back from the window with PixelCopy.
 */
@RunWith(AndroidJUnit4::class)
class NezhDynamicColorTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun onAndroid12AndLaterTheSeekBarUsesTheSystemsDynamicAccent() {
        assumeTrue("needs Android 12+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            var light: ColorScheme? = null
            var dark: ColorScheme? = null
            var bounds: android.graphics.Rect? = null
            val laidOut = CountDownLatch(1)
            scenario.onActivity { activity ->
                activity.setContent {
                    Column {
                        NezhTheme(ThemeSettings(appearance = Appearance.LIGHT)) {
                            light = MaterialTheme.colorScheme
                            SegmentedSeekBar(
                                fraction = 0.5f, enabled = true, description = "bar",
                                onSeeking = {}, onSeekFinished = {}, onSeekCancelled = {},
                                modifier = Modifier.onGloballyPositioned { coordinates ->
                                    val r = coordinates.boundsInWindow()
                                    bounds = android.graphics.Rect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
                                    laidOut.countDown()
                                },
                            )
                        }
                        NezhTheme(ThemeSettings(appearance = Appearance.AMOLED)) { dark = MaterialTheme.colorScheme }
                    }
                }
            }
            assertTrue("laid out", laidOut.await(10, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()

            // The default accent is the system's dynamic scheme: as it is in Light, with black in AMOLED.
            assertEquals(dynamicLightColorScheme(context).primary, light!!.primary)
            assertEquals(dynamicDarkColorScheme(context).primary, dark!!.primary)
            assertEquals(dynamicLightColorScheme(context).outlineVariant, light!!.outlineVariant)
            assertEquals(dynamicDarkColorScheme(context).secondaryContainer, dark!!.secondaryContainer)
            assertEquals(androidx.compose.ui.graphics.Color.Black, dark!!.background)

            // And the bar on screen is drawn in it: half its segments in the accent, half neutral.
            val area = bounds!!
            var drawn: Pair<Int, Int>? = null
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline) {
                val image = copy(scenario, area)
                if (image != null) {
                    drawn = SeekBarPixels.segmentRuns(image.asImageBitmap(), light!!.primary, light!!.outlineVariant)
                    if (drawn.first > 0) break
                }
                Thread.sleep(100)
            }
            val n = segmentCount(area.width().toFloat(), SeekBarSegments.width.value * density(), SeekBarSegments.gap.value * density())
            val half = playedSegments(0.5f, n)
            assertEquals(half to n - half, drawn)
        }
    }

    private fun density(): Float = context.resources.displayMetrics.density

    /** The window's pixels inside [area], or null if the copy failed. */
    private fun copy(scenario: ActivityScenario<ComponentActivity>, area: android.graphics.Rect): Bitmap? {
        val bitmap = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        scenario.onActivity { activity ->
            PixelCopy.request(activity.window, area, bitmap, { result = it; done.countDown() }, Handler(Looper.getMainLooper()))
        }
        done.await(5, TimeUnit.SECONDS)
        return bitmap.takeIf { result == PixelCopy.SUCCESS }
    }
}
