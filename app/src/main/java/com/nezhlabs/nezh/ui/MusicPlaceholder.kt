package com.nezhlabs.nezh.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import com.nezhlabs.nezh.R

/**
 * The music placeholder illustrations (album-art placeholders), as delivered: VectorDrawables whose
 * accent surfaces are filled with [MusicPlaceholderAccentMarker]. Drawn only through Compose
 * ([MusicPlaceholderImage]): Compose's vector parser draws their even-odd holes on every API level,
 * while the platform's VectorDrawable ignores even-odd before API 24 (it fills the holes).
 */
internal enum class MusicPlaceholder(@DrawableRes val drawable: Int) {
    GENERIC_AUDIO(R.drawable.music_placeholder_01_generic_audio),
    PHONOGRAPH_CYLINDER(R.drawable.music_placeholder_02_phonograph_cylinder),
    VINYL_RECORD(R.drawable.music_placeholder_03_vinyl_record),
    EIGHT_TRACK(R.drawable.music_placeholder_04_eight_track),
    COMPACT_CASSETTE(R.drawable.music_placeholder_05_compact_cassette),
    MINIDISC(R.drawable.music_placeholder_06_minidisc),
    COMPACT_DISC(R.drawable.music_placeholder_07_compact_disc),
    PORTABLE_MUSIC_PLAYER(R.drawable.music_placeholder_08_portable_music_player),
    USB_1000_HITS(R.drawable.music_placeholder_09_usb_1000_hits),
}

/**
 * What a track without a cover shows (Más › Tema), in the order offered: Nezh's own music note
 * ([NOTE], the default: the look Nezh always had), then the illustrations ([illustration]) in the
 * order the formats appeared.
 * [key] is what is stored: never change it.
 */
enum class CoverPlaceholder(val key: String, @StringRes val label: Int, internal val illustration: MusicPlaceholder?) {
    NOTE("note", R.string.cover_placeholder_note, null),
    PHONOGRAPH_CYLINDER("phonograph_cylinder", R.string.cover_placeholder_phonograph_cylinder, MusicPlaceholder.PHONOGRAPH_CYLINDER),
    VINYL_RECORD("vinyl_record", R.string.cover_placeholder_vinyl_record, MusicPlaceholder.VINYL_RECORD),
    EIGHT_TRACK("eight_track", R.string.cover_placeholder_eight_track, MusicPlaceholder.EIGHT_TRACK),
    COMPACT_CASSETTE("compact_cassette", R.string.cover_placeholder_compact_cassette, MusicPlaceholder.COMPACT_CASSETTE),
    COMPACT_DISC("compact_disc", R.string.cover_placeholder_compact_disc, MusicPlaceholder.COMPACT_DISC),
    MINIDISC("minidisc", R.string.cover_placeholder_minidisc, MusicPlaceholder.MINIDISC),
    GENERIC_AUDIO("generic_audio", R.string.cover_placeholder_generic_audio, MusicPlaceholder.GENERIC_AUDIO),
    PORTABLE_MUSIC_PLAYER("portable_music_player", R.string.cover_placeholder_portable_music_player, MusicPlaceholder.PORTABLE_MUSIC_PLAYER),
    USB_1000_HITS("usb_1000_hits", R.string.cover_placeholder_usb_1000_hits, MusicPlaceholder.USB_1000_HITS),
    ;

    companion object {
        fun of(key: String?): CoverPlaceholder? = entries.firstOrNull { it.key == key }
    }
}

/** The placeholder chosen in Más › Tema, provided by PlayerScreen; the note where none is provided. */
internal val LocalCoverPlaceholder = compositionLocalOf { CoverPlaceholder.NOTE }

/**
 * The chosen placeholder ([LocalCoverPlaceholder]), [side] square, over the cover's own neutral
 * square: the note, a third of the side, in a soft neutral (as Nezh always drew it), or the whole
 * illustration in the theme's accent ([MusicPlaceholderImage]).
 */
@Composable
internal fun CoverPlaceholderImage(side: Dp) {
    when (val illustration = LocalCoverPlaceholder.current.illustration) {
        null -> Icon(
            painterResource(R.drawable.ic_music_note),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(side / 3),
        )
        else -> MusicPlaceholderImage(illustration, Modifier.size(side))
    }
}

/** The collection's accent token: the only colour that follows Nezh's accent. */
internal val MusicPlaceholderAccentMarker = Color(0xFF6F86A3)

/**
 * [placeholder] with its accent surfaces in [accent] (the theme's primary: the exact colour the
 * user chose, or the system's), every other colour, shade and outline as drawn. No content
 * description: it stands in for a cover next to the text that names the music.
 */
@Composable
internal fun MusicPlaceholderImage(
    placeholder: MusicPlaceholder,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    Image(rememberVectorPainter(rememberMusicPlaceholderVector(placeholder, accent)), contentDescription = null, modifier = modifier)
}

/**
 * The vector of [placeholder] in [accent]. Parsed once by Compose's own resource cache; recoloured
 * again only when the placeholder or the accent changes, not on every recomposition.
 */
@Composable
internal fun rememberMusicPlaceholderVector(placeholder: MusicPlaceholder, accent: Color): ImageVector {
    val base = ImageVector.vectorResource(placeholder.drawable)
    return remember(base, accent) { base.withPlaceholderAccent(accent) }
}

/**
 * A copy of this vector (ImageVector is immutable; this one is untouched) in which every fill of
 * exactly [MusicPlaceholderAccentMarker] is [accent]. Everything else is carried over as it is:
 * groups with their transforms and clips, geometry, fill type, other fills, strokes, alphas.
 */
internal fun ImageVector.withPlaceholderAccent(accent: Color): ImageVector {
    val marker = SolidColor(MusicPlaceholderAccentMarker)
    val builder = ImageVector.Builder(name, defaultWidth, defaultHeight, viewportWidth, viewportHeight, tintColor, tintBlendMode, autoMirror)
    fun copy(group: VectorGroup) {
        for (node in group) when (node) {
            is VectorGroup -> {
                builder.addGroup(node.name, node.rotation, node.pivotX, node.pivotY, node.scaleX, node.scaleY, node.translationX, node.translationY, node.clipPathData)
                copy(node)
                builder.clearGroup()
            }
            is VectorPath -> builder.addPath(
                pathData = node.pathData,
                pathFillType = node.pathFillType,
                name = node.name,
                fill = if (node.fill == marker) SolidColor(accent) else node.fill,
                fillAlpha = node.fillAlpha,
                stroke = node.stroke,
                strokeAlpha = node.strokeAlpha,
                strokeLineWidth = node.strokeLineWidth,
                strokeLineCap = node.strokeLineCap,
                strokeLineJoin = node.strokeLineJoin,
                strokeLineMiter = node.strokeLineMiter,
                trimPathStart = node.trimPathStart,
                trimPathEnd = node.trimPathEnd,
                trimPathOffset = node.trimPathOffset,
            )
        }
    }
    copy(root)
    return builder.build()
}
