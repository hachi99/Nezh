package com.hachicorp.nezh.library.playlist

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

// A playlist's own cover: an image the user picks, made into a 512 × 512 JPEG stored by PlaylistStore
// in its own directory (filesDir/playlist-covers, apart from the music artwork and its cleanup).

/** The largest picked image accepted, in bytes (5 MB). */
const val MAX_COVER_SOURCE_BYTES = 5 * 1024 * 1024

/** A cover's side, at most, in pixels. */
const val COVER_SIDE = 512

private const val COVER_JPEG_QUALITY = 85

/** A processed cover, ready to store: JPEG [bytes], named by their content. */
class PlaylistCover internal constructor(val bytes: ByteArray) {
    val fileName: String = coverFileName(bytes)
}

/** What a picked image became. */
sealed interface CoverImage {
    data class Ready(val cover: PlaylistCover) : CoverImage
    /** Over [MAX_COVER_SOURCE_BYTES]. */
    data object TooLarge : CoverImage
    /** Not a decodable image, or it could not be read. */
    data object Unusable : CoverImage
}

/** The file name of a processed cover: the SHA-256 of its bytes, so the same cover is one file. */
internal fun coverFileName(jpeg: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(jpeg).joinToString("", postfix = ".jpg") { "%02x".format(it) }

/** The largest power-of-two subsampling that still leaves the image's shorter side at least [side]. */
internal fun coverSampleSize(width: Int, height: Int, side: Int = COVER_SIDE): Int {
    var sample = 1
    while (minOf(width, height) / (sample * 2) >= side) sample *= 2
    return sample
}

/** All of [input], or null if it has more than [limit] bytes (then it stops reading right after the limit). */
internal fun readAtMost(input: InputStream, limit: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) return out.toByteArray()
        out.write(buffer, 0, n)
        if (out.size() > limit) return null
    }
}

/**
 * Makes a picked image into a cover: at most [MAX_COVER_SOURCE_BYTES] read; decoded subsampled
 * (never whole when it is large); turned upright as its EXIF orientation says; the centered square
 * cropped and scaled down to [COVER_SIDE] (never up); transparent parts on white (JPEG has no
 * transparency); JPEG at quality 85. Blocking, CPU-bound: run it off the main thread.
 */
class PlaylistCoverProcessor {

    fun process(open: () -> InputStream?): CoverImage {
        val source = try {
            open()?.use { readAtMost(it, MAX_COVER_SOURCE_BYTES) ?: return CoverImage.TooLarge }
        } catch (e: IOException) {
            Log.w(TAG, "The picked image could not be read", e)
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "The picked image could not be read", e)
            null
        } ?: return CoverImage.Unusable
        return encode(source)?.let { CoverImage.Ready(PlaylistCover(it)) } ?: CoverImage.Unusable
    }

    private fun encode(source: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = coverSampleSize(bounds.outWidth, bounds.outHeight) }
        val decoded = BitmapFactory.decodeByteArray(source, 0, source.size, options) ?: return null
        var square: Bitmap? = null
        var cover: Bitmap? = null
        try {
            val side = minOf(decoded.width, decoded.height)
            val target = minOf(side, COVER_SIDE)
            // Upright, scaled: in one step, on the centered square only.
            val transform = orientationMatrix(orientationOf(source)).apply { postScale(target / side.toFloat(), target / side.toFloat()) }
            square = Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side, transform, true)
            cover = createBitmap(target, target)
            Canvas(cover).apply {
                drawColor(Color.WHITE)
                drawBitmap(square, null, Rect(0, 0, target, target), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            val out = ByteArrayOutputStream()
            return if (cover.compress(Bitmap.CompressFormat.JPEG, COVER_JPEG_QUALITY, out)) out.toByteArray() else null
        } finally {
            cover?.recycle()
            if (square !== decoded) square?.recycle()
            decoded.recycle()
        }
    }

    /** The EXIF orientation of [source], read from memory on every API; normal when it has none or it cannot be read. */
    private fun orientationOf(source: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(source)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private companion object {
        const val TAG = "PlaylistCovers"

        /** What turns a stored image upright, for each EXIF orientation. */
        fun orientationMatrix(orientation: Int) = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(-90f)
            }
        }
    }
}
