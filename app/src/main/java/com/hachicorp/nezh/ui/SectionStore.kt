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
 * The sections' configuration and the last section visited, kept in SharedPreferences (the same
 * mechanism as the app's other small settings). Read once on a background thread; writes update
 * [settings] at once and reach the disk asynchronously ([SharedPreferences.Editor.apply]).
 */
class SectionStore(context: Context, scope: CoroutineScope, prefsName: String = PREFS_NAME) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences by lazy { appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE) }
    private val current = MutableStateFlow<SectionSettings?>(null)

    /** Null until the stored settings have been read. */
    val settings: StateFlow<SectionSettings?> = current.asStateFlow()

    init {
        scope.launch {
            val stored = withContext(Dispatchers.IO) {
                decodeSections(prefs.getString(KEY_ORDER, null), prefs.getString(KEY_HIDDEN, null), prefs.getString(KEY_LAST, null))
            }
            current.update { it ?: stored }
        }
    }

    fun setLayout(layout: SectionLayout) {
        current.update { it?.copy(layout = layout) }
        val (order, hidden) = encodeLayout(layout)
        prefs.edit { putString(KEY_ORDER, order).putString(KEY_HIDDEN, hidden) }
    }

    fun setLastVisited(section: Section) {
        if (current.value?.lastVisited == section) return
        current.update { it?.copy(lastVisited = section) }
        prefs.edit { putString(KEY_LAST, section.key) }
    }

    private companion object {
        const val PREFS_NAME = "sections"
        const val KEY_ORDER = "order"
        const val KEY_HIDDEN = "hidden"
        const val KEY_LAST = "last_visited"
    }
}

/** The stored form of [layout]: the order and the hidden sections, as comma-separated keys. */
internal fun encodeLayout(layout: SectionLayout): Pair<String, String> =
    layout.order.joinToString(",") { it.key } to layout.hiddenInOrder.joinToString(",") { it.key }

/**
 * The settings stored as [order], [hidden] and [last] (any of them missing or damaged): unknown
 * keys are ignored, and [SectionLayout.of] completes the rest, so the result is always valid.
 */
internal fun decodeSections(order: String?, hidden: String?, last: String?): SectionSettings {
    fun sections(value: String?) = value.orEmpty().split(',').mapNotNull { Section.ofKey(it.trim()) }
    return SectionSettings(
        layout = SectionLayout.of(sections(order), sections(hidden).toSet()),
        lastVisited = last?.let(Section::ofKey),
    )
}
