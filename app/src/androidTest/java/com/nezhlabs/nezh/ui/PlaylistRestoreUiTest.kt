package com.nezhlabs.nezh.ui

import android.accessibilityservice.AccessibilityService
import android.net.Uri
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.db.NezhDatabase
import com.nezhlabs.nezh.library.db.PlaylistEntity
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import com.nezhlabs.nezh.library.playlist.PlaylistStore
import com.nezhlabs.nezh.library.playlist.exports.ContentResolverRestoreFiles
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExportData
import com.nezhlabs.nezh.library.playlist.exports.PlaylistRestorer
import com.nezhlabs.nezh.library.playlist.exports.RestoreNotice
import com.nezhlabs.nezh.library.playlist.exports.writeBackup
import com.nezhlabs.nezh.library.playlist.imports.ContentResolverImportFiles
import com.nezhlabs.nezh.library.playlist.testCoverFiles
import com.nezhlabs.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** «Nueva playlist» › «Restaurar un respaldo Nezh»: the system picker, cancelled; a restored playlist opens. */
@RunWith(AndroidJUnit4::class)
class PlaylistRestoreUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private val restorer by lazy {
        PlaylistRestorer(CoroutineScope(SupervisorJob() + Dispatchers.Default), ContentResolverRestoreFiles(ContentResolverImportFiles(context.contentResolver)), store::restore)
    }

    @Before
    fun open() {
        db = NezhDatabase.open(context, name = null)
        store = PlaylistStore(db, testCoverFiles())
    }

    @After
    fun close() {
        compose.activityRule.scenario.onActivity { it.setContent {} }
        compose.waitForIdle()
        db.close()
    }

    private fun show() {
        compose.setContent {
            NezhTheme {
                PlaylistsSection(
                    library = LibraryState(loaded = true),
                    currentMediaId = null,
                    backEnabled = true,
                    actions = PlaylistActions(observePlaylists = store::observePlaylists, observeEntries = store::observeEntries, restorer = restorer),
                    onPlayNext = {},
                    onAddToQueue = {},
                    onAddToPlaylist = {},
                )
            }
        }
        compose.waitForIdle()
    }

    private fun inPicker() = "documentsui" in instrumentation.uiAutomation.rootInActiveWindow?.packageName.toString()

    @Test
    fun newPlaylistOffersTheRestoreAndClosingThePickerIsACancel() {
        show()
        compose.onNodeWithText(uiText(R.string.playlists_new)).performClick()
        compose.onNodeWithText(uiText(R.string.playlist_new_empty)).assertExists()
        compose.onNodeWithText(".nezhplaylist").assertExists()
        compose.onNodeWithText(uiText(R.string.playlist_new_restore)).performClick()

        val deadline = SystemClock.uptimeMillis() + 20_000
        while (!inPicker()) {
            check(SystemClock.uptimeMillis() < deadline) { "the picker did not show" }
            SystemClock.sleep(200)
        }
        // API 23's picker opens with its drawer: one Back each.
        repeat(4) {
            if (inPicker()) {
                instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                SystemClock.sleep(700)
            }
        }
        compose.waitUntil(20_000) { restorer.notice.value != null }
        assertEquals(RestoreNotice.Cancelled, restorer.notice.value)
        assertEquals(emptyList<Any>(), db.playlistDao().playlistPositions())
    }

    @Test
    fun aRestoredPlaylistOpens() {
        show()
        val file = File(context.cacheDir, "Restaurada.nezhplaylist")
        val id = "0f8fad5b-d9cb-469f-a165-70867728950e"
        val entry = PlaylistEntryEntity("00000000-0000-4000-8000-000000000001", id, 0, "cloud::gone", "Canción perdida", "Artista", null, null, 1)
        file.outputStream().use { writeBackup(PlaylistExportData(PlaylistEntity(id, "Restaurada", 0, createdAt = 1), listOf(entry), emptyMap(), null), 2, it) }
        restorer.restore(Uri.fromFile(file))
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Canción perdida", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Restaurada").assertExists()
        assertEquals(RestoreNotice.Restored, restorer.notice.value)
        file.delete()
    }
}
