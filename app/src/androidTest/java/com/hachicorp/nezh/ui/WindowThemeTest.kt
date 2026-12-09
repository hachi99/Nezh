package com.hachicorp.nezh.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hachicorp.nezh.R
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The window shown before Compose draws (the starting window and the window's background) follows
 * the system's dark mode: dark in the dark theme, light as before in the light one.
 */
@RunWith(AndroidJUnit4::class)
class WindowThemeTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The luminance of Theme.Nezh's window background, resolved as Android does for [night]. */
    private fun windowBackgroundLuminance(night: Boolean): Float {
        val config = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        }
        val themed = ContextThemeWrapper(context.createConfigurationContext(config), R.style.Theme_Nezh)
        val attributes = themed.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
        val background = attributes.getDrawable(0)!!
        attributes.recycle()
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        background.setBounds(0, 0, 4, 4)
        background.draw(Canvas(bitmap))
        return Color(bitmap.getPixel(2, 2)).luminance()
    }

    @Test
    fun inTheDarkThemeTheWindowIsDark() {
        val luminance = windowBackgroundLuminance(night = true)
        assertTrue("dark: $luminance", luminance < 0.1f)
    }

    @Test
    fun inTheLightThemeTheWindowStaysLight() {
        val luminance = windowBackgroundLuminance(night = false)
        assertTrue("light: $luminance", luminance > 0.8f)
    }
}
