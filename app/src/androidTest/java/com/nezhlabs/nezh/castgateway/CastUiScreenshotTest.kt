package com.nezhlabs.nezh.castgateway

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.MainActivity
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.castspike.SpikeSupport
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import com.nezhlabs.nezh.ui.uiText
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Cast UI step 5 (theme review, Debug): screenshots for a person to look at, not pixel checks.
 * Nezh's sheet in AMOLED and Light, and the native chooser over Nezh. Saved to the app's external
 * files folder, `cast-ui/` (pulled with adb).
 */
@RunWith(AndroidJUnit4::class)
class CastUiScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "cast-ui").apply { mkdirs() }

    private fun save(name: String) {
        SystemClock.sleep(800) // the sheet's or the chooser's own opening animation ends
        val shot = instrumentation.uiAutomation.takeScreenshot()
        File(folder, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun theSheetInAmoledAndLight() {
        val connected = CastGatewayState(
            availability = CastGatewayState.Availability.READY,
            session = SessionView(SessionPhase.STARTED),
            receiverModel = "Chromecast HD",
        )
        var appearance by mutableStateOf(Appearance.AMOLED)
        compose.setContent {
            NezhTheme(ThemeSettings(appearance = appearance)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box { CastControl(connected, showPlayButton = false, openChooser = {}, stop = {}) }
                }
            }
        }
        listOf(Appearance.AMOLED, Appearance.LIGHT).forEach { a ->
            appearance = a
            compose.onNodeWithContentDescription(uiText(R.string.nezhcast_button)).performClick()
            compose.onNodeWithText(uiText(R.string.nezhcast_sheet_playing)).fetchSemanticsNode()
            save("sheet-${a.key}")
            compose.onNodeWithText(uiText(R.string.nezhcast_close)).performClick()
            compose.waitForIdle()
        }
    }

    @Test
    fun theNativeChooserOverNezh() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = instrumentation.targetContext
            context.startActivity(Intent(context, NezhCastChooserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue("chooser shown", SpikeSupport.await(10_000) { CastGateway.of(context).states.value.chooserVisible })
            save("chooser-system-${if (SpikeSupport.shell("cmd uimode night").contains("yes")) "dark" else "light"}")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertTrue("chooser gone", SpikeSupport.await(5_000) { !CastGateway.of(context).states.value.chooserVisible })
        }
    }
}
