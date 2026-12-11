package com.nezhlabs.nezh.ui

import android.accessibilityservice.AccessibilityService
import android.net.Uri
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.R
import com.nezhlabs.nezh.library.LibraryState
import com.nezhlabs.nezh.library.db.NezhDatabase
import com.nezhlabs.nezh.library.playlist.PlaylistResult
import com.nezhlabs.nezh.library.playlist.PlaylistStore
import com.nezhlabs.nezh.library.playlist.exports.ExportDestination
import com.nezhlabs.nezh.library.playlist.exports.ExportFiles
import com.nezhlabs.nezh.library.playlist.exports.ExportFormat
import com.nezhlabs.nezh.library.playlist.exports.ExportNotice
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExporter
import com.nezhlabs.nezh.library.playlist.exports.VolumeDirectories
import com.nezhlabs.nezh.library.playlist.testCoverFiles
import com.nezhlabs.nezh.ui.theme.NezhTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.OutputStream

/** «Exportar» in a playlist's menu: the two formats, then the system's «Save as», cancelled. */
@RunWith(AndroidJUnit4::class)
class PlaylistExportUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var db: NezhDatabase
    private lateinit var store: PlaylistStore
    private val writes = mutableListOf<Uri>()

    private val exporter by lazy {
        val files = object : ExportFiles {
            override fun write(uri: Uri, content: (OutputStream) -> Unit) { writes += uri }
            override fun destination(uri: Uri): ExportDestination? = null
            override fun delete(uri: Uri) = Unit
        }
        PlaylistExporter(CoroutineScope(SupervisorJob() + Dispatchers.Default), files, store::exportData, VolumeDirectories { null })
    }

    @Before
    fun open() {
        db = NezhDatabase.open(instrumentation.targetContext, name = null)
        store = PlaylistStore(db, testCoverFiles())
    }

    @After
    fun close() {
        compose.activityRule.scenario.onActivity { it.setContent {} }
        compose.waitForIdle()
        db.close()
    }

    private fun show() {
        runBlocking { store.create("Rock: 80s") as PlaylistResult.Created }
        compose.setContent {
            NezhTheme {
                PlaylistsSection(
                    library = LibraryState(loaded = true),
                    currentMediaId = null,
                    backEnabled = true,
                    actions = PlaylistActions(observePlaylists = store::observePlaylists, exporter = exporter),
                    onPlayNext = {},
                    onAddToQueue = {},
                    onAddToPlaylist = {},
                )
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Rock: 80s")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun inSaveAs() = "documentsui" in instrumentation.uiAutomation.rootInActiveWindow?.packageName.toString()

    private fun openExport() {
        compose.onNode(hasContentDescription(uiText(R.string.playlist_options, "Rock: 80s"))).performClick()
        compose.onNodeWithText(uiText(R.string.action_export)).performClick()
    }

    @Test
    fun exportOffersBothFormatsAndCancelChangesNothing() {
        show()
        openExport()
        compose.onNodeWithText(uiText(R.string.export_title, "Rock: 80s")).assertExists()
        compose.onNodeWithText(uiText(R.string.export_m3u8)).assertExists()
        compose.onNodeWithText(uiText(R.string.export_backup)).assertExists()
        compose.onNodeWithText(uiText(R.string.action_cancel)).performClick()
        compose.onNodeWithText(uiText(R.string.export_title, "Rock: 80s")).assertDoesNotExist()
        assertNull(exporter.pending.value)
        assertNull(exporter.notice.value)
    }

    @Test
    fun choosingAFormatOpensSaveAsWithASafeNameAndClosingItIsACancel() {
        show()
        openExport()
        compose.onNodeWithText(uiText(R.string.export_backup)).performClick()
        compose.waitUntil(5_000) { exporter.pending.value?.requested == true }
        assertEquals(ExportFormat.BACKUP, exporter.pending.value!!.format)
        assertEquals("Rock_ 80s.nezhplaylist", exporter.pending.value!!.fileName)
        compose.onNodeWithText(uiText(R.string.export_title, "Rock: 80s")).assertDoesNotExist()

        // The system's «Save as» shows; Back closes it without a document. On API 23 it opens with its
        // keyboard and its drawer: each takes one Back first.
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (!inSaveAs()) {
            check(SystemClock.uptimeMillis() < deadline) { "«Save as» did not show" }
            SystemClock.sleep(200)
        }
        repeat(4) {
            if (inSaveAs()) {
                instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                SystemClock.sleep(700)
            }
        }
        compose.waitUntil(20_000) { exporter.notice.value != null }
        assertEquals(ExportNotice.Cancelled, exporter.notice.value)
        assertNull(exporter.pending.value)
        assertEquals("nothing written", emptyList<Uri>(), writes)
    }
}
