package com.nezhlabs.nezh.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.ui.theme.accentTextButtonColors

/**
 * A song list's selection mode (Música, Buscar, an album, a playlist), entered explicitly with
 * «Seleccionar» so it never competes with a long press (a playlist's drag). The ids are the list's
 * own: track ids outside playlists (a list never repeats a song), entry ids in a playlist. While it
 * is on, tapping a row toggles it; nothing plays, no menu opens and nothing is dragged.
 */
@Stable
internal class SongSelection(initial: Set<String>? = null) {
    /** The ids chosen; null: not selecting. */
    var ids by mutableStateOf(initial)
        private set

    val active: Boolean get() = ids != null

    fun start() {
        ids = emptySet()
    }

    fun end() {
        ids = null
    }

    /** Unchecks everything, staying in the mode (Buscar, when the query changes). */
    fun clear() {
        if (ids != null) ids = emptySet()
    }

    fun toggle(id: String) {
        ids = ids?.let { if (id in it) it - id else it + id }
    }

    fun isSelected(id: String): Boolean = ids?.contains(id) == true

    /**
     * Forgets the chosen ids that are not among [listed] (the list's songs now): a selection brought
     * back after the Activity was recreated may name songs that have left the list since.
     */
    fun keepOnly(listed: Collection<String>) {
        val chosen = ids ?: return
        val kept = chosen.filterTo(HashSet()) { it in listed }
        if (kept.size != chosen.size) ids = kept
    }

    companion object {
        /** Saved as the ids alone (null: not selecting), so it survives the Activity's recreation. */
        val Saver: Saver<SongSelection, ArrayList<String>> = Saver(
            save = { selection -> selection.ids?.let(::ArrayList) },
            restore = { ids -> SongSelection(ids.toSet()) },
        )
    }

    /** The selected [items], in the list's order (not the order they were tapped in). */
    fun <T> chosen(items: List<T>, id: (T) -> String): List<T> {
        val selected = ids ?: return emptyList()
        return items.filter { id(it) in selected }
    }
}

@Composable
internal fun rememberSongSelection(): SongSelection = rememberSaveable(saver = SongSelection.Saver) { SongSelection() }

/**
 * While selecting, keeps [selection] within the list's [items] (null: not known yet, nothing is
 * forgotten), named by [id]: a selection restored after a recreation may name songs gone since.
 */
@Composable
internal fun <T> KeepSelectionWithin(selection: SongSelection, items: List<T>?, id: (T) -> String) {
    LaunchedEffect(selection.active, items) {
        if (selection.active && items != null) selection.keepOnly(items.mapTo(HashSet(), id))
    }
}

/** «Seleccionar»: enters the selection mode. */
@Composable
internal fun SelectButton(selection: SongSelection) {
    TextButton(colors = accentTextButtonColors(), onClick = selection::start) { Text(stringResource(R.string.action_select)) }
}

/** An action of the selection bar ([label]), offered once something is selected. */
@Composable
internal fun SelectionAction(selection: SongSelection, label: Int, onClick: () -> Unit) {
    TextButton(colors = accentTextButtonColors(), onClick = onClick, enabled = !selection.ids.isNullOrEmpty()) { Text(stringResource(label)) }
}

/**
 * The list's header while selecting: Cancel, how many are selected, and [actions] (each ends the
 * mode when done). Back ends the mode first ([backEnabled] false while Now Playing covers the list).
 */
@Composable
internal fun SelectionBar(selection: SongSelection, backEnabled: Boolean, actions: @Composable RowScope.() -> Unit) {
    BackHandler(enabled = backEnabled) { selection.end() }
    val count = selection.ids?.size ?: 0
    Row(
        modifier = Modifier.fillMaxWidth().height(SongRowHeight).padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = selection::end) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.action_cancel))
        }
        Text(
            text = pluralStringResource(R.plurals.selection_count, count, count),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}
