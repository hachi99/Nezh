package com.hachicorp.nezh.library.playlist.imports

import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The report written over an existing document through a real provider (MediaStore's Downloads, which
 * backs the Downloads folder the «Save as» dialog offers): the document ends up holding exactly the new
 * report, with nothing left of a longer previous one. Android documents that "w" may or may not
 * truncate, depending on the provider.
 */
@RunWith(AndroidJUnit4::class)
class ReportOverwriteTest {

    private val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private var document: Uri? = null

    @After
    fun deleteDocument() {
        document?.let { resolver.delete(it, null, null) }
    }

    @Test
    fun aShortReportOverAnOlderLongerOneLeavesNoTrailingBytes() {
        assumeTrue("MediaStore.Downloads exists from API 29", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "nezh-report-overwrite-${System.nanoTime()}.txt")
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        document = uri
        val files = ContentResolverImportFiles(resolver)
        val long = "Old report line that is long\n".repeat(200)
        val short = "New report\n"

        files.write(uri, long)
        files.write(uri, short)

        val stored = resolver.openInputStream(uri)!!.use { it.readBytes() }
        assertArrayEquals(short.toByteArray(Charsets.UTF_8), stored)
    }
}
