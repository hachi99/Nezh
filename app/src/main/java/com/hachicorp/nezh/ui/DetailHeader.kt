package com.hachicorp.nezh.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max

/** Smallest and largest side of [DetailHeader]'s cover, and its share of the width. */
internal val DetailCoverMin = 112.dp
internal val DetailCoverMax = 160.dp
private const val DETAIL_COVER_SHARE = 0.35f

/** The side of [DetailHeader]'s cover for a header [width] wide: 35 % of it, from 112 to 160 dp. */
internal fun detailCoverSide(width: Dp): Dp = (width * DETAIL_COVER_SHARE).coerceIn(DetailCoverMin, DetailCoverMax)

/** A tap on one of [DetailHeader]'s texts that edits it; [label] is what TalkBack says it does. */
internal class HeaderEdit(val label: String, val onClick: () -> Unit)

/** [this] tapped as [edit] says, if any (null: read only). */
private fun Modifier.editable(edit: HeaderEdit?): Modifier =
    if (edit == null) this else clickable(onClickLabel = edit.label, role = Role.Button, onClick = edit.onClick)

/** The header's padding above and below its content, and the space between its texts. */
private val HeaderPadding = 12.dp
private val TextGap = 4.dp

/** The smallest height of an editable text's tap area. */
private val MinTapHeight = 48.dp

/**
 * The identity block at the top of an album's or a playlist's page: a square [cover] at the left
 * (its side comes from [detailCoverSide]) and, at its right, the [title] (bold, 20 sp, up to two
 * lines), the [secondary] text (up to three lines) and the [metadata] (13 sp, secondary colour).
 * Missing texts take no room. Layout only: each page passes its own data and cover. It is the first
 * item of the page's list, so it scrolls with the songs; the page's bar (Back, actions) stays above.
 *
 * Read only unless the page edits a text by tapping it: [editTitle], [editSecondary]. An editable
 * [secondary] that is missing shows [secondaryHint] instead, subtle; read only, it takes no room.
 * An editable text's tap area is at least 48 dp tall, without moving anything ([IdentityTexts]).
 */
@Composable
internal fun DetailHeader(
    title: String,
    secondary: String?,
    metadata: String?,
    modifier: Modifier = Modifier,
    editTitle: HeaderEdit? = null,
    editSecondary: HeaderEdit? = null,
    secondaryHint: String? = null,
    cover: @Composable (side: Dp) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val side = detailCoverSide(maxWidth)
        Row(Modifier.padding(horizontal = 16.dp)) {
            Box(Modifier.padding(vertical = HeaderPadding)) { cover(side) }
            val shown = secondary ?: secondaryHint?.takeIf { editSecondary != null }
            IdentityTexts(
                titleTapHeight = if (editTitle != null) MinTapHeight else 0.dp,
                secondaryTapHeight = if (editSecondary != null) MinTapHeight else 0.dp,
                modifier = Modifier.weight(1f).padding(start = 16.dp),
                // The header's top padding is part of the title's tap area.
                title = {
                    Box(Modifier.editable(editTitle).padding(top = HeaderPadding)) {
                        Text(
                            text = title,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                },
                secondary = {
                    if (shown != null) {
                        Box(Modifier.editable(editSecondary)) {
                            Text(
                                text = shown,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (secondary == null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                metadata = {
                    if (metadata != null) {
                        Text(
                            text = metadata,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        }
    }
}

/**
 * [title] (its top padding included), [secondary] and [metadata] stacked as a Column would, with
 * [TextGap] between them and [HeaderPadding] below: each text stays where its natural height puts
 * it. Only the tap areas grow, to [titleTapHeight] and [secondaryTapHeight], over what lies below:
 * - the title's, over the top of the secondary text's line; it is placed last (on top), so that
 *   strip is the title's;
 * - the secondary text's, by as much more as the title took from it, over the metadata (which is
 *   not tappable) and the space under it.
 * Read only (both heights 0), it is exactly a Column.
 */
@Composable
private fun IdentityTexts(
    titleTapHeight: Dp,
    secondaryTapHeight: Dp,
    modifier: Modifier,
    title: @Composable () -> Unit,
    secondary: @Composable () -> Unit,
    metadata: @Composable () -> Unit,
) {
    Layout(contents = listOf(title, secondary, metadata), modifier = modifier) { (titles, secondaries, metadatas), constraints ->
        val width = constraints.maxWidth
        val gap = TextGap.roundToPx()
        fun Measurable.measured(minHeight: Int) = measure(Constraints(minWidth = width, maxWidth = width, minHeight = minHeight))

        val titleArea = titles.single().measured(minHeight = titleTapHeight.roundToPx())
        var bottom = titles.single().minIntrinsicHeight(width)

        val secondaryY = bottom + gap
        val secondaryArea = secondaries.singleOrNull()?.let {
            bottom = secondaryY + it.minIntrinsicHeight(width)
            val takenByTitle = max(0, titleArea.height - secondaryY)
            it.measured(minHeight = if (secondaryTapHeight > 0.dp) secondaryTapHeight.roundToPx() + takenByTitle else 0)
        }

        val metadataY = bottom + gap
        val metadataText = metadatas.singleOrNull()?.measured(minHeight = 0)
        if (metadataText != null) bottom = metadataY + metadataText.height

        val height = maxOf(bottom + HeaderPadding.roundToPx(), titleArea.height, secondaryArea?.let { secondaryY + it.height } ?: 0)
        layout(width, height) {
            metadataText?.place(0, metadataY)
            secondaryArea?.place(0, secondaryY)
            titleArea.place(0, 0)
        }
    }
}
