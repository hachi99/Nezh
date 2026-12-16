package com.nezhlabs.nezh.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

/** The placeholders' accent recolouring on a vector built by hand: only the marker fills change. */
class MusicPlaceholderRecolorTest {

    private val square = listOf(PathNode.MoveTo(0f, 0f), PathNode.LineTo(10f, 0f), PathNode.LineTo(10f, 10f), PathNode.Close)
    private val ring = square + listOf(PathNode.MoveTo(3f, 3f), PathNode.LineTo(7f, 3f), PathNode.LineTo(7f, 7f), PathNode.Close)
    private val accent = Color(0xFF3A7D45)

    /** A marker fill at the top, a shade over it, an outline, and a marker fill inside a transformed group. */
    private val vector = ImageVector.Builder("test", 24.dp, 24.dp, 12f, 12f).apply {
        addPath(ring, PathFillType.EvenOdd, "body", fill = SolidColor(MusicPlaceholderAccentMarker), fillAlpha = 1f)
        addPath(square, name = "shade", fill = SolidColor(Color.Black), fillAlpha = 0.16f)
        addPath(square, name = "outline", stroke = SolidColor(Color(0xFF23272E)), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        addPath(square, name = "marker stroke only", stroke = SolidColor(MusicPlaceholderAccentMarker), strokeLineWidth = 1f)
        addGroup("group", 30f, 6f, 6f, 0.5f, 1f, 0f, 2f, square) // rotation, pivot, scale, translation, clip
        addPath(square, name = "inner", fill = SolidColor(MusicPlaceholderAccentMarker), fillAlpha = 0.5f)
        clearGroup()
    }.build()

    private fun paths(group: VectorGroup): List<VectorPath> =
        group.flatMap { node -> when (node) { is VectorPath -> listOf(node); is VectorGroup -> paths(node); else -> emptyList() } }

    @Test
    fun onlyFillsInTheMarkerColourTakeTheAccent() {
        val recolored = vector.withPlaceholderAccent(accent)
        assertNotSame(vector, recolored)
        val before = paths(vector.root)
        val after = paths(recolored.root)
        assertEquals(listOf("body", "shade", "outline", "marker stroke only", "inner"), after.map { it.name })
        assertEquals(SolidColor(accent), after[0].fill)
        assertEquals(SolidColor(accent), after[4].fill)
        // The rest as it was: other fills, every stroke (the marker is a fill colour only), alphas, geometry, fill types.
        assertEquals(before[1].fill, after[1].fill)
        assertEquals(before.map { it.stroke }, after.map { it.stroke })
        assertEquals(before.map { it.fillAlpha }, after.map { it.fillAlpha })
        assertEquals(before.map { it.pathData }, after.map { it.pathData })
        assertEquals(before.map { it.pathFillType }, after.map { it.pathFillType })
        assertEquals(before.map { Triple(it.strokeLineWidth, it.strokeLineCap, it.strokeLineJoin) }, after.map { Triple(it.strokeLineWidth, it.strokeLineCap, it.strokeLineJoin) })
    }

    @Test
    fun groupsKeepTheirTransformsAndClip() {
        val group = vector.withPlaceholderAccent(accent).root.filterIsInstance<VectorGroup>().single()
        val original = vector.root.filterIsInstance<VectorGroup>().single()
        assertEquals(
            listOf(original.name, original.rotation, original.pivotX, original.pivotY, original.scaleX, original.scaleY, original.translationX, original.translationY, original.clipPathData),
            listOf(group.name, group.rotation, group.pivotX, group.pivotY, group.scaleX, group.scaleY, group.translationX, group.translationY, group.clipPathData),
        )
    }

    @Test
    fun theVectorItselfKeepsItsSizeAndIsNotChanged() {
        val recolored = vector.withPlaceholderAccent(accent)
        assertEquals(listOf(vector.defaultWidth, vector.defaultHeight, vector.viewportWidth, vector.viewportHeight), listOf(recolored.defaultWidth, recolored.defaultHeight, recolored.viewportWidth, recolored.viewportHeight))
        // The original still has its marker: ImageVector is immutable, the copy is a new one.
        assertEquals(SolidColor(MusicPlaceholderAccentMarker), paths(vector.root)[0].fill)
        assertEquals(SolidColor(MusicPlaceholderAccentMarker), paths(vector.root)[4].fill)
    }

    @Test
    fun theMarkerIsTheCollectionsAccentToken() {
        assertEquals(Color(0xFF6F86A3), MusicPlaceholderAccentMarker)
    }
}
