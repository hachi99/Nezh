package com.nezhlabs.nezh.library.playlist

import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.library.db.PlaylistEntity
import com.nezhlabs.nezh.library.db.PlaylistEntryEntity
import com.nezhlabs.nezh.library.playlist.exports.AndroidVolumeDirectories
import com.nezhlabs.nezh.library.playlist.exports.ContentResolverExportFiles
import com.nezhlabs.nezh.library.playlist.exports.ExportFormat
import com.nezhlabs.nezh.library.playlist.exports.ExportNotice
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExportData
import com.nezhlabs.nezh.library.playlist.exports.PlaylistExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The real «Save as» (the system's DocumentsUI, wherever it opens by default) with each format's MIME
 * type: the name the provider gives the document, and what the export writes into it. Emulators only:
 * it creates (and then deletes) a document in shared storage.
 */
@RunWith(AndroidJUnit4::class)
class ExportSaveAsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val data = PlaylistExportData(
        PlaylistEntity("p", "Lista", 0, createdAt = 1),
        listOf(PlaylistEntryEntity("e1", "p", 0, "com.android.externalstorage.documents::primary:Music/a.mp3", "A", "B", null, null, 2)),
        emptyMap(),
        cover = null,
    )

    @Test
    fun m3u8() = saveAs(ExportFormat.M3U8)

    @Test
    fun nezhBackup() = saveAs(ExportFormat.BACKUP)

    private fun saveAs(format: ExportFormat) {
        val exporter = PlaylistExporter(CoroutineScope(SupervisorJob() + Dispatchers.Default), ContentResolverExportFiles(context), { data }, AndroidVolumeDirectories(context))
        val name = "nezh-export-test-${SystemClock.uptimeMillis()}"
        exporter.start("p", name, format, "playlist")
        val proposed = exporter.pending.value!!.fileName
        val answers = LinkedBlockingQueue<Array<Uri?>>()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.activityResultRegistry.register("save-as", ActivityResultContracts.CreateDocument(format.mimeType)) { answers.put(arrayOf(it)) }
                    .launch(proposed)
            }
            clickSave()
            val uri = answers.poll(20, TimeUnit.SECONDS)?.single()
            assertNotNull("«Save as» answered with a document", uri)
            uri!!
            exporter.save(uri)
            val notice = runBlocking { withTimeout(10_000) { exporter.notice.filterNotNull().first() } }
            val shown = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            val type = context.contentResolver.getType(uri)
            val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            Log.i(TAG, "API ${android.os.Build.VERSION.SDK_INT} ${format.name}: proposed=$proposed shown=$shown type=$type authority=${uri.authority} id=${DocumentsContract.getDocumentId(uri)}")
            try {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } catch (e: Exception) {
                Log.w(TAG, "Test document not deleted", e)
            }
            assertEquals(ExportNotice.Saved, notice)
            when (format) {
                ExportFormat.M3U8 -> assertTrue(bytes.toString(Charsets.UTF_8).startsWith("#EXTM3U\n#EXTINF:-1,A - B\n"))
                ExportFormat.BACKUP -> assertTrue("a ZIP", bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())
            }
            assertEquals("the provider kept the proposed name", proposed, shown)
        }
    }

    /**
     * Taps DocumentsUI's «Save» once it shows. Where it opens on «Recent», which cannot hold a new
     * document (API 23: «Save» disabled), it first picks «Downloads», as a user would.
     */
    private fun clickSave() {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            val root = instrumentation.uiAutomation.rootInActiveWindow?.takeIf { "documentsui" in it.packageName.toString() }
            val save = root?.findAccessibilityNodeInfosByText("Save")?.firstOrNull { it.text?.toString()?.equals("save", ignoreCase = true) == true }
            when {
                save == null -> Unit
                save.isEnabled -> if (click(save)) return
                else -> root.findAccessibilityNodeInfosByText("Downloads").firstOrNull()?.let(::click)
            }
            SystemClock.sleep(300)
        }
        error("DocumentsUI's Save did not show")
    }

    private fun click(target: AccessibilityNodeInfo): Boolean {
        var node: AccessibilityNodeInfo? = target
        while (node != null && !node.isClickable) node = node.parent
        return node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private companion object {
        const val TAG = "ExportSaveAsTest"
    }
}
