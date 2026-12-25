package de.fotocarft.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import de.fotocarft.Editing
import de.fotocarft.Mark
import de.fotocarft.R
import de.fotocarft.engine.Action
import de.fotocarft.engine.Brush
import de.fotocarft.engine.LayerInfo
import de.fotocarft.engine.Placing
import de.fotocarft.engine.SelectMode
import de.fotocarft.engine.Shape
import de.fotocarft.engine.Spot
import de.fotocarft.engine.TextStyle

/** The parts of the control panel. */
enum class Area(@param:StringRes val title: Int) {
    ADJUST(R.string.area_adjust),
    RETOUCH(R.string.area_retouch),
    SELECT(R.string.area_select),
    LAYERS(R.string.area_layers),
    TEXT(R.string.area_text),
}

/** The tools and their settings, as the panel shows them. They stay as they are when the photo changes. */
class Tools {
    var area by mutableStateOf(Area.ADJUST)

    var brush by mutableStateOf(Brush.HEAL)
    var size by mutableFloatStateOf(0.03f)
    var hardness by mutableFloatStateOf(0.6f)
    var opacity by mutableFloatStateOf(1f)
    var color by mutableStateOf("#ffffff")

    /** Where the clone stamp copies from; [cloneBy] is how far that is from the brush, once it has been used. */
    var cloneFrom by mutableStateOf<Spot?>(null)
    var choosingSource by mutableStateOf(true)
    private var cloneBy: Spot? = null

    var shape by mutableStateOf(Shape.QUICK)
    var mode by mutableStateOf(SelectMode.ADD)
    var tolerance by mutableFloatStateOf(0.12f)
    var feather by mutableFloatStateOf(0.005f)

    /** The brush for the mask of the chosen layer, if it is being painted. */
    var maskBrush by mutableStateOf<Brush?>(null)

    /** How the chosen layer is being moved, if it is. */
    var placing by mutableStateOf<Placing?>(null)

    var text by mutableStateOf("")
    var style by mutableStateOf(TextStyle())

    fun chooseSource() {
        cloneFrom = null
        cloneBy = null
        choosingSource = true
    }

    /** What a finger on the photo does now. */
    fun onCanvas(photo: Editing, actions: EditActions): CanvasTool? = when (area) {
        Area.ADJUST -> null
        Area.RETOUCH -> retouch(photo, actions)
        Area.SELECT -> select(actions)
        Area.LAYERS -> {
            val mask = maskBrush
            val from = placing
            when {
                mask != null -> stroke(mask, if (mask == Brush.HIDE) HIDING else SHOWING, actions)
                from != null -> move(from, actions) { placing = it }
                else -> null
            }
        }
        Area.TEXT -> if (photo.layer?.kind == LayerInfo.Kind.TEXT) move(Placing(), actions) { actions.apply(Action.transform(it), null) } else null
    }

    private fun retouch(photo: Editing, actions: EditActions): CanvasTool? {
        val pixels = photo.layer?.kind == LayerInfo.Kind.PIXELS
        return when {
            !pixels && brush != Brush.PAINT -> null
            brush == Brush.CLONE && choosingSource -> CanvasTool(CanvasTool.Draws.POINT) {
                cloneFrom = it.last()
                choosingSource = false
            }
            brush == Brush.RED_EYE -> CanvasTool(CanvasTool.Draws.POINT) { actions.apply(Action.stroke(brush, it.takeLast(1), size, 1f, 1f), null) }
            else -> stroke(brush, if (brush == Brush.PAINT) parsed(color).copy(alpha = opacity) else WORKING, actions) {
                // The photo itself stays clean: paint goes on a layer above it.
                if (brush == Brush.PAINT && !paintable(photo)) actions.apply(Action.ADD_LAYER, null)
            }
        }
    }

    /** An added layer without a look, which would change the colour. */
    private fun paintable(photo: Editing): Boolean {
        val layer = photo.layer ?: return false
        // Steps still being taken include the new layer.
        return photo.working || layer.kind == LayerInfo.Kind.PIXELS && !layer.background && photo.edits.layer !in photo.edits.looks && photo.layers.list.last().id != layer.id
    }

    private fun stroke(brush: Brush, shown: Color, actions: EditActions, before: () -> Unit = {}) = CanvasTool(CanvasTool.Draws.STROKE, size, shown) { spots ->
        val points = thinned(spots)
        var source: Spot? = null
        if (brush == Brush.CLONE) {
            val from = cloneFrom ?: return@CanvasTool
            val by = cloneBy ?: Spot(from.x - points[0].x, from.y - points[0].y).also { cloneBy = it }
            source = Spot(points[0].x + by.x, points[0].y + by.y)
            cloneFrom = source
        }
        before()
        actions.apply(
            Action.stroke(brush, points, size, hardness, opacity, color.takeIf { brush == Brush.PAINT }, source),
            Mark(points, size, shown.toArgb().toLong() and 0xFFFFFFFF),
        )
    }

    private fun select(actions: EditActions): CanvasTool? {
        fun done(points: List<Spot>) = actions.apply(Action.select(shape, points, mode, size, tolerance), null)
        return when (shape) {
            Shape.SUBJECT, Shape.SKY -> null
            Shape.QUICK -> CanvasTool(CanvasTool.Draws.STROKE, size, SHOWING) { done(thinned(it)) }
            Shape.WAND -> CanvasTool(CanvasTool.Draws.POINT) { done(it.takeLast(1)) }
            Shape.RECT -> CanvasTool(CanvasTool.Draws.RECTANGLE) { if (moved(it)) done(listOf(it.first(), it.last())) }
            Shape.ELLIPSE -> CanvasTool(CanvasTool.Draws.ELLIPSE) { if (moved(it)) done(listOf(it.first(), it.last())) }
            Shape.LASSO -> CanvasTool(CanvasTool.Draws.OUTLINE) { if (it.size > 2) done(it) }
        }
    }

    private fun moved(spots: List<Spot>) = spots.first().x != spots.last().x && spots.first().y != spots.last().y

    private fun move(from: Placing, actions: EditActions, done: (Placing) -> Unit): CanvasTool {
        fun by(spot: Spot) = from.copy(dx = from.dx + spot.x, dy = from.dy + spot.y)
        return CanvasTool(CanvasTool.Draws.NOTHING, onDrag = { actions.attempt(Action.transform(by(it))) }) {
            if (it.first() != it.last()) done(by(Spot(it.last().x - it.first().x, it.last().y - it.first().y)))
        }
    }

    /** Without points so close that they add nothing. */
    private fun thinned(spots: List<Spot>): List<Spot> {
        val out = mutableListOf(spots.first())
        for (spot in spots) {
            val last = out.last()
            if (kotlin.math.hypot(spot.x - last.x, spot.y - last.y) >= size / 12) out += spot
        }
        return out
    }

    companion object {
        private val WORKING = Color(0x99E8A33D)
        private val HIDING = Color(0x99E03030)
        private val SHOWING = Color(0x995DD27A)

        fun parsed(color: String) = Color(0xFF000000 or color.removePrefix("#").toLong(16))
    }
}
