package com.nezhlabs.nezh.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.ui.theme.AccentHex
import com.nezhlabs.nezh.ui.theme.AccentMode
import com.nezhlabs.nezh.ui.theme.AccentPreset
import com.nezhlabs.nezh.ui.theme.Appearance
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import com.nezhlabs.nezh.ui.theme.readableOn
import kotlin.math.roundToInt
import com.nezhlabs.nezh.ui.theme.accentOutlinedTextFieldColors
import com.nezhlabs.nezh.ui.theme.accentRadioButtonColors

/**
 * Más › Tema: the appearance (AMOLED or Light), then the accent (Default, the palette, or a custom
 * color), then what songs without a cover show (CoverPlaceholder). Each choice goes to [onChange]
 * at once, the rest of [settings] unchanged; the palette's and the custom color are kept while
 * another mode is used. A custom color applies with «Aplicar».
 */
@Composable
internal fun ThemeScreen(
    settings: ThemeSettings,
    onChange: (ThemeSettings) -> Unit,
    modifier: Modifier = Modifier,
    dynamicColorAvailable: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
) {
    Column(modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        SectionHeader(stringResource(R.string.theme_appearance))
        Column(Modifier.selectableGroup()) {
            ChoiceRow(stringResource(R.string.theme_amoled), stringResource(R.string.theme_amoled_summary), settings.appearance == Appearance.AMOLED) {
                onChange(settings.copy(appearance = Appearance.AMOLED))
            }
            ChoiceRow(stringResource(R.string.theme_light), null, settings.appearance == Appearance.LIGHT) {
                onChange(settings.copy(appearance = Appearance.LIGHT))
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        SectionHeader(stringResource(R.string.theme_accent))
        Column(Modifier.selectableGroup()) {
            ChoiceRow(
                stringResource(R.string.accent_default),
                stringResource(if (dynamicColorAvailable) R.string.accent_default_dynamic else R.string.accent_blue),
                settings.accentMode == AccentMode.DEFAULT,
            ) { onChange(settings.copy(accentMode = AccentMode.DEFAULT)) }
            ChoiceRow(stringResource(R.string.accent_palette), stringResource(settings.preset.label), settings.accentMode == AccentMode.PRESET) {
                onChange(settings.copy(accentMode = AccentMode.PRESET))
            }
            ChoiceRow(stringResource(R.string.accent_custom), settings.custom.toString(), settings.accentMode == AccentMode.CUSTOM) {
                onChange(settings.copy(accentMode = AccentMode.CUSTOM))
            }
        }
        when (settings.accentMode) {
            AccentMode.PRESET -> PresetSwatches(settings.preset) { onChange(settings.copy(preset = it)) }
            AccentMode.CUSTOM -> CustomColorPicker(settings.custom) { onChange(settings.copy(custom = it)) }
            AccentMode.DEFAULT -> {}
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        // Names only, on purpose: the chosen one is seen in Now Playing and the song lists.
        SectionHeader(stringResource(R.string.cover_placeholder_title))
        Column(Modifier.selectableGroup()) {
            for (placeholder in CoverPlaceholder.entries) {
                ChoiceRow(stringResource(placeholder.label), null, settings.coverPlaceholder == placeholder) {
                    onChange(settings.copy(coverPlaceholder = placeholder))
                }
            }
        }
    }
}

/** One option of a group: a radio button, its label and an optional second line; 56 dp or taller. */
@Composable
private fun ChoiceRow(label: String, supporting: String?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RadioButton(colors = accentRadioButtonColors(), selected = selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** The palette: one round swatch per color, named for accessibility; the chosen one ringed and checked. */
@Composable
private fun PresetSwatches(selected: AccentPreset, onSelect: (AccentPreset) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for (preset in AccentPreset.entries) {
            val name = stringResource(preset.label)
            val isSelected = preset == selected
            Box(
                modifier = Modifier
                    .size(SwatchSize)
                    .clip(CircleShape)
                    .selectable(selected = isSelected, role = Role.RadioButton) { onSelect(preset) }
                    .semantics { contentDescription = name }
                    .then(if (isSelected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                    .padding(if (isSelected) 6.dp else 0.dp)
                    .background(preset.hex.color, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = readableOn(preset.hex.color))
            }
        }
    }
}

private val SwatchSize = 48.dp

/**
 * A custom color: saturation and brightness on a square, hue on a bar, or the exact HEX typed; a
 * preview, and «Aplicar» to use it. What is typed is kept exactly (the square and the bar only
 * follow it); a drag makes a new color. Invalid or incomplete text cannot be applied.
 */
@Composable
private fun CustomColorPicker(saved: AccentHex, onApply: (AccentHex) -> Unit) {
    // Restarts from the saved color whenever it changes (after «Aplicar»).
    var draft by rememberSaveable(saved) { mutableIntStateOf(saved.rgb) }
    val start = rgbToHsv(saved.rgb)
    var hue by rememberSaveable(saved) { mutableFloatStateOf(start[0]) }
    var saturation by rememberSaveable(saved) { mutableFloatStateOf(start[1]) }
    var value by rememberSaveable(saved) { mutableFloatStateOf(start[2]) }
    var text by rememberSaveable(saved) { mutableStateOf(saved.toString()) }

    fun picked() {
        draft = hsvToRgb(hue, saturation, value)
        text = AccentHex.of(draft).toString()
    }

    val typed = AccentHex.parse(text)
    val canApply = typed != null && typed.rgb != saved.rgb
    val apply = { if (typed != null) onApply(typed) }
    val draftColor = AccentHex.of(draft).color

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SaturationValuePanel(hue, saturation, value) { s, v ->
            saturation = s
            value = v
            picked()
        }
        HueBar(hue) {
            hue = it
            picked()
        }
        val preview = stringResource(R.string.custom_color_preview, AccentHex.of(draft).toString())
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(
                Modifier
                    .size(SwatchSize)
                    .semantics { contentDescription = preview }
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    .padding(2.dp)
                    .background(draftColor, CircleShape),
            )
            OutlinedTextField(
                colors = accentOutlinedTextFieldColors(),
                value = text,
                onValueChange = { input ->
                    val cleaned = input.uppercase().filter { it == '#' || it in '0'..'9' || it in 'A'..'F' }.take(MAX_HEX_TEXT)
                    text = cleaned
                    AccentHex.parse(cleaned)?.let { exact ->
                        draft = exact.rgb
                        val hsv = rgbToHsv(exact.rgb)
                        // A gray has no hue: the bar stays where it was.
                        if (hsv[1] > 0f && hsv[2] > 0f) hue = hsv[0]
                        saturation = hsv[1]
                        value = hsv[2]
                    }
                },
                label = { Text(stringResource(R.string.custom_color_hex)) },
                isError = typed == null,
                supportingText = if (typed == null) ({ Text(stringResource(R.string.custom_color_invalid)) }) else null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (canApply) apply() }),
                modifier = Modifier.weight(1f),
            )
        }
        Button(onClick = apply, enabled = canApply, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.action_apply))
        }
    }
}

