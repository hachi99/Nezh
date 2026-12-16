package com.nezhlabs.nezh.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nezhlabs.nezh.R
import java.io.Serializable

/**
 * What fills the content area. A section opened from the bar, or a page opened from Más: those
 * keep Más selected in the bar, and Back returns to Más.
 */
internal sealed interface Destination : Serializable {
    data class InBar(val section: Section) : Destination
    data class FromMore(val page: MorePage) : Destination

    /** The bar item shown as selected. */
    val barSection: Section get() = if (this is InBar) section else Section.MORE

    /** The section the user is in, as remembered for the next start. */
    val visited: Section get() = when (this) {
        is InBar -> section
        is FromMore -> (page as? MorePage.HiddenSection)?.section ?: Section.MORE
    }

    /** Key of the saved state of what is shown (scroll positions and the like). */
    val stateKey: String get() = when (this) {
        is InBar -> section.key
        is FromMore -> page.stateKey
    }
}

/** The pages Más leads to. */
internal sealed interface MorePage : Serializable {
    /** A section hidden from the bar, opened without changing its visibility. */
    data class HiddenSection(val section: Section) : MorePage
    data object EditSections : MorePage
    data object Theme : MorePage
    data object Folders : MorePage
    data object Updates : MorePage
    data object Licenses : MorePage

    val stateKey: String get() = when (this) {
        is HiddenSection -> section.key
        EditSections -> "edit-sections"
        Theme -> "theme"
        Folders -> "folders"
        Updates -> "updates"
        Licenses -> "licenses"
    }
}

// --- Bottom bar ---------------------------------------------------------------------------------

/** Smallest size a bar label shrinks to (scaled by the user's font size, like any sp). */
private val MinLabelSize = 10.sp

/** Space between the bar's items (Material's navigation bar uses the same). */
private val BarItemSpacing = 8.dp

/** Room around a label inside its item. */
private val LabelMargin = 4.dp

/** Narrowest an item may be and still be easy to touch. */
private val MinTouchSize = 48.dp

/**
 * The sections in [sections], in that order, each with its icon and its whole label: labels never
 * wrap, get cut or disappear. They shrink a little when space is short; when even the smallest
 * size does not fit (a narrow screen, or large text), or the items would be narrower than a
 * comfortable touch, each item keeps the width it needs and the bar scrolls sideways instead.
 */
@Composable
internal fun SectionBar(sections: List<Section>, selected: Section, onSelect: (Section) -> Unit, modifier: Modifier = Modifier) {
    val labels = sections.map { stringResource(it.label) }
    val measurer = rememberTextMeasurer()
    val smallest = MaterialTheme.typography.labelMedium.copy(fontSize = MinLabelSize)
    val density = LocalDensity.current
    // Narrowest item that shows every label whole at the smallest size (measured again only when
    // the labels or the text size change).
    val itemWidth = remember(labels, smallest, density) {
        val widest = labels.maxOf { measurer.measure(it, smallest, maxLines = 1, softWrap = false, density = density).size.width }
        maxOf(with(density) { widest.toDp() } + LabelMargin * 2, MinTouchSize)
    }
    BoxWithConstraints(modifier = modifier) {
        val fits = (maxWidth - BarItemSpacing * (sections.size - 1)) / sections.size >= itemWidth

        @Composable
        fun RowScope.Item(section: Section, label: String) = NavigationBarItem(
            selected = section == selected,
            onClick = { onSelect(section) },
            icon = { Icon(painterResource(section.icon), contentDescription = null) },
            label = { BarLabel(label) },
            alwaysShowLabel = true,
        )

        // The window insets are already applied by the Scaffold around the whole screen.
        NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
            if (fits) {
                sections.forEachIndexed { i, section -> Item(section, labels[i]) }
            } else {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(BarItemSpacing),
                ) {
                    sections.forEachIndexed { i, section -> Row(Modifier.width(itemWidth)) { Item(section, labels[i]) } }
                }
            }
        }
    }
}

