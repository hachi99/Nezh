package com.nezhlabs.nezh.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.playback.SleepTimer
import com.nezhlabs.nezh.playback.SleepTimerChoice
import com.nezhlabs.nezh.playback.remainingText
import kotlinx.coroutines.delay

/** What the sleep timer dialog offers. [OFF] only while a timer is on. */
internal enum class SleepTimerOption(val minutes: Int?) {
    MINUTES_15(15),
    MINUTES_30(30),
    MINUTES_45(45),
    MINUTES_60(60),
    END_OF_SONG(null),
    OFF(null),
    ;

    /** What the service is asked for; null switches the timer off. */
    fun choice(): SleepTimerChoice? = when {
        minutes != null -> SleepTimerChoice.After(minutes * 60_000L)
        this == END_OF_SONG -> SleepTimerChoice.EndOfSong
        else -> null
    }
}

/**
 * The queue's sleep timer button, and the dialog it opens. The icon takes the accent color while a
 * timer is on. Opening or dismissing the dialog never touches the timer.
 */
@Composable
internal fun SleepTimerButton(timer: SleepTimer?, onSet: (SleepTimerChoice?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val on = stringResource(R.string.sleep_timer_on)
    IconButton(
        onClick = { open = true },
        modifier = if (timer != null) Modifier.semantics { stateDescription = on } else Modifier,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_timer),
            contentDescription = stringResource(R.string.sleep_timer),
            tint = if (timer != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (open) {
        SleepTimerDialog(
            timer = timer,
            onAccept = { choice ->
                open = false
                onSet(choice)
            },
            onDismiss = { open = false },
        )
    }
}

/**
 * The options as radio buttons, nothing chosen at first. With a timer on, what it will do comes
 * first (the time left counts down while the dialog is open), and «Turn off» is one more option.
 * «Accept» applies the choice at once, replacing the timer there is; «Cancel» changes nothing.
 */
@Composable
internal fun SleepTimerDialog(timer: SleepTimer?, onAccept: (SleepTimerChoice?) -> Unit, onDismiss: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<SleepTimerOption?>(null) }
    // The timer ended meanwhile: there is nothing left to turn off.
    if (timer == null && selected == SleepTimerOption.OFF) selected = null
    val options = SleepTimerOption.entries.filter { it != SleepTimerOption.OFF || timer != null }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sleep_timer)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (timer != null) {
                    Text(
                        text = sleepTimerStatus(timer),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Column(Modifier.selectableGroup()) {
                    options.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(selected = selected == option, role = Role.RadioButton) { selected = option },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RadioButton(selected = selected == option, onClick = null)
                            Text(optionLabel(option), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { selected?.let { onAccept(it.choice()) } }, enabled = selected != null) {
                Text(stringResource(R.string.action_accept))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun optionLabel(option: SleepTimerOption): String = when (option) {
    SleepTimerOption.END_OF_SONG -> stringResource(R.string.sleep_timer_end_of_song)
    SleepTimerOption.OFF -> stringResource(R.string.sleep_timer_turn_off)
    else -> pluralStringResource(R.plurals.sleep_timer_minutes, option.minutes!!, option.minutes)
}

/** What the timer will do; a timed one counts down once a second, only while shown. */
@Composable
private fun sleepTimerStatus(timer: SleepTimer): String = when (timer) {
    SleepTimer.EndOfSong -> stringResource(R.string.sleep_timer_pauses_at_end)
    is SleepTimer.At -> {
        var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
        LaunchedEffect(timer) {
            while (true) {
                now = SystemClock.elapsedRealtime()
                val left = timer.remainingMs(now)
                if (left == 0L) break
                // Until the shown second changes.
                delay((left - 1) % 1000 + 1)
            }
        }
        stringResource(R.string.sleep_timer_pauses_in, remainingText(timer.remainingMs(now)))
    }
}
