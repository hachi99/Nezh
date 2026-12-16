package com.nezhlabs.nezh.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nezhlabs.nezh.ui.theme.AccentHex
import com.nezhlabs.nezh.ui.theme.AccentMode
import com.nezhlabs.nezh.ui.theme.AccentPreset
import com.nezhlabs.nezh.ui.theme.NezhTheme
import com.nezhlabs.nezh.ui.theme.ThemeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The music placeholders as the app draws them: Compose parses all nine, draws them with their
 * even-odd holes on this API level (API 23 included), and recolours only the accent marker.
 * Drawn offscreen into an ImageBitmap on a software canvas, so no PixelCopy (API 26) is needed.
 */
@RunWith(AndroidJUnit4::class)
class MusicPlaceholderTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val resources = instrumentation.targetContext.resources
    private val green = AccentPreset.GREEN.hex.color
    private val coral = AccentPreset.CORAL.hex.color
    private val custom = AccentHex.of(0x3A7D45).color

    private fun load(placeholder: MusicPlaceholder): ImageVector = ImageVector.vectorResource(null, resources, placeholder.drawable)

    private fun paths(group: VectorGroup): List<VectorPath> =
        group.flatMap { node -> when (node) { is VectorPath -> listOf(node); is VectorGroup -> paths(node); else -> emptyList() } }

    private fun paths(vector: ImageVector) = paths(vector.root)

    /** [vectors] drawn by Compose's VectorPainter at [px] square. */
    private fun render(vectors: List<ImageVector>, px: Int = 512): List<Bitmap> {
        val painters = arrayOfNulls<Painter>(vectors.size)
        val ready = CountDownLatch(1)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    vectors.forEachIndexed { i, v -> painters[i] = rememberVectorPainter(v) }
                    ready.countDown()
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            val images = ArrayList<Bitmap>()
            scenario.onActivity {
                for (painter in painters) {
                    val image = ImageBitmap(px, px)
                    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(px.toFloat(), px.toFloat())) {
                        with(painter!!) { draw(size) }
                    }
                    images += image.asAndroidBitmap()
                }
            }
            return images
        }
    }

    /** The platform's own VectorDrawable drawn at [px]: the reference where it supports even-odd (API 24+). */
    private fun renderPlatform(placeholder: MusicPlaceholder, px: Int = 512): Bitmap {
        val drawable = resources.getDrawable(placeholder.drawable, null)
        val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, px, px)
        drawable.draw(android.graphics.Canvas(bitmap))
        return bitmap
    }

    /** Pixels that differ clearly (more than 64 in a channel): shapes and holes, not antialiasing. */
    private fun clearlyDifferent(a: Bitmap, b: Bitmap): Int {
        var n = 0
        for (x in 0 until a.width) for (y in 0 until a.height) {
            val p = a.getPixel(x, y); val q = b.getPixel(x, y)
            if ((0..3).any { abs((p shr (it * 8) and 0xFF) - (q shr (it * 8) and 0xFF)) > 64 }) n++
        }
        return n
    }

    /** Within 2 per channel: drawing may round a channel by one. */
    private fun near(p: Int, q: Int) = (0..3).all { abs((p shr (it * 8) and 0xFF) - (q shr (it * 8) and 0xFF)) <= 2 }

    /** [vector] with its even-odd paths made non-zero: what a renderer that ignores even-odd draws. */
    private fun holesFilled(vector: ImageVector): ImageVector = ImageVector.Builder(vector.name, vector.defaultWidth, vector.defaultHeight, vector.viewportWidth, vector.viewportHeight).apply {
        for (p in paths(vector)) addPath(p.pathData, PathFillType.NonZero, p.name, p.fill, p.fillAlpha, p.stroke, p.strokeAlpha, p.strokeLineWidth, p.strokeLineCap, p.strokeLineJoin, p.strokeLineMiter)
    }.build()

    @Test
    fun allNineLoadAndDrawWithTheirMarker() {
        assertEquals(9, MusicPlaceholder.entries.size)
        val vectors = MusicPlaceholder.entries.map(::load)
        vectors.forEach { assertEquals(512f, it.viewportWidth); assertEquals(512f, it.viewportHeight) }
        // The accent marker, on the surfaces the collection documents.
        assertEquals(listOf(6, 2, 1, 3, 2, 6, 4, 1, 1), vectors.map { v -> paths(v).count { it.fill == SolidColor(MusicPlaceholderAccentMarker) } })
        render(vectors, px = 256).forEachIndexed { i, image ->
            var opaque = 0
            for (x in 0 until image.width) for (y in 0 until image.height) if (image.getPixel(x, y) ushr 24 == 255) opaque++
            assertTrue("${MusicPlaceholder.entries[i]} draws: $opaque", opaque > 256 * 256 / 10)
            assertEquals("${MusicPlaceholder.entries[i]}: transparent background", 0, image.getPixel(0, 0) ushr 24)
        }
    }

    /**
     * Even-odd holes are drawn on this API level: the drawing differs from the same paths with the
     * holes filled, and from API 24, where the platform's VectorDrawable supports even-odd, it is
     * the platform's drawing (before API 24 the platform fills them; Compose is what Nezh uses).
     */
    @Test
    fun evenOddHolesAreDrawn() {
        val withHoles = mapOf(
            MusicPlaceholder.VINYL_RECORD to 3, MusicPlaceholder.EIGHT_TRACK to 1, MusicPlaceholder.COMPACT_CASSETTE to 2,
            MusicPlaceholder.MINIDISC to 1, MusicPlaceholder.COMPACT_DISC to 3,
        )
        for ((placeholder, expected) in withHoles) {
            val vector = load(placeholder)
            assertEquals("$placeholder: even-odd paths read", expected, paths(vector).count { it.pathFillType == PathFillType.EvenOdd })
            val (drawn, filled) = render(listOf(vector, holesFilled(vector)))
            val holes = clearlyDifferent(drawn, filled)
            assertTrue("$placeholder: its holes are drawn ($holes px)", holes > 0)
            if (Build.VERSION.SDK_INT >= 24) {
                val platform = renderPlatform(placeholder)
                assertTrue("$placeholder: as the platform draws it", clearlyDifferent(drawn, platform) < clearlyDifferent(filled, platform))
            }
        }
    }

    /** Only the marker fills take the accent; every other property of every path is carried over. */
    @Test
    fun recolouringChangesOnlyTheMarkerFillsAndLeavesTheOriginal() {
        for (placeholder in MusicPlaceholder.entries) {
            val original = load(placeholder)
            for (accent in listOf(green, coral, custom)) {
                val copy = original.withPlaceholderAccent(accent)
                val a = paths(original); val b = paths(copy)
                assertEquals(a.size, b.size)
                for ((p, q) in a.zip(b)) {
                    assertEquals(p.pathData, q.pathData); assertEquals(p.pathFillType, q.pathFillType)
                    assertEquals(p.fillAlpha, q.fillAlpha); assertEquals(p.stroke, q.stroke); assertEquals(p.strokeAlpha, q.strokeAlpha)
                    assertEquals(p.strokeLineWidth, q.strokeLineWidth); assertEquals(p.strokeLineCap, q.strokeLineCap); assertEquals(p.strokeLineJoin, q.strokeLineJoin)
                    assertEquals(if (p.fill == SolidColor(MusicPlaceholderAccentMarker)) SolidColor(accent) else p.fill, q.fill)
                }
            }
            // Compose's cached vector is not changed by recolouring.
            assertTrue(paths(load(placeholder)).any { it.fill == SolidColor(MusicPlaceholderAccentMarker) })
        }
    }

    /** Drawn: the accent replaces the marker and nothing changes outside the accent surfaces. */
    @Test
    fun recolouredDrawingChangesOnlyTheAccentSurfaces() {
        val vector = load(MusicPlaceholder.MINIDISC) // six accent surfaces, shading over them, an even-odd path
        val accentOnly = ImageVector.Builder(vector.name, vector.defaultWidth, vector.defaultHeight, vector.viewportWidth, vector.viewportHeight).apply {
            for (p in paths(vector).filter { it.fill == SolidColor(MusicPlaceholderAccentMarker) }) addPath(p.pathData, p.pathFillType, p.name, SolidColor(Color.Black), 1f)
        }.build()
        val accents = listOf(green, coral, custom)
        val images = render(listOf(vector, accentOnly) + accents.map(vector::withPlaceholderAccent))
        val original = images[0]; val footprint = images[1]
        accents.forEachIndexed { i, accent ->
            val image = images[2 + i]
            var markerPx = 0; var accentPx = 0; var changedOutside = 0
            for (x in 0 until image.width) for (y in 0 until image.height) {
                val p = image.getPixel(x, y)
                if (near(p, MusicPlaceholderAccentMarker.toArgb())) markerPx++
                if (near(p, accent.toArgb())) accentPx++
                val inFootprint = (-1..1).any { dx -> (-1..1).any { dy ->
                    footprint.getPixel((x + dx).coerceIn(0, image.width - 1), (y + dy).coerceIn(0, image.height - 1)) ushr 24 != 0
                } }
                if (!inFootprint && p != original.getPixel(x, y)) changedOutside++
            }
            assertEquals("$accent: no marker left", 0, markerPx)
            assertTrue("$accent: the accent is drawn ($accentPx)", accentPx > 1000)
            assertEquals("$accent: outlines, shading and other materials as they were", 0, changedOutside)
        }
    }

    /** A new accent gives the vector in that accent; the same accent keeps the same vector. */
    @Test
    fun changingTheAccentRecoloursAndRecompositionDoesNot() {
        var accent by mutableStateOf(green)
        var unrelated by mutableStateOf(0)
        val seen = java.util.concurrent.CopyOnWriteArrayList<ImageVector>() // written by the main thread, read here
        val composed = CountDownLatch(1)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    check(unrelated >= 0) // read here: changing it recomposes this scope
                    seen += rememberMusicPlaceholderVector(MusicPlaceholder.USB_1000_HITS, accent)
                    // The image itself, in the theme's primary.
                    NezhTheme(ThemeSettings(accentMode = AccentMode.CUSTOM, custom = AccentHex.of(0x3A7D45))) {
                        MusicPlaceholderImage(MusicPlaceholder.USB_1000_HITS, Modifier.size(48.dp))
                    }
                    composed.countDown()
                }
            }
            assertTrue(composed.await(10, TimeUnit.SECONDS))
            // One change at a time, each waited for: two writes in one frame make one recomposition.
            fun recomposeAfter(change: () -> Unit) {
                val before = seen.size
                scenario.onActivity { change() }
                val deadline = System.currentTimeMillis() + 5_000
                while (seen.size == before && System.currentTimeMillis() < deadline) {
                    instrumentation.waitForIdleSync()
                    Thread.sleep(20)
                }
            }
            recomposeAfter { unrelated = 1 }
            recomposeAfter { accent = custom }
        }
        assertTrue("recomposed three times: ${seen.size}", seen.size >= 3)
        assertSame("a recomposition with the same accent reuses the vector", seen[0], seen[1])
        assertNotSame(seen[1], seen.last())
        assertEquals(1, paths(seen[0]).count { it.fill == SolidColor(green) })
        assertEquals(1, paths(seen.last()).count { it.fill == SolidColor(custom) })
        assertEquals(0, paths(seen.last()).count { it.fill == SolidColor(MusicPlaceholderAccentMarker) || it.fill == SolidColor(green) })
    }
}
