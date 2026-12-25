package de.fotocarft.engine

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * How the photo is placed: quarter [turns] clockwise, then mirrored left to right, then cropped.
 * No [crop] keeps the whole photo.
 */
data class Geometry(val turns: Int = 0, val mirrored: Boolean = false, val crop: Crop? = null) {
    /** The limits for a crop of a photo opened with [width] and [height]. */
    fun limits(width: Int, height: Int) =
        if (turns % 2 == 1) CropLimits(height.toDouble(), width.toDouble()) else CropLimits(width.toDouble(), height.toDouble())

    /** Turns what is on screen, crop included. */
    fun turned(): Geometry {
        // Mirroring comes after the turns, so in a mirrored photo they run the other way.
        val turns = (turns + if (mirrored) 3 else 1) % 4
        return Geometry(turns, mirrored, crop?.run { Crop(1 - y, x, height, width, angle) })
    }

    fun mirrored() = Geometry(turns, !mirrored, crop?.run { copy(x = 1 - x, angle = -angle) })

    fun toJson() = JSONObject().put("turns", turns).put("mirrored", mirrored).apply {
        crop?.let {
            put("crop", JSONObject().put("x", it.x).put("y", it.y).put("width", it.width).put("height", it.height).put("angle", it.angle))
        }
    }
}

/**
 * The part of the turned photo to keep, in fractions of its width and height. The photo is turned
 * clockwise by [angle] degrees around the frame's centre ([x], [y]), and the frame stays upright.
 */
data class Crop(val x: Double, val y: Double, val width: Double, val height: Double, val angle: Double) {
    companion object {
        val WHOLE = Crop(0.5, 0.5, 1.0, 1.0, 0.0)
        const val MAX_ANGLE = 45.0
    }
}

/** Fits crops into a photo of [width] by [height], in any unit; only their ratio matters. */
class CropLimits(val width: Double, val height: Double) {
    /** Whether the frame's corners all lie on the photo. */
    fun contains(crop: Crop): Boolean {
        val (rx, ry) = reach(crop)
        return crop.x - rx >= -EPSILON && crop.x + rx <= 1 + EPSILON && crop.y - ry >= -EPSILON && crop.y + ry <= 1 + EPSILON
    }

    /** [crop], made smaller around its centre until it lies on the photo. */
    fun shrunk(crop: Crop): Crop {
        val (rx, ry) = reach(crop)
        val scale = min(1.0, min(min(crop.x, 1 - crop.x) / rx, min(crop.y, 1 - crop.y) / ry))
        return crop.copy(width = crop.width * scale, height = crop.height * scale)
    }

    /** As far from [from], which fits, towards [to] as the photo allows. */
    fun towards(from: Crop, to: Crop): Crop {
        if (contains(to)) return to
        fun between(t: Double) = Crop(
            from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t,
            from.width + (to.width - from.width) * t, from.height + (to.height - from.height) * t, to.angle,
        )
        var low = 0.0
        var high = 1.0
        repeat(20) {
            val middle = (low + high) / 2
            if (contains(between(middle))) low = middle else high = middle
        }
        return between(low)
    }

    /** Moves the frame by a distance on screen, in the photo's unit. */
    fun moved(crop: Crop, dx: Double, dy: Double): Crop {
        val (px, py) = onPhoto(crop.angle, dx, dy)
        // Each direction on its own, so that the frame slides along an edge.
        val across = towards(crop, crop.copy(x = crop.x + px))
        return towards(across, across.copy(y = across.y + py))
    }

    /**
     * Drags a side or corner of the frame by a distance on screen, in the photo's unit. [sideX] is
     * -1 for the left side, 1 for the right one and 0 for neither; [sideY] likewise from top to
     * bottom. With a [ratio] of width to height, the frame keeps it.
     */
    fun resized(crop: Crop, sideX: Int, sideY: Int, dx: Double, dy: Double, ratio: Double? = null): Crop {
        val smallest = MIN_SIDE * min(width, height)
        val (oldW, oldH) = crop.width * width to crop.height * height
        var w = (oldW + sideX * dx).coerceAtLeast(smallest)
        var h = (oldH + sideY * dy).coerceAtLeast(smallest)
        if (ratio != null) {
            if (sideX != 0) h = w / ratio else w = h * ratio
        }
        // The opposite side stays where it is.
        val (px, py) = onPhoto(crop.angle, sideX * (w - oldW) / 2, sideY * (h - oldH) / 2)
        return towards(crop, Crop(crop.x + px, crop.y + py, w / width, h / height, crop.angle))
    }

    /** The largest frame of [ratio] (width to height) around the crop's centre, no larger than it. */
    fun withRatio(crop: Crop, ratio: Double): Crop {
        val (w, h) = crop.width * width to crop.height * height
        val side = if (w / h > ratio) h * ratio to h else w to w / ratio
        return crop.copy(width = side.first / width, height = side.second / height)
    }

    fun ratio(crop: Crop) = crop.width * width / (crop.height * height)

    /** How far the frame's corners reach from its centre, in fractions of the photo. */
    private fun reach(crop: Crop): Pair<Double, Double> {
        val a = Math.toRadians(crop.angle)
        val (w, h) = crop.width * width / 2 to crop.height * height / 2
        return (w * abs(cos(a)) + h * abs(sin(a))) / width to (w * abs(sin(a)) + h * abs(cos(a))) / height
    }

    /** A distance on screen, where the photo is turned by [angle], in fractions of the photo. */
    private fun onPhoto(angle: Double, dx: Double, dy: Double): Pair<Double, Double> {
        val a = Math.toRadians(angle)
        return (dx * cos(a) + dy * sin(a)) / width to (-dx * sin(a) + dy * cos(a)) / height
    }

    private companion object {
        const val EPSILON = 1e-7
        const val MIN_SIDE = 0.05
    }
}
