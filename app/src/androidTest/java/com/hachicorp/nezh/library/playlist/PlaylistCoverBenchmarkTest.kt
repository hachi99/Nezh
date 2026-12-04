package com.hachicorp.nezh.library.playlist

import android.graphics.Bitmap
import android.media.ExifInterface
import android.os.SystemClock
import android.util.Log
import androidx.exifinterface.media.ExifInterface as AndroidxExif
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.random.Random

/**
 * How long a picked photo takes to become a cover, and how long reading its EXIF orientation (AndroidX,
 * as PlaylistCoverProcessor does) takes.
 * Results in logcat, tag NezhCoverBench (median, mean, min and max of [RUNS] after [WARMUP]). Not a
 * pass/fail gate: it only checks the results are right.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistCoverBenchmarkTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scratch = File(context.cacheDir, "cover-bench-${UUID.randomUUID()}").apply { mkdirs() }
    private val processor = PlaylistCoverProcessor()

    @After
    fun tearDown() {
        scratch.deleteRecursively()
    }

    /** A camera-like photo: [width] × [height] of seeded noise (JPEG compresses it poorly, as photos), EXIF orientation 6. */
    private fun photo(width: Int, height: Int): ByteArray {
        val random = Random(42)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = (0xFF shl 24) or (random.nextInt() and 0xFFFFFF)
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        val file = File(scratch, "photo.jpg")
        file.writeBytes(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray())
        bitmap.recycle()
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        return file.readBytes().also { file.delete() }
    }

    private fun measure(label: String, block: () -> Unit) {
        repeat(WARMUP) { block() }
        val times = (1..RUNS).map {
            val start = SystemClock.elapsedRealtimeNanos()
            block()
            (SystemClock.elapsedRealtimeNanos() - start) / 1e6
        }.sorted()
        Log.i(TAG, "%s: median %.2f ms, mean %.2f ms, min %.2f ms, max %.2f ms".format(label, times[RUNS / 2], times.average(), times.first(), times.last()))
    }

    @Test
    fun processingAPickedPhoto() {
        for ((width, height) in listOf(1600 to 1200, 2000 to 1500, 2800 to 2100)) {
            val source = photo(width, height)
            Log.i(TAG, "photo ${width}x$height: ${source.size} bytes")
            assertTrue(source.size <= MAX_COVER_SOURCE_BYTES)
            measure("process ${width}x$height") {
                assertTrue(processor.process { ByteArrayInputStream(source) } is CoverImage.Ready)
            }
            measure("exif ${width}x$height") {
                assertEquals(ExifInterface.ORIENTATION_ROTATE_90, AndroidxExif(ByteArrayInputStream(source)).getAttributeInt(AndroidxExif.TAG_ORIENTATION, 1))
            }
        }
    }

    private companion object {
        const val TAG = "NezhCoverBench"
        const val WARMUP = 5
        const val RUNS = 21
    }
}
