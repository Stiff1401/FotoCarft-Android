package de.fotocarft.engine

import org.json.JSONArray
import org.json.JSONObject

/** A place on the photo, in fractions of its width and height. */
data class Spot(val x: Float, val y: Float)

/** A step on the layers, as rust/src/steps.rs reads it. Lengths are fractions of the photo's longest side. */
data class Action(private val name: String, private val values: Map<String, Any> = emptyMap()) {
    fun toJson(layer: Long): JSONObject {
        val action = JSONObject().put("do", name)
        for ((key, value) in values) action.put(key, json(value))
        return JSONObject().put("layer", layer).put("action", action)
    }

    companion object {
        private fun json(value: Any): Any = when (value) {
            is Spot -> JSONArray(listOf(value.x.toDouble(), value.y.toDouble()))
            is List<*> -> JSONArray(value.map { json(it!!) })
            is Float -> value.toDouble()
            is Enum<*> -> value.name.lowercase().replace(Regex("_(.)")) { it.groupValues[1].uppercase() }
            else -> value
        }

        fun stroke(brush: Brush, points: List<Spot>, size: Float, hardness: Float, opacity: Float, color: String? = null, source: Spot? = null) =
            Action("stroke", buildMap {
                put("tool", brush)
                put("points", points)
                put("size", size)
                put("hardness", hardness)
                put("opacity", opacity)
                color?.let { put("color", it) }
                source?.let { put("source", it) }
            })

        fun select(shape: Shape, points: List<Spot>, mode: SelectMode, size: Float = 0f, tolerance: Float = 0f) =
            Action("select", mapOf("shape" to shape, "points" to points, "size" to size, "tolerance" to tolerance, "mode" to mode))

        val INVERT_SELECTION = Action("invertSelection")
        fun feather(radius: Float) = Action("feather", mapOf("radius" to radius))
        val DESELECT = Action("deselect")
        val FILL_FROM_AROUND = Action("fillFromAround")
        val CLEAR = Action("clear")
        fun fill(color: String) = Action("fill", mapOf("color" to color))
        val COPY_SELECTION = Action("copySelection")
        val EDIT_SELECTION = Action("editSelection")

        val ADD_LAYER = Action("addLayer")
        fun addPicture(path: String) = Action("addPicture", mapOf("path" to path))
        val DUPLICATE = Action("duplicate")
        val DELETE = Action("delete")
        val RAISE = Action("raise")
        val LOWER = Action("lower")
        val MERGE_DOWN = Action("mergeDown")
        fun visible(visible: Boolean) = Action("set", mapOf("visible" to visible))
        fun opacity(opacity: Float) = Action("set", mapOf("opacity" to opacity))
        fun blend(mode: String) = Action("set", mapOf("blend" to mode))

        val ADD_MASK = Action("addMask")
        val DELETE_MASK = Action("deleteMask")
        val INVERT_MASK = Action("invertMask")

        fun transform(placing: Placing) =
            Action("transform", mapOf("dx" to placing.dx, "dy" to placing.dy, "scale" to placing.scale, "angle" to placing.angle))

        fun addText(text: String, at: Spot, style: TextStyle) =
            Action("addText", mapOf("text" to text, "x" to at.x, "y" to at.y) + style.values())

        fun editText(text: String, style: TextStyle) = Action("editText", mapOf("text" to text) + style.values())

        private fun TextStyle.values() = mapOf("size" to size, "color" to color, "font" to font, "align" to align)
    }
}

enum class Brush { HEAL, REMOVE, CLONE, RED_EYE, PAINT, ERASE, HIDE, SHOW }

enum class Shape { SUBJECT, SKY, QUICK, WAND, RECT, ELLIPSE, LASSO }

enum class SelectMode { REPLACE, ADD, SUBTRACT }

/** How a layer is moved (in fractions of the photo's width and height), scaled and turned clockwise. */
data class Placing(val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f, val angle: Float = 0f)

/** [size] is a fraction of the photo's height; [align] is left, center or right. */
data class TextStyle(val size: Float = 0.1f, val color: String = "#ffffff", val font: String = "Inter", val align: String = "center")

/** What a step led to: the layer to go on with, looks to copy between layers, and looks now part of the pixels. */
data class Applied(val revision: Int, val layer: Long, val copied: List<Pair<Long, Long>>, val baked: List<Long>)

/** The layers of one revision, the topmost first. */
data class Layers(val revision: Int, val width: Int, val height: Int, val list: List<LayerInfo>, val selection: Boolean) {
    operator fun get(id: Long) = list.find { it.id == id }
}

data class LayerInfo(
    val id: Long,
    val name: String,
    val kind: Kind,
    val depth: Int,
    val visible: Boolean,
    val opacity: Float,
    val blend: String,
    val mask: Boolean,
    val background: Boolean,
    val text: String?,
    val style: TextStyle?,
) {
    enum class Kind { PIXELS, TEXT, GROUP, OTHER }
}
