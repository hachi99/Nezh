package com.nezhlabs.nezh.playback.cast.alac

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * ALAC → verbatim FLAC (2026-12-23), checked by a decoder Nezh did not write: Android's own FLAC
 * support must give back the fixtures' source PCM. Depending on the API, MediaExtractor hands out
 * FLAC frames (MediaCodec decodes them) or decodes them itself (audio/raw); both are Android's.
 * Also measures the conversion on this device (logged under [TAG]). The converter is not used by
 * Cast delivery yet.
 */
@RunWith(AndroidJUnit4::class)
class AlacFlacPlatformDecodeTest {

    private val assets = InstrumentationRegistry.getInstrumentation().context.assets

    private class Bytes(private val b: ByteArray) : RandomAccessSource {
        override val length: Long = b.size.toLong()
        override fun readFully(position: Long, dst: ByteArray, offset: Int, count: Int) {
            if (position < 0 || position > length - count) throw EOFException()
            System.arraycopy(b, position.toInt(), dst, offset, count)
        }
    }

    private fun converter(path: String): AlacFlacConverter {
        val source = Bytes(assets.open(path).use { it.readBytes() })
        return AlacFlacConverter(parseMp4Alac(source), source)
    }

    /** What Android gave back: raw PCM in [encoding] (an AudioFormat encoding), and which component decoded it. */
    private class Decoded(val raw: ByteArray, val encoding: Int, val rate: Int, val channels: Int, val by: String)

