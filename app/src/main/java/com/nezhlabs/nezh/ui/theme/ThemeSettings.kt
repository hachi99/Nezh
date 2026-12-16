package com.nezhlabs.nezh.ui.theme

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.ui.CoverPlaceholder
import java.util.Locale

/** Más › Tema: how Nezh looks. [appearance], the accent and [coverPlaceholder] are chosen independently. */
data class ThemeSettings(
    val appearance: Appearance = Appearance.AMOLED,
    val accentMode: AccentMode = AccentMode.DEFAULT,
    /** The palette's choice, kept while another mode is in use. */
    val preset: AccentPreset = AccentPreset.PURPLE,
    /** The user's own color, kept while another mode is in use. */
    val custom: AccentHex = AccentPreset.PURPLE.hex,
    /** What a track without a cover shows; not a colour: it never changes the scheme. */
    val coverPlaceholder: CoverPlaceholder = CoverPlaceholder.NOTE,
)

/** Black (AMOLED, the default) or light. [key] is what is stored: never change it. */
enum class Appearance(val key: String) {
    AMOLED("amoled"),
    LIGHT("light"),
    ;

    companion object {
        fun of(key: String?): Appearance? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Where the accent comes from: the system's dynamic color (Android 12+, else Nezh's blue), the
 * palette, or the user's own color. [key] is what is stored: never change it.
 */
enum class AccentMode(val key: String) {
    DEFAULT("default"),
    PRESET("preset"),
    CUSTOM("custom"),
    ;

    companion object {
        fun of(key: String?): AccentMode? = entries.firstOrNull { it.key == key }
    }
}

/** The palette, in the order shown. [key] is what is stored: never change it. */
enum class AccentPreset(val key: String, val hex: AccentHex, @StringRes val label: Int) {
    PURPLE("purple", AccentHex.of(0xB69CFF), R.string.accent_purple),
    BLUE("blue", AccentHex.of(0x80B7FF), R.string.accent_blue),
    CYAN("cyan", AccentHex.of(0x65CFE0), R.string.accent_cyan),
    TURQUOISE("turquoise", AccentHex.of(0x65C9B0), R.string.accent_turquoise),
    GREEN("green", AccentHex.of(0x8BCB85), R.string.accent_green),
    LIME("lime", AccentHex.of(0xB5CB72), R.string.accent_lime),
    YELLOW("yellow", AccentHex.of(0xE9C66B), R.string.accent_yellow),
    ORANGE("orange", AccentHex.of(0xEBA36D), R.string.accent_orange),
    CORAL("coral", AccentHex.of(0xE98983), R.string.accent_coral),
    PINK("pink", AccentHex.of(0xE99AC0), R.string.accent_pink),
    LAVENDER("lavender", AccentHex.of(0xC5A9E8), R.string.accent_lavender),
    RED("red", AccentHex.of(0xE47783), R.string.accent_red),
    ;

    companion object {
        fun of(key: String?): AccentPreset? = entries.firstOrNull { it.key == key }
    }
}

/**
 * An opaque color as the user wrote it, "#RRGGBB": exactly what the accent is, in either
 * appearance. Only valid colors can exist ([of], [parse]).
 */
@JvmInline
value class AccentHex private constructor(val rgb: Int) {

    val color: Color get() = Color(0xFF000000.toInt() or rgb)

    /** "#RRGGBB", upper case. */
    override fun toString(): String = String.format(Locale.ROOT, "#%06X", rgb)

    companion object {
        /** [rgb] is 0xRRGGBB; any alpha bits are dropped. */
        fun of(rgb: Int): AccentHex = AccentHex(rgb and 0xFFFFFF)

        /**
         * "#RRGGBB" or "RRGGBB" (either case); null for anything else: empty, incomplete, too long,
         * not hexadecimal, short "#RGB" or with alpha.
         */
        fun parse(text: String): AccentHex? {
            val digits = text.removePrefix("#")
            if (digits.length != 6 || !digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            return AccentHex(digits.toInt(16))
        }
    }
}
