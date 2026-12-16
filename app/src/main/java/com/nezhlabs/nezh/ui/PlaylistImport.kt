package com.nezhlabs.nezh.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.playlist.imports.ImportPreview
import com.nezhlabs.nezh.library.playlist.imports.ImportStep
import com.nezhlabs.nezh.library.playlist.imports.LibraryMatch
import com.nezhlabs.nezh.library.playlist.imports.PlaylistImporter
import com.nezhlabs.nezh.library.playlist.imports.ReportItem
import com.nezhlabs.nezh.library.playlist.imports.placeOf
import com.nezhlabs.nezh.library.playlist.imports.reasonText
import com.nezhlabs.nezh.ui.theme.accentCheckboxColors
import com.nezhlabs.nezh.ui.theme.accentOutlinedTextFieldColors
import com.nezhlabs.nezh.ui.theme.accentRadioButtonColors
import com.nezhlabs.nezh.ui.theme.accentTextButtonColors

// «Importar playlist»: the screens of an import whose state lives in PlaylistImporter (app-wide), so a
// rotation shows the same progress or preview again and a playlist created meanwhile is still opened.

/**
 * The import's pickers and dialogs for the Playlists section; returns what «Importar playlist» does.
 * - The file is chosen with the system document picker (no storage permission); its extension and
 *   contents are checked by the importer.
 * - A playlist just created is opened with [onOpen]; then, if the import has something to tell, the
 *   user is asked where to save its report (the system's «Save as»).
 * - Leaving Playlists, or the Activity finishing, abandons an analysis or preview; a rotation (or the
 *   system recreating the Activity) does not.
 */
