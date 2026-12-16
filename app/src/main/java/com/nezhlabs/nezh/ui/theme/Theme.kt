package com.nezhlabs.nezh.ui.theme

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Nezh's colors for [settings] (Más › Tema; AMOLED with the default accent unless chosen otherwise). */
@Composable
fun NezhTheme(
    settings: ThemeSettings = ThemeSettings(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    // Only the colour choices: another cover placeholder keeps the same scheme.
    val colorScheme = remember(settings.appearance, settings.accentMode, settings.preset, settings.custom, context) {
        val dynamic = if (settings.accentMode == AccentMode.DEFAULT && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            dynamicScheme(context, dark = settings.appearance == Appearance.AMOLED)
        } else {
            null
        }
        nezhColorScheme(settings, dynamic)
    }
    val foreground = remember(colorScheme) { colorScheme.accentForeground() }
    MaterialTheme(colorScheme = colorScheme, typography = Typography) {
        CompositionLocalProvider(LocalAccentForeground provides foreground, content = content)
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private fun dynamicScheme(context: Context, dark: Boolean): ColorScheme =
    if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

/**
 * The colors of [settings]. [dynamic] is the system's dynamic scheme for this appearance, used by
 * the default accent where Android has one (null before Android 12): as it is in Light, with
 * AMOLED's neutrals in AMOLED. Without it the default accent is Nezh's blue. A palette or custom
 * accent is exactly the primary color in both appearances ([withAccent]).
 */
internal fun nezhColorScheme(settings: ThemeSettings, dynamic: ColorScheme?): ColorScheme {
    val dark = settings.appearance == Appearance.AMOLED
    val accent = when (settings.accentMode) {
        AccentMode.DEFAULT -> if (dynamic != null) return if (dark) dynamic.amoled() else dynamic else if (dark) DefaultBlueOnBlack else DefaultBlueOnLight
        AccentMode.PRESET -> settings.preset.hex
        AccentMode.CUSTOM -> settings.custom
    }
    return if (dark) darkColorScheme().amoled().withAccent(accent.color, dark = true) else lightColorScheme().withAccent(accent.color, dark = false)
}
