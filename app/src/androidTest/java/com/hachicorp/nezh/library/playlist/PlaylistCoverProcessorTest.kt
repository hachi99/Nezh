package com.hachicorp.nezh.library.playlist

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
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
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/** A picked image made into a playlist cover, with real decoding and encoding on the device. */
@RunWith(AndroidJUnit4::class)
class PlaylistCoverProcessorTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scratch = File(context.cacheDir, "cover-test-${UUID.randomUUID()}").apply { mkdirs() }
    private val processor = PlaylistCoverProcessor()

    @After
    fun tearDown() {
        scratch.deleteRecursively()
    }

    // --- Fixtures, made here ----------------------------------------------------------------------

    /** [width] × [height]: the left half [left], the right half [right]. */
    private fun halves(width: Int, height: Int, left: Int, right: Int, config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap =
        Bitmap.createBitmap(width, height, config).apply {
            val canvas = Canvas(this)
            canvas.drawRect(0f, 0f, width / 2f, height.toFloat(), Paint().apply { color = left })
            canvas.drawRect(width / 2f, 0f, width.toFloat(), height.toFloat(), Paint().apply { color = right })
        }

    private fun Bitmap.encoded(format: Bitmap.CompressFormat): ByteArray =
        ByteArrayOutputStream().also { compress(format, 95, it) }.toByteArray().also { recycle() }

    /**
     * 300 × 200, asymmetric: its centered 200 × 200 square has four quadrants, red, green / blue,
     * yellow (top left, top right / bottom left, bottom right); the strips at the sides are black.
     * Each of the eight orientations puts the quadrants in a different arrangement, and the cover
     * (the centered square of the upright image) is always those four quadrants.
     */
    private fun quadrants(): Bitmap = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.BLACK)
        val canvas = Canvas(this)
        fun fill(left: Int, top: Int, color: Int) =
            canvas.drawRect(left.toFloat(), top.toFloat(), left + 100f, top + 100f, Paint().apply { this.color = color })
        fill(50, 0, Color.RED)
        fill(150, 0, Color.GREEN)
        fill(50, 100, Color.BLUE)
        fill(150, 100, Color.YELLOW)
    }

    /** [quadrants] as a JPEG tagged with EXIF [orientation]. */
    private fun jpegWithOrientation(orientation: Int): ByteArray {
        val file = File(scratch, "exif-$orientation.jpg")
        file.writeBytes(quadrants().encoded(Bitmap.CompressFormat.JPEG))
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return file.readBytes()
    }

    private fun process(bytes: ByteArray) = processor.process { ByteArrayInputStream(bytes) }
    private fun ready(bytes: ByteArray) = (process(bytes) as CoverImage.Ready).cover
    private fun decode(cover: PlaylistCover): Bitmap = BitmapFactory.decodeByteArray(cover.bytes, 0, cover.bytes.size)

    private fun isRed(pixel: Int) = Color.red(pixel) > 200 && Color.blue(pixel) < 60
    private fun isBlue(pixel: Int) = Color.blue(pixel) > 200 && Color.red(pixel) < 60
    private fun isWhite(pixel: Int) = Color.red(pixel) > 240 && Color.green(pixel) > 240 && Color.blue(pixel) > 240

    /** The nearest of the fixtures' colors, by name. */
    private fun colorName(pixel: Int): String = mapOf(
        "red" to Color.RED, "green" to Color.GREEN, "blue" to Color.BLUE, "yellow" to Color.YELLOW,
        "black" to Color.BLACK, "white" to Color.WHITE,
    ).minByOrNull { (_, c) ->
        val dr = Color.red(pixel) - Color.red(c)
        val dg = Color.green(pixel) - Color.green(c)
        val db = Color.blue(pixel) - Color.blue(c)
        dr * dr + dg * dg + db * db
    }!!.key

    /** The colors of the cover's four quadrants: top left, top right, bottom left, bottom right. */
    private fun quadrantsOf(cover: PlaylistCover): List<String> {
        val bitmap = decode(cover)
        assertEquals("a square of the image's shorter side", 200, bitmap.width)
        assertEquals(200, bitmap.height)
        return listOf(50 to 50, 150 to 50, 50 to 150, 150 to 150).map { (x, y) -> colorName(bitmap.getPixel(x, y)) }.also { bitmap.recycle() }
    }

    // --- Size and format ---------------------------------------------------------------------------

    @Test
    fun aLargeImageBecomesA512SquareJpeg() {
        val cover = ready(halves(1600, 1000, Color.RED, Color.BLUE).encoded(Bitmap.CompressFormat.JPEG))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(cover.bytes, 0, cover.bytes.size, bounds)
        assertEquals(512, bounds.outWidth)
        assertEquals(512, bounds.outHeight)
        assertEquals("image/jpeg", bounds.outMimeType)
        assertEquals("JPEG signature", listOf(0xFF.toByte(), 0xD8.toByte()), cover.bytes.take(2))
        // Centered crop: the middle of a 1600 × 1000 image, still half red, half blue.
        val bitmap = decode(cover)
        assertTrue(isRed(bitmap.getPixel(100, 256)))
        assertTrue(isBlue(bitmap.getPixel(412, 256)))
        bitmap.recycle()
    }

    @Test
    fun aSmallImageIsCroppedSquareButNeverEnlarged() {
        val cover = ready(halves(300, 200, Color.RED, Color.BLUE).encoded(Bitmap.CompressFormat.PNG))
        val bitmap = decode(cover)
        assertEquals(200, bitmap.width)
        assertEquals(200, bitmap.height)
        bitmap.recycle()
    }

    @Test
    fun aVeryLargeImageIsDecodedSubsampledAndComesOutRight() {
        // 4000 × 3000 decoded whole would be 48 MB; it is decoded at a quarter (1000 × 750).
        val cover = ready(halves(4000, 3000, Color.RED, Color.BLUE, Bitmap.Config.RGB_565).encoded(Bitmap.CompressFormat.JPEG))
        val bitmap = decode(cover)
        assertEquals(512, bitmap.width)
        assertTrue(isRed(bitmap.getPixel(100, 256)) && isBlue(bitmap.getPixel(412, 256)))
        bitmap.recycle()
    }

    @Test
    fun transparencyBecomesWhite() {
        val transparent = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            Canvas(this).drawRect(0f, 0f, 150f, 300f, Paint().apply { color = Color.RED })
        }
        val bitmap = decode(ready(transparent.encoded(Bitmap.CompressFormat.PNG)))
        assertTrue("opaque part kept", isRed(bitmap.getPixel(50, 150)))
        assertTrue("transparent part white, not black", isWhite(bitmap.getPixel(250, 150)))
        bitmap.recycle()
    }

    // --- EXIF orientation --------------------------------------------------------------------------

    /**
     * All eight EXIF orientations, each checked by where the four quadrants land, as the EXIF
     * definition says the upright image is. The eight arrangements all differ, so a wrong transform
     * cannot pass as another one.
     */
    @Test
    fun everyExifOrientationIsApplied() {
        val expected = linkedMapOf(
            ExifInterface.ORIENTATION_NORMAL to listOf("red", "green", "blue", "yellow"),
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL to listOf("green", "red", "yellow", "blue"),
            ExifInterface.ORIENTATION_ROTATE_180 to listOf("yellow", "blue", "green", "red"),
            ExifInterface.ORIENTATION_FLIP_VERTICAL to listOf("blue", "yellow", "red", "green"),
            // Mirrored over the main diagonal.
            ExifInterface.ORIENTATION_TRANSPOSE to listOf("red", "blue", "green", "yellow"),
            // Turned 90° clockwise.
            ExifInterface.ORIENTATION_ROTATE_90 to listOf("blue", "red", "yellow", "green"),
            // Mirrored over the other diagonal.
            ExifInterface.ORIENTATION_TRANSVERSE to listOf("yellow", "green", "blue", "red"),
            // Turned 90° counterclockwise.
            ExifInterface.ORIENTATION_ROTATE_270 to listOf("green", "yellow", "red", "blue"),
        )
        assertEquals("the fixture tells all eight apart", 8, expected.values.toSet().size)
        val found = expected.keys.associateWith { quadrantsOf(ready(jpegWithOrientation(it))) }
        assertEquals(expected, found)
    }

    /** A damaged EXIF block (a broken or hostile file) is ignored: the image is used as stored. */
    @Test
    fun aDamagedExifBlockIsIgnored() {
        val jpeg = quadrants().encoded(Bitmap.CompressFormat.JPEG)
        // An APP1 segment right after the JPEG's start marker.
        fun withApp1(payload: ByteArray): ByteArray {
            val length = payload.size + 2
            return jpeg.copyOfRange(0, 2) +
                byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) +
                payload + jpeg.copyOfRange(2, jpeg.size)
        }
        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        val exif = bytes(0x45, 0x78, 0x69, 0x66, 0, 0) // "Exif" 0 0
        val damaged = mapOf(
            "header only" to exif,
            "bad byte order" to exif + bytes(0x58, 0x58, 0x2A, 0, 8, 0, 0, 0),
            "IFD offset past the end" to exif + bytes(0x49, 0x49, 0x2A, 0, 0xFF, 0xFF, 0xFF, 0x7F),
            "65535 entries, none there" to exif + bytes(0x49, 0x49, 0x2A, 0, 8, 0, 0, 0, 0xFF, 0xFF),
            "orientation with a huge count" to exif + bytes(
                0x49, 0x49, 0x2A, 0, 8, 0, 0, 0, 1, 0,
                0x12, 0x01, 3, 0, 0xFF, 0xFF, 0xFF, 0x7F, 0xFF, 0xFF, 0xFF, 0x7F, 0, 0, 0, 0,
            ),
            "orientation out of range" to exif + bytes(
                0x49, 0x49, 0x2A, 0, 8, 0, 0, 0, 1, 0,
                0x12, 0x01, 3, 0, 1, 0, 0, 0, 99, 0, 0, 0, 0, 0, 0, 0,
            ),
        )
        for ((case, payload) in damaged) {
            val made = process(withApp1(payload))
            assertTrue("$case: $made", made is CoverImage.Ready)
            assertEquals("$case: as stored", listOf("red", "green", "blue", "yellow"), quadrantsOf((made as CoverImage.Ready).cover))
        }
    }

    // --- Rejected sources --------------------------------------------------------------------------

    @Test
    fun overFiveMegabytesIsRejectedWithoutReadingItAll() {
        var read = 0L
        val endless = object : InputStream() {
            override fun read(): Int = 0.also { read++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { b.fill(0, off, off + len); read += len }
        }
        assertEquals(CoverImage.TooLarge, processor.process { endless })
        assertTrue("read $read bytes", read <= MAX_COVER_SOURCE_BYTES + 8192L)
    }

    @Test
    fun anImageOfExactlyFiveMegabytesIsNotTooLarge() {
        // Not an image, but within the limit: rejected as unusable, not as too large.
        assertEquals(CoverImage.Unusable, process(ByteArray(MAX_COVER_SOURCE_BYTES)))
    }

    @Test
    fun invalidCorruptOrUnreadableSourcesAreRejected() {
        assertEquals("not an image", CoverImage.Unusable, process("hello, not an image".toByteArray()))
        assertEquals("empty", CoverImage.Unusable, process(ByteArray(0)))
        val jpeg = halves(400, 200, Color.RED, Color.BLUE).encoded(Bitmap.CompressFormat.JPEG)
        assertEquals("cut before its size", CoverImage.Unusable, process(jpeg.copyOf(20)))
        assertEquals("cannot be opened", CoverImage.Unusable, processor.process { null })
        assertEquals("fails while read", CoverImage.Unusable, processor.process { object : InputStream() { override fun read(): Int = throw IOException("gone") } })
    }

    @Test
    fun theSameImageGivesTheSameFileName() {
        val source = halves(800, 600, Color.RED, Color.BLUE).encoded(Bitmap.CompressFormat.JPEG)
        val first = ready(source)
        val second = ready(source)
        assertEquals(coverFileName(first.bytes), first.fileName)
        assertEquals(first.fileName, second.fileName)
    }
}