@Composable
internal fun rememberPlaylistImport(importer: PlaylistImporter, onOpen: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(importer::analyze) }
    val saveReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri -> importer.saveReport(uri) }
    val step by importer.step.collectAsState()
    val toOpen by importer.pendingOpen.collectAsState()
    val report by importer.pendingReport.collectAsState()
    val open by rememberUpdatedState(onOpen)

    LaunchedEffect(toOpen) {
        toOpen?.let { id ->
            open(id)
            importer.opened(id)
        }
    }
    // Asked once, after the playlist was opened; a rotation while the system dialog shows asks nothing again.
    LaunchedEffect(report, toOpen) {
        val pending = report ?: return@LaunchedEffect
        if (pending.requested || toOpen != null) return@LaunchedEffect
        importer.reportRequested()
        try {
            saveReport.launch(pending.fileName)
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "No app to save the import report", e)
            importer.saveReport(null)
        }
    }
    AbandonWhenLeft(importer)
    ImportDialogs(step, importer)

    return {
        if (importer.canStart()) {
            try {
                // Any type: providers report playlist types inconsistently; the importer checks the extension.
                pickFile.launch(arrayOf("*/*"))
            } catch (e: ActivityNotFoundException) {
                Log.e(TAG, "No document picker available", e)
                Toast.makeText(context, R.string.error_picker_unavailable, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/**
 * Abandons the import when this leaves the composition for good: the user left Playlists, or the
 * Activity is finishing. Not when the Activity is only being recreated (a rotation), nor destroyed by
 * the system while in the background without finishing.
 */
@Composable
private fun AbandonWhenLeft(importer: PlaylistImporter) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(importer, activity) {
        onDispose {
            val recreated = activity?.isChangingConfigurations == true
            val reclaimed = activity != null && !activity.isFinishing &&
                (activity as? ComponentActivity)?.lifecycle?.currentState == Lifecycle.State.DESTROYED
            if (!recreated && !reclaimed) importer.abandon()
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun ImportDialogs(step: ImportStep, importer: PlaylistImporter) {
    when (step) {
        ImportStep.Idle -> Unit
        ImportStep.Analyzing -> ProgressDialog(R.string.import_reading, onCancel = importer::abandon)
        ImportStep.Creating -> ProgressDialog(R.string.import_creating, onCancel = null)
        is ImportStep.Preview -> PreviewDialog(step.preview, step.chosen, onChoose = importer::choose, onConfirm = importer::confirm, onCancel = importer::abandon)
    }
}

/** A progress popup: Back or «Cancelar» cancel it when it can be ([onCancel]); a touch outside does nothing. */
@Composable
internal fun ProgressDialog(text: Int, onCancel: (() -> Unit)?, title: Int = R.string.playlists_import) {
    AlertDialog(
        onDismissRequest = { onCancel?.invoke() },
        properties = DialogProperties(dismissOnBackPress = onCancel != null, dismissOnClickOutside = false),
        title = { Text(stringResource(title)) },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Text(stringResource(text))
            }
        },
        confirmButton = {
            if (onCancel != null) TextButton(colors = accentTextButtonColors(), onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * What the import would create: its name (editable), its counts, the possible matches to confirm and
 * why entries are unavailable. One lazy list scrolls it all (the buttons stay below it); the possible
 * matches' heading, with how many are selected, stays on top while they scroll.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PreviewDialog(
    preview: ImportPreview,
    chosen: Map<Int, String>,
    onChoose: (number: Int, trackId: String?) -> Unit,
    onConfirm: (String) -> Unit,
    onCancel: () -> Unit,
) {
    // Kept here, not in the list: the field may scroll out of composition without losing its text.
    var name by rememberSaveable(preview) { mutableStateOf(preview.proposedName) }
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.playlists_import)) },
        text = {
            // Back cancels at once. Measured on API 23: with a text field in the dialog and nothing focused,
            // the first Back only gave the field its focus (two were needed). So the content starts focused
            // (no keyboard: it is not the field) and catches Back before anything inside it; a shown keyboard
            // still takes Back first.
            val focus = remember { FocusRequester() }
            LaunchedEffect(focus) { focus.requestFocus() }
            val backCancels = Modifier
                .onPreviewKeyEvent { event ->
                    if (event.key != Key.Back) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyUp) onCancel()
                    true
                }
                .focusRequester(focus)
                .focusTarget()
            LazyColumn(backCancels, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item(key = "name") {
                    OutlinedTextField(
                        colors = accentOutlinedTextFieldColors(),
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.playlist_name)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                item(key = "found") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(pluralStringResource(R.plurals.import_preview_total, preview.total, preview.total))
                        Text(pluralStringResource(R.plurals.import_preview_available, preview.available, preview.available))
                        if (preview.byTitleAndArtist.isNotEmpty()) {
                            val count = preview.byTitleAndArtist.size
                            Text(
                                pluralStringResource(R.plurals.import_preview_title_artist, count, count),
                                style = MaterialTheme.typography.bodySmall,
                                color = secondary,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                    }
                }
                if (preview.suggestions.isNotEmpty()) {
                    stickyHeader(key = "to-confirm", contentType = "to-confirm") {
                        SuggestionsHeader(selected = preview.suggestions.count { it.number in chosen }, total = preview.suggestions.size)
                    }
                    items(preview.suggestions, key = { "suggestion-${it.number}" }, contentType = { "suggestion" }) { suggestion ->
                        SuggestionChoice(suggestion, chosen[suggestion.number], onChoose)
                    }
                }
                item(key = "rest") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (preview.unavailable.isNotEmpty()) {
                            val count = preview.unavailable.size
                            Text(pluralStringResource(R.plurals.import_preview_unavailable, count, count))
                            preview.reasons.forEach { (reason, n) ->
                                Text(
                                    stringResource(R.string.import_preview_reason, n, stringResource(reasonText(reason))),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = secondary,
                                    modifier = Modifier.padding(start = 16.dp),
                                )
                            }
                        }
                        if (preview.duplicates.isNotEmpty()) {
                            val count = preview.duplicates.size
                            Text(pluralStringResource(R.plurals.import_preview_duplicates, count, count))
                        }
                        if (preview.needsReport) {
                            Text(
                                stringResource(R.string.import_preview_report_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = secondary,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(colors = accentTextButtonColors(), onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.action_import)) } },
        dismissButton = { TextButton(colors = accentTextButtonColors(), onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** The possible matches' heading, with how many are selected: the section's sticky header (as the library's letter headers). */
@Composable
private fun SuggestionsHeader(selected: Int, total: Int) {
    Text(
        text = pluralStringResource(R.plurals.import_preview_to_confirm_header, selected, selected, total),
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .semantics { heading() },
    )
}

/**
 * A possible match through a composite artist credit: its source entry, then each candidate with its
 * full credit and place. One candidate: a checkbox, unchecked; several: a radio group whose "Don't
 * import" is selected until the user picks a song. Nothing here assumes which credited artist is primary.
 */
@Composable
private fun SuggestionChoice(suggestion: ReportItem.CompositeSuggestion, selected: String?, onChoose: (Int, String?) -> Unit) {
    val number = suggestion.number
    // Read before each row's own texts (credit and place), which are not repeated in it.
    val entry = stringResource(R.string.import_preview_suggestion_entry, number, suggestion.title, suggestion.artist)
    Column(Modifier.padding(start = 16.dp, top = 4.dp)) {
        Text("#$number ${suggestion.title} — ${suggestion.artist}", style = MaterialTheme.typography.bodyMedium)
        val single = suggestion.candidates.singleOrNull()
        if (single != null) {
            val checked = selected == single.track.id
            ChoiceRow(
                entry,
                modifier = Modifier.toggleable(value = checked, role = Role.Checkbox) { onChoose(number, if (it) single.track.id else null) },
                control = { Checkbox(colors = accentCheckboxColors(), checked = checked, onCheckedChange = null) },
            ) { CandidateText(single) }
        } else {
            Column(Modifier.selectableGroup()) {
                ChoiceRow(
                    entry,
                    modifier = Modifier.selectable(selected = selected == null, role = Role.RadioButton) { onChoose(number, null) },
                    control = { RadioButton(colors = accentRadioButtonColors(), selected = selected == null, onClick = null) },
                ) { Text(stringResource(R.string.import_preview_dont_import)) }
                suggestion.candidates.forEach { candidate ->
                    val isSelected = selected == candidate.track.id
                    ChoiceRow(
                        entry,
                        modifier = Modifier.selectable(selected = isSelected, role = Role.RadioButton) { onChoose(number, candidate.track.id) },
                        control = { RadioButton(colors = accentRadioButtonColors(), selected = isSelected, onClick = null) },
                    ) { CandidateText(candidate) }
                }
            }
        }
    }
}

/**
 * A selectable row: [description] names the source entry; the row's own texts (merged into it) give
 * the rest, so TalkBack says each piece once, with the control's role and state.
 */
@Composable
private fun ChoiceRow(description: String, modifier: Modifier, control: @Composable () -> Unit, content: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().semantics { contentDescription = description }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        control()
        Column(Modifier.weight(1f)) { content() }
    }
}

/** A candidate's full artist credit (never shortened) and where it is. */
@Composable
private fun CandidateText(candidate: LibraryMatch) {
    Text(stringResource(R.string.import_preview_composite_credit, candidate.track.artist.orEmpty()), style = MaterialTheme.typography.bodySmall)
    Text(placeOf(candidate), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private const val TAG = "PlaylistImport"
