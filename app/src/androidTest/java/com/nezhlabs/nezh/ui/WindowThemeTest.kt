package com.nezhlabs.nezh.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The window shown before Compose draws (the starting window and the window's background) is
 * AMOLED's black whatever the system's dark mode, so a cold start shows no gray or white first;
 * Theme.Nezh.Light, for a recreation in the Light appearance, is light.
 */
@RunWith(AndroidJUnit4::class)
class WindowThemeTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The color of [style]'s window background, resolved as Android does for [night]. */
    private fun windowBackground(style: Int, night: Boolean): Int {
        val config = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        }
        val themed = ContextThemeWrapper(context.createConfigurationContext(config), style)
        val attributes = themed.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
        val background = attributes.getDrawable(0)!!
        attributes.recycle()
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        background.setBounds(0, 0, 4, 4)
        background.draw(Canvas(bitmap))
        return bitmap.getPixel(2, 2)
    }

    @Test
    fun theWindowIsPureBlackInTheSystemsDarkAndLightModes() {
        assertEquals(android.graphics.Color.BLACK, windowBackground(R.style.Theme_Nezh, night = true))
        assertEquals(android.graphics.Color.BLACK, windowBackground(R.style.Theme_Nezh, night = false))
    }

    @Test
    fun theLightWindowIsLight() {
        for (night in listOf(false, true)) {
            val luminance = Color(windowBackground(R.style.Theme_Nezh_Light, night)).luminance()
            assertTrue("light (night=$night): $luminance", luminance > 0.8f)
        }
    }
}
