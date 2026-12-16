package com.nezhlabs.nezh.ui

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.ui.theme.AccentHex
import com.nezhlabs.nezh.ui.theme.AccentMode
import com.nezhlabs.nezh.ui.theme.AccentPreset
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Más › Tema on disk: AMOLED and the default accent at first; each choice kept on its own. */
@RunWith(AndroidJUnit4::class)
class ThemeSettingsStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "theme-store-test"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs get() = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val file get() = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")

    @Before
    fun clear() {
        prefs.edit().clear().commit()
    }

    @After
    fun tearDown() {
        clear()
        scope.cancel()
    }

    private fun open(): ThemeSettingsStore = ThemeSettingsStore(context, scope, name).also { store ->
        runBlocking { withTimeout(5_000) { store.settings.filterNotNull().first() } }
    }

    private fun stored(): ThemeSettings = open().settings.value!!

    @Test
    fun aNewInstallationIsAmoledWithTheDefaultAccent() {
        assertEquals(ThemeSettings(appearance = Appearance.AMOLED, accentMode = AccentMode.DEFAULT), stored())
        assertTrue("nothing is written just by reading", prefs.all.isEmpty())
    }

    @Test
    fun aCustomColorIsKeptExactlyAndSurvivesOtherChoices() {
        val store = open()
        val custom = ThemeSettings(accentMode = AccentMode.CUSTOM, custom = AccentHex.of(0x3A7D45))
        store.set(custom)
        assertEquals("visible at once", custom, store.settings.value)
        assertEquals("#3A7D45", prefs.getString("accent_custom", null))
        assertEquals(custom, stored())

        // Light, then the palette, then back to Custom: the color is still exactly the same.
        store.set(custom.copy(appearance = Appearance.LIGHT))
        store.set(store.settings.value!!.copy(accentMode = AccentMode.PRESET, preset = AccentPreset.LIME))
        assertEquals(AccentHex.of(0x3A7D45), stored().custom)
        store.set(store.settings.value!!.copy(accentMode = AccentMode.CUSTOM))
        assertEquals(ThemeSettings(Appearance.LIGHT, AccentMode.CUSTOM, AccentPreset.LIME, AccentHex.of(0x3A7D45)), stored())
    }

    @Test
    fun thePaletteChoiceIsKeptWhileAnotherModeIsUsed() {
        val store = open()
        store.set(ThemeSettings(accentMode = AccentMode.PRESET, preset = AccentPreset.CORAL))
        store.set(store.settings.value!!.copy(accentMode = AccentMode.DEFAULT))
        assertEquals(AccentPreset.CORAL, stored().preset)
        assertEquals(AccentMode.DEFAULT, stored().accentMode)
    }

    @Test
    fun appearanceAndAccentAreStoredApart() {
        val store = open()
        store.set(ThemeSettings(accentMode = AccentMode.PRESET, preset = AccentPreset.TURQUOISE))
        store.set(store.settings.value!!.copy(appearance = Appearance.LIGHT))
        assertEquals(ThemeSettings(Appearance.LIGHT, AccentMode.PRESET, AccentPreset.TURQUOISE), stored())
        store.set(store.settings.value!!.copy(appearance = Appearance.AMOLED))
        assertEquals(ThemeSettings(Appearance.AMOLED, AccentMode.PRESET, AccentPreset.TURQUOISE), stored())
    }

    @Test
    fun onlyChangedValuesAreWritten() {
        val store = open()
        store.set(ThemeSettings(appearance = Appearance.LIGHT))
        assertEquals("only the appearance", setOf("appearance"), prefs.all.keys)
        store.set(ThemeSettings(appearance = Appearance.LIGHT)) // the same: nothing to write
        assertEquals(setOf("appearance"), prefs.all.keys)
    }

    @Test
    fun damagedValuesReadAsTheDefaults() {
        prefs.edit()
            .putString("appearance", "sepia")
            .putString("accent_mode", "")
            .putInt("accent_preset", 3)
            .putString("accent_custom", "#B69CF")
            .commit()
        assertEquals(ThemeSettings(), stored())
        prefs.edit().clear().putString("accent_mode", "custom").putString("accent_custom", "#ZZZZZZ").commit()
        assertEquals(ThemeSettings(accentMode = AccentMode.CUSTOM), stored())
    }

    @Test
    fun theCoverPlaceholderIsTheNoteAtFirstAndIsKeptOnItsOwn() {
        assertEquals(CoverPlaceholder.NOTE, stored().coverPlaceholder)
        val store = open()
        val accented = ThemeSettings(appearance = Appearance.LIGHT, accentMode = AccentMode.CUSTOM, custom = AccentHex.of(0x3A7D45))
        store.set(accented)
        store.set(accented.copy(coverPlaceholder = CoverPlaceholder.MINIDISC))
        assertEquals("only its key is written", "minidisc", prefs.getString("cover_placeholder", null))
        assertEquals(accented.copy(coverPlaceholder = CoverPlaceholder.MINIDISC), stored())
        // Changing the accent or the appearance keeps the placeholder.
        store.set(store.settings.value!!.copy(accentMode = AccentMode.PRESET, appearance = Appearance.AMOLED))
        assertEquals(CoverPlaceholder.MINIDISC, stored().coverPlaceholder)
    }

    @Test
    fun anUnknownCoverPlaceholderReadsAsTheNote() {
        prefs.edit().putString("cover_placeholder", "gramophone").putString("appearance", "light").commit()
        assertEquals(ThemeSettings(appearance = Appearance.LIGHT, coverPlaceholder = CoverPlaceholder.NOTE), stored())
        prefs.edit().putInt("cover_placeholder", 4).commit()
        assertEquals(CoverPlaceholder.NOTE, stored().coverPlaceholder)
    }

    /** The next process reads the file: read here from the XML itself, not the in-memory cache. */
    @Test
    fun theChoiceReachesTheFileOnDisk() {
        open().set(ThemeSettings(appearance = Appearance.LIGHT, accentMode = AccentMode.CUSTOM, custom = AccentHex.of(0x0A0B0C), coverPlaceholder = CoverPlaceholder.USB_1000_HITS))
        fun read(): String = try { file.readText() } catch (_: java.io.FileNotFoundException) { "" }
        val expected = listOf("""name="appearance">light<""", """name="accent_mode">custom<""", """name="accent_custom">#0A0B0C<""", """name="cover_placeholder">usb_1000_hits<""")
        val deadline = System.currentTimeMillis() + 5_000
        while (!expected.all { read().contains(it) } && System.currentTimeMillis() < deadline) Thread.sleep(20)
        expected.forEach { assertTrue(it, read().contains(it)) }
    }
}
