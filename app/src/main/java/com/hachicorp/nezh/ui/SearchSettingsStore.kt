package com.hachicorp.nezh.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Buscar's «Reproducir coincidencias», kept in SharedPreferences as [SectionStore] keeps the
 * sections: read once on a background thread; a change updates [playMatches] at once and reaches
 * the disk asynchronously ([SharedPreferences.Editor.apply]). On by default.
 */
class SearchSettingsStore(context: Context, scope: CoroutineScope, prefsName: String = PREFS_NAME) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences by lazy { appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE) }
    private val current = MutableStateFlow<Boolean?>(null)

    /**
     * Whether tapping a result plays every match from it (true) or only that song. Null until the
     * stored value has been read.
     */
    val playMatches: StateFlow<Boolean?> = current.asStateFlow()

    init {
        scope.launch {
            val stored = withContext(Dispatchers.IO) { prefs.getBoolean(KEY_PLAY_MATCHES, true) }
            current.update { it ?: stored }
        }
    }

    fun setPlayMatches(on: Boolean) {
        current.value = on
        prefs.edit { putBoolean(KEY_PLAY_MATCHES, on) }
    }

    private companion object {
        const val PREFS_NAME = "search"
        const val KEY_PLAY_MATCHES = "play_matches"
    }
}
