package com.nezhlabs.nezh.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min

/**
 * The default accent where Android has no dynamic color (before Android 12): blue. A light tone on
 * black and a darker one on light backgrounds, as dynamic color does, so text in it reads on both.
 */
internal val DefaultBlueOnBlack: AccentHex = AccentPreset.BLUE.hex
internal val DefaultBlueOnLight: AccentHex = AccentHex.of(0x2A62A4)

/**
 * AMOLED's neutrals: pure black where the screen is empty, then dark grays one step lighter per
 * level of elevation (sheets, then the bar and menus, then dialogs and fields, then dragged rows).
 * Text and outlines are neutral grays. The accent never tints a surface ([ColorScheme.surfaceTint]).
 */
internal object AmoledColors {
    val Black = Color(0xFF000000)
    val ContainerLow = Color(0xFF0B0B0B)
    val Container = Color(0xFF121212)
    val ContainerHigh = Color(0xFF1A1A1A)
    val ContainerHighest = Color(0xFF222222)
    val Bright = Color(0xFF2A2A2A)
    val OnSurface = Color(0xFFE8E8E8)
    val OnSurfaceVariant = Color(0xFFBDBDBD)
    val Outline = Color(0xFF8A8A8A)
    val OutlineVariant = Color(0xFF444444)
    val InverseSurface = Color(0xFFE8E8E8)
    val InverseOnSurface = Color(0xFF1A1A1A)
}

/** [ColorScheme] with AMOLED's neutrals; its accent colors are kept. */
internal fun ColorScheme.amoled(): ColorScheme = copy(
    background = AmoledColors.Black,
    onBackground = AmoledColors.OnSurface,
    surface = AmoledColors.Black,
    onSurface = AmoledColors.OnSurface,
    surfaceVariant = AmoledColors.ContainerHighest,
    onSurfaceVariant = AmoledColors.OnSurfaceVariant,
    surfaceTint = Color.Transparent,
    inverseSurface = AmoledColors.InverseSurface,
    inverseOnSurface = AmoledColors.InverseOnSurface,
    outline = AmoledColors.Outline,
    outlineVariant = AmoledColors.OutlineVariant,
    scrim = AmoledColors.Black,
    surfaceBright = AmoledColors.Bright,
    surfaceDim = AmoledColors.Black,
    surfaceContainerLowest = AmoledColors.Black,
    surfaceContainerLow = AmoledColors.ContainerLow,
    surfaceContainer = AmoledColors.Container,
    surfaceContainerHigh = AmoledColors.ContainerHigh,
    surfaceContainerHighest = AmoledColors.ContainerHighest,
)

/**
 * [ColorScheme] around [accent], which stays exactly the primary color: the colors on it and its
 * containers are derived for this scheme's surfaces ([dark] for AMOLED), each readable at 4.5:1.
 * Secondary and tertiary are the accent as text ([accentForeground]): Material draws text in them
 * (the navigation bar's selected label), and Nezh has one accent.
 */
internal fun ColorScheme.withAccent(accent: Color, dark: Boolean): ColorScheme {
    val onAccent = readableOn(accent)
    val container = if (dark) lerp(AmoledColors.ContainerHigh, accent, 0.35f) else lerp(Color.White, accent, 0.25f)
    val onContainer = towardContrast(accent, if (dark) Color.White else Color.Black, container, TEXT_CONTRAST)
    // The current row of a list and the bar's selected item: a quieter tint.
    val soft = if (dark) lerp(AmoledColors.ContainerHigh, accent, 0.22f) else lerp(Color.White, accent, 0.18f)
    val onSoft = towardContrast(accent, if (dark) Color.White else Color.Black, soft, TEXT_CONTRAST)
    // On the snackbar (the inverse surface): the accent, darker or lighter until it reads there.
    val inverse = towardContrast(accent, if (dark) Color.Black else Color.White, inverseSurface, LARGE_CONTRAST)
    val withAccent = copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = container,
        onPrimaryContainer = onContainer,
        inversePrimary = inverse,
        secondaryContainer = soft,
        onSecondaryContainer = onSoft,
        tertiaryContainer = container,
        onTertiaryContainer = onContainer,
        surfaceTint = if (dark) Color.Transparent else accent,
    )
    val text = withAccent.accentForeground()
    return withAccent.copy(secondary = text, onSecondary = readableOn(text), tertiary = text, onTertiary = readableOn(text))
}

/** WCAG's contrast for normal text, and for large text and icons. */
internal const val TEXT_CONTRAST = 4.5f
internal const val LARGE_CONTRAST = 3f

/** WCAG contrast ratio of two opaque colors, from 1 to 21. */
internal fun contrast(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return max(la, lb) / min(la, lb)
}

/** Black or white, whichever reads better on [background] (at least 4.58:1 for any color). */
internal fun readableOn(background: Color): Color =
    if (contrast(Color.Black, background) >= contrast(Color.White, background)) Color.Black else Color.White

/**
 * [color], moved toward [target] only as far as needed to reach [ratio] on [background]; if even
 * [target] does not, black or white, whichever reads better.
 */
internal fun towardContrast(color: Color, target: Color, background: Color, ratio: Float): Color =
    towardContrast(color, target, listOf(background), ratio) ?: readableOn(background)

/** [color], moved toward [target] only as far as needed to reach [ratio] on every one of [backgrounds]; null if even [target] does not. */
private fun towardContrast(color: Color, target: Color, backgrounds: List<Color>, ratio: Float): Color? {
    for (step in 0..STEPS) {
        val candidate = lerp(color, target, step / STEPS.toFloat())
        if (backgrounds.all { contrast(candidate, it) >= ratio }) return candidate
    }
    return null
}

/**
 * The accent where it is text or an icon over this scheme's surfaces (the page, the highest
 * container, the current row's tint): [ColorScheme.primary] itself when it reads at 4.5:1 on
 * each of them, else the closest tone toward [ColorScheme.onSurface] that does. A pale accent in
 * Light (or a dark one in AMOLED) stays the exact primary of fills; only its text and icons darken
 * (lighten) until they read.
 */
internal fun ColorScheme.accentForeground(): Color {
    val backgrounds = listOf(background, surface, surfaceContainerHighest, secondaryContainer)
    return towardContrast(primary, onSurface, backgrounds, TEXT_CONTRAST) ?: onSurface
}

private const val STEPS = 20