/** The rail's width (Material's navigation rail). */
private val RailWidth = 80.dp

/** Narrowest the content may be beside the rail: a phone's width in portrait. */
private val RailMinContentWidth = 360.dp

/**
 * Whether the sections go in a rail at the left ([SectionRail]) instead of the bar at the bottom:
 * in an area wider than tall (height is what is short) that, without the rail, still leaves the
 * content [RailMinContentWidth]. A narrow window keeps the bar.
 */
internal fun useNavigationRail(width: Dp, height: Dp): Boolean = width > height && width - RailWidth >= RailMinContentWidth

/**
 * The bar's sections in a rail at the left: the same [sections], order, icons, whole labels and
 * selection as [SectionBar], for areas where height is short ([useNavigationRail]). When they do
 * not fit the height, the rail scrolls, as the bar does sideways.
 */
@Composable
internal fun SectionRail(sections: List<Section>, selected: Section, onSelect: (Section) -> Unit, modifier: Modifier = Modifier) {
    val labels = sections.map { stringResource(it.label) }
    // The window insets are already applied by the Scaffold around the whole screen; the bar's
    // colour, so both look the same.
    NavigationRail(modifier = modifier, containerColor = NavigationBarDefaults.containerColor, windowInsets = WindowInsets(0, 0, 0, 0)) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            sections.forEachIndexed { i, section ->
                NavigationRailItem(
                    selected = section == selected,
                    onClick = { onSelect(section) },
                    icon = { Icon(painterResource(section.icon), contentDescription = null) },
                    label = { BarLabel(labels[i]) },
                    alwaysShowLabel = true,
                )
            }
        }
    }
}

@Composable
private fun BarLabel(text: String) {
    val style = LocalTextStyle.current
    val color = LocalContentColor.current
    BasicText(
        text = text,
        style = style.copy(color = color, textAlign = TextAlign.Center),
        maxLines = 1,
        softWrap = false,
        autoSize = TextAutoSize.StepBased(minFontSize = MinLabelSize, maxFontSize = style.fontSize, stepSize = 0.5.sp),
    )
}

// --- Más ----------------------------------------------------------------------------------------

/**
 * Más: the hidden sections (only when there are some), then Editar secciones, Tema, Carpetas,
 * Buscar actualizaciones and Licencias.
 */
@Composable
internal fun MoreScreen(layout: SectionLayout, onOpen: (MorePage) -> Unit, modifier: Modifier = Modifier) {
    LazyColumn(modifier = modifier) {
        val hidden = layout.hiddenInOrder
        if (hidden.isNotEmpty()) {
            item(key = "hidden-header") { SectionHeader(stringResource(R.string.more_hidden_sections)) }
            items(hidden, key = { it.key }) { section ->
                MoreRow(section.icon, stringResource(section.label)) { onOpen(MorePage.HiddenSection(section)) }
            }
            item(key = "divider") { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
        }
        item(key = "edit") { MoreRow(R.drawable.ic_edit, stringResource(R.string.more_edit_sections)) { onOpen(MorePage.EditSections) } }
        item(key = "theme") { MoreRow(R.drawable.ic_palette, stringResource(R.string.more_theme)) { onOpen(MorePage.Theme) } }
        item(key = "folders") { MoreRow(R.drawable.ic_folder, stringResource(R.string.more_music_folders)) { onOpen(MorePage.Folders) } }
        item(key = "updates") { MoreRow(R.drawable.ic_system_update, stringResource(R.string.more_check_updates)) { onOpen(MorePage.Updates) } }
        item(key = "licenses") { MoreRow(R.drawable.ic_info, stringResource(R.string.licenses_title)) { onOpen(MorePage.Licenses) } }
    }
}

@Composable
private fun MoreRow(icon: Int, label: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { Icon(painterResource(icon), contentDescription = null) },
        trailingContent = { Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null) },
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
    )
}

// --- Editar secciones ---------------------------------------------------------------------------

private val EditRowHeight = 56.dp