/** "#RRGGBB" is 7 characters. */
private const val MAX_HEX_TEXT = 7

/** Saturation (left to right) and brightness (bottom to top) of [hue]; a ring marks the choice. */
@Composable
private fun SaturationValuePanel(hue: Float, saturation: Float, value: Float, onPick: (Float, Float) -> Unit) {
    val pick by rememberUpdatedState(onPick)
    val description = stringResource(R.string.custom_color_saturation_value)
    Box(
        Modifier
            .fillMaxWidth()
            .height(176.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue, 1f, 1f))))
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                trackFinger { p ->
                    pick((p.x / size.width).coerceIn(0f, 1f), 1f - (p.y / size.height).coerceIn(0f, 1f))
                }
            }
            .drawWithContent {
                drawContent()
                val center = Offset(saturation * size.width, (1f - value) * size.height)
                drawCircle(Color.Black, radius = 9.dp.toPx(), center = center, style = Stroke(4.dp.toPx()))
                drawCircle(Color.White, radius = 9.dp.toPx(), center = center, style = Stroke(2.dp.toPx()))
            },
    )
}

/** Hue from 0° to 360°; a ring marks the choice. TalkBack can set it (ProgressBarRangeInfo). */
@Composable
private fun HueBar(hue: Float, onHue: (Float) -> Unit) {
    val set by rememberUpdatedState(onHue)
    val description = stringResource(R.string.custom_color_hue)
    Box(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.horizontalGradient(HueStops))
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(hue, 0f..360f)
                setProgress { target -> set(target.coerceIn(0f, 360f)); true }
            }
            .pointerInput(Unit) { trackFinger { p -> set(360f * (p.x / size.width).coerceIn(0f, 1f)) } }
            .drawWithContent {
                drawContent()
                val center = Offset(hue / 360f * size.width, size.height / 2f)
                drawCircle(Color.Black, radius = 11.dp.toPx(), center = center, style = Stroke(4.dp.toPx()))
                drawCircle(Color.White, radius = 11.dp.toPx(), center = center, style = Stroke(2.dp.toPx()))
            },
    )
}

private val HueStops = (0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }

/** Each touch and its drag, every position to [onPosition]; consumed, so the page does not scroll meanwhile. */
private suspend fun PointerInputScope.trackFinger(onPosition: (Offset) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        onPosition(down.position)
        drag(down.id) { change ->
            change.consume()
            onPosition(change.position)
        }
    }
}

/** 0xRRGGBB of hue [h] (0..360), saturation [s] and value [v] (0..1). */
internal fun hsvToRgb(h: Float, s: Float, v: Float): Int {
    val hue = ((h % 360f) + 360f) % 360f / 60f
    val c = v * s
    val x = c * (1f - kotlin.math.abs(hue % 2f - 1f))
    val (r, g, b) = when (hue.toInt()) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = v - c
    fun channel(f: Float) = ((f + m) * 255f).roundToInt().coerceIn(0, 255)
    return (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}

/** Hue (0..360), saturation and value (0..1) of 0xRRGGBB. A gray has hue 0. */
internal fun rgbToHsv(rgb: Int): FloatArray {
    val r = (rgb shr 16 and 0xFF) / 255f
    val g = (rgb shr 8 and 0xFF) / 255f
    val b = (rgb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val delta = max - minOf(r, g, b)
    val hue = when {
        delta == 0f -> 0f
        max == r -> 60f * (((g - b) / delta) % 6f)
        max == g -> 60f * ((b - r) / delta + 2f)
        else -> 60f * ((r - g) / delta + 4f)
    }.let { if (it < 0f) it + 360f else it }
    return floatArrayOf(hue, if (max == 0f) 0f else delta / max, max)
}
