package com.nezhlabs.nezh.ui.theme

import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse

/** Provided by [NezhTheme]: [ColorScheme.accentForeground] of its scheme, computed once per theme. */
internal val LocalAccentForeground = staticCompositionLocalOf { Color.Unspecified }

/**
 * The accent for text and icons on surfaces (titles, labels, links, toggled icons); fills (the
 * seek bar, buttons, the scan ribbon) use [ColorScheme.primary], the exact accent. Outside
 * [NezhTheme] (a test's own MaterialTheme), the primary.
 */
internal val accentForeground: Color
    @Composable @ReadOnlyComposable
    get() = LocalAccentForeground.current.takeOrElse { MaterialTheme.colorScheme.primary }

// Material's components draw their text and marks in the primary: these give them the readable one.

@Composable
internal fun accentTextButtonColors(): ButtonColors = ButtonDefaults.textButtonColors(contentColor = accentForeground)

@Composable
internal fun accentRadioButtonColors(): RadioButtonColors = RadioButtonDefaults.colors(selectedColor = accentForeground)

@Composable
internal fun accentCheckboxColors(): CheckboxColors =
    CheckboxDefaults.colors(checkedColor = accentForeground, checkmarkColor = readableOn(accentForeground))

@Composable
internal fun accentOutlinedTextFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = accentForeground,
    focusedLabelColor = accentForeground,
    cursorColor = accentForeground,
)