/** A row being dragged: its position in the order when the drag began, and how far it moved. */
private class SectionDrag(val from: Int) {
    var dy by mutableFloatStateOf(0f)
}

/**
 * The six sections in their order. Each normal section has a switch for the bar; Más is always
 * visible. A long press and drag moves any of them (Más included); "Subir" / "Bajar" do the same
 * for accessibility services. Every change goes to [onChange] at once.
 */
@Composable
internal fun EditSectionsScreen(layout: SectionLayout, onChange: (SectionLayout) -> Unit, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(layout)
    val change by rememberUpdatedState(onChange)
    val rowPx = with(LocalDensity.current) { EditRowHeight.toPx() }
    val haptics = LocalHapticFeedback.current
    val last = layout.order.lastIndex
    var drag by remember { mutableStateOf<SectionDrag?>(null) }

    fun target(d: SectionDrag) = dragTarget(d.from, d.dy, rowPx, firstUpcoming = 0, size = last + 1)

    Column(modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState(), enabled = drag == null)) {
        Text(
            text = stringResource(R.string.edit_sections_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        Column(
            modifier = Modifier.pointerInput(rowPx) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        drag = SectionDrag((offset.y / rowPx).toInt().coerceIn(0, current.order.lastIndex))
                    },
                    onDrag = { pointer, amount ->
                        drag?.let {
                            pointer.consume()
                            it.dy += amount.y
                        }
                    },
                    onDragEnd = {
                        drag?.let { d -> target(d).let { to -> if (to != d.from) change(current.moved(d.from, to)) } }
                        drag = null
                    },
                    onDragCancel = { drag = null },
                )
            },
        ) {
            for (slot in 0..last) {
                val d = drag
                val source = if (d == null) slot else dragSourceAt(slot, d.from, target(d))
                val section = layout.order[source]
                val held = d?.takeIf { it.from == source }
                SectionEditRow(
                    section = section,
                    visible = layout.isVisible(section),
                    // Not while dragging: a long press that did not move must not also switch the row.
                    onVisibleChange = { visible -> if (drag == null) change(current.withVisible(section, visible)) },
                    onMoveUp = if (slot > 0) ({ change(current.moved(slot, slot - 1)) }) else null,
                    onMoveDown = if (slot < last) ({ change(current.moved(slot, slot + 1)) }) else null,
                    dragged = held != null,
                    modifier = if (held != null) {
                        Modifier.zIndex(1f).graphicsLayer { translationY = held.dy - (target(held) - held.from) * rowPx }
                    } else {
                        Modifier
                    },
                )
            }
        }
    }
}

@Composable
private fun SectionEditRow(
    section: Section,
    visible: Boolean,
    onVisibleChange: (Boolean) -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    dragged: Boolean,
    modifier: Modifier = Modifier,
) {
    val moveUp = stringResource(R.string.action_move_up)
    val moveDown = stringResource(R.string.action_move_down)
    val name = stringResource(section.label)
    val state = stringResource(if (visible) R.string.section_shown else R.string.section_hidden)
    val toggle = if (section.canHide) {
        Modifier.toggleable(value = visible, role = Role.Switch, onValueChange = onVisibleChange)
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(EditRowHeight)
            .background(if (dragged) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surface)
            .then(toggle)
            .semantics(mergeDescendants = true) {
                if (section.canHide) stateDescription = state
                customActions = listOfNotNull(
                    onMoveUp?.let { CustomAccessibilityAction(moveUp) { it(); true } },
                    onMoveDown?.let { CustomAccessibilityAction(moveDown) { it(); true } },
                )
            }
            .padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A hint only: the drag starts with a long press anywhere on the row.
        Box(modifier = Modifier.size(48.dp).padding(12.dp)) {
            Icon(painterResource(R.drawable.ic_drag_handle), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(painterResource(section.icon), contentDescription = null)
        Spacer(Modifier.width(16.dp))
        Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (section.canHide) {
            Switch(checked = visible, onCheckedChange = null)
        } else {
            Text(
                text = stringResource(R.string.section_always_visible),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
