package com.nezhlabs.nezh.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.nezhlabs.nezh.ui.theme.AccentHex
import com.nezhlabs.nezh.ui.theme.AccentMode
import com.nezhlabs.nezh.ui.theme.AccentPreset
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Más › Tema, kept in SharedPreferences as [SearchSettingsStore] keeps its setting: read once on
 * a background thread; a change updates [settings] at once and reaches the disk asynchronously,
 * only the values that changed. Appearance, accent mode, palette color, custom color and cover
 * placeholder are stored apart: each survives changes to the others. Missing or damaged values read
 * as the defaults ([ThemeSettings]: AMOLED, default accent, the note), so earlier installations
 * start there too.
 */
class ThemeSettingsStore(context: Context, scope: CoroutineScope, prefsName: String = PREFS_NAME) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences by lazy { appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE) }
    private val current = MutableStateFlow<ThemeSettings?>(null)

    /** The theme chosen; null until the stored one has been read. */
    val settings: StateFlow<ThemeSettings?> = current.asStateFlow()

    init {
        scope.launch {
            val stored = withContext(Dispatchers.IO) { read(prefs) }
            current.update { it ?: stored }
        }
    }

    fun set(new: ThemeSettings) {
        val old = current.value
        if (new == old) return
        current.value = new
        prefs.edit {
            if (old?.appearance != new.appearance) putString(KEY_APPEARANCE, new.appearance.key)
            if (old?.accentMode != new.accentMode) putString(KEY_ACCENT_MODE, new.accentMode.key)
            if (old?.preset != new.preset) putString(KEY_PRESET, new.preset.key)
            if (old?.custom != new.custom) putString(KEY_CUSTOM, new.custom.toString())
            if (old?.coverPlaceholder != new.coverPlaceholder) putString(KEY_COVER_PLACEHOLDER, new.coverPlaceholder.key)
        }
    }

    private companion object {
        const val PREFS_NAME = "theme"
        const val KEY_APPEARANCE = "appearance"
        const val KEY_ACCENT_MODE = "accent_mode"
        const val KEY_PRESET = "accent_preset"
        const val KEY_CUSTOM = "accent_custom"
        const val KEY_COVER_PLACEHOLDER = "cover_placeholder"

        fun read(prefs: SharedPreferences): ThemeSettings {
            val defaults = ThemeSettings()
            // A value of another type (never written by Nezh) reads as missing.
            fun string(key: String): String? = try {
                prefs.getString(key, null)
            } catch (e: ClassCastException) {
                null
            }
            return ThemeSettings(
                appearance = Appearance.of(string(KEY_APPEARANCE)) ?: defaults.appearance,
                accentMode = AccentMode.of(string(KEY_ACCENT_MODE)) ?: defaults.accentMode,
                preset = AccentPreset.of(string(KEY_PRESET)) ?: defaults.preset,
                custom = string(KEY_CUSTOM)?.let(AccentHex::parse) ?: defaults.custom,
                coverPlaceholder = CoverPlaceholder.of(string(KEY_COVER_PLACEHOLDER)) ?: defaults.coverPlaceholder,
            )
        }
    }
}