    private fun platformDecode(flac: ByteArray, preferFloat: Boolean): Decoded {
        // A file, not a MediaDataSource: API 23's extractor did not open FLAC from a data source.
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "alac-flac-test.flac")
        file.writeBytes(flac)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            extractor.selectTrack(0)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            return if (mime == "audio/raw") extracted(extractor, format) else decoded(extractor, format, mime, preferFloat)
        } finally {
            extractor.release()
            file.delete()
        }
    }

    /** Whether this API's extractor opens the project's own FLAC fixture the same way (the control). */
    private fun platformOpensTheProjectsFlac(): Boolean = try {
        platformDecode(assets.open("formats/flac_untagged.flac").use { it.readBytes() }, preferFloat = false)
        true
    } catch (e: java.io.IOException) {
        Log.i(TAG, "api=${Build.VERSION.SDK_INT}: the control FLAC does not open either: ${e.message}")
        false
    }

    private fun encodingOf(f: MediaFormat): Int =
        if (Build.VERSION.SDK_INT >= 24 && f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING)
        else AudioFormat.ENCODING_PCM_16BIT

    private fun extracted(extractor: MediaExtractor, format: MediaFormat): Decoded {
        val out = ByteArrayOutputStream()
        val buffer = ByteBuffer.allocate(1 shl 20)
        val bytes = ByteArray(1 shl 20)
        while (true) {
            val n = extractor.readSampleData(buffer, 0)
            if (n < 0) break
            buffer.position(0)
            buffer.get(bytes, 0, n)
            buffer.clear()
            out.write(bytes, 0, n)
            extractor.advance()
        }
        return Decoded(
            out.toByteArray(), encodingOf(format), format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), "MediaExtractor (audio/raw)",
        )
    }

    private fun decoded(extractor: MediaExtractor, format: MediaFormat, mime: String, preferFloat: Boolean): Decoded {
        if (preferFloat && Build.VERSION.SDK_INT >= 24) format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val out = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outFormat = codec.outputFormat
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buffer = codec.getInputBuffer(i)!!
                        val n = extractor.readSampleData(buffer, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outFormat = codec.outputFormat
                } else if (o >= 0) {
                    val buffer = codec.getOutputBuffer(o)!!
                    val bytes = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.get(bytes)
                    out.write(bytes)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            return Decoded(
                out.toByteArray(), encodingOf(outFormat), outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT), "MediaCodec ($mime)",
            )
        } finally {
            codec.release()
        }
    }

    /**
     * [d]'s samples as little-endian PCM of [bits] bits, or null when its encoding cannot hold them
     * (16-bit output of a 24-bit source).
     */
    private fun asPcm(d: Decoded, bits: Int): ByteArray? {
        val b = ByteBuffer.wrap(d.raw).order(ByteOrder.LITTLE_ENDIAN)
        val values: IntArray = when (d.encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> if (bits != 16) return null else IntArray(d.raw.size / 2) { b.getShort(2 * it).toInt() }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val scale = (1 shl (bits - 1)).toFloat()
                IntArray(d.raw.size / 4) { (b.getFloat(4 * it) * scale).roundToInt() }
            }
            PCM_24BIT_PACKED -> IntArray(d.raw.size / 3) {
                val v = (d.raw[3 * it].toInt() and 0xFF) or ((d.raw[3 * it + 1].toInt() and 0xFF) shl 8) or (d.raw[3 * it + 2].toInt() shl 16)
                v shr (24 - bits)
            }
            PCM_32BIT -> IntArray(d.raw.size / 4) { b.getInt(4 * it) shr (32 - bits) }
            else -> error("${d.by}: PCM encoding ${d.encoding}")
        }
        val width = bits / 8
        val out = ByteArray(values.size * width)
        values.forEachIndexed { i, v -> for (k in 0 until width) out[i * width + k] = (v shr (8 * k)).toByte() }
        return out
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun assertPlatformGivesBack(path: String, rate: Int, channels: Int, bits: Int, pcmSha256: String, preferFloat: Boolean) {
        assumeTrue("API ${Build.VERSION.SDK_INT}: Android does not open the project's own FLAC fixture this way", platformOpensTheProjectsFlac())
        val flac = converter(path).open().use { it.readBytes() }
        val d = platformDecode(flac, preferFloat)
        Log.i(TAG, "api=${Build.VERSION.SDK_INT} $path decoded by ${d.by}, encoding ${d.encoding}, ${d.raw.size} bytes")
        assertEquals(rate to channels, d.rate to d.channels)
        val pcm = asPcm(d, bits)
        assumeTrue("API ${Build.VERSION.SDK_INT}: ${d.by} gave encoding ${d.encoding}, which cannot hold $bits bits", pcm != null)
        assertEquals("$path by ${d.by}", pcmSha256, sha256(pcm!!))
    }

    @Test
    fun androidsFlacDecoderGivesBackTheSixteenBitStereoSource() = assertPlatformGivesBack(
        "formats/alac_16_44k_stereo.m4a", 44100, 2, 16, "01d15ed90a8d2c85c3abff095512a75e244e5f684be7ef81a8cb9c2885fa2fb8", false,
    )

    @Test
    fun androidsFlacDecoderGivesBackTheSixteenBitMonoSource() = assertPlatformGivesBack(
        "formats/alac_16_48k_mono.m4a", 48000, 1, 16, "83025d3dadef1109be73550de9b41ea950e1ef8fc710e30cdef79812618e146e", false,
    )

    /** 24 bits come back exactly only in an encoding that holds them (float, 24 or 32 bit); else skipped. */
    @Test
    fun androidsFlacDecoderGivesBackTheTwentyFourBitSourceWhenItsOutputHoldsIt() = assertPlatformGivesBack(
        "formats/alac_24_96k_stereo.m4a", 96000, 2, 24, "5054927135f6f4850db9f317e456e80813047466c1638413a5e533a65173eaf7", true,
    )

    /** Logged, not judged beyond "faster than real time": emulators are not phones. */
    @Test
    fun conversionSpeedOnThisDevice() {
        for (path in listOf("formats/alac_16_44k_stereo.m4a", "formats/alac_24_96k_stereo.m4a")) {
            val c = converter(path)
            val buffer = ByteArray(64 * 1024)
            repeat(2) { c.open().use { s -> while (s.read(buffer) >= 0) Unit } }
            val runs = 5
            val t0 = System.nanoTime()
            repeat(runs) { c.open().use { s -> while (s.read(buffer) >= 0) Unit } }
            val ms = (System.nanoTime() - t0) / 1e6 / runs
            val audioMs = c.track.frameCount * 1000.0 / c.track.sampleRate
            val s0 = System.nanoTime()
            repeat(50) { i -> c.open(42 + (c.length - 42) * i / 50).use { it.read() } }
            val seekMs = (System.nanoTime() - s0) / 1e6 / 50
            Log.i(
                TAG,
                "api=${Build.VERSION.SDK_INT} $path: %.1f ms for %.0f ms of audio (%.0fx real time); seek+first byte %.2f ms"
                    .format(ms, audioMs, audioMs / ms, seekMs),
            )
            assertTrue("$path converts faster than it plays", ms < audioMs)
        }
    }

    private companion object {
        const val TAG = "NezhAlacFlac"
        /** AudioFormat.ENCODING_PCM_24BIT_PACKED and ENCODING_PCM_32BIT (API 31), as values. */
        const val PCM_24BIT_PACKED = 21
        const val PCM_32BIT = 22
    }
}
