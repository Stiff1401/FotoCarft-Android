package de.fotocarft

import de.fotocarft.engine.Crop
import de.fotocarft.engine.CropLimits
import de.fotocarft.engine.CurvePoint
import de.fotocarft.engine.Geometry
import de.fotocarft.engine.curveOutputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    private val limits = CropLimits(3000.0, 2000.0)
    private val half = Crop(0.5, 0.5, 0.5, 0.5, 0.0)

    @Test
    fun a_straightened_frame_shrinks_until_it_lies_on_the_photo() {
        val tilted = Crop.WHOLE.copy(angle = 20.0)
        assertFalse(limits.contains(tilted))
        val fitted = limits.shrunk(tilted)
        assertTrue(limits.contains(fitted))
        assertFalse("no larger frame would fit", limits.contains(fitted.copy(width = fitted.width * 1.01, height = fitted.height * 1.01)))
        assertEquals(limits.ratio(tilted), limits.ratio(fitted), 1e-9)
    }

    @Test
    fun a_dragged_frame_stops_at_the_edge_of_the_photo() {
        val right = limits.moved(half, 5000.0, 0.0)
        assertEquals(0.75, right.x, 1e-4)
        assertEquals(half.width, right.width, 1e-9)
        val grown = limits.resized(half, 1, 0, 5000.0, 0.0)
        assertEquals(0.25, grown.x - grown.width / 2, 1e-4)
        assertEquals(1.0, grown.x + grown.width / 2, 1e-4)
        for (angle in listOf(-30.0, 15.0)) assertTrue(limits.contains(limits.resized(limits.shrunk(half.copy(angle = angle)), -1, 1, -900.0, 900.0)))
    }

    @Test
    fun a_corner_keeps_the_ratio_and_the_opposite_corner() {
        val square = limits.withRatio(half, 1.0)
        val smaller = limits.resized(square, 1, 1, -300.0, -100.0, 1.0)
        assertEquals(1.0, limits.ratio(smaller), 1e-9)
        assertEquals(square.x - square.width / 2, smaller.x - smaller.width / 2, 1e-9)
        assertEquals(square.y - square.height / 2, smaller.y - smaller.height / 2, 1e-9)
    }

    @Test
    fun turning_four_times_or_mirroring_twice_changes_nothing() {
        for (start in listOf(Geometry(0, false, Crop(0.3, 0.6, 0.2, 0.4, 7.0)), Geometry(1, true, Crop(0.3, 0.6, 0.2, 0.4, 7.0)))) {
            var turned = start
            repeat(4) { turned = turned.turned() }
            assertEquals(start.turns to start.mirrored, turned.turns to turned.mirrored)
            assertEquals(start.crop!!.x, turned.crop!!.x, 1e-9)
            assertEquals(start.crop!!.y, turned.crop!!.y, 1e-9)
            assertEquals(start.crop!!.angle, start.mirrored().mirrored().crop!!.angle, 1e-9)
        }
    }

    @Test
    fun a_curve_passes_through_its_points() {
        val points = listOf(CurvePoint(20f, 0f), CurvePoint(90f, 60f), CurvePoint(170f, 210f), CurvePoint(240f, 250f))
        val outputs = curveOutputs(points)
        for (p in points) assertEquals(p.output, outputs[p.input.toInt()], 0.01f)
        assertEquals(0f, outputs[5], 0f)
        assertEquals(250f, outputs[255], 0f)
        assertEquals(77f, curveOutputs(listOf(CurvePoint(0f, 0f), CurvePoint(255f, 255f)))[77], 0.01f)
    }
}
